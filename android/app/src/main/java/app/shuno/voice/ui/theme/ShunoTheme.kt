package app.shuno.voice.ui.theme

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
import app.shuno.voice.R
import java.util.Locale

val AnekBangla = FontFamily(
    Font(R.font.anek_bangla, FontWeight.Normal),
    Font(R.font.anek_bangla, FontWeight.Medium),
    Font(R.font.anek_bangla, FontWeight.SemiBold),
    Font(R.font.anek_bangla, FontWeight.Bold),
)

val NotoSansBengali = FontFamily(
    Font(R.font.noto_sans_bengali, FontWeight.Normal),
    Font(R.font.noto_sans_bengali, FontWeight.Medium),
    Font(R.font.noto_sans_bengali, FontWeight.SemiBold),
    Font(R.font.noto_sans_bengali, FontWeight.Bold),
)

@Immutable
data class ShunoColors(
    val bg: Color,
    val surface: Color,
    val ink: Color,
    val soft: Color,
    val line: Color,
    val green: Color,
    val onGreen: Color,
    val tint: Color,
    val red: Color,
    val onRed: Color,
    val gold: Color,
    val onGold: Color,
    val scrim: Color,
    val isDark: Boolean,
)

val LightShunoColors = ShunoColors(
    bg = Color(0xFFF5F8F6),
    surface = Color(0xFFFFFFFF),
    ink = Color(0xFF10231D),
    soft = Color(0xFF52665E),
    line = Color(0xFFDCE5E0),
    green = Color(0xFF0B6B52),
    onGreen = Color(0xFFFFFFFF),
    tint = Color(0xFFE1EFE9),
    red = Color(0xFFD92D3A),
    onRed = Color(0xFFFFFFFF),
    gold = Color(0xFFF0B429),
    onGold = Color(0xFF10231D),
    scrim = Color(0x7310231D),
    isDark = false,
)

val DarkShunoColors = ShunoColors(
    bg = Color(0xFF0B1512),
    surface = Color(0xFF13211C),
    ink = Color(0xFFE6F0EB),
    soft = Color(0xFF9BB0A7),
    line = Color(0xFF24352E),
    green = Color(0xFF4CC9A0),
    onGreen = Color(0xFF06231A),
    tint = Color(0xFF16332A),
    red = Color(0xFFFF6B70),
    onRed = Color(0xFF2B0508),
    gold = Color(0xFFF6C65B),
    onGold = Color(0xFF10231D),
    scrim = Color(0x99000000),
    isDark = true,
)

val LocalShunoColors = staticCompositionLocalOf { LightShunoColors }
val LocalIsBangla = staticCompositionLocalOf { true }

val ShunoTypography = Typography(
    displayLarge = TextStyle(fontFamily = AnekBangla, fontWeight = FontWeight.SemiBold, fontSize = 60.sp, lineHeight = 64.sp),
    headlineLarge = TextStyle(fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 35.sp),
    headlineMedium = TextStyle(fontFamily = AnekBangla, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    bodyLarge = TextStyle(fontFamily = NotoSansBengali, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 30.6.sp),
    bodyMedium = TextStyle(fontFamily = NotoSansBengali, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodySmall = TextStyle(fontFamily = NotoSansBengali, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = NotoSansBengali, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    labelMedium = TextStyle(fontFamily = NotoSansBengali, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontFamily = NotoSansBengali, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
)

fun resolveIsBangla(appLanguage: String): Boolean {
    return when (appLanguage) {
        "bn" -> true
        "en" -> false
        else -> {
            val loc = Locale.getDefault()
            loc.language.equals("bn", ignoreCase = true) || loc.country.equals("BD", ignoreCase = true)
        }
    }
}

@Composable
fun t(bn: String, en: String): String = if (LocalIsBangla.current) bn else en

@Composable
fun n(s: String): String = if (LocalIsBangla.current) toBanglaDigits(s) else s

fun toBanglaDigits(s: String): String {
    val sb = StringBuilder(s.length)
    for (c in s) {
        if (c in '0'..'9') sb.append(('০'.code + (c - '0')).toChar()) else sb.append(c)
    }
    return sb.toString()
}

fun formatDuration(ms: Long, isBangla: Boolean): String {
    val totalSecs = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSecs / 3600L
    val m = (totalSecs % 3600L) / 60L
    val s = totalSecs % 60L
    val raw = when {
        h > 0 -> if (isBangla) "$h ঘণ্টা $m মিনিট" else "$h h $m min"
        m > 0 -> if (isBangla) "$m মিনিট" else "$m min"
        else -> if (isBangla) "$s সেকেন্ড" else "$s s"
    }
    return if (isBangla) toBanglaDigits(raw) else raw
}

fun formatTimer(ms: Long, isBangla: Boolean): String {
    val totalSecs = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSecs / 3600L
    val m = (totalSecs % 3600L) / 60L
    val s = totalSecs % 60L
    val raw = if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
    return if (isBangla) toBanglaDigits(raw) else raw
}

@Composable
fun ShunoTheme(
    themeMode: String = "system",
    appLanguage: String = "system",
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val colors = if (dark) DarkShunoColors else LightShunoColors
    val isBn = resolveIsBangla(appLanguage)

    val m3Scheme = if (dark) {
        darkColorScheme(
            background = colors.bg,
            surface = colors.surface,
            primary = colors.green,
            onPrimary = colors.onGreen,
            onBackground = colors.ink,
            onSurface = colors.ink,
            error = colors.red,
            onError = colors.onRed,
        )
    } else {
        lightColorScheme(
            background = colors.bg,
            surface = colors.surface,
            primary = colors.green,
            onPrimary = colors.onGreen,
            onBackground = colors.ink,
            onSurface = colors.ink,
            error = colors.red,
            onError = colors.onRed,
        )
    }

    CompositionLocalProvider(
        LocalShunoColors provides colors,
        LocalIsBangla provides isBn,
    ) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = ShunoTypography,
            content = content,
        )
    }
}
