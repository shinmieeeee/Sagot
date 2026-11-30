package com.sagot.quiz.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.sagot.quiz.AppViewModel
import com.sagot.quiz.R
import com.sagot.quiz.net.HostSession
import com.sagot.quiz.net.NetUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

// ====================================================================== network setup

@Composable
fun NetworkSetupScreen(vm: AppViewModel, quizId: String) {
    val ctx = LocalContext.current
    val quiz = vm.quizzes.firstOrNull { it.id == quizId }
    var mode by remember { mutableIntStateOf(0) } // 0 hotspot, 1 existing Wi-Fi
    var address by remember { mutableStateOf<String?>(NetUtil.localIpv4()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            address = withContext(Dispatchers.IO) { NetUtil.localIpv4() }
            delay(2000)
        }
    }

    val create = {
        error = when (vm.createSession(quizId)) {
            null -> null
            "no_network" -> "No local network found. Turn on your hotspot or connect to Wi-Fi first."
            "port" -> "Couldn't open a port for the quiz server. Close other hosting apps and try again."
            else -> "Couldn't start the session."
        }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { create() }

    fun onCreateClick() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            create()
        }
    }

    fun openSettings() {
        val action = if (mode == 0) Settings.ACTION_WIRELESS_SETTINGS else Settings.ACTION_WIFI_SETTINGS
        try {
            ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    LightScreen(
        title = "Start session",
        onBack = { vm.back() },
        bottom = {
            BigButton("Create session", onClick = { onCreateClick() }, enabled = address != null && quiz != null)
        }
    ) {
        Text(
            "${quiz?.title ?: "Quiz"}. Choose how players will connect to this phone.",
            color = C.Muted,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(12.dp))

        ModeOption(
            selected = mode == 0,
            title = "Mobile hotspot",
            sub = "Turn on this phone's hotspot. Players join it directly.",
            onClick = { mode = 0 }
        )
        Spacer(Modifier.height(10.dp))
        ModeOption(
            selected = mode == 1,
            title = "Existing Wi-Fi",
            sub = "Use the classroom router for larger groups. The network must let devices talk to each other.",
            onClick = { mode = 1 }
        )
        Spacer(Modifier.height(14.dp))

        if (address != null) {
            AppCard(color = C.LightBlue) {
                Text("HOST ADDRESS DETECTED", color = C.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Laptop, null, tint = C.Ink)
                    Spacer(Modifier.width(10.dp))
                    Text("$address : 8080", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = C.Ink)
                }
                Spacer(Modifier.height(10.dp))
                CheckLine("Connected to a local network")
                CheckLine("Server keeps running with the screen off")
                CheckLine("No mobile data or internet used")
            }
        } else {
            AppCard(color = Color(0xFFFDE8E8)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.WifiOff, null, tint = C.Red)
                    Spacer(Modifier.width(10.dp))
                    Text("No local network found", fontWeight = FontWeight.Bold, color = C.Red, fontSize = 17.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (mode == 0) "Turn on this phone's hotspot, then come back. We'll detect it automatically."
                    else "Connect to the classroom Wi-Fi, then come back. We'll detect it automatically.",
                    color = C.Ink,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(10.dp))
                BigButton(
                    if (mode == 0) "Open hotspot settings" else "Open Wi-Fi settings",
                    onClick = { openSettings() },
                    style = BtnStyle.Soft,
                    height = 44.dp
                )
            }
        }

        error?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = C.Red, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }

        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Cream).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(C.Yellow), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Lightbulb, null, tint = C.Ink, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(
                "Keep this phone charging. Hotspot hosting drains the battery quickly.",
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF5C3B00),
                fontSize = 14.sp
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ModeOption(selected: Boolean, title: String, sub: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(Color.White)
            .border(if (selected) 2.dp else 1.dp, if (selected) C.Blue else C.Border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = C.Ink)
            Text(sub, color = C.Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Filled.Wifi, null, tint = C.Blue)
        Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun CheckLine(text: String) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Check, null, tint = C.Green, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = C.Ink, fontSize = 14.sp)
    }
}

// ====================================================================== host flow switch

@Composable
fun HostFlow(vm: AppViewModel) {
    val session = vm.host ?: return
    val ui by session.ui.collectAsState()
    KeepScreenOn()
    when (ui.phase) {
        HostSession.Phase.LOBBY -> LobbyScreen(vm, session, ui)
        HostSession.Phase.QUESTION, HostSession.Phase.REVEAL -> HostQuestionScreen(session, ui)
        HostSession.Phase.LEADERBOARD -> LeaderboardScreen(vm, session, ui)
        HostSession.Phase.FINISHED -> HostResultsScreen(vm, session, ui)
    }
}

