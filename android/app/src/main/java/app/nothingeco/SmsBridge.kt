package app.nothingeco

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Lets the PC list, read and send plain SMS. RCS chats live in Google Messages and are not reachable here. */
object SmsBridge {
    private val names = ConcurrentHashMap<String, String>()

    fun handle(ctx: Context, link: Link, type: String, p: JSONObject) {
        Thread {
            try {
                when (type) {
                    "sms.threads.get" -> link.send("sms.threads", JSONObject().put("threads", threads(ctx)))
                    "sms.thread.get" -> {
                        val id = p.optString("threadId")
                        link.send("sms.thread", JSONObject().put("threadId", id).put("messages", thread(ctx, id)))
                    }
                    "sms.send" -> {
                        send(ctx, p.optString("to"), p.optString("body"))
                        link.note("SMS sent to ${p.optString("to")}")
                    }
                }
            } catch (e: SecurityException) {
                link.send("sms.error", JSONObject().put("error", "Allow SMS access in the phone app first"))
            } catch (e: Exception) {
                link.send("sms.error", JSONObject().put("error", e.message ?: "SMS error"))
            }
        }.start()
    }

    private fun nameFor(ctx: Context, addr: String): String {
        if (addr.isEmpty()) return ""
        return names.getOrPut(addr) {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(addr))
                ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: addr
            } catch (e: Exception) {
                addr
            }
        }
    }

    private fun threads(ctx: Context): JSONArray {
        val seen = HashSet<Long>()
        val out = JSONArray()
        ctx.contentResolver.query(
            Telephony.Sms.CONTENT_URI, arrayOf("thread_id", "address", "body", "date", "type"),
            null, null, "date DESC LIMIT 400",
        )?.use { c ->
            while (c.moveToNext() && out.length() < 40) {
                val t = c.getLong(0)
                if (!seen.add(t)) continue
                val addr = c.getString(1) ?: ""
                out.put(JSONObject().put("threadId", t.toString()).put("address", addr)
                    .put("name", nameFor(ctx, addr)).put("snippet", c.getString(2) ?: "")
                    .put("date", c.getLong(3)).put("sent", c.getInt(4) == 2))
            }
        }
        return out
    }

    private fun thread(ctx: Context, id: String): JSONArray {
        val rows = ArrayList<JSONObject>()
        ctx.contentResolver.query(
            Telephony.Sms.CONTENT_URI, arrayOf("_id", "body", "date", "type"),
            "thread_id = ?", arrayOf(id), "date DESC LIMIT 100",
        )?.use { c ->
            while (c.moveToNext()) {
                rows.add(JSONObject().put("id", c.getLong(0)).put("body", c.getString(1) ?: "")
                    .put("date", c.getLong(2)).put("type", c.getInt(3)))
            }
        }
        rows.reverse()
        return JSONArray(rows)
    }

    private fun send(ctx: Context, to: String, body: String) {
        if (to.isBlank() || body.isBlank()) return
        val sm = ctx.getSystemService(SmsManager::class.java)
        val parts = sm.divideMessage(body)
        if (parts.size > 1) sm.sendMultipartTextMessage(to, null, parts, null, null)
        else sm.sendTextMessage(to, null, body, null, null)
    }
}
