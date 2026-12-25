package com.skydive.assistant.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import com.skydive.assistant.data.SessionManager
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Ephemeral in-memory screen frame capture using MediaProjection (fallback if Accessibility
 * takeScreenshot isn't available). Images are NEVER written to disk.
 */
class ScreenCaptureManager(
    private val context: Context,
    private val sessionManager: SessionManager
) {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var captureW = 720
    private var captureH = 1600
    private var captureDpi = 320

    fun isReady(): Boolean = projection != null

    @SuppressLint("WrongConstant")
    fun start(resultCode: Int, data: Intent) {
        stop()
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mgr.getMediaProjection(resultCode, data) ?: return
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
            }
        }, mainHandler)

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            captureDpi = context.resources.displayMetrics.densityDpi
            val scale = (720f / bounds.width().coerceAtLeast(1)).coerceAtMost(1f)
            captureW = (bounds.width() * scale).toInt().coerceAtLeast(360)
            captureH = (bounds.height() * scale).toInt().coerceAtLeast(640)
        } else {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            captureDpi = metrics.densityDpi
            val scale = (720f / metrics.widthPixels.coerceAtLeast(1)).coerceAtMost(1f)
            captureW = (metrics.widthPixels * scale).toInt().coerceAtLeast(360)
            captureH = (metrics.heightPixels * scale).toInt().coerceAtLeast(640)
        }

        val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 2)
        val vd = mp.createVirtualDisplay(
            "SkydiveLiveCapture",
            captureW,
            captureH,
            captureDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )

        projection = mp
        imageReader = reader
        virtualDisplay = vd
        sessionManager.updateState { it.copy(isMediaProjectionReady = true) }
    }

    fun stop() {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection?.stop() }
        virtualDisplay = null
        imageReader = null
        projection = null
        sessionManager.updateState { it.copy(isMediaProjectionReady = false) }
    }

    suspend fun captureJpegBase64(maxWidth: Int = 720, quality: Int = 62): String? {
        // Prefer Android 11+ Accessibility takeScreenshot when connected (no separate projection needed)
        val a11y = SkydiveAccessibilityService.instance
        if (a11y != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val a11yBmp = suspendCancellableCoroutine<Bitmap?> { cont ->
                a11y.captureScreenBitmap { bmp ->
                    if (cont.isActive) cont.resume(bmp)
                }
            }
            if (a11yBmp != null) {
                return encodeScaledJpeg(a11yBmp, maxWidth, quality).also { a11yBmp.recycle() }
            }
        }

        // Fallback to active MediaProjection frame
        val reader = imageReader ?: return null
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
            if (cropped !== bitmap) bitmap.recycle()
            encodeScaledJpeg(cropped, maxWidth, quality).also { cropped.recycle() }
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    private fun encodeScaledJpeg(source: Bitmap, maxWidth: Int, quality: Int): String {
        val targetBmp = if (source.width > maxWidth) {
            val ratio = maxWidth.toFloat() / source.width
            Bitmap.createScaledBitmap(source, maxWidth, (source.height * ratio).toInt().coerceAtLeast(1), true)
        } else source
        val out = ByteArrayOutputStream()
        targetBmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (targetBmp !== source) targetBmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
