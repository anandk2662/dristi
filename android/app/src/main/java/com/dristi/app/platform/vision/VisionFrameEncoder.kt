package com.dristi.app.platform.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class EncodedVisionFrame(
    val dataUrl: String,
    val thumbnail: Bitmap,
    val byteSize: Int,
    val width: Int,
    val height: Int,
)

/**
 * Downscales captured frames to max 1024px (preserving aspect ratio) and encodes JPEG @ 70%
 * into a `data:image/jpeg;base64,...` URI for on-demand Sarvam Vision requests.
 */
object VisionFrameEncoder {
    const val MAX_DIMENSION_PX = 1024
    const val THUMBNAIL_MAX_PX = 240
    const val JPEG_QUALITY = 70

    fun encode(source: Bitmap): EncodedVisionFrame {
        val scaled = scaleDown(source, MAX_DIMENSION_PX)
        val thumb = scaleDown(source, THUMBNAIL_MAX_PX)
        val jpegBytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            out.toByteArray()
        }
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val width = scaled.width
        val height = scaled.height
        if (scaled !== source && scaled !== thumb) {
            scaled.recycle()
        }
        return EncodedVisionFrame(
            dataUrl = "data:image/jpeg;base64,$b64",
            thumbnail = thumb,
            byteSize = jpegBytes.size,
            width = width,
            height = height,
        )
    }

    fun decodeAndEncodeUri(context: Context, uri: Uri): EncodedVisionFrame? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null

        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DIMENSION_PX)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        return try {
            encode(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val largest = max(w, h)
        if (largest <= maxDim || largest <= 0) return bitmap
        val ratio = maxDim.toFloat() / largest.toFloat()
        val newW = (w * ratio).roundToInt().coerceAtLeast(1)
        val newH = (h * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    private fun computeInSampleSize(width: Int, height: Int, targetMax: Int): Int {
        var inSampleSize = 1
        val largest = max(width, height)
        while ((largest / inSampleSize) > targetMax * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
