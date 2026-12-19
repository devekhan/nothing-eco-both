package app.nothingeco

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.view.WindowManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

private val Red = Color(0xFFD71921)
private val Dim = Color(0xFFB4B4B4)

class MainActivity : ComponentActivity() {
    private lateinit var link: Link
    private var blurOk = false
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val overlayOk = mutableStateOf(false)
    private val notifOk = mutableStateOf(false)
    private val smsOk = mutableStateOf(false)
    private val phoneOk = mutableStateOf(false)
    private val ctlOk = mutableStateOf(false)
    private val btOk = mutableStateOf(false)
    private val btPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val phonePerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    private val smsPerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        btOk.value = Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)
        ctlOk.value = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")?.contains("$packageName/") == true
        phoneOk.value = granted(Manifest.permission.READ_PHONE_STATE) && granted(Manifest.permission.READ_CALL_LOG) &&
            granted(Manifest.permission.ANSWER_PHONE_CALLS)
        overlayOk.value = Settings.canDrawOverlays(this)
        notifOk.value = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true
        smsOk.value = checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(clear),
            navigationBarStyle = SystemBarStyle.dark(clear),
        )
        // Real glass: the system blurs whatever is behind this window (wallpaper or other apps).
        blurOk = Build.VERSION.SDK_INT >= 31 && getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled
        if (blurOk) window.setBackgroundBlurRadius(90)
        link = (application as EcoApp).link
        if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        try {
            startForegroundService(Intent(this, EcoService::class.java))
        } catch (e: Exception) {
            link.note("Could not start the background service")
        }
        link.start()
        setContent { Screen() }
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShare(i: Intent?) {
        when (i?.action) {
            Intent.ACTION_SEND -> {
                i.getStringExtra(Intent.EXTRA_TEXT)?.let { link.sendClip(it) }
                i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { link.sendFile(it) }
            }
            Intent.ACTION_SEND_MULTIPLE ->
                i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { link.sendFiles(it) }
        }
    }

    private fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let { link.pairFromQr(it) } }
            .addOnFailureListener { link.note("Scan failed: ${it.message}") }
    }

    @Composable
    private fun Screen() {
        var host by remember { mutableStateOf(link.host) }
        var code by remember { mutableStateOf(link.code) }
        var clip by remember { mutableStateOf("") }
        val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { l -> if (l.isNotEmpty()) link.sendFiles(l) }
        val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { l -> if (l.isNotEmpty()) link.sendFiles(l) }
        val state = link.status.value
        val projLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val d = r.data
            if (r.resultCode == RESULT_OK && d != null) {
                startForegroundService(Intent(this@MainActivity, ScreenService::class.java).putExtra("code", r.resultCode).putExtra("data", d))
            }
        }

        MaterialTheme(colorScheme = darkColorScheme(primary = Red, background = Color.Black, surface = Color.Black)) {
            Column(
                Modifier.fillMaxSize()
                    .background(if (blurOk) Color(0x8A000000) else Color(0xF2101010))
                    .systemBarsPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Red, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    DotText("Nothing Eco", 3.dp)
                    Spacer(Modifier.weight(1f))
                    StatusPill(state)
                }
                Glass("Connect to PC", "Pair once with a QR code. After that your phone reconnects by itself whenever your PC is on.") {
                    Btn("Scan QR code", primary = true) { scan() }
                    Label("Open Nothing Eco on your PC and scan the code in its window.", 12.sp, Dim)
                    Field(host, { host = it }, "PC address, e.g. 192.168.1.5:8765")
                    Field(code, { code = it }, "Pairing code")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Connect") { link.pair(host, code, "") }
                        Btn("Disconnect") { link.disconnect() }
                    }
                }
                Glass("Notifications", "See your phone's notifications on your PC, then dismiss them or reply from there.") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label("Show phone notifications on my PC", 13.sp, Color.White, true) }
                        Toggle(link.mirror.value) { link.setMirror(it) }
                    }
                    if (!notifOk.value) {
                        Label("Allow notification access so Nothing Eco can see them. If Android says Restricted setting, open App info for Nothing Eco, tap the three dots, choose Allow restricted settings, then try again.", 12.sp, Dim)
                        Btn("Allow notification access", primary = true) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    } else {
                        Label("Ready. You can dismiss and reply from your PC.", 12.sp, Dim)
                    }
                }
                Glass("Text messages", "Read and send SMS from your PC. RCS chats show up as notifications instead, and you can reply to those too.") {
                    if (!smsOk.value) {
                        Label("Allow SMS and contacts access to use this.", 12.sp, Dim)
                        Btn("Allow SMS access", primary = true) {
                            smsPerm.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS))
                        }
                    } else {
                        Label("Ready.", 12.sp, Dim)
                    }
                }
                Glass("Phone screen on PC", "Watch this phone on your PC and control it with the mouse and keyboard. Android asks for permission each time you share.") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Share screen", primary = true) { projLauncher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()) }
                        Btn("Stop") { ScreenService.stop() }
                    }
                    Label("Choose Entire screen when Android asks.", 12.sp, Dim)
                    if (!ctlOk.value) {
                        Label("To tap and type from your PC, turn on Nothing Eco remote control in Accessibility settings. If Android says Restricted setting, use Allow restricted settings in App info first.", 12.sp, Dim)
                        Btn("Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    } else {
                        Label("Remote control is on.", 12.sp, Color.White, true)
                    }
                }
                Glass("Headphones", "See which Bluetooth headphones are connected to this phone, and their battery, on your PC.") {
                    if (!btOk.value) {
                        Btn("Allow Bluetooth access", primary = true) { btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT) }
                    } else {
                        Label("Ready. Open the Headphones tab on your PC.", 12.sp, Dim)
                    }
                }
                Glass("Calls", "Incoming calls pop up on your PC with Answer and Decline buttons. Call audio stays on your phone or your headphones.") {
                    if (!phoneOk.value) {
                        Btn("Allow phone access", primary = true) {
                            phonePerm.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS))
                        }
                    } else {
                        Label("Ready. Calls pop up on your PC while it is connected.", 12.sp, Dim)
                    }
                }
                Glass("Find my phone", "Press Find my phone on your PC and this phone rings at full volume for 30 seconds, even on silent.") {
                    Btn("Stop ringing") { FindPhone.stop() }
                }
                Glass("Auto-send copied text", "Whatever you copy on this phone is sent to your PC without opening the app.") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label("Send what I copy to my PC", 13.sp, Color.White, true) }
                        Toggle(link.autoSend.value) { link.setAuto(it) }
                    }
                    if (!overlayOk.value) {
                        Label("Android only lets an app read the clipboard while it has focus. Allow display over other apps so Nothing Eco can do that for a split second after each copy.", 12.sp, Dim)
                        Btn("Allow display over other apps", primary = true) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                    } else {
                        Label("Ready. Android shows a small pasted-from-clipboard message each time.", 12.sp, Dim)
                    }
                    Label("You can also select text in any app and tap Send to PC in the selection menu.", 12.sp, Dim)
                }
                Glass("Clipboard", "Send text to your PC by hand. Text you copy on the PC arrives here automatically.") {
                    Field(clip, { clip = it }, "Text to send", singleLine = false)
                    Btn("Send to PC", primary = true) { link.sendClip(clip) }
                }
                Glass("Files", "Send photos, videos and files to your PC. Files you drop on the PC window arrive in Downloads/Nothing Eco.") {
                    Btn("Choose photos and videos", primary = true) { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                    Btn("Choose files") { pickFiles.launch("*/*") }
                    Label("Select as many as you like. You can also share several photos or videos to Nothing Eco from your gallery. Keep the app open until a big batch finishes.", 12.sp, Dim)
                }
                Glass("Activity", "What Nothing Eco has been doing lately.") {
                    if (link.log.isEmpty()) Label("Nothing yet. Scan the QR code on your PC to start.", 12.sp, Dim)
                    link.log.take(8).forEach { Label("> $it", 12.sp, Color.White) }
                }
            }
        }
    }
}

