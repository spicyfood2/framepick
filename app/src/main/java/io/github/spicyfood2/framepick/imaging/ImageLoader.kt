package io.github.spicyfood2.framepick.imaging

import android.content.ContentResolver
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import java.io.BufferedInputStream
import java.io.IOException
import kotlin.math.min

/**
 * Bounded, EXIF-aware image loader for offline comparison.
 *
 * Every candidate is decoded at a bounded thumbnail resolution (<= 1024 px longest side),
 * rotated according to its EXIF orientation tag, center-cropped to a square, and scaled
 * to a shared 256x256 analysis grid so both candidates are evaluated like-for-like.
 */
object ImageLoader {

    private const val MAX_DECODE_SIDE: Int = 1024
    private const val HEADER_BUFFER_BYTES: Int = 128 * 1024

    data class PreparedCandidate(
        val previewBitmap: Bitmap,
        val analysisImage: SharpnessAnalyzer.GrayscaleImage,
    )

    fun loadFromDrawable(resources: Resources, @DrawableRes resId: Int): PreparedCandidate {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeResource(resources, resId, opts)
            ?: throw IOException("Unable to decode built-in sample image.")
        return prepareBitmap(raw)
    }

    fun loadFromUri(resolver: ContentResolver, uri: Uri): PreparedCandidate {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            throw IOException("Only local photo picker items are supported.")
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        var orientation: Int? = null
        try {
            resolver.openInputStream(uri)?.use { rawStream ->
                val buffered = BufferedInputStream(rawStream, HEADER_BUFFER_BYTES)
                buffered.mark(HEADER_BUFFER_BYTES)
                BitmapFactory.decodeStream(buffered, null, bounds)
                // Rewind the bounded header buffer to read EXIF without a third ContentResolver open.
                orientation = try {
                    buffered.reset()
                    ExifInterface(buffered).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                } catch (_: IOException) {
                    null
                } catch (_: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }
            } ?: throw IOException("Selected item could not be opened locally.")
        } catch (err: IOException) {
            throw err
        } catch (_: SecurityException) {
            throw IOException("Permission to read the selected item was denied.")
        } catch (_: Exception) {
            throw IOException("Selected item could not be accessed offline.")
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unsupported or unreadable image format.")
        }

        val resolvedOrientation = orientation ?: readExifOrientation(resolver, uri)

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODE_SIDE)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (_: Exception) {
            null
        } ?: throw IOException("Failed to decode image pixels offline.")

        val oriented = try {
            applyOrientation(decoded, resolvedOrientation)
        } catch (err: Exception) {
            if (!decoded.isRecycled) decoded.recycle()
            throw IOException("Failed to apply image orientation.", err)
        }
        if (oriented !== decoded && !decoded.isRecycled) {
            decoded.recycle()
        }
        return prepareBitmap(oriented)
    }

    internal fun computeInSampleSize(width: Int, height: Int, maxSide: Int): Int {
        require(maxSide > 0) { "maxSide must be positive." }
        var sample = 1
        while ((width / sample) > maxSide || (height / sample) > maxSide) {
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

    @VisibleForTesting
    internal fun prepareBitmap(source: Bitmap): PreparedCandidate {
        var cropped: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val side = min(source.width, source.height)
            if (side < SharpnessAnalyzer.MIN_DIMENSION) {
                throw IOException("Image is too small to compute Laplacian sharpness.")
            }
            val offsetX = (source.width - side) / 2
            val offsetY = (source.height - side) / 2
            cropped = Bitmap.createBitmap(source, offsetX, offsetY, side, side)
            val analysisSize = SharpnessAnalyzer.ANALYSIS_SIZE
            scaled = cropped.scale(analysisSize, analysisSize)

            val argb = IntArray(analysisSize * analysisSize)
            scaled.getPixels(argb, 0, analysisSize, 0, 0, analysisSize, analysisSize)
            val gray = SharpnessAnalyzer.argbToGrayscale(argb, analysisSize, analysisSize)

            // Safely recycle intermediates without touching `scaled` (which may alias `cropped` or `source`).
            if (cropped !== source && cropped !== scaled && !cropped.isRecycled) {
                cropped.recycle()
            }
            if (source !== scaled && !source.isRecycled) {
                source.recycle()
            }
            return PreparedCandidate(previewBitmap = scaled, analysisImage = gray)
        } catch (err: Exception) {
            if (scaled != null && scaled !== cropped && scaled !== source && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (cropped != null && cropped !== source && !cropped.isRecycled) {
                cropped.recycle()
            }
            if (!source.isRecycled) {
                source.recycle()
            }
            throw err
        }
    }
}
