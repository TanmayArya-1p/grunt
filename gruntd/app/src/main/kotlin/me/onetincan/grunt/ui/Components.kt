package me.onetincan.grunt.ui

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
 * A definition row: a bold label and its value.
 *
 * Previously this was a muted label with the value beside it and nothing
 * between rows, which read as two unconnected columns rather than a table. It
 * now has:
 *
 *  - the label in the same weight as body text but bold, not greyed, so it
 *    reads as a key rather than as disabled text
 *  - a hairline separator under each row, which is what makes a list of pairs
 *    legible as a table
 *  - the value in the accent-free ink, sized the same as the label
 *
 * The separator is drawn by the row itself so callers cannot forget it, which is
 * how the rows ended up unseparated before.
 *
 * @param selectable makes the value long-pressable for copying. Used for
 *   addresses, which are the one thing here a user needs on another machine.
 * @param last suppresses the separator, for the final row in a group.
 */
/**
 * A field label on its own line.
 *
 * The stacked half of [LabeledRow]. A labelled row puts the label and its value
 * side by side, which is right for short values and wrong for long ones: a
 * tailnet address sharing the width with a label wraps mid-octet, in a string
 * the user is reading character by character.
 */
@Composable
fun Label(text: String, modifier: Modifier = Modifier) {
    val t = LocalGruntTokens.current
    Text(
        text,
        color = t.inkSoft,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier,
    )
}

@Composable
fun LabeledRow(    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    selectable: Boolean = false,
    last: Boolean = false,
) {
    val t = LocalGruntTokens.current
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = t.s3),
            verticalAlignment = Alignment.Top,
        ) {
            // `widthIn` rather than a fixed width. A fixed column has to be
            // sized for the longest label it will ever see, which steals width
            // from the value; and a label one character longer than the guess
            // wraps into the value column. The minimum keeps the ragged edge
            // predictable, the maximum stops a long label starving the value.
            Text(
                label,
                color = t.inkSoft,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.widthIn(min = 110.dp, max = 150.dp),
            )
            Spacer(Modifier.width(t.s3))
            // `fontFamily = AnnotationMono` is not optional: a bare TextStyle
            // replaces the inherited LocalTextStyle rather than merging with it,
            // so omitting the family silently dropped the theme's face and the
            // value rendered in the platform sans.
            val style = TextStyle(
                fontFamily = AnnotationMono,
                color = valueColor ?: t.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            if (selectable) {
                SelectionContainer(modifier = Modifier.weight(1f)) {
                    Text(value, style = style)
                }
            } else {
                Text(value, style = style, modifier = Modifier.weight(1f))
            }
        }
        if (!last) Rule()
    }
}

/**
 * A value on its own line, for a long string that deserves the full width.
 *
 * Used for endpoints and addresses, where a two-column layout would squeeze the
 * one thing worth reading.
 */
@Composable
fun WideRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    last: Boolean = false,
) {
    val t = LocalGruntTokens.current
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(vertical = t.s3)) {
            Text(
                label,
                color = t.inkSoft,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(t.s1))
            SelectionContainer {
                Text(
                    value,
                    color = valueColor ?: t.ink,
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                )
            }
        }
        if (!last) Rule()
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
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
            modifier = Modifier.padding(horizontal = t.s2, vertical = 3.dp),
        )
    }
}

/**
 * A pill tag and its colour, from an approval outcome.
 *
 * Shared rather than written at each call site: the mapping appeared verbatim in
 * two screens, which is how the two came to disagree about what "denied" looked
 * like. There is one severity language in this app and this is it.
 *
 * Cached is amber rather than green even though nothing failed, because it means
 * a signature was released without a fresh gesture, which is the thing a user
 * most needs to notice in a log.
 */
@Composable
fun outcomePill(entry: GruntViewModel.LogEntry): Pair<String, Color> {
    val t = LocalGruntTokens.current
    val label = if (entry.cached) "Cached" else entry.outcome.replaceFirstChar { it.uppercase() }
    val colour = when {
        !entry.cached && entry.outcome == "approved" -> t.ok
        entry.cached -> t.warn
        else -> t.danger
    }
    return label to colour
}

/**
 * A panel.
 *
 * Material 3's `Card` carries the shape and elevation so the ripple, clipping
 * and shadow are the platform's rather than hand-drawn.
 *
 * The elevation is set high because a lower value was genuinely invisible: on a
 * near-black canvas a shadow has almost nothing to darken. Depth here comes from
 * three things together, which is what actually reads: a surface lighter than
 * the canvas, a real elevation, and a stronger border than the original
 * hairline.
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
            elevation = CardDefaults.cardElevation(
                defaultElevation = t.rowElevation,
                pressedElevation = t.cardElevation,
            ),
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
 * A nested panel, for content inside a [Panel].
 *
 * Uses `surface2` so nesting is visible without a second border, which would
 * read as a box inside a box.
 */
@Composable
fun InsetPanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val t = LocalGruntTokens.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(t.radius),
        color = t.surface2,
    ) {
        Box(Modifier.padding(t.s3)) { content() }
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
        Text(
            text,
            fontFamily = AnnotationMono,
            color = color,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Bold,
        )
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
        Text(text, fontSize = 16.sp)
    }
}

/** A muted caption. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    val t = LocalGruntTokens.current
    Text(
        text,
        fontFamily = AnnotationMono,
        color = t.inkSoft,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier,
    )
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

/**
 * A filled action: the one solid accent surface on a screen.
 *
 * Kept to primary actions only. A screen with several of these loses the
 * style's restraint, which is why [SecondaryButton] is the default.
 */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(t.radius),
        colors = ButtonDefaults.buttonColors(
            containerColor = t.accent,
            contentColor = t.onAccent,
            disabledContainerColor = t.surface2,
            disabledContentColor = t.muted,
        ),
        contentPadding = PaddingValues(horizontal = t.s4, vertical = t.s2),
    ) {
        Text(text, fontFamily = AnnotationMono, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}
