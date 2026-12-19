package app.nothingeco

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper

/** Rings the phone at full alarm volume, even on silent, until stopped or 30 seconds pass. */
object FindPhone {
    private val main = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null

    fun start(ctx: Context) = main.post {
        stopNow()
        try {
            val am = ctx.getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {}
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val rt = RingtoneManager.getRingtone(ctx, uri) ?: return@post
        rt.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        rt.isLooping = true
        rt.play()
        ringtone = rt
        main.postDelayed({ stopNow() }, 30_000)
    }

    fun stop() = main.post { stopNow() }

    private fun stopNow() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
        main.removeCallbacksAndMessages(null)
    }
}
