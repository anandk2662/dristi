package com.dristi.app.platform.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import com.dristi.app.core.log.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer

/**
 * App-scoped manager for an Android MediaProjection session used for on-demand screen snapshots.
 * Survives navigating back from Lively or backgrounding the app until explicitly stopped
 * (via the Lively Screen toggle, notification Stop action, or system revocation).
 */
class ScreenCaptureManager(
    private val context: Context,
) {
    private val readerLock = Any()
    private val frameLock = Any()
    private var latestFrame: Bitmap? = null
    private var rowBuffer: ByteArray? = null
    private var pixelBuffer: IntArray? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val _isActiveFlow = MutableStateFlow(false)
    val isActiveFlow: StateFlow<Boolean> = _isActiveFlow.asStateFlow()

    @Volatile
    var isActive: Boolean = false
        private set

    fun start(resultCode: Int, data: Intent): Boolean {
        // Release any previous projection without stopping VisionProjectionService,
        // which must remain in foreground state before getMediaProjection() is called.
        stop(stopService = false)
        val mgr = context.getSystemService(MediaProjectionManager::class.java) ?: return false
        val metrics = DisplayMetrics()
        val wm = context.getSystemService(WindowManager::class.java)
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(metrics)
        val rawW = metrics.widthPixels.coerceAtLeast(720)
        val rawH = metrics.heightPixels.coerceAtLeast(1280)
        val dpi = metrics.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT)

        // Cap capture resolution near 1024px to stay light on memory and GPU.
        val scale = (1024f / maxOf(rawW, rawH).toFloat()).coerceAtMost(1f)
        val capW = ((rawW * scale).toInt() / 2 * 2).coerceAtLeast(320)
        val capH = ((rawH * scale).toInt() / 2 * 2).coerceAtLeast(320)

        return try {
            val mp = mgr.getMediaProjection(resultCode, data) ?: return false
            val thread = HandlerThread("DristiScreenCapture").apply { start() }
            val bgHandler = Handler(thread.looper)
            handlerThread = thread
            handler = bgHandler

            mp.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.i(TAG, "MediaProjection stopped by system/user")
                        releaseResources()
                        VisionProjectionService.stop(context)
                    }
                },
                bgHandler,
            )

            val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener(
                { imgReader ->
                    val captured = synchronized(readerLock) {
                        if (!isActive || imageReader !== imgReader) return@synchronized null
                        val img = try {
                            imgReader.acquireLatestImage()
                        } catch (_: Exception) {
                            null
                        } ?: return@synchronized null
                        try {
                            copyImageToBitmap(img)
                        } catch (e: Exception) {
                            if (isActive) {
                                Log.w(TAG, "Failed to read screen frame: ${e.message}")
                            }
                            null
                        } finally {
                            try {
                                img.close()
                            } catch (_: Exception) {
                            }
                        }
                    } ?: return@setOnImageAvailableListener

                    val prev = synchronized(frameLock) {
                        val old = latestFrame
                        latestFrame = captured
                        old
                    }
                    if (prev != null && !prev.isRecycled) {
                        prev.recycle()
                    }
                },
                bgHandler,
            )

            val display = mp.createVirtualDisplay(
                "DristiVision",
                capW,
                capH,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                bgHandler,
            )
            synchronized(readerLock) {
                projection = mp
                imageReader = reader
                virtualDisplay = display
                isActive = true
            }
            _isActiveFlow.value = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start MediaProjection: ${e.message}")
            releaseResources()
            VisionProjectionService.stop(context)
            false
        }
    }

    /**
     * Safely copies an RGBA_8888 [Image] into a tightly-packed ARGB_8888 [Bitmap] on the JVM heap.
     * Avoids passing hardware gralloc buffers directly to Bitmap.copyPixelsFromBuffer(), which can
     * SIGSEGV in __memcpy_aarch64_simd when rowStride/last-row padding differs from bitmap byteCount.
     */
    private fun copyImageToBitmap(img: Image): Bitmap? {
        val plane = img.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val width = img.width
        val height = img.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (width <= 0 || height <= 0 || pixelStride <= 0 || rowStride <= 0) return null

        val rowBytes = width.toLong() * pixelStride.toLong()
        if (rowStride.toLong() < rowBytes) return null

        buffer.rewind()
        val minRequiredBytes = rowStride.toLong() * (height - 1).toLong() + rowBytes
        if (buffer.remaining().toLong() < minRequiredBytes) {
            Log.w(TAG, "Skipping truncated screen buffer: rem=${buffer.remaining()} need=$minRequiredBytes")
            return null
        }

        val cleanRowBytes = width * 4
        val cleanSize = cleanRowBytes * height
        if (pixelStride == 4) {
            val dst = rowBuffer?.takeIf { it.size == cleanSize }
                ?: ByteArray(cleanSize).also { rowBuffer = it }
            if (rowStride == cleanRowBytes) {
                buffer.get(dst, 0, cleanSize)
            } else {
                var dstOffset = 0
                for (y in 0 until height) {
                    buffer.position(y * rowStride)
                    buffer.get(dst, dstOffset, cleanRowBytes)
                    dstOffset += cleanRowBytes
                }
            }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(dst))
            }
        }

        // Rare fallback when pixelStride != 4 (e.g. vendor-specific padded planes).
        if (pixelStride < 4) return null
        val pixelCount = width * height
        val pixels = pixelBuffer?.takeIf { it.size == pixelCount }
            ?: IntArray(pixelCount).also { pixelBuffer = it }
        var outIdx = 0
        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val off = rowStart + x * pixelStride
                val r = buffer.get(off).toInt() and 0xFF
                val g = buffer.get(off + 1).toInt() and 0xFF
                val b = buffer.get(off + 2).toInt() and 0xFF
                val a = buffer.get(off + 3).toInt() and 0xFF
                pixels[outIdx++] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Returns a copy of the latest screen frame so callers can encode/recycle independently
     * without racing against frame replacement on the capture thread.
     */
    fun captureSnapshot(): Bitmap? = synchronized(frameLock) {
        val current = latestFrame ?: return null
        if (current.isRecycled) return null
        runCatching {
            current.copy(Bitmap.Config.ARGB_8888, false)
        }.getOrNull()
    }

    fun stop(stopService: Boolean = true) {
        val mp = synchronized(readerLock) {
            val current = projection
            projection = null
            current
        }
        releaseResources()
        try {
            mp?.stop()
        } catch (_: Exception) {
        }
        if (stopService) {
            VisionProjectionService.stop(context)
        }
    }

    private fun releaseResources() {
        isActive = false
        _isActiveFlow.value = false
        val threadToQuit: HandlerThread?
        synchronized(readerLock) {
            try {
                virtualDisplay?.release()
            } catch (_: Exception) {
            }
            virtualDisplay = null
            try {
                imageReader?.setOnImageAvailableListener(null, null)
                imageReader?.close()
            } catch (_: Exception) {
            }
            imageReader = null
            rowBuffer = null
            pixelBuffer = null
            threadToQuit = handlerThread
            handlerThread = null
            handler = null
        }
        try {
            threadToQuit?.quitSafely()
        } catch (_: Exception) {
        }
        val old = synchronized(frameLock) {
            val prev = latestFrame
            latestFrame = null
            prev
        }
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
    }

    companion object {
        private const val TAG = "ScreenCaptureManager"
    }
}
