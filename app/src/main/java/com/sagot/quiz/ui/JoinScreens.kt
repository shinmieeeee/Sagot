package com.sagot.quiz.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.sagot.quiz.AppViewModel
import com.sagot.quiz.R
import com.sagot.quiz.net.NetUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// ====================================================================== scan QR (camera)

@Composable
fun ScanScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by remember { mutableStateOf(false) }
    var onWifi by remember { mutableStateOf(NetUtil.isOnWifi(ctx)) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var showManual by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        asked = true
    }
    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) {
        while (true) {
            onWifi = NetUtil.isOnWifi(ctx)
            delay(2000)
        }
    }

    fun openSettings(action: String, withPackage: Boolean = false) {
        try {
            val i = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (withPackage) i.data = Uri.fromParts("package", ctx.packageName, null)
            ctx.startActivity(i)
        } catch (_: Exception) {
        }
    }

    LightScreen(
        title = "Join a quiz",
        onBack = { vm.back() },
        bottom = {
            BigButton("Enter address manually", onClick = { showManual = true }, style = BtnStyle.Soft, icon = Icons.Filled.Edit)
        }
    ) {
        // Wi-Fi status
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (onWifi) C.Mint else C.Cream).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (onWifi) Icons.Filled.Wifi else Icons.Filled.WifiOff,
                null,
                tint = if (onWifi) C.GreenDark else Color(0xFF5C3B00)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                if (onWifi) "Connected to Wi-Fi" else "Not on Wi-Fi. Join the host's hotspot or classroom Wi-Fi first.",
                color = if (onWifi) C.GreenDark else Color(0xFF5C3B00),
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            if (!onWifi) {
                TextButton(onClick = { openSettings(Settings.ACTION_WIFI_SETTINGS) }) { Text("Wi-Fi settings") }
            }
        }
        Spacer(Modifier.height(14.dp))

        // Camera viewfinder
        Box(
            Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(28.dp)).background(C.Navy),
            contentAlignment = Alignment.Center
        ) {
            if (granted) {
                CameraPreview(
                    onCode = { raw ->
                        val normalized = if (raw.startsWith("http://") || raw.startsWith("https://")) {
                            val u = Uri.parse(raw)
                            val h = u.host.orEmpty()
                            val p = if (u.port > 0) u.port else 8080
                            val s = u.getQueryParameter("s").orEmpty()
                            val q = u.getQueryParameter("q").orEmpty()
                            "sagot://join?h=$h&p=$p&s=$s&q=${Uri.encode(q)}"
                        } else {
                            raw
                        }
                        if (!vm.onScanned(normalized)) {
                            scanError = "That's not a Sagot quiz code. Scan the code on the host's screen."
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                ScanOverlay()
            } else {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("📷", fontSize = 44.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("Camera permission needed", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Sagot uses the camera only to scan the host's QR code.",
                        color = Color(0xFFBFD3F5),
                        textAlign = TextAlign.Center,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    BigButton("Allow camera", onClick = { launcher.launch(Manifest.permission.CAMERA) }, style = BtnStyle.White, height = 44.dp)
                    if (asked) {
                        Spacer(Modifier.height(8.dp))
                        BigButton(
                            "Open app settings",
                            onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, withPackage = true) },
                            style = BtnStyle.Soft,
                            height = 44.dp
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (scanError != null) {
            Text(
                scanError!!,
                color = C.Red,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Text(
                "Point the camera at the QR code on the host's screen.",
                color = C.Muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (showManual) {
        ManualJoinDialog(
            onDismiss = { showManual = false },
            onJoin = { addr, code ->
                if (vm.manualTarget(addr, code)) showManual = false
            }
        )
    }
}

@Composable
private fun ManualJoinDialog(onDismiss: () -> Unit, onJoin: (String, String) -> Unit) {
    var addr by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enter host details", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Shown under the QR code on the host's screen.", color = C.Muted, fontSize = 14.sp)
                OutlinedTextField(
                    value = addr,
                    onValueChange = { addr = it.trim() },
                    label = { Text("Address, e.g. 192.168.43.1:8080") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase().take(10) },
                    label = { Text("Session, e.g. SG-4821") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onJoin(addr, code) }, enabled = addr.isNotBlank() && code.isNotBlank()) {
                Text("Continue", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Corner brackets + a sweeping scan line over the viewfinder. */
@Composable
private fun ScanOverlay() {
    val t = rememberInfiniteTransition(label = "scan")
    val y by t.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Reverse),
        label = "line"
    )
    Canvas(Modifier.fillMaxSize()) {
        val inset = size.width * 0.18f
        val len = size.width * 0.14f
        val stroke = Stroke(width = 8f, cap = StrokeCap.Round)
        val l = inset
        val r = size.width - inset
        val top = size.height * 0.18f
        val bot = size.height * 0.82f
        val c = Color.White
        // top-left
        drawLine(c, Offset(l, top), Offset(l + len, top), stroke.width, stroke.cap)
        drawLine(c, Offset(l, top), Offset(l, top + len), stroke.width, stroke.cap)
        // top-right
        drawLine(c, Offset(r, top), Offset(r - len, top), stroke.width, stroke.cap)
        drawLine(c, Offset(r, top), Offset(r, top + len), stroke.width, stroke.cap)
        // bottom-left
        drawLine(c, Offset(l, bot), Offset(l + len, bot), stroke.width, stroke.cap)
        drawLine(c, Offset(l, bot), Offset(l, bot - len), stroke.width, stroke.cap)
        // bottom-right
        drawLine(c, Offset(r, bot), Offset(r - len, bot), stroke.width, stroke.cap)
        drawLine(c, Offset(r, bot), Offset(r, bot - len), stroke.width, stroke.cap)
        // scan line
        val ly = top + (bot - top) * ((y - 0.2f) / 0.6f)
        drawLine(Color(0xFFFFB400), Offset(l + 12f, ly), Offset(r - 12f, ly), 4f, StrokeCap.Round)
    }
}

@Composable
private fun CameraPreview(onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
    }
    val providerHolder = remember { arrayOfNulls<ProcessCameraProvider>(1) }

    DisposableEffect(Unit) {
        onDispose {
            providerHolder[0]?.unbindAll()
            executor.shutdown()
            scanner.close()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { c ->
            val previewView = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val provider = future.get()
                providerHolder[0] = provider
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy -> analyze(proxy, scanner, onCode) }
                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(c))
            previewView
        }
    )
}

@OptIn(ExperimentalGetImage::class)
private fun analyze(proxy: ImageProxy, scanner: BarcodeScanner, onCode: (String) -> Unit) {
    val media = proxy.image
    if (media == null) {
        proxy.close()
        return
    }
    val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
    scanner.process(image)
        .addOnSuccessListener { codes ->
            codes.firstNotNullOfOrNull { it.rawValue }?.let(onCode)
        }
        .addOnCompleteListener { proxy.close() }
}

// ====================================================================== nickname & connecting

@Composable
fun NicknameScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val target = vm.joinTarget ?: return
    var nick by remember { mutableStateOf(vm.nickname) }
    var fetchedQuizTitle by remember(target.host, target.port, target.session) {
        mutableStateOf(target.quiz)
    }

    // Bind HTTP fetch to Wi-Fi so it resolves the real quiz title even without internet
    LaunchedEffect(target.host, target.port, target.session) {
        if (fetchedQuizTitle.isBlank()) {
            val title = withContext(Dispatchers.IO) {
                try {
                    val url = URL("http://${target.host}:${target.port}/api/state")
                    val wifi = NetUtil.wifiNetwork(ctx)
                    val conn = ((wifi?.openConnection(url) ?: url.openConnection()) as HttpURLConnection).apply {
                        connectTimeout = 2500
                        readTimeout = 2500
                    }
                    conn.inputStream.bufferedReader().use { reader ->
                        val json = JSONObject(reader.readText())
                        json.optString("quiz", "")
                    }
                } catch (_: Exception) {
                    ""
                }
            }
            if (title.isNotBlank()) {
                fetchedQuizTitle = title
            }
        }
    }

    val displayQuizTitle = fetchedQuizTitle.ifBlank { "Session ${target.session}" }

    // While connecting to the host, display the dedicated "Joining the quiz..." screen
    if (vm.joining) {
        val inkDark = Color(0xFF1A1E36)
        val mutedSlate = Color(0xFF64748B)
        val buttonBlue = Color(0xFF3366A8)

        LightScreen(
            title = "",
            onBack = { vm.back() },
            bottom = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFDCE8F5)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Connecting...",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = mutedSlate
                    )
                }
            }
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Image(
                    painter = painterResource(id = R.drawable.sagot_logo),
                    contentDescription = "Sagot",
                    modifier = Modifier.height(64.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Joining the quiz...",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = inkDark,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Connecting to the host. Keep this screen open while we save your place.",
                    fontSize = 14.sp,
                    color = mutedSlate,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White)
                    .border(1.dp, C.Border, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE6EEF9)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = inkDark,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "QUIZ",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = inkDark
                    )
                    Text(
                        text = displayQuizTitle,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkDark
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White)
                    .border(1.dp, C.Border, RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Host address", color = mutedSlate, fontSize = 14.sp)
                    Text(
                        text = "${target.host} : ${target.port}",
                        color = inkDark,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFEEF2F6)))
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Session", color = mutedSlate, fontSize = 14.sp)
                    Text(target.session, color = inkDark, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }

            Spacer(Modifier.height(20.dp))

            LinearProgressIndicator(
                progress = { 0.38f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(CircleShape),
                color = buttonBlue,
                trackColor = Color(0xFFDCE6F5)
            )

            Spacer(Modifier.height(18.dp))

            Text(
                text = "Joining as ${nick.trim()}",
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold,
                color = inkDark
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "This usually takes a few seconds. Your phone must stay on the host's Wi-Fi.",
                fontSize = 13.sp,
                color = mutedSlate,
                lineHeight = 18.sp
            )
        }
        return
    }

    val errorText = when (vm.joinError) {
        null -> null
        "taken" -> "That nickname is already in use. Pick another one."
        "full" -> "This quiz is full (20 players)."
        "started" -> "This quiz already started. New players can't join now."
        "session" -> "That session isn't running on this host anymore. Scan the latest code."
        "nick" -> "Please enter a nickname."
        else -> "Couldn't reach the host. Check you're on the host's Wi-Fi or hotspot, then try again."
    }

    LightScreen(
        title = "",
        onBack = { vm.back() },
        bottom = {
            BigButton(
                "Join quiz",
                onClick = { vm.join(nick) },
                enabled = nick.isNotBlank() && !vm.joining
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.sagot_logo),
                contentDescription = "Sagot",
                modifier = Modifier.height(64.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Almost in.",
                fontSize = 36.sp,
                fontWeight = FontWeight.ExtraBold,
                color = C.Ink,
                textAlign = TextAlign.Center
            )
            Text(
                text = "You are joining a session on the host's network.",
                color = C.Muted,
                fontSize = 15.sp,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(16.dp))

        AppCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(C.LightBlue), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.School, null, tint = C.Ink)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("QUIZ", color = C.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(
                        displayQuizTitle,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = C.Ink
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            DetailRow("Host address", "${target.host} : ${target.port}")
            Spacer(Modifier.height(8.dp))
            DetailRow("Session", target.session)
        }

        Spacer(Modifier.height(18.dp))
        Text("Your nickname", color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = nick,
            onValueChange = { nick = it.take(16) },
            singleLine = true,
            isError = errorText != null,
            leadingIcon = { Icon(Icons.Filled.Person, null) },
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("e.g. Ayesha") }
        )
        if (errorText != null) {
            Spacer(Modifier.height(6.dp))
            Text(errorText, color = C.Red, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        } else {
            Spacer(Modifier.height(6.dp))
            Text(
                "Your nickname saves your spot and score if your signal drops.",
                color = C.Muted,
                fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = C.Muted, modifier = Modifier.weight(1f))
        Text(value, fontWeight = FontWeight.Bold, color = C.Ink)
    }
}
