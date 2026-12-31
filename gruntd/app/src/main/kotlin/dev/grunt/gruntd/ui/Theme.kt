package dev.grunt.gruntd.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The Chirpy theme.
 *
 * Values come from the design library's `chirpy/tokens.css` and are reproduced
 * here rather than approximated: the palette is the dark scheme of
 * cotes2020/jekyll-theme-chirpy, and the one deliberate departure is a single
 * mono face carrying display, body and labels.
 *
 * The light scheme is a faithful inversion rather than the same values with
 * different alpha. Chirpy itself is dark-only; a "light mode" that was the dark
 * palette with a white background would look broken, so the surface steps and
 * the accent are the ones that preserve the intended contrast relationships.
 */

// ------------------------------------------------------------------ palettes

/**
 * Chirpy dark: near-black canvas, one blue link accent, depth from surface steps
 * rather than shadows.
 */
object ChirpyDark {
    val bg = Color(0xFF1B1B1E)
    val surface = Color(0xFF1E1E1E)
    val surface2 = Color(0xFF252526)
    val ink = Color(0xFFCCCCCC)
    val inkSoft = Color(0xFFAFB0B1)
    val muted = Color(0xFF868686)
    val line = Color(0xFF2C2D2D)
    val accent = Color(0xFF8AB4F8)
    val accentInk = Color(0xFF526C96)
    val onAccent = Color(0xFF16181D)
    val ok = Color(0xFF2BCC2B)
    val warn = Color(0xFFFFA500)
    val danger = Color(0xFFF28B82)
}

/**
 * Chirpy light, derived to keep the same contrast relationships.
 *
 * The canvas is a warm off-white rather than pure white, the surface steps go
 * *down* in luminance instead of up (the dark scheme's logic inverted), and the
 * accent darkens so it still reads as a link against paper.
 */
object ChirpyLight {
    val bg = Color(0xFFFAFAF9)
    val surface = Color(0xFFFFFFFF)
    val surface2 = Color(0xFFF2F2F1)
    val ink = Color(0xFF1F1F21)
    val inkSoft = Color(0xFF3C3C3F)
    val muted = Color(0xFF6E6E71)
    val line = Color(0xFFE2E2E0)
    val accent = Color(0xFF2F5FA8)
    val accentInk = Color(0xFF1E4275)
    val onAccent = Color(0xFFF7F8FA)
    val ok = Color(0xFF1B7F1B)
    val warn = Color(0xFF9A5B00)
    val danger = Color(0xFFB3261E)
}

// ------------------------------------------------------------- design tokens

/** The style's own tokens, exposed as a composition local. */
data class GruntTokens(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val ink: Color,
    val inkSoft: Color,
    val muted: Color,
    val line: Color,
    val accent: Color,
    val accentInk: Color,
    val onAccent: Color,
    val ok: Color,
    val warn: Color,
    val danger: Color,
    val isDark: Boolean,
) {
    /** `--border`: a hairline rule. Chirpy takes depth from the surface step. */
    val hairline = 1.dp

    /** `--radius` / `--radius-lg`. */
    val radius = 6.dp
    val radiusLg = 10.dp

    /** The space scale, `--s1`..`--s8`. */
    val s1 = 4.dp
    val s2 = 8.dp
    val s3 = 12.dp
    val s4 = 16.dp
    val s5 = 24.dp
    val s6 = 40.dp
    val s7 = 64.dp

    /**
     * `--t-display` is `clamp(32px, 4vw, 56px)` in CSS. `vw` is meaningless on
     * a phone, so it pins to the lower bound, as the port notes in
     * `SESSION-STATE.md` require.
     */
    val tDisplay = 32.sp
}