// ---------- Glass + Nothing building blocks ----------

private val GLYPHS: Map<Char, String> = mapOf(
    'A' to ".###.|#...#|#...#|#####|#...#|#...#|#...#",
    'B' to "####.|#...#|#...#|####.|#...#|#...#|####.",
    'C' to ".###.|#...#|#....|#....|#....|#...#|.###.",
    'D' to "####.|#...#|#...#|#...#|#...#|#...#|####.",
    'E' to "#####|#....|#....|####.|#....|#....|#####",
    'F' to "#####|#....|#....|####.|#....|#....|#....",
    'G' to ".###.|#...#|#....|#.###|#...#|#...#|.####",
    'H' to "#...#|#...#|#...#|#####|#...#|#...#|#...#",
    'I' to ".###.|..#..|..#..|..#..|..#..|..#..|.###.",
    'J' to "..###|...#.|...#.|...#.|...#.|#..#.|.##..",
    'K' to "#...#|#..#.|#.#..|##...|#.#..|#..#.|#...#",
    'L' to "#....|#....|#....|#....|#....|#....|#####",
    'M' to "#...#|##.##|#.#.#|#.#.#|#...#|#...#|#...#",
    'N' to "#...#|##..#|#.#.#|#..##|#...#|#...#|#...#",
    'O' to ".###.|#...#|#...#|#...#|#...#|#...#|.###.",
    'P' to "####.|#...#|#...#|####.|#....|#....|#....",
    'Q' to ".###.|#...#|#...#|#...#|#.#.#|#..#.|.##.#",
    'R' to "####.|#...#|#...#|####.|#.#..|#..#.|#...#",
    'S' to ".####|#....|#....|.###.|....#|....#|####.",
    'T' to "#####|..#..|..#..|..#..|..#..|..#..|..#..",
    'U' to "#...#|#...#|#...#|#...#|#...#|#...#|.###.",
    'V' to "#...#|#...#|#...#|#...#|#...#|.#.#.|..#..",
    'W' to "#...#|#...#|#...#|#.#.#|#.#.#|##.##|#...#",
    'X' to "#...#|#...#|.#.#.|..#..|.#.#.|#...#|#...#",
    'Y' to "#...#|#...#|.#.#.|..#..|..#..|..#..|..#..",
    'Z' to "#####|....#|...#.|..#..|.#...|#....|#####",
    '0' to ".###.|#...#|#..##|#.#.#|##..#|#...#|.###.",
    '1' to "..#..|.##..|..#..|..#..|..#..|..#..|.###.",
    '2' to ".###.|#...#|....#|...#.|..#..|.#...|#####",
    '3' to "####.|....#|....#|.###.|....#|....#|####.",
    '4' to "...#.|..##.|.#.#.|#..#.|#####|...#.|...#.",
    '5' to "#####|#....|####.|....#|....#|#...#|.###.",
    '6' to "..##.|.#...|#....|####.|#...#|#...#|.###.",
    '7' to "#####|....#|...#.|..#..|.#...|.#...|.#...",
    '8' to ".###.|#...#|#...#|.###.|#...#|#...#|.###.",
    '9' to ".###.|#...#|#...#|.####|....#|...#.|.##..",
    ' ' to ".....|.....|.....|.....|.....|.....|.....",
    '.' to ".....|.....|.....|.....|.....|.##..|.##..",
    ':' to ".....|.##..|.##..|.....|.##..|.##..|.....",
    '-' to ".....|.....|.....|#####|.....|.....|.....",
    '%' to "##..#|##..#|...#.|..#..|.#...|#..##|#..##",
    '+' to ".....|..#..|..#..|#####|..#..|..#..|.....",
    '!' to "..#..|..#..|..#..|..#..|..#..|.....|..#..",
    ',' to ".....|.....|.....|.....|.##..|..#..|.#...",
    '>' to "#....|.#...|..#..|...#.|..#..|.#...|#....",
    '/' to "....#|....#|...#.|..#..|.#...|#....|#....",
)

