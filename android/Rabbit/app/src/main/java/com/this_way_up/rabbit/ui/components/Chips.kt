package com.this_way_up.rabbit.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType

/**
 * The design's chip row on black (History's filters, Insights' 7 / 14 / 30 days): pills with a 1 dp dark grey
 * outline and grey label. A white highlight slides under the selected one, whose label turns black.
 */
@Composable
fun <T> ChoiceChips(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    SlidingChipRow(options, selected, onSelect, indicatorColor = RabbitColors.BackgroundSecondary, modifier = modifier) { option, isSelected ->
        val text by animateColorAsState(
            if (isSelected) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundDarkGrey,
            tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "chipText",
        )
        val outline by animateColorAsState(
            if (isSelected) RabbitColors.BackgroundSecondary else RabbitColors.ForegroundDarkGrey,
            tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "chipOutline",
        )
        Box(
            Modifier
                .border(1.dp, outline, RabbitShapes.Pill)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label(option), style = RabbitType.Chip, color = text, maxLines = 1)
        }
    }
}

/** "EXPLORE A METRIC"'s small chips: white 12 sp labels in dark grey outlines. Each one is a button. */
@Composable
fun LinkChips(labels: List<String>, onClick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, text ->
            OutlinedChip(
                text,
                style = RabbitType.ChipSmall,
                filled = false,
                textColor = RabbitColors.ForegroundPrimary,
                modifier = Modifier.clickable(role = Role.Button) { onClick(index) },
            )
        }
    }
}

/** One pill: fully rounded ends, 10 × 16 dp padding, outlined in dark grey or filled white (white outline). */
@Composable
private fun OutlinedChip(text: String, style: TextStyle, filled: Boolean, textColor: Color, modifier: Modifier = Modifier) {
    Box(
        Modifier
            .clip(RabbitShapes.Pill)
            .background(if (filled) RabbitColors.BackgroundSecondary else Color.Transparent)
            .border(1.dp, if (filled) RabbitColors.BackgroundSecondary else RabbitColors.ForegroundDarkGrey, RabbitShapes.Pill)
            .then(modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = style, color = textColor, maxLines = 1)
    }
}
