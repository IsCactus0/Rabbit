package com.this_way_up.rabbit.health.local

import androidx.room.*
import com.this_way_up.rabbit.events.EventLog.Companion.EVENT_KIND
import kotlinx.coroutines.flow.Flow

// Interval overlap with nanosecond precision, using a half-open query range.
private const val OVERLAP = "(startSeconds < :endSeconds OR (startSeconds = :endSeconds AND startNanos < :endNanos)) AND (endSeconds > :startSeconds OR (endSeconds = :startSeconds AND endNanos > :startNanos))"

// The same overlap, qualified for queries that join a child table (which may have its own time columns).
private const val RECORD_OVERLAP = "(health_records.startSeconds < :endSeconds OR (health_records.startSeconds = :endSeconds AND health_records.startNanos < :endNanos)) AND (health_records.endSeconds > :startSeconds OR (health_records.endSeconds = :startSeconds AND health_records.endNanos > :startNanos))"

// The next queue position: always above every queued row, so a re-queued record moves past its earlier entry.
private const val NEXT_SEQ = "(SELECT IFNULL(MAX(seq), 0) + 1 FROM upload_queue)"

@Dao
interface MeasurementDao {
    /** Live (not deleted) records overlapping the range. */
    @Query("SELECT * FROM health_records WHERE deletedAt IS NULL AND $OVERLAP ORDER BY startSeconds, startNanos, kind, packageName, recordId")
    suspend fun records(startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int): List<StoredRecord>

    @Query("SELECT heart_rate_samples.* FROM heart_rate_samples INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL AND $RECORD_OVERLAP")
    suspend fun samples(startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int): List<StoredSample>

    @Query("SELECT sleep_sessions.* FROM sleep_sessions INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL AND $RECORD_OVERLAP")
    suspend fun sleepSessions(startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int): List<StoredSleepSession>

    @Query("SELECT sleep_stages.* FROM sleep_stages INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL AND $RECORD_OVERLAP")
    suspend fun sleepStages(startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int): List<StoredSleepStage>

    @Query("SELECT exercise_sessions.* FROM exercise_sessions INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL AND $RECORD_OVERLAP")
    suspend fun exerciseSessions(startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int): List<StoredExerciseSession>

    /** Includes deleted records, so a stale import cannot silently replace a newer deletion's record. */
    @Query("SELECT * FROM health_records WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId")
    suspend fun record(kind: String, packageName: String, recordId: String): StoredRecord?

    @Upsert suspend fun upsert(record: StoredRecord)
    @Insert suspend fun insertSamples(samples: List<StoredSample>)
    @Query("DELETE FROM heart_rate_samples WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId")
    suspend fun deleteSamples(kind: String, packageName: String, recordId: String)
    @Upsert suspend fun upsertSleepSession(session: StoredSleepSession)
    @Upsert suspend fun upsertExerciseSession(session: StoredExerciseSession)
    @Query("DELETE FROM sleep_stages WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId")
    suspend fun deleteSleepStages(kind: String, packageName: String, recordId: String)
    @Insert suspend fun insertSleepStages(stages: List<StoredSleepStage>)
    @Insert suspend fun insertImport(receipt: StoredImport)
    @Query("SELECT * FROM imports ORDER BY id DESC LIMIT 1")
    suspend fun lastImport(): StoredImport?
    @Query("DELETE FROM health_records") suspend fun deleteRecords()
    @Query("DELETE FROM imports") suspend fun deleteImports()

    // Upload queue. Call queueUpload in the same transaction as the record change it describes.
    @Query("INSERT OR REPLACE INTO upload_queue (kind, packageName, recordId, seq) VALUES (:kind, :packageName, :recordId, $NEXT_SEQ)")
    suspend fun queueUpload(kind: String, packageName: String, recordId: String)
    @Query("SELECT * FROM upload_queue ORDER BY seq LIMIT :limit")
    suspend fun pendingUploads(limit: Int): List<QueuedUpload>
    /** Removes the entry only if it has not been re-queued since it was read. */
    @Query("DELETE FROM upload_queue WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId AND seq = :seq")
    suspend fun acknowledgeUpload(kind: String, packageName: String, recordId: String, seq: Long)
    /** Clears queued Health Connect records; logged events ([EVENT_KIND]) stay queued. */
    @Query("DELETE FROM upload_queue WHERE kind <> '$EVENT_KIND'") suspend fun clearHealthUploads()

    // Server upload (see ServerUploader). Deleted records and kinds the server can't take yet stay queued.
    /** Queued live records of [kinds], oldest change first. */
    @Query("SELECT upload_queue.* FROM upload_queue INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL AND upload_queue.kind IN (:kinds) ORDER BY upload_queue.seq LIMIT :limit")
    suspend fun uploadable(kinds: List<String>, limit: Int): List<QueuedUpload>
    @Query("SELECT * FROM heart_rate_samples WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId ORDER BY ordinal")
    suspend fun samplesFor(kind: String, packageName: String, recordId: String): List<StoredSample>
    @Query("SELECT * FROM sleep_sessions WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId")
    suspend fun sleepSessionFor(kind: String, packageName: String, recordId: String): StoredSleepSession?
    @Query("SELECT * FROM sleep_stages WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId ORDER BY ordinal")
    suspend fun sleepStagesFor(kind: String, packageName: String, recordId: String): List<StoredSleepStage>
    @Query("SELECT * FROM exercise_sessions WHERE kind = :kind AND packageName = :packageName AND recordId = :recordId")
    suspend fun exerciseSessionFor(kind: String, packageName: String, recordId: String): StoredExerciseSession?
    /** Queued live records of one kind. */
    @Query("SELECT COUNT(*) FROM upload_queue INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL AND upload_queue.kind = :kind")
    suspend fun uploadableRecords(kind: String): Int
    /** Heart-rate samples belonging to queued live records. */
    @Query("SELECT COUNT(*) FROM heart_rate_samples AS s INNER JOIN upload_queue AS q ON q.kind = s.kind AND q.packageName = s.packageName AND q.recordId = s.recordId INNER JOIN health_records AS r ON r.kind = s.kind AND r.packageName = s.packageName AND r.recordId = s.recordId WHERE r.deletedAt IS NULL")
    suspend fun uploadableSamples(): Int
    @Query("SELECT COUNT(*) FROM upload_queue") suspend fun queuedRecords(): Int
    /** Queue entries of one kind, whether or not a record exists for them (logged events have none). */
    @Query("SELECT COUNT(*) FROM upload_queue WHERE kind = :kind") suspend fun queued(kind: String): Int

    /**
     * Changes whenever any record is saved, updated, deleted or restored, or the archive is cleared. Acknowledged
     * uploads can also change it (they leave the queue); that only causes an extra refresh.
     */
    @Query("SELECT IFNULL(MAX(seq), 0) FROM upload_queue")
    fun observeLastChange(): Flow<Long>
}
