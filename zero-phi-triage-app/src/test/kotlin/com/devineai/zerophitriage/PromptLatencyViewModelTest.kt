package com.devineai.zerophitriage

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.devineai.zerophitriage.data.TriageDatabase
import com.devineai.zerophitriage.metrics.LatencyPreferencesRepository
import com.devineai.zerophitriage.metrics.PromptLatencyDao
import com.devineai.zerophitriage.metrics.PromptLatencyEntity
import com.devineai.zerophitriage.metrics.PromptLatencyEvent
import com.devineai.zerophitriage.metrics.PromptLatencyViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PromptLatencyViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: TriageDatabase
    private lateinit var latencyDao: PromptLatencyDao
    private lateinit var prefsFile: File
    private lateinit var prefsRepo: LatencyPreferencesRepository
    private lateinit var viewModel: PromptLatencyViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, TriageDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        latencyDao = database.promptLatencyDao()

        prefsFile = File(context.cacheDir, "vm_latency_prefs_${System.nanoTime()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { prefsFile }
        )
        prefsRepo = LatencyPreferencesRepository(dataStore)
        viewModel = PromptLatencyViewModel(
            latencyDao = latencyDao,
            preferencesRepository = prefsRepo
        )
    }

    @After
    fun tearDown() {
        database.close()
        prefsFile.delete()
        Dispatchers.resetMain()
    }

    @Test
    fun uiState_computesP95LatencyAndWeightedThroughput() = runBlocking {
        val collectorJob = launch(testDispatcher) { viewModel.uiState.collect() }
        try {
            // 20 samples: 19 fast runs (100ms..280ms) + 1 tail spike (1450ms)
            // Nearest-rank 95th percentile of 20 items = 19th sorted value = 280ms
            val samples = (1..19).map { i ->
                PromptLatencyEntity(
                    modelName = "gemini-nano:aicore",
                    promptTag = "triage_summary",
                    latencyMs = 90L + (i * 10L),
                    tokenCount = 20,
                    isSuccess = true,
                    createdAtEpochMs = 1_718_000_000_000L + i
                )
            } + PromptLatencyEntity(
                modelName = "gemini-nano:aicore",
                promptTag = "triage_summary",
                latencyMs = 1450L,
                tokenCount = 40,
                isSuccess = true,
                createdAtEpochMs = 1_718_000_000_999L
            )

            samples.forEach { latencyDao.insertLog(it) }

            val state = withTimeout(5_000L) {
                viewModel.uiState.first { it.totalRuns == 20 && it.p95LatencyMs == 280L }
            }

            assertEquals(20, state.totalRuns)
            assertEquals(20, state.successCount)
            assertEquals(280L, state.p95LatencyMs)
            assertNotNull(state.weightedTokensPerSecond)
            assertTrue(state.weightedTokensPerSecond!! > 0.0)
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun uiState_updatesSlaBreachCountWhenThresholdChanges() = runBlocking {
        val collectorJob = launch(testDispatcher) { viewModel.uiState.collect() }
        try {
            latencyDao.insertLog(
                PromptLatencyEntity(modelName = "gemini-nano:aicore", promptTag = "triage_summary", latencyMs = 450L, tokenCount = 20, isSuccess = true)
            )
            latencyDao.insertLog(
                PromptLatencyEntity(modelName = "gemini-nano:aicore", promptTag = "triage_summary", latencyMs = 800L, tokenCount = 25, isSuccess = true)
            )
            latencyDao.insertLog(
                PromptLatencyEntity(modelName = "gemini-nano:aicore", promptTag = "triage_summary", latencyMs = 1250L, tokenCount = 30, isSuccess = true)
            )

            // Default threshold is 1500ms -> 0 breaches
            val initial = withTimeout(5_000L) {
                viewModel.uiState.first { it.totalRuns == 3 }
            }
            assertEquals(0, initial.breachCount)

            // Lower SLA threshold to 750ms -> 800ms and 1250ms breach (2 of 3)
            viewModel.onEvent(PromptLatencyEvent.AlertThresholdChanged("750"))
            viewModel.onEvent(PromptLatencyEvent.SavePreferences)

            val updated = withTimeout(5_000L) {
                viewModel.uiState.first { it.alertThresholdMs == 750L && it.breachCount == 2 }
            }
            assertEquals(2, updated.breachCount)
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun safExport_writesFilteredChronologicalJsonlToTargetUri() = runBlocking {
        val collectorJob = launch(testDispatcher) { viewModel.uiState.collect() }
        val exportFile = File(context.cacheDir, "saf_vm_export_${System.nanoTime()}.jsonl")
        try {
            latencyDao.insertLog(
                PromptLatencyEntity(
                    modelName = "gemini-nano:aicore",
                    promptTag = "triage_summary",
                    latencyMs = 610L,
                    tokenCount = 40,
                    isSuccess = true,
                    createdAtEpochMs = 1_718_000_010_000L
                )
            )
            latencyDao.insertLog(
                PromptLatencyEntity(
                    modelName = "mlkit-decision:aicore",
                    promptTag = "triage_decision",
                    latencyMs = 45L,
                    tokenCount = 12,
                    isSuccess = true,
                    createdAtEpochMs = 1_718_000_015_000L
                )
            )
            latencyDao.insertLog(
                PromptLatencyEntity(
                    modelName = "gemini-nano:aicore",
                    promptTag = "triage_decision",
                    latencyMs = 95L,
                    tokenCount = 0,
                    isSuccess = false,
                    createdAtEpochMs = 1_718_000_020_000L
                )
            )

            withTimeout(5_000L) {
                viewModel.uiState.first { it.totalRuns == 3 }
            }

            // Filter to gemini-nano:aicore so SAF export scopes cleanly to that model
            viewModel.onEvent(PromptLatencyEvent.ModelFilterSelected("gemini-nano:aicore"))
            withTimeout(5_000L) {
                viewModel.uiState.first { it.selectedModelFilter == "gemini-nano:aicore" }
            }

            val targetUri = Uri.fromFile(exportFile)
            viewModel.exportLogsToUri(context, targetUri)

            val exportedState = withTimeout(5_000L) {
                viewModel.uiState.first {
                    !it.isExporting && (it.userMessage?.contains("Exported 2 Zero-PHI telemetry lines") == true)
                }
            }
            assertNull(exportedState.errorMessage)

            val lines = exportFile.readLines(Charsets.UTF_8)
            assertEquals(2, lines.size)
            assertTrue(lines[0].contains("\"event\":\"gemini-nano:aicore:triage_summary\""))
            assertTrue(lines[0].contains("\"status\":\"ok\""))
            assertTrue(lines[1].contains("\"event\":\"gemini-nano:aicore:triage_decision\""))
            assertTrue(lines[1].contains("\"status\":\"error\""))
        } finally {
            exportFile.delete()
            collectorJob.cancel()
        }
    }

    @Test
    fun clearAllLogs_wipesRoomRowsAndResetsUiState() = runBlocking {
        val collectorJob = launch(testDispatcher) { viewModel.uiState.collect() }
        try {
            latencyDao.insertLog(
                PromptLatencyEntity(modelName = "gemini-nano:aicore", promptTag = "triage_summary", latencyMs = 320L, tokenCount = 18, isSuccess = true)
            )
            latencyDao.insertLog(
                PromptLatencyEntity(modelName = "gemini-nano:aicore", promptTag = "triage_decision", latencyMs = 910L, tokenCount = 22, isSuccess = true)
            )

            withTimeout(5_000L) {
                viewModel.uiState.first { it.totalRuns == 2 }
            }

            viewModel.onEvent(PromptLatencyEvent.ClearAllLogs)

            val clearedState = withTimeout(5_000L) {
                viewModel.uiState.first {
                    !it.isClearing &&
                        it.totalRuns == 0 &&
                        it.p95LatencyMs == null &&
                        it.recentLogs.isEmpty() &&
                        (it.userMessage?.contains("Cleared 2 telemetry entries") == true)
                }
            }

            assertTrue(clearedState.recentLogs.isEmpty())
            assertEquals(0, clearedState.breachCount)
            assertNull(clearedState.p95LatencyMs)
            assertNull(clearedState.weightedTokensPerSecond)
        } finally {
            collectorJob.cancel()
        }
    }
}