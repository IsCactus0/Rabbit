package com.this_way_up.rabbit.food

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A word read from a photo of a label, with its box in the upright photo's pixels. */
data class PanelWord(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centreX: Float get() = (left + right) / 2
    val centreY: Float get() = (top + bottom) / 2
    val height: Float get() = bottom - top
}

/**
 * What a nutrition panel said: [values] per 100 g (or 100 mL, [perUnit]) in Rabbit's units (kJ, g, mg), the serving
 * size in the same unit, and which values deserve a second look ([unsure]): taken from a column that had to be guessed,
 * a "less than", converted from Calories, or not adding up with the others. Never saved as is: it fills in the
 * ingredient editor, for the person to check against the pack.
 */
data class PanelReading(
    val values: Map<Nutrient, Double>,
    val unsure: Set<Nutrient>,
    val perUnit: QuantityUnit,
    val serving: Double?,
    val carbBasis: CarbBasis,
) {
    /** The panel's usual rows that weren't found. */
    val missing: List<Nutrient> get() = NutritionPanel.labelNutrients.filter { it !in values }

    /** Enough to be worth opening the editor with: carbohydrate, or at least three values. */
    val usable: Boolean get() = Nutrient.CARBOHYDRATE in values || values.size >= 3
}

/**
 * Reads a nutrition information panel from words and their positions (from on-device text recognition), with the
 * layout of Australian and New Zealand panels in mind: a "per serving" and a "per 100 g" (or 100 mL) column, rows for
 * energy, protein, fat (total, saturated), carbohydrate (sugars), dietary fibre and sodium, and the serving size above.
 *
 * - **Rows** are built from words left to right, joining a word to the row whose last word it overlaps vertically, so a
 *   slightly tilted photo still lines labels up with their values.
 * - **The per-100 column** is found from its heading ("per 100g", "Quantity per 100 mL"), and each row's value is the
 *   number nearest it. Without a heading, a row's two numbers are told apart by the serving size (per 100 = per serve ×
 *   100 / serving); failing that, the right-hand one is taken and marked unsure. %DI columns are ignored.
 * - **OCR slips** are corrected inside numbers (O → 0, l → 1), thousands separators dropped and decimal commas read.
 * - **Checks:** sugars no more than carbohydrate, saturated fat no more than fat, the macronutrients no more than about
 *   100 g per 100 g, and energy close to what the macronutrients give; values failing one are marked unsure.
 */
object NutritionPanel {
    /** The rows every Australian panel has (sugar alcohols and caffeine are only there sometimes). */
    val labelNutrients = listOf(
        Nutrient.ENERGY, Nutrient.PROTEIN, Nutrient.FAT, Nutrient.SATURATED_FAT,
        Nutrient.CARBOHYDRATE, Nutrient.SUGARS, Nutrient.FIBRE, Nutrient.SODIUM,
    )

    /**
     * The panel in [words], or null when there's nothing like one. [skewDegrees] is how far the photo's text runs
     * clockwise from level (text recognition reports it per line): the words are turned back by it first, so rows line
     * up even in a photo taken at an angle.
     */
    fun read(words: List<PanelWord>, skewDegrees: Float = 0f): PanelReading? {
        val cleaned = straighten(words, skewDegrees)
            .mapNotNull { w -> fixDigits(w.text).trim().takeIf { it.isNotEmpty() }?.let { w.copy(text = it) } }
        if (cleaned.isEmpty()) return null
        val rows = rows(cleaned)
        val width = (cleaned.maxOf { it.right } - cleaned.minOf { it.left }).coerceAtLeast(1f)

        val header = rows.firstNotNullOfOrNull { per100Heading(it) }
        val perUnit = header?.unit ?: QuantityUnit.GRAM
        val serving = rows.firstNotNullOfOrNull { servingSize(it, perUnit) }
        val totalCarbohydrate = rows.any { TOTAL_CARBS.containsMatchIn(it.text) }

        val values = linkedMapOf<Nutrient, Double>()
        val unsure = mutableSetOf<Nutrient>()
        for (row in rows) {
            if (header != null && row.centreY <= header.y) continue
            val label = labelOf(row) ?: continue
            if (label.nutrient in values) continue
            val numbers = numbers(row).filter { it.unit != "%" }.let { all -> label.prefer(all) }
            if (numbers.isEmpty()) continue
            val (picked, sure) = pick(numbers, header, serving, width, row.height) ?: continue
            val (value, exact) = label.convert(picked) ?: continue
            values[label.nutrient] = round(value)
            if (!sure || !exact || picked.lessThan) unsure += label.nutrient
        }
        if (values.isEmpty()) return null
        check(values, unsure, perUnit)
        return PanelReading(values, unsure, perUnit, serving,
            if (totalCarbohydrate) CarbBasis.TOTAL else CarbBasis.AVAILABLE)
    }