// ====================================================================== lobby + QR

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LobbyScreen(vm: AppViewModel, session: HostSession, ui: HostSession.Ui) {
    val payload = remember(session, vm.hostAddress) { session.qrPayload(vm.hostAddress) }
    val count = ui.players.size
    val full = count >= HostSession.MAX_PLAYERS

    LightScreen(
        title = "Lobby",
        onBack = { vm.back() },
        trailing = { Chip("Server running", C.Mint, C.GreenDark, dot = true) },
        bottom = {
            BigButton(
                if (ui.players.any { it.connected }) "Start quiz" else "Waiting for players…",
                onClick = { session.startQuiz() },
                enabled = ui.players.any { it.connected }
            )
            BigButton("Cancel session", onClick = { vm.confirmExit = true }, style = BtnStyle.Danger)
        }
    ) {
        Text(
            "Players: connect to this Wi-Fi, then scan",
            color = C.Muted,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.White,
                border = androidx.compose.foundation.BorderStroke(1.dp, C.Border)
            ) {
                Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    QrCode(payload, Modifier.size(220.dp))
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.clip(CircleShape).background(C.LightBlue).padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Link, null, tint = C.Navy, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("${vm.hostAddress} : ${session.port}", fontWeight = FontWeight.ExtraBold, color = C.Navy, fontSize = 17.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("${session.quiz.title} · Session ${session.sessionId}", color = C.Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Players joined", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = C.Ink, modifier = Modifier.weight(1f))
            Text(
                "$count of ${HostSession.MAX_PLAYERS}",
                color = if (full) C.Red else C.Blue,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(8.dp))
        if (count == 0) {
            AppCard {
                Text("No players yet", fontWeight = FontWeight.Bold, color = C.Ink)
                Text("Ask players to open Sagot, tap Join a quiz and scan the code above.", color = C.Muted, fontSize = 14.sp)
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ui.players.forEach { p ->
                    Surface(
                        shape = CircleShape,
                        color = Color.White,
                        border = androidx.compose.foundation.BorderStroke(1.dp, C.Border)
                    ) {
                        Text(
                            p.nick,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            color = if (p.connected) C.Ink else C.Muted.copy(alpha = 0.6f),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            if (full) {
                Spacer(Modifier.height(8.dp))
                Text("Lobby is full. No more players can join.", color = C.Red, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ====================================================================== live question (host view)

@Composable
fun HostQuestionScreen(session: HostSession, ui: HostSession.Ui) {
    val q = session.quiz.questions[ui.qIndex.coerceIn(0, session.quiz.questions.lastIndex)]
    val reveal = ui.phase == HostSession.Phase.REVEAL
    val limitMs = q.timeSec * 1000f
    val secondsLeft = ceil(ui.remainingMs / 1000.0).toInt()
    val total = ui.players.size

    DarkScreen {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Question ${ui.qIndex + 1} of ${session.quiz.questions.size}",
                color = Color(0xFFBFD3F5),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Chip("${q.timeSec} sec", Color.White.copy(alpha = 0.14f), Color.White)
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp).clip(CircleShape).background(C.Yellow), contentAlignment = Alignment.Center) {
                Text(
                    if (reveal) "✓" else "$secondsLeft",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = C.NavyDeep
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(if (reveal) "Time's up" else "Seconds left", color = Color(0xFFBFD3F5), fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { if (reveal) 0f else (ui.remainingMs / limitMs).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
                    color = C.Yellow,
                    trackColor = Color.White.copy(alpha = 0.18f)
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(q.text, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 32.sp)
        Spacer(Modifier.height(18.dp))

        q.choices.forEachIndexed { i, choice ->
            val isCorrect = i == q.correct
            val bg = when {
                !reveal -> Color(0xFFF2F6FD)
                isCorrect -> Color(0xFF2B2A7A)
                else -> Color(0xFFF2F6FD).copy(alpha = 0.35f)
            }
            val fg = if (reveal && isCorrect) Color.White else C.Navy
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(bg).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LetterBadge(('A' + i).toString(), C.Choice[i], 34.dp)
                Spacer(Modifier.width(12.dp))
                Text(choice, color = fg, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (reveal) {
                    Box(
                        Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(Color.White),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isCorrect) Icons.Filled.Check else Icons.Filled.Close,
                            null,
                            tint = if (isCorrect) C.Green else C.RedSoft,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        Spacer(Modifier.height(6.dp))
        Row {
            Text("Answers received", color = Color(0xFFBFD3F5), fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text("${ui.answered} of $total", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { if (total == 0) 0f else ui.answered / total.toFloat() },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.18f)
        )
        Spacer(Modifier.weight(1f))
        if (reveal) {
            BigButton("Show leaderboard", onClick = { session.showLeaderboard() }, style = BtnStyle.Cream)
        } else {
            BigButton("Close question early", onClick = { session.closeQuestionNow() }, style = BtnStyle.Cream)
        }
    }
}

// ====================================================================== leaderboard

@Composable
fun LeaderboardScreen(vm: AppViewModel, session: HostSession, ui: HostSession.Ui) {
    val ranked = ui.ranked
    val last = ui.qIndex + 1 >= session.quiz.questions.size
    val shown = ranked.take(5)

    LightScreen(
        title = "",
        onBack = null,
        bottom = {
            if (last) {
                BigButton("View results", onClick = { session.finish() })
                BigButton("End session", onClick = { vm.confirmExit = true }, style = BtnStyle.Danger)
            } else {
                BigButton("Next question", onClick = { session.nextQuestion() })
                BigButton("End session", onClick = { vm.confirmExit = true }, style = BtnStyle.Danger)
            }
        }
    ) {
        // Top navigation row: "< Question X of Y · Standings"
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { vm.back() },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBackIos,
                    contentDescription = "Back",
                    tint = C.Ink,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Question ${ui.qIndex + 1} of ${session.quiz.questions.size} · Standings",
                color = C.Muted,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        Spacer(Modifier.height(10.dp))

        // Header: Trophy icon on left + "Leaderboard" & subtitle on right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.sagot_trophy),
                contentDescription = "Trophy",
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Leaderboard",
                    fontSize = 32.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = C.Ink,
                    lineHeight = 36.sp
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Ranked by correct answers, then response speed",
                    color = C.Muted,
                    fontSize = 13.sp,
                    lineHeight = 17.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Ranked player rows (top 5)
        shown.forEachIndexed { i, p ->
            val first = i == 0
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (first) C.Cream else Color.White)
                    .border(1.dp, if (first) C.Cream else C.Border, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LetterBadge("${i + 1}", if (first) C.Yellow else C.LightBlue, 32.dp, C.Ink)
                Spacer(Modifier.width(12.dp))
                Text(p.nick, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = C.Ink)
                if (p.rejoined) {
                    Spacer(Modifier.width(8.dp))
                    Chip("Rejoined", C.LightBlue, C.Navy)
                }
                Spacer(Modifier.weight(1f))
                Text(fmt(p.score), fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = C.Ink)
            }
            Spacer(Modifier.height(10.dp))
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = "Showing top ${shown.size} of ${ranked.size} players",
            color = C.Muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
    }
}

// ====================================================================== results + CSV

@Composable
fun HostResultsScreen(vm: AppViewModel, session: HostSession, ui: HostSession.Ui) {
    val ctx = LocalContext.current
    val ranked = ui.ranked
    val totalQ = session.quiz.questions.size
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            try {
                val stream = ctx.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("No stream")
                stream.use { it.write(session.csv().toByteArray(Charsets.UTF_8)) }
                status = "Results saved."
                failed = false
            } catch (e: Exception) {
                status = "Couldn't save the CSV. Please try again."
                failed = true
            }
        }
    }

    val avgCorrect = if (ranked.isEmpty()) 0 else (ranked.sumOf { it.correct }.toDouble() / ranked.size).roundToInt()

    LightScreen(
        title = "",
        onBack = null,
        bottom = {
            status?.let {
                Text(
                    it,
                    color = if (failed) C.Red else C.GreenDark,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
            BigButton(
                if (failed) "Try export again" else "Export results as CSV",
                onClick = { launcher.launch("sagot-${session.sessionId}-results.csv") },
                icon = Icons.Filled.Download
            )
            BigButton("Done", onClick = { vm.endHost() }, style = BtnStyle.Soft)
        }
    ) {
        // Top navigation row: "< Session summary"
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { vm.back() },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBackIos,
                    contentDescription = "Back",
                    tint = C.Ink,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Session summary",
                color = C.Muted,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        Spacer(Modifier.height(6.dp))

        // Header: "Quiz complete" + Confetti & sagot_trophy
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Quiz complete",
                fontSize = 36.sp,
                fontWeight = FontWeight.ExtraBold,
                color = C.Ink,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp),
                contentAlignment = Alignment.Center
            ) {
                ConfettiBackdrop(modifier = Modifier.fillMaxSize())
                Image(
                    painter = painterResource(id = R.drawable.sagot_trophy),
                    contentDescription = "Trophy",
                    modifier = Modifier.size(124.dp)
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // Score Summary Card: "You scored" / "8/10" / "Good Job!" (centered) + Shooting Star
        AppCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "You scored",
                    color = C.Navy,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "$avgCorrect/$totalQ",
                    color = C.Navy,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 40.sp,
                    lineHeight = 44.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Good Job!",
                        color = C.Navy,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center
                    )
                    Box(modifier = Modifier.offset(x = 72.dp)) {
                        ShootingStarBadge()
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Leaderboard Standings Card with dividers
        AppCard {
            if (ranked.isEmpty()) {
                Text("No players took part.", color = C.Muted)
            }
            ranked.forEachIndexed { i, p ->
                if (i > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        thickness = 1.dp,
                        color = C.Border.copy(alpha = 0.7f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when (i) {
                            0 -> "🥇"
                            1 -> "🥈"
                            2 -> "🥉"
                            else -> "${i + 1}."
                        },
                        fontSize = 24.sp,
                        modifier = Modifier.width(38.dp)
                    )
                    Text(
                        text = p.nick,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = C.Ink,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = fmt(p.score),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp,
                        color = C.Ink
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ConfettiBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val gold = Color(0xFFFFB400)
        val blue = Color(0xFF2B5B9E)
        val teal = Color(0xFF14B8A6)
        val coral = Color(0xFFF9735B)

        data class Piece(val rx: Float, val ry: Float, val wDp: Float, val hDp: Float, val angle: Float, val color: Color, val isDot: Boolean = false)

        val pieces = listOf(
            // Left cluster
            Piece(0.24f, 0.14f, 11f, 6f, -25f, teal),
            Piece(0.15f, 0.28f, 12f, 6f, 65f, gold),
            Piece(0.30f, 0.24f, 5f, 5f, 0f, blue, isDot = true),
            Piece(0.14f, 0.50f, 12f, 6f, -18f, blue),
            Piece(0.11f, 0.70f, 5f, 5f, 0f, coral, isDot = true),
            Piece(0.18f, 0.78f, 8f, 6f, 35f, gold),
            Piece(0.27f, 0.85f, 11f, 6f, -35f, blue),
            Piece(0.12f, 0.92f, 12f, 6f, 55f, teal),
            Piece(0.23f, 0.96f, 8f, 6f, -15f, coral),
            // Right cluster
            Piece(0.75f, 0.14f, 11f, 6f, 20f, blue),
            Piece(0.84f, 0.24f, 12f, 6f, 68f, gold),
            Piece(0.92f, 0.25f, 4f, 4f, 0f, teal, isDot = true),
            Piece(0.80f, 0.48f, 12f, 6f, -22f, teal),
            Piece(0.89f, 0.52f, 11f, 6f, 15f, coral),
            Piece(0.86f, 0.66f, 5f, 5f, 0f, blue, isDot = true),
            Piece(0.89f, 0.76f, 7f, 6f, 30f, gold),
            Piece(0.76f, 0.94f, 11f, 6f, -20f, coral),
            Piece(0.84f, 0.88f, 12f, 6f, 65f, blue),
            Piece(0.91f, 0.94f, 8f, 6f, 40f, teal)
        )

        pieces.forEach { p ->
            val cx = w * p.rx
            val cy = h * p.ry
            if (p.isDot) {
                drawCircle(color = p.color, radius = p.wDp.dp.toPx() / 2f, center = Offset(cx, cy))
            } else {
                rotate(degrees = p.angle, pivot = Offset(cx, cy)) {
                    val pw = p.wDp.dp.toPx()
                    val ph = p.hDp.dp.toPx()
                    drawRect(
                        color = p.color,
                        topLeft = Offset(cx - pw / 2f, cy - ph / 2f),
                        size = Size(pw, ph)
                    )
                }
            }
        }
    }
}

@Composable
private fun ShootingStarBadge() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("⭐", fontSize = 15.sp)
        Spacer(Modifier.width(2.dp))
        Canvas(modifier = Modifier.size(width = 34.dp, height = 16.dp)) {
            val trailColor = Color(0xFFE5A91A)
            val p1 = Path().apply {
                moveTo(0f, size.height * 0.45f)
                quadraticBezierTo(size.width * 0.45f, size.height * 0.75f, size.width, size.height * 0.35f)
            }
            val p2 = Path().apply {
                moveTo(2.dp.toPx(), size.height * 0.80f)
                quadraticBezierTo(size.width * 0.50f, size.height * 1.05f, size.width * 0.92f, size.height * 0.65f)
            }
            drawPath(p1, color = trailColor, style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round))
            drawPath(p2, color = trailColor, style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun StatBlock(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = C.Navy)
        Text(label, color = C.Muted, fontSize = 13.sp)
    }
}
