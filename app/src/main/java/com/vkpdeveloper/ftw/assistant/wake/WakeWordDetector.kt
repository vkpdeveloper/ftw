package com.vkpdeveloper.ftw.assistant.wake

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/** Feeds microphone samples to a spotter and reports the wake word. Engine stays swappable. */
interface WakeWordDetector {
    /** Loads the model. Returns false when it cannot be loaded, leaving nothing to release. */
    fun start(): Boolean

    /**
     * Accepts 16 kHz mono samples in -1..1. Returns true once the wake word is recognised, after
     * which the caller decides whether to keep feeding.
     */
    fun accept(samples: FloatArray, length: Int): Boolean

    fun stop()

    companion object {
        const val SAMPLE_RATE = 16000
    }
}

/**
 * sherpa-onnx keyword spotting. Models are loaded from filesDir, never from assets, because they
 * are downloaded at runtime.
 */
class SherpaWakeWordDetector(private val context: Context) : WakeWordDetector {
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null

    override fun start(): Boolean {
        if (spotter != null) return true
        if (!WakeWordModels.ready(context)) return false
        return try {
            val config =
                KeywordSpotterConfig(
                    featConfig =
                        FeatureConfig(
                            sampleRate = WakeWordDetector.SAMPLE_RATE,
                            featureDim = 80,
                        ),
                    modelConfig =
                        OnlineModelConfig(
                            transducer =
                                OnlineTransducerModelConfig(
                                    encoder = WakeWordModels.encoder(context).absolutePath,
                                    decoder = WakeWordModels.decoder(context).absolutePath,
                                    joiner = WakeWordModels.joiner(context).absolutePath,
                                ),
                            tokens = WakeWordModels.tokens(context).absolutePath,
                            numThreads = 1,
                            provider = "cpu",
                            modelType = "zipformer2",
                        ),
                    keywordsFile = WakeWordModels.keywords(context).absolutePath,
                )
            // No AssetManager, so the native side takes newFromFile and reads the paths above.
            val created = KeywordSpotter(config = config)
            spotter = created
            stream = created.createStream()
            true
        } catch (error: Throwable) {
            Log.w(TAG, "Couldn't load the wake word model", error)
            stop()
            false
        }
    }

    override fun accept(samples: FloatArray, length: Int): Boolean {
        val spotter = spotter ?: return false
        val stream = stream ?: return false
        val chunk = if (length == samples.size) samples else samples.copyOf(length)
        return try {
            stream.acceptWaveform(chunk, WakeWordDetector.SAMPLE_RATE)
            var detected = false
            while (spotter.isReady(stream)) {
                spotter.decode(stream)
                if (spotter.getResult(stream).keyword.isNotBlank()) {
                    detected = true
                    spotter.reset(stream)
                }
            }
            detected
        } catch (error: Throwable) {
            Log.w(TAG, "Wake word decoding failed", error)
            false
        }
    }

    override fun stop() {
        runCatching { stream?.release() }
        runCatching { spotter?.release() }
        stream = null
        spotter = null
    }

    private companion object {
        const val TAG = "FtwWakeWord"
    }
}
