package com.sagot.quiz.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sagot.quiz.AppViewModel
import com.sagot.quiz.R
import com.sagot.quiz.Screen
import com.sagot.quiz.net.PlayerClient
import kotlin.math.ceil

@Composable
fun PlayerFlow(vm: AppViewModel) {
    val ui by vm.player.state.collectAsState()
    KeepScreenOn()
    Box(Modifier.fillMaxSize()) {
        when (ui.phase) {
            PlayerClient.Phase.IDLE -> JoiningQuizScreen(vm, ui)
            PlayerClient.Phase.LOBBY -> WaitingScreen(vm, ui)
            PlayerClient.Phase.QUESTION -> PlayerQuestionScreen(vm, ui)
            PlayerClient.Phase.ANSWERED -> FeedbackScreen(ui)
            PlayerClient.Phase.FINAL -> FinalResultScreen(vm, ui)
            PlayerClient.Phase.ENDED -> EndedScreen(vm)
        }
        if (ui.phase != PlayerClient.Phase.IDLE) {
            ConnectionBanner(vm, ui)
        }
    }
}

@Composable
private fun ConnectionBanner(vm: AppViewModel, ui: PlayerClient.Ui) {
    if (ui.link == PlayerClient.Link.CONNECTED) return
    val lost = ui.link == PlayerClient.Link.LOST
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Top) {
        Spacer(Modifier.height(36.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(if (lost) Color(0xFFFDE8E8) else C.Cream)
                .padding(16.dp)
        ) {
            if (lost) {
                Text("Host unreachable", fontWeight = FontWeight.Bold, color = C.Red, fontSize = 17.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "We couldn't reach the host. Your score is saved. Check you're still on the host's Wi-Fi, then retry.",
                    color = C.Ink,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("Retry", onClick = { vm.player.retry() }, Modifier.weight(1f), height = 44.dp)
                    BigButton("Leave", onClick = { vm.leavePlayer() }, Modifier.weight(1f), style = BtnStyle.Danger, height = 44.dp)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp, color = C.Navy)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Reconnecting…", fontWeight = FontWeight.Bold, color = C.Ink)
                        Text("Hang on. Your nickname keeps your spot and score.", color = C.Ink, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

// ====================================================================== joining transition

@Composable
fun JoiningQuizScreen(vm: AppViewModel, ui: PlayerClient.Ui) {
    val inkDark = Color(0xFF1A1E36)
    val mutedSlate = Color(0xFF64748B)
    val buttonBlue = Color(0xFF3366A8)

    LightScreen(
        title = "",
        onBack = { vm.leavePlayer() },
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
        Text(
            text = "Joining the quiz...",
            fontSize = 30.sp,
            fontWeight = FontWeight.ExtraBold,
            color = inkDark
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Connecting to the host. Keep this screen open while we save your place.",
            fontSize = 14.sp,
            color = mutedSlate,
            lineHeight = 20.sp
        )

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
                    text = ui.quiz.ifBlank { "Sagot Live Quiz" },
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
                    text = ui.hostAddress.replace(":", " : "),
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
                Text(ui.session, color = inkDark, fontWeight = FontWeight.Bold, fontSize = 14.sp)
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
            text = "Joining as ${ui.nick}",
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
}

// ====================================================================== waiting room

@Composable
fun WaitingScreen(vm: AppViewModel, ui: PlayerClient.Ui) {
    DarkScreen {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Chip(
                if (ui.link == PlayerClient.Link.CONNECTED) "Connected" else "Offline",
                Color.White.copy(alpha = 0.14f),
                if (ui.link == PlayerClient.Link.CONNECTED) Color(0xFFB7F5D6) else Color(0xFFFFD08A),
                dot = true
            )
            Spacer(Modifier.weight(1f))
            Text("Session ${ui.session}", color = Color(0xFFBFD3F5), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    modifier = Modifier.size(150.dp),
                    strokeWidth = 8.dp,
                    color = Color(0xFF6FA8FF),
                    trackColor = Color.White.copy(alpha = 0.08f)
                )
                Box(Modifier.size(110.dp).clip(CircleShape).background(C.Yellow), contentAlignment = Alignment.Center) {
                    Text(
                        ui.nick.take(1).uppercase(),
                        fontSize = 52.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = C.NavyDeep
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            Text("You're in, ${ui.nick}", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text("Waiting for the host to start the quiz.", color = Color(0xFFBFD3F5), fontSize = 15.sp)
        }
        Spacer(Modifier.weight(1f))
        InfoPill("Quiz", ui.quiz.ifBlank { "—" })
        Spacer(Modifier.height(10.dp))
        InfoPill("Players in lobby", "${ui.lobbyCount}")
        Spacer(Modifier.height(24.dp))
        BigButton("Leave session", onClick = { vm.leavePlayer() }, style = BtnStyle.Danger)
    }
}

@Composable
private fun InfoPill(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.14f)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(value, color = Color.White, fontWeight = FontWeight.Bold)
    }
}

// ====================================================================== live question

@Composable
fun PlayerQuestionScreen(vm: AppViewModel, ui: PlayerClient.Ui) {
    val q = ui.question ?: return
    val left = rememberRemainingMs(q.deadline)
    val secs = ceil(left / 1000.0).toInt()

    DarkScreen {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Question ${q.index + 1} of ${q.total}",
                color = Color(0xFFBFD3F5),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Chip("${q.limitSec} sec", Color.White.copy(alpha = 0.14f), Color.White)
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(C.Yellow), contentAlignment = Alignment.Center) {
                Text("$secs", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = C.NavyDeep)
            }
            Spacer(Modifier.width(16.dp))
            LinearProgressIndicator(
                progress = { (left / (q.limitSec * 1000f)).coerceIn(0f, 1f) },
                modifier = Modifier.weight(1f).height(10.dp).clip(CircleShape),
                color = C.Yellow,
                trackColor = Color.White.copy(alpha = 0.18f)
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(q.text, color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 31.sp)
        Spacer(Modifier.height(20.dp))
        q.choices.forEachIndexed { i, choice ->
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFFF2F6FD))
                    .clickable { vm.player.answer(i) }
                    .padding(horizontal = 14.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LetterBadge(('A' + i).toString(), C.Choice[i], 38.dp)
                Spacer(Modifier.width(14.dp))
                Text(choice, color = C.Navy, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

// ====================================================================== answer feedback

@Composable
fun FeedbackScreen(ui: PlayerClient.Ui) {
    val r = ui.result
    val q = ui.question
    DarkScreen {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Question ${ui.qIndex + 1} of ${ui.qTotal}",
                color = Color(0xFFB7F5D6),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Chip(
                if (r?.closed == true) "Question closed" else "Answer received",
                Color.White.copy(alpha = 0.14f),
                Color.White
            )
        }
        Spacer(Modifier.weight(1f))

        if (r == null) {
            // answer sent, waiting for the host's verdict
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(56.dp), color = C.Yellow, strokeWidth = 6.dp)
                Spacer(Modifier.height(20.dp))
                Text("Answer locked in", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(4.dp))
                Text("Waiting for the host…", color = Color(0xFFBFD3F5))
            }
        } else {
            val good = r.correct
            val expired = r.timedOut
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(104.dp).clip(CircleShape).background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (good) Icons.Filled.Check else Icons.Filled.Close,
                        null,
                        tint = if (good) C.Green else C.Red,
                        modifier = Modifier.size(64.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(if (good) "🎉 ✨ 🎊" else if (expired) "⏰" else "💭", fontSize = 28.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        good -> "Congratulations!"
                        expired -> "Time's up"
                        else -> "Not quite"
                    },
                    color = Color.White,
                    fontSize = 36.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                if (good) {
                    Text("You got", color = Color(0xFFBFD3F5))
                    Text("+${fmt(r.points)} points", color = C.Yellow, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Answered in ${"%.1f".format(r.timeMs / 1000.0)} seconds",
                        color = Color(0xFFBFD3F5),
                        fontSize = 14.sp
                    )
                } else {
                    Text(
                        if (expired) "You didn't answer in time." else "That wasn't the right answer.",
                        color = Color(0xFFBFD3F5)
                    )
                    if (r.closed && q != null && r.correctIndex in q.choices.indices) {
                        Spacer(Modifier.height(10.dp))
                        Text("Correct answer", color = Color(0xFFBFD3F5), fontSize = 13.sp)
                        Text(
                            "${'A' + r.correctIndex}. ${q.choices[r.correctIndex]}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            StatPill("🏆", "Your place", "${ordinal(r.place)} of ${r.players}")
            Spacer(Modifier.height(10.dp))
            StatPill("⭐", "Total score", fmt(r.score))
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFFBFD3F5))
            Spacer(Modifier.width(8.dp))
            Text("Waiting for the next question…", color = Color(0xFFBFD3F5), fontSize = 14.sp)
        }
    }
}

@Composable
private fun StatPill(emoji: String, label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(emoji, fontSize = 22.sp)
        Spacer(Modifier.width(12.dp))
        Text(label, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(value, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
    }
}

// ====================================================================== final result

@Composable
fun FinalResultScreen(vm: AppViewModel, ui: PlayerClient.Ui) {
    val ctx = LocalContext.current
    val f = ui.final ?: return

    LightScreen(
        title = "",
        onBack = null,
        bottom = {
            BigButton("Back to home", onClick = { vm.leavePlayer() })
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f).padding(top = 6.dp)) {
                Text(ui.quiz, color = C.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("Quiz complete", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = C.Ink)
            }
            Canvas(modifier = Modifier.size(62.dp)) {
                val rayColor = Color(0xFFFBBF24)
                val stroke = 5.5.dp.toPx()
                val rays = listOf(
                    Offset(0.18f, 0.58f) to Offset(0.32f, 0.14f),
                    Offset(0.28f, 0.66f) to Offset(0.62f, 0.24f),
                    Offset(0.34f, 0.78f) to Offset(0.84f, 0.52f),
                    Offset(0.34f, 0.90f) to Offset(0.92f, 0.88f)
                )
                rays.forEach { (start, end) ->
                    drawLine(
                        color = rayColor,
                        start = Offset(size.width * start.x, size.height * start.y),
                        end = Offset(size.width * end.x, size.height * end.y),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color(0xFF20376A)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.sagot_trophy),
                contentDescription = "Trophy",
                modifier = Modifier.size(116.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text("${ui.nick}, you finished", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                ordinal(f.place),
                color = C.Yellow,
                fontSize = 54.sp,
                fontWeight = FontWeight.Black,
                lineHeight = 58.sp
            )
            Text("of ${f.players} players", color = Color(0xFFD6E2F8), fontSize = 14.sp)
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.22f)))
            Spacer(Modifier.height(14.dp))
            Text("${fmt(f.score)} points", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        }

        Spacer(Modifier.height(18.dp))

        ActionRow(
            title = "Host your own quiz",
            sub = "Great for reports and presentations",
            onClick = { vm.leavePlayer(Screen.MyQuizzes) }
        )

        Spacer(Modifier.height(12.dp))

        SmsActionRow(
            title = "Get my score by SMS",
            sub = "Optional · uses carrier SMS, not mobile data",
            onClick = {
                val text = "Sagot Quiz (${ui.quiz}): ${ui.nick} finished ${ordinal(f.place)} of ${f.players} with ${fmt(f.score)} points!"
                val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).apply {
                    putExtra("sms_body", text)
                }
                ctx.startActivity(Intent.createChooser(smsIntent, "Get my score by SMS"))
            }
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ActionRow(
    title: String,
    sub: String,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Filled.Dns
) {
    Row(
        Modifier.fillMaxWidth().clip(CircleShape).background(Color.White).border(1.2.dp, C.Border, CircleShape)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(C.Yellow), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = C.Ink, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = C.Ink)
            Text(sub, color = C.Muted, fontSize = 12.sp)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color(0xFF20376A))
    }
}

@Composable
private fun SmsActionRow(
    title: String,
    sub: String,
    onClick: () -> Unit
) {
    val dashStroke = Stroke(
        width = 3f,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
    )
    Row(
        Modifier.fillMaxWidth()
            .clip(CircleShape)
            .background(Color.White)
            .clickable(onClick = onClick)
            .drawBehind {
                drawRoundRect(
                    color = Color(0xFFCBD5E1),
                    style = dashStroke,
                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                )
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Color(0xFFEEF2FF)), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.Chat, null, tint = Color(0xFF4338CA), modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = C.Ink)
            Text(sub, color = C.Muted, fontSize = 12.sp)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color(0xFF20376A))
    }
}

// ====================================================================== session ended by host

@Composable
fun EndedScreen(vm: AppViewModel) {
    LightScreen(
        title = "",
        onBack = null,
        bottom = { BigButton("Back to home", onClick = { vm.leavePlayer() }) }
    ) {
        Spacer(Modifier.height(80.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("👋", fontSize = 64.sp)
            Spacer(Modifier.height(12.dp))
            Text("Session ended", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = C.Ink)
            Spacer(Modifier.height(6.dp))
            Text("The host closed this session.", color = C.Muted, textAlign = TextAlign.Center)
        }
    }
}
