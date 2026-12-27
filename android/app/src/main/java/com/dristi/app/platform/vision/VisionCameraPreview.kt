package com.dristi.app.platform.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dristi.app.core.log.Log

/**
 * Lightweight Camera2 preview supporting front/back switching and on-demand frame capture
 * via [TextureView.getBitmap]. Properly releases the camera on pause/stop (screen off or
 * app background) and reopens it on resume. Never streams frames over the network.
 */
@Composable
fun VisionCameraPreview(
    lensFacing: Int = CameraCharacteristics.LENS_FACING_BACK,
    modifier: Modifier = Modifier,
    onSnapshotProviderReady: (() -> Bitmap?) -> Unit = {},
    onUnavailable: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember(context, lensFacing) {
        VisionCameraController(context.applicationContext, lensFacing, onUnavailable)
    }

    DisposableEffect(controller, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.resume()
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> controller.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onSnapshotProviderReady { null }
            controller.release()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).also { view ->
                view.surfaceTextureListener = controller.surfaceTextureListener
                onSnapshotProviderReady { if (view.isAvailable) view.bitmap else null }
            }
        },
        update = { view ->
            onSnapshotProviderReady { if (view.isAvailable) view.bitmap else null }
            if (view.isAvailable) {
                view.surfaceTexture?.let { controller.openIfNeeded(it, view.width, view.height) }
            }
        },
    )
}

private class VisionCameraController(
    private val context: Context,
    private val lensFacing: Int,
    private val onUnavailable: () -> Unit,
) {
    private var handlerThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var activeWidth: Int = 0
    private var activeHeight: Int = 0
    private var isPaused = false
    private var isOpening = false
    private var released = false

    val surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            activeSurfaceTexture = surface
            activeWidth = width
            activeHeight = height
            openIfNeeded(surface, width, height)
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            activeWidth = width
            activeHeight = height
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            if (activeSurfaceTexture === surface) {
                activeSurfaceTexture = null
            }
            closeCamera()
            return true
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    fun pause() {
        isPaused = true
        closeCamera()
    }

    fun resume() {
        isPaused = false
        val texture = activeSurfaceTexture ?: return
        if (!released && activeWidth > 0 && activeHeight > 0) {
            openIfNeeded(texture, activeWidth, activeHeight)
        }
    }

    @SuppressLint("MissingPermission")
    fun openIfNeeded(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        activeSurfaceTexture = surfaceTexture
        activeWidth = width
        activeHeight = height
        if (released || isPaused || cameraDevice != null || isOpening) return
        val manager = context.getSystemService(CameraManager::class.java) ?: run {
            onUnavailable()
            return
        }
        val cameraId = findCameraId(manager, lensFacing) ?: run {
            onUnavailable()
            return
        }

        isOpening = true
        ensureBackgroundThread()

        try {
            val previewSize = choosePreviewSize(manager, cameraId, width, height)
            if (previewSize != null) {
                surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            }
            val surface = Surface(surfaceTexture)
            previewSurface = surface

            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        isOpening = false
                        if (released || isPaused) {
                            device.close()
                            return
                        }
                        cameraDevice = device
                        createPreviewSession(device, surface)
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        isOpening = false
                        device.close()
                        if (cameraDevice === device) cameraDevice = null
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        isOpening = false
                        Log.w(TAG, "Camera2 error code=$error")
                        device.close()
                        if (cameraDevice === device) cameraDevice = null
                        onUnavailable()
                    }
                },
                backgroundHandler,
            )
        } catch (e: Exception) {
            isOpening = false
            Log.w(TAG, "Failed to open camera: ${e.message}")
            onUnavailable()
        }
    }

    private fun createPreviewSession(device: CameraDevice, surface: Surface) {
        try {
            val requestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (released || isPaused || cameraDevice !== device) {
                            session.close()
                            return
                        }
                        captureSession = session
                        try {
                            session.setRepeatingRequest(requestBuilder.build(), null, backgroundHandler)
                        } catch (e: Exception) {
                            Log.w(TAG, "Repeating request failed: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.w(TAG, "Camera2 configure failed")
                        onUnavailable()
                    }
                },
                backgroundHandler,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to create capture session: ${e.message}")
            onUnavailable()
        }
    }

    private fun findCameraId(manager: CameraManager, desiredFacing: Int): String? = runCatching {
        manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == desiredFacing
        } ?: manager.cameraIdList.firstOrNull()
    }.getOrNull()

    private fun choosePreviewSize(
        manager: CameraManager,
        cameraId: String,
        targetWidth: Int,
        targetHeight: Int,
    ): android.util.Size? {
        val map = runCatching {
            manager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        }.getOrNull() ?: return null
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return null
        val capped = sizes.filter { it.width * it.height <= 1280 * 720 }
        val candidates = if (capped.isNotEmpty()) capped else sizes.toList()
        val targetArea = (targetWidth * targetHeight).coerceAtLeast(1)
        return candidates.minByOrNull { kotlin.math.abs(it.width * it.height - targetArea) }
    }

    private fun ensureBackgroundThread() {
        if (handlerThread != null) return
        val thread = HandlerThread("DristiVisionCamera").apply { start() }
        handlerThread = thread
        backgroundHandler = Handler(thread.looper)
    }

    private fun closeCamera() {
        isOpening = false
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
        try {
            previewSurface?.release()
        } catch (_: Exception) {
        }
        previewSurface = null
    }

    fun release() {
        released = true
        activeSurfaceTexture = null
        closeCamera()
        handlerThread?.quitSafely()
        handlerThread = null
        backgroundHandler = null
    }

    companion object {
        private const val TAG = "VisionCameraPreview"
    }
}
