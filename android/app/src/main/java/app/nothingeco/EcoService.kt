package app.nothingeco

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.telephony.TelephonyManager
import org.json.JSONObject

/** Keeps the process alive so the PC connection survives when the app is in the background. */
class EcoService : Service() {
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        val link = (application as EcoApp).link
        if (link.autoSend.value && link.isConnected() && !link.fromPcRecently()) {
            ClipReader.read(this) { link.sendClip(it) }
        }
    }

    /** Tells the PC when the phone is ringing, in a call, or the call ended. */
    private val callReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            val link = (application as EcoApp).link
            if (!link.isConnected()) return
            val state = when (i.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                TelephonyManager.EXTRA_STATE_RINGING -> "ringing"
                TelephonyManager.EXTRA_STATE_OFFHOOK -> "active"
                TelephonyManager.EXTRA_STATE_IDLE -> "ended"
                else -> return
            }
            val number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""
            Thread {
                var name = if (number.isNotEmpty()) SmsBridge.nameFor(c, number) else ""
                if (name == number) name = ""
                link.send("call.state", JSONObject().put("state", state).put("number", number).put("name", name))
            }.start()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
        val f = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(callReceiver, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(callReceiver, f)
    }

    override fun onDestroy() {
        try { unregisterReceiver(callReceiver) } catch (_: Exception) {}
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("eco", "Connection", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "eco")
            .setContentTitle("Nothing Eco")
            .setContentText("Keeping your PC connected")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
        (application as EcoApp).link.start()
        return START_STICKY
    }
}
