package com.devineai.zerophitriage.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.devineai.zerophitriage.metrics.PromptLatencyDao
import com.devineai.zerophitriage.metrics.PromptLatencyEntity
import com.devineai.zerophitriage.security.AuditHmacSigner
import com.devineai.zerophitriage.security.KeystoreSecurityManager
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Zero-PHI Tamper-Evident Audit Record (Schema v2).
 *
 * Security invariants:
 * - Zero raw prompt text, zero raw model output, and zero `Exception.message` strings on disk.
 * - `postScrubSha256` stores a Keystore-backed `HMAC-SHA256` digest (retaining column name for v1->v2
 *   migration compatibility while eliminating unsalted SHA-256 rainbow-table correlation).
 * - `prevEntryHmac` + `entryHmac` form a cryptographic hash chain across rows so deleted, inserted,
 *   or altered audit records are deterministically detectable.
 * - `firewallVerdict`, `verifierVerdict`, and `engineStatus` are cleanly separated so inference
 *   crashes, cancellations, and rejected hallucinations never pollute passed latency averages.
 */
@Entity(
  tableName = "triage_audit_log",
  indices = [
    Index(value = ["timestampEpochMs"], name = "index_triage_audit_log_timestampEpochMs"),
    Index(value = ["firewallVerdict"], name = "index_triage_audit_log_firewallVerdict"),
    Index(value = ["engineStatus"], name = "index_triage_audit_log_engineStatus")
  ]
)
data class TriageAuditEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val timestampEpochMs: Long,
  val actionType: String,
  val boundaryName: String,
  val verdictType: String,
  val ruleIdsCsv: String,
  val spanCount: Int,
  val postScrubSha256: String,
  @ColumnInfo(defaultValue = "'PASSED'")
  val firewallVerdict: String = "PASSED",
  @ColumnInfo(defaultValue = "'NOT_APPLICABLE'")
  val verifierVerdict: String = "NOT_APPLICABLE",
  @ColumnInfo(defaultValue = "'NOT_INVOKED'")
  val engineStatus: String = "NOT_INVOKED",
  @ColumnInfo(defaultValue = "'DETERMINISTIC_LOCAL'")
  val executionSource: String = "DETERMINISTIC_LOCAL",
  val triageCategory: String? = null,
  val decisionConfidence: Float? = null,
  val failureCode: String? = null,
  @ColumnInfo(defaultValue = "0")
  val latencyMs: Long = 0L,
  @ColumnInfo(defaultValue = "'LEGACY_V1'")
  val prevEntryHmac: String = AuditChainVerifier.GENESIS_HMAC,
  @ColumnInfo(defaultValue = "'LEGACY_V1'")
  val entryHmac: String = AuditChainVerifier.LEGACY_V1_HMAC
)

@Dao
interface TriageAuditDao {
  @Query("SELECT * FROM triage_audit_log ORDER BY timestampEpochMs DESC, id DESC LIMIT :limit")
  fun observeRecent(limit: Int = 100): Flow<List<TriageAuditEntity>>

  @Query("SELECT COUNT(*) FROM triage_audit_log")
  fun observeTotalCount(): Flow<Int>

  @Query(
    """
    SELECT COUNT(*) FROM triage_audit_log
    WHERE firewallVerdict IN ('BLOCKED_PRE_AI', 'BLOCKED_POST_AI')
       OR verifierVerdict = 'FAILED'
    """
  )
  fun observeBlockedCount(): Flow<Int>

  @Query(
    """
    SELECT AVG(latencyMs) FROM triage_audit_log
    WHERE actionType = 'AI_TRIAGE'
      AND firewallVerdict IN ('PASSED', 'SCRUBBED')
      AND engineStatus = 'SUCCESS'
      AND verifierVerdict = 'PASSED'
    """
  )
  suspend fun getAveragePassedTriageLatencyMs(): Double?

  @Query("SELECT entryHmac FROM triage_audit_log ORDER BY id DESC LIMIT 1")
  suspend fun getLatestEntryHmac(): String?

  @Query("SELECT * FROM triage_audit_log ORDER BY id ASC")
  suspend fun getAllOrderedAsc(): List<TriageAuditEntity>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertRaw(entry: TriageAuditEntity): Long

  @Transaction
  suspend fun appendChained(draft: TriageAuditEntity, signer: AuditHmacSigner): Long {
    val prev = getLatestEntryHmac() ?: AuditChainVerifier.GENESIS_HMAC
    val withPrev = draft.copy(prevEntryHmac = prev)
    val computedHmac = AuditChainVerifier.computeEntryHmac(withPrev, signer)
    return insertRaw(withPrev.copy(entryHmac = computedHmac))
  }

  @Query("DELETE FROM triage_audit_log")
  suspend fun clearAll(): Int
}

@Database(
  entities = [
    TriageAuditEntity::class,
    PromptLatencyEntity::class
  ],
  version = 3,
  exportSchema = true
)
abstract class TriageDatabase : RoomDatabase() {
  abstract fun auditDao(): TriageAuditDao
  abstract fun promptLatencyDao(): PromptLatencyDao

