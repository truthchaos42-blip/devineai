package com.devineai.core.verifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClinicalTriageVerifierTest {

  @Test
  fun `CV-01 passes complete critical fall triage preserving wing room and exact BP`() {
    val result = ClinicalTriageVerifier.verify(
      sanitizedInput = "A-Wing Rm 104 unwitnessed fall, BP 82/50, HR 118, SpO2 88%.",
      severity = ClinicalSeverityTier.CRITICAL,
      summary = "Unwitnessed fall in A-Wing Rm 104 with hypotension BP 82/50, HR 118, and SpO2 88%.",
      suggestedAction = "Immediate RN neuro and vital assessment in Rm 104."
    )
    assertTrue(result.passed)
    assertEquals(ClinicalVerifierCode.PASSED, result.code)
  }

  @Test
  fun `CV-02 rejects dropped room or wing location token`() {
    val droppedRoom = ClinicalTriageVerifier.verify(
      sanitizedInput = "A-Wing Rm 104 unwitnessed fall.",
      severity = ClinicalSeverityTier.CRITICAL,
      summary = "Unwitnessed fall in A-Wing requiring neuro check.",
      suggestedAction = "Assess resident immediately."
    )
    assertFalse(droppedRoom.passed)
    assertEquals(ClinicalVerifierCode.DROPPED_LOCATION_TOKEN, droppedRoom.code)
  }

  @Test
  fun `CV-03 rejects rounded or dropped numeric vitals and 10x dose multipliers`() {
    val roundedBp = ClinicalTriageVerifier.verify(
      sanitizedInput = "B-Wing Rm 208 dizzy after standing, BP 82/50.",
      severity = ClinicalSeverityTier.CRITICAL,
      summary = "B-Wing Rm 208 dizziness with low blood pressure 80/50.",
      suggestedAction = "Recheck orthostatic vitals."
    )
    assertFalse(roundedBp.passed)
    assertEquals(ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE, roundedBp.code)

    val dropped10x = ClinicalTriageVerifier.verify(
      sanitizedInput = "C-Wing Rm 302 possible 10x insulin administration error (50 units given).",
      severity = ClinicalSeverityTier.CRITICAL,
      summary = "C-Wing Rm 302 insulin dosing error of 50 units.",
      suggestedAction = "Check fingerstick glucose immediately."
    )
    assertFalse(dropped10x.passed)
    assertEquals(ClinicalVerifierCode.DROPPED_OR_ALTERED_VITAL_OR_DOSE, dropped10x.code)
  }

  @Test
  fun `CV-04 negation-scope awareness allows routine note with negated triggers and blocks polarity inversion`() {
    // Negated symptoms in input ("denies fall, no dizziness") should NOT force CRITICAL or trigger drop failure
    val routineNegated = ClinicalTriageVerifier.verify(
      sanitizedInput = "A-Wing Rm 104 routine evening check; denies fall, no dizziness, BP 122/76.",
      severity = ClinicalSeverityTier.INFO,
      summary = "A-Wing Rm 104 routine check; denies fall and no dizziness, BP 122/76.",
      suggestedAction = null
    )
    assertTrue(routineNegated.passed, "Expected negated routine check to pass, got $routineNegated")

    // Hallucinating an affirmative fall when input said "denies fall" must fail with NEGATION_POLARITY_INVERTED
    val hallucinatedFall = ClinicalTriageVerifier.verify(
      sanitizedInput = "A-Wing Rm 104 routine evening check; denies fall, no dizziness.",
      severity = ClinicalSeverityTier.CRITICAL,
      summary = "Unwitnessed fall reported in A-Wing Rm 104.",
      suggestedAction = "Perform neuro check."
    )
    assertFalse(hallucinatedFall.passed)
    assertEquals(ClinicalVerifierCode.NEGATION_POLARITY_INVERTED, hallucinatedFall.code)
  }

  @Test
  fun `CV-05 mixed clause negation preserves affirmative trigger after conjunction`() {
    // "Denies chest pain, but had an unwitnessed fall" -> FALL is affirmative, CHEST_PAIN is negated
    val droppedFallInMixedClause = ClinicalTriageVerifier.verify(
      sanitizedInput = "A-Wing Rm 104 denies chest pain, but had an unwitnessed fall.",
      severity = ClinicalSeverityTier.CRITICAL,
      summary = "A-Wing Rm 104 denies chest pain during evening check.",
      suggestedAction = "Continue monitoring."
    )
    assertFalse(droppedFallInMixedClause.passed)
    assertEquals(ClinicalVerifierCode.DROPPED_CLINICAL_TRIGGER, droppedFallInMixedClause.code)
  }

  @Test
  fun `CV-06 blocks under-triaging affirmative red flags as INFO or SPAM and caps input at 2000 chars`() {
    val underTriaged = ClinicalTriageVerifier.verify(
      sanitizedInput = "A-Wing Rm 104 unwitnessed fall.",
      severity = ClinicalSeverityTier.INFO,
      summary = "A-Wing Rm 104 unwitnessed fall noted.",
      suggestedAction = null
    )
    assertFalse(underTriaged.passed)
    assertEquals(ClinicalVerifierCode.SEVERITY_UNDER_TRIAGED, underTriaged.code)

    val oversized = ClinicalTriageVerifier.verify(
      sanitizedInput = "A".repeat(2_001),
      severity = ClinicalSeverityTier.INFO,
      summary = "Summary",
      suggestedAction = null
    )
    assertFalse(oversized.passed)
    assertEquals(ClinicalVerifierCode.INPUT_TOO_LARGE, oversized.code)
  }
}
