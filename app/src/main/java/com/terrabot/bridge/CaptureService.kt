package com.terrabot.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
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
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        startForeground(9, notification())
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = try { manager.getMediaProjection(resultCode, data) } catch (e: Exception) {
            onError?.invoke(e.message ?: e.toString()); stopSelf(); return START_NOT_STICKY
        }
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, Handler(mainLooper))
        val delayMs = intent?.getLongExtra(EXTRA_DELAY_MS, 0L) ?: 0L
        val fileName = intent?.getStringExtra(EXTRA_FILE_NAME) ?: FILE_NAME
        if (delayMs <= 0L) startCapture(resources.displayMetrics, fileName)
        else Handler(mainLooper).postDelayed({
            // Measure the screen when Terraria is in front (it may be landscape), including
            // system bars, so pixels line up with the overlay's raw touch coordinates.
            startCapture(realMetrics(), fileName)
        }, delayMs)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun realMetrics(): android.util.DisplayMetrics {
        val real = android.util.DisplayMetrics()
        val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
        wm.defaultDisplay.getRealMetrics(real)
        return real
    }

    private fun startCapture(metrics: android.util.DisplayMetrics, fileName: String) {
        if (projection == null) return
        thread = HandlerThread("TerrabotCapture").also { it.start() }
        val handler = Handler(thread!!.looper)
        reader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * metrics.widthPixels
                val padded = Bitmap.createBitmap(
                    metrics.widthPixels + rowPadding / pixelStride,
                    metrics.heightPixels, Bitmap.Config.ARGB_8888
                )
                padded.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(padded, 0, 0, metrics.widthPixels, metrics.heightPixels)
                val output = File(getExternalFilesDir(null), fileName)
                FileOutputStream(output).use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
                padded.recycle(); cropped.recycle()
                onSaved?.invoke()
                source.setOnImageAvailableListener(null, null)
                stopSelf()
            } catch (e: Exception) {
                onError?.invoke(e.message ?: e.toString())
                stopSelf()
            } finally {
                image.close()
            }
        }, handler)

        display = projection?.createVirtualDisplay(
            "TerrabotScreen", metrics.widthPixels, metrics.heightPixels,
            metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface, null, handler
        )
    }

    override fun onDestroy() {
        display?.release()
        reader?.close()
        projection?.stop()
        thread?.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("terrabot_capture", "Terrabot screen capture", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(): Notification =
        NotificationCompat.Builder(this, "terrabot_capture")
            .setContentTitle("Terrabot")
            .setContentText("Taking one screenshot with your permission")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_DELAY_MS = "delay_ms"
        const val EXTRA_FILE_NAME = "file_name"
        const val FILE_NAME = "terrabot-screen.png"
        const val SCAN_FILE_NAME = "terrabot-scan.png"
        @Volatile var onSaved: (() -> Unit)? = null
        @Volatile var onError: ((String) -> Unit)? = null
    }
}
