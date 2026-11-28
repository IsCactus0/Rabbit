package com.this_way_up.rabbit.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** Corner radii from the Figma file. */
object RabbitShapes {
    /** White cards, the date selector and chart panels. */
    val Card = RoundedCornerShape(20.dp)
    /** The black 48 dp icon tiles and the "Add a note." button. */
    val IconTile = RoundedCornerShape(15.dp)
    /** The chart's plot area, the Add button and the grip. */
    val Small = RoundedCornerShape(10.dp)
    /** Every chip (and its sliding highlight), the timescale and its options, and Back to Top. */
    val Pill = RoundedCornerShape(percent = 50)
    /** The Log Event sheet: rounded on top only. */
    val Sheet = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
}

/** Material's shape slots, so standard components (dialogs, menus, buttons) use the same radii. */
internal val RabbitMaterialShapes = Shapes(
    small = RabbitShapes.Small,
    medium = RabbitShapes.IconTile,
    large = RabbitShapes.Card,
)
