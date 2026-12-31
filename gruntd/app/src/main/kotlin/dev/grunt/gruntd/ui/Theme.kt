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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.R

/**
 * The Chirpy theme, structured the way OpenCode's UI kit structures its themes.
 *
 * Values come from the design library's `chirpy/tokens.css`. The organisation
 * follows `@opencode-ai/ui`'s theme model: a small **semantic** palette
 * (`neutral`, `ink`, `primary`, `accent`, `success`, `warning`, `error`) rather
 * than a long list of named colours, so a theme is a mapping and components
 * reference roles rather than hues. That is what makes a second theme a data
 * change rather than an edit to every call site.
 *
 * The concrete role mapping for Chirpy:
 *
 * | Role | Chirpy token | Used for |
 * | --- | --- | --- |
 * | neutral | `--bg` | the canvas |
 * | ink | `--ink` | primary text |
 * | primary | `--accent` | links, the focused nav row, actions |
 * | accent | `--accent-ink` | pressed and subdued accents |
 * | success | `--ok` | reachable, approved |
 * | warning | `--warn` | unreachable-by-config, the auto-approve banner |
 * | error | (Chirpy has none) | denied, failed |
 */

// ------------------------------------------------------------------ palettes

/**
 * One theme is a mapping from semantic roles to concrete colours.
 *
 * Cardinality is deliberately small: seven roles. A component that needs an
 * eighth is usually reaching for a hue it should not have.
 */
data class Palette(
    val neutral: Color,
    val ink: Color,
    val inkSoft: Color,
    val muted: Color,
    val surface: Color,
    val surface2: Color,
    val line: Color,
    val primary: Color,
    val accent: Color,
    val onPrimary: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val isDark: Boolean,
)

/**
 * Chirpy dark. The style's own scheme, and the default.
 *
 * `--warn` is `#ffa500` and `--ok` is `#2bcc2b`, straight from the tokens.
 * Chirpy has no error colour because a notebook has nothing to fail; `#f28b82`
 * is added here and matches the palette's weight rather than shouting.
 */
val ChirpyDark = Palette(
    neutral = Color(0xFF1B1B1E),
    ink = Color(0xFFCCCCCC),
    inkSoft = Color(0xFFAFB0B1),
    muted = Color(0xFF868686),
    surface = Color(0xFF1E1E1E),
    surface2 = Color(0xFF252526),
    line = Color(0xFF2C2D2D),
    primary = Color(0xFF8AB4F8),
    accent = Color(0xFF526C96),
    onPrimary = Color(0xFF16181D),
    success = Color(0xFF2BCC2B),
    warning = Color(0xFFFFA500),
    error = Color(0xFFF28B82),
    isDark = true,
)

/**
 * Chirpy light.
 *
 * The style is dark-first and its own light scheme was left out upstream, so
 * this is derived: the surface steps invert, and the accent darkens so it still
 * reads as a link against paper rather than glowing.
 */
val ChirpyLight = Palette(
    neutral = Color(0xFFFAFAF9),
    ink = Color(0xFF1F1F21),
    inkSoft = Color(0xFF3C3C3F),
    muted = Color(0xFF6E6E71),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF2F2F1),
    line = Color(0xFFE2E2E0),
    primary = Color(0xFF2F5FA8),
    accent = Color(0xFF1E4275),
    onPrimary = Color(0xFFF7F8FA),
    success = Color(0xFF1B7F1B),
    warning = Color(0xFF9A5B00),
    error = Color(0xFFB3261E),
    isDark = false,
)

// --------------------------------------------------------------- app metrics

/**
 * The style's spacing and shape scale, as a composition local.
 *
 * Separate from the palette so a component that takes only colours does not
 * carry the whole theme, which keeps previews cheap.
 */
