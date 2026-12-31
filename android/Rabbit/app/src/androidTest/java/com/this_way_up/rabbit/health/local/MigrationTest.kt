package com.this_way_up.rabbit.health.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import com.this_way_up.rabbit.events.DoseUnit
import com.this_way_up.rabbit.events.MedicationDose
import com.this_way_up.rabbit.events.MedicationEvent
import com.this_way_up.rabbit.food.entry
import org.junit.runner.RunWith
import java.time.Instant

/** Builds a real version-1 database from its exported schema, then opens it with every migration. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @Test fun version1WaterAndActivityMoveToTheHealthConnectOutbox() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "rabbit-migration-test.db"
        context.deleteDatabase(name)
        try {
            createVersion(context, name, 1) { db ->
                db.execSQL("INSERT INTO event_water (id, timeMillis, volumeMilliliters, note) VALUES ('w', 600000, 250.0, NULL)")
                db.execSQL("INSERT INTO event_activity (id, timeMillis, minutes, note) VALUES ('a', 3600000, 25.0, 'Walk')")
                db.execSQL("INSERT INTO event_meals (id, timeMillis, carbsGrams, note) VALUES ('m', 1000, 45.0, NULL)")
                db.execSQL("INSERT INTO upload_queue (kind, packageName, recordId, seq) VALUES ('event', 'rabbit', 'w', 1), ('event', 'rabbit', 'm', 2)")
            }
            val migrated = Room.databaseBuilder(context, RabbitDatabase::class.java, name)
                .addMigrations(*RabbitDatabase.ALL_MIGRATIONS).build()
            try {
                // First DAO access runs the migration and Room's schema validation.
                val writes = migrated.healthWrites().all().associateBy { it.id }
                assertEquals(setOf("w", "a"), writes.keys)
                assertEquals("hydration", writes.getValue("w").kind)
                assertEquals(540000L, writes.getValue("w").startMillis) // The minute before it was logged.
                assertEquals(250.0, writes.getValue("w").volumeMilliliters!!, 0.0)
                assertEquals("exercise", writes.getValue("a").kind)
                assertEquals(3600000L - 25 * 60000, writes.getValue("a").startMillis)
                assertEquals("Walk", writes.getValue("a").notes)
                // Other events are untouched, and only the meal's upload is still queued.
                assertEquals(listOf("m"), migrated.events().all().map { it.id })
                assertEquals(listOf("m"), migrated.measurements().pendingUploads(10).map { it.recordId })
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun version3MealsBecomeQuickMealEntries() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "rabbit-migration-test-3.db"
        context.deleteDatabase(name)
        try {
            createVersion(context, name, 3) { db ->
                db.execSQL("INSERT INTO event_meals (id, timeMillis, carbsGrams, note) VALUES ('m', 1000, 45.5, 'Chicken wrap')")
                db.execSQL("INSERT INTO event_ketones (id, timeMillis, mmolPerLiter, note) VALUES ('k', 2000, 0.4, NULL)")
                db.execSQL("INSERT INTO upload_queue (kind, packageName, recordId, seq) VALUES ('event', 'rabbit', 'm', 1), ('event', 'rabbit', 'k', 2)")
            }
            val migrated = Room.databaseBuilder(context, RabbitDatabase::class.java, name)
                .addMigrations(*RabbitDatabase.ALL_MIGRATIONS).build()
            try {
                val entry = migrated.foods().mealEntry("m")!!.entry()
                assertEquals(45.5, entry.carbohydrate!!, 0.0)
                assertEquals("Chicken wrap", entry.name)
                assertEquals(com.this_way_up.rabbit.food.MealMethod.QUICK, entry.method)
                assertEquals(com.this_way_up.rabbit.food.CarbBasis.UNSPECIFIED, entry.totals.carbBasis)
                // Nothing else was known, so nothing else is recorded (not zeros).
                assertEquals(setOf("carbohydrate"), entry.totals.nutrients.values.keys)
                // The meal is queued as a meal entry now; the ketone reading is untouched.
                val queued = migrated.measurements().pendingUploads(10).map { it.kind to it.recordId }.toSet()
                assertEquals(setOf("event" to "k", "meal_entry" to "m"), queued)
                assertEquals(listOf("k"), migrated.events().all().map { it.id })
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun version4GainsMedicationAndKeepsWhatWasLogged() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "rabbit-migration-test-4.db"
        context.deleteDatabase(name)
        try {
            createVersion(context, name, 4) { db ->
                db.execSQL("INSERT INTO event_insulin (id, timeMillis, units, note) VALUES ('i', 1000, 4.5, 'Lunch')")
                db.execSQL("INSERT INTO upload_queue (kind, packageName, recordId, seq) VALUES ('event', 'rabbit', 'i', 1)")
            }
            val migrated = Room.databaseBuilder(context, RabbitDatabase::class.java, name)
                .addMigrations(*RabbitDatabase.ALL_MIGRATIONS).build()
            try {
                val dose = MedicationEvent("m", Instant.ofEpochMilli(2000), MedicationDose("Example", "200 mg", 2.0, DoseUnit.TABLET))
                migrated.events().save(dose)
                assertEquals(setOf("i", "m"), migrated.events().all().map { it.id }.toSet())
                assertEquals(listOf("i"), migrated.measurements().pendingUploads(10).map { it.recordId })
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    /** Creates [name] with the tables of schema [version] (from app/schemas, packaged as test assets). */
    private fun createVersion(context: Context, name: String, version: Int, seed: (android.database.sqlite.SQLiteDatabase) -> Unit) {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets
            .open("com.this_way_up.rabbit.health.local.RabbitDatabase/$version.json").bufferedReader().use {
                JSONObject(it.readText()).getJSONObject("database")
            }
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (index in 0 until entities.length()) {
                val entity = entities.getJSONObject(index)
                fun sql(raw: String) = raw.replace("\${TABLE_NAME}", entity.getString("tableName"))
                db.execSQL(sql(entity.getString("createSql")))
                val indices = entity.optJSONArray("indices")
                if (indices != null) for (i in 0 until indices.length()) db.execSQL(sql(indices.getJSONObject(i).getString("createSql")))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
            seed(db)
            db.version = version
        }
    }
}
