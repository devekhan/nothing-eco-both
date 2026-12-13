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
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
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
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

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
        enableEdgeToEdge()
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
                Modifier.fillMaxSize().background(Color(0xF2000000)).systemBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Red, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Label("Nothing Eco", 24.sp)
                    Spacer(Modifier.weight(1f))
                    Label(state, 13.sp, if (state == "Connected") Red else Color.Gray)
                }
                Glass("Connect to PC") {
                    Btn("Scan QR code") { scan() }
                    Label("Open Nothing Eco on your PC and scan the code in its window. Pairing is saved, so you only do this once.", 11.sp, Color.Gray)
                    OutlinedTextField(host, { host = it }, label = { Label("Or enter the PC address, e.g. 192.168.1.5:8765", 11.sp, Color.Gray) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(code, { code = it }, label = { Label("Pairing code", 11.sp, Color.Gray) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Connect") { link.pair(host, code, "") }
                        Btn("Disconnect") { link.disconnect() }
                    }
                }
                Glass("Notifications") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label("Show phone notifications on my PC", 12.sp) }
                        Switch(link.mirror.value, { link.setMirror(it) })
                    }
                    if (!notifOk.value) {
                        Label("Allow notification access so Nothing Eco can see them. If Android says Restricted setting, open App info for Nothing Eco, tap the three dots, choose Allow restricted settings, then try again.", 11.sp, Color.Gray)
                        Btn("Allow notification access") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    } else {
                        Label("Ready. You can dismiss and reply from your PC.", 11.sp, Color.Gray)
                    }
                }
                Glass("Text messages") {
                    if (!smsOk.value) {
                        Label("Allow SMS and contacts access to read and send text messages from your PC. RCS chats in Google Messages do not appear here, but you can reply to them from the PC's Notifications tab.", 11.sp, Color.Gray)
                        Btn("Allow SMS access") {
                            smsPerm.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS))
                        }
                    } else {
                        Label("Ready.", 11.sp, Color.Gray)
                    }
                }
                Glass("Phone screen on PC") {
                    Label("Show this phone's screen in the Phone screen tab on your PC. Android asks for permission each time. Choose Entire screen.", 11.sp, Color.Gray)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn("Share screen") { projLauncher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()) }
                        Btn("Stop") { ScreenService.stop() }
                    }
                    if (!ctlOk.value) {
                        Label("To tap and type on the phone from your PC, turn on Nothing Eco remote control in Accessibility settings. If Android says Restricted setting, use Allow restricted settings in App info first.", 11.sp, Color.Gray)
                        Btn("Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    } else {
                        Label("Remote control is on.", 11.sp, Color.Gray)
                    }
                }
                Glass("Headphones") {
                    if (!btOk.value) {
                        Label("Allow Bluetooth access so your PC can show which headphones are connected to this phone and their battery.", 11.sp, Color.Gray)
                        Btn("Allow Bluetooth access") { btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT) }
                    } else {
                        Label("Ready. Open the Headphones tab on your PC.", 11.sp, Color.Gray)
                    }
                }
                Glass("Calls") {
                    if (!phoneOk.value) {
                        Label("Allow phone access to see incoming calls on your PC and answer or decline from there. Call audio stays on your phone or your Nothing Headphone.", 11.sp, Color.Gray)
                        Btn("Allow phone access") {
                            phonePerm.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS))
                        }
                    } else {
                        Label("Ready. Calls pop up on your PC while it is connected.", 11.sp, Color.Gray)
                    }
                }
                Glass("Auto-send copied text") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Label("Send what I copy to my PC", 12.sp) }
                        Switch(link.autoSend.value, { link.setAuto(it) })
                    }
                    if (!overlayOk.value) {
                        Label("Android only lets an app read the clipboard while it has focus. Allow display over other apps so Nothing Eco can do that for a split second after each copy.", 11.sp, Color.Gray)
                        Btn("Allow display over other apps") {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                    } else {
                        Label("Ready. Android shows a small pasted-from-clipboard message each time.", 11.sp, Color.Gray)
                    }
                    Label("You can also select text in any app and tap Send to PC in the selection menu.", 11.sp, Color.Gray)
                }
                Glass("Clipboard") {
                    OutlinedTextField(clip, { clip = it }, label = { Label("Text to send", 11.sp, Color.Gray) }, modifier = Modifier.fillMaxWidth())
                    Btn("Send to PC") { link.sendClip(clip) }
                    Label("Text you copy on your PC lands on this phone's clipboard automatically. Share any text to Nothing Eco to send it.", 11.sp, Color.Gray)
                }
                Glass("Files") {
                    Btn("Choose photos and videos") { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                    Btn("Choose files") { pickFiles.launch("*/*") }
                    Label("Select as many as you like. You can also select several photos or videos in your gallery and share them to Nothing Eco. Keep the app open until a big batch finishes. Files dropped on the PC window arrive in Downloads/Nothing Eco.", 11.sp, Color.Gray)
                }
                Glass("Activity") {
                    if (link.log.isEmpty()) Label("Nothing yet. Scan the QR code on your PC to start.", 11.sp, Color.Gray)
                    link.log.take(8).forEach { Label(it, 12.sp, Color.LightGray) }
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
