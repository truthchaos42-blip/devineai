package com.devineai.zerophitriage.ui

import com.devineai.core.firewall.RuleId
import com.devineai.core.retrace.FrameResolutionStatus
import com.devineai.core.retrace.RetraceResult
import com.devineai.core.retrace.RetraceWarning

data class PlainEnglishNote(
  val title: String,
  val explanation: String
)

object PlainEnglishExplainer {

  fun explainRule(ruleId: RuleId): PlainEnglishNote = when (ruleId) {
    RuleId.NORM_UNICODE -> PlainEnglishNote(
      title = "Hidden Characters Cleaned",
      explanation = "Invisible zero-width spaces or lookalike Cyrillic/Greek letters were normalized before scanning."
    )
    RuleId.PHI_SSN -> PlainEnglishNote(
      title = "Social Security Number",
      explanation = "Caught a 9-digit SSN pattern. Never send SSNs to cloud AI or external bug trackers."
    )
    RuleId.PHI_MRN_ACCT -> PlainEnglishNote(
      title = "Medical Record / Account ID",
      explanation = "Caught an anchored MRN, Chart#, Policy, or Account ID."
    )
    RuleId.PHI_CONTACT -> PlainEnglishNote(
      title = "Phone, Email, IP, or URL",
      explanation = "Caught direct contact or network info (phone, fax, email, IP address, or web link)."
    )
    RuleId.PHI_DATE_AGE -> PlainEnglishNote(
      title = "Exact Date or Age 90+",
      explanation = "HIPAA Safe Harbor keeps only the year on dates and groups ages over 89 into '90+'."
    )
    RuleId.PHI_GEO -> PlainEnglishNote(
      title = "Street Address or ZIP",
      explanation = "Removed street-level location. Restricted low-population ZIP prefixes are zeroed to [ZIP_000]."
    )
    RuleId.PHI_DEVICE_VEH -> PlainEnglishNote(
      title = "Device Serial / IMEI / VIN",
      explanation = "Caught a unique hardware or vehicle identifier (IMEI, MAC, VIN, or Serial)."
    )
    RuleId.PHI_NAME_ANCHOR -> PlainEnglishNote(
      title = "Patient / Resident Name",
      explanation = "Found a person's name right after a clinical label (like Patient:, Resident:, Room, or Pt)."
    )
    RuleId.PHI_NAME_HEUR -> PlainEnglishNote(
      title = "Possible Unlabeled Name",
      explanation = "Found two capitalized words that aren't a known medication or Android class. Blocked externally; tagged locally."
    )
    RuleId.PAYLOAD_TOO_LARGE -> PlainEnglishNote(
      title = "Text Too Long",
      explanation = "Input exceeded the 64,000-character safety limit, so the firewall blocked it instead of risking a partial scan."
    )
    RuleId.POST_SCAN_INVARIANT_BREACH -> PlainEnglishNote(
      title = "Double-Check Caught Leftover PHI",
      explanation = "The post-scrub safety check found a remaining high-risk ID and locked the output automatically."
    )
    RuleId.SCANNER_FAILURE -> PlainEnglishNote(
      title = "Safety Lock Engaged (Fail-Closed)",
      explanation = "The scanner timed out or hit an error, so nothing was passed through."
    )
  }

  fun summarizeRetrace(result: RetraceResult): PlainEnglishNote {
    if (RetraceWarning.MAP_ID_MISMATCH in result.warnings) {
      return PlainEnglishNote(
        title = "Wrong mapping.txt File (Map ID Mismatch)",
        explanation = "This crash trace came from build '${result.traceMapIds.joinToString()}', but your mapping.txt is for '${result.mappingPgMapId}'. Grab the matching Release mapping.txt from that exact build."
      )
    }
    if (result.frames.isEmpty()) {
      return PlainEnglishNote(
        title = "No Stack Frames Found",
        explanation = "Paste lines containing 'at class.method(file:line)' or a raw adb logcat crash block."
      )
    }
    val realAppFrame = result.frames.firstOrNull {
      !it.isSynthesized && it.status != FrameResolutionStatus.UNMAPPED
    }
    val hasInlined = result.frames.any { it.isInlined }
    val hasAmbiguous = result.frames.any { it.isAmbiguous }

    return when {
      hasInlined && realAppFrame != null -> PlainEnglishNote(
        title = "Inlined Crash Unpacked",
        explanation = "R8 merged multiple functions onto one line. The real innermost crash starts at ${realAppFrame.formatCompact()}."
      )
      hasAmbiguous -> PlainEnglishNote(
        title = "Multiple Possible Methods (Unknown Source)",
        explanation = "The crash trace omitted line numbers, so R8 couldn't tell overloaded methods apart. Check all listed candidates."
      )
      realAppFrame != null -> PlainEnglishNote(
        title = "Root Cause Located",
        explanation = "First non-compiler frame in your code: ${realAppFrame.formatCompact()}."
      )
      else -> PlainEnglishNote(
        title = "Frames Could Not Be Mapped",
        explanation = "These classes aren't in the loaded mapping.txt (they may be Android framework or un-obfuscated classes)."
      )
    }
  }
}
