package com.devineai.core.verifier

/**
 * Stage 1 — Mode-Aware State-Machine Lexer Stripper.
 *
 * Defeats comment-spoofing and string-literal spoofing deterministically without regexes:
 * - [SanitizerMode.KOTLIN]: Tracks `NORMAL`, `LINE_COMMENT` (`//`), nested `BLOCK_COMMENT`
 *   (`/* /* ... */ */` with depth counter), `STRING_LITERAL` (`"..."` with escapes),
 *   `RAW_STRING` (`"""..."""`), and `CHAR_LITERAL` (`'...'`). Replaces comment bodies with spaces
 *   and clears string interiors to `""` while preserving line breaks.
 * - [SanitizerMode.PROGUARD]: Strips `#` (and `//`) comments to end-of-line, collapses multi-line
 *   rule blocks, and normalizes whitespace.
 */
object CodeSanitizer {

  private enum class KotlinLexerState {
    NORMAL,
    LINE_COMMENT,
    BLOCK_COMMENT,
    STRING_LITERAL,
    RAW_STRING,
    CHAR_LITERAL
  }

  fun sanitize(source: String, mode: SanitizerMode): String = when (mode) {
    SanitizerMode.KOTLIN -> sanitizeKotlin(source)
    SanitizerMode.PROGUARD -> sanitizeProguard(source)
  }

  fun sanitizeKotlin(source: String): String {
    if (source.isEmpty()) return ""
    val out = StringBuilder(source.length)
    var state = KotlinLexerState.NORMAL
    var blockDepth = 0
    var rawStringNewlines = 0
    var i = 0
    val n = source.length

    while (i < n) {
      val ch = source[i]
      val next = if (i + 1 < n) source[i + 1] else '\u0000'
      val next2 = if (i + 2 < n) source[i + 2] else '\u0000'

      when (state) {
        KotlinLexerState.NORMAL -> {
          when {
            ch == '/' && next == '/' -> {
              out.append("  ")
              state = KotlinLexerState.LINE_COMMENT
              i += 2
            }
            ch == '/' && next == '*' -> {
              out.append("  ")
              state = KotlinLexerState.BLOCK_COMMENT
              blockDepth = 1
              i += 2
            }
            ch == '"' && next == '"' && next2 == '"' -> {
              state = KotlinLexerState.RAW_STRING
              rawStringNewlines = 0
              i += 3
            }
            ch == '"' -> {
              out.append('"')
              state = KotlinLexerState.STRING_LITERAL
              i += 1
            }
            ch == '\'' -> {
              out.append('\'')
              state = KotlinLexerState.CHAR_LITERAL
              i += 1
            }
            else -> {
              out.append(ch)
              i += 1
            }
          }
        }

        KotlinLexerState.LINE_COMMENT -> {
          if (ch == '\n' || ch == '\r') {
            out.append(ch)
            state = KotlinLexerState.NORMAL
          } else {
            out.append(' ')
          }
          i += 1
        }

        KotlinLexerState.BLOCK_COMMENT -> {
          when {
            ch == '/' && next == '*' -> {
              blockDepth += 1
              out.append("  ")
              i += 2
            }
            ch == '*' && next == '/' -> {
              blockDepth -= 1
              out.append("  ")
              if (blockDepth <= 0) {
                blockDepth = 0
                state = KotlinLexerState.NORMAL
              }
              i += 2
            }
            ch == '\n' || ch == '\r' -> {
              out.append(ch)
              i += 1
            }
            else -> {
              out.append(' ')
              i += 1
            }
          }
        }

        KotlinLexerState.STRING_LITERAL -> {
          when {
            ch == '\\' && i + 1 < n -> {
              // Skip escaped character inside string literal (e.g. \", \\, \$)
              if (next == '\n' || next == '\r') {
                out.append(next)
              }
              i += 2
            }
            ch == '"' -> {
              out.append('"')
              state = KotlinLexerState.NORMAL
              i += 1
            }
            ch == '\n' || ch == '\r' -> {
              // Unterminated single-line string fallback: close quote and preserve line break
              out.append('"').append(ch)
              state = KotlinLexerState.NORMAL
              i += 1
            }
            else -> {
              // Strip string interior so spoofed code inside "..." is cleared to ""
              i += 1
            }
          }
        }

        KotlinLexerState.RAW_STRING -> {
          if (ch == '"' && next == '"' && next2 == '"') {
            // Advance past any trailing extra quotes immediately preceding the closing """
            var endQuoteRun = i + 3
            while (endQuoteRun < n && source[endQuoteRun] == '"') {
              endQuoteRun += 1
            }
            out.append("\"\"")
            repeat(rawStringNewlines) { out.append('\n') }
            state = KotlinLexerState.NORMAL
            i = endQuoteRun
          } else {
            if (ch == '\n') rawStringNewlines += 1
            i += 1
          }
        }

        KotlinLexerState.CHAR_LITERAL -> {
          when {
            ch == '\\' && i + 1 < n -> {
              // Consume escaped character (e.g. \', \\, or \u in '\u0027') and STAY in CHAR_LITERAL
              // until the actual unescaped closing single quote is reached.
              if (next == '\n' || next == '\r') {
                out.append('\'').append(next)
                state = KotlinLexerState.NORMAL
              }
              i += 2
            }
            ch == '\'' -> {
              out.append('\'')
              state = KotlinLexerState.NORMAL
              i += 1
            }
            ch == '\n' || ch == '\r' -> {
              out.append('\'').append(ch)
              state = KotlinLexerState.NORMAL
              i += 1
            }
            else -> {
              // Strip char literal interior (including remaining hex digits of \uXXXX)
              i += 1
            }
          }
        }
      }
    }

    // Close unclosed string literal cleanly if input was truncated mid-string
    if (state == KotlinLexerState.STRING_LITERAL) {
      out.append('"')
    } else if (state == KotlinLexerState.RAW_STRING) {
      out.append("\"\"")
    }

    return out.toString()
  }

  /**
   * Strips ProGuard `#` comments (and accidental `//` line comments) to end-of-line,
   * collapses multi-line rule blocks, and normalizes whitespace.
   */
  fun sanitizeProguard(source: String): String {
    if (source.isEmpty()) return ""
    val stripped = StringBuilder(source.length)
    var inComment = false
    var i = 0
    val n = source.length

    while (i < n) {
      val ch = source[i]
      val next = if (i + 1 < n) source[i + 1] else '\u0000'
      if (inComment) {
        if (ch == '\n' || ch == '\r') {
          inComment = false
          stripped.append(' ')
        }
        i += 1
      } else {
        when {
          ch == '#' -> {
            inComment = true
            i += 1
          }
          ch == '/' && next == '/' -> {
            inComment = true
            i += 2
          }
          ch == '\n' || ch == '\r' || ch == '\t' -> {
            stripped.append(' ')
            i += 1
          }
          else -> {
            stripped.append(ch)
            i += 1
          }
        }
      }
    }

    // Normalize consecutive whitespace runs into single spaces
    val collapsed = StringBuilder(stripped.length)
    var prevWasSpace = true
    for (idx in stripped.indices) {
      val c = stripped[idx]
      if (c.isWhitespace()) {
        if (!prevWasSpace) {
          collapsed.append(' ')
          prevWasSpace = true
        }
      } else {
        collapsed.append(c)
        prevWasSpace = false
      }
    }
    return collapsed.toString().trim()
  }
}
