package app.nothingeco

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the process alive so the PC connection survives when the app is in the background. */
class EcoService : Service() {
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        val link = (application as EcoApp).link
        if (link.autoSend.value && link.isConnected() && !link.fromPcRecently()) {
            ClipReader.read(this) { link.sendClip(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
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
