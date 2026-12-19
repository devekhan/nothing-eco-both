package app.nothingeco

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

    private val handler = Handler(Looper.getMainLooper())
    private val pushHeadphones = Runnable { HeadphoneInfo.push(applicationContext, (application as EcoApp).link) }

    /** Keeps the PC's headphone panel up to date when a device connects, disconnects or reports its battery. */
    private val btReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED") {
                val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                val level = i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                if (d != null && level in 0..100) HeadphoneInfo.levels[d.address] = level
            }
            handler.removeCallbacks(pushHeadphones)
            handler.postDelayed(pushHeadphones, 2000)
        }
    }

    private var lastBattery = ""

    /** Keeps the battery level on the PC up to date. */
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val key = "${i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)}-${i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)}"
            if (key == lastBattery) return
            lastBattery = key
            val link = (application as EcoApp).link
            if (link.isConnected()) PhoneStatus.push(applicationContext, link)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
        val bt = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btReceiver, bt, Context.RECEIVER_EXPORTED)
        else registerReceiver(btReceiver, bt)
        val battery = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(batteryReceiver, battery, Context.RECEIVER_EXPORTED)
        else registerReceiver(batteryReceiver, battery)
        val f = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(callReceiver, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(callReceiver, f)
    }

    override fun onDestroy() {
        try { unregisterReceiver(callReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(btReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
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
