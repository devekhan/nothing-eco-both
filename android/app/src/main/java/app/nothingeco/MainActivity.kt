package app.nothingeco

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

private val Ink = Color.Black
private val Cream = Color(0xFFFFF4D6)
private val Yellow = Color(0xFFFFD93D)
private val Pink = Color(0xFFFF8AC2)
private val Blue = Color(0xFF6EC1FF)
private val Green = Color(0xFF7CF0A8)
private val Orange = Color(0xFFFF9F43)
private val Lilac = Color(0xFFC3A6FF)
private val Red = Color(0xFFD71921)

class MainActivity : ComponentActivity() {
    private lateinit var link: Link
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
            statusBarStyle = SystemBarStyle.light(clear, clear),
            navigationBarStyle = SystemBarStyle.light(clear, clear),
        )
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

        MaterialTheme(colorScheme = lightColorScheme(primary = Ink)) {
            Column(
                Modifier.fillMaxSize().background(Cream).systemBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.background(Ink).padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Label("NOTHING ECO", 20.sp, Color.White, true)
                    }
                    Spacer(Modifier.weight(1f))
                    Tag(state.uppercase(), if (state == "Connected") Green else Color.White)
                }
                Glass("Connect to PC", Yellow) {
                    Btn("Scan QR code", primary = true) { scan() }
                    Label("Open Nothing Eco on your PC and scan the code in its window. Pairing is saved, so you only do this once.", 12.sp)
                    Field(host, { host = it }, "PC address, e.g. 192.168.1.5:8765")
                    Field(code, { code = it }, "Pairing code")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Connect") { link.pair(host, code, "") }
                        Btn("Disconnect") { link.disconnect() }
                    }
                }
                Glass("Notifications", Blue) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label("Show phone notifications on my PC", 13.sp, Ink, true) }
                        Toggle(link.mirror.value) { link.setMirror(it) }
                    }
                    if (!notifOk.value) {
                        Label("Allow notification access so Nothing Eco can see them. If Android says Restricted setting, open App info for Nothing Eco, tap the three dots, choose Allow restricted settings, then try again.", 12.sp)
                        Btn("Allow notification access", primary = true) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    } else {
                        Label("Ready. You can dismiss and reply from your PC.", 12.sp)
                    }
                }
                Glass("Text messages", Green) {
                    if (!smsOk.value) {
                        Label("Allow SMS and contacts access to read and send text messages from your PC. RCS chats in Google Messages do not appear here, but you can reply to them from the PC's Notifications tab.", 12.sp)
                        Btn("Allow SMS access", primary = true) {
                            smsPerm.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS))
                        }
                    } else {
                        Label("Ready.", 12.sp)
                    }
                }
                Glass("Phone screen on PC", Lilac) {
                    Label("Show this phone's screen in the Phone screen tab on your PC. Android asks for permission each time. Choose Entire screen.", 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Share screen", primary = true) { projLauncher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()) }
                        Btn("Stop") { ScreenService.stop() }
                    }
                    if (!ctlOk.value) {
                        Label("To tap and type on the phone from your PC, turn on Nothing Eco remote control in Accessibility settings. If Android says Restricted setting, use Allow restricted settings in App info first.", 12.sp)
                        Btn("Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    } else {
                        Label("Remote control is on.", 12.sp, Ink, true)
                    }
                }
                Glass("Headphones", Orange) {
                    if (!btOk.value) {
                        Label("Allow Bluetooth access so your PC can show which headphones are connected to this phone and their battery.", 12.sp)
                        Btn("Allow Bluetooth access", primary = true) { btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT) }
                    } else {
                        Label("Ready. Open the Headphones tab on your PC.", 12.sp)
                    }
                }
                Glass("Calls", Pink) {
                    if (!phoneOk.value) {
                        Label("Allow phone access to see incoming calls on your PC and answer or decline from there. Call audio stays on your phone or your Nothing Headphone.", 12.sp)
                        Btn("Allow phone access", primary = true) {
                            phonePerm.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS))
                        }
                    } else {
                        Label("Ready. Calls pop up on your PC while it is connected.", 12.sp)
                    }
                }
                Glass("Auto-send copied text", Yellow) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label("Send what I copy to my PC", 13.sp, Ink, true) }
                        Toggle(link.autoSend.value) { link.setAuto(it) }
                    }
                    if (!overlayOk.value) {
                        Label("Android only lets an app read the clipboard while it has focus. Allow display over other apps so Nothing Eco can do that for a split second after each copy.", 12.sp)
                        Btn("Allow display over other apps", primary = true) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                    } else {
                        Label("Ready. Android shows a small pasted-from-clipboard message each time.", 12.sp)
                    }
                    Label("You can also select text in any app and tap Send to PC in the selection menu.", 12.sp)
                }
                Glass("Clipboard", Color.White) {
                    Field(clip, { clip = it }, "Text to send", singleLine = false)
                    Btn("Send to PC", primary = true) { link.sendClip(clip) }
                    Label("Text you copy on your PC lands on this phone's clipboard automatically. Share any text to Nothing Eco to send it.", 12.sp)
                }
                Glass("Files", Green) {
                    Btn("Choose photos and videos", primary = true) { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                    Btn("Choose files") { pickFiles.launch("*/*") }
                    Label("Select as many as you like. You can also select several photos or videos in your gallery and share them to Nothing Eco. Keep the app open until a big batch finishes. Files dropped on the PC window arrive in Downloads/Nothing Eco.", 12.sp)
                }
                Glass("Activity", Color.White) {
                    if (link.log.isEmpty()) Label("Nothing yet. Scan the QR code on your PC to start.", 12.sp)
                    link.log.take(8).forEach { Label("> $it", 12.sp) }
                }
            }
        }
    }
}