    // Rows

    /** Each word turned [degrees] anticlockwise about the origin (its box keeps its size, around its new centre). */
    private fun straighten(words: List<PanelWord>, degrees: Float): List<PanelWord> {
        if (abs(degrees) < 0.1f) return words
        val r = Math.toRadians(degrees.toDouble())
        val cos = kotlin.math.cos(r).toFloat()
        val sin = kotlin.math.sin(r).toFloat()
        return words.map { w ->
            val x = w.centreX * cos + w.centreY * sin
            val y = -w.centreX * sin + w.centreY * cos
            val halfWidth = (w.right - w.left) / 2
            val halfHeight = w.height / 2
            w.copy(left = x - halfWidth, top = y - halfHeight, right = x + halfWidth, bottom = y + halfHeight)
        }
    }

    private class Row(val words: List<PanelWord>) {
        val text: String = words.joinToString(" ") { it.text }
        val centreY: Float = words.map { it.centreY }.average().toFloat()
        val height: Float = words.map { it.height }.average().toFloat()
    }

    private fun rows(words: List<PanelWord>): List<Row> {
        val rows = mutableListOf<MutableList<PanelWord>>()
        for (word in words.sortedBy { it.left }) {
            val best = rows
                .filter { it.last().right <= word.left + word.height } // to its left (a little overlap allowed)
                .maxByOrNull { overlap(it.last(), word) }
            if (best != null && overlap(best.last(), word) >= 0.5f) best += word else rows += mutableListOf(word)
        }
        return rows.map { Row(it) }.sortedBy { it.centreY }
    }

    /** How much two words overlap vertically, as a share of the shorter one. */
    private fun overlap(a: PanelWord, b: PanelWord): Float {
        val shared = min(a.bottom, b.bottom) - max(a.top, b.top)
        return if (shared <= 0) 0f else shared / min(a.height, b.height).coerceAtLeast(1f)
    }

    // Numbers

    private class Number(val value: Double, val unit: String?, val lessThan: Boolean, val x: Float)

    /**
     * A number, maybe after "<" or "less than", maybe with its unit. It must end where the number does (never "4" out of
     * "4.5") and its unit where a word does.
     */
    private val NUMBER = Regex(
        """(?i)(<|less\s+than\s*)?(\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:[.,]\d+)?)\s*(kj|kcal|cal|mg|µg|ug|mcg|ml|gm|g|%)?(?![a-z\d]|[.,]\d)""")
    private val THOUSANDS = Regex("""\d{1,3}(,\d{3})+(\.\d+)?""")

    private fun numbers(row: Row): List<Number> {
        val starts = mutableListOf<Int>()
        val text = buildString {
            row.words.forEachIndexed { i, w ->
                if (i > 0) append(' ')
                starts += length
                append(w.text)
            }
        }
        return NUMBER.findAll(text).mapNotNull { m ->
            val digits = m.groupValues[2]
            // "1,050" is a thousand and fifty (kJ); "24,1" is a decimal comma.
            val value = (if (THOUSANDS.matches(digits)) digits.replace(",", "") else digits.replace(',', '.'))
                .toDoubleOrNull() ?: return@mapNotNull null
            // The words the number came from, for its position.
            val covered = row.words.indices.filter { i ->
                val start = starts[i]
                val end = start + row.words[i].text.length
                start < m.range.last + 1 && end > m.range.first
            }
            if (covered.isEmpty()) return@mapNotNull null
            val unit = m.groupValues[3].lowercase().let { if (it == "gm") "g" else it }.ifEmpty { null }
            Number(value, unit, m.groupValues[1].isNotEmpty(),
                covered.map { row.words[it].centreX }.average().toFloat())
        }.toList()
    }

