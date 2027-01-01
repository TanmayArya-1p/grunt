package me.onetincan.grunt.ui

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
import me.onetincan.grunt.R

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
 * The reference palette's `--muted` (`#868686`) is used sparingly: on a phone
 * at arm's length it reads as disabled rather than secondary. Most text that
 * would be muted on the web is `inkSoft` here, and hierarchy comes from weight
 * and size instead. `muted` is kept for genuinely de-emphasised metadata like
 * timestamps, where a lower contrast is the point.
 */
val ChirpyDark = Palette(
    neutral = Color(0xFF17171A),
    ink = Color(0xFFF2F2F2),
    inkSoft = Color(0xFFD4D5D7),
    muted = Color(0xFF9A9A9E),
    surface = Color(0xFF1E1E22),
    surface2 = Color(0xFF27272C),
    line = Color(0xFF34343A),
    primary = Color(0xFF8AB4F8),
    accent = Color(0xFF5B7FC7),
    onPrimary = Color(0xFF14161A),
    success = Color(0xFF4ADE80),
    warning = Color(0xFFFBBF24),
    error = Color(0xFFF87171),
    isDark = true,
)

/**
 * Chirpy light.
 *
 * The style is dark-first; this is derived so the surface steps invert and the
 * accent darkens enough to still read as a link against paper.
 */
val ChirpyLight = Palette(
    neutral = Color(0xFFF7F7F6),
    ink = Color(0xFF141416),
    inkSoft = Color(0xFF35353A),
    muted = Color(0xFF6A6A70),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF0F0EE),
    line = Color(0xFFDCDCDA),
    primary = Color(0xFF2456A0),
    accent = Color(0xFF16386B),
    onPrimary = Color(0xFFFFFFFF),
    success = Color(0xFF15803D),
    warning = Color(0xFF8A5300),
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
     * 2dp was invisible: on a near-black canvas a shadow has almost nothing to
     * darken, so it has to be both larger and accompanied by a lighter surface
     * and a stronger border. The combination is what reads as depth, not the
     * elevation number alone.
     */
    val cardElevation = 6.dp

    /** Interactive rows sit slightly higher than static cards. */
    val rowElevation = 3.dp

    /** Sheets, dialogs and anything that floats above the page. */
    val floatingElevation = 12.dp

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
 * Mono reads wider than a sans, so a mono scale looks smaller than the same
 * nominal size in a sans. This is set a further step up again: the target is
 * comfortable reading at arm's length, which for mono is around 16sp for body
 * text rather than the 14sp a sans would use.
 *
 * Every style carries at least `SemiBold`. AnnotationMono's regular weight is
 * thin on a phone screen at these sizes, and the app is meant to read as
 * emphatic rather than delicate, so the lightest weight used anywhere is
 * Medium and body text is SemiBold.
 */
private val GruntTypography = Typography(
    displayLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 40.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 34.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 26.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 22.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 19.sp, fontWeight = FontWeight.Bold),
    bodyLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodySmall = TextStyle(fontFamily = AnnotationMono, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    labelLarge = TextStyle(fontFamily = AnnotationMono, fontSize = 16.sp, fontWeight = FontWeight.Bold),
    labelMedium = TextStyle(fontFamily = AnnotationMono, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontFamily = AnnotationMono, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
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
