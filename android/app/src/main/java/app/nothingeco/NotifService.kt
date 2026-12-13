package app.nothingeco

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/** Mirrors phone notifications to the PC and carries out dismiss and reply requests from it. */
class NotifService : NotificationListenerService() {
    companion object {
        @Volatile var instance: NotifService? = null
    }

    private val link get() = (application as EcoApp).link

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }

    @Suppress("DEPRECATION")
    private fun toJson(sbn: StatusBarNotification): JSONObject? {
        val n = sbn.notification
        if (sbn.packageName == packageName || sbn.isOngoing) return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (n.visibility == Notification.VISIBILITY_SECRET) return null
        if (n.category == Notification.CATEGORY_CALL) return null
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        if (title.isEmpty() && text.isEmpty()) return null
        val app = e.getParcelable<ApplicationInfo>("android.appInfo")?.loadLabel(packageManager)?.toString()
            ?: sbn.packageName.substringAfterLast('.')
        val canReply = n.actions?.any { it.remoteInputs?.isNotEmpty() == true } == true
        return JSONObject().put("key", sbn.key).put("app", app).put("title", title)
            .put("text", text).put("ts", sbn.postTime).put("canReply", canReply)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!link.mirror.value || !link.isConnected()) return
        toJson(sbn)?.let { link.send("notif.post", it) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (link.isConnected()) link.send("notif.remove", JSONObject().put("key", sbn.key))
    }

    /** Called when the PC connects, so it starts with what is already in the shade. */
    fun pushAll() {
        if (!link.mirror.value) return
        try {
            activeNotifications.take(40).forEach { s -> toJson(s)?.let { link.send("notif.post", it) } }
        } catch (_: Exception) {}
    }

    fun onCommand(type: String, p: JSONObject) {
        val key = p.optString("key")
        when (type) {
            "notif.dismiss" -> try { cancelNotification(key) } catch (_: Exception) {}
            "notif.reply" -> reply(key, p.optString("text"))
        }
    }

    private fun reply(key: String, text: String) {
        val sbn = try { activeNotifications.firstOrNull { it.key == key } } catch (e: Exception) { null }
        if (sbn == null) { link.note("That notification is gone"); return }
        for (a in sbn.notification.actions ?: return) {
            val ri = a.remoteInputs?.firstOrNull() ?: continue
            val intent = Intent()
            RemoteInput.addResultsToIntent(arrayOf(ri), intent, Bundle().apply { putCharSequence(ri.resultKey, text) })
            try {
                a.actionIntent.send(this, 0, intent)
                link.note("Replied: ${text.take(30)}")
            } catch (e: Exception) {
                link.note("Reply failed: ${e.message}")
            }
            return
        }
        link.note("This notification does not support replies")
    }
}
