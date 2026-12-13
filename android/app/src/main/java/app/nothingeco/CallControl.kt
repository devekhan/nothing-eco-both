package app.nothingeco

import android.content.Context
import android.telecom.TelecomManager

/** Answer or end the current call when the PC asks. Call audio stays on the phone (or its headphones). */
object CallControl {
    fun handle(ctx: Context, link: Link, type: String) {
        try {
            val tm = ctx.getSystemService(TelecomManager::class.java)
            when (type) {
                "call.answer" -> tm.acceptRingingCall()
                "call.end" -> tm.endCall()
            }
        } catch (e: SecurityException) {
            link.note("Allow phone access in the app first")
        } catch (e: Exception) {
            link.note("Call action failed")
        }
    }
}