  companion object {
    const val LEGACY_PLAINTEXT_DB_NAME = "zero_phi_triage_audit.db"
    const val ENCRYPTED_DB_NAME = "zero_phi_triage_audit_enc.db"

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `firewallVerdict` TEXT NOT NULL DEFAULT 'PASSED'"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `verifierVerdict` TEXT NOT NULL DEFAULT 'NOT_APPLICABLE'"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `engineStatus` TEXT NOT NULL DEFAULT 'NOT_INVOKED'"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `executionSource` TEXT NOT NULL DEFAULT 'DETERMINISTIC_LOCAL'"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `triageCategory` TEXT"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `decisionConfidence` REAL"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `failureCode` TEXT"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `latencyMs` INTEGER NOT NULL DEFAULT 0"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `prevEntryHmac` TEXT NOT NULL DEFAULT 'LEGACY_V1'"
        )
        db.execSQL(
          "ALTER TABLE `triage_audit_log` ADD COLUMN `entryHmac` TEXT NOT NULL DEFAULT 'LEGACY_V1'"
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_triage_audit_log_timestampEpochMs` ON `triage_audit_log` (`timestampEpochMs`)"
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_triage_audit_log_firewallVerdict` ON `triage_audit_log` (`firewallVerdict`)"
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_triage_audit_log_engineStatus` ON `triage_audit_log` (`engineStatus`)"
        )
      }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `prompt_latency_logs` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `model_name` TEXT NOT NULL,
            `prompt_tag` TEXT NOT NULL,
            `latency_ms` INTEGER NOT NULL,
            `token_count` INTEGER NOT NULL,
            `is_success` INTEGER NOT NULL,
            `created_at_epoch_ms` INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_prompt_latency_logs_created_at_epoch_ms` ON `prompt_latency_logs` (`created_at_epoch_ms`)"
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_prompt_latency_logs_latency_ms` ON `prompt_latency_logs` (`latency_ms`)"
        )
      }
    }

    @Volatile
    private var instance: TriageDatabase? = null

    fun getInstance(context: Context): TriageDatabase {
      return instance ?: synchronized(this) {
        instance ?: buildEncryptedDatabase(context.applicationContext).also { instance = it }
      }
    }

    private fun buildEncryptedDatabase(appContext: Context): TriageDatabase {
      System.loadLibrary("sqlcipher")
      purgeLegacyPlaintextDbFiles(appContext)
      val dbKey = KeystoreSecurityManager.getOrCreateSqlCipherKey(appContext)
      val factory = SupportOpenHelperFactory(dbKey)
      return Room.databaseBuilder(
        appContext,
        TriageDatabase::class.java,
        ENCRYPTED_DB_NAME
      )
        .openHelperFactory(factory)
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
        // Intentionally NO fallbackToDestructiveMigration(): forensic clinical audit logs must never silently wipe.
        .build()
    }

    private fun purgeLegacyPlaintextDbFiles(appContext: Context) {
      val legacyFile = appContext.getDatabasePath(LEGACY_PLAINTEXT_DB_NAME)
      if (legacyFile.exists()) {
        appContext.deleteDatabase(LEGACY_PLAINTEXT_DB_NAME)
        File("${legacyFile.absolutePath}-wal").delete()
        File("${legacyFile.absolutePath}-shm").delete()
      }
    }
  }
}

data class ChainVerificationResult(
  val valid: Boolean,
  val verifiedRowCount: Int,
  val brokenAtRowId: Long? = null
)

object AuditChainVerifier {
  const val GENESIS_HMAC = "GENESIS"
  const val LEGACY_V1_HMAC = "LEGACY_V1"

  fun computeInputHmac(domainTag: String, canonicalPayload: String, signer: AuditHmacSigner): String =
    signer.hmacSha256Hex("AUDIT_INPUT_V2|$domainTag|$canonicalPayload")

  fun computeEntryHmac(entry: TriageAuditEntity, signer: AuditHmacSigner): String {
    val canonicalTuple = listOf(
      entry.prevEntryHmac,
      entry.timestampEpochMs.toString(),
      entry.actionType,
      entry.boundaryName,
      entry.verdictType,
      entry.ruleIdsCsv,
      entry.spanCount.toString(),
      entry.postScrubSha256,
      entry.firewallVerdict,
      entry.verifierVerdict,
      entry.engineStatus,
      entry.executionSource,
      entry.triageCategory.orEmpty(),
      entry.decisionConfidence?.let { "%.4f".format(java.util.Locale.US, it) }.orEmpty(),
      entry.failureCode.orEmpty(),
      entry.latencyMs.toString()
    ).joinToString("|")
    return signer.hmacSha256Hex("AUDIT_CHAIN_V2|$canonicalTuple")
  }

  fun verifyChain(
    entriesAsc: List<TriageAuditEntity>,
    signer: AuditHmacSigner
  ): ChainVerificationResult {
    var expectedPrev = GENESIS_HMAC
    var verified = 0
    for (row in entriesAsc) {
      if (row.entryHmac == LEGACY_V1_HMAC && row.prevEntryHmac == LEGACY_V1_HMAC) {
        expectedPrev = LEGACY_V1_HMAC
        continue
      }
      if (row.prevEntryHmac != expectedPrev) {
        return ChainVerificationResult(valid = false, verifiedRowCount = verified, brokenAtRowId = row.id)
      }
      val recomputed = computeEntryHmac(row, signer)
      val matches = MessageDigest.isEqual(
        recomputed.toByteArray(Charsets.UTF_8),
        row.entryHmac.toByteArray(Charsets.UTF_8)
      )
      if (!matches) {
        return ChainVerificationResult(valid = false, verifiedRowCount = verified, brokenAtRowId = row.id)
      }
      expectedPrev = row.entryHmac
      verified++
    }
    return ChainVerificationResult(valid = true, verifiedRowCount = verified, brokenAtRowId = null)
  }
}
