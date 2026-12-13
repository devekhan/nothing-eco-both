package app.nothingeco

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/** Performs taps, swipes, typing and Back/Home/Recents when the PC sends them. Only active if the user enables it. */
class ControlService : AccessibilityService() {
    companion object {
        @Volatile var instance: ControlService? = null

        fun handle(link: Link, type: String, p: JSONObject) {
            val s = instance
            if (s == null) link.note("Turn on Nothing Eco remote control in Accessibility settings") else s.run(type, p)
        }
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    @Suppress("DEPRECATION")
    private fun size(): Pair<Int, Int> {
        val dm = DisplayMetrics()
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    fun run(type: String, p: JSONObject) {
        val (w, h) = size()
        when (type) {
            "input.tap" -> gesture(p.optDouble("x") * w, p.optDouble("y") * h, null, null, 50)
            "input.swipe" -> gesture(
                p.optDouble("x1") * w, p.optDouble("y1") * h,
                p.optDouble("x2") * w, p.optDouble("y2") * h, p.optLong("ms", 250),
            )
            "input.key" -> when (p.optString("k")) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                "notifs" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                "del" -> editText { it.dropLast(1) }
            }
            "input.text" -> editText { it + p.optString("text") }
        }
    }

    private fun gesture(x1: Double, y1: Double, x2: Double?, y2: Double?, ms: Long) {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            if (x2 != null && y2 != null) lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceIn(30, 2000))
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    /** Changes the text of the field that currently has the cursor. */
    private fun editText(change: (String) -> String) {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        val current = if (node.isShowingHintText) "" else node.text?.toString() ?: ""
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, change(current))
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
