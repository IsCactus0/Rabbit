package com.this_way_up.rabbit.food

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class BarcodesTest {
    @Test
    fun barcodesAreCheckedAndPutInOneFormLikeTheServers() {
        assertEquals("9310072002095", Barcodes.normalise("9310072002095"))
        assertEquals("9310072002095", Barcodes.normalise(" 9310072002095 "))
        assertEquals("0012345678905", Barcodes.normalise("012345678905")) // UPC-A as EAN-13.
        assertEquals("9310072002095", Barcodes.normalise("09310072002095")) // GTIN-14 with a leading 0.
        assertEquals("96385074", Barcodes.normalise("96385074")) // EAN-8.
        assertNull(Barcodes.normalise("9310072002096")) // Wrong check digit.
        assertNull(Barcodes.normalise("93100720020"))
        assertNull(Barcodes.normalise("93100720020a5"))
        assertNull(Barcodes.normalise(""))
        assertNull(Barcodes.normalise(null))
    }

    @Test
    fun upcECodesBecomeTheUpcATheyStandFor() {
        // 0 425261 4 is UPC-A 042100005264.
        assertEquals("0042100005264", Barcodes.normaliseUpcE("04252614"))
        assertEquals("0042100005264", Barcodes.normaliseUpcE("0425261")) // No check digit: worked out.
        assertEquals("0042100005264", Barcodes.normaliseUpcE("425261")) // Number system 0 assumed.
        assertNull(Barcodes.normaliseUpcE("04252615")) // Wrong check digit.
        assertNull(Barcodes.normaliseUpcE("24252614")) // UPC-E's number system is 0 or 1.
        assertNull(Barcodes.normaliseUpcE("12345"))
    }

    @Test
    fun aFoodsBarcodeIsItsExternalIdWhenThatIsOne() {
        fun food(source: FoodSource) = Food(
            id = "f", name = "Food", brand = null,
            facts = NutritionFacts(100.0, QuantityUnit.GRAM, Nutrients(emptyMap()), CarbBasis.UNSPECIFIED, null),
            servings = emptyList(), source = source, createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH)

        assertEquals("9310072002095", food(FoodSource(FoodSourceType.PACKAGING, externalId = "9310072002095")).barcode)
        assertEquals("0012345678905", food(FoodSource(FoodSourceType.IMPORT, "Open Food Facts", "012345678905")).barcode)
        assertNull(food(FoodSource(FoodSourceType.IMPORT, "AUSNUT 2023", "F001463")).barcode)
        assertNull(food(FoodSource()).barcode)
    }
}
