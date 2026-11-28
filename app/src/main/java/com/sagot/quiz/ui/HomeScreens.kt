package com.sagot.quiz.ui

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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sagot.quiz.AppViewModel
import com.sagot.quiz.Screen
import com.sagot.quiz.data.Quiz

@Composable
fun HomeScreen(vm: AppViewModel) {
    StatusBarIcons(true)
    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFFE3ECFA), C.Bg)))
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.weight(0.7f))
        SagotLogo()
        Spacer(Modifier.height(16.dp))
        Text(
            "Live classroom quizzes that run on your local network. No internet needed.",
            color = C.Muted,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Spacer(Modifier.weight(1f))
        ModeCard(
            title = "Host a quiz",
            sub = "Your phone becomes the quiz server.",
            icon = Icons.Filled.Dns,
            filled = true,
            onClick = { vm.go(Screen.MyQuizzes) }
        )
        Spacer(Modifier.height(14.dp))
        ModeCard(
            title = "Join a quiz",
            sub = "Scan the host's QR code with your camera.",
            icon = Icons.Filled.QrCodeScanner,
            filled = false,
            onClick = { vm.go(Screen.JoinScan) }
        )
        Spacer(Modifier.weight(1f))
        Chip("Offline mode · local Wi-Fi or hotspot only", C.Mint, C.GreenDark, dot = true)
        Spacer(Modifier.height(10.dp))
        Text(
            "Students can host too, for reports, presentations and group discussions.",
            color = C.Muted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ModeCard(title: String, sub: String, icon: ImageVector, filled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    val fg = if (filled) Color.White else C.Ink
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(if (filled) C.Navy else Color.White)
            .then(if (filled) Modifier else Modifier.border(1.5.dp, C.Blue, shape))
            .clickable(onClick = onClick)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(50.dp).clip(RoundedCornerShape(14.dp))
                .background(if (filled) Color.White.copy(alpha = 0.16f) else C.Yellow),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = if (filled) Color.White else C.Ink)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = fg, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = fg.copy(alpha = 0.8f), fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = fg)
    }
}

private val quizIcons = listOf(Icons.Filled.Laptop, Icons.Filled.Wifi, Icons.Filled.Groups, Icons.Filled.Science)

@Composable
fun MyQuizzesScreen(vm: AppViewModel) {
    LightScreen(
        title = "My quizzes",
        onBack = { vm.back() },
        trailing = { Chip("Offline", C.Mint, C.GreenDark, dot = true) },
        bottom = {
            BigButton("New quiz", onClick = { vm.go(Screen.Editor(null)) }, style = BtnStyle.Cream, icon = Icons.Filled.Add)
        }
    ) {
        Text("Saved on this phone. Pick one to start a session.", color = C.Muted, fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        if (vm.quizzes.isEmpty()) {
            EmptyQuizzes()
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                vm.quizzes.forEachIndexed { i, quiz ->
                    QuizCard(
                        quiz = quiz,
                        icon = quizIcons[i % quizIcons.size],
                        onStart = { vm.go(Screen.NetworkSetup(quiz.id)) },
                        onEdit = { vm.go(Screen.Editor(quiz.id)) }
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun EmptyQuizzes() {
    AppCard(Modifier.padding(top = 24.dp)) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("📝", fontSize = 44.sp)
            Spacer(Modifier.height(8.dp))
            Text("No quizzes yet", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = C.Ink)
            Spacer(Modifier.height(4.dp))
            Text(
                "Create your first quiz, then start a session so players can join.",
                color = C.Muted,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun QuizCard(quiz: Quiz, icon: ImageVector, onStart: () -> Unit, onEdit: () -> Unit) {
    AppCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(54.dp).clip(CircleShape).background(C.LightBlue), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = C.Ink, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(quiz.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = C.Ink)
                    Text(
                        "${quiz.questions.size} questions · ${quiz.secondsPerQuestion} sec per question",
                        color = C.Muted,
                        fontSize = 13.sp
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("Start session", onStart, Modifier.weight(1.6f), height = 42.dp)
                BigButton("Edit", onEdit, Modifier.weight(1f), style = BtnStyle.Soft, height = 42.dp)
            }
        }
    }
}