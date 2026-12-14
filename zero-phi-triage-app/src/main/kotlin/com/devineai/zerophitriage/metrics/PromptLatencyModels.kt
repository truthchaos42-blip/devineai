package com.devineai.zerophitriage.metrics

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.FirewallResult
import com.devineai.core.firewall.TrustBoundary
import kotlinx.coroutines.flow.Flow

enum class SlugValidationError {
  EMPTY,
  INVALID_CHARACTERS_OR_LENGTH,
  MISSING_ALPHA_CHAR,
  NUMERIC_IDENTIFIER_PATTERN,
  PHI_DETECTED
}

object TelemetrySlugValidator {
  const val MAX_SLUG_LEN = 48
  private val SAFE_SLUG_REGEX = Regex("^[A-Za-z0-9_.:-]{1,$MAX_SLUG_LEN}$")
  private val FORBIDDEN_DIGIT_ID_REGEX = Regex("""(?:\b\d{3}[-_.]?\d{2}[-_.]?\d{4}\b|\d{7,})""")
  private val firewall = FirewallEngine(maxInputChars = 256)

  fun isValidModelName(raw: String?): Boolean = validate(raw).isSuccess
  fun isValidPromptTag(raw: String?): Boolean = validate(raw).isSuccess
  fun isValidSlug(raw: String?): Boolean = validate(raw).isSuccess

  fun validate(raw: String?): Result<String> {
    val cleaned = raw?.trim().orEmpty()
    if (cleaned.isEmpty()) {
      return Result.failure(SlugValidationException(SlugValidationError.EMPTY))
    }
    if (!SAFE_SLUG_REGEX.matches(cleaned)) {
      return Result.failure(SlugValidationException(SlugValidationError.INVALID_CHARACTERS_OR_LENGTH))
    }
    if (!cleaned.any { it in 'A'..'Z' || it in 'a'..'z' }) {
      return Result.failure(SlugValidationException(SlugValidationError.MISSING_ALPHA_CHAR))
    }
    if (FORBIDDEN_DIGIT_ID_REGEX.containsMatchIn(cleaned)) {
      return Result.failure(SlugValidationException(SlugValidationError.NUMERIC_IDENTIFIER_PATTERN))
    }
    val scan = firewall.scan(cleaned, TrustBoundary.EGRESS_EXTERNAL)
    if (scan is FirewallResult.BlockedResult) {
      return Result.failure(SlugValidationException(SlugValidationError.PHI_DETECTED))
    }
    return Result.success(cleaned)
  }

  fun requireSafeSlug(raw: String, fieldName: String): String =
    validate(raw).getOrElse { err ->
      val code = (err as? SlugValidationException)?.code ?: SlugValidationError.INVALID_CHARACTERS_OR_LENGTH
      throw SlugValidationException(code)
    }
}

class SlugValidationException(
  val code: SlugValidationError
) : IllegalArgumentException("INVALID_TELEMETRY_SLUG:${code.name}") {
  val error: SlugValidationError get() = code
}

@Entity(
  tableName = "prompt_latency_logs",
  indices = [
    Index(value = ["created_at_epoch_ms"], name = "index_prompt_latency_logs_created_at_epoch_ms"),
    Index(value = ["latency_ms"], name = "index_prompt_latency_logs_latency_ms")
  ]
)
data class PromptLatencyEntity(
  @PrimaryKey(autoGenerate = true)
  val id: Long = 0L,
  @ColumnInfo(name = "model_name")
  val modelName: String,
  @ColumnInfo(name = "prompt_tag")
  val promptTag: String,
  @ColumnInfo(name = "latency_ms")
  val latencyMs: Long,
  @ColumnInfo(name = "token_count")
  val tokenCount: Int = 0,
  @ColumnInfo(name = "is_success")
  val isSuccess: Boolean = true,
  @ColumnInfo(name = "created_at_epoch_ms")
  val createdAtEpochMs: Long = System.currentTimeMillis()
) {
  init {
    TelemetrySlugValidator.requireSafeSlug(modelName, "modelName")
    TelemetrySlugValidator.requireSafeSlug(promptTag, "promptTag")
    require(latencyMs >= 0L) { "latencyMs must be non-negative" }
    require(tokenCount >= 0) { "tokenCount must be non-negative" }
  }

  @Ignore
  constructor(
    modelName: String,
    promptTag: String,
    latencyMs: Double,
    tokenCount: Int = 0,
    isSuccess: Boolean = true,
    createdAtEpochMs: Long = System.currentTimeMillis()
  ) : this(
    id = 0L,
    modelName = modelName,
    promptTag = promptTag,
    latencyMs = latencyMs.toLong(),
    tokenCount = tokenCount,
    isSuccess = isSuccess,
    createdAtEpochMs = createdAtEpochMs
  )
}

data class LatencyAggregateRow(
  @ColumnInfo(name = "total_count")
  val totalCount: Int,
  @ColumnInfo(name = "success_count")
  val successCount: Int,
  @ColumnInfo(name = "breach_count")
  val breachCount: Int,
  @ColumnInfo(name = "valid_tokens")
  val validTokens: Long,
  @ColumnInfo(name = "valid_latency_ms")
  val validLatencyMs: Long
)

@Dao
interface PromptLatencyDao {
  @Query("SELECT * FROM prompt_latency_logs ORDER BY created_at_epoch_ms DESC, id DESC LIMIT :limit")
  fun observeRecentLogs(limit: Int = 100): Flow<List<PromptLatencyEntity>>

  @Query(
    """
    SELECT
      COUNT(*) AS total_count,
      COALESCE(SUM(CASE WHEN is_success = 1 THEN 1 ELSE 0 END), 0) AS success_count,
      COALESCE(SUM(CASE WHEN latency_ms > :thresholdMs THEN 1 ELSE 0 END), 0) AS breach_count,
      COALESCE(SUM(CASE WHEN is_success = 1 AND latency_ms > 0 AND token_count > 0 THEN token_count ELSE 0 END), 0) AS valid_tokens,
      COALESCE(SUM(CASE WHEN is_success = 1 AND latency_ms > 0 AND token_count > 0 THEN latency_ms ELSE 0 END), 0) AS valid_latency_ms
    FROM prompt_latency_logs
    """
  )
  fun observeAggregateStats(thresholdMs: Long): Flow<LatencyAggregateRow>

  @Query(
    """
    SELECT latency_ms FROM prompt_latency_logs
    ORDER BY latency_ms ASC, id ASC
    LIMIT 1 OFFSET (
      SELECT CASE
        WHEN COUNT(*) = 0 THEN 0
        ELSE MAX(0, CAST((COUNT(*) * 95 + 99) / 100 AS INTEGER) - 1)
      END
      FROM prompt_latency_logs
    )
    """
  )
  fun observeP95LatencyMs(): Flow<Long?>

  @Query("SELECT * FROM prompt_latency_logs ORDER BY created_at_epoch_ms ASC, id ASC")
  suspend fun getAllLogsChronological(): List<PromptLatencyEntity>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertLog(entry: PromptLatencyEntity): Long

  @Query("DELETE FROM prompt_latency_logs WHERE id = :id")
  suspend fun deleteById(id: Long): Int

  @Query("DELETE FROM prompt_latency_logs")
  suspend fun clearAll(): Int
}
