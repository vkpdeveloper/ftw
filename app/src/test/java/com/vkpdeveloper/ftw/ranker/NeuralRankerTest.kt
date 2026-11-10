package com.vkpdeveloper.ftw.ranker

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class NeuralRankerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun biasCorrectionMatchesRepeatedMultiplication() {
        for (beta in listOf(0.9f, 0.999f)) {
            for (step in listOf(1, 2, 10, 100, 1_000)) {
                var power = 1f
                repeat(step) { power *= beta }
                assertEquals("beta=$beta step=$step", 1f - power, NeuralRanker.biasCorrection(beta, step), 1e-5f)
            }
        }
    }

    @Test
    fun biasCorrectionSaturatesForLongTrainingHistories() {
        // adamStep is persisted and only grows; a long-used ranker must not slow down or go NaN.
        assertEquals(1f, NeuralRanker.biasCorrection(0.9f, 5_000_000), 0f)
        assertEquals(1f, NeuralRanker.biasCorrection(0.999f, Int.MAX_VALUE), 0f)
    }

    @Test
    fun trainedWeightsReloadToTheSameScores() {
        val file = tmp.newFile("weights.bin")
        file.delete()
        val random = Random(7)
        fun features() = FloatArray(8) { random.nextFloat() }

        val ranker = NeuralRanker(file)
        repeat(5) { ranker.train(features(), List(10) { features() }) }

        val reloaded = NeuralRanker(file)
        repeat(5) {
            val probe = features()
            assertEquals(ranker.score(probe), reloaded.score(probe), 0f)
        }
    }
}
