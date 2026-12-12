package app.nothingeco

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Red = Color(0xFFD71921)

class MainActivity : ComponentActivity() {
    private lateinit var link: Link
    private val status = mutableStateOf("Offline")
    private val log = mutableStateListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        link = Link(this, { s -> runOnUiThread { status.value = s } }, { m -> runOnUiThread { log.add(0, m) } })
        setContent { Screen() }
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        i.getStringExtra(Intent.EXTRA_TEXT)?.let { link.sendClip(it) }
        i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { link.sendFile(it) }
    }

    @Composable
    private fun Screen() {
        val prefs = remember { getSharedPreferences("eco", MODE_PRIVATE) }
        var host by remember { mutableStateOf(prefs.getString("host", "") ?: "") }
        var code by remember { mutableStateOf("") }
        var clip by remember { mutableStateOf("") }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u -> u?.let { link.sendFile(it) } }

        MaterialTheme(colorScheme = darkColorScheme(primary = Red, background = Color.Black, surface = Color.Black)) {
            Column(
                Modifier.fillMaxSize().background(Color(0xF2000000)).systemBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Red, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Label("Nothing Eco", 24.sp)
                    Spacer(Modifier.weight(1f))
                    Label(status.value, 13.sp, if (status.value == "Connected") Red else Color.Gray)
                }
                Glass("Connect to PC") {
                    OutlinedTextField(host, { host = it }, label = { Label("PC address, e.g. 192.168.1.5:8765", 11.sp, Color.Gray) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(code, { code = it }, label = { Label("Pairing code", 11.sp, Color.Gray) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Btn("Connect") { prefs.edit().putString("host", host).apply(); link.connect(host, code) }
                }
                Glass("Clipboard") {
                    OutlinedTextField(clip, { clip = it }, label = { Label("Text to send", 11.sp, Color.Gray) }, modifier = Modifier.fillMaxWidth())
                    Btn("Send to PC") { link.sendClip(clip) }
                    Label("Text from your PC lands on this phone's clipboard automatically. Share any text to Nothing Eco to send it.", 11.sp, Color.Gray)
                }
                Glass("Files") {
                    Btn("Choose a file to send") { pick.launch("*/*") }
                    Label("You can also share photos and videos to Nothing Eco from any app.", 11.sp, Color.Gray)
                }
                Glass("Activity") {
                    if (log.isEmpty()) Label("Nothing yet. Connect to your PC to start.", 11.sp, Color.Gray)
                    log.take(8).forEach { Label(it, 12.sp, Color.LightGray) }
                }
            }
        }
    }
}

@Composable
private fun Label(t: String, size: TextUnit, color: Color = Color.White) =
    Text(t, color = color, fontSize = size, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)

@Composable
private fun Btn(t: String, onClick: () -> Unit) =
    Button(onClick, colors = ButtonDefaults.buttonColors(containerColor = Red), shape = RoundedCornerShape(50)) { Label(t, 13.sp) }

@Composable
private fun Glass(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label(title, 12.sp, Color.Gray)
        content()
    }
}
