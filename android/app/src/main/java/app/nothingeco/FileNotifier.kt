package app.nothingeco

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

/** Phone notifications for files: a live progress bar while sending or receiving, and a result when finished. */
object FileNotifier {
    private val ids = AtomicInteger(2000)
    fun nextId() = ids.incrementAndGet()

    private fun nm(ctx: Context): NotificationManager {
        val n = ctx.getSystemService(NotificationManager::class.java)
        n.createNotificationChannel(NotificationChannel("eco-progress", "File transfers", NotificationManager.IMPORTANCE_LOW))
        n.createNotificationChannel(NotificationChannel("eco-done", "Finished transfers", NotificationManager.IMPORTANCE_DEFAULT))
        return n
    }

    fun progress(ctx: Context, id: Int, title: String, text: String, pct: Int, unknown: Boolean, up: Boolean) {
        val n = Notification.Builder(ctx, "eco-progress")
            .setContentTitle(title).setContentText(text)
            .setSmallIcon(if (up) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS)
            .setProgress(100, pct, unknown).build()
        nm(ctx).notify(id, n)
    }

    fun finished(ctx: Context, id: Int, title: String, text: String, up: Boolean, ok: Boolean, tap: PendingIntent?) {
        val icon = when {
            !ok -> android.R.drawable.stat_notify_error
            up -> android.R.drawable.stat_sys_upload_done
            else -> android.R.drawable.stat_sys_download_done
        }
        val b = Notification.Builder(ctx, "eco-done").setContentTitle(title).setContentText(text).setSmallIcon(icon).setAutoCancel(true)
        if (tap != null) b.setContentIntent(tap)
        nm(ctx).notify(id, b.build())
    }

    fun openFile(ctx: Context, uri: Uri): PendingIntent {
        val mime = ctx.contentResolver.getType(uri) ?: "*/*"
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return PendingIntent.getActivity(ctx, nextId(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun openDownloads(ctx: Context): PendingIntent {
        val i = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, nextId(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun openApp(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(ctx, nextId(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** One notification that follows a group of files (one file or many) from start to finish. */
class FileBatch(private val ctx: Context, private val up: Boolean) {
    private val id = FileNotifier.nextId()
    private var total = 0
    private var ok = 0
    private var bad = 0
    private var lastUri: Uri? = null
    private var lastName = ""
    private var lastPost = 0L
    @Volatile var closed = false
        private set

    @Synchronized fun add(n: Int = 1) { total += n }

    private fun title() = (if (up) "Sending to PC" else "Receiving from PC") + if (total > 1) " (${ok + bad + 1} of $total)" else ""

    @Synchronized fun progress(name: String, bytes: Long, size: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPost < 400) return
        lastPost = now
        val pct = if (size > 0) (bytes * 100 / size).toInt().coerceIn(0, 100) else 0
        FileNotifier.progress(ctx, id, title(), name, pct, size <= 0, up)
    }

    @Synchronized fun finish(name: String, success: Boolean, uri: Uri? = null) {
        if (success) { ok++; lastUri = uri; lastName = name } else bad++
        if (ok + bad < total) {
            FileNotifier.progress(ctx, id, title(), "$ok of $total done", (ok + bad) * 100 / total, false, up)
            return
        }
        closed = true
        val verb = if (up) "Sent" else "Received"
        val what = if (total == 1) name else "$ok of $total files"
        val tap = when {
            up -> FileNotifier.openApp(ctx)
            total == 1 && lastUri != null -> FileNotifier.openFile(ctx, lastUri!!)
            else -> FileNotifier.openDownloads(ctx)
        }
        if (bad == 0) FileNotifier.finished(ctx, id, "$verb: $what", if (up) "Delivered to your PC" else "Saved in Downloads/Nothing Eco", up, true, tap)
        else FileNotifier.finished(ctx, id, "Transfer incomplete", "$ok sent, $bad failed", up, false, tap)
    }
}
