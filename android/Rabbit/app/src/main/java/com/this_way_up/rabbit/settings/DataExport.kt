package com.this_way_up.rabbit.settings

import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.Nutrients
import com.this_way_up.rabbit.food.number
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.this_way_up.rabbit.events.*
import com.this_way_up.rabbit.events.ketoneText
import com.this_way_up.rabbit.health.MeasurementRange
import com.this_way_up.rabbit.health.exerciseLabel
import com.this_way_up.rabbit.health.local.LocalMeasurementStore
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve

/**
 * Export Saved Data: everything Rabbit keeps on the phone (logged events, plus the heart rate, steps, sleep,
 * workouts and water imported from Health Connect) as one CSV file, handed to Android's share sheet so it can go to email, Drive or
 * your care team. One row per event, sample or record: kind, start, end, value, unit, detail.
 */
object DataExport {
    /** Writes the CSV to the app's cache and returns a share-sheet intent for it. */
    suspend fun shareIntent(context: Context): Intent = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val unit = AppSettingsStore.getInstance(app).settings.value.glucoseUnit
        val events = EventLog.getInstance(app).also { it.ensureLoaded() }.events.value
        val history = LocalMeasurementStore(RabbitDatabase.getInstance(app)).read(MeasurementRange(Instant.EPOCH, Instant.now()))

        val dir = File(app.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // Only the latest export is kept.
        val file = File(dir, "rabbit-export-${LocalDate.now()}.csv")
        file.bufferedWriter().use { out ->
            fun row(vararg cells: Any?) = out.appendLine(cells.joinToString(",") { csv(it?.toString()) })
            row("kind", "start", "end", "value", "unit", "detail")
            for (e in events.sortedBy { it.time }) {
                val (value, valueUnit, detail) = when (e) {
                    is MealEvent -> Triple(e.entry.carbohydrate?.toString() ?: "", "g carbohydrate", mealDetail(app, e.entry))
                    is InsulinEvent -> Triple(e.units.toString(), "units", e.note)
                    is MedicationEvent -> Triple(e.dose.amount.toString(), e.dose.unit.code, listOfNotNull(e.dose.name, e.dose.strength, e.note).joinToString("; "))
                    is KetoneEvent -> Triple(ketoneText(e.mmolPerLiter), "mmol/L", e.note)
                    is MoodEvent -> Triple(e.mood.name.lowercase(), "", e.note)
                    is IllnessEvent -> Triple(e.phase.name.lowercase(), "", e.note)
                    is NoteEvent -> Triple("", "", e.text)
                }
                row(e.type.name.lowercase(), e.time, "", value, valueUnit, detail)
                // Each food in a meal on its own row, with its quantity and recorded nutrients.
                if (e is MealEvent) for (item in e.entry.items) {
                    row("meal item", e.time, "", item.nutrients[Nutrient.CARBOHYDRATE] ?: "", "g carbohydrate",
                        listOfNotNull(item.name, item.brand, item.quantity.describe().resolve(app), nutrientList(item.nutrients),
                            "basis ${item.facts.carbBasis.code}", "meal ${e.id}").joinToString("; "))
                }
            }
            for (s in history.heartRates.flatMap { it.samples }.sortedBy { it.time }.distinctBy { it.time to it.beatsPerMinute }) {
                row("heart rate", s.time, "", s.beatsPerMinute, "bpm", "")
            }
            for (s in history.steps.sortedBy { it.start }) row("steps", s.start, s.end, s.count, "steps", s.source.packageName)
            for (s in history.sleep.sortedBy { it.start }) {
                row("sleep", s.start, s.end, s.asleepDuration.toMinutes(), "minutes asleep", s.source.packageName)
            }
            for (s in history.exercise.sortedBy { it.start }) {
                val extras = listOfNotNull(s.distanceMeters?.let { "${Math.round(it)} m" }, s.energyKilocalories?.let { "${Math.round(it)} kcal" })
                row("workout", s.start, s.end, s.duration.toMinutes(), "minutes",
                    (listOf(exerciseLabel(s.exerciseType, s.title).resolve(app)) + extras + s.source.packageName +
                        listOfNotNull("manual entry".takeIf { s.source.manual })).joinToString("; "))
            }
            for (d in history.hydration.sortedBy { it.start }) {
                row("water", d.start, d.end, Math.round(d.volumeMilliliters), "ml",
                    d.source.packageName + if (d.source.manual) "; manual entry" else "")
            }
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.exports", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, app.getString(R.string.export_subject, LocalDate.now().toString()))
            .putExtra(Intent.EXTRA_TEXT, app.getString(R.string.export_text, app.getString(unit.label)))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        Intent.createChooser(send, app.getString(R.string.export_chooser)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** "Lunch; quick; protein 12 g; fat 8 g; notes", for a meal's row. Incomplete totals are marked "at least". */
    private fun mealDetail(context: Context, entry: MealEntry): String = listOfNotNull(
        entry.title.resolve(context),
        entry.method.code,
        nutrientList(entry.totals.nutrients, entry.totals.incomplete),
        "basis ${entry.totals.carbBasis.code}",
        entry.notes,
    ).joinToString("; ")

    private fun nutrientList(n: Nutrients, incomplete: Set<String> = emptySet()): String? =
        n.values.filterKeys { it != Nutrient.CARBOHYDRATE.code }.entries
            .joinToString("; ") { (code, v) -> "$code ${if (code in incomplete) "at least " else ""}${number(v)}" }
            .ifEmpty { null }

    /** Quotes a cell when it holds a comma, quote or line break. */
    private fun csv(value: String?): String {
        val v = value.orEmpty()
        return if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v
    }
}
