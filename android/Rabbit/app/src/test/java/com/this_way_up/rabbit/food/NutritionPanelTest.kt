package com.this_way_up.rabbit.food

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Panels laid out as text recognition returns them: words with boxes. [panel] places each line's cells at their x
 * positions (10 px a character, 20 px high), so a test reads like the label.
 */
class NutritionPanelTest {
    private class Cell(val x: Float, val text: String)

    private fun at(x: Number, text: String) = Cell(x.toFloat(), text)

    /** One line of the panel at [y]; [tilt] moves words down by that many px per 100 px across. */
    private fun line(y: Number, vararg cells: Cell, tilt: Float = 0f): List<PanelWord> = cells.flatMap { cell ->
        var x = cell.x
        cell.text.split(' ').filter { it.isNotEmpty() }.map { word ->
            val top = y.toFloat() + x * tilt / 100
            PanelWord(word, x, top, x + word.length * 10f, top + 20f).also { x += word.length * 10f + 10f }
        }
    }

    private fun panel(tilt: Float = 0f, heading: Boolean = true, servingSize: String? = "Serving size: 13.3g"): List<PanelWord> =
        listOfNotNull(
            line(0, at(0, "NUTRITION INFORMATION"), tilt = tilt),
            line(30, at(0, "Servings per package: 15"), tilt = tilt),
            servingSize?.let { line(60, at(0, it), tilt = tilt) },
            if (heading) line(90, at(160, "Avg. Quantity"), at(320, "Avg. Quantity"), tilt = tilt) else null,
            if (heading) line(115, at(160, "per Serving"), at(330, "per 100g"), tilt = tilt) else null,
            line(150, at(0, "Energy"), at(170, "276kJ"), at(330, "2080kJ"), tilt = tilt),
            line(180, at(0, "Protein"), at(170, "0.6g"), at(330, "4.5g"), tilt = tilt),
            line(210, at(0, "Fat, total"), at(170, "3.2g"), at(330, "24.1g"), tilt = tilt),
            line(240, at(10, "- saturated"), at(170, "2.2g"), at(330, "16.5g"), tilt = tilt),
            line(270, at(0, "Carbohydrate"), at(170, "8.5g"), at(330, "63.9g"), tilt = tilt),
            line(300, at(10, "- sugars"), at(170, "5.8g"), at(330, "43.6g"), tilt = tilt),
            line(330, at(0, "Dietary Fibre"), at(170, "0.4g"), at(330, "3.0g"), tilt = tilt),
            line(360, at(0, "Sodium"), at(170, "73mg"), at(330, "549mg"), tilt = tilt),
        ).flatten()

    private val kingston = mapOf(
        Nutrient.ENERGY to 2080.0, Nutrient.PROTEIN to 4.5, Nutrient.FAT to 24.1, Nutrient.SATURATED_FAT to 16.5,
        Nutrient.CARBOHYDRATE to 63.9, Nutrient.SUGARS to 43.6, Nutrient.FIBRE to 3.0, Nutrient.SODIUM to 549.0,
    )

    @Test
    fun anAustralianPanelIsReadFromItsPer100gColumn() {
        val reading = NutritionPanel.read(panel())!!
        assertEquals(kingston, reading.values)
        assertEquals(emptySet<Nutrient>(), reading.unsure)
        assertEquals(QuantityUnit.GRAM, reading.perUnit)
        assertEquals(13.3, reading.serving!!, 0.0)
        assertEquals(CarbBasis.AVAILABLE, reading.carbBasis)
        assertEquals(emptyList<Nutrient>(), reading.missing)
        assertTrue(reading.usable)
    }

    @Test
    fun aTiltedPhotoStillLinesLabelsUpWithTheirValues() {
        // 6 px down per 100 px across (about 3.4°): the per 100 g column sits 20 px lower than the labels.
        val angle = Math.toDegrees(kotlin.math.atan(0.06)).toFloat()
        assertEquals(kingston, NutritionPanel.read(panel(tilt = 6f), skewDegrees = angle)!!.values)
        // Turned the other way, by 8° (14 px per 100 px).
        val steeper = Math.toDegrees(kotlin.math.atan(-0.14)).toFloat()
        assertEquals(kingston, NutritionPanel.read(panel(tilt = -14f), skewDegrees = steeper)!!.values)
    }

