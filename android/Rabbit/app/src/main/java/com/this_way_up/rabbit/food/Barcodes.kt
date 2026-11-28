package com.this_way_up.rabbit.food

/**
 * Product barcodes (GTINs), checked and put in one form, the same as the Rabbit server's: 8, 13 or 14 digits, a
 * 12-digit UPC-A as its 13-digit EAN form (a leading 0), a 14-digit GTIN with a leading 0 as its 13 digits, and the
 * check digit right. So a product scanned as UPC-A on one pack and EAN-13 on another is the same ingredient.
 */
object Barcodes {
    fun normalise(scanned: String?): String? {
        var digits = scanned?.trim().orEmpty()
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
        if (digits.length == 12) digits = "0$digits"
        else if (digits.length == 14 && digits[0] == '0') digits = digits.substring(1)
        return digits.takeIf { it.length in setOf(8, 13, 14) && checkDigitIsRight(it) }
    }

    /**
     * A UPC-E code (the short barcode on small US packs: 6 digits, or 7–8 with its number system and check digit) as
     * the UPC-A it stands for, normalised; null when it isn't one. EAN-8s are also 8 digits, so this is only for codes
     * the scanner read as UPC-E.
     */
    fun normaliseUpcE(scanned: String?): String? {
        val digits = scanned?.trim().orEmpty()
        if (!digits.all { it in '0'..'9' }) return null
        val (system, body, check) = when (digits.length) {
            6 -> Triple('0', digits, null)
            7 -> Triple(digits[0], digits.substring(1), null)
            8 -> Triple(digits[0], digits.substring(1, 7), digits[7])
            else -> return null
        }
        if (system != '0' && system != '1') return null
        val d = body
        val manufacturerAndProduct = when (d[5]) {
            '0', '1', '2' -> "${d[0]}${d[1]}${d[5]}0000${d[2]}${d[3]}${d[4]}"
            '3' -> "${d[0]}${d[1]}${d[2]}00000${d[3]}${d[4]}"
            '4' -> "${d[0]}${d[1]}${d[2]}${d[3]}00000${d[4]}"
            else -> "${d[0]}${d[1]}${d[2]}${d[3]}${d[4]}0000${d[5]}"
        }
        val upcA = "$system$manufacturerAndProduct"
        val withCheck = upcA + (check ?: checkDigitFor(upcA))
        return normalise(withCheck)
    }

    /** GS1's check: the data digits weighted 3, 1, 3, … from the right; the last digit brings the sum to a multiple of 10. */
    fun checkDigitIsRight(digits: String): Boolean = digits.length >= 2 && checkDigitFor(digits.dropLast(1)) == digits.last()

    private fun checkDigitFor(data: String): Char {
        var sum = 0
        data.reversed().forEachIndexed { i, c -> sum += (c - '0') * (if (i % 2 == 0) 3 else 1) }
        return '0' + (10 - sum % 10) % 10
    }
}

/** The product barcode this food was saved with (from a scan, or Open Food Facts), normalised; null if none. */
val Food.barcode: String? get() = Barcodes.normalise(source.externalId)
