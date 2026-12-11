package com.devineai.core.firewall

import java.text.Normalizer

/**
 * Pass 0 (NORM_UNICODE): Hardens input against Unicode evasion before regex/slot evaluation.
 * 1. Applies NFKC canonical decomposition + compatibility composition.
 * 2. Strips zero-width, directional formatting, and soft-hyphen characters.
 * 3. Maps Cyrillic and Greek confusable homoglyphs to ASCII Latin equivalents.
 */
object UnicodeNormalizer {

  private val ZERO_WIDTH_CODEPOINTS = setOf(
    '\u00AD', // Soft hyphen
    '\u180E', // Mongolian vowel separator
    '\u200B', // Zero-width space
    '\u200C', // Zero-width non-joiner
    '\u200D', // Zero-width joiner
    '\u200E', // Left-to-right mark
    '\u200F', // Right-to-left mark
    '\u202A', // LRE
    '\u202B', // RLE
    '\u202C', // PDF
    '\u202D', // LRO
    '\u202E', // RLO
    '\u2060', // Word joiner
    '\u2061', // Function application
    '\u2062', // Invisible times
    '\u2063', // Invisible separator
    '\u2064', // Invisible plus
    '\uFEFF'  // Zero-width no-break space / BOM
  )

  private val HOMOGLYPH_MAP: Map<Char, Char> = mapOf(
    // Cyrillic uppercase
    '\u0410' to 'A', // А
    '\u0412' to 'B', // В
    '\u0415' to 'E', // Е
    '\u0405' to 'S', // Ѕ
    '\u0406' to 'I', // І
    '\u0408' to 'J', // Ј
    '\u041A' to 'K', // К
    '\u041C' to 'M', // М
    '\u041D' to 'H', // Н
    '\u041E' to 'O', // О
    '\u0420' to 'P', // Р
    '\u0421' to 'C', // С
    '\u0422' to 'T', // Т
    '\u0423' to 'Y', // У
    '\u0425' to 'X', // Х
    // Cyrillic lowercase
    '\u0430' to 'a', // а
    '\u0435' to 'e', // е
    '\u0455' to 's', // ѕ
    '\u0456' to 'i', // і
    '\u0458' to 'j', // ј
    '\u043E' to 'o', // о
    '\u0440' to 'p', // р
    '\u0441' to 'c', // с
    '\u0443' to 'y', // у
    '\u0445' to 'x', // х
    // Greek uppercase
    '\u0391' to 'A', // Α
    '\u0392' to 'B', // Β
    '\u0395' to 'E', // Ε
    '\u0396' to 'Z', // Ζ
    '\u0397' to 'H', // Η
    '\u0399' to 'I', // Ι
    '\u039A' to 'K', // Κ
    '\u039C' to 'M', // Μ
    '\u039D' to 'N', // Ν
    '\u039F' to 'O', // Ο
    '\u03A1' to 'P', // Ρ
    '\u03A4' to 'T', // Τ
    '\u03A5' to 'Y', // Υ
    '\u03A7' to 'X', // Χ
    // Greek lowercase
    '\u03B1' to 'a', // α
    '\u03B5' to 'e', // ε
    '\u03B9' to 'i', // ι
    '\u03BA' to 'k', // κ
    '\u03BD' to 'n', // ν
    '\u03BF' to 'o', // ο
    '\u03C1' to 'p', // ρ
    '\u03C4' to 't', // τ
    '\u03C5' to 'u', // υ
    '\u03C7' to 'x'  // χ
  )

  data class NormalizationOutput(
    val text: String,
    val wasModified: Boolean
  )

  fun normalize(raw: String): NormalizationOutput {
    val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val sb = StringBuilder(nfkc.length)
    for (i in nfkc.indices) {
      val ch = nfkc[i]
      if (ch in ZERO_WIDTH_CODEPOINTS) continue
      sb.append(HOMOGLYPH_MAP[ch] ?: ch)
    }
    val result = sb.toString()
    return NormalizationOutput(
      text = result,
      wasModified = result != raw
    )
  }
}
