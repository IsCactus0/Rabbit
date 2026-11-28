package com.this_way_up.rabbit.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// Zain's natural line box is 1.66 em, much taller than it looks. Every style sets its own line height and
// centres the glyphs in it, so spacing in the screens can be worked out from the design.
private val Centered = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.LastLineBottom)

// Zain's vertical metrics (869 above and 459 below the baseline, 800 units per em).
private const val ZAIN_DESCENT = 459f / 800f
private const val ZAIN_LINE = (869f + 459f) / 800f

/**
 * A line box that runs from [top] em above the baseline down to the baseline, with no empty space above the
 * tallest glyph or below the baseline. For single-line text without descenders (the glucose number, its unit,
 * the all-caps label), so the spacers around it in the layout are the gaps you actually see.
 *
 * When a line is cut shorter than the font, Compose takes `topRatio` of the cut from below the baseline, so
 * this ratio removes exactly Zain's descent.
 *
 * Mode.Tight is what makes it work. In the default Mode.Fixed, a line height smaller than the font only moves the
 * text: Compose pads the box's top and bottom back out to Zain's full 1.66 em, which is why the glucose value had
 * about 45 dp of empty space above its digits and 69 dp below, whatever the spacers said. Tight needs Trim.Both to
 * keep the cut at the first line's top and the last line's bottom.
 */
private fun baselineBox(top: Float) = LineHeightStyle(
    alignment = LineHeightStyle.Alignment(topRatio = ZAIN_DESCENT / (ZAIN_LINE - top)),
    trim = LineHeightStyle.Trim.Both,
    mode = LineHeightStyle.Mode.Tight)

private fun zain(weight: FontWeight, size: TextUnit, lineHeight: TextUnit = 1.em, letterSpacing: TextUnit = TextUnit.Unspecified) =
    TextStyle(
        fontFamily = Zain,
        fontWeight = weight,
        fontSize = size,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
        lineHeightStyle = Centered,
        platformStyle = PlatformTextStyle(includeFontPadding = false)
    )

/**
 * Text styles from the Figma file: Zain, with Figma's pixel sizes as sp and its percentage letter spacing as em.
 * Colours come from [RabbitColors]. Adjust sizes here, not in the screens.
 */
object RabbitType {
    // Screen header and date
    /** "rabbit." and the screen titles. Zain's natural line box, like Figma's "auto". */
    val Logo = zain(FontWeight.Normal, 120.sp, lineHeight = ZAIN_LINE.em, letterSpacing = (-0.06).em)
    val Date = zain(FontWeight.Light, 18.sp)

    // Cards. Capitals and digits stand 0.70 em tall (0.71 em in ExtraBold), so these boxes end at the baseline.
    /** Card headers: "LATEST GLUCOSE", "TIMELINE", "LOG EVENT". */
    val CardLabel = zain(FontWeight.Normal, 18.sp, letterSpacing = 0.05.em, lineHeight = 0.70.em)
        .copy(lineHeightStyle = baselineBox(0.70f))
    val GlucoseValue = zain(FontWeight.ExtraBold, 96.sp, letterSpacing = 0.05.em, lineHeight = 0.71.em)
        .copy(lineHeightStyle = baselineBox(0.71f))
    val GlucoseUnit = zain(FontWeight.Normal, 18.sp, letterSpacing = (-0.09).em, lineHeight = 0.70.em)
        .copy(lineHeightStyle = baselineBox(0.70f))
    /** "5 minutes ago", card subtitles, chart keys, summary rows and the Insights captions. */
    val CardCaption = zain(FontWeight.Normal, 18.sp)
    val Segment = zain(FontWeight.Normal, 12.sp)
    val SegmentSelected = zain(FontWeight.Bold, 12.sp)
    val Axis = zain(FontWeight.Normal, 12.sp)
    /** The chart's tooltip: "11:05 · 7.5 mmol/L". */
    val Tooltip = zain(FontWeight.Normal, 14.sp)

    // Daily stats
    val StatLabel = zain(FontWeight.Normal, 16.sp, letterSpacing = 0.05.em)
    val StatValue = zain(FontWeight.Bold, 28.sp)
    val StatCaption = zain(FontWeight.Light, 8.sp, letterSpacing = 0.05.em)

    // List rows
    /** Row titles ("Sync Now", "Walk"), their values and event times. */
    val RowTitle = zain(FontWeight.Normal, 18.sp, letterSpacing = 0.05.em)
    /** The line under a row title. */
    val RowSubtitle = zain(FontWeight.Light, 12.sp, letterSpacing = 0.05.em)
    /** "Add a note." */
    val QuickLog = zain(FontWeight.Normal, 18.sp, letterSpacing = 0.05.em)

    // Footer
    val TabLabel = zain(FontWeight.Normal, 12.sp)
    val TabLabelSelected = zain(FontWeight.Normal, 16.sp)

    // History and Insights
    /** The History date selector: "Thursday, 15 October". */
    val DateTitle = zain(FontWeight.Normal, 24.sp, letterSpacing = 0.05.em)
    /** Filter and range chips: "All", "7 days". */
    val Chip = zain(FontWeight.Normal, 20.sp)
    /** The Explore a Metric chips. */
    val ChipSmall = zain(FontWeight.Normal, 12.sp)
    /** "EXPLORE A METRIC". */
    val SectionLabel = zain(FontWeight.Light, 18.sp)
    /** The big figures: "78%", "7h 20m". */
    val InsightValue = zain(FontWeight.ExtraBold, 48.sp)
    /** A card's second figure: "19%". */
    val InsightValueSmall = zain(FontWeight.ExtraBold, 32.sp)
    /** Numbers in a card's summary panel: "47", "1h 32m". */
    val SummaryValue = zain(FontWeight.Normal, 24.sp)

    // Sources
    val NoticeTitle = zain(FontWeight.Bold, 24.sp)
    val NoticeBody = zain(FontWeight.Light, 18.sp)

    // Log Event sheet
    val SheetChip = zain(FontWeight.Normal, 18.sp)
    val SheetInput = zain(FontWeight.Normal, 18.sp, letterSpacing = 0.05.em)
    val SheetHint = zain(FontWeight.Light, 12.sp)
    val SheetButton = zain(FontWeight.Normal, 24.sp)
}

/** Material styles (used by the Data & sync screen, dialogs and the date and time pickers) in Zain. */
val Typography: Typography = Typography().let { t ->
    t.copy(
        displayLarge = t.displayLarge.copy(fontFamily = Zain),
        displayMedium = t.displayMedium.copy(fontFamily = Zain),
        displaySmall = t.displaySmall.copy(fontFamily = Zain),
        headlineLarge = t.headlineLarge.copy(fontFamily = Zain),
        headlineMedium = t.headlineMedium.copy(fontFamily = Zain),
        headlineSmall = t.headlineSmall.copy(fontFamily = Zain),
        titleLarge = t.titleLarge.copy(fontFamily = Zain),
        titleMedium = t.titleMedium.copy(fontFamily = Zain),
        titleSmall = t.titleSmall.copy(fontFamily = Zain),
        bodyLarge = t.bodyLarge.copy(fontFamily = Zain),
        bodyMedium = t.bodyMedium.copy(fontFamily = Zain),
        bodySmall = t.bodySmall.copy(fontFamily = Zain),
        labelLarge = t.labelLarge.copy(fontFamily = Zain),
        labelMedium = t.labelMedium.copy(fontFamily = Zain),
        labelSmall = t.labelSmall.copy(fontFamily = Zain),
    )
}
