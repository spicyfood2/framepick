package io.github.spicyfood2.framepick.imaging

import android.content.ContentResolver
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.exifinterface.media.ExifInterface
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import java.io.IOException
import kotlin.math.min

/**
 * Bounded, EXIF-aware image loader for offline comparison.
 *
 * Every candidate is decoded at a bounded thumbnail resolution, rotated according
 * to its EXIF orientation tag, center-cropped to a square, and scaled to a shared
 * 256x256 analysis grid so both candidates are evaluated like-for-like.
 */
object ImageLoader {

    private const val MAX_DECODE_SIDE: Int = 1024

    data class PreparedCandidate(
        val previewBitmap: Bitmap,
        val analysisImage: SharpnessAnalyzer.GrayscaleImage,
    )

    fun loadFromDrawable(resources: Resources, @DrawableRes resId: Int): PreparedCandidate {
        val raw = BitmapFactory.decodeResource(resources, resId)
            ?: throw IOException("Unable to decode built-in sample drawable.")
        return prepareBitmap(raw)
    }

    fun loadFromUri(resolver: ContentResolver, uri: Uri): PreparedCandidate {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: throw IOException("Selected item could not be opened locally.")

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unsupported or unreadable image format.")
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODE_SIDE)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: throw IOException("Failed to decode image pixels.")

        val orientation = readExifOrientation(resolver, uri)
        val oriented = applyOrientation(decoded, orientation)
        if (oriented !== decoded) {
            decoded.recycle()
        }
        return prepareBitmap(oriented)
    }

    internal fun computeInSampleSize(width: Int, height: Int, maxSide: Int): Int {
        var sample = 1
        while ((width / sample) > maxSide * 2 || (height / sample) > maxSide * 2) {
            sample *= 2
        }
        return sample
    }

    private fun readExifOrientation(resolver: ContentResolver, uri: Uri): Int {
        return try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun prepareBitmap(source: Bitmap): PreparedCandidate {
        val side = min(source.width, source.height)
        if (side < SharpnessAnalyzer.MIN_DIMENSION) {
            throw IOException("Image is too small to compute Laplacian sharpness.")
        }
        val offsetX = (source.width - side) / 2
        val offsetY = (source.height - side) / 2
        val cropped = Bitmap.createBitmap(source, offsetX, offsetY, side, side)
        val analysisSize = SharpnessAnalyzer.ANALYSIS_SIZE
        val scaled = Bitmap.createScaledBitmap(cropped, analysisSize, analysisSize, true)
        if (cropped !== source) {
            cropped.recycle()
        }

        val argb = IntArray(analysisSize * analysisSize)
        scaled.getPixels(argb, 0, analysisSize, 0, 0, analysisSize, analysisSize)
        val gray = SharpnessAnalyzer.argbToGrayscale(argb, analysisSize, analysisSize)
        return PreparedCandidate(previewBitmap = scaled, analysisImage = gray)
    }
}
