package app.nothingeco

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.provider.OpenableColumns
import android.net.Uri
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Phase 1 link to the Windows app: one WebSocket for clipboard, HTTP upload for files. */
class Link(
    private val ctx: Context,
    private val onState: (String) -> Unit,
    private val onLog: (String) -> Unit,
) {
    private val http = OkHttpClient.Builder().pingInterval(10, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null
    private var host = ""
    private var lastHash = ""
    private var pairing = ""

    private fun hash(s: String) =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun envelope(type: String, payload: JSONObject) = JSONObject()
        .put("v", 1).put("id", UUID.randomUUID().toString())
        .put("type", type).put("ts", System.currentTimeMillis()).put("payload", payload).toString()

    fun connect(hostPort: String, code: String) {
        host = hostPort.trim()
        pairing = code.trim()
        ws?.close(1000, null)
        onState("Connecting")
        val req = Request.Builder().url("ws://$host/ws").build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) {
                w.send(envelope("hello", JSONObject().put("device", Build.MODEL).put("code", code)))
                onState("Connected")
            }
            override fun onMessage(w: WebSocket, text: String) {
                val m = JSONObject(text)
                if (m.optString("type") == "clip.set") {
                    val t = m.getJSONObject("payload").getString("text")
                    val h = hash(t)
                    if (h != lastHash) {
                        lastHash = h
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Nothing Eco", t))
                        onLog("PC to phone: ${t.take(40)}")
                    }
                }
            }
            override fun onClosed(w: WebSocket, code: Int, reason: String) = onState("Offline")
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) {
                onState("Offline"); onLog("Connection failed: ${t.message}")
            }
        })
    }

    fun sendClip(text: String) {
        val h = hash(text)
        if (h == lastHash) return
        val ok = ws?.send(envelope("clip.set", JSONObject().put("text", text).put("hash", h))) ?: false
        if (ok) { lastHash = h; onLog("Phone to PC: ${text.take(40)}") } else onLog("Not connected")
    }

    fun sendFile(uri: Uri) {
        if (host.isEmpty()) { onLog("Connect to your PC first"); return }
        Thread {
            try {
                var name = "file"
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (c.moveToFirst() && i >= 0) name = c.getString(i)
                }
                val body = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun writeTo(sink: BufferedSink) {
                        ctx.contentResolver.openInputStream(uri)!!.source().use { sink.writeAll(it) }
                    }
                }
                val url = "http://$host/upload".toHttpUrl().newBuilder().addQueryParameter("name", name).addQueryParameter("code", pairing).build()
                onLog("Sending $name")
                http.newCall(Request.Builder().url(url).post(body).build()).execute().use {
                    onLog(if (it.isSuccessful) "Sent $name" else "Send failed (${it.code})")
                }
            } catch (e: Exception) { onLog("Send failed: ${e.message}") }
        }.start()
    }
}