data class GruntTokens(
    val palette: Palette,
) {
    /** Promotes the palette's roles so call sites read `t.ink`, not `t.palette.ink`. */
    val bg get() = palette.neutral
    val surface get() = palette.surface
    val surface2 get() = palette.surface2
    val ink get() = palette.ink
    val inkSoft get() = palette.inkSoft
    val muted get() = palette.muted
    val line get() = palette.line
    val accent get() = palette.primary
    val accentInk get() = palette.accent
    val onAccent get() = palette.onPrimary
    val ok get() = palette.success
    val warn get() = palette.warning
    val danger get() = palette.error
    val isDark get() = palette.isDark

    /** `--border`: a hairline. */
    val hairline = 1.dp

    /** `--radius` / `--radius-lg`. */
    val radius = 6.dp
    val radiusLg = 10.dp

    /**
     * Card elevation.
     *
     * `STYLE.md` forbids the *blurred glow* shadow of the web token, but a
     * completely flat card on a near-black canvas reads as an outline rather
     * than a surface. A shallow Material elevation adds the depth without the
     * glow: 2dp is enough to lift the card off the canvas at this contrast,
     * and the hairline border stays so the edge is still crisp.
     */
    val cardElevation = 2.dp

    /** Interactive rows sit slightly higher than static cards. */
    val rowElevation = 1.dp

    /** The `--s1`..`--s8` space scale. */
    val s1 = 4.dp
    val s2 = 8.dp
    val s3 = 12.dp
    val s4 = 16.dp
    val s5 = 24.dp
    val s6 = 40.dp
    val s7 = 64.dp

    /**
     * `--t-display` is `clamp(32px, 4vw, 56px)`. `vw` is meaningless on a
     * phone, so it pins to the lower bound.
     */
    val tDisplay = 32.sp
}

val LocalGruntTokens = staticCompositionLocalOf { GruntTokens(ChirpyDark) }

// -------------------------------------------------------------------- type

/**
 * AnnotationMono, the style's face.
 *
 * The upstream family is a Nerd Font build; these files are subsetted to the
 * glyphs the app can actually display, which is roughly 48 KB per weight rather
 * than 1.5 MB. See `res/font/annotation_mono.xml`.
 */
val AnnotationMono = FontFamily(
    Font(R.font.annotation_mono_regular, FontWeight.Normal),
    Font(R.font.annotation_mono_medium, FontWeight.Medium),
    Font(R.font.annotation_mono_bold, FontWeight.Bold),
)

/**
 * One face throughout, per the style.
 *
 * Mono reads wider than a sans, so the scale is tighter than a typical Android
 * type scale would be at the same nominal size. It is set a step larger than
 * the first pass: mono at 13sp is noticeably harder to read than sans at 13sp,
 * and the earlier scale was tuned as if they were equivalent.
 */
private val GruntTypography = Typography(
    displayLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 36.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 30.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 24.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 20.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 17.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 17.sp),
    bodyMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 15.sp),
    bodySmall = TextStyle(fontFamily = AnnotationMono, fontSize = 16.sp),
    labelLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 15.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 16.sp),
    labelSmall = TextStyle(fontFamily = AnnotationMono, fontSize = 16.sp, fontWeight = FontWeight.Medium),
)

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
 * The theme.
 *
 * `mode` defaults to following the system, but the style is dark-first and the
 * app is used in the dark, so [ThemeMode.DARK] is what most people will pick.
 */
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
    val palette = if (dark) ChirpyDark else ChirpyLight

    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = palette.primary,
        onPrimary = palette.onPrimary,
        background = palette.neutral,
        onBackground = palette.ink,
        surface = palette.surface,
        onSurface = palette.ink,
        surfaceVariant = palette.surface2,
        onSurfaceVariant = palette.inkSoft,
        outline = palette.line,
        outlineVariant = palette.line,
        error = palette.error,
        onError = palette.onPrimary,
    )

    CompositionLocalProvider(LocalGruntTokens provides GruntTokens(palette)) {
        MaterialTheme(colorScheme = scheme, typography = GruntTypography, content = content)
    }
}
