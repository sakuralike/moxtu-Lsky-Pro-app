package sbs.moxtu.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "uploads")
data class UploadRecord(
    @PrimaryKey val id: String,
    val siteKey: String,
    val rootUrl: String,
    val version: String,
    val allowHttp: Boolean,
    val credentialScope: String,
    val filePath: String,
    val name: String,
    val mime: String,
    val params: String,
    val state: String = "QUEUED",
    val bytes: Long = 0,
    val total: Long = 0,
    val result: String = "",
    val error: String = "",
    val attempts: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "catalog_cache")
data class CacheRecord(@PrimaryKey val key: String, val content: String, val updatedAt: Long = System.currentTimeMillis())

@Dao
interface UploadDao {
    @Query("SELECT * FROM uploads WHERE siteKey = :siteKey ORDER BY createdAt DESC")
    fun observe(siteKey: String): Flow<List<UploadRecord>>
    @Query("SELECT * FROM uploads WHERE state = 'QUEUED' AND siteKey = :siteKey ORDER BY createdAt")
    suspend fun waiting(siteKey: String): List<UploadRecord>
    @Query("SELECT * FROM uploads WHERE id = :id")
    suspend fun get(id: String): UploadRecord?
    @Query("SELECT COUNT(*) FROM uploads WHERE state = 'RUNNING'")
    suspend fun activeCount(): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(record: UploadRecord)
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(records: List<UploadRecord>)
    @Query("UPDATE uploads SET state = 'RUNNING', bytes = 0, error = '', attempts = attempts + 1 WHERE id = :id AND state = 'QUEUED'")
    suspend fun claim(id: String): Int
    @Query("UPDATE uploads SET state = :state, bytes = :bytes, result = :result, error = :error WHERE id = :id AND state = :expected")
    suspend fun transition(id: String, expected: String, state: String, bytes: Long, result: String = "", error: String = ""): Int
    @Query("UPDATE uploads SET state = 'QUEUED', bytes = 0, error = '', attempts = 0 WHERE id = :id AND state IN ('PAUSED', 'FAILED', 'UNCERTAIN')")
    suspend fun retry(id: String): Int
    @Query("UPDATE uploads SET bytes = :bytes, total = :total WHERE id = :id AND state = 'RUNNING'")
    suspend fun progress(id: String, bytes: Long, total: Long)
    @Query("UPDATE uploads SET state = 'PAUSED', error = '切换站点后已暂停' WHERE siteKey = :siteKey AND state = 'QUEUED'")
    suspend fun pauseWaiting(siteKey: String)
    @Query("UPDATE uploads SET state = CASE WHEN state = 'RUNNING' THEN 'UNCERTAIN' ELSE 'PAUSED' END, error = '上次上传被中断，请确认服务器结果后重试' WHERE state IN ('RUNNING', 'QUEUED')")
    suspend fun recover()
    @Query("DELETE FROM uploads WHERE siteKey = :siteKey AND state IN ('SUCCESS','CANCELLED')")
    suspend fun clearFinished(siteKey: String)
}

@Dao
interface CacheDao {
    @Query("SELECT * FROM catalog_cache WHERE `key` = :key")
    suspend fun get(key: String): CacheRecord?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(record: CacheRecord)
    @Query("DELETE FROM catalog_cache WHERE substr(`key`, 1, length(:prefix)) = :prefix")
    suspend fun clear(prefix: String)
}

@Database(entities = [UploadRecord::class, CacheRecord::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun uploads(): UploadDao
    abstract fun cache(): CacheDao
}
