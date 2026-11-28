package com.this_way_up.rabbit.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import androidx.annotation.StringRes

/**
 * The footer's four tabs, in the v12 prototype's order (its Catalogue is called Snacks). Settings opens from the gear
 * beside the date, and Sources from the Connections button beside it.
 */
enum class Tab(@StringRes val label: Int) {
    TODAY(R.string.tab_today),
    HISTORY(R.string.tab_history),
    INSIGHTS(R.string.tab_insights),
    SNACKS(R.string.tab_snacks),
}

private val Tab.icon: ImageVector
    @Composable get() = when (this) {
        Tab.TODAY -> Icons.Today
        Tab.HISTORY -> Icons.HistoryTab
        Tab.INSIGHTS -> Icons.Insights
        Tab.SNACKS -> Icons.Carrot
    }

/** The footer's height in the design (66 dp tabs with 10 dp above and below); used until the real one is measured. */
val FooterHeight = 86.dp

/** The footer's measured height, above the navigation bar. Pages pad their bottom by it so nothing hides behind it. */
val LocalFooterHeight = compositionLocalOf { FooterHeight }

/** Opens Sources. The app provides it everywhere except on Sources itself, so every other screen shows the button. */
val LocalOpenSources = compositionLocalOf<(() -> Unit)?> { null }

/**
 * A screen's scrolling content from the Figma frames: the "title." header (219 dp, 20 dp above the title) and the
 * body with 20 dp gutters and 20 dp between items, starting with the date and settings gear. The footer is drawn
 * once by the app, outside the pages, so [bottomPadding] leaves room for it.
 *
 * When [enterKey] changes (you tapped through to this page) the header, date and first few items stagger in,
 * as in the motion study.
 *
 * Screens that slide over the tabs pass [onBack] for a "‹ Back" link above the title ([backLabel] names where it
 * goes). [onOpenSources] adds the Connections button beside the settings gear; it comes from [LocalOpenSources].
 */
@Composable
fun RabbitScreen(
    title: String,
    today: LocalDate,
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
    bottomPadding: Dp = LocalFooterHeight.current + 20.dp,
    enterKey: Any? = LocalPageEnterKey.current,
    onOpenSources: (() -> Unit)? = LocalOpenSources.current,
    onBack: (() -> Unit)? = null,
    backLabel: String = stringResource(R.string.action_back),
    content: @Composable () -> Unit,
) {
    val timeline = rememberStaggerTimeline(enterKey)
    Column(
        modifier
            .fillMaxSize()
            .background(RabbitColors.BackgroundPrimary)
            .verticalScroll(scrollState)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(bottom = bottomPadding),
    ) {
        if (onBack != null) BackLink(backLabel, onBack)
        Text(
            stringResource(R.string.screen_title, title),
            style = RabbitType.Logo,
            color = RabbitColors.ForegroundPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .staggered(timeline, 0)
                .semantics { heading() },
        )
        StaggerColumn(
            timeline,
            spacing = 20.dp,
            firstIndex = 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            DateRow(today, onOpenSettings, onOpenSources)
            content()
        }
    }
}

/** "‹ Back" above a sliding screen's title: 48 dp tall, in the date's style. */
@Composable
private fun BackLink(label: String, onBack: () -> Unit) {
    Row(
        Modifier
            .padding(horizontal = 12.dp)
            .height(48.dp)
            .clickable(role = Role.Button, onClick = onBack)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.NavigateLeft, contentDescription = null, tint = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.size(18.dp))
        Text(label, style = RabbitType.Date, color = RabbitColors.ForegroundMiddleGrey)
    }
}

/** "Thursday, 15 October." with the 20 dp settings gear at the end, and Connections (Sources) before it. */
@Composable
private fun DateRow(today: LocalDate, onOpenSettings: (() -> Unit)?, onOpenSources: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            dateText(today),
            style = RabbitType.Date,
            color = RabbitColors.ForegroundPrimary,
            modifier = Modifier.weight(1f),
        )
        if (onOpenSources != null) {
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_open_sources), onClick = onOpenSources),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Sources, contentDescription = stringResource(R.string.action_connections), tint = RabbitColors.ForegroundPrimary,
                    modifier = Modifier.size(20.dp))
            }
        }
        if (onOpenSettings != null) {
            // The gear is 20 dp in the design; the box keeps a 48 dp touch target.
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_open_settings), onClick = onOpenSettings),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Settings, contentDescription = stringResource(R.string.action_settings), tint = RabbitColors.ForegroundPrimary,
                    modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * The design's footer: four tabs on black. The current tab is white with a 16 sp label; the others are dark grey
 * with 12 sp labels. Pass null (Settings) to light none of them. It sizes itself to its content (Zain's tall line
 * box made a fixed 86 dp clip the labels) and reports its height above the navigation bar to [onHeightChanged].
 *
 * Motion, from the motion study: a 26 × 3 dp white rail travels along the top to the current tab, its icon lifts
 * 2 dp and grows to 110% (480 ms, springing slightly), colours fade over 180 ms, and a pressed icon shrinks to 92%.
 */
@Composable
fun RabbitFooter(
    selected: Tab?,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    onHeightChanged: (Dp) -> Unit = {},
) {
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .background(RabbitColors.BackgroundPrimary)
            .navigationBarsPadding()
            .onSizeChanged { onHeightChanged(with(density) { it.height.toDp() }) },
    ) {
        val gap = 10.dp
        val tabWidth = (maxWidth - gap * (Tab.entries.size - 1)) / Tab.entries.size
        val index = selected?.ordinal
        val railX = animateDpAsState(
            (tabWidth + gap) * (index ?: 0) + tabWidth / 2 - 13.dp,
            tween(RabbitMotion.NAV, easing = RabbitMotion.Ease),
            label = "rail",
        )
        val railAlpha by animateFloatAsState(if (index == null) 0f else 1f, tween(RabbitMotion.COLOUR), label = "railAlpha")
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 12.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in Tab.entries) {
                FooterTab(tab, tab == selected, onClick = { onSelect(tab) }, modifier = Modifier.weight(1f))
            }
        }
        Box(
            Modifier
                // Read in the layout phase, so the travelling rail doesn't recompose the footer.
                .offset { IntOffset(railX.value.roundToPx(), 1.dp.roundToPx()) }
                .size(width = 26.dp, height = 3.dp)
                .graphicsLayer { alpha = railAlpha }
                .clip(RabbitShapes.Pill)
                .background(RabbitColors.ForegroundPrimary),
        )
    }
}

@Composable
private fun FooterTab(tab: Tab, isSelected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val colour by animateColorAsState(
        if (isSelected) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundDarkGrey,
        tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard),
        label = "tabColour",
    )
    val lift by animateFloatAsState(if (isSelected) 1f else 0f, tween(RabbitMotion.NAV, easing = RabbitMotion.Ease), label = "tabLift")
    Column(
        modifier
            .selectable(selected = isSelected, interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            tab.icon,
            contentDescription = null,
            tint = colour,
            modifier = Modifier
                .pressScale(interaction, pressed = 0.92f)
                .graphicsLayer {
                    translationY = -2.dp.toPx() * lift
                    scaleX = 1f + 0.1f * lift
                    scaleY = 1f + 0.1f * lift
                }
                .size(24.dp),
        )
        Text(
            stringResource(tab.label),
            style = if (isSelected) RabbitType.TabLabelSelected else RabbitType.TabLabel,
            color = colour,
            maxLines = 1,
        )
    }
}

/** "Thursday, 15 October." */
fun dateText(date: LocalDate): String =
    DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()).format(date) + "."
