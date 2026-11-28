package com.this_way_up.rabbit.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Rabbit's palette: the Figma file's colour styles, under the same names. Background styles fill surfaces,
 * Foreground styles colour text and icons. Add a colour here (and in res/values/colors.xml) only when the
 * design adds a style.
 */
object RabbitColors {
    /** "Background Primary": screens, icon tiles and black buttons. */
    val BackgroundPrimary = Color(0xFF000000)
    /** "Background Secondary": cards, the Log Event sheet and selected chips. */
    val BackgroundSecondary = Color(0xFFFFFFFF)
    /** "Background Middle Grey": the timescale track, chart areas, summaries, inputs and card separators. */
    val BackgroundMiddleGrey = Color(0xFFF4F4F4)
    /** "Background Scrim": behind the Log Event sheet (black at 50%). */
    val BackgroundScrim = Color(0x80000000)

    /** "Foreground Primary": text and icons on black. */
    val ForegroundPrimary = Color(0xFFFFFFFF)
    /** "Foreground Secondary": text and icons on white. */
    val ForegroundSecondary = Color(0xFF000000)
    /** "Foreground Light Grey": the sheet's grip and ticked checkboxes. */
    val ForegroundLightGrey = Color(0xFFD9D9D9)
    /** "Foreground Middle Grey": secondary text, chart labels and times. */
    val ForegroundMiddleGrey = Color(0xFF969696)
    /** "Foreground Dark Grey": unselected footer tabs, chip outlines and the disabled day arrow. */
    val ForegroundDarkGrey = Color(0xFF525252)

    /** "Accent Primary": the glucose forecast and REM sleep. */
    val AccentPrimary = Color(0xFFCE67C4)
    /** "Accent Secondary": time awake in sleep charts. */
    val AccentSecondary = Color(0xFF5AA2F5)
}
