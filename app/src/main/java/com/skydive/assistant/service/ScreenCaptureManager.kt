package com.skydive.assistant.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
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

    /** [zoom] = a point to show close up instead of the whole screen. */
    suspend fun captureJpegBase64(
        maxWidth: Int = 540, quality: Int = 55, zoom: Pair<Float, Float>? = null,
        /** Element numbers to draw where the elements are, in screen pixels. */
        marks: List<Pair<Int, Rect>> = emptyList()
    ): String? {
        // Prefer Android 11+ Accessibility takeScreenshot when connected (no separate projection needed)
        val a11y = SkydiveAccessibilityService.instance
        if (a11y != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val a11yBmp = suspendCancellableCoroutine<Bitmap?> { cont ->
                a11y.captureScreenBitmap { bmp ->
                    if (cont.isActive) cont.resume(bmp)
                }
            }
            if (a11yBmp != null) {
                return encodeScaledJpeg(a11yBmp, maxWidth, quality, zoom, marks).also { a11yBmp.recycle() }
            }
            return null
        }

        // Without Accessibility there is no telling which app is in front, so nothing is captured.
        if (a11y == null || !a11y.mayCapture()) return null

        // Fallback to active MediaProjection frame
        val reader = imageReader ?: return null
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            // An old frame may still show a blocked app the user has since left.
            if (image.timestamp <= a11y.privateSeenAtNanos || !a11y.mayCapture()) return null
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
            encodeScaledJpeg(cropped, maxWidth, quality, zoom).also { cropped.recycle() }
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    /** Scales (or crops for a close-up) and draws a faint grid marked 0 to 1000, which makes spots easier to name. */
    private fun encodeScaledJpeg(source: Bitmap, maxWidth: Int, quality: Int, zoom: Pair<Float, Float>?, marks: List<Pair<Int, Rect>> = emptyList()): String {
        var left = 0
        var top = 0
        var width = source.width
        var height = source.height
        if (zoom != null) {
            width = source.width * 2 / 5
            height = width
            left = (zoom.first.toInt() - width / 2).coerceIn(0, source.width - width)
            top = (zoom.second.toInt() - height / 2).coerceIn(0, (source.height - height).coerceAtLeast(0))
            height = height.coerceAtMost(source.height)
        }
        val part = Bitmap.createBitmap(source, left, top, width, height)
        val ratio = if (part.width > maxWidth || zoom != null) maxWidth.toFloat() / part.width else 1f
        val scaled = Bitmap.createScaledBitmap(part, (part.width * ratio).toInt(), (part.height * ratio).toInt().coerceAtLeast(1), true)
        val target = if (scaled.isMutable) scaled else scaled.copy(Bitmap.Config.ARGB_8888, true)

        val canvas = Canvas(target)
        val paint = Paint().apply { color = Color.argb(70, 255, 0, 255); strokeWidth = 1f; textSize = 14f }
        for (mark in 100..900 step 100) {
            val x = (source.width * mark / 1000f - left) * ratio
            val y = (source.height * mark / 1000f - top) * ratio
            if (x in 0f..target.width.toFloat()) {
                canvas.drawLine(x, 0f, x, target.height.toFloat(), paint)
                canvas.drawText("$mark", x + 2f, 14f, paint)
            }
            if (y in 0f..target.height.toFloat()) {
                canvas.drawLine(0f, y, target.width.toFloat(), y, paint)
                canvas.drawText("$mark", 2f, y - 2f, paint)
            }
        }

        val box = Paint().apply { color = Color.rgb(255, 215, 0); style = Paint.Style.STROKE; strokeWidth = 1.5f }
        val tag = Paint().apply { color = Color.rgb(255, 215, 0) }
        val number = Paint().apply { color = Color.BLACK; textSize = 13f; isFakeBoldText = true; isAntiAlias = true }
        for ((id, rect) in marks) {
            val x = (rect.left - left) * ratio
            val y = (rect.top - top) * ratio
            canvas.drawRect(x, y, (rect.right - left) * ratio, (rect.bottom - top) * ratio, box)
            canvas.drawRect(x, y, x + number.measureText("$id") + 4f, y + 14f, tag)
            canvas.drawText("$id", x + 2f, y + 12f, number)
        }

        val out = ByteArrayOutputStream()
        target.compress(Bitmap.CompressFormat.JPEG, quality, out)
        for (made in listOf(part, scaled, target).distinct()) if (made !== source) made.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
