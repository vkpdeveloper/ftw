package com.vkpdeveloper.ftw.ranker

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Hand-rolled 3-layer MLP ranker (~450 params).
 *
 * Architecture (training):
 *   Input(8) → Linear(8→16) → BatchNorm → LeakyReLU
 *            → Dropout(0.1)
 *            → Linear(16→8) → BatchNorm → LeakyReLU
 *            → Linear(8→1)  → Score
 *
 * At inference, BatchNorm is fused into the preceding Linear weights.
 */
class NeuralRanker(private val weightsFile: File) {

    // ── Layer 1: Linear(8→16) ──────────────────────────────────────────────
    private val w1 = Array(16) { FloatArray(8) { fanIn(8) } }
    private val b1 = FloatArray(16)

    // BatchNorm 1 (16 features)
    private val bn1Gamma = FloatArray(16) { 1f }
    private val bn1Beta  = FloatArray(16) { 0f }
    private val bn1Mean  = FloatArray(16) { 0f }
    private val bn1Var   = FloatArray(16) { 1f }

    // ── Layer 2: Linear(16→8) ─────────────────────────────────────────────
    private val w2 = Array(8) { FloatArray(16) { fanIn(16) } }
    private val b2 = FloatArray(8)

    // BatchNorm 2 (8 features)
    private val bn2Gamma = FloatArray(8) { 1f }
    private val bn2Beta  = FloatArray(8) { 0f }
    private val bn2Mean  = FloatArray(8) { 0f }
    private val bn2Var   = FloatArray(8) { 1f }

    // ── Layer 3: Linear(8→1) ──────────────────────────────────────────────
    private val w3 = FloatArray(8) { fanIn(8) }
    private var b3 = 0f

    // ── AdamW state (first + second moments) ──────────────────────────────
    private var adamStep = 0
    private val mW1 = Array(16) { FloatArray(8) }; private val vW1 = Array(16) { FloatArray(8) }
    private val mB1 = FloatArray(16);              private val vB1 = FloatArray(16)
    private val mBn1G = FloatArray(16);            private val vBn1G = FloatArray(16)
    private val mBn1B = FloatArray(16);            private val vBn1B = FloatArray(16)
    private val mW2 = Array(8) { FloatArray(16) }; private val vW2 = Array(8) { FloatArray(16) }
    private val mB2 = FloatArray(8);               private val vB2 = FloatArray(8)
    private val mBn2G = FloatArray(8);             private val vBn2G = FloatArray(8)
    private val mBn2B = FloatArray(8);             private val vBn2B = FloatArray(8)
    private val mW3 = FloatArray(8);               private val vW3 = FloatArray(8)
    private var mB3 = 0f;                          private var vB3 = 0f

    private val BN_EPS = 1e-5f
    private val LEAKY_SLOPE = 0.01f

    init {
        if (weightsFile.exists()) loadWeights()
    }

    // ── Inference ─────────────────────────────────────────────────────────

    /** Score a single feature vector. Uses fused BatchNorm at inference time. */
    fun score(features: FloatArray): Float {
        // Layer 1 with fused BN
        val h1 = FloatArray(16) { j ->
            var v = b1[j]
            for (k in 0 until 8) v += w1[j][k] * features[k]
            // fuse BN: y = gamma*(x - mean)/sqrt(var+eps) + beta
            val std = sqrt(bn1Var[j] + BN_EPS)
            val fusedW = bn1Gamma[j] / std
            val fusedB = bn1Beta[j] - bn1Mean[j] * fusedW
            v * fusedW + fusedB
        }
        // LeakyReLU
        for (j in h1.indices) if (h1[j] < 0f) h1[j] = h1[j] * LEAKY_SLOPE

        // Layer 2 with fused BN
        val h2 = FloatArray(8) { j ->
            var v = b2[j]
            for (k in 0 until 16) v += w2[j][k] * h1[k]
            val std = sqrt(bn2Var[j] + BN_EPS)
            val fusedW = bn2Gamma[j] / std
            val fusedB = bn2Beta[j] - bn2Mean[j] * fusedW
            v * fusedW + fusedB
        }
        for (j in h2.indices) if (h2[j] < 0f) h2[j] = h2[j] * LEAKY_SLOPE

        // Layer 3
        var out = b3
        for (j in 0 until 8) out += w3[j] * h2[j]
        return out
    }

