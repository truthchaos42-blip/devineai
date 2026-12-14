package com.devineai.core.firewall

/**
 * Tier 2 Protected Domain Allowlists for resolving the Capitalized Name Trade-Off without ML/NER.
 * Exempts clinical/QMAP medications, dosage forms, routes, facility labels, and Android/Kotlin
 * stack-trace or architectural terms from heuristic name redaction.
 */
object DomainAllowlists {

  val CLINICAL_QMAP_TERMS: Set<String> = setOf(
    // Common medications (generic & brand) + salt/release modifiers
    "acetaminophen", "tylenol", "albuterol", "alprazolam", "amlodipine", "amoxicillin",
    "apixaban", "eliquis", "aspirin", "atenolol", "atorvastatin", "lipitor", "azithromycin",
    "baclofen", "bisacodyl", "budesonide", "bupropion", "buspirone", "calcium", "carbonate",
    "carbidopa", "carvedilol", "celecoxib", "cephalexin", "cetirizine", "chloride",
    "ciprofloxacin", "citalopram", "clavulanate", "clonazepam", "clonidine", "clopidogrel",
    "clotrimazole", "cyclobenzaprine", "dexamethasone", "diazepam", "diclofenac", "digoxin",
    "diltiazem", "diphenhydramine", "docusate", "donepezil", "doxycycline", "duloxetine",
    "empagliflozin", "jardiance", "enalapril", "enoxaparin", "escitalopram", "esomeprazole",
    "famotidine", "ferrous", "finasteride", "fluconazole", "fluoxetine", "fluticasone",
    "folic", "acid", "furosemide", "lasix", "gabapentin", "glargine", "glimepiride",
    "glipizide", "glycol", "haloperidol", "heparin", "hydralazine", "hydrochlorothiazide",
    "hydrocodone", "hydrocortisone", "hydromorphone", "hydroxychloroquine", "hydroxyzine",
    "ibuprofen", "insulin", "lantus", "humalog", "novolog", "ipratropium", "isosorbide",
    "ketorolac", "labetalol", "lactulose", "lamotrigine", "lansoprazole", "latanoprost",
    "levetiracetam", "keppra", "levodopa", "levofloxacin", "levothyroxine", "synthroid",
    "lidocaine", "linagliptin", "lisinopril", "lispro", "aspart", "lithium", "loperamide",
    "loratadine", "lorazepam", "ativan", "losartan", "lovastatin", "magnesium", "melatonin",
    "meloxicam", "memantine", "metformin", "methocarbamol", "methylprednisolone",
    "metoclopramide", "metoprolol", "metronidazole", "miralax", "mirtazapine", "mononitrate",
    "montelukast", "morphine", "mupirocin", "naloxone", "narcan", "naproxen", "nifedipine",
    "nitrofurantoin", "nitroglycerin", "nortriptyline", "nystatin", "olanzapine",
    "omeprazole", "ondansetron", "zofran", "oxybutynin", "oxycodone", "oxide",
    "pantoprazole", "paroxetine", "penicillin", "phenytoin", "pioglitazone", "polyethylene",
    "potassium", "pramipexole", "pravastatin", "prednisolone", "prednisone", "pregabalin",
    "prochlorperazine", "promethazine", "propranolol", "quetiapine", "seroquel", "ramipril",
    "ranitidine", "risperidone", "rivaroxaban", "xarelto", "rosuvastatin", "crestor",
    "semaglutide", "ozempic", "senna", "sertraline", "zoloft", "simvastatin", "sitagliptin",
    "sodium", "spironolactone", "succinate", "sucralfate", "sulfamethoxazole", "sulfate",
    "sumatriptan", "tamsulosin", "tartrate", "temazepam", "terazosin", "timolol",
    "tiotropium", "topiramate", "torsemide", "tramadol", "trazodone", "triamcinolone",
    "trimethoprim", "valacyclovir", "valproate", "valsartan", "vancomycin", "venlafaxine",
    "verapamil", "vitamin", "warfarin", "coumadin", "zolpidem",
    // Release, dosage forms, routes, QMAP workflow terms
    "extended", "delayed", "immediate", "sustained", "controlled", "modified", "release",
    "tablet", "tablets", "capsule", "capsules", "caplet", "solution", "suspension", "syrup",
    "elixir", "inhaler", "nebulizer", "patch", "cream", "ointment", "gel", "lotion", "drops",
    "spray", "powder", "injection", "syringe", "vial", "pen", "blister", "pack", "bottle",
    "oral", "sublingual", "buccal", "topical", "transdermal", "ophthalmic", "otic", "nasal",
    "inhaled", "subcutaneous", "intramuscular", "intravenous", "rectal", "enteral",
    "administered", "refused", "held", "withheld", "verified", "scheduled", "routine",
    "stat", "prn", "bid", "tid", "qid", "qhs", "qam", "qpm", "daily", "weekly", "monthly",
    "morning", "afternoon", "evening", "bedtime", "night", "shift", "handoff", "report",
    "medication", "med", "pass", "safety", "lab", "manual", "check", "five", "rights",
    "right", "dose", "route", "time", "documentation", "reason", "code", "order", "active",
    "expired", "discontinued", "reordered", "refill", "pharmacy", "nursing", "station",
    "cart", "mar", "emar", "qmap", "preceptor", "clinical", "triage",
    // Vitals, anatomy, facility wings
    "vitals", "blood", "pressure", "heart", "rate", "pulse", "oxygen", "saturation",
    "respiratory", "temperature", "glucose", "fingerstick", "pain", "scale", "fall", "risk",
    "allergy", "allergies", "known", "drug", "reaction", "stable", "condition", "alert",
    "oriented", "normal", "limits", "clear", "lungs", "edema", "upper", "lower", "left",
    "deltoid", "abdomen", "quadrant", "chest", "arm", "leg", "eye", "ear",
    "a-wing", "b-wing", "c-wing", "d-wing", "wing", "north", "south", "east", "west",
    "memory", "care", "assisted", "living", "skilled", "facility", "unit", "floor", "hall",
    "room", "rm", "bed",
    // Days & months
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "march", "april", "may", "june", "july", "august",
    "september", "october", "november", "december"
  )

