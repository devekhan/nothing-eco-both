package app.nothingeco

import android.content.ClipboardManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Android only lets the app that has input focus read the clipboard.
 * When something is copied, we briefly show an invisible 1px window so Nothing Eco gains focus,
 * read the text, and remove the window again.
 */
object ClipReader {
    private val main = Handler(Looper.getMainLooper())

    private fun textOf(ctx: Context, cm: ClipboardManager): String? {
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        // Password managers mark their clips as sensitive. Never forward those.
        if (clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return null
        return clip.getItemAt(0).coerceToText(ctx)?.toString()?.takeIf { it.isNotEmpty() }
    }

    fun read(ctx: Context, onText: (String) -> Unit) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (cm.primaryClipDescription?.hasMimeType("text/*") != true) return
        textOf(ctx, cm)?.let { onText(it); return }
        if (!Settings.canDrawOverlays(ctx)) return

        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val v = View(ctx)
        var done = false
        fun finish() {
            if (done) return
            done = true
            try { wm.removeView(v) } catch (_: Exception) {}
        }
        v.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (focused && !done) {
                textOf(ctx, cm)?.let(onText)
                finish()
            }
        }
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        try {
            wm.addView(v, lp)
            main.postDelayed({ finish() }, 1500)
        } catch (_: Exception) {
            done = true
        }
    }
}