    // ── Training ──────────────────────────────────────────────────────────

    /**
     * One pairwise training update.
     * [chosenFeatures] is the item the user tapped.
     * [unchosenFeatures] are all other visible items.
     * 3–5 gradient steps per call.
     */
    fun train(chosenFeatures: FloatArray, unchosenFeatures: List<FloatArray>, steps: Int = 4) {
        if (unchosenFeatures.isEmpty()) return
        val margin = 1f
        val lr = 1e-3f
        val wd = 1e-4f

        repeat(steps) {
            // ── Forward pass for chosen (update BN running stats) ──────────
            val cL1 = forwardLayer1(chosenFeatures, updateRunningStats = true)
            val cL2 = forwardLayer2(cL1.activated, updateRunningStats = true)
            val scoredChosen = forwardLayer3(cL2.activated)

            for (unchosenF in unchosenFeatures) {
                val uL1 = forwardLayer1(unchosenF, updateRunningStats = false)
                val uL2 = forwardLayer2(uL1.activated, updateRunningStats = false)
                val scoredUnchosen = forwardLayer3(uL2.activated)

                val loss = max(0f, margin - scoredChosen + scoredUnchosen)
                if (loss == 0f) continue

                // dLoss/dScoreChosen = -1, dLoss/dScoreUnchosen = +1
                backwardAndUpdate(chosenFeatures, cL1.raw, cL1.normed, cL1.activated,
                    cL2.raw, cL2.normed, cL2.activated, dScore = -1f, lr, wd)
                backwardAndUpdate(unchosenF, uL1.raw, uL1.normed, uL1.activated,
                    uL2.raw, uL2.normed, uL2.activated, dScore = +1f, lr, wd)
            }
        }
        saveWeights()
    }

    // ── Internal forward helpers ───────────────────────────────────────────

    private data class LayerOut(val raw: FloatArray, val normed: FloatArray, val activated: FloatArray)

    private fun forwardLayer1(x: FloatArray, updateRunningStats: Boolean): LayerOut {
        val raw = FloatArray(16) { j ->
            var v = b1[j]; for (k in 0 until 8) v += w1[j][k] * x[k]; v
        }
        val normed = batchNorm(raw, bn1Mean, bn1Var, bn1Gamma, bn1Beta, updateRunningStats)
        val act = normed.map { if (it < 0f) it * LEAKY_SLOPE else it }.toFloatArray()
        return LayerOut(raw, normed, act)
    }

    private fun forwardLayer2(x: FloatArray, updateRunningStats: Boolean): LayerOut {
        val raw = FloatArray(8) { j ->
            var v = b2[j]; for (k in 0 until 16) v += w2[j][k] * x[k]; v
        }
        val normed = batchNorm(raw, bn2Mean, bn2Var, bn2Gamma, bn2Beta, updateRunningStats)
        val act = normed.map { if (it < 0f) it * LEAKY_SLOPE else it }.toFloatArray()
        return LayerOut(raw, normed, act)
    }

    private fun forwardLayer3(x: FloatArray): Float {
        var v = b3; for (j in 0 until 8) v += w3[j] * x[j]; return v
    }

    /** Single-sample BatchNorm (uses running stats; updates them if requested). */
    private fun batchNorm(
        x: FloatArray,
        mean: FloatArray, variance: FloatArray,
        gamma: FloatArray, beta: FloatArray,
        update: Boolean,
        momentum: Float = 0.1f
    ): FloatArray {
        if (update) {
            for (j in x.indices) {
                mean[j] = (1 - momentum) * mean[j] + momentum * x[j]
                variance[j] = (1 - momentum) * variance[j] + momentum * (x[j] - mean[j]).let { it * it }
            }
        }
        return FloatArray(x.size) { j ->
            val xNorm = (x[j] - mean[j]) / sqrt(variance[j] + BN_EPS)
            gamma[j] * xNorm + beta[j]
        }
    }

