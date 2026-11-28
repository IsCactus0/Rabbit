package com.this_way_up.rabbit.health.sync

import androidx.room.*

@Entity(tableName = "sync_state")
data class SyncState(
    @PrimaryKey val kind: String,
    val token: String,
    val phase: String,
    val start: String,
    val end: String,
    val pageToken: String? = null,
    val historyAccess: Boolean,
    val lastSuccess: String? = null,
    val lastError: String? = null,
    val warning: String? = null,
)
@Entity(tableName = "sync_seen", primaryKeys = ["kind", "packageName", "recordId"])
data class SyncSeen(val kind: String, val packageName: String, val recordId: String)

@Entity(tableName = "sync_settings")
data class SyncSettings(@PrimaryKey val id: Int = 1, val backgroundEnabled: Boolean = false, val lastError: String? = null)

data class SyncCounts(
    val heartRecords: Long,
    val stepRecords: Long,
    val samples: Long,
    val sleepSessions: Long = 0,
    val deletedRecords: Long = 0,
    val pendingUploads: Long = 0,
    val exerciseSessions: Long = 0,
    val drinks: Long = 0,
)

private const val NEXT_SEQ = "(SELECT IFNULL(MAX(seq), 0) + 1 FROM upload_queue)"

// Only fully contained, live intervals not seen in the finished snapshot. Boundary records and inaccessible archives remain intact.
private const val UNSEEN_IN_WINDOW = "kind = :kind AND deletedAt IS NULL " +
    "AND (startSeconds > :startSeconds OR (startSeconds = :startSeconds AND startNanos >= :startNanos)) " +
    "AND (endSeconds < :endSeconds OR (endSeconds = :endSeconds AND endNanos <= :endNanos)) " +
    "AND NOT EXISTS (SELECT 1 FROM sync_seen s WHERE s.kind = health_records.kind " +
    "AND s.packageName = health_records.packageName AND s.recordId = health_records.recordId)"

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_state WHERE kind = :kind") suspend fun state(kind: String): SyncState?
    @Query("SELECT * FROM sync_state ORDER BY kind") fun observeStates(): kotlinx.coroutines.flow.Flow<List<SyncState>>
    @Upsert suspend fun save(state: SyncState)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun seen(rows: List<SyncSeen>)
    @Query("DELETE FROM sync_seen WHERE kind = :kind") suspend fun clearSeen(kind: String)

    // A deletion is applied as queueDeletion then markDeleted, in one transaction.
    // Health Connect deletions carry only the record ID, which is unique in practice.
    @Query("INSERT OR REPLACE INTO upload_queue (kind, packageName, recordId, seq) SELECT kind, packageName, recordId, $NEXT_SEQ FROM health_records WHERE kind = :kind AND recordId = :id AND deletedAt IS NULL")
    suspend fun queueDeletion(kind: String, id: String)
    @Query("UPDATE health_records SET deletedAt = :deletedAt WHERE kind = :kind AND recordId = :id AND deletedAt IS NULL")
    suspend fun markDeleted(kind: String, id: String, deletedAt: String)

    // Reconciliation after a finished snapshot: queueReconciled then reconcile, in one transaction.
    @Query("INSERT OR REPLACE INTO upload_queue (kind, packageName, recordId, seq) SELECT kind, packageName, recordId, $NEXT_SEQ FROM health_records WHERE $UNSEEN_IN_WINDOW")
    suspend fun queueReconciled(kind: String, startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int)
    @Query("UPDATE health_records SET deletedAt = :deletedAt WHERE $UNSEEN_IN_WINDOW")
    suspend fun reconcile(kind: String, startSeconds: Long, startNanos: Int, endSeconds: Long, endNanos: Int, deletedAt: String)

    // 'heart', 'steps', 'sleep', 'exercise' and 'hydration' are MeasurementType ids (SQL needs literals).
    @Query("SELECT (SELECT COUNT(*) FROM health_records WHERE kind = 'heart' AND deletedAt IS NULL) AS heartRecords, " +
        "(SELECT COUNT(*) FROM health_records WHERE kind = 'steps' AND deletedAt IS NULL) AS stepRecords, " +
        "(SELECT COUNT(*) FROM heart_rate_samples INNER JOIN health_records USING(kind, packageName, recordId) WHERE health_records.deletedAt IS NULL) AS samples, " +
        "(SELECT COUNT(*) FROM health_records WHERE kind = 'sleep' AND deletedAt IS NULL) AS sleepSessions, " +
        "(SELECT COUNT(*) FROM health_records WHERE deletedAt IS NOT NULL) AS deletedRecords, " +
        "(SELECT COUNT(*) FROM upload_queue) AS pendingUploads, " +
        "(SELECT COUNT(*) FROM health_records WHERE kind = 'exercise' AND deletedAt IS NULL) AS exerciseSessions, " +
        "(SELECT COUNT(*) FROM health_records WHERE kind = 'hydration' AND deletedAt IS NULL) AS drinks")
    fun observeCounts(): kotlinx.coroutines.flow.Flow<SyncCounts>
    @Query("SELECT * FROM sync_settings WHERE id = 1") suspend fun settings(): SyncSettings?
    @Query("SELECT * FROM sync_settings WHERE id = 1") fun observeSettings(): kotlinx.coroutines.flow.Flow<SyncSettings?>
    @Upsert suspend fun settings(settings: SyncSettings)
    @Query("DELETE FROM sync_state") suspend fun clearStates()
    @Query("DELETE FROM sync_seen") suspend fun clearSeen()
}
