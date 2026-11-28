package com.this_way_up.rabbit.ui.theme

import androidx.compose.animation.core.CubicBezierEasing

/**
 * Motion from the design's motion study (rabbit_high_contrast_prototype_v5_motion.html), "Expressive" preset:
 * longer, more pronounced movement, with a slight spring past the target on highlights, the footer rail and the
 * Log Event sheet. Health values never pulse or flash. Compose scales every duration by the system's animation
 * setting, so turning animations off in Android's settings turns these off too.
 *
 * The study's "Subtle" preset, for reference: pill 200, nav 250, sheet 320, backdrop 190, content 220, chart 430,
 * stagger 34; ease (.22, .75, .25, 1) and content ease (.2, .7, .25, 1).
 */
object RabbitMotion {
    /** --motion-ease: overshoots its target by about 1% before settling. Selection highlights, the footer rail
     *  and icon lift, and the Log Event sheet. */
    val Ease = CubicBezierEasing(0.2f, 1.18f, 0.26f, 1f)
    /** Content stagger, chart panels fading in and the entry form settling. Also used for page moves and
     *  scrolling to a card, which shouldn't spring past their edge. */
    val ContentEase = CubicBezierEasing(0.18f, 0.85f, 0.25f, 1f)
    /** Chart lines drawing in. */
    val ChartEase = CubicBezierEasing(0.3f, 0.55f, 0.25f, 1f)
    /** CSS "ease", for the backdrop fade and colour changes. */
    val Standard = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

    /** Sliding chip and segment highlights. */
    const val PILL = 410
    /** The footer rail, the active tab's icon lift, and tab-to-tab page moves. */
    const val NAV = 480
    /** The Log Event sheet sliding up or down. */
    const val SHEET = 540
    /** The scrim and blur behind the sheet. */
    const val BACKDROP = 250
    /** Content fading and rising into place. */
    const val CONTENT = 440
    /** Charts revealing. */
    const val CHART = 750
    /** Colour changes on tabs and chips. */
    const val COLOUR = 180
    /** Press feedback. */
    const val PRESS = 150
    /** Insights' Explore a Metric chips and Back to Top: scrolling to a card, scaled by distance between these. */
    const val SCROLL_MIN = 500
    const val SCROLL_MAX = 1_000

    /** Delay between staggered items, and between charts. */
    const val STAGGER = 65
    const val CHART_STAGGER = 28
    /** Only the first few items of a list or screen are staggered. */
    const val STAGGER_ITEMS = 6
}