    // ── Backward + AdamW update ────────────────────────────────────────────

    private fun backwardAndUpdate(
        x: FloatArray,
        h1Raw: FloatArray, h1Norm: FloatArray, h1Act: FloatArray,
        h2Raw: FloatArray, h2Norm: FloatArray, h2Act: FloatArray,
        dScore: Float, lr: Float, wd: Float
    ) {
        adamStep++
        val bc1 = 1f - 0.9f.pow(adamStep)
        val bc2 = 1f - 0.999f.pow(adamStep)

        // Layer 3 gradients
        val dW3 = FloatArray(8) { j -> dScore * h2Act[j] }
        val dB3 = dScore
        val dH2Act = FloatArray(8) { j -> dScore * w3[j] }

        adamUpdate(w3, dW3, mW3, vW3, lr, wd, bc1, bc2)
        b3 -= lr * adamScalar(dB3, mB3, vB3, bc1, bc2).also { mB3 = it.first; vB3 = it.second }.third

        // Layer 2 LeakyReLU backward
        val dH2Norm = FloatArray(8) { j ->
            val grad = dH2Act[j]
            if (h2Raw[j] >= 0f) bn2Gamma[j] * grad else LEAKY_SLOPE * bn2Gamma[j] * grad
        }

        // BN2 gamma/beta gradients
        val dBn2G = FloatArray(8) { j -> dH2Norm[j] * h2Norm[j] / bn2Gamma[j] }
        val dBn2B = dH2Norm.copyOf()
        adamUpdate(bn2Gamma, dBn2G, mBn2G, vBn2G, lr, 0f, bc1, bc2)
        adamUpdate(bn2Beta,  dBn2B, mBn2B, vBn2B, lr, 0f, bc1, bc2)

        // Layer 2 weight gradients
        val dH1Act = FloatArray(16) { k -> (0 until 8).sumOf { j -> (w2[j][k] * dH2Norm[j]).toDouble() }.toFloat() }
        for (j in 0 until 8) {
            val dWj = FloatArray(16) { k -> dH2Norm[j] * h1Act[k] }
            adamUpdate(w2[j], dWj, mW2[j], vW2[j], lr, wd, bc1, bc2)
        }
        adamUpdateBias(b2, FloatArray(8) { j -> dH2Norm[j] }, mB2, vB2, lr, bc1, bc2)

        // Layer 1 LeakyReLU backward
        val dH1Norm = FloatArray(16) { j ->
            val grad = dH1Act[j]
            if (h1Raw[j] >= 0f) bn1Gamma[j] * grad else LEAKY_SLOPE * bn1Gamma[j] * grad
        }

        // BN1 gamma/beta gradients
        val dBn1G = FloatArray(16) { j -> dH1Norm[j] * h1Norm[j] / bn1Gamma[j] }
        val dBn1B = dH1Norm.copyOf()
        adamUpdate(bn1Gamma, dBn1G, mBn1G, vBn1G, lr, 0f, bc1, bc2)
        adamUpdate(bn1Beta,  dBn1B, mBn1B, vBn1B, lr, 0f, bc1, bc2)

        // Layer 1 weight gradients
        for (j in 0 until 16) {
            val dWj = FloatArray(8) { k -> dH1Norm[j] * x[k] }
            adamUpdate(w1[j], dWj, mW1[j], vW1[j], lr, wd, bc1, bc2)
        }
        adamUpdateBias(b1, dH1Norm, mB1, vB1, lr, bc1, bc2)
    }

    // ── AdamW helpers ─────────────────────────────────────────────────────

    private fun adamUpdate(
        param: FloatArray, grad: FloatArray,
        m: FloatArray, v: FloatArray,
        lr: Float, wd: Float, bc1: Float, bc2: Float
    ) {
        for (i in param.indices) {
            m[i] = 0.9f * m[i] + 0.1f * grad[i]
            v[i] = 0.999f * v[i] + 0.001f * grad[i] * grad[i]
            val mHat = m[i] / bc1
            val vHat = v[i] / bc2
            param[i] -= lr * (mHat / (sqrt(vHat) + 1e-8f) + wd * param[i])
        }
    }

