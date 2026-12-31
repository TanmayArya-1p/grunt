package dev.grunt.gruntd.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The small set of pieces the screens share.
 *
 * Material 3 carries the structure wherever it fits: `Card`, `Text`,
 * `OutlinedButton`. What is defined here is only what Material 3 has no
 * equivalent for, or where its default look would fight the Chirpy style:
 *
 *  - hairline rules instead of elevation, because `STYLE.md` forbids shadows
 *  - a section header with a tracked-caps label, which is the style's own move
 *  - a label/value row, which is how Chirpy renders tables
 *  - a pill tag
 *
 * Nothing here invents a colour, a radius or a spacing value: they come from
 * [LocalGruntTokens].
 */

/**
 * A section heading.
 *
 * Sentence case, and bold: the label has to hold its own against a mono face,
 * which is already visually dense. The rule underneath does the separating.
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
                text,
                color = t.ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
        Rule()
    }
}

/**
 * A label and a value, as Chirpy renders a table row.
 *
 * Tight vertically: a table of five rows should read as a block rather than as
 * five separate facts. The label is muted and fixed-width so values line up.
 *
 * @param selectable makes the value long-pressable for copying. Used for
 *   addresses, which are the one thing here a user needs on another machine.
 */
@Composable
fun LabeledRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    selectable: Boolean = false,
) {
    val t = LocalGruntTokens.current
    Row(
        modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            color = t.muted,
            fontSize = 15.sp,
            modifier = Modifier.width(124.dp),
        )
        val style = TextStyle(
            color = valueColor ?: t.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
        if (selectable) {
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(value, style = style)
            }
        } else {
            Text(value, style = style, modifier = Modifier.weight(1f))
        }
    }
}

/**
 * A pill tag.
 *
 * Material's `Surface` provides the shape and clipping; the border and the
 * tint are the style's, since the stock tonal surfaces read as buttons.
 */
@Composable
fun Pill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val t = LocalGruntTokens.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(t.radius),
        color = color.copy(alpha = if (t.isDark) 0.12f else 0.10f),
        border = BorderStroke(t.hairline, color.copy(alpha = 0.40f)),
    ) {
        Text(
            text,
            color = color,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = t.s2, vertical = 3.dp),
        )
    }
}

/**
 * A panel: the surface step, a hairline border, and a shallow lift.
 *
 * Material 3's `Card` carries the shape and elevation so the ripple, the
 * clipping and the shadow are the platform's rather than hand-drawn. The
 * elevation is small on purpose: enough to separate the card from a near-black
 * canvas, not enough to glow. The border stays so the edge is crisp even where
 * the shadow is invisible.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val t = LocalGruntTokens.current
    val shape = RoundedCornerShape(t.radiusLg)
    val colors = CardDefaults.cardColors(containerColor = t.surface)
    val border = BorderStroke(t.hairline, t.line)

    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            border = border,
            elevation = CardDefaults.cardElevation(defaultElevation = t.rowElevation),
        ) {
            Box(Modifier.padding(t.s4)) { content() }
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            border = border,
            elevation = CardDefaults.cardElevation(defaultElevation = t.cardElevation),
        ) {
            Box(Modifier.padding(t.s4)) { content() }
        }
    }
}

/**
 * An inline notice, for the few things a user must not miss.
 *
 * Tinted rather than solid: a saturated block would be the loudest thing on the
 * screen, and the style keeps the accent for actions.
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
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(t.s3))
        }
        Text(text, color = color, fontSize = 15.sp, lineHeight = 18.sp)
    }
}

/**
 * A quiet action: hairline border, no fill.
 *
 * The style has one solid action per screen at most, so this is the default
 * button and [PrimaryButton] is the exception.
 */
@Composable
fun SecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color? = null,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(t.radius),
        border = BorderStroke(t.hairline, t.line),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = color ?: t.inkSoft,
            disabledContentColor = t.muted,
        ),
        contentPadding = PaddingValues(horizontal = t.s4, vertical = t.s2),
    ) {
        Text(text, fontSize = 15.sp)
    }
}

/** A muted caption. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    val t = LocalGruntTokens.current
    Text(text, color = t.muted, fontSize = 16.sp, lineHeight = 17.sp, modifier = modifier)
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
 * Chirpy divides with lines rather than boxes, so this appears between sections
 * instead of wrapping them.
 */
@Composable
fun Rule(modifier: Modifier = Modifier) {
    val t = LocalGruntTokens.current
    Box(modifier.fillMaxWidth().height(t.hairline).background(t.line))
}
