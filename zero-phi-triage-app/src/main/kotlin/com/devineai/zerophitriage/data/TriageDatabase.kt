package com.devineai.zerophitriage.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import java.security.MessageDigest
import kotlinx.coroutines.flow.Flow

/**
 * Zero-PHI Audit Record.
 *
 * Security invariant: stores ONLY post-scrub SHA-256 digest, boundary mode, verdict type,
 * span counts, and triggered RuleIds — never raw user input or raw PHI.
 */
@Entity(tableName = "triage_audit_log")
data class TriageAuditEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val timestampEpochMs: Long,
  val actionType: String,
  val boundaryName: String,
  val verdictType: String,
  val ruleIdsCsv: String,
  val spanCount: Int,
  val postScrubSha256: String
)

@Dao
interface TriageAuditDao {
  @Query("SELECT * FROM triage_audit_log ORDER BY timestampEpochMs DESC, id DESC LIMIT 100")
  fun observeRecent(): Flow<List<TriageAuditEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insert(entry: TriageAuditEntity)

  @Query("DELETE FROM triage_audit_log")
  suspend fun clearAll()
}

@Database(
  entities = [TriageAuditEntity::class],
  version = 1,
  exportSchema = true
)
abstract class TriageDatabase : RoomDatabase() {
  abstract fun auditDao(): TriageAuditDao

  companion object {
    @Volatile
    private var instance: TriageDatabase? = null

    fun getInstance(context: Context): TriageDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          TriageDatabase::class.java,
          "zero_phi_triage_audit.db"
        ).build().also { instance = it }
      }
    }
  }
}

object AuditHashUtil {
  fun sha256Hex(safeText: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
      .digest(safeText.toByteArray(Charsets.UTF_8))
    val hex = CharArray(digest.size * 2)
    val alphabet = "0123456789abcdef"
    for (i in digest.indices) {
      val v = digest[i].toInt() and 0xFF
      hex[i * 2] = alphabet[v ushr 4]
      hex[i * 2 + 1] = alphabet[v and 0x0F]
    }
    return String(hex)
  }
}
