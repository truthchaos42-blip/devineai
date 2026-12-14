package com.devineai.zerophitriage.metrics

import android.os.SystemClock
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.GenerateContentResponse
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.UsageMetadata
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext

object TokenEstimator {
  private const val CHARS_PER_TOKEN_ESTIMATE = 4.0

  fun estimateFromText(text: String?): Int {
    val normalized = text?.trim().orEmpty()
    if (normalized.isEmpty()) return 0
    return ceil(normalized.length / CHARS_PER_TOKEN_ESTIMATE)
      .toInt()
      .coerceAtLeast(1)
  }

  fun estimateFromCharCount(charCount: Int): Int {
    if (charCount <= 0) return 0
    return ceil(charCount / CHARS_PER_TOKEN_ESTIMATE)
      .toInt()
      .coerceAtLeast(1)
  }
}

/**
 * Air-gapped On-Device ML Kit GenAI Latency & Throughput Tracer.
 *
 * Replaces `com.google.firebase.ai` / cloud hybrid wrappers with direct `com.google.mlkit.genai.prompt`
 * [UsageMetadata] extraction and [TelemetrySlugValidator] Zero-PHI enforcement.
 */
class LatencyTracer(
  private val dao: PromptLatencyDao,
  private val preferencesRepository: LatencyPreferencesRepository? = null,
  private val defaultModelName: String = LatencyPreferences.DEFAULT_MODEL_NAME,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clock: () -> Long = SystemClock::elapsedRealtime,
  private val epochClockMs: () -> Long = System::currentTimeMillis,
  private val recordCancellations: Boolean = true,
  private val onPersistError: ((Throwable) -> Unit)? = null
) {

  suspend fun traceMlKitGenerateContent(
    model: GenerativeModel,
    request: GenerateContentRequest,
    promptTag: String,
    promptTextHint: String = "",
    modelLabel: String? = null
  ): GenerateContentResponse {
    val fallbackPromptTokens = TokenEstimator.estimateFromText(
      promptTextHint.ifEmpty { request.text?.textString.orEmpty() }
    )
    return traceBlock(
      promptTag = promptTag,
      modelLabel = modelLabel,
      failureTokenCount = fallbackPromptTokens,
      tokenExtractor = { response ->
        extractOrEstimateTokens(
          usageMetadata = response.usageMetadata,
          candidateText = response.candidates.firstOrNull()?.text,
          promptTokensFallback = fallbackPromptTokens
        )
      },
      modelSuffixExtractor = { LOCAL_AICORE_SUFFIX }
    ) {
      model.generateContent(request)
    }
  }

  suspend fun <T> traceBlock(
    promptTag: String,
    modelLabel: String? = null,
    failureTokenCount: Int = 0,
    tokenExtractor: (T) -> Int,
    modelSuffixExtractor: ((T) -> String?)? = null,
    block: suspend () -> T
  ): T {
    val baseModel = resolveSafeModelSlug(modelLabel)
    val cleanTag = resolveSafeTagSlug(promptTag)
    val startMs = clock()

    return try {
      val result = block()
      val elapsedMs = (clock() - startMs).coerceAtLeast(0L)
      val resolvedTokens = tokenExtractor(result).coerceAtLeast(0)
      val rawSuffix = modelSuffixExtractor?.invoke(result)?.trim().orEmpty()
      val candidateModel = if (rawSuffix.isNotEmpty()) "$baseModel:$rawSuffix" else baseModel
      val finalModelName = TelemetrySlugValidator.requireSafeSlug(candidateModel, "modelName")

      persistSafely(
        PromptLatencyEntity(
          modelName = finalModelName,
          promptTag = cleanTag,
          latencyMs = elapsedMs,
          tokenCount = resolvedTokens,
          isSuccess = true,
          createdAtEpochMs = epochClockMs()
        )
      )
      result
    } catch (ce: CancellationException) {
      if (recordCancellations) {
        val elapsedMs = (clock() - startMs).coerceAtLeast(0L)
        persistSafely(
          PromptLatencyEntity(
            modelName = baseModel,
            promptTag = cleanTag,
            latencyMs = elapsedMs,
            tokenCount = failureTokenCount.coerceAtLeast(0),
            isSuccess = false,
            createdAtEpochMs = epochClockMs()
          )
        )
      }
      throw ce
    } catch (t: Throwable) {
      val elapsedMs = (clock() - startMs).coerceAtLeast(0L)
      persistSafely(
        PromptLatencyEntity(
          modelName = baseModel,
          promptTag = cleanTag,
          latencyMs = elapsedMs,
          tokenCount = failureTokenCount.coerceAtLeast(0),
          isSuccess = false,
          createdAtEpochMs = epochClockMs()
        )
      )
      throw t
    }
  }

  private suspend fun resolveSafeModelSlug(explicitLabel: String?): String {
    val trimmedExplicit = explicitLabel?.trim().orEmpty()
    if (trimmedExplicit.isNotEmpty()) {
      return TelemetrySlugValidator.requireSafeSlug(trimmedExplicit, "modelLabel")
    }
    val persisted = preferencesRepository
      ?.preferencesFlow
      ?.firstOrNull()
      ?.selectedModelName
      ?.trim()
      .orEmpty()
    val chosen = persisted.ifEmpty { defaultModelName }
    return TelemetrySlugValidator.requireSafeSlug(chosen, "defaultModelName")
  }

  private fun resolveSafeTagSlug(rawTag: String): String {
    val trimmed = rawTag.trim().ifEmpty { "untagged" }
    return TelemetrySlugValidator.requireSafeSlug(trimmed, "promptTag")
  }

  private suspend fun persistSafely(entity: PromptLatencyEntity) {
    withContext(NonCancellable + ioDispatcher) {
      try {
        dao.insertLog(entity)
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        onPersistError?.invoke(t)
      }
    }
  }

  companion object {
    const val LOCAL_AICORE_SUFFIX = "aicore"

    internal fun extractOrEstimateTokens(
      usageMetadata: UsageMetadata?,
      candidateText: String?,
      promptTokensFallback: Int
    ): Int {
      if (usageMetadata != null) {
        val reportedTotal = usageMetadata.totalTokenCount
        if (reportedTotal > 0) return reportedTotal
        val promptPart = usageMetadata.promptTokenCount.takeIf { it > 0 } ?: promptTokensFallback
        val outputPart = usageMetadata.candidatesTokenCount.takeIf { it > 0 }
          ?: TokenEstimator.estimateFromText(candidateText)
        return (promptPart + outputPart).coerceAtLeast(0)
      }
      return (promptTokensFallback + TokenEstimator.estimateFromText(candidateText)).coerceAtLeast(0)
    }
  }
}
