package io.github.spicyfood2.framepick.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SharpnessAnalyzerTest {

    private fun solidImage(width: Int, height: Int, value: Double): SharpnessAnalyzer.GrayscaleImage {
        return SharpnessAnalyzer.GrayscaleImage(width, height, DoubleArray(width * height) { value })
    }

    private fun sharpStripePattern(size: Int): SharpnessAnalyzer.GrayscaleImage {
        val data = DoubleArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val sharpEdge = if ((x / 4) % 2 == 0) 230.0 else 25.0
                val crossEdge = if ((y / 8) % 2 == 0) 15.0 else -15.0
                data[y * size + x] = (sharpEdge + crossEdge).coerceIn(0.0, 255.0)
            }
        }
        return SharpnessAnalyzer.GrayscaleImage(size, size, data)
    }

    private fun boxBlur3x3(image: SharpnessAnalyzer.GrayscaleImage, passes: Int = 2): SharpnessAnalyzer.GrayscaleImage {
        var current = image.luminance.copyOf()
        val w = image.width
        val h = image.height
        repeat(passes) {
            val next = DoubleArray(current.size)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var sum = 0.0
                    var count = 0
                    for (dy in -1..1) {
                        val sy = (y + dy).coerceIn(0, h - 1)
                        for (dx in -1..1) {
                            val sx = (x + dx).coerceIn(0, w - 1)
                            sum += current[sy * w + sx]
                            count++
                        }
                    }
                    next[y * w + x] = sum / count
                }
            }
            current = next
        }
        return SharpnessAnalyzer.GrayscaleImage(w, h, current)
    }

    @Test
    fun flatImageHasZeroVariance() {
        val flat = solidImage(32, 32, 128.0)
        assertEquals(0.0, SharpnessAnalyzer.laplacianVariance(flat), 1e-9)
    }

    @Test
    fun identicalImagesReturnTie() {
        val img = sharpStripePattern(64)
        val result = SharpnessAnalyzer.compare(img, img)
        assertEquals(SharpnessAnalyzer.Winner.TIE, result.winner)
        assertEquals(result.scoreA, result.scoreB, 1e-9)
    }

    @Test
    fun sharpImageOutscoresBlurredCopyAndReversalIsSymmetric() {
        val sharp = sharpStripePattern(64)
        val blurred = boxBlur3x3(sharp, passes = 3)

        val forward = SharpnessAnalyzer.compare(sharp, blurred)
        assertEquals(SharpnessAnalyzer.Winner.FIRST, forward.winner)
        assertTrue("Expected sharp (${forward.scoreA}) > blurred (${forward.scoreB})", forward.scoreA > forward.scoreB)

        val reversed = SharpnessAnalyzer.compare(blurred, sharp)
        assertEquals(SharpnessAnalyzer.Winner.SECOND, reversed.winner)
        assertEquals(forward.scoreA, reversed.scoreB, 1e-9)
        assertEquals(forward.scoreB, reversed.scoreA, 1e-9)
    }

    @Test
    fun nearEqualScoresWithinFivePercentReturnTie() {
        val base = sharpStripePattern(64)
        // Scale contrast by 0.985 -> Laplacian variance scales by 0.985^2 = 0.9702 (~3% delta < 5% tolerance).
        val slightlyLower = SharpnessAnalyzer.GrayscaleImage(
            base.width,
            base.height,
            DoubleArray(base.luminance.size) { i -> 128.0 + (base.luminance[i] - 128.0) * 0.985 },
        )
        val result = SharpnessAnalyzer.compare(base, slightlyLower)
        assertEquals(SharpnessAnalyzer.Winner.TIE, result.winner)
        assertTrue(result.relativeDelta <= SharpnessAnalyzer.RELATIVE_TIE_TOLERANCE)
    }

    @Test
    fun boundarySize3x3WorksAndTooSmallIsRejected() {
        val tiny = SharpnessAnalyzer.GrayscaleImage(
            3,
            3,
            doubleArrayOf(
                0.0, 0.0, 0.0,
                0.0, 100.0, 0.0,
                0.0, 0.0, 0.0,
            ),
        )
        // Single interior pixel => variance of a 1-element set is 0.0 (no crash or division by zero).
        assertEquals(0.0, SharpnessAnalyzer.laplacianVariance(tiny), 1e-9)

        var threw = false
        try {
            SharpnessAnalyzer.GrayscaleImage(2, 2, DoubleArray(4))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected dimensions < 3x3 to throw IllegalArgumentException", threw)
    }

    @Test
    fun noiseCounterexampleInflatesBlurredImageScore() {
        val sharp = sharpStripePattern(64)
        val blurred = boxBlur3x3(sharp, passes = 4)
        val rng = Random(42)
        val noisyBlurred = SharpnessAnalyzer.GrayscaleImage(
            blurred.width,
            blurred.height,
            DoubleArray(blurred.luminance.size) { i ->
                val jitter = (rng.nextDouble() - 0.5) * 140.0
                (blurred.luminance[i] + jitter).coerceIn(0.0, 255.0)
            },
        )

        val blurScore = SharpnessAnalyzer.laplacianVariance(blurred)
        val noisyBlurScore = SharpnessAnalyzer.laplacianVariance(noisyBlurred)
        assertTrue(
            "Counterexample: noisy blurred score ($noisyBlurScore) should greatly exceed clean blurred score ($blurScore)",
            noisyBlurScore > blurScore * 5.0,
        )
    }

    @Test
    fun argbToGrayscaleUsesRec601Weights() {
        // Pure red (255,0,0), pure green (0,255,0), pure blue (0,0,255) on 3x3 grid
        val pixels = IntArray(9) { idx ->
            when (idx % 3) {
                0 -> 0xFFFF0000.toInt()
                1 -> 0xFF00FF00.toInt()
                else -> 0xFF0000FF.toInt()
            }
        }
        val gray = SharpnessAnalyzer.argbToGrayscale(pixels, 3, 3)
        assertEquals(0.299 * 255.0, gray.luminance[0], 1e-6)
        assertEquals(0.587 * 255.0, gray.luminance[1], 1e-6)
        assertEquals(0.114 * 255.0, gray.luminance[2], 1e-6)
    }

    @Test
    fun selectionValidatorHandlesCancelWrongCountAndValidPair() {
        assertEquals(SelectionValidator.Outcome.Canceled, SelectionValidator.validate(emptyList<String>()))
        assertEquals(SelectionValidator.Outcome.WrongCount(1), SelectionValidator.validate(listOf("a")))
        assertEquals(SelectionValidator.Outcome.WrongCount(3), SelectionValidator.validate(listOf("a", "b", "c")))
        assertEquals(
            SelectionValidator.Outcome.ValidPair("a", "b"),
            SelectionValidator.validate(listOf("a", "b")),
        )
    }
}
