package com.wimwave.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.wimwave.R

/** A silver receiver in daylight, the same receiver in a dim room. Only the dial glass glows. */
@Immutable
data class Finish(
    val faceplate: Color, val raised: Color, val line: Color, val ink: Color, val quiet: Color,
    val glassTop: Color, val glassBottom: Color, val glow: Color, val lettering: Color,
    val red: Color, val onRed: Color, val pointer: Color, val blue: Color,
)

private val Day = Finish(
    faceplate = Color(0xFFE3E6E8), raised = Color(0xFFF4F6F7), line = Color(0xFFC6CCD0), ink = Color(0xFF1A2328), quiet = Color(0xFF515E66),
    glassTop = Color(0xFF0E4C77), glassBottom = Color(0xFF0B3C60), glow = Color(0xFF2A93CC), lettering = Color(0xFFE2F5FF),
    red = Color(0xFFC93420), onRed = Color.White, pointer = Color(0xFFFF5A42), blue = Color(0xFF0E5C8F),
)
private val Night = Finish(
    faceplate = Color(0xFF1D2529), raised = Color(0xFF283237), line = Color(0xFF3B474D), ink = Color(0xFFE9EFF1), quiet = Color(0xFFA5B4BB),
    glassTop = Color(0xFF0C3F63), glassBottom = Color(0xFF082C47), glow = Color(0xFF2FA0DC), lettering = Color(0xFFE2F5FF),
    red = Color(0xFFD23F2A), onRed = Color.White, pointer = Color(0xFFFF5A42), blue = Color(0xFF7CC9F2),
)

val LocalFinish = staticCompositionLocalOf { Day }

val Barlow = FontFamily(Font(R.font.barlow_regular, FontWeight.Normal), Font(R.font.barlow_medium, FontWeight.Medium), Font(R.font.barlow_semibold, FontWeight.SemiBold))
val DialFace = FontFamily(Font(R.font.barlow_condensed_medium, FontWeight.Medium))

object Type {
    val title = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 35.sp, letterSpacing = (-0.3).sp)
    val heading = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp)
    val item = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 22.sp)
    val body = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 25.sp)
    val small = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp)
    val button = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 22.sp)
    val dial = TextStyle(fontFamily = DialFace, fontWeight = FontWeight.Medium)
}

@Composable
fun WimwaveTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val f = if (dark) Night else Day
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = f.blue, onPrimary = f.raised, background = f.faceplate, onBackground = f.ink, surface = f.faceplate, onSurface = f.ink,
        surfaceVariant = f.raised, onSurfaceVariant = f.quiet, outline = f.quiet, outlineVariant = f.line, error = f.red, onError = f.onRed,
        surfaceContainerLow = f.faceplate, surfaceContainer = f.raised, surfaceContainerHigh = f.raised, surfaceContainerHighest = f.line,
        secondaryContainer = f.line, onSecondaryContainer = f.ink,
    )
    val type = Typography().run { copy(bodyLarge = Type.body, bodyMedium = Type.small, bodySmall = Type.small, labelLarge = Type.item, titleLarge = Type.heading, headlineSmall = Type.heading) }
    CompositionLocalProvider(LocalFinish provides f) { MaterialTheme(scheme, typography = type, content = content) }
}