    @Test
    fun withoutAHeadingTheServingSizeTellsTheColumnsApart() {
        val reading = NutritionPanel.read(panel(heading = false))!!
        assertEquals(kingston, reading.values)
        // Energy: 276 per 13.3 g is 2075 per 100 g, within 15% of 2080.
        assertEquals(emptySet<Nutrient>(), reading.unsure)
    }

    @Test
    fun withNeitherTheRightHandColumnIsTakenButMarkedUnsure() {
        val reading = NutritionPanel.read(panel(heading = false, servingSize = null))!!
        assertEquals(kingston, reading.values)
        assertEquals(kingston.keys, reading.unsure)
        assertNull(reading.serving)
    }

    @Test
    fun aDrinkIsPer100mLAndCaloriesBesideKilojoulesAreIgnored() {
        val words = listOf(
            line(0, at(0, "Serving size: 250mL")),
            line(30, at(160, "Per serve"), at(320, "Per 100 mL")),
            line(60, at(0, "Energy"), at(160, "263kJ (63Cal)"), at(320, "105kJ (25Cal)")),
            line(90, at(0, "Protein"), at(160, "0g"), at(320, "0g")),
            line(120, at(0, "Carbohydrate"), at(160, "14.5g"), at(320, "5.8g")),
            line(150, at(0, "- Sugars"), at(160, "14.5g"), at(320, "5.8g")),
            line(180, at(0, "Sodium"), at(160, "103mg"), at(320, "41mg")),
        ).flatten()
        val reading = NutritionPanel.read(words)!!
        assertEquals(QuantityUnit.MILLILITRE, reading.perUnit)
        assertEquals(250.0, reading.serving!!, 0.0)
        assertEquals(mapOf(Nutrient.ENERGY to 105.0, Nutrient.PROTEIN to 0.0, Nutrient.CARBOHYDRATE to 5.8,
            Nutrient.SUGARS to 5.8, Nutrient.SODIUM to 41.0), reading.values)
        assertEquals(listOf(Nutrient.FAT, Nutrient.SATURATED_FAT, Nutrient.FIBRE), reading.missing)
    }

    @Test
    fun ocrSlipsInNumbersAreCorrected() {
        val words = listOf(
            line(0, at(160, "per serve"), at(320, "per 100g")),
            line(30, at(0, "Energy"), at(160, "1,05OkJ"), at(320, "2,1OOkJ")),
            line(60, at(0, "Protein"), at(160, "3,2g"), at(320, "6,4g")),
            line(90, at(0, "Fat, total"), at(160, "l2.0g"), at(320, "24.Og")),
            line(120, at(0, "Carbohydrate"), at(160, "30.5g"), at(320, "6l.0g")),
            line(150, at(0, "Dietary fibre"), at(160, "less than 1g"), at(320, "<1g")),
        ).flatten()
        val reading = NutritionPanel.read(words)!!
        assertEquals(mapOf(Nutrient.ENERGY to 2100.0, Nutrient.PROTEIN to 6.4, Nutrient.FAT to 24.0,
            Nutrient.CARBOHYDRATE to 61.0, Nutrient.FIBRE to 1.0), reading.values)
        // "Less than": a second look.
        assertEquals(setOf(Nutrient.FIBRE), reading.unsure)
    }

    @Test
    fun percentDailyIntakeColumnsAreIgnored() {
        val words = listOf(
            line(0, at(150, "Per serve"), at(260, "%DI*"), at(350, "Per 100g")),
            line(30, at(0, "Energy"), at(150, "600kJ"), at(260, "7%"), at(350, "1200kJ")),
            line(60, at(0, "Protein"), at(150, "5.0g"), at(260, "10%"), at(350, "10.0g")),
            line(90, at(0, "Fat, total"), at(150, "4.0g"), at(260, "6%"), at(350, "8.0g")),
            line(120, at(0, "Carbohydrate"), at(150, "20.0g"), at(260, "6%"), at(350, "40.0g")),
        ).flatten()
        val reading = NutritionPanel.read(words)!!
        assertEquals(mapOf(Nutrient.ENERGY to 1200.0, Nutrient.PROTEIN to 10.0, Nutrient.FAT to 8.0,
            Nutrient.CARBOHYDRATE to 40.0), reading.values)
    }

