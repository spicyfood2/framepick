package io.github.spicyfood2.framepick.analysis

import io.github.spicyfood2.framepick.ComparisonSwap
import io.github.spicyfood2.framepick.imaging.ImageLoader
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
    fun exactAnalyticalLaplacianVarianceOn4x4Grid() {
        // 4x4 grid has 4 interior pixels: (1,1)=10, (2,1)=0, (1,2)=0, (2,2)=0; border=0.
        // L(1,1) = -40, L(2,1) = +10, L(1,2) = +10, L(2,2) = 0 -> mean = -5.
        // Squared deviations: (-35)^2 + 15^2 + 15^2 + 5^2 = 1225 + 225 + 225 + 25 = 1700.
        // Population variance = 1700 / 4 = 425.0 exactly.
        val lum = doubleArrayOf(
            0.0, 0.0, 0.0, 0.0,
            0.0, 10.0, 0.0, 0.0,
            0.0, 0.0, 0.0, 0.0,
            0.0, 0.0, 0.0, 0.0,
        )
        val img = SharpnessAnalyzer.GrayscaleImage(4, 4, lum)
        assertEquals(425.0, SharpnessAnalyzer.laplacianVariance(img), 1e-9)
    }

    @Test
    fun quadraticRampHasConstantLaplacianAndZeroVarianceWithWelford() {
        // I(x, y) = 0.01 * (x^2 + y^2) has exact discrete Laplacian 0.04 at every interior pixel -> Var(L) == 0.
        val size = 32
        val lum = DoubleArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            0.01 * (x * x + y * y)
        }
        val img = SharpnessAnalyzer.GrayscaleImage(size, size, lum)
        assertEquals(0.0, SharpnessAnalyzer.laplacianVariance(img), 1e-12)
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
    fun nearEqualScoresWithinFivePercentReturnTieAndAboveFivePercentDecideWinner() {
        val base = sharpStripePattern(64)
        val slightlyLower = SharpnessAnalyzer.GrayscaleImage(
            base.width,
            base.height,
            DoubleArray(base.luminance.size) { i -> 128.0 + (base.luminance[i] - 128.0) * 0.985 },
        )
        val tieResult = SharpnessAnalyzer.compare(base, slightlyLower)
        assertEquals(SharpnessAnalyzer.Winner.TIE, tieResult.winner)
        assertTrue(tieResult.relativeDelta <= SharpnessAnalyzer.RELATIVE_TIE_TOLERANCE)

        // Scale contrast by 0.95 -> variance scales by 0.9025 (~9.75% delta > 5% tolerance).
        val clearlyLower = SharpnessAnalyzer.GrayscaleImage(
            base.width,
            base.height,
            DoubleArray(base.luminance.size) { i -> 128.0 + (base.luminance[i] - 128.0) * 0.95 },
        )
        val winResult = SharpnessAnalyzer.compare(base, clearlyLower)
        assertEquals(SharpnessAnalyzer.Winner.FIRST, winResult.winner)
    }

    @Test
    fun absoluteTieFloorPreventsNoiseTriggeringOnNearFlatImages() {
        val flat = solidImage(16, 16, 100.0)
        // Single tiny +0.2 pixel bump -> tiny variance well below ABSOLUTE_TIE_EPSILON (1.0).
        val almostFlat = SharpnessAnalyzer.GrayscaleImage(
            16,
            16,
            DoubleArray(256) { i -> if (i == 8 * 16 + 8) 100.2 else 100.0 },
        )
        val result = SharpnessAnalyzer.compare(flat, almostFlat)
        assertEquals(SharpnessAnalyzer.Winner.TIE, result.winner)
    }

    @Test
    fun boundarySize3x3WorksAndTooSmallOrMismatchedIsRejected() {
        val tiny = SharpnessAnalyzer.GrayscaleImage(
            3,
            3,
            doubleArrayOf(
                0.0, 0.0, 0.0,
                0.0, 100.0, 0.0,
                0.0, 0.0, 0.0,
            ),
        )
        assertEquals(0.0, SharpnessAnalyzer.laplacianVariance(tiny), 1e-9)

        var threwSmall = false
        try {
            SharpnessAnalyzer.GrayscaleImage(2, 2, DoubleArray(4))
        } catch (_: IllegalArgumentException) {
            threwSmall = true
        }
        assertTrue("Expected dimensions < 3x3 to throw IllegalArgumentException", threwSmall)

        var threwMismatch = false
        try {
            SharpnessAnalyzer.compare(solidImage(4, 4, 0.0), solidImage(5, 5, 0.0))
        } catch (_: IllegalArgumentException) {
            threwMismatch = true
        }
        assertTrue("Expected mismatched dimensions to throw IllegalArgumentException", threwMismatch)
    }

    @Test
    fun noiseCounterexampleInflatesBlurredImageScoreAboveBlurredAndSharp() {
        val sharp = sharpStripePattern(64)
        val blurred = boxBlur3x3(sharp, passes = 4)
        val rng = Random(42)
        val noisyBlurred = SharpnessAnalyzer.GrayscaleImage(
            blurred.width,
            blurred.height,
            DoubleArray(blurred.luminance.size) { i ->
                val jitter = (rng.nextDouble() - 0.5) * 200.0
                (blurred.luminance[i] + jitter).coerceIn(0.0, 255.0)
            },
        )

        val blurScore = SharpnessAnalyzer.laplacianVariance(blurred)
        val noisyBlurScore = SharpnessAnalyzer.laplacianVariance(noisyBlurred)
        assertTrue(noisyBlurScore > blurScore * 5.0)
        // Demonstrates the documented counterexample: heavy noise on a blurred frame can outscore a clean sharp frame.
        assertEquals(
            SharpnessAnalyzer.Winner.SECOND,
            SharpnessAnalyzer.compare(sharp, noisyBlurred).winner,
        )
    }

    @Test
    fun argbToGrayscaleUsesRec601Weights() {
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
    fun computeInSampleSizeBoundsLongestSideAtOrBelowMaxSide() {
        assertEquals(1, ImageLoader.computeInSampleSize(800, 600, 1024))
        assertEquals(1, ImageLoader.computeInSampleSize(1024, 1024, 1024))
        assertEquals(2, ImageLoader.computeInSampleSize(2048, 1536, 1024))
        assertEquals(4, ImageLoader.computeInSampleSize(4096, 3072, 1024))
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

    @Test
    fun swapAntisymmetryInvolutionTieReflexivityAndVarianceNonNegativityHoldAcrossRandomPairs() {
        val rng = Random(2027)
        val size = 16
        repeat(50) {
            val lumA = DoubleArray(size * size) { rng.nextDouble(0.0, 255.0) }
            val lumB = DoubleArray(size * size) { rng.nextDouble(0.0, 255.0) }
            val imgA = SharpnessAnalyzer.GrayscaleImage(size, size, lumA)
            val imgB = SharpnessAnalyzer.GrayscaleImage(size, size, lumB)

            // Non-negativity & finiteness of Welford Laplacian variance
            val varA = SharpnessAnalyzer.laplacianVariance(imgA)
            val varB = SharpnessAnalyzer.laplacianVariance(imgB)
            assertTrue("Variance must be finite and >= 0 (got $varA)", varA.isFinite() && varA >= 0.0)
            assertTrue("Variance must be finite and >= 0 (got $varB)", varB.isFinite() && varB >= 0.0)

            // Tie reflexivity: compare(A, A) == TIE and swap(compare(A, A)).winner == TIE
            val selfComp = SharpnessAnalyzer.compare(imgA, imgA)
            assertEquals(SharpnessAnalyzer.Winner.TIE, selfComp.winner)
            assertEquals(SharpnessAnalyzer.Winner.TIE, ComparisonSwap.swapResult(selfComp).winner)

            // Antisymmetry: swap(compare(A, B)) == compare(B, A)
            val ab = SharpnessAnalyzer.compare(imgA, imgB)
            val ba = SharpnessAnalyzer.compare(imgB, imgA)
            val swapped = ComparisonSwap.swapResult(ab)
            assertEquals(ba.winner, swapped.winner)
            assertEquals(ba.scoreA, swapped.scoreA, 1e-12)
            assertEquals(ba.scoreB, swapped.scoreB, 1e-12)
            assertEquals(ba.relativeDelta, swapped.relativeDelta, 1e-12)

            // Involution: swap(swap(R)) == R
            val doubleSwapped = ComparisonSwap.swapResult(swapped)
            assertEquals(ab, doubleSwapped)
        }
    }

    @Test
    fun roiClampBoundsHoldAcrossArbitraryAndOutOfRangeCoordinates() {
        val rng = Random(202705)
        repeat(100) {
            val cx = rng.nextDouble(-2.5, 3.5).toFloat()
            val cy = rng.nextDouble(-2.5, 3.5).toFloat()
            val frac = rng.nextDouble(0.05, 1.0).toFloat()
            val rect = SharpnessAnalyzer.computeRoiRect(
                256,
                256,
                SharpnessAnalyzer.RoiSelection(cx, cy, frac),
            )
            assertTrue("ROI size must be >= MIN_DIMENSION", rect.size >= SharpnessAnalyzer.MIN_DIMENSION)
            assertTrue("ROI size must be <= 256", rect.size <= 256)
            assertTrue("ROI left out of bounds: $rect", rect.left >= 0 && rect.left + rect.size <= 256)
            assertTrue("ROI top out of bounds: $rect", rect.top >= 0 && rect.top + rect.size <= 256)
        }
        // Null ROI returns the original image unchanged.
        val sample = sharpStripePattern(64)
        assertEquals(sample, SharpnessAnalyzer.extractRoi(sample, null))
    }

    @Test
    fun sharedRoiCropFlipsWinnerForOffCenterSubjectAndPreservesSwapSymmetry() {
        val size = 64
        // Photo A: sharp pattern only in top-left quadrant (0..31, 0..31); flat elsewhere.
        val lumA = DoubleArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (x < 32 && y < 32) {
                if ((x / 2) % 2 == 0) 230.0 else 25.0
            } else {
                128.0
            }
        }
        // Photo B: stronger sharp pattern only in bottom-right quadrant (32..63, 32..63); flat top-left.
        val lumB = DoubleArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (x >= 32 && y >= 32) {
                if ((x + y) % 2 == 0) 245.0 else 10.0
            } else {
                128.0
            }
        }
        val imgA = SharpnessAnalyzer.GrayscaleImage(size, size, lumA)
        val imgB = SharpnessAnalyzer.GrayscaleImage(size, size, lumB)

        // Full-frame comparison favors Photo B (higher global variance in bottom-right).
        assertEquals(SharpnessAnalyzer.Winner.SECOND, SharpnessAnalyzer.compare(imgA, imgB).winner)

        // Selecting top-left ROI isolates Photo A's off-center sharp subject and flips winner to FIRST.
        val topLeftRoi = SharpnessAnalyzer.RoiSelection(0.2f, 0.2f, 0.5f)
        val roiAB = SharpnessAnalyzer.compare(imgA, imgB, roi = topLeftRoi)
        val roiBA = SharpnessAnalyzer.compare(imgB, imgA, roi = topLeftRoi)
        assertEquals(SharpnessAnalyzer.Winner.FIRST, roiAB.winner)
        assertEquals(0.0, roiAB.scoreB, 1e-9)
        // Swap symmetry holds under custom ROI.
        assertEquals(roiBA, ComparisonSwap.swapResult(roiAB))
    }
}