    /** O and o next to a digit are 0, and l, I and | are 1, inside words that are mostly a number. */
    private fun fixDigits(text: String): String {
        if (text.none { it.isDigit() }) return text
        // Again until nothing changes, so "1OO" becomes "100" one letter at a time.
        var fixed = text
        while (true) {
            val next = fixed
                .replace(Regex("""(?<=\d)[Oo]|[Oo](?=\d)"""), "0")
                .replace(Regex("""(?<=\d)[lI|]|[lI|](?=\d)"""), "1")
            if (next == fixed) return fixed
            fixed = next
        }
    }

    // Column headings and the serving size

    private class Heading(val x: Float, val y: Float, val unit: QuantityUnit)

    private val PER_100 = Regex("""(?i)(?<!\d)100\s*(g|gm|ml|m1)(?![a-z])""")

    private fun per100Heading(row: Row): Heading? {
        // A nutrient's row, or a serving size of 100 g, isn't a heading.
        if (labelOf(row) != null || SERVING_SIZE.containsMatchIn(row.text) || SERVINGS_PER.containsMatchIn(row.text)) return null
        for ((i, word) in row.words.withIndex()) {
            // "100g" in one word, or "100" then "g".
            val joined = word.text + (row.words.getOrNull(i + 1)?.let { " " + it.text } ?: "")
            val m = PER_100.find(joined)
            if (m != null && m.range.first < word.text.length) {
                val unit = if (m.groupValues[1].lowercase().startsWith("m")) QuantityUnit.MILLILITRE else QuantityUnit.GRAM
                val x = if (m.range.last >= word.text.length) (word.left + row.words[i + 1].right) / 2 else word.centreX
                return Heading(x, row.centreY, unit)
            }
        }
        return null
    }

    private val SERVING_SIZE = Regex("""(?i)serv(ing|e)\s*size""")
    private val SERVINGS_PER = Regex("""(?i)servings?\s+per\s+(pack|pkt|container|bottle|can|box|bag|tub|jar)""")
    private val TOTAL_CARBS = Regex("""(?i)total\s+carbo""")

    private fun servingSize(row: Row, unit: QuantityUnit): Double? {
        if (!SERVING_SIZE.containsMatchIn(row.text)) return null
        val number = numbers(row).firstOrNull { n ->
            when (n.unit) {
                null -> true
                "g" -> unit == QuantityUnit.GRAM
                "ml" -> unit == QuantityUnit.MILLILITRE
                else -> false
            }
        } ?: return null
        return number.value.takeIf { it > 0 }
    }

    // Labels

    /** A row's nutrient, how its numbers are read, and in which unit. */
    private class Label(val nutrient: Nutrient, val defaultUnit: String, val target: String, val factor: Double = 1.0) {
        /** Energy rows often give kJ and Calories side by side: kJ when there are any. */
        fun prefer(numbers: List<Number>): List<Number> =
            if (target == "kj" && numbers.any { it.unit == "kj" }) numbers.filter { it.unit == "kj" || it.unit == null } else numbers

        /** The value in Rabbit's unit, and whether it came over exactly (Calories and salt are converted). */
        fun convert(n: Number): Pair<Double, Boolean>? {
            val unit = n.unit ?: defaultUnit
            val grams = when (unit) {
                "g" -> n.value
                "mg" -> n.value / 1_000
                "µg", "ug", "mcg" -> n.value / 1_000_000
                else -> null
            }
            return when (target) {
                "kj" -> when (unit) {
                    "kj" -> n.value to true
                    "kcal", "cal" -> n.value * 4.184 to false
                    else -> null
                }
                "mg" -> grams?.let { it * 1_000 * factor to (factor == 1.0) }
                else -> grams?.let { it * factor to (factor == 1.0) }
            }
        }
    }