  val ANDROID_TECH_TERMS: Set<String> = setOf(
    "android", "studio", "kotlin", "java", "compose", "jetpack", "material", "gradle",
    "build", "release", "debug", "minify", "proguard", "r8", "retrace", "mapping",
    "error", "warning", "info", "verbose", "fatal", "exception", "throwable", "crash",
    "stack", "trace", "frame", "inline", "inlined", "synthesized", "lambda", "bridge",
    "main", "thread", "worker", "background", "dispatcher", "coroutine", "scope", "flow",
    "state", "channel", "mutex", "atomic", "process", "system", "server", "client",
    "activity", "fragment", "service", "broadcast", "receiver", "content", "provider",
    "intent", "bundle", "context", "application", "manifest", "permission", "window",
    "view", "model", "viewmodel", "lifecycle", "repository", "datasource", "database",
    "room", "schema", "migration", "entity", "dao", "query", "table", "column", "index",
    "network", "socket", "timeout", "http", "https", "okhttp", "retrofit", "firebase",
    "google", "pixel", "watch", "emulator", "device", "camera", "barcode", "mlkit",
    "mediapipe", "ollama", "gemini", "nano", "local", "cloud", "strict", "fallback",
    "firewall", "policy", "boundary", "egress", "external", "scrub", "forward", "blocked",
    "scrubbed", "clean", "result", "verifier", "sanitizer", "lexer", "parser", "engine",
    "unknown", "source", "native", "method", "line", "number", "null", "pointer",
    "illegal", "argument", "out", "bounds", "concurrent", "modification", "class", "cast",
    "serialization", "companion", "serializer", "keep", "rule", "rules", "wildcard",
    "string", "boolean", "integer", "double", "float", "long", "byte", "array", "list",
    "map", "set", "collection", "sequence", "stream", "reader", "writer", "buffer",
    "file", "path", "memory", "heap", "garbage", "collector", "caused", "by", "suppressed",
    "note", "summary", "status", "update", "action", "required", "high", "medium", "low",
    "critical", "severity", "pass", "fail", "true", "false", "good", "thank", "please"
  )

  /**
   * Unambiguous non-name nouns/verbs/modifiers: if either word in a capitalized bigram is in this
   * set, the bigram cannot be a bare two-word person name (e.g. "Administered Lisinopril",
   * "Lisinopril Tablet", "Runtime Exception", "Unknown Source").
   */
  val NON_NAME_DISQUALIFIERS: Set<String> = setOf(
    "administered", "refused", "withheld", "verified", "scheduled", "discontinued",
    "tablet", "tablets", "capsule", "capsules", "caplet", "solution", "suspension",
    "inhaler", "nebulizer", "ointment", "injection", "syringe", "blister",
    "sublingual", "transdermal", "ophthalmic", "subcutaneous", "intramuscular", "intravenous",
    "extended", "delayed", "sustained", "release", "hydrochlorothiazide",
    "lisinopril", "metformin", "atorvastatin", "amlodipine", "levothyroxine", "omeprazole",
    "pantoprazole", "gabapentin", "sertraline", "furosemide", "metoprolol", "apixaban",
    "rivaroxaban", "warfarin", "acetaminophen", "ibuprofen", "albuterol", "insulin",
    "amoxicillin", "ondansetron", "lorazepam", "levetiracetam",
    "exception", "throwable", "activity", "fragment", "viewmodel", "repository", "database",
    "coroutine", "dispatcher", "proguard", "retrace", "firewall", "serializer", "serialization",
    "compose", "kotlin", "android", "gradle", "source", "thread", "method",
    "wing", "a-wing", "b-wing", "c-wing", "d-wing", "room", "rm", "bed", "vitals", "handoff",
    "allergy", "allergies", "alert", "oriented", "stable", "fell", "fall", "denies", "denied",
    "dizzy", "coli", "diff", "difficile", "aureus", "albicans", "pneumoniae", "pyogenes",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "march", "april", "july", "august", "september",
    "october", "november", "december"
  )

  fun isProtectedTerm(word: String): Boolean {
    val lower = word.lowercase()
    return lower in CLINICAL_QMAP_TERMS || lower in ANDROID_TECH_TERMS
  }

  fun hasCamelCaseHump(token: String): Boolean {
    for (i in 1 until token.length) {
      if (token[i - 1].isLowerCase() && token[i].isUpperCase()) return true
    }
    return false
  }

  fun isExemptBigram(word1: String, word2: String): Boolean {
    if (hasCamelCaseHump(word1) || hasCamelCaseHump(word2)) return true
    val w1 = word1.lowercase()
    val w2 = word2.lowercase()
    if (w1 in NON_NAME_DISQUALIFIERS || w2 in NON_NAME_DISQUALIFIERS) return true
    return isProtectedTerm(w1) && isProtectedTerm(w2)
  }
}