    @Test
    fun aSplitHeadingAndUnitsInTheLabelsAreRead() {
        val words = listOf(
            line(0, at(160, "Per serve"), at(320, "Per 100 g")),
            line(30, at(0, "Energy (kJ)"), at(170, "276"), at(330, "2080")),
            line(60, at(0, "Sodium (mg)"), at(170, "73"), at(330, "549")),
            line(90, at(0, "Carbohydrate (g)"), at(170, "8.5"), at(330, "63.9")),
        ).flatten()
        assertEquals(mapOf(Nutrient.ENERGY to 2080.0, Nutrient.SODIUM to 549.0, Nutrient.CARBOHYDRATE to 63.9),
            NutritionPanel.read(words)!!.values)
    }

    @Test
    fun valuesThatDontAddUpAreMarked() {
        val words = listOf(
            line(0, at(160, "per serve"), at(320, "per 100g")),
            line(30, at(0, "Energy"), at(170, "100kJ"), at(330, "500kJ")), // Should be about 1,900 kJ.
            line(60, at(0, "Protein"), at(170, "1g"), at(330, "10g")),
            line(90, at(0, "Fat, total"), at(170, "1g"), at(330, "20g")),
            line(120, at(10, "- saturated"), at(170, "3g"), at(330, "30g")), // More than the fat.
            line(150, at(0, "Carbohydrate"), at(170, "4g"), at(330, "40g")),
            line(180, at(10, "- sugars"), at(170, "2g"), at(330, "20g")),
        ).flatten()
        val reading = NutritionPanel.read(words)!!
        assertEquals(setOf(Nutrient.ENERGY, Nutrient.FAT, Nutrient.SATURATED_FAT), reading.unsure)
    }

    @Test
    fun textAboveTheHeadingIsntReadAsThePanel() {
        val words = listOf(
            line(0, at(0, "Ingredients: wheat flour, sugar (25%), vegetable oil, salt 2g")),
            line(30, at(160, "per serve"), at(320, "per 100g")),
            line(60, at(0, "Carbohydrate"), at(170, "8.5g"), at(330, "63.9g")),
            line(90, at(10, "- sugars"), at(170, "5.8g"), at(330, "43.6g")),
        ).flatten()
        val reading = NutritionPanel.read(words)!!
        assertEquals(mapOf(Nutrient.CARBOHYDRATE to 63.9, Nutrient.SUGARS to 43.6), reading.values)
    }

    @Test
    fun usTotalCarbohydrateAndUkSaltAreUnderstood() {
        val us = listOf(
            line(0, at(160, "per serving"), at(320, "per 100g")),
            line(30, at(0, "Total Carbohydrate"), at(170, "20g"), at(330, "50g")),
        ).flatten()
        assertEquals(CarbBasis.TOTAL, NutritionPanel.read(us)!!.carbBasis)

        val uk = listOf(
            line(0, at(160, "per 30g"), at(320, "per 100g")),
            line(30, at(0, "Salt"), at(170, "0.3g"), at(330, "1.0g")),
        ).flatten()
        val reading = NutritionPanel.read(uk)!!
        assertEquals(400.0, reading.values[Nutrient.SODIUM]!!, 0.001)
        assertEquals(setOf(Nutrient.SODIUM), reading.unsure)
    }

    @Test
    fun aPhotoWithoutAPanelGivesNothingUsable() {
        assertNull(NutritionPanel.read(emptyList()))
        val words = line(0, at(0, "Best before 12 03 27"))
        val reading = NutritionPanel.read(words)
        assertTrue(reading == null || !reading.usable)
        assertFalse(NutritionPanel.read(line(0, at(0, "Protein"), at(170, "4g")))!!.usable)
    }
}
