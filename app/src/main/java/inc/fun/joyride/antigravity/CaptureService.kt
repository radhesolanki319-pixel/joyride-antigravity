package inc.`fun`.joyride.antigravity

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.delay

/**
 * Screen capture: user ki ijazat (MediaProjection) se screen
 * ki tasveer model ko bhejne ke liye. Foreground service
 * chalta hai taaki Android beech me band na kare, aur
 * notification me saaf dikhta hai ki screen share chal raha
 * hai. Tasveer sirf hukum ke loop me li jati hai.
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    @Volatile
    var screenWidth: Int = 0
        private set

    @Volatile
    var screenHeight: Int = 0
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (intent?.action == ACTION_STOP) {
                stopCapture()
                stopSelf()
                return START_NOT_STICKY
            }
            val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
            @Suppress("DEPRECATION")
            val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                intent?.getParcelableExtra(EXTRA_DATA)
            }
            startForegroundWithNotice()
            if (resultCode != 0 && data != null && projection == null) {
                startProjection(resultCode, data)
            }
            if (projection != null) {
                instance = this
            } else {
                stopSelf()
            }
        } catch (ignored: Throwable) {
            try {
                stopSelf()
            } catch (ignored2: Throwable) {
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotice() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Screen share",
                NotificationManager.IMPORTANCE_LOW
            )
            manager?.createNotificationChannel(channel)
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification =
            (if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            })
                .setContentTitle("Joyride Anti screen dekh raha hai")
                .setContentText("Hukum pura hone par app me band kar sakte ho.")
                .setSmallIcon(R.drawable.ic_tile)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        val created = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("projection nahi mila")
        projection = created
        val metrics = realDisplayMetrics()
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        val density = metrics.densityDpi
        val captureThread = HandlerThread("joyride-capture")
        captureThread.start()
        thread = captureThread
        val captureHandler = Handler(captureThread.looper)
        handler = captureHandler
        created.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCapture()
                try {
                    stopSelf()
                } catch (ignored: Throwable) {
                }
            }
        }, captureHandler)
        val reader = ImageReader.newInstance(
            screenWidth, screenHeight, PixelFormat.RGBA_8888, 2
        )
        imageReader = reader
        virtualDisplay = created.createVirtualDisplay(
            "JoyrideAnti",
            screenWidth, screenHeight, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, captureHandler
        )
    }

    private fun realDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        try {
            val windowManager = getSystemService(WindowManager::class.java)
            @Suppress("DEPRECATION")
            windowManager?.defaultDisplay?.getRealMetrics(metrics)
        } catch (ignored: Throwable) {
        }
        if (metrics.widthPixels <= 0) {
            val fallback = resources.displayMetrics
            metrics.widthPixels = fallback.widthPixels
            metrics.heightPixels = fallback.heightPixels
            metrics.densityDpi = fallback.densityDpi
        }
        return metrics
    }

    /**
     * Taaza screenshot JPEG base64 me (chaudai zyada se zyada
     * 720). Tasveer na mile toh thoda intezaar karke phir
     * koshish; phir bhi na mile toh null — loop bina tasveer
     * ke bhi screen jaankari se chal sakta hai.
     */
    suspend fun captureJpegBase64(): String? {
        repeat(12) {
            val bitmap = try {
                latestBitmap()
            } catch (ignored: Throwable) {
                null
            }
            if (bitmap != null) {
                return try {
                    val scaled = scaleDown(bitmap, 720)
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 72, out)
                    if (scaled !== bitmap) scaled.recycle()
                    bitmap.recycle()
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } catch (ignored: Throwable) {
                    null
                }
            }
            delay(250)
        }
        return null
    }

    private fun latestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return null
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth
            val width = screenWidth + rowPadding / pixelStride
            val bitmap = Bitmap.createBitmap(
                width, screenHeight, Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            return if (width == screenWidth) {
                bitmap
            } else {
                val cropped = Bitmap.createBitmap(
                    bitmap, 0, 0, screenWidth, screenHeight
                )
                bitmap.recycle()
                cropped
            }
        } finally {
            try {
                image?.close()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (bitmap.width <= maxWidth) return bitmap
        val height = (bitmap.height.toLong() * maxWidth / bitmap.width)
            .toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }

    private fun stopCapture() {
        if (instance === this) instance = null
        try { virtualDisplay?.release() } catch (ignored: Throwable) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (ignored: Throwable) {}
        imageReader = null
        try { projection?.stop() } catch (ignored: Throwable) {}
        projection = null
        try { thread?.quitSafely() } catch (ignored: Throwable) {}
        thread = null
        handler = null
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "joyride_anti_capture"
        private const val NOTIFICATION_ID = 41
        const val ACTION_STOP = "inc.fun.joyride.antigravity.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        @Volatile
        var instance: CaptureService? = null
            private set

        val isReady: Boolean get() = instance != null

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, CaptureService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(
                    Intent(context, CaptureService::class.java)
                        .setAction(ACTION_STOP)
                )
            } catch (ignored: Throwable) {
                try {
                    context.stopService(
                        Intent(context, CaptureService::class.java)
                    )
                } catch (ignored2: Throwable) {
                }
            }
        }
    }
}
