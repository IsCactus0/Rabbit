package com.this_way_up.rabbit.food

import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.text
import java.util.Locale

/**
 * The nutrients Rabbit knows how to show, each with a stable [code] used in storage and on the server. Values are
 * kept as a map by code ([Nutrients]), so adding a nutrient is a new entry here and nothing else; codes this version
 * doesn't know (from newer data or an import) are kept, not dropped.
 */
enum class Nutrient(
    val code: String,
    @StringRes val label: Int,
    /** In a sentence: "12g protein". */
    @StringRes val inline: Int,
    /** Its unit's code (for rounding); shown through [amount] and [fieldFormat]. */
    val unitCode: String,
    /** An amount of it: "45g", "1200 kJ". */
    @StringRes val amount: Int,
    /** Its input's label: "Protein (g)". */
    @StringRes val fieldFormat: Int,
) {
    /** As recorded: see [CarbBasis] for which definition. Rabbit never subtracts fibre from it. */
    CARBOHYDRATE("carbohydrate", R.string.nutrient_carbohydrate, R.string.nutrient_carbohydrate_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    PROTEIN("protein", R.string.nutrient_protein, R.string.nutrient_protein_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    FAT("fat", R.string.nutrient_fat, R.string.nutrient_fat_inline, "g", R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    FIBRE("fibre", R.string.nutrient_fibre, R.string.nutrient_fibre_inline, "g", R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    SUGARS("sugars", R.string.nutrient_sugars, R.string.nutrient_sugars_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    SATURATED_FAT("saturated_fat", R.string.nutrient_saturated_fat, R.string.nutrient_saturated_fat_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    ENERGY("energy_kj", R.string.nutrient_energy, R.string.nutrient_energy_inline, "kJ",
        R.string.nutrient_amount_kilojoules, R.string.nutrient_field_kilojoules),
    SODIUM("sodium_mg", R.string.nutrient_sodium, R.string.nutrient_sodium_inline, "mg",
        R.string.nutrient_amount_milligrams, R.string.nutrient_field_milligrams),

    // From imports (AUSNUT), shown when a food has some: see [extra].
    /**
     * Sugar alcohols (polyols) counted in [CARBOHYDRATE] when known. AUSNUT counts sorbitol, mannitol, maltitol and
     * glycerol; erythritol and xylitol are in neither of its carbohydrate figures.
     */
    SUGAR_ALCOHOLS("sugar_alcohols", R.string.nutrient_sugar_alcohols, R.string.nutrient_sugar_alcohols_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    STARCH("starch", R.string.nutrient_starch, R.string.nutrient_starch_inline, "g", R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    ADDED_SUGARS("added_sugars", R.string.nutrient_added_sugars, R.string.nutrient_added_sugars_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    FREE_SUGARS("free_sugars", R.string.nutrient_free_sugars, R.string.nutrient_free_sugars_inline, "g",
        R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    ALCOHOL("alcohol", R.string.nutrient_alcohol, R.string.nutrient_alcohol_inline, "g", R.string.nutrient_amount_grams, R.string.nutrient_field_grams),
    CAFFEINE("caffeine_mg", R.string.nutrient_caffeine, R.string.nutrient_caffeine_inline, "mg",
        R.string.nutrient_amount_milligrams, R.string.nutrient_field_milligrams),
    ;

    /** Its input's label: "Protein (g)". */
    val fieldLabel: UiText get() = text(fieldFormat, text(label))

    companion object {
        fun fromCode(code: String): Nutrient? = entries.firstOrNull { it.code == code }
        /** Shown up front; the rest go in the expandable details. */
        val main = listOf(CARBOHYDRATE, PROTEIN, FAT)
        val details = listOf(FIBRE, SUGARS, SATURATED_FAT, ENERGY, SODIUM)
        /** Mostly from imports: shown in details only when a food or meal has some. */
        val extra = listOf(SUGAR_ALCOHOLS, STARCH, ADDED_SUGARS, FREE_SUGARS, ALCOHOL, CAFFEINE)
        /**
         * The ingredient editor's fields: the usual ones, sugar alcohols (for adjusted carbohydrate) and caffeine (to
         * look at beside glucose). The other extras are kept as they were (from imports) but not asked for.
         */
        val editable = main + details + SUGAR_ALCOHOLS + CAFFEINE
        /** The quick meal form's More details: protein, fat, the usual details and caffeine (a coffee, say). */
        val quick = listOf(PROTEIN, FAT) + details + CAFFEINE
    }
}

/**
 * Which carbohydrate definition a value uses. Australian and NZ labels (and the Australian Food Composition
 * Database) give *available* carbohydrate, which already excludes fibre; US labels and many databases give *total*
 * carbohydrate by difference, which includes it. Values are kept as recorded and never converted.
 */
enum class CarbBasis(val code: String, @StringRes val label: Int) {
    AVAILABLE("available", R.string.carb_basis_available),
    TOTAL("total", R.string.carb_basis_total),
    UNSPECIFIED("unspecified", R.string.carb_basis_unspecified),
    /** Only on totals: the items used different definitions. */
    MIXED("mixed", R.string.carb_basis_mixed),
    ;

    companion object {
        fun fromCode(code: String?): CarbBasis = entries.firstOrNull { it.code == code } ?: UNSPECIFIED
    }
}

/** Nutrient amounts by [Nutrient.code]. A nutrient that isn't known is absent, never 0. */
data class Nutrients(val values: Map<String, Double> = emptyMap()) {
    operator fun get(nutrient: Nutrient): Double? = values[nutrient.code]

    /** A copy with [nutrient] set, or removed (unknown) when [value] is null. */
    fun with(nutrient: Nutrient, value: Double?): Nutrients =
        Nutrients(if (value == null) values - nutrient.code else values + (nutrient.code to value))

    fun scaled(factor: Double): Nutrients = Nutrients(values.mapValues { it.value * factor })

    val isEmpty: Boolean get() = values.isEmpty()

    companion object {
        fun of(vararg pairs: Pair<Nutrient, Double?>): Nutrients =
            Nutrients(pairs.mapNotNull { (n, v) -> v?.let { n.code to it } }.toMap())
    }
}

/** How a quantity is measured. Grams and millilitres never convert into each other (no densities are assumed). */
enum class QuantityUnit(val code: String, @StringRes val short: Int) {
    GRAM("g", R.string.unit_grams),
    MILLILITRE("ml", R.string.unit_millilitres),
    SERVING("serving", R.string.unit_serving),
    ;

    val isMeasure: Boolean get() = this != SERVING

    companion object {
        fun fromCode(code: String?): QuantityUnit? = entries.firstOrNull { it.code == code }
    }
}

/**
 * A named portion ("1 slice", "1 bar"). [amount] and [unit] (grams or millilitres) are its weight or volume when
 * known; a serving without one can only be used with per-serving nutrition, never converted to grams.
 */
data class Serving(val label: String, val amount: Double? = null, val unit: QuantityUnit? = null) {
    val measured: Boolean get() = amount != null && amount > 0 && unit?.isMeasure == true
}

/**
 * A food's nutrition, as given: values are per [perAmount] of [perUnit] (100 g or 100 mL preferred), or, when
 * [perUnit] is [QuantityUnit.SERVING], per [perAmount] of [perServing] (usually 1). [carbBasis] says which
 * carbohydrate definition the values use.
 */
data class NutritionFacts(
    val perAmount: Double,
    val perUnit: QuantityUnit,
    val nutrients: Nutrients,
    val carbBasis: CarbBasis = CarbBasis.UNSPECIFIED,
    val perServing: Serving? = null,
) {
    companion object {
        fun per100g(nutrients: Nutrients, basis: CarbBasis = CarbBasis.UNSPECIFIED) =
            NutritionFacts(100.0, QuantityUnit.GRAM, nutrients, basis)
    }
}

/** An amount eaten: grams, millilitres, or a count of [serving]. */
data class Quantity(val amount: Double, val unit: QuantityUnit, val serving: Serving? = null) {
    init {
        require(unit != QuantityUnit.SERVING || serving != null) { "A serving quantity needs its serving." }
    }

    fun scaled(factor: Double) = copy(amount = amount * factor)

    /** "150 g", "2 × 1 slice", "1.5 × 1 cup". */
    fun describe(): UiText = when (unit) {
        QuantityUnit.SERVING -> text(R.string.quantity_servings, number(amount), serving!!.label)
        else -> text(R.string.quantity_measure, number(amount), text(unit.short))
    }
}

/**
 * How many of the facts' reference amounts [quantity] is, or null when it can't be known without inventing a
 * conversion: grams for a food given per serving with no known serving weight, a weightless serving for a food given
 * per 100 g, or grams for a food given per 100 mL.
 */
fun NutritionFacts.factorFor(quantity: Quantity): Double? {
    if (!(quantity.amount >= 0) || !(perAmount > 0)) return null
    return when (perUnit) {
        QuantityUnit.GRAM, QuantityUnit.MILLILITRE -> when {
            quantity.unit == perUnit -> quantity.amount / perAmount
            quantity.unit == QuantityUnit.SERVING -> {
                val s = quantity.serving ?: return null
                if (s.measured && s.unit == perUnit) quantity.amount * s.amount!! / perAmount else null
            }
            else -> null
        }
        QuantityUnit.SERVING -> {
            val base = perServing ?: return null
            when {
                quantity.unit == QuantityUnit.SERVING && quantity.serving?.label == base.label -> quantity.amount / perAmount
                // A different serving, or grams: only through known weights in the same unit.
                base.measured -> {
                    val measure = when {
                        quantity.unit.isMeasure -> quantity.amount to quantity.unit
                        quantity.serving?.measured == true -> quantity.amount * quantity.serving.amount!! to quantity.serving.unit!!
                        else -> return null
                    }
                    if (measure.second != base.unit) null else measure.first / base.amount!! / perAmount
                }
                else -> null
            }
        }
    }
}

/** The nutrients in [quantity], or null when it can't be worked out (see [factorFor]). */
fun NutritionFacts.nutrientsFor(quantity: Quantity): Nutrients? = factorFor(quantity)?.let(nutrients::scaled)

/**
 * A meal's totals: each nutrient summed over the items that know it. [incomplete] lists nutrients some items
 * know and others don't, so the sum is a lower bound; a nutrient no item knows is simply absent.
 */
data class NutritionTotals(
    val nutrients: Nutrients = Nutrients(),
    val incomplete: Set<String> = emptySet(),
    val carbBasis: CarbBasis = CarbBasis.UNSPECIFIED,
) {
    operator fun get(nutrient: Nutrient): Double? = nutrients[nutrient]
    fun isIncomplete(nutrient: Nutrient) = nutrient.code in incomplete
}

/** Adds up [parts] (each item's nutrients and carbohydrate basis); see [NutritionTotals]. */
fun totalOf(parts: List<Pair<Nutrients, CarbBasis>>): NutritionTotals {
    if (parts.isEmpty()) return NutritionTotals()
    val codes = parts.flatMap { it.first.values.keys }.toSet()
    val values = mutableMapOf<String, Double>()
    val incomplete = mutableSetOf<String>()
    for (code in codes) {
        val known = parts.mapNotNull { it.first.values[code] }
        values[code] = known.sum()
        if (known.size < parts.size) incomplete += code
    }
    val bases = parts.filter { it.first.values.containsKey(Nutrient.CARBOHYDRATE.code) }.map { it.second }.toSet()
    val basis = when {
        bases.isEmpty() -> CarbBasis.UNSPECIFIED
        bases.size == 1 -> bases.single()
        else -> CarbBasis.MIXED
    }
    return NutritionTotals(Nutrients(values), incomplete, basis)
}

/** "45", "4.5", "0.25": up to two decimal places, without trailing zeros. */
fun number(value: Double): String {
    val rounded = Math.round(value * 100) / 100.0
    return if (rounded == Math.floor(rounded)) rounded.toLong().toString()
    else String.format(Locale.getDefault(), "%.2f", rounded).trimEnd('0').trimEnd('.', ',')
}

/** "45g"-style text for one nutrient, or null when unknown; "≥" marks an incomplete total. */
fun amountText(value: Double?, nutrient: Nutrient, incomplete: Boolean = false): UiText? {
    value ?: return null
    val shown = when (nutrient.unitCode) {
        "g" -> if (value >= 10) Math.round(value).toString() else number(Math.round(value * 10) / 10.0)
        else -> Math.round(value).toString()
    }
    val amount = text(nutrient.amount, shown)
    return if (incomplete) text(R.string.nutrient_amount_at_least, amount) else amount
}

/**
 * How much of a food's sugar alcohols to take off its carbohydrate for the adjusted figure (Settings → Food).
 * Sugar alcohols are counted in carbohydrate but only partly absorbed, by an amount that depends on the sugar alcohol
 * and the person, so the adjusted figure is an estimate shown beside the recorded carbohydrate, never instead of it.
 * Nothing stored changes, so it applies to meals logged before it was turned on too.
 */
enum class SugarAlcoholAdjustment(val fraction: Double?, @StringRes val label: Int, @StringRes val description: Int) {
    OFF(null, R.string.adjusted_carbs_off, R.string.adjusted_carbs_off_description),
    HALF(0.5, R.string.adjusted_carbs_half, R.string.adjusted_carbs_half_description),
    ALL(1.0, R.string.adjusted_carbs_all, R.string.adjusted_carbs_all_description),
}

/**
 * Carbohydrate with some or all sugar alcohols taken off: [grams] after taking off [subtracted]. [incomplete] when
 * some items' sugar alcohols (or carbohydrate) weren't known, so the true figure may be lower.
 */
data class AdjustedCarbohydrate(val grams: Double, val subtracted: Double, val incomplete: Boolean)

/**
 * The adjusted carbohydrate under [adjustment], or null when it's off, carbohydrate is unknown, or no sugar alcohols
 * are known (most typed-in foods): an unknown amount is never treated as none.
 */
fun NutritionTotals.adjustedCarbohydrate(adjustment: SugarAlcoholAdjustment): AdjustedCarbohydrate? {
    val fraction = adjustment.fraction ?: return null
    val carbohydrate = this[Nutrient.CARBOHYDRATE] ?: return null
    val sugarAlcohols = this[Nutrient.SUGAR_ALCOHOLS]?.takeIf { it > 0 } ?: return null
    val subtracted = minOf(sugarAlcohols * fraction, carbohydrate)
    return AdjustedCarbohydrate(
        grams = carbohydrate - subtracted,
        subtracted = subtracted,
        incomplete = isIncomplete(Nutrient.SUGAR_ALCOHOLS) || isIncomplete(Nutrient.CARBOHYDRATE),
    )
}
