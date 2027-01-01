package io.github.spicyfood2.framepick.analysis

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin image sharpness comparison using the variance of the 4-neighbor
 * discrete Laplacian over interior grayscale pixels.
 *
 * Formula (for 1 <= x < width - 1 and 1 <= y < height - 1):
 *   L(x, y) = I(x - 1, y) + I(x + 1, y) + I(x, y - 1) + I(x, y + 1) - 4 * I(x, y)
 *   score   = population variance of L over all (width - 2) * (height - 2) interior pixels,
 *             computed with Welford's online algorithm for numerical stability.
 *
 * Tie policy:
 *   Two images tie when |scoreA - scoreB| <= max(ABSOLUTE_TIE_EPSILON,
 *   RELATIVE_TIE_TOLERANCE * max(scoreA, scoreB)).
 */
object SharpnessAnalyzer {

    const val ANALYSIS_SIZE: Int = 256
    const val MIN_DIMENSION: Int = 3
    const val DEFAULT_ROI_FRACTION: Float = 0.5f
    const val ABSOLUTE_TIE_EPSILON: Double = 1.0
    const val RELATIVE_TIE_TOLERANCE: Double = 0.05

    /** Normalized focus-region center in [0f, 1f] x [0f, 1f] and relative side fraction. */
    data class RoiSelection(
        val centerX: Float,
        val centerY: Float,
        val fraction: Float = DEFAULT_ROI_FRACTION,
    ) {
        init {
            require(centerX.isFinite() && centerY.isFinite() && fraction.isFinite()) {
                "ROI coordinates and fraction must be finite."
            }
            require(fraction > 0f && fraction <= 1f) {
                "ROI fraction must be in (0, 1] (got $fraction)."
            }
        }
    }

    /** Clamped pixel-space square crop inside an analysis image. */
    data class RoiRect(
        val left: Int,
        val top: Int,
        val size: Int,
    )

    enum class Winner {
        FIRST,
        SECOND,
        TIE,
    }

    data class GrayscaleImage(
        val width: Int,
        val height: Int,
        val luminance: DoubleArray,
    ) {
        init {
            require(width >= MIN_DIMENSION && height >= MIN_DIMENSION) {
                "Image dimensions must be at least ${MIN_DIMENSION}x${MIN_DIMENSION} (got ${width}x${height})."
            }
            val expectedSize = width.toLong() * height.toLong()
            require(expectedSize == luminance.size.toLong()) {
                "Luminance array length (${luminance.size}) must equal width * height ($expectedSize)."
            }
            for (v in luminance) {
                require(v.isFinite()) { "Luminance values must be finite numbers." }
            }
        }
    }

    data class ComparisonResult(
        val scoreA: Double,
        val scoreB: Double,
        val winner: Winner,
        val relativeDelta: Double,
    )

    /**
     * Convert packed ARGB_8888 pixels to ITU-R BT.601 grayscale luminance in [0.0, 255.0].
     * Applies Rec. 601 weights directly to sRGB channels; alpha is ignored (intended for opaque photos).
     */
    fun argbToGrayscale(argbPixels: IntArray, width: Int, height: Int): GrayscaleImage {
        require(width >= MIN_DIMENSION && height >= MIN_DIMENSION) {
            "Image dimensions must be at least ${MIN_DIMENSION}x${MIN_DIMENSION}."
        }
        require(width.toLong() * height.toLong() == argbPixels.size.toLong()) {
            "Pixel array size must equal width * height."
        }
        val gray = DoubleArray(argbPixels.size)
        for (i in argbPixels.indices) {
            val px = argbPixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            gray[i] = 0.299 * r + 0.587 * g + 0.114 * b
        }
        return GrayscaleImage(width, height, gray)
    }

    /**
     * Compute population variance of the 4-neighbor discrete Laplacian over interior pixels
     * using Welford's numerically stable single-pass online algorithm.
     */
    fun laplacianVariance(image: GrayscaleImage): Double {
        val w = image.width
        val h = image.height
        val lum = image.luminance

        var count = 0L
        var mean = 0.0
        var m2 = 0.0

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val lap = lum[row + x - 1] +
                    lum[row + x + 1] +
                    lum[row - w + x] +
                    lum[row + w + x] -
                    4.0 * lum[row + x]
                count++
                val delta = lap - mean
                mean += delta / count
                val delta2 = lap - mean
                m2 += delta * delta2
            }
        }

        return if (count > 0L) m2 / count else 0.0
    }

    /**
     * Compute a clamped square ROI crop inside [width] x [height] for [roi].
     * Guarantees `size >= MIN_DIMENSION` and `0 <= left <= width - size`, `0 <= top <= height - size`.
     */
    fun computeRoiRect(width: Int, height: Int, roi: RoiSelection): RoiRect {
        require(width >= MIN_DIMENSION && height >= MIN_DIMENSION) {
            "Image dimensions must be at least ${MIN_DIMENSION}x${MIN_DIMENSION}."
        }
        val minSide = min(width, height)
        val size = (minSide * roi.fraction).roundToInt().coerceIn(MIN_DIMENSION, minSide)
        val clampedX = roi.centerX.coerceIn(0f, 1f)
        val clampedY = roi.centerY.coerceIn(0f, 1f)
        val left = (clampedX * width - size / 2f).roundToInt().coerceIn(0, width - size)
        val top = (clampedY * height - size / 2f).roundToInt().coerceIn(0, height - size)
        return RoiRect(left = left, top = top, size = size)
    }

    /** Extract the shared ROI sub-image, or return [image] unchanged when [roi] is null. */
    fun extractRoi(image: GrayscaleImage, roi: RoiSelection?): GrayscaleImage {
        if (roi == null) return image
        val rect = computeRoiRect(image.width, image.height, roi)
        val out = DoubleArray(rect.size * rect.size)
        for (row in 0 until rect.size) {
            val srcOffset = (rect.top + row) * image.width + rect.left
            val dstOffset = row * rect.size
            image.luminance.copyInto(out, dstOffset, srcOffset, srcOffset + rect.size)
        }
        return GrayscaleImage(rect.size, rect.size, out)
    }

    /** Compare two like-for-like preprocessed images on the same numeric scale (optionally within a shared ROI). */
    fun compare(
        first: GrayscaleImage,
        second: GrayscaleImage,
        roi: RoiSelection? = null,
    ): ComparisonResult {
        require(first.width == second.width && first.height == second.height) {
            "Images must share identical analysis dimensions for a like-for-like comparison."
        }
        val regionA = extractRoi(first, roi)
        val regionB = extractRoi(second, roi)
        val scoreA = laplacianVariance(regionA)
        val scoreB = laplacianVariance(regionB)
        val maxScore = max(scoreA, scoreB)
        val diff = abs(scoreA - scoreB)
        val tolerance = max(ABSOLUTE_TIE_EPSILON, RELATIVE_TIE_TOLERANCE * maxScore)
        val relDelta = if (maxScore > 0.0) diff / maxScore else 0.0

        val winner = when {
            diff <= tolerance -> Winner.TIE
            scoreA > scoreB -> Winner.FIRST
            else -> Winner.SECOND
        }
        return ComparisonResult(
            scoreA = scoreA,
            scoreB = scoreB,
            winner = winner,
            relativeDelta = relDelta,
        )
    }
}
