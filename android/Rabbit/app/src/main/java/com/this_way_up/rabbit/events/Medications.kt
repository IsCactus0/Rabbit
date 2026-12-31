package com.this_way_up.rabbit.events

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.pump.amount
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.plural
import java.time.Instant

/** What a dose is counted in. [code] is stored on the phone and the server, so it never changes. */
enum class DoseUnit(val code: String, @StringRes val label: Int, @PluralsRes val amount: Int) {
    TABLET("tablet", R.string.dose_unit_tablet, R.plurals.dose_tablets),
    CAPSULE("capsule", R.string.dose_unit_capsule, R.plurals.dose_capsules),
    MILLILITRE("ml", R.string.dose_unit_ml, R.plurals.dose_ml),
    MILLIGRAM("mg", R.string.dose_unit_mg, R.plurals.dose_mg),
    MICROGRAM("mcg", R.string.dose_unit_mcg, R.plurals.dose_mcg),
    GRAM("g", R.string.dose_unit_g, R.plurals.dose_g),
    PUFF("puff", R.string.dose_unit_puff, R.plurals.dose_puffs),
    DROP("drop", R.string.dose_unit_drop, R.plurals.dose_drops),
    PATCH("patch", R.string.dose_unit_patch, R.plurals.dose_patches),
    OTHER("dose", R.string.dose_unit_other, R.plurals.dose_other),
    ;

    companion object {
        /** A code from a newer version reads as a plain dose rather than losing the entry. */
        fun fromCode(code: String?): DoseUnit = entries.firstOrNull { it.code == code } ?: OTHER
    }
}

/** What was taken: "Example", "200 mg" each, 2 tablets. [strength] is as typed, or null when it wasn't given. */
data class MedicationDose(val name: String, val strength: String?, val amount: Double, val unit: DoseUnit) {
    /** The same medication at the same strength, however it was capitalised. */
    val key: Pair<String, String?> get() = name.lowercase() to strength?.lowercase()?.replace(" ", "")
}

/** "2 tablets", "0.5 tablets", "200 mg". */
fun MedicationDose.amountText(): UiText = plural(unit.amount, if (amount == 1.0) 1 else 2, amount(amount, 3))

/** A dose from what was typed, tidied, or null while it's missing its name or an amount above zero. */
fun medicationDose(name: String, strength: String, amount: String, unit: DoseUnit): MedicationDose? {
    fun tidy(text: String) = text.trim().replace(Regex("\\s+"), " ")
    val taken = amount.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    return MedicationDose(tidy(name).ifEmpty { return null }, tidy(strength).ifEmpty { null }, taken, unit)
}

/**
 * The medications to offer when logging: each one logged before, latest first, with the dose last taken. There's no
 * separate list to keep: deleting every entry of one takes it off, and a restore from the server brings them back.
 */
fun recentMedications(events: List<LoggedEvent>, limit: Int = 8): List<MedicationDose> =
    events.filterIsInstance<MedicationEvent>().filter { it.deletedAt == null }.sortedByDescending { it.time }
        .map { it.dose }.distinctBy { it.key }.take(limit)

/** A medication or supplement taken. A deleted one is kept, with when, so the deletion reaches the server. */
data class MedicationEvent(
    override val id: String,
    override val time: Instant,
    val dose: MedicationDose,
    val note: String? = null,
    val deletedAt: Instant? = null,
) : LoggedEvent { override val type get() = EventType.MEDICATION }
