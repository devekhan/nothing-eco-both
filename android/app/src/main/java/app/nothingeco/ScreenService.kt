package app.nothingeco

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import org.json.JSONObject
import kotlin.math.roundToInt

/** Captures the screen, encodes it as H.264 and streams it to the PC over the existing connection. */
class ScreenService : Service() {
    companion object {
        @Volatile var instance: ScreenService? = null
        fun stop() { instance?.shutdown() }
    }

    private val link get() = (application as EcoApp).link
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null || running) return START_NOT_STICKY

        // A media projection service must be in the foreground before the projection is created.
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("eco-screen", "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "eco-screen")
            .setContentTitle("Nothing Eco")
            .setContentText("Sharing your screen with your PC")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(2, n)
        }
        instance = this
        try {
            begin(code, data)
        } catch (e: Exception) {
            link.note("Could not share the screen: ${e.message}")
            shutdown()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun begin(code: Int, data: Intent) {
        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            ?: throw IllegalStateException("Screen capture was not allowed")
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { shutdown() }
        }, Handler(Looper.getMainLooper()))

        val dm = DisplayMetrics()
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        val w = 720
        val h = ((w.toDouble() * dm.heightPixels / dm.widthPixels) / 16).roundToInt() * 16

        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Keep sending frames when the screen is still, so the PC never shows a stale picture.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = c.createInputSurface()
        c.start()
        codec = c
        display = mp.createVirtualDisplay("nothing-eco", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        running = true
        link.send("screen.state", JSONObject().put("state", "started").put("w", w).put("h", h))
        link.note("Sharing your screen with the PC")
        Thread { drain(c) }.start()
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val i = try { c.dequeueOutputBuffer(info, 100_000) } catch (e: Exception) { break }
            if (i < 0) continue
            val buf = c.getOutputBuffer(i)
            if (buf != null && info.size > 0) {
                val flag = when {
                    info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 -> 0
                    info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 -> 1
                    else -> 2
                }
                val out = ByteArray(info.size + 1)
                out[0] = flag.toByte()
                buf.position(info.offset)
                buf.get(out, 1, info.size)
                // Delta frames are dropped when the connection is backed up; a new key frame repairs the picture.
                if (!link.sendBinary(out, flag != 2)) requestKey()
            }
            try { c.releaseOutputBuffer(i, false) } catch (_: Exception) {}
        }
    }

    fun requestKey() {
        try {
            codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {}
    }

    fun shutdown() {
        if (instance == null) return
        instance = null
        running = false
        try { display?.release() } catch (_: Exception) {}
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        display = null; codec = null; projection = null
        link.send("screen.state", JSONObject().put("state", "stopped"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}