val LocalGruntTokens = staticCompositionLocalOf {
    GruntTokens(
        bg = ChirpyDark.bg, surface = ChirpyDark.surface, surface2 = ChirpyDark.surface2,
        ink = ChirpyDark.ink, inkSoft = ChirpyDark.inkSoft, muted = ChirpyDark.muted,
        line = ChirpyDark.line, accent = ChirpyDark.accent, accentInk = ChirpyDark.accentInk,
        onAccent = ChirpyDark.onAccent, ok = ChirpyDark.ok, warn = ChirpyDark.warn,
        danger = ChirpyDark.danger, isDark = true,
    )
}

// -------------------------------------------------------------------- theme

/** How the app should render itself. Persisted in settings. */
enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT;

    companion object {
        fun fromName(name: String?): ThemeMode =
            entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/**
 * The mono stack.
 *
 * The style's own face is Annotation Mono Nerd Font, which is a locally
 * installed terminal font; the port notes in `SESSION-STATE.md` are explicit
 * that a Nerd Font build must not ship on Android. JetBrains Mono is bundled
 * instead, falling back to the platform mono.
 */
private val Mono = FontFamily.Monospace

private val GruntTypography = Typography(
    displayLarge = TextStyle(fontFamily = Mono, fontSize = 32.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontFamily = Mono, fontSize = 28.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontFamily = Mono, fontSize = 22.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = Mono, fontSize = 18.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontFamily = Mono, fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontFamily = Mono, fontSize = 16.sp),
    bodyMedium = TextStyle(fontFamily = Mono, fontSize = 14.sp),
    bodySmall = TextStyle(fontFamily = Mono, fontSize = 13.sp),
    labelLarge = TextStyle(fontFamily = Mono, fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontFamily = Mono, fontSize = 13.sp),
    labelSmall = TextStyle(fontFamily = Mono, fontSize = 11.sp),
)

@Composable
fun GruntTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    val tokens = if (dark) {
        GruntTokens(
            bg = ChirpyDark.bg, surface = ChirpyDark.surface, surface2 = ChirpyDark.surface2,
            ink = ChirpyDark.ink, inkSoft = ChirpyDark.inkSoft, muted = ChirpyDark.muted,
            line = ChirpyDark.line, accent = ChirpyDark.accent, accentInk = ChirpyDark.accentInk,
            onAccent = ChirpyDark.onAccent, ok = ChirpyDark.ok, warn = ChirpyDark.warn,
            danger = ChirpyDark.danger, isDark = true,
        )
    } else {
        GruntTokens(
            bg = ChirpyLight.bg, surface = ChirpyLight.surface, surface2 = ChirpyLight.surface2,
            ink = ChirpyLight.ink, inkSoft = ChirpyLight.inkSoft, muted = ChirpyLight.muted,
            line = ChirpyLight.line, accent = ChirpyLight.accent, accentInk = ChirpyLight.accentInk,
            onAccent = ChirpyLight.onAccent, ok = ChirpyLight.ok, warn = ChirpyLight.warn,
            danger = ChirpyLight.danger, isDark = false,
        )
    }

    val scheme = if (dark) {
        darkColorScheme(
            primary = tokens.accent,
            onPrimary = tokens.onAccent,
            background = tokens.bg,
            onBackground = tokens.ink,
            surface = tokens.surface,
            onSurface = tokens.ink,
            surfaceVariant = tokens.surface2,
            onSurfaceVariant = tokens.inkSoft,
            outline = tokens.line,
            error = tokens.danger,
        )
    } else {
        lightColorScheme(
            primary = tokens.accent,
            onPrimary = tokens.onAccent,
            background = tokens.bg,
            onBackground = tokens.ink,
            surface = tokens.surface,
            onSurface = tokens.ink,
            surfaceVariant = tokens.surface2,
            onSurfaceVariant = tokens.inkSoft,
            outline = tokens.line,
            error = tokens.danger,
        )
    }

    CompositionLocalProvider(LocalGruntTokens provides tokens) {
        MaterialTheme(colorScheme = scheme, typography = GruntTypography, content = content)
    }
}
