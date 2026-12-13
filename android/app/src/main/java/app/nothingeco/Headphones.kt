package app.nothingeco

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Tells the PC which Bluetooth headphones are connected to the phone, and their battery level when Android shares it. */
object HeadphoneInfo {
    /** Battery levels heard from the system's battery broadcasts, by device address. */
    val levels = ConcurrentHashMap<String, Int>()

    @SuppressLint("MissingPermission")
    fun collect(ctx: Context, done: (JSONArray) -> Unit) {
        if (Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            done(JSONArray())
            return
        }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            done(JSONArray())
            return
        }
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                val out = JSONArray()
                try {
                    for (d in proxy.connectedDevices) {
                        val name = (if (Build.VERSION.SDK_INT >= 30) d.alias else null) ?: d.name ?: "Bluetooth device"
                        out.put(JSONObject().put("name", name).put("battery", battery(d)))
                    }
                } catch (_: SecurityException) {}
                adapter.closeProfileProxy(profile, proxy)
                done(out)
            }

            override fun onServiceDisconnected(profile: Int) {}
        }
        if (!adapter.getProfileProxy(ctx, listener, BluetoothProfile.A2DP)) done(JSONArray())
    }

    /** Android hides the battery getter, so ask for it by name and fall back to the broadcast value. */
    private fun battery(d: BluetoothDevice): Int {
        val direct = try { d.javaClass.getMethod("getBatteryLevel").invoke(d) as? Int ?: -1 } catch (e: Exception) { -1 }
        return if (direct in 0..100) direct else levels[d.address] ?: -1
    }

    fun push(ctx: Context, link: Link) {
        collect(ctx) { link.send("hp.state", JSONObject().put("devices", it)) }
    }
}
