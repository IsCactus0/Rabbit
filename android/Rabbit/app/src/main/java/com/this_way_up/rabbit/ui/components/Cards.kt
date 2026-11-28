package com.this_way_up.rabbit.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType

/**
 * A white card from the design: 20 dp corners, the all-caps [label] on top, then [content] with [spacing] between
 * items (10 dp in Settings and Sources, 5 dp in Recent Events and Timeline, 20 dp in Permissions and About).
 * [trailingLabel] is the grey text at the header's end ("4 Events"); [onOpen] adds the arrow instead;
 * [headerAction] puts a small control there.
 */
@Composable
fun RabbitCard(
    label: String,
    modifier: Modifier = Modifier,
    trailingLabel: String? = null,
    onOpen: (() -> Unit)? = null,
    openLabel: String? = null,
    spacing: Dp = 10.dp,
    padding: PaddingValues = PaddingValues(20.dp),
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides RabbitColors.ForegroundSecondary) {
        Column(
            modifier
                .fillMaxWidth()
                .clip(RabbitShapes.Card)
                .background(RabbitColors.BackgroundSecondary)
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            CardHeader(label, onOpen, openLabel, trailingLabel, headerAction)
            content()
        }
    }
}

/**
 * A card's label row, 30 dp tall as in the design. CardLabel's box runs from the capitals' top to the baseline,
 * so 7 dp above it puts the baseline where Figma has it. With [onOpen], the whole row is the button (a bigger
 * target than the design's 36 × 26 dp arrow).
 */
@Composable
fun CardHeader(
    label: String,
    onOpen: (() -> Unit)?,
    openLabel: String? = null,
    trailingLabel: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val click = if (onOpen != null) Modifier.clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpen)
        else Modifier
    Row(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .then(click),
    ) {
        Text(
            label,
            style = RabbitType.CardLabel,
            color = RabbitColors.ForegroundSecondary,
            modifier = Modifier
                .weight(1f)
                .padding(top = 7.dp)
                .semantics { heading() },
        )
        if (trailingLabel != null) {
            Text(
                trailingLabel,
                style = RabbitType.CardLabel,
                color = RabbitColors.ForegroundMiddleGrey,
                textAlign = TextAlign.End,
                modifier = Modifier.padding(top = 7.dp),
            )
        }
        action?.invoke()
        if (onOpen != null) {
            Box(Modifier.size(width = 36.dp, height = 26.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.OpenDetails, contentDescription = null, tint = RabbitColors.ForegroundSecondary,
                    modifier = Modifier.size(16.dp))
            }
        }
    }
}

/**
 * A card's black 48 dp action after its list, as in Recent Events ("+ Add a note."): 10 dp above and below,
 * 4 dp at the sides.
 */
@Composable
fun CardActionButton(label: String, onClick: () -> Unit, onClickLabel: String? = null) {
    Box(Modifier.padding(horizontal = 4.dp, vertical = 10.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RabbitShapes.IconTile)
                .background(RabbitColors.BackgroundPrimary)
                .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = RabbitType.QuickLog, color = RabbitColors.ForegroundPrimary)
        }
    }
}

/** A card's rows, scrolling inside the card once taller than [maxHeight] so a long list doesn't stretch it. */
@Composable
fun CardScrollList(maxHeight: Dp = 400.dp, spacing: Dp = 5.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * A note on black in a dashed, rounded outline, as Sources' "Local-first by design": the [title] in Notice Title,
 * the [body] in Notice Body, 20 dp padding.
 */
@Composable
fun NoticeBox(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .dashedBorder()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = RabbitType.NoticeTitle, color = RabbitColors.ForegroundPrimary)
        Text(body, style = RabbitType.NoticeBody, color = RabbitColors.ForegroundPrimary)
    }
}

/** The notice's dashed outline: 1 dp Foreground Middle Grey, 4 dp dashes, 20 dp corners. */
private fun Modifier.dashedBorder(): Modifier = drawBehind {
    drawRoundRect(
        color = RabbitColors.ForegroundMiddleGrey,
        cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
        style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))),
    )
}

/** The design's dashed rule between rows: 2 dp, 8 dp dashes and gaps, in Background Middle Grey. */
@Composable
fun DashedSeparator(color: Color = RabbitColors.BackgroundMiddleGrey, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        drawLine(
            color,
            Offset(0f, size.height / 2),
            Offset(size.width, size.height / 2),
            strokeWidth = size.height,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 8.dp.toPx())),
        )
    }
}

/** The black 48 dp tile with a white 20 dp icon that starts every row. */
@Composable
fun IconTile(icon: ImageVector) {
    Box(
        Modifier
            .size(48.dp)
            .clip(RabbitShapes.IconTile)
            .background(RabbitColors.BackgroundPrimary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = RabbitColors.ForegroundPrimary, modifier = Modifier.size(20.dp))
    }
}

/**
 * A list row from the design: the icon tile, the title (with an optional [detail] after a dot, as in
 * "Walk • 25 minutes"), the grey subtitle under it, and an optional [trailing] checkbox, value or time.
 * Make it interactive through [modifier] (clickable or toggleable). Disabled rows are drawn at 40%.
 */
@Composable
fun ListRow(
    /** The tile at the start; null for a row without one (Snacks' lists). */
    icon: ImageVector?,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.4f)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) IconTile(icon)
        Column(
            Modifier
                .weight(1f)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
                if (detail != null) {
                    Box(
                        Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(RabbitColors.ForegroundSecondary),
                    )
                    Text(detail, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary, maxLines = 1)
                }
            }
            Text(subtitle, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
        }
        trailing?.invoke()
    }
}

/** A row ending in the design's checkbox. The whole row toggles it. */
@Composable
fun ToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    ListRow(
        icon,
        title,
        subtitle,
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = onCheckedChange,
        ),
        enabled = enabled,
        trailing = { RabbitCheckbox(checked) },
    )
}

/** A value at the end of a row ("3.9 – 10.0", "mmol/L") or an event's time. */
@Composable
fun RowValue(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RabbitType.RowTitle, color = RabbitColors.ForegroundMiddleGrey, maxLines = 1,
        textAlign = TextAlign.End, modifier = modifier.padding(horizontal = 10.dp))
}

/**
 * The app's loading spinner: Material's indeterminate circular indicator, thin and in the row-value grey. Material's
 * newer LoadingIndicator (the morphing shape) is only in material3 1.5 alphas; once it's stable it can replace this
 * here, in one place.
 */
@Composable
fun LoadingSpinner(modifier: Modifier = Modifier, size: Dp = 18.dp) {
    CircularProgressIndicator(
        modifier = modifier.size(size),
        color = RabbitColors.ForegroundMiddleGrey,
        strokeWidth = 2.dp,
        trackColor = Color.Transparent,
    )
}

/** A row's spinner while it's working, where its value would be. */
@Composable
fun RowLoading(modifier: Modifier = Modifier) = LoadingSpinner(modifier.padding(horizontal = 10.dp))

/**
 * The design's checkbox: the 32 dp Material Symbol in 10 dp of padding, ticked in Foreground Light Grey and empty
 * in Background Middle Grey, as in Figma. Display only; make the row toggleable.
 */
@Composable
fun RabbitCheckbox(checked: Boolean) {
    Icon(
        if (checked) Icons.CheckboxSelected else Icons.CheckboxUnselected,
        contentDescription = null,
        tint = if (checked) RabbitColors.ForegroundLightGrey else RabbitColors.BackgroundMiddleGrey,
        modifier = Modifier
            .padding(10.dp)
            .size(32.dp),
    )
}