@Composable
private fun Label(t: String, size: TextUnit, color: Color = Color.White, bold: Boolean = false) =
    Text(
        t, color = color, fontSize = size, fontFamily = FontFamily.Monospace,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, lineHeight = (size.value * 1.45f).sp,
    )

/** Nothing-style dot-matrix text, drawn dot by dot so it needs no font file. */
@Composable
private fun DotText(text: String, dot: Dp, color: Color = Color.White) {
    val t = text.uppercase()
    if (t.isEmpty()) return
    Canvas(Modifier.size(dot * (t.length * 6 - 1), dot * 7)) {
        val cell = dot.toPx()
        var x = 0f
        for (ch in t) {
            val rows = (GLYPHS[ch] ?: GLYPHS[' ']!!).split('|')
            for (r in rows.indices) for (c in rows[r].indices) {
                if (rows[r][c] == '#') drawCircle(color, cell * 0.38f, Offset(x + c * cell + cell / 2, r * cell + cell / 2))
            }
            x += 6 * cell
        }
    }
}

@Composable
private fun StatusPill(state: String) {
    val on = state == "Connected"
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.clip(shape).background(Color.White.copy(alpha = 0.1f))
            .border(1.dp, Color.White.copy(alpha = 0.35f), shape).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(if (on) Red else Dim, CircleShape))
        Spacer(Modifier.width(8.dp))
        Label(state.uppercase(), 11.sp, Color.White, true)
    }
}

@Composable
private fun Btn(t: String, primary: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.clip(shape)
            .background(if (primary) Red else Color.White.copy(alpha = 0.1f))
            .border(1.dp, if (primary) Red else Color.White.copy(alpha = 0.45f), shape)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Label(t.uppercase(), 12.sp, Color.White, true) }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, singleLine: Boolean = true) {
    val shape = RoundedCornerShape(18.dp)
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = singleLine,
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Color.White),
        cursorBrush = SolidColor(Red),
        modifier = Modifier.fillMaxWidth().clip(shape).background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.3f), shape).padding(14.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Label(hint, 13.sp, Dim)
                inner()
            }
        },
    )
}

@Composable
private fun Toggle(on: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.size(56.dp, 30.dp).clip(shape).background(if (on) Red else Color.White.copy(alpha = 0.15f))
            .border(1.dp, Color.White.copy(alpha = 0.4f), shape).clickable { onChange(!on) }.padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(22.dp).background(Color.White, CircleShape)) }
}

@Composable
private fun Glass(title: String, desc: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f))))
            .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = 0.5f), Color.White.copy(alpha = 0.08f))), shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(Red, CircleShape))
            Spacer(Modifier.width(10.dp))
            DotText(title, 2.dp)
        }
        Label(desc, 12.sp, Dim)
        content()
    }
}