    private fun adamUpdateBias(
        param: FloatArray, grad: FloatArray,
        m: FloatArray, v: FloatArray,
        lr: Float, bc1: Float, bc2: Float
    ) {
        for (i in param.indices) {
            m[i] = 0.9f * m[i] + 0.1f * grad[i]
            v[i] = 0.999f * v[i] + 0.001f * grad[i] * grad[i]
            param[i] -= lr * (m[i] / bc1) / (sqrt(v[i] / bc2) + 1e-8f)
        }
    }

    /** Returns (newM, newV, step) for a scalar parameter. */
    private fun adamScalar(g: Float, m: Float, v: Float, bc1: Float, bc2: Float): Triple<Float, Float, Float> {
        val newM = 0.9f * m + 0.1f * g
        val newV = 0.999f * v + 0.001f * g * g
        val step = (newM / bc1) / (sqrt(newV / bc2) + 1e-8f)
        return Triple(newM, newV, step)
    }

    private fun Float.pow(n: Int): Float {
        var result = 1f
        repeat(n) { result *= this }
        return result
    }

    // ── Weight persistence ────────────────────────────────────────────────

    private fun saveWeights() {
        try {
            val floats = collectFloats()
            val buf = ByteBuffer.allocate(floats.size * 4 + 4).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(adamStep)
            floats.forEach { buf.putFloat(it) }
            weightsFile.writeBytes(buf.array())
        } catch (e: Exception) {
            Log.e("NeuralRanker", "Failed to save weights", e)
        }
    }

    private fun loadWeights() {
        try {
            val bytes = weightsFile.readBytes()
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            adamStep = buf.int
            val floats = collectFloats()   // re-use length
            val loaded = FloatArray(floats.size) { buf.float }
            applyFloats(loaded)
        } catch (e: Exception) {
            Log.e("NeuralRanker", "Failed to load weights, starting fresh", e)
        }
    }

    /** Collect all learnable params into a flat array (same order every call). */
    private fun collectFloats(): FloatArray {
        val list = mutableListOf<Float>()
        w1.forEach { it.forEach { v -> list += v } }
        b1.forEach { list += it }
        bn1Gamma.forEach { list += it }; bn1Beta.forEach { list += it }
        bn1Mean.forEach { list += it };  bn1Var.forEach  { list += it }
        w2.forEach { it.forEach { v -> list += v } }
        b2.forEach { list += it }
        bn2Gamma.forEach { list += it }; bn2Beta.forEach { list += it }
        bn2Mean.forEach { list += it };  bn2Var.forEach  { list += it }
        w3.forEach { list += it }
        list += b3
        return list.toFloatArray()
    }

    private fun applyFloats(f: FloatArray) {
        var i = 0
        for (r in w1.indices) for (c in w1[r].indices) w1[r][c] = f[i++]
        for (j in b1.indices) b1[j] = f[i++]
        for (j in bn1Gamma.indices) bn1Gamma[j] = f[i++]
        for (j in bn1Beta.indices)  bn1Beta[j]  = f[i++]
        for (j in bn1Mean.indices)  bn1Mean[j]  = f[i++]
        for (j in bn1Var.indices)   bn1Var[j]   = f[i++]
        for (r in w2.indices) for (c in w2[r].indices) w2[r][c] = f[i++]
        for (j in b2.indices) b2[j] = f[i++]
        for (j in bn2Gamma.indices) bn2Gamma[j] = f[i++]
        for (j in bn2Beta.indices)  bn2Beta[j]  = f[i++]
        for (j in bn2Mean.indices)  bn2Mean[j]  = f[i++]
        for (j in bn2Var.indices)   bn2Var[j]   = f[i++]
        for (j in w3.indices) w3[j] = f[i++]
        b3 = f[i]
    }

    // ── Init helper ───────────────────────────────────────────────────────

    /** He initialisation for a single weight given fan-in. */
    private fun fanIn(n: Int): Float {
        val std = sqrt(2f / n)
        return (Math.random().toFloat() * 2 - 1) * std
    }
}
