package app.nothingeco

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Appears as "Send to PC" in the text selection menu of other apps. */
class SendTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = (application as EcoApp).link
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        if (!text.isNullOrEmpty()) {
            link.start()
            val ok = link.sendClip(text)
            Toast.makeText(this, if (ok) "Sent to PC" else "Not connected to your PC", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
