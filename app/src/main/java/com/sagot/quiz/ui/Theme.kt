package com.sagot.quiz.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object C {
    val Navy = Color(0xFF1F3A70)
    val NavyDeep = Color(0xFF172B55)
    val NavySoft = Color(0xFF2C4A86)
    val Blue = Color(0xFF3566A8)
    val Bg = Color(0xFFF4F7FD)
    val LightBlue = Color(0xFFDCE9F5)
    val Yellow = Color(0xFFFFB400)
    val Cream = Color(0xFFFFF3CD)
    val Green = Color(0xFF16A34A)
    val GreenDark = Color(0xFF065F46)
    val Mint = Color(0xFFD1FAE5)
    val Red = Color(0xFFC62828)
    val RedSoft = Color(0xFFD97B7B)
    val Ink = Color(0xFF14183E)
    val Muted = Color(0xFF5B6478)
    val Border = Color(0xFFD9E2F1)

    /** A, B, C, D answer colours. */
    val Choice = listOf(Color(0xFF1D4ED8), Color(0xFFB45309), Color(0xFF0F766E), Color(0xFF7E22CE))
}

@Composable
fun SagotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = C.Blue,
            onPrimary = Color.White,
            background = C.Bg,
            surface = Color.White,
            onSurface = C.Ink,
            error = C.Red
        ),
        content = content
    )
}
