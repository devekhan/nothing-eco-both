package app.nothingeco

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.BufferedSink
import okio.ByteString.Companion.toByteString
import okio.source
import org.json.JSONObject
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Encrypted link to the Windows app: pinned TLS, auto-reconnect, clipboard and file sync. */
class Link(private val ctx: Context) {
    val status = mutableStateOf("Offline")
    val log = mutableStateListOf<String>()
    var host = ""
        private set
    var code = ""
        private set
    var alt = ""
        private set
    private var activeHost = ""

    private var pin = ""
    private val prefs = ctx.getSharedPreferences("eco", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var client: OkHttpClient? = null
    private var ws: WebSocket? = null
    private var gen = 0
    private var retry = 0
    private var wanted = false
    private var lastHash = ""
    @Volatile private var ignoreUntil = 0L
    val autoSend = mutableStateOf(prefs.getBoolean("auto", true))
    val mirror = mutableStateOf(prefs.getBoolean("mirror", true))

    init {
        host = prefs.getString("host", "") ?: ""
        code = prefs.getString("code", "") ?: ""
        pin = prefs.getString("pin", "") ?: ""
        alt = prefs.getString("alt", "") ?: ""
    }

    fun setAuto(on: Boolean) {
        autoSend.value = on
        prefs.edit().putBoolean("auto", on).apply()
    }

    fun setMirror(on: Boolean) {
        mirror.value = on
        prefs.edit().putBoolean("mirror", on).apply()
    }

    /** Sends raw bytes (video frames). Non-essential frames are dropped when the link is backed up. */
    fun sendBinary(data: ByteArray, must: Boolean): Boolean {
        val w = ws ?: return false
        if (!must && w.queueSize() > 1_500_000) return false
        return w.send(data.toByteString())
    }

    fun send(type: String, payload: JSONObject): Boolean = ws?.send(envelope(type, payload)) ?: false

    fun isConnected() = status.value == "Connected"

    /** True for a moment after the PC changed our clipboard, so we do not send it straight back. */
    fun fromPcRecently() = System.currentTimeMillis() < ignoreUntil

    fun note(m: String) = main.post {
        log.add(0, m)
        while (log.size > 40) log.removeAt(log.size - 1)
    }

    private fun setStatus(s: String) = main.post { status.value = s }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun envelope(type: String, payload: JSONObject) = JSONObject()
        .put("v", 1).put("id", UUID.randomUUID().toString())
        .put("type", type).put("ts", System.currentTimeMillis()).put("payload", payload).toString()

    // ---------- pairing and connection ----------

    fun pairFromQr(raw: String) {
        val u = Uri.parse(raw)
        val h = u.host
        if (u.scheme != "nothingeco" || h == null || u.port == -1) {
            note("That QR code is not from Nothing Eco")
            return
        }
        pair("$h:${u.port}", u.pathSegments.firstOrNull() ?: "", u.getQueryParameter("fp") ?: "", u.getQueryParameter("alt") ?: "")
    }

    /** [altHost] is the PC's Tailscale address. It is tried when the home-network address does not answer. */
    fun pair(hostPort: String, pairCode: String, fingerprint: String, altHost: String = "") {
        host = hostPort.trim()
        alt = altHost.trim()
        code = pairCode.trim()
        pin = fingerprint
        prefs.edit().putString("host", host).putString("code", code).putString("pin", pin).putString("alt", alt).apply()
        connect()
    }

    fun start() {
        if (host.isNotEmpty() && code.isNotEmpty() && !wanted) connect()
    }

    fun connect() {
        wanted = true
        retry = 0
        open()
    }

    fun disconnect() {
        wanted = false
        gen++
        ws?.close(1000, null)
        setStatus("Offline")
    }

    private inner class PinTrust : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val fp = sha(chain[0].encoded)
            if (pin.isEmpty()) {
                pin = fp
                prefs.edit().putString("pin", fp).apply()
                note("Trusted this PC on first connection")
            } else if (pin != fp) {
                throw CertificateException("This PC's certificate changed. Scan the QR code again.")
            }
        }
    }

    private fun open() {
        val g = ++gen
        ws?.cancel()
        setStatus(if (retry == 0) "Connecting" else "Reconnecting")
        try {
            activeHost = if (alt.isNotEmpty() && retry % 2 == 1) alt else host
            val tm = PinTrust()
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
            val c = OkHttpClient.Builder()
                .sslSocketFactory(ssl.socketFactory, tm)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .pingInterval(10, TimeUnit.SECONDS)
                .build()
            client = c
            ws = c.newWebSocket(Request.Builder().url("wss://$activeHost/ws").build(), listener(g))
        } catch (e: Exception) {
            wanted = false
            setStatus("Offline")
            note("Invalid address. Use the form 192.168.1.5:8765")
        }
    }

    private fun listener(g: Int) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (g != gen) return
            retry = 0
            webSocket.send(envelope("hello", JSONObject().put("device", Build.MODEL).put("code", code)))
            setStatus("Connected")
            NotifService.instance?.pushAll()
            HeadphoneInfo.push(ctx, this@Link)
            PhoneStatus.push(ctx, this@Link)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (g == gen) handle(text)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(g, null)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(g, t.message)
    }

    private fun lost(g: Int, msg: String?) {
        if (g != gen) return
        ScreenService.stop()
        if (retry == 0) note(if (msg != null) "Connection lost: $msg" else "Connection closed")
        setStatus("Offline")
        if (!wanted) return
        retry++
        main.postDelayed({ if (wanted && g == gen) open() }, minOf(30000L, 2000L * retry))
    }

    // ---------- incoming ----------

    private fun handle(text: String) {
        val m = try { JSONObject(text) } catch (e: Exception) { return }
        val p = m.optJSONObject("payload") ?: return
        when (m.optString("type")) {
            "clip.set" -> {
                val t = p.optString("text")
                val h = sha(t.toByteArray())
                if (t.isNotEmpty() && h != lastHash) {
                    lastHash = h
                    ignoreUntil = System.currentTimeMillis() + 2000
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Nothing Eco", t))
                    note("PC to phone: ${t.take(40)}")
                }
            }
            "file.offer" -> download(p.optString("id"), p.optString("name"), p.optLong("size", 0))
            else -> {
                val t = m.optString("type")
                if (t.startsWith("notif.")) NotifService.instance?.onCommand(t, p)
                else if (t.startsWith("sms.")) SmsBridge.handle(ctx, this, t, p)
                else if (t.startsWith("call.")) CallControl.handle(ctx, this, t)
                else if (t == "hp.get") HeadphoneInfo.push(ctx, this)
                else if (t == "phone.ring") FindPhone.start(ctx)
                else if (t == "phone.stop") FindPhone.stop()
                else if (t == "screen.stop") ScreenService.stop()
                else if (t == "screen.key") ScreenService.instance?.requestKey()
                else if (t.startsWith("input.")) ControlService.handle(this, t, p)
            }
        }
    }

    private val downloader = Executors.newSingleThreadExecutor()
    private var incoming: FileBatch? = null

    @Synchronized private fun incomingBatch(): FileBatch {
        var b = incoming
        if (b == null || b.closed) { b = FileBatch(ctx, false); incoming = b }
        return b
    }

    private fun ack(id: String, name: String, ok: Boolean) {
        send("file.received", JSONObject().put("id", id).put("name", name).put("ok", ok))
    }

    /** Files from the PC arrive one after another and are saved to Downloads/Nothing Eco. */
    private fun download(id: String, name: String, size: Long) {
        val batch = incomingBatch()
        batch.add()
        downloader.execute {
            var saved: Uri? = null
            try {
                val c = client ?: throw IllegalStateException("Not connected")
                val url = "https://$activeHost/dl/$id".toHttpUrl().newBuilder().addQueryParameter("code", code).build()
                c.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("PC answered ${r.code}")
                    val body = r.body ?: throw IllegalStateException("Empty answer")
                    val total = if (body.contentLength() > 0) body.contentLength() else size
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.RELATIVE_PATH, "Download/Nothing Eco")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = ctx.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Could not create the file")
                    saved = uri
                    var got = 0L
                    resolver.openOutputStream(uri)!!.use { out ->
                        val buf = ByteArray(256 * 1024)
                        val input = body.byteStream()
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            got += n
                            batch.progress(name, got, total)
                        }
                        out.flush()
                    }
                    if (total > 0 && got != total) throw IllegalStateException("The file was cut short")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                note("Saved $name to Downloads/Nothing Eco")
                batch.finish(name, true, saved)
                ack(id, name, true)
            } catch (e: Exception) {
                saved?.let { try { ctx.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
                note("Download failed: ${e.message}")
                batch.finish(name, false)
                ack(id, name, false)
            }
        }
    }

    // ---------- outgoing ----------

    fun sendClip(text: String): Boolean {
        val h = sha(text.toByteArray())
        if (h == lastHash) return true
        val ok = ws?.send(envelope("clip.set", JSONObject().put("text", text).put("hash", h))) ?: false
        if (ok) {
            lastHash = h
            note("Phone to PC: ${text.take(40)}")
        } else {
            note("Not connected")
        }
        return ok
    }

    private val uploader = Executors.newSingleThreadExecutor()

    private fun nameOf(uri: Uri): String {
        var name = "file"
        ctx.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            val i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cur.moveToFirst() && i >= 0) name = cur.getString(i)
        }
        return name
    }

    private fun sizeOf(uri: Uri): Long {
        var size = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            val i = cur.getColumnIndex(OpenableColumns.SIZE)
            if (cur.moveToFirst() && i >= 0 && !cur.isNull(i)) size = cur.getLong(i)
        }
        return if (size > 0) size else -1L
    }

    fun sendFile(uri: Uri) = sendFiles(listOf(uri))

    /** Files are sent one after another, with one notification that follows the whole group. */
    fun sendFiles(uris: List<Uri>) {
        val c = client
        if (c == null || host.isEmpty() || !isConnected()) {
            note("Connect to your PC first")
            return
        }
        if (uris.isEmpty()) return
        val batch = FileBatch(ctx, true)
        batch.add(uris.size)
        if (uris.size > 1) note("Sending ${uris.size} files")
        uris.forEach { uri -> uploader.execute { uploadOne(c, uri, batch) } }
    }

    private fun uploadOne(c: OkHttpClient, uri: Uri, batch: FileBatch) {
        var name = "file"
        try {
            name = nameOf(uri)
            val size = sizeOf(uri)
            val body = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = size
                override fun writeTo(sink: BufferedSink) {
                    var sent = 0L
                    ctx.contentResolver.openInputStream(uri)!!.source().use { src ->
                        val buf = Buffer()
                        while (true) {
                            val n = src.read(buf, 256L * 1024)
                            if (n == -1L) break
                            sink.write(buf, n)
                            sent += n
                            batch.progress(name, sent, size)
                        }
                    }
                }
            }
            val url = "https://$activeHost/upload".toHttpUrl().newBuilder()
                .addQueryParameter("name", name).addQueryParameter("code", code).build()
            c.newCall(Request.Builder().url(url).post(body).build()).execute().use {
                if (it.isSuccessful) {
                    note("Sent $name")
                    batch.finish(name, true)
                } else {
                    note("Failed: $name (PC answered ${it.code})")
                    batch.finish(name, false)
                }
            }
        } catch (e: Exception) {
            note("Failed: $name (${e.message})")
            batch.finish(name, false)
        }
    }
}