// ---------- Neo-Brutalism building blocks: flat colour, thick black borders, hard offset shadows ----------

@Composable
private fun Label(t: String, size: TextUnit, color: Color = Ink, bold: Boolean = false) =
    Text(
        t, color = color, fontSize = size, fontFamily = FontFamily.Monospace,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium, lineHeight = (size.value * 1.4f).sp,
    )

@Composable
private fun Tag(t: String, bg: Color) {
    Box(Modifier.padding(end = 3.dp, bottom = 3.dp)) {
        Box(
            Modifier.drawBehind { drawRect(Ink, Offset(3.dp.toPx(), 3.dp.toPx()), size) }
                .background(bg).border(2.dp, Ink).padding(horizontal = 10.dp, vertical = 4.dp),
        ) { Label(t, 12.sp, Ink, true) }
    }
}

@Composable
private fun Btn(t: String, primary: Boolean = false, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Box(Modifier.padding(end = 4.dp, bottom = 4.dp)) {
        Box(
            Modifier
                .offset(if (pressed) 4.dp else 0.dp, if (pressed) 4.dp else 0.dp)
                .drawBehind { if (!pressed) drawRect(Ink, Offset(4.dp.toPx(), 4.dp.toPx()), size) }
                .background(if (primary) Red else Color.White)
                .border(3.dp, Ink)
                .clickable(interactionSource = src, indication = null, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) { Label(t.uppercase(), 12.sp, if (primary) Color.White else Ink, true) }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, singleLine: Boolean = true) {
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = singleLine,
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Ink),
        cursorBrush = SolidColor(Ink),
        modifier = Modifier.fillMaxWidth().background(Color.White).border(3.dp, Ink).padding(12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Label(hint, 13.sp, Color(0xFF666666))
                inner()
            }
        },
    )
}

@Composable
private fun Toggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        Modifier.size(58.dp, 32.dp).background(if (on) Green else Color.White).border(3.dp, Ink)
            .clickable { onChange(!on) }.padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(20.dp).background(Ink)) }
}

@Composable
private fun Glass(title: String, color: Color, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 6.dp)
            .drawBehind { drawRect(Ink, Offset(6.dp.toPx(), 6.dp.toPx()), size) }
            .background(color).border(3.dp, Ink).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.background(Ink).padding(horizontal = 8.dp, vertical = 3.dp)) {
            Label(title.uppercase(), 11.sp, Color.White, true)
        }
        content()
    }
}