    private fun labelOf(row: Row): Label? {
        val words = row.words.takeWhile { w -> w.text.none { it.isDigit() } && !w.text.startsWith("<") }
        val t = words.joinToString(" ") { it.text }.lowercase().replace(Regex("[^a-z ]"), " ").replace(Regex(" +"), " ").trim()
        if (t.isEmpty()) return null
        val calories = "cal" in t && "kj" !in t
        return when {
            "satur" in t -> Label(Nutrient.SATURATED_FAT, "g", "g")
            listOf("trans", "polyunsat", "monounsat", "omega", "cholesterol").any { it in t } -> null
            "polyol" in t || "sugar alcohol" in t -> Label(Nutrient.SUGAR_ALCOHOLS, "g", "g")
            "fat" in t -> Label(Nutrient.FAT, "g", "g")
            listOf("added sugar", "free sugar", "lactose", "galactose", "glucose", "fructose", "sucrose").any { it in t } -> null
            "sugar" in t -> Label(Nutrient.SUGARS, "g", "g")
            "carbo" in t -> Label(Nutrient.CARBOHYDRATE, "g", "g")
            "fibre" in t || "fiber" in t -> Label(Nutrient.FIBRE, "g", "g")
            "protein" in t || "prot" in t -> Label(Nutrient.PROTEIN, "g", "g")
            "sodi" in t -> Label(Nutrient.SODIUM, "mg", "mg")
            // UK-style panels give salt, which is 40% sodium.
            t == "salt" || t.startsWith("salt ") -> Label(Nutrient.SODIUM, "g", "mg", factor = 0.4)
            "caffeine" in t -> Label(Nutrient.CAFFEINE, "mg", "mg")
            "energ" in t -> Label(Nutrient.ENERGY, if (calories) "kcal" else "kj", "kj")
            "calorie" in t -> Label(Nutrient.ENERGY, "kcal", "kj")
            else -> null
        }
    }

    // Choosing the per-100 value

    private fun pick(numbers: List<Number>, heading: Heading?, serving: Double?, width: Float, rowHeight: Float): Pair<Number, Boolean>? {
        if (numbers.isEmpty()) return null
        if (heading != null) {
            val byDistance = numbers.sortedBy { abs(it.x - heading.x) }
            val best = byDistance[0]
            val d1 = abs(best.x - heading.x)
            val d2 = byDistance.getOrNull(1)?.let { abs(it.x - heading.x) }
            val clear = (d2 == null || d2 > 2 * d1 + rowHeight) && d1 < width * 0.25f
            return best to clear
        }
        // No heading: per serve on the left, per 100 on the right, told apart by the serving size when it's known.
        if (numbers.size >= 2 && serving != null) {
            val (a, b) = numbers.sortedBy { it.x }.takeLast(2)
            fun matches(perServe: Double, per100: Double) =
                abs(per100 - perServe * 100 / serving) <= max(0.15 * per100, 0.3)
            if (matches(a.value, b.value)) return b to true
            if (matches(b.value, a.value)) return a to true
        }
        return numbers.maxBy { it.x } to false
    }

    // Checks

    private fun check(values: Map<Nutrient, Double>, unsure: MutableSet<Nutrient>, unit: QuantityUnit) {
        fun v(n: Nutrient) = values[n]
        if (v(Nutrient.SUGARS) != null && v(Nutrient.CARBOHYDRATE) != null && v(Nutrient.SUGARS)!! > v(Nutrient.CARBOHYDRATE)!! + 0.5)
            unsure += listOf(Nutrient.SUGARS, Nutrient.CARBOHYDRATE)
        if (v(Nutrient.SATURATED_FAT) != null && v(Nutrient.FAT) != null && v(Nutrient.SATURATED_FAT)!! > v(Nutrient.FAT)!! + 0.5)
            unsure += listOf(Nutrient.SATURATED_FAT, Nutrient.FAT)
        val macros = listOf(Nutrient.PROTEIN, Nutrient.FAT, Nutrient.CARBOHYDRATE, Nutrient.FIBRE)
        if (unit == QuantityUnit.GRAM && macros.sumOf { v(it) ?: 0.0 } > 105) unsure += macros.filter { it in values }
        val energy = v(Nutrient.ENERGY)
        if (energy != null && listOf(Nutrient.PROTEIN, Nutrient.FAT, Nutrient.CARBOHYDRATE).all { it in values }) {
            val expected = 17 * v(Nutrient.PROTEIN)!! + 37 * v(Nutrient.FAT)!! + 17 * v(Nutrient.CARBOHYDRATE)!! + 8 * (v(Nutrient.FIBRE) ?: 0.0)
            if (abs(energy - expected) > max(0.25 * energy, 150.0)) unsure += Nutrient.ENERGY
        }
    }

    private fun round(value: Double): Double = Math.round(value * 1000) / 1000.0
}
