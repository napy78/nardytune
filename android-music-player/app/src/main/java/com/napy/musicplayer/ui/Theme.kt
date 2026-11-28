package com.napy.musicplayer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Palette sobria: antracite/grafite, blu acciaio e accento rame. Nomi invariati (Violet=primario, Pink=accento caldo, Cyan=accento freddo).
val Bg = Color(0xFF0B0E13)
val Surface1 = Color(0xFF1A2029)
val Surface2 = Color(0xFF262F3B)
val Border = Color(0xFF4A5666)
val Violet = Color(0xFF6FA0D8)
val Pink = Color(0xFFD9893B)
val Cyan = Color(0xFF8FC3E8)
val TextDim = Color(0xFFC3CCD8)

val AccentBrush = Brush.linearGradient(listOf(Color(0xFF2F5F94), Color(0xFFC4772E)))
val BgBrush = Brush.verticalGradient(listOf(Color(0xFF1B2634), Bg, Color(0xFF07090C)))

@Composable
fun NapyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Violet, secondary = Pink, tertiary = Cyan,
            background = Bg, surface = Surface1, onSurface = Color.White, onBackground = Color.White
        ),
        content = content
    )
}
