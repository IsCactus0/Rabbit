package com.this_way_up.rabbit.health.local

import com.this_way_up.rabbit.food.*
import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import com.this_way_up.rabbit.events.*
import com.this_way_up.rabbit.health.sync.*
import com.this_way_up.rabbit.health.write.HealthWriteDao
import com.this_way_up.rabbit.health.write.PendingHealthWrite
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        StoredRecord::class,
        StoredSample::class,
        StoredSleepSession::class,
        StoredSleepStage::class,
        StoredExerciseSession::class,
        StoredImport::class,
        QueuedUpload::class,
        SyncState::class,
        SyncSeen::class,
        SyncSettings::class,
        StoredInsulin::class,
        StoredMedication::class,
        StoredKetones::class,
        StoredMood::class,
        StoredIllness::class,
        StoredNote::class,
        PendingHealthWrite::class,
        StoredFood::class,
        StoredSavedMeal::class,
        StoredMealEntry::class],
    version = 5,
    exportSchema = true)
abstract class RabbitDatabase : RoomDatabase() {
    abstract fun measurements(): MeasurementDao
    abstract fun sync(): SyncDao
    abstract fun events(): EventDao
    abstract fun healthWrites(): HealthWriteDao
    abstract fun foods(): FoodDao

    companion object {
        /**
         * Every migration, oldest first. Each schema change needs an explicit Migration here.
         */
        val ALL_MIGRATIONS: Array<Migration> by lazy { arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5) }

        /** Medication and supplement doses. Nothing already stored changes. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS event_medication (id TEXT NOT NULL, timeMillis INTEGER NOT NULL, name TEXT NOT NULL, strength TEXT, amount REAL NOT NULL, unit TEXT NOT NULL, note TEXT, deletedAt INTEGER, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_event_medication_timeMillis ON event_medication (timeMillis)")
            }
        }

        /**
         * The food database: foods, saved meals and meal entries (nutrition snapshots). Every meal already logged
         * becomes a quick meal entry with the same ID: its carbohydrate (definition not recorded), and its old note
         * (what was eaten) as the entry's name. They're queued again as meal entries, and event_meals is dropped.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS foods (id TEXT NOT NULL, name TEXT NOT NULL, brand TEXT, factsJson TEXT NOT NULL, servingsJson TEXT NOT NULL, sourceType TEXT NOT NULL, sourceProvider TEXT, sourceId TEXT, sourceNote TEXT, favourite INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, deletedAt INTEGER, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_foods_name ON foods (name)")
                db.execSQL("CREATE TABLE IF NOT EXISTS saved_meals (id TEXT NOT NULL, name TEXT NOT NULL, notes TEXT, favourite INTEGER NOT NULL, yieldServings REAL NOT NULL, itemsJson TEXT NOT NULL, lastUsedAt INTEGER, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, deletedAt INTEGER, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS meal_entries (id TEXT NOT NULL, timeMillis INTEGER NOT NULL, category TEXT NOT NULL, name TEXT, notes TEXT, method TEXT NOT NULL, itemsJson TEXT NOT NULL, totalsJson TEXT NOT NULL, savedMealId TEXT, servings REAL, revision INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, deletedAt INTEGER, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_meal_entries_timeMillis ON meal_entries (timeMillis)")
                db.execSQL("""
                    INSERT INTO meal_entries (id, timeMillis, category, name, notes, method, itemsJson, totalsJson, savedMealId, servings, revision, createdAt, updatedAt, deletedAt)
                    SELECT id, timeMillis, 'meal', note, NULL, 'quick', '[]',
                        '{"v":1,"values":{"carbohydrate":' || carbsGrams || '},"incomplete":[],"carbBasis":"unspecified"}',
                        NULL, NULL, 1, timeMillis, timeMillis, NULL
                    FROM event_meals
                """.trimIndent())
                db.execSQL("DELETE FROM upload_queue WHERE kind = 'event' AND recordId IN (SELECT id FROM event_meals)")
                db.execSQL("INSERT OR REPLACE INTO upload_queue (kind, packageName, recordId, seq) SELECT 'meal_entry', 'rabbit', id, (SELECT IFNULL(MAX(seq), 0) + 1 FROM upload_queue) FROM event_meals")
                db.execSQL("DROP TABLE event_meals")
            }
        }

        /** Logged activity's chosen type (walk, swim…), waiting with it to be written to Health Connect. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE health_writes ADD COLUMN exerciseType INTEGER")
            }
        }

        /**
         * Drinks and activity logged in Rabbit move to Health Connect: their event tables are dropped, and their
         * rows wait in health_writes until ManualHealthLog writes them (a drink as the minute before it was logged,
         * activity as its minutes ending when it was logged).
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS health_writes (id TEXT NOT NULL, kind TEXT NOT NULL, startMillis INTEGER NOT NULL, endMillis INTEGER NOT NULL, volumeMilliliters REAL, title TEXT, notes TEXT, PRIMARY KEY(id))")
                db.execSQL("INSERT INTO health_writes (id, kind, startMillis, endMillis, volumeMilliliters, title, notes) SELECT id, 'hydration', timeMillis - 60000, timeMillis, volumeMilliliters, NULL, note FROM event_water WHERE volumeMilliliters > 0")
                db.execSQL("INSERT INTO health_writes (id, kind, startMillis, endMillis, volumeMilliliters, title, notes) SELECT id, 'exercise', timeMillis - CAST(minutes * 60000 AS INTEGER), timeMillis, NULL, 'Activity', note FROM event_activity WHERE minutes > 0")
                // Their event uploads are moot: the records reach the server through Health Connect instead.
                db.execSQL("DELETE FROM upload_queue WHERE kind = 'event' AND (recordId IN (SELECT id FROM event_water) OR recordId IN (SELECT id FROM event_activity))")
                // Workouts and drinks upload once more, now carrying their recording method (manual or not).
                db.execSQL("INSERT OR REPLACE INTO upload_queue (kind, packageName, recordId, seq) SELECT kind, packageName, recordId, (SELECT IFNULL(MAX(seq), 0) + 1 FROM upload_queue) FROM health_records WHERE kind IN ('hydration', 'exercise')")
                db.execSQL("DROP TABLE event_water")
                db.execSQL("DROP TABLE event_activity")
            }
        }

        const val NAME = "rabbit.db"
        /** The database before the reset. It's deleted on first open; Health Connect sync then re-reads everything. */
        private const val OLD_NAME = "rabbit-health.db"

        @Volatile private var instance: RabbitDatabase? = null
        fun getInstance(context: Context): RabbitDatabase = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                app.deleteDatabase(OLD_NAME)
                Room.databaseBuilder(app, RabbitDatabase::class.java, NAME)
                    .addMigrations(*ALL_MIGRATIONS)
                    // No destructive fallback: future schema versions must explicitly migrate saved data.
                    .build()
            }.also { instance = it }
        }
    }
}
