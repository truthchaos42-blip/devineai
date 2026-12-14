package com.devineai.zerophitriage

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.devineai.zerophitriage.data.TriageDatabase
import com.devineai.zerophitriage.metrics.LatencyAggregateRow
import com.devineai.zerophitriage.metrics.PromptLatencyDao
import com.devineai.zerophitriage.metrics.PromptLatencyEntity
import com.devineai.zerophitriage.metrics.PromptLatencyJsonlExporter
import com.devineai.zerophitriage.metrics.SlugValidationError
import com.devineai.zerophitriage.metrics.SlugValidationException
import com.devineai.zerophitriage.metrics.TelemetrySlugValidator
import com.devineai.zerophitriage.metrics.TokenEstimator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LatencyTracerTest {

    private lateinit var database: TriageDatabase
    private lateinit var latencyDao: PromptLatencyDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        database = Room.inMemoryDatabaseBuilder(context, TriageDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        latencyDao = database.promptLatencyDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    // ==========================================
    // 1. Slug Validation & Zero-PHI Guard Tests
    // ==========================================

    @Test
    fun telemetrySlugValidator_acceptsValidSlugs() {
        assertTrue(TelemetrySlugValidator.isValidModelName("gemini-nano"))
        assertTrue(TelemetrySlugValidator.isValidModelName("gemini-nano:aicore"))
        assertTrue(TelemetrySlugValidator.isValidModelName("mlkit-decision:v1.0"))
        assertTrue(TelemetrySlugValidator.isValidPromptTag("triage_summary"))
        assertTrue(TelemetrySlugValidator.isValidPromptTag("clinical:v2_triage"))
        assertFalse(TelemetrySlugValidator.isValidPromptTag("clinical:v2/triage"))
    }

    @Test
    fun telemetrySlugValidator_rejectsPhiAndMalformedTokens() {
        // Space / raw sentence
        assertFalse(TelemetrySlugValidator.isValidModelName("gemini nano"))
        assertFalse(TelemetrySlugValidator.isValidPromptTag("resident fell in rm 204"))

        // SSN-like digits
        assertFalse(TelemetrySlugValidator.isValidModelName("model-123-45-6789"))
        assertFalse(TelemetrySlugValidator.isValidPromptTag("tag-123456789"))

        // Special characters / control characters
        assertFalse(TelemetrySlugValidator.isValidPromptTag("triage\ntag"))
        assertFalse(TelemetrySlugValidator.isValidModelName("model;drop table"))

        // Blank or oversized
        assertFalse(TelemetrySlugValidator.isValidModelName(""))
        assertFalse(TelemetrySlugValidator.isValidModelName("a".repeat(97)))
    }

    @Test
    fun promptLatencyEntity_throwsOnUnsafeSlug() {
        try {
            PromptLatencyEntity(
                modelName = "gemini nano with spaces",
                promptTag = "safe_tag",
                latencyMs = 120.0
            )
            fail("Expected SlugValidationException for modelName with space")
        } catch (e: SlugValidationException) {
            assertEquals(SlugValidationError.INVALID_CHARACTERS_OR_LENGTH, e.error)
        }

        try {
            PromptLatencyEntity(
                modelName = "gemini-nano",
                promptTag = "Resident John Doe 123-45-6789",
                latencyMs = 120.0
            )
            fail("Expected SlugValidationException for promptTag with PHI")
        } catch (e: SlugValidationException) {
            assertTrue(
                e.error == SlugValidationError.NUMERIC_IDENTIFIER_PATTERN ||
                    e.error == SlugValidationError.PHI_DETECTED ||
                    e.error == SlugValidationError.INVALID_CHARACTERS_OR_LENGTH
            )
        }
    }

    // ==========================================
    // 2. TokenEstimator Tests
    // ==========================================

    @Test
    fun tokenEstimator_computesAccurateHeuristics() {
        assertEquals(0, TokenEstimator.estimateFromText(null))
        assertEquals(0, TokenEstimator.estimateFromText(""))
        assertEquals(0, TokenEstimator.estimateFromText("   "))

        // "Hello world" -> 11 chars / 4 -> ceil = 3
        val estimated = TokenEstimator.estimateFromText("Hello world")
        assertEquals(3, estimated)

        // Longer clinical prompt
        val prompt = "Resident in Rm 204 evaluated for acute delirium."
        val est = TokenEstimator.estimateFromText(prompt)
        assertTrue("Estimated tokens should be >= 10", est >= 10)
        assertEquals(0, TokenEstimator.estimateFromCharCount(0))
    }

    // ==========================================
    // 3. Room DAO & Metrics Aggregate Queries
    // ==========================================

    @Test
    fun promptLatencyDao_insertsAndComputesAggregates() = runBlocking {
        val entry1 = PromptLatencyEntity(
            modelName = "gemini-nano:aicore",
            promptTag = "triage_summary",
            latencyMs = 500L,
            tokenCount = 50,
            isSuccess = true,
            createdAtEpochMs = 1000L
        )
        val entry2 = PromptLatencyEntity(
            modelName = "gemini-nano:aicore",
            promptTag = "triage_summary",
            latencyMs = 1000L,
            tokenCount = 100,
            isSuccess = true,
            createdAtEpochMs = 2000L
        )
        val entryFailed = PromptLatencyEntity(
            modelName = "gemini-nano:aicore",
            promptTag = "triage_summary",
            latencyMs = 250L,
            tokenCount = 0,
            isSuccess = false,
            createdAtEpochMs = 3000L
        )
        val otherModel = PromptLatencyEntity(
            modelName = "mlkit-decision:aicore",
            promptTag = "triage_decision",
            latencyMs = 50L,
            tokenCount = 10,
            isSuccess = true,
            createdAtEpochMs = 4000L
        )

        val id1 = latencyDao.insertLog(entry1)
        latencyDao.insertLog(entry2)
        latencyDao.insertLog(entryFailed)
        latencyDao.insertLog(otherModel)

        val recent = latencyDao.observeRecentLogs().first()
        assertEquals(4, recent.size)
        // Check order: createdAtEpochMs DESC
        assertEquals(4000L, recent[0].createdAtEpochMs)
        assertEquals(3000L, recent[1].createdAtEpochMs)
        assertEquals(2000L, recent[2].createdAtEpochMs)
        assertEquals(1000L, recent[3].createdAtEpochMs)

        // Aggregate stats across all logs with SLA threshold 600ms
        val stats = latencyDao.observeAggregateStats(thresholdMs = 600L).first()
        assertEquals(4, stats.totalCount)
        assertEquals(3, stats.successCount)
        assertEquals(1, stats.breachCount) // 1000ms > 600ms
        assertEquals(160L, stats.validTokens) // 50 + 100 + 10 (failed excluded)
        assertEquals(1550L, stats.validLatencyMs) // 500 + 1000 + 50

        // p95 latency across [50, 250, 500, 1000]
        val p95 = latencyDao.observeP95LatencyMs().first()
        assertNotNull(p95)
        assertEquals(1000L, p95!!)

        // Delete by ID & Clear All
        assertEquals(1, latencyDao.deleteById(id1))
        assertEquals(3, latencyDao.clearAll())
        assertTrue(latencyDao.observeRecentLogs().first().isEmpty())
    }

    // ==========================================
    // 4. JSONL Exporter & Roundtrip Formatting
    // ==========================================

    @Test
    fun promptLatencyJsonlExporter_formatsValidRfc8259() = runBlocking {
        latencyDao.insertLog(
            PromptLatencyEntity(
                modelName = "gemini-nano:aicore",
                promptTag = "triage_summary",
                latencyMs = 825L,
                tokenCount = 42,
                isSuccess = true,
                createdAtEpochMs = 1718000000000L
            )
        )
        latencyDao.insertLog(
            PromptLatencyEntity(
                modelName = "gemini-nano:aicore",
                promptTag = "triage_decision",
                latencyMs = 112L,
                tokenCount = 0,
                isSuccess = false,
                createdAtEpochMs = 1718000005000L
            )
        )

        val entries = latencyDao.getAllLogsChronological()
        val out = ByteArrayOutputStream()
        val count = PromptLatencyJsonlExporter.writeToOutputStream(entries, out)
        assertEquals(2, count)

        val jsonl = out.toString("UTF-8").trim()
        val lines = jsonl.lines()
        assertEquals(2, lines.size)

        val line1 = lines[0]
        assertTrue(line1.contains("\"event\":\"gemini-nano:aicore:triage_summary\""))
        assertTrue(line1.contains("\"latency_ms\":825.0"))
        assertTrue(line1.contains("\"token_count\":42"))
        assertTrue(line1.contains("\"status\":\"ok\""))

        val line2 = lines[1]
        assertTrue(line2.contains("\"event\":\"gemini-nano:aicore:triage_decision\""))
        assertTrue(line2.contains("\"latency_ms\":112.0"))
        assertTrue(line2.contains("\"token_count\":0"))
        assertTrue(line2.contains("\"status\":\"error\""))
    }
}
