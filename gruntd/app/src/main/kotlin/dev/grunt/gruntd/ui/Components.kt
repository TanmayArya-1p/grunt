package dev.grunt.gruntd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared Chirpy building blocks.
 *
 * The style's signature moves, in its own terms: hairline rules instead of
 * boxes, depth from the surface step rather than shadows, a single mono face,
 * and one accent used sparingly. Nothing here invents a color or a radius; they
 * come from [LocalGruntTokens].
 */

/**
 * A section heading with the hairline rule Chirpy uses to separate blocks.
 *
 * The rule is the separator, which is why there is no border on the container
 * above it.
 */
@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    val t = LocalGruntTokens.current
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = t.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text.uppercase(),
                color = t.muted,
                fontSize = 11.sp,
                letterSpacing = 1.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
        Box(Modifier.fillMaxWidth().height(t.hairline).background(t.line))
    }
}

/**
 * A label/value row, as used throughout Chirpy's tables.
 *
 * Values are mono and selectable-looking but read-only; the label is muted so
 * the value carries the eye.
 */
@Composable
fun LabeledRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
) {
    val t = LocalGruntTokens.current
    Row(
        modifier.fillMaxWidth().padding(vertical = t.s2),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            color = t.muted,
            fontSize = 13.sp,
            modifier = Modifier.width(112.dp),
        )
        Text(
            value,
            color = valueColor ?: t.ink,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * A pill tag. Chirpy permits tracked caps on labels, and this is where that
 * shows: the tag is small, uppercase and letter-spaced.
 */
@Composable
fun Pill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .clip(RoundedCornerShape(t.radius))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(t.radius))
            .padding(horizontal = t.s2, vertical = 2.dp),
    ) {
        Text(
            text.uppercase(),
            color = color,
            fontSize = 10.sp,
            letterSpacing = 1.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * A filled action, the one solid accent surface in the app.
 *
 * Kept to primary actions only; a screen full of these would lose the style's
 * restraint.
 */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .clip(RoundedCornerShape(t.radius))
            .background(if (enabled) t.accent else t.surface2)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = t.s4, vertical = t.s3),
    ) {
        Text(
            text,
            color = if (enabled) t.onAccent else t.muted,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** A quiet action: hairline border, no fill. */
@Composable
fun SecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color? = null,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val c = color ?: t.inkSoft
    Box(
        modifier
            .clip(RoundedCornerShape(t.radius))
            .border(1.dp, t.line, RoundedCornerShape(t.radius))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = t.s4, vertical = t.s3),
    ) {
        Text(text, color = if (enabled) c else t.muted, fontSize = 14.sp)
    }
}

/**
 * A card: surface step plus a hairline border, no shadow.
 *
 * `STYLE.md` forbids blurred shadows, and Android elevation draws differently
 * anyway, so the depth is the surface step alone.
 */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(t.radiusLg))
            .background(t.surface)
            .border(1.dp, t.line, RoundedCornerShape(t.radiusLg))
            .padding(t.s4),
    ) { content() }
}

/**
 * An inline notice.
 *
 * Used for the things a user must not miss: the auto-approve warning, a failed
 * connection, an empty state that needs explaining.
 */
@Composable
fun Notice(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val t = LocalGruntTokens.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(t.radius))
            .background(color.copy(alpha = if (t.isDark) 0.10f else 0.08f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(t.radius))
            .padding(t.s3),
        verticalAlignment = Alignment.Top,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(t.s3))
        }
        Text(text, color = color, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

/**
 * A sidebar navigation row.
 *
 * Chirpy's shell puts navigation in a rail; on a phone the same idea becomes a
 * scrollable top rail, which keeps the labels visible without a drawer.
 */
@Composable
fun NavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badge: String? = null,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    Row(
        Modifier
            .clip(RoundedCornerShape(t.radius))
            .background(if (selected) t.surface2 else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = t.s3, vertical = t.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) t.accent else t.muted,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(t.s2))
        Text(
            label,
            color = if (selected) t.ink else t.inkSoft,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
        if (badge != null) {
            Spacer(Modifier.width(t.s2))
            Text(badge, color = t.accent, fontSize = 11.sp)
        }
    }
}

/** A muted caption, for empty states and hints. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    val t = LocalGruntTokens.current
    Text(text, color = t.muted, fontSize = 12.sp, lineHeight = 17.sp, modifier = modifier)
}

/** Vertical space on the style's scale. */
@Composable
fun VSpace(step: Int = 4) {
    val t = LocalGruntTokens.current
    Spacer(Modifier.height(t.s1 * step))
}

/**
 * A hairline rule.
 *
 * Chirpy separates with rules rather than boxes, so this appears between
 * sections instead of wrapping them.
 */
@Composable
fun Rule(modifier: Modifier = Modifier) {
    val t = LocalGruntTokens.current
    Box(modifier.fillMaxWidth().height(t.hairline).background(t.line))
}

/**
 * A row that can be tapped, with an optional chevron.
 *
 * Used for settings entries and device rows: consistent hit area, consistent
 * padding, no per-screen reinvention.
 */
@Composable
fun ClickableRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(t.radius))
            .clickable { onClick() }
            .padding(vertical = t.s3),
    ) { content() }
}

/**
 * A two-column layout used when the window is wide enough.
 *
 * The style's sidebar shell is horizontal; on a phone in portrait the same
 * content stacks. This keeps one implementation for both.
 */
@Composable
fun SidebarRail(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .fillMaxHeight()
            .width(84.dp)
            .background(t.surface),
    ) { content() }
}
