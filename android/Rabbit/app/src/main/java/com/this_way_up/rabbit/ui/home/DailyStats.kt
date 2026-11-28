package com.this_way_up.rabbit.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.this_way_up.rabbit.events.durationText
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.text.NumberFormat
import java.time.Duration
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.text.UiText

/** Steps, heart rate and sleep on black under the glucose card, separated by dashed lines (the design's Stats row). */
@Composable
fun DailyStats(
    steps: Long?,
    stepGoal: Long,
    restingHeartRate: Long?,
    sleep: Duration?,
    modifier: Modifier = Modifier,
) {
    val numbers = NumberFormat.getIntegerInstance()
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically) {
        val missing = stringResource(R.string.stat_missing)
        Stat(Icons.Steps, stringResource(R.string.stat_steps), steps?.let { numbers.format(it) } ?: missing,
            stringResource(R.string.stat_steps_goal, numbers.format(stepGoal)), Modifier.weight(1f))
        DashedDivider()
        Stat(Icons.Heart, stringResource(R.string.stat_heart_rate), restingHeartRate?.toString() ?: missing,
            stringResource(R.string.stat_heart_rate_caption), Modifier.weight(1f))
        DashedDivider()
        Stat(Icons.Sleep, stringResource(R.string.stat_sleep), sleep?.let { sleepText(it).resolve() } ?: missing,
            stringResource(R.string.stat_sleep_caption), Modifier.weight(1f))
    }
}

/**
 * One stat: a header of at least 32 dp (20 dp icon, 10 dp gap, label), the value and its caption, 5 dp apart.
 * Long labels ("HEART RATE") wrap onto a second line instead of being cut off, and the three stats line up at the
 * bottom so their values stay level. A value too wide for its third of the row shrinks to fit.
 */
@Composable
private fun Stat(icon: ImageVector, label: String, value: String, caption: String, modifier: Modifier) {
    Column(
        modifier.fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.Bottom),
    ) {
        Row(
            Modifier.heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = RabbitColors.ForegroundPrimary, modifier = Modifier.size(20.dp))
            Text(label, style = RabbitType.StatLabel, color = RabbitColors.ForegroundPrimary, textAlign = TextAlign.Center,
                maxLines = 2, modifier = Modifier.weight(1f, fill = false))
        }
        BasicText(
            value,
            style = RabbitType.StatValue.copy(color = RabbitColors.ForegroundPrimary, textAlign = TextAlign.Center),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = RabbitType.StatValue.fontSize),
        )
        Text(caption, style = RabbitType.StatCaption, color = RabbitColors.ForegroundPrimary, textAlign = TextAlign.Center)
    }
}

/** The design's 32 dp separator: a 1 dp dashed white line, 59 dp tall. */
@Composable
private fun DashedDivider() {
    Canvas(Modifier.size(width = 32.dp, height = 59.dp)) {
        drawLine(
            RabbitColors.ForegroundPrimary,
            Offset(size.width / 2, 0f),
            Offset(size.width / 2, size.height),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 8.dp.toPx())),
        )
    }
}

/** "7h 20m", or "45m" under an hour. */
internal fun sleepText(duration: Duration): UiText = durationText(duration)
