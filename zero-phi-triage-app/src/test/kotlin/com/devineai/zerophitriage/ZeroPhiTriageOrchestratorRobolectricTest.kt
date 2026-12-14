package com.devineai.zerophitriage

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.devineai.core.firewall.FirewallEngine
import com.devineai.core.firewall.RuleId
import com.devineai.core.verifier.ClinicalVerifierCode
import com.devineai.zerophitriage.data.AuditChainVerifier
import com.devineai.zerophitriage.data.TriageAuditDao
import com.devineai.zerophitriage.data.TriageDatabase
import com.devineai.zerophitriage.domain.AiReadinessState
import com.devineai.zerophitriage.domain.DecisionRouteResult
import com.devineai.zerophitriage.domain.EngineErrorCode
import com.devineai.zerophitriage.domain.EngineStatus
import com.devineai.zerophitriage.domain.ExecutionSource
import com.devineai.zerophitriage.domain.FirewallVerdict
import com.devineai.zerophitriage.domain.GeneratedClinicalSummary
import com.devineai.zerophitriage.domain.OnDeviceClinicalAiClient
import com.devineai.zerophitriage.domain.TriageCategory
import com.devineai.zerophitriage.domain.TriageOutcome
import com.devineai.zerophitriage.domain.VerifierVerdict
import com.devineai.zerophitriage.domain.ZeroPhiTriageOrchestrator
import com.devineai.zerophitriage.security.AuditHmacSigner
import com.devineai.zerophitriage.security.KeystoreSecurityManager
import com.google.mlkit.genai.common.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ZeroPhiTriageOrchestratorRobolectricTest {

  private lateinit var context: Context
  private lateinit var db: TriageDatabase
  private lateinit var dao: TriageAuditDao
  private lateinit var signer: AuditHmacSigner
  private val firewallEngine = FirewallEngine()

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    signer = KeystoreSecurityManager.createInMemoryHmacSigner(
      "RobolectricHardwareHmacTestKey32!".toByteArray(Charsets.UTF_8)
    )
    db = Room.inMemoryDatabaseBuilder(context, TriageDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    dao = db.auditDao()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private class StubOnDeviceAiClient(
    var readiness: AiReadinessState = AiReadinessState.AVAILABLE,
    var onRoute: suspend (String) -> DecisionRouteResult = {
      DecisionRouteResult(
        category = TriageCategory.CRITICAL,
        confidence = 0.94f,
        probabilities = mapOf("CRITICAL" to 0.94f, "ACTION_REQUIRED" to 0.04f, "INFO" to 0.02f)
      )
    },
    var onExtract: suspend (String, TriageCategory) -> GeneratedClinicalSummary = { _, _ ->
      GeneratedClinicalSummary(
        summary = "Unwitnessed fall in A-Wing Rm 104 with BP 82/50 and HR 118.",
        suggestedAction = "Immediate RN neuro and orthostatic vital assessment in Rm 104."
      )
    }
  ) : OnDeviceClinicalAiClient {
    var routeCallCount = 0
    var extractCallCount = 0
    var closed = false

    override suspend fun checkReadiness(): AiReadinessState = readiness
    override fun downloadModel(): Flow<DownloadStatus> = emptyFlow()

    override suspend fun routeDecision(sanitizedNote: String): DecisionRouteResult {
      routeCallCount++
      return onRoute(sanitizedNote)
    }

    override suspend fun extractClinicalSummary(
      sanitizedNote: String,
      routedCategory: TriageCategory
    ): GeneratedClinicalSummary {
      extractCallCount++
      return onExtract(sanitizedNote, routedCategory)
    }

    override fun close() {
      closed = true
    }
  }

  @Test
  fun `Room MIGRATION_1_2 upgrades real v1 SQLite database non-destructively and chains new v2 rows`() = runBlocking {
    val dbFile = java.io.File(context.cacheDir, "migration_v1_to_v2_test.db")
    dbFile.parentFile?.mkdirs()
    if (dbFile.exists()) dbFile.delete()

    // 1. Build a real v1 SQLite database matching schemas/.../1.json identity hash
    val v1Helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbFile.absolutePath)
        .callback(object : SupportSQLiteOpenHelper.Callback(1) {
          override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
              "CREATE TABLE IF NOT EXISTS `triage_audit_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestampEpochMs` INTEGER NOT NULL, `actionType` TEXT NOT NULL, `boundaryName` TEXT NOT NULL, `verdictType` TEXT NOT NULL, `ruleIdsCsv` TEXT NOT NULL, `spanCount` INTEGER NOT NULL, `postScrubSha256` TEXT NOT NULL)"
            )
            db.execSQL(
              "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"
            )
            db.execSQL(
              "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '9c5c55224159eb3c06c278c71636a49d')"
            )
            db.execSQL(
              "INSERT INTO `triage_audit_log` (`timestampEpochMs`, `actionType`, `boundaryName`, `verdictType`, `ruleIdsCsv`, `spanCount`, `postScrubSha256`) VALUES (1700000000000, 'FIREWALL', 'EGRESS_EXTERNAL', 'BLOCKED', 'PHI_SSN', 1, 'legacy_hash_01')"
            )
          }

          override fun onUpgrade(
            db: androidx.sqlite.db.SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int
          ) = Unit
        })
        .build()
    )
    v1Helper.writableDatabase.close()
    v1Helper.close()

    // 2. Open with real Room v2 + MIGRATION_1_2 (NO fallbackToDestructiveMigration!)
    val migratedDb = Room.databaseBuilder(context, TriageDatabase::class.java, dbFile.absolutePath)
      .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
      .addMigrations(TriageDatabase.MIGRATION_1_2, TriageDatabase.MIGRATION_2_3)
      .allowMainThreadQueries()
      .build()

    try {
      val mDao = migratedDb.auditDao()
      val rowsAfterMigrate = mDao.getAllOrderedAsc()
      assertEquals(1, rowsAfterMigrate.size)
      assertEquals("legacy_hash_01", rowsAfterMigrate.single().postScrubSha256)
      assertEquals(AuditChainVerifier.LEGACY_V1_HMAC, rowsAfterMigrate.single().entryHmac)

      // 3. Append a new v2 row on top of the migrated v1 row and verify chain integrity
      val aiClient = StubOnDeviceAiClient()
      var clock = 100L
      val orchestrator = ZeroPhiTriageOrchestrator(
        firewallEngine = firewallEngine,
        aiClient = aiClient,
        auditDao = mDao,
        hmacSigner = signer,
        elapsedRealtimeMs = { clock.also { clock += 140L } }
      )
      val outcome = orchestrator.execute("A-Wing Rm 104 unwitnessed fall, BP 82/50, HR 118.")
      assertTrue(outcome is TriageOutcome.Success)

      val allRows = mDao.getAllOrderedAsc()
      assertEquals(2, allRows.size)
      assertEquals(AuditChainVerifier.LEGACY_V1_HMAC, allRows[1].prevEntryHmac)

      val chainCheck = AuditChainVerifier.verifyChain(allRows, signer)
      assertTrue("Expected migrated + chained rows to pass HMAC verification", chainCheck.valid)
      assertEquals(1, chainCheck.verifiedRowCount)
    } finally {
      migratedDb.close()
      dbFile.delete()
    }
  }

  @Test
  fun `blocks obfuscated SSN and initialed name before AI and excludes crashes and verifier fails from passed latency`() = runBlocking {
    val aiClient = StubOnDeviceAiClient()
    val clockTicks = ArrayDeque(
      listOf(
        1_000L, 1_004L, // Run 1: pre-AI PHI block (4ms)
        2_000L, 2_002L, // Run 2: SDK exception carrying raw PHI in e.message (2ms)
        3_000L, 3_015L, // Run 3: post-AI negation polarity inversion rejected by verifier (15ms)
        4_000L, 4_180L, // Run 4: verified CRITICAL pass (180ms)
        5_000L, 5_220L  // Run 5: verified INFO negated routine pass via Decisions API (220ms)
      )
    )

    val orchestrator = ZeroPhiTriageOrchestrator(
      firewallEngine = firewallEngine,
      aiClient = aiClient,
      auditDao = dao,
      hmacSigner = signer,
      computeDispatcher = Dispatchers.Default,
      ioDispatcher = Dispatchers.IO,
      clockEpochMs = { 1_765_560_000_000L },
      elapsedRealtimeMs = { clockTicks.removeFirst() }
    )

    // Run 1: Adversarial obfuscated SSN + initialed name ("Resident J. Doe ... one-two-three-45-6789")
    val preBlocked = orchestrator.execute("Resident J. Doe SSN one-two-three-45-6789 fell in Rm 204")
    assertTrue(preBlocked is TriageOutcome.BlockedByPreAiFirewall)
    val preRules = (preBlocked as TriageOutcome.BlockedByPreAiFirewall).ruleIds
    assertTrue(RuleId.PHI_SSN in preRules)
    assertTrue(RuleId.PHI_NAME_ANCHOR in preRules)
    assertEquals(0, aiClient.routeCallCount)

    // Run 2: SDK exception whose e.message echoes raw prompt PHI â€” MUST NOT leak into SQLite!
    aiClient.onRoute = {
      throw IllegalArgumentException("JSON parse failed near 'Resident Evelyn Harper SSN 123-45-6789'")
    }
    val crashed = orchestrator.execute("A-Wing Rm 104 unwitnessed fall, BP 82/50.")
    assertTrue(crashed is TriageOutcome.EngineUnavailable)
    assertEquals(EngineErrorCode.AICORE_INFERENCE_EXCEPTION, (crashed as TriageOutcome.EngineUnavailable).errorCode)

    // Run 3: Negation polarity inversion ("denies fall" -> model hallucinates affirmative "Unwitnessed fall")
    aiClient.onRoute = {
      DecisionRouteResult(TriageCategory.CRITICAL, 0.92f, mapOf("CRITICAL" to 0.92f))
    }
    aiClient.onExtract = { _, _ ->
      GeneratedClinicalSummary(
        summary = "Unwitnessed fall reported in A-Wing Rm 104.",
        suggestedAction = "Perform neuro check."
      )
    }
    val verifierBlocked = orchestrator.execute("A-Wing Rm 104 routine check; denies fall, no dizziness.")
    assertTrue(verifierBlocked is TriageOutcome.BlockedByVerifier)
    assertEquals(
      ClinicalVerifierCode.NEGATION_POLARITY_INVERTED,
      (verifierBlocked as TriageOutcome.BlockedByVerifier).code
    )

    // Run 4: Valid CRITICAL triage (180ms)
    aiClient.onExtract = { _, _ ->
      GeneratedClinicalSummary(
        summary = "Unwitnessed fall in A-Wing Rm 104 with hypotension BP 82/50 and HR 118.",
        suggestedAction = "Immediate RN neuro and vital check in Rm 104."
      )
    }
    val passCritical = orchestrator.execute("A-Wing Rm 104 unwitnessed fall, BP 82/50, HR 118.")
    assertTrue(passCritical is TriageOutcome.Success)
    assertEquals(180L, (passCritical as TriageOutcome.Success).latencyMs)
    assertEquals(ExecutionSource.ON_DEVICE_MLKIT_PROMPT, passCritical.result.executionSource)

    // Run 5: Valid INFO routine check via ML Kit Decisions API (220ms, skips generative extractClinicalSummary!)
    val extractCallsBeforeInfo = aiClient.extractCallCount
    aiClient.onRoute = {
      DecisionRouteResult(TriageCategory.INFO, 0.91f, mapOf("INFO" to 0.91f))
    }
    val passInfo = orchestrator.execute("B-Wing Rm 208 routine check; denies fall, no dizziness, BP 122/76.")
    assertTrue(passInfo is TriageOutcome.Success)
    assertEquals(extractCallsBeforeInfo, aiClient.extractCallCount)
    assertEquals(ExecutionSource.ON_DEVICE_MLKIT_DECISION, (passInfo as TriageOutcome.Success).result.executionSource)

    // Verify SQL metrics in real Room SQLite:
    // - Passed average latency MUST be (180 + 220) / 2 = 200.0ms (excluding 4ms block, 2ms crash, 15ms verifier fail!)
    val avgLatency = dao.getAveragePassedTriageLatencyMs()
    assertEquals(200.0, avgLatency ?: -1.0, 0.01)

    // - Blocked count MUST include BOTH Pre-AI Firewall block (Run 1) AND Post-AI Verifier fail (Run 3) = 2
    assertEquals(2, dao.observeBlockedCount().first())

    // - Deterministic tiebreaker ordering on identical timestampEpochMs: id DESC (5, 4, 3, 2, 1)
    val recent = dao.observeRecent(10).first()
    assertEquals(listOf(5L, 4L, 3L, 2L, 1L), recent.map { it.id })

    // - Zero PHI or exception-message substrings anywhere on disk
    val allAsc = dao.getAllOrderedAsc()
    val serializedDump = allAsc.joinToString("\n") { it.toString() }
    assertFalse(serializedDump.contains("Harper"))
    assertFalse(serializedDump.contains("Doe"))
    assertFalse(serializedDump.contains("123-45-6789"))
    assertFalse(serializedDump.contains("one-two-three"))
    assertFalse(serializedDump.contains("JSON parse failed"))

    // - Tamper-evident HMAC chain is valid across all 5 rows, and breaks if a row is deleted or altered
    val chainValid = AuditChainVerifier.verifyChain(allAsc, signer)
    assertTrue(chainValid.valid)
    assertEquals(5, chainValid.verifiedRowCount)

    val tamperedList = allAsc.filterNot { it.id == 3L }
    val chainBrokenOnDelete = AuditChainVerifier.verifyChain(tamperedList, signer)
    assertFalse(chainBrokenOnDelete.valid)
    assertEquals(4L, chainBrokenOnDelete.brokenAtRowId)
  }

  @Test
  fun `bidirectional post-AI firewall blocks hallucinated PII and sub-threshold confidence routes to human review`() = runBlocking {
    val aiClient = StubOnDeviceAiClient(
      onRoute = {
        DecisionRouteResult(TriageCategory.CRITICAL, 0.89f, mapOf("CRITICAL" to 0.89f))
      },
      onExtract = { _, _ ->
        // Simulate Gemini Nano hallucinating a patient name and phone number in summary
        GeneratedClinicalSummary(
          summary = "Patient: John Smith (+13035550199) had an unwitnessed fall in A-Wing Rm 104.",
          suggestedAction = "Assess Rm 104 immediately."
        )
      }
    )

    val orchestrator = ZeroPhiTriageOrchestrator(
      firewallEngine = firewallEngine,
      aiClient = aiClient,
      auditDao = dao,
      hmacSigner = signer
    )

    val postBlocked = orchestrator.execute("A-Wing Rm 104 unwitnessed fall.")
    assertTrue(postBlocked is TriageOutcome.BlockedByPostAiFirewall)
    val postRules = (postBlocked as TriageOutcome.BlockedByPostAiFirewall).ruleIds
    assertTrue(RuleId.PHI_NAME_ANCHOR in postRules || RuleId.PHI_CONTACT in postRules)
    assertEquals(1, dao.observeBlockedCount().first())

    // Sub-threshold confidence (< 0.75f) routes to RequiresHumanReview without calling extractClinicalSummary
    aiClient.extractCallCount = 0
    aiClient.onRoute = {
      DecisionRouteResult(TriageCategory.CRITICAL, 0.62f, mapOf("CRITICAL" to 0.62f, "INFO" to 0.38f))
    }
    val humanReview = orchestrator.execute("A-Wing Rm 104 resident sitting on floor cushion, calm.")
    assertTrue(humanReview is TriageOutcome.RequiresHumanReview)
    assertEquals(0, aiClient.extractCallCount)
  }

  @Test
  fun `coroutine cancellation logs CANCELLED compliance audit row before rethrowing CancellationException`() = runBlocking {
    val enteredInference = CompletableDeferred<Unit>()
    val hangForever = CompletableDeferred<DecisionRouteResult>()

    val aiClient = StubOnDeviceAiClient(
      onRoute = {
        enteredInference.complete(Unit)
        hangForever.await()
      }
    )

    val orchestrator = ZeroPhiTriageOrchestrator(
      firewallEngine = firewallEngine,
      aiClient = aiClient,
      auditDao = dao,
      hmacSigner = signer
    )

    var caughtCancellation = false
    val job = launch {
      try {
        orchestrator.execute("A-Wing Rm 104 unwitnessed fall.")
      } catch (ce: CancellationException) {
        caughtCancellation = true
        throw ce
      }
    }

    enteredInference.await()
    job.cancel()
    job.join()

    assertTrue(caughtCancellation)
    val rows = dao.getAllOrderedAsc()
    assertEquals(1, rows.size)
    assertEquals(EngineStatus.CANCELLED.name, rows.single().engineStatus)
    assertEquals(EngineErrorCode.COROUTINE_CANCELLED.name, rows.single().failureCode)
    assertNull(dao.getAveragePassedTriageLatencyMs())
  }

  @Test
  fun `migration 2 to 3 creates prompt_latency_logs and preserves audit data`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val testDbFile = java.io.File(context.cacheDir, "test_mig_2_3_${System.currentTimeMillis()}.db")
    if (testDbFile.exists()) testDbFile.delete()

    // 1. Create v2 database and insert an audit row
    val helperV2 = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(testDbFile.name)
        .callback(object : SupportSQLiteOpenHelper.Callback(2) {
          override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
              """
              CREATE TABLE IF NOT EXISTS `triage_audit_log` (
                  `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                  `timestampEpochMs` INTEGER NOT NULL,
                  `actionType` TEXT NOT NULL,
                  `boundaryName` TEXT NOT NULL,
                  `verdictType` TEXT NOT NULL,
                  `ruleIdsCsv` TEXT NOT NULL,
                  `spanCount` INTEGER NOT NULL,
                  `postScrubSha256` TEXT NOT NULL,
                  `firewallVerdict` TEXT NOT NULL DEFAULT 'PASSED',
                  `verifierVerdict` TEXT NOT NULL DEFAULT 'NOT_APPLICABLE',
                  `engineStatus` TEXT NOT NULL DEFAULT 'NOT_INVOKED',
                  `executionSource` TEXT NOT NULL DEFAULT 'DETERMINISTIC_LOCAL',
                  `triageCategory` TEXT,
                  `decisionConfidence` REAL,
                  `failureCode` TEXT,
                  `latencyMs` INTEGER NOT NULL DEFAULT 0,
                  `prevEntryHmac` TEXT NOT NULL DEFAULT 'LEGACY_V1',
                  `entryHmac` TEXT NOT NULL DEFAULT 'LEGACY_V1'
              )
              """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_triage_audit_log_timestampEpochMs` ON `triage_audit_log` (`timestampEpochMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_triage_audit_log_firewallVerdict` ON `triage_audit_log` (`firewallVerdict`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_triage_audit_log_engineStatus` ON `triage_audit_log` (`engineStatus`)")
          }

          override fun onUpgrade(
            db: androidx.sqlite.db.SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int
          ) {}
        })
        .build()
    )

    helperV2.writableDatabase.use { db ->
      db.execSQL(
        """
        INSERT INTO `triage_audit_log` (
            timestampEpochMs, actionType, boundaryName, verdictType, ruleIdsCsv,
            spanCount, postScrubSha256, firewallVerdict, verifierVerdict,
            engineStatus, executionSource, triageCategory, decisionConfidence,
            failureCode, latencyMs, prevEntryHmac, entryHmac
        ) VALUES (
            1718000000000, 'AI_TRIAGE', 'EGRESS_EXTERNAL', 'PASSED', '',
            0, 'abc123sha256', 'PASSED', 'PASSED',
            'SUCCESS', 'ON_DEVICE_MLKIT_DECISION', 'ROUTINE', 0.95,
            NULL, 450, 'LEGACY_V1', 'LEGACY_V1'
        )
        """.trimIndent()
      )
    }
    helperV2.close()

    // 2. Open via Room with MIGRATION_2_3
    val upgradedDb = Room.databaseBuilder(context, TriageDatabase::class.java, testDbFile.name)
      .addMigrations(TriageDatabase.MIGRATION_1_2, TriageDatabase.MIGRATION_2_3)
      .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
      .allowMainThreadQueries()
      .build()

    try {
      // Verify audit row preserved
      val auditRows = runBlocking { upgradedDb.auditDao().getAllOrderedAsc() }
      assertEquals(1, auditRows.size)
      assertEquals("abc123sha256", auditRows[0].postScrubSha256)

      // Verify prompt_latency_logs is queryable and functional
      val promptDao = upgradedDb.promptLatencyDao()
      runBlocking { runBlocking { promptDao.insertLog(
        com.devineai.zerophitriage.metrics.PromptLatencyEntity(
          modelName = "gemini-nano:aicore",
          promptTag = "migrated_test",
          latencyMs = 312L,
          tokenCount = 28,
          isSuccess = true
        )
      ) } }

      val latencyEntries = runBlocking { promptDao.observeRecentLogs().first() }
      assertEquals(1, latencyEntries.size)
      assertEquals("migrated_test", latencyEntries[0].promptTag)
      assertEquals(312L, latencyEntries[0].latencyMs)
    } finally {
      upgradedDb.close()
      testDbFile.delete()
    }
  }
}
