package com.dristi.app.platform.vision

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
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
import kotlin.math.abs

/**
 * Lightweight Camera2 preview supporting front/back switching, aspect-ratio-preserving CENTER_CROP
 * display scaling, and on-demand frame capture via [TextureView.getBitmap]. Properly releases the
 * camera on pause/stop (screen off or app background) and reopens it on resume.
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
                controller.attachView(view)
                view.surfaceTextureListener = controller.surfaceTextureListener
                onSnapshotProviderReady { if (view.isAvailable) view.bitmap else null }
            }
        },
        update = { view ->
            controller.attachView(view)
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
    private var activeTextureView: TextureView? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var activePreviewSize: Size? = null
    private var activeSensorOrientation: Int = 90
    private var activeWidth: Int = 0
    private var activeHeight: Int = 0
    private var isPaused = false
    private var isOpening = false
    private var released = false

    fun attachView(view: TextureView) {
        activeTextureView = view
    }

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
            configureTransform()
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
            val characteristics = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrNull()
            val sensorOrientation = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            activeSensorOrientation = sensorOrientation
            val displayRotation = activeTextureView?.display?.rotation ?: Surface.ROTATION_0
            val previewSize = choosePreviewSize(characteristics, width, height, sensorOrientation, displayRotation)
            activePreviewSize = previewSize
            if (previewSize != null) {
                Log.d(TAG, "Selected camera preview ${previewSize.width}x${previewSize.height} for view ${width}x${height} (sensor=$sensorOrientation, rot=$displayRotation)")
                surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            }
            configureTransform()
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

    private fun configureTransform() {
        val view = activeTextureView ?: return
        val previewSize = activePreviewSize ?: return
        val apply = {
            val viewW = view.width.toFloat()
            val viewH = view.height.toFloat()
            if (viewW > 0f && viewH > 0f && previewSize.width > 0 && previewSize.height > 0) {
                val rotation = view.display?.rotation ?: Surface.ROTATION_0
                val displayDegrees = when (rotation) {
                    Surface.ROTATION_90 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_270 -> 270
                    else -> 0
                }
                val matrix = Matrix()
                val viewRect = RectF(0f, 0f, viewW, viewH)
                val centerX = viewRect.centerX()
                val centerY = viewRect.centerY()

                if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                    val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
                    bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
                    matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
                    val scale = maxOf(
                        viewH / previewSize.height.toFloat(),
                        viewW / previewSize.width.toFloat(),
                    )
                    matrix.postScale(scale, scale, centerX, centerY)
                    matrix.postRotate((90 * (rotation - 2)).toFloat(), centerX, centerY)
                } else {
                    val isSwapped = ((activeSensorOrientation - displayDegrees + 360) % 180) != 0
                    val frameW = (if (isSwapped) previewSize.height else previewSize.width).toFloat()
                    val frameH = (if (isSwapped) previewSize.width else previewSize.height).toFloat()
                    val viewRatio = viewW / viewH
                    val frameRatio = frameW / frameH
                    val scaleX: Float
                    val scaleY: Float
                    if (frameRatio > viewRatio) {
                        scaleX = frameRatio / viewRatio
                        scaleY = 1f
                    } else {
                        scaleX = 1f
                        scaleY = viewRatio / frameRatio
                    }
                    matrix.setScale(scaleX, scaleY, centerX, centerY)
                    if (rotation == Surface.ROTATION_180) {
                        matrix.postRotate(180f, centerX, centerY)
                    }
                }
                view.setTransform(matrix)
            }
        }
        if (view.isAttachedToWindow) {
            view.post(apply)
        } else {
            apply()
        }
    }

    private fun findCameraId(manager: CameraManager, desiredFacing: Int): String? = runCatching {
        manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == desiredFacing
        } ?: manager.cameraIdList.firstOrNull()
    }.getOrNull()

    private fun choosePreviewSize(
        characteristics: CameraCharacteristics?,
        viewWidth: Int,
        viewHeight: Int,
        sensorOrientation: Int,
        displayRotation: Int,
    ): Size? {
        val map = characteristics?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return null
        if (sizes.isEmpty()) return null

        val displayDegrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val isSwapped = ((sensorOrientation - displayDegrees + 360) % 180) != 0
        val targetW = (if (isSwapped) viewHeight else viewWidth).coerceAtLeast(1)
        val targetH = (if (isSwapped) viewWidth else viewHeight).coerceAtLeast(1)
        val targetRatio = targetW.toFloat() / targetH.toFloat()
        val desiredArea = maxOf(targetW * targetH, 1280 * 960)

        // Cap at 1080p for crisp text/object recognition without excessive GPU load.
        val capped = sizes.filter { it.width * it.height <= 1920 * 1080 && minOf(it.width, it.height) >= 480 }
        val pool = if (capped.isNotEmpty()) capped else sizes.filter { it.width * it.height <= 1920 * 1080 }.ifEmpty { sizes.toList() }

        val bestRatioDiff = pool.minOf { abs(it.width.toFloat() / it.height.toFloat() - targetRatio) }
        val ratioMatched = pool.filter { abs(it.width.toFloat() / it.height.toFloat() - targetRatio) <= bestRatioDiff + 0.15f }

        // Among closest aspect ratios, pick the crispest size closest to (preferring >=) view resolution.
        return ratioMatched.minByOrNull { size ->
            val area = size.width * size.height
            val diff = abs(area - desiredArea)
            if (area >= desiredArea) diff else diff + 200_000
        }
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
        activeTextureView = null
        closeCamera()
        handlerThread?.quitSafely()
        handlerThread = null
        backgroundHandler = null
    }

    companion object {
        private const val TAG = "VisionCameraPreview"
    }
}
