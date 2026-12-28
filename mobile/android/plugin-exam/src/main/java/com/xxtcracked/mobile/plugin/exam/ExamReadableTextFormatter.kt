package com.xxtcracked.mobile.plugin.exam

import android.content.Context
import kotlin.math.ceil

/**
 * Converts AI Markdown + LaTeX exam answers/explanations into clean Unicode plain text
 * and paginates them by estimated visual line count (accounting for screen width and fontScale)
 * so Android Live Updates BigTextStyle cards never suffer mid-sentence truncation.
 */
object ExamReadableTextFormatter {

    private val SUPERSCRIPT_MAP = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ',
    )

    private val SUBSCRIPT_MAP = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'o' to 'ₒ', 'x' to 'ₓ', 'n' to 'ₙ',
        'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'm' to 'ₘ', 'p' to 'ₚ',
    )

    // Ordered from longest/most-specific token to shortest so prefix collisions never occur.
    private val LATEX_SYMBOLS: List<Pair<String, String>> = listOf(
        "\\Longleftrightarrow" to "⇔",
        "\\Longrightarrow" to "⇒",
        "\\Longleftarrow" to "⇐",
        "\\leftrightarrow" to "↔",
        "\\Leftrightarrow" to "⇔",
        "\\longrightarrow" to "→",
        "\\longleftarrow" to "←",
        "\\rightarrow" to "→",
        "\\leftarrow" to "←",
        "\\Rightarrow" to "⇒",
        "\\Leftarrow" to "⇐",
        "\\uparrow" to "↑",
        "\\downarrow" to "↓",
        "\\varepsilon" to "ε",
        "\\vartheta" to "θ",
        "\\varphi" to "φ",
        "\\varrho" to "ρ",
        "\\subseteq" to "⊆",
        "\\supseteq" to "⊇",
        "\\subset" to "⊂",
        "\\supset" to "⊃",
        "\\emptyset" to "∅",
        "\\varnothing" to "∅",
        "\\therefore" to "∴",
        "\\because" to "∵",
        "\\triangle" to "△",
        "\\parallel" to "∥",
        "\\approx" to "≈",
        "\\propto" to "∝",
        "\\degree" to "°",
        "\\partial" to "∂",
        "\\forall" to "∀",
        "\\exists" to "∃",
        "\\lambda" to "λ",
        "\\Lambda" to "Λ",
        "\\otimes" to "⊗",
        "\\oplus" to "⊕",
        "\\notin" to "∉",
        "\\equiv" to "≡",
        "\\infty" to "∞",
        "\\nabla" to "∇",
        "\\times" to "×",
        "\\cdots" to "…",
        "\\ldots" to "…",
        "\\vdots" to "⋮",
        "\\angle" to "∠",
        "\\alpha" to "α",
        "\\gamma" to "γ",
        "\\Gamma" to "Γ",
        "\\delta" to "δ",
        "\\Delta" to "Δ",
        "\\theta" to "θ",
        "\\Theta" to "Θ",
        "\\kappa" to "κ",
        "\\sigma" to "σ",
        "\\Sigma" to "Σ",
        "\\omega" to "ω",
        "\\Omega" to "Ω",
        "\\upsilon" to "υ",
        "\\cdot" to "·",
        "\\dots" to "…",
        "\\perp" to "⊥",
        "\\prod" to "∏",
        "\\beta" to "β",
        "\\zeta" to "ζ",
        "\\iota" to "ι",
        "\\circ" to "°",
        "\\cong" to "≅",
        "\\leq" to "≤",
        "\\geq" to "≥",
        "\\neq" to "≠",
        "\\sim" to "~",
        "\\div" to "÷",
        "\\cup" to "∪",
        "\\cap" to "∩",
        "\\sum" to "∑",
        "\\int" to "∫",
        "\\phi" to "φ",
        "\\Phi" to "Φ",
        "\\psi" to "ψ",
        "\\Psi" to "Ψ",
        "\\chi" to "χ",
        "\\tau" to "τ",
        "\\rho" to "ρ",
        "\\eta" to "η",
        "\\lim" to "lim",
        "\\sin" to "sin",
        "\\cos" to "cos",
        "\\tan" to "tan",
        "\\cot" to "cot",
        "\\sec" to "sec",
        "\\csc" to "csc",
        "\\log" to "log",
        "\\exp" to "exp",
        "\\max" to "max",
        "\\min" to "min",
        "\\det" to "det",
        "\\pm" to "±",
        "\\mp" to "∓",
        "\\le" to "≤",
        "\\ge" to "≥",
        "\\ne" to "≠",
        "\\in" to "∈",
        "\\to" to "→",
        "\\pi" to "π",
        "\\Pi" to "Π",
        "\\mu" to "μ",
        "\\nu" to "ν",
        "\\xi" to "ξ",
        "\\Xi" to "Ξ",
        "\\ln" to "ln",
    )

    private val LATEX_WRAPPER_CMDS = listOf(
        "\\text", "\\textbf", "\\textit", "\\mathrm", "\\mathbf", "\\mathit",
        "\\mathbb", "\\mathcal", "\\operatorname", "\\boldsymbol", "\\boxed",
    )

    /**
     * Cleans Markdown and LaTeX markup into crisp Unicode plain text suitable for notifications.
     */
    fun toReadablePlainText(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw.replace("\r\n", "\n").replace('\r', '\n')

        // Convert fenced code blocks into indented/plain text
        text = text.replace(Regex("```[a-zA-Z0-9_-]*\\n?"), "")
        text = text.replace("```", "")

        // Convert LaTeX block & inline delimiters
        text = text.replace("$$", "\n")
        text = text.replace("\\[", "\n").replace("\\]", "\n")
        text = text.replace("\\(", "").replace("\\)", "")
        text = text.replace("$", "")

        // Convert LaTeX line breaks and spacing commands
        text = text.replace("\\\\", "\n")
        text = text.replace("\\qquad", "  ")
        text = text.replace("\\quad", " ")
        text = text.replace("\\,", " ")
        text = text.replace("\\;", " ")
        text = text.replace("\\:", " ")
        text = text.replace("\\!", "")
        text = text.replace("\\left", "")
        text = text.replace("\\right", "")
        text = text.replace("\\displaystyle", "")
        text = text.replace("\\limits", "")
        text = text.replace("\\begin{aligned}", "").replace("\\end{aligned}", "")
        text = text.replace("\\begin{align*}", "").replace("\\end{align*}", "")
        text = text.replace("\\begin{align}", "").replace("\\end{align}", "")
        text = text.replace("\\begin{cases}", "{").replace("\\end{cases}", "}")
        text = text.replace("&=", " = ").replace(" & ", " ")

        // Unwrap formatting commands like \text{...}, \mathrm{...}, \boxed{...}
        text = unwrapLatexCommands(text)

        // Convert \frac{a}{b} and \dfrac{a}{b} / \tfrac{a}{b} (iteratively handles nesting)
        text = replaceLatexFractions(text)

        // Convert \sqrt[n]{x} and \sqrt{x}
        text = replaceLatexSqrt(text)

        // Convert ^\circ -> ° before general superscript conversion
        text = text.replace(Regex("\\^\\s*\\{\\s*\\\\circ\\s*\\}"), "°")
        text = text.replace(Regex("\\^\\s*\\\\circ\\b"), "°")

        // Convert known LaTeX symbols & Greek letters
        for ((cmd, replacement) in LATEX_SYMBOLS) {
            if (text.contains(cmd)) {
                text = text.replace(Regex(Regex.escape(cmd) + "(?![a-zA-Z])"), replacement)
            }
        }

        // Convert superscripts and subscripts into Unicode where possible
        text = replaceScripts(text, '^', SUPERSCRIPT_MAP)
        text = replaceScripts(text, '_', SUBSCRIPT_MAP)

        // Remove leftover standalone braces from LaTeX grouping
        text = text.replace("{", "").replace("}", "")

        // Clean Markdown formatting
        text = text.replace(Regex("(?m)^#{1,6}\\s+(.+)$")) { mr ->
            "【${mr.groupValues[1].trim()}】"
        }
        text = text.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        text = text.replace(Regex("__(.+?)__"), "$1")
        text = text.replace(Regex("`([^`]+)`"), "$1")
        text = text.replace(Regex("(?m)^\\s*[-*]\\s+"), "• ")
        text = text.replace(Regex("(?m)^\\s*>\\s?"), "")

        // Normalize per-line whitespace & collapse excess empty lines
        val cleanedLines = text.split('\n').map { line ->
            line.replace(Regex("[ \\t]{2,}"), " ").trim()
        }
        val sb = StringBuilder()
        var consecutiveBlank = 0
        for (line in cleanedLines) {
            if (line.isEmpty()) {
                consecutiveBlank++
                if (consecutiveBlank <= 1 && sb.isNotEmpty()) {
                    sb.append('\n')
                }
            } else {
                consecutiveBlank = 0
                if (sb.isNotEmpty() && sb.last() != '\n') {
                    sb.append('\n')
                }
                sb.append(line)
            }
        }
        return sb.toString().trim()
    }

    /**
     * Combines summary and explanation without duplication, then paginates according to
     * current display width, system font scale, and the user's density preset.
     */
    fun buildPagesForState(
        context: Context,
        summary: String,
        explanation: String,
        errorText: String = "",
    ): List<String> {
        val maxLines = ExamLiveUpdatePrefs.getDensityPreset(context).maxLines
        val unitsPerLine = estimateVisualUnitsPerLine(context)

        val cleanError = toReadablePlainText(errorText)
        if (cleanError.isNotEmpty()) {
            return paginateText(cleanError, unitsPerLine, maxLines)
        }

        val cleanSummary = toReadablePlainText(summary)
        val cleanExp = toReadablePlainText(explanation)

        val combined = when {
            cleanSummary.isEmpty() -> cleanExp
            cleanExp.isEmpty() -> cleanSummary
            cleanExp.startsWith(cleanSummary) -> cleanExp
            cleanSummary.length <= 40 && cleanExp.take(80).contains(cleanSummary) -> cleanExp
            else -> "$cleanSummary\n$cleanExp"
        }

        if (combined.isBlank()) {
            return emptyList()
        }
        return paginateText(combined, unitsPerLine, maxLines)
    }

    /**
     * Builds a realistic multi-page sample text so users can verify line density & pagination
     * immediately in their own device's Live Update card.
     */
    fun buildPreviewPages(context: Context): List<String> {
        val sampleSummary = "答案：B（x² + 2x - 3 = 0 的正实根为 x = 1）"
        val sampleExplanation = listOf(
            "**解题思路**：",
            "1. 对原方程 \$x^2 + 2x - 3 = 0\$ 进行因式分解，得到 \$(x + 3)(x - 1) = 0\$。",
            "2. 解得两根 \$x_1 = -3\$，\$x_2 = 1\$。",
            "3. 由题意要求取正实根，且满足 \$\\Delta = b^2 - 4ac = 16 > 0\$，\$\\sqrt{\\Delta} = 4\$，故唯一符合条件的解为 \$x = \\frac{-2 + 4}{2} = 1\$。",
            "4. 代入原式验算：\$1^2 + 2 \\times 1 - 3 = 0\$，等式成立。",
            "5. 因此正确选项为 B。你可以点击下方「上一页 / 下一页」确认当前档位是否完整显示、无截断。",
        ).joinToString("\n")
        return buildPagesForState(context, sampleSummary, sampleExplanation)
    }

    /**
     * Estimates how many CJK-width characters fit on a single BigTextStyle notification line
     * inside an Android 16+ Promoted Live Update card (which reserves a left app-icon column).
     */
    fun estimateVisualUnitsPerLine(context: Context): Int {
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val screenWidthDp = (dm.widthPixels / density).coerceIn(320f, 440f)
        val fontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 1.6f)
        // Promoted Live Update card chrome: outer margins + left icon column + inner padding ~= 118dp.
        val availableWidthDp = (screenWidthDp - 118f).coerceAtLeast(180f)
        val cjkCharDp = 15.6f * fontScale
        return (availableWidthDp / cjkCharDp).toInt().coerceIn(10, 22)
    }

    /**
     * Splits cleaned text into pages where each page fits within [maxLines] visual lines
     * at [unitsPerLine] CJK-equivalent width units per line.
     *
     * Lines originating from the same paragraph are rejoined smoothly without forced hard
     * newlines so Android's native StaticLayout never creates awkward 1-character orphan lines.
     */
    fun paginateText(
        text: String,
        unitsPerLine: Int,
        maxLines: Int,
    ): List<String> {
        val safeUnits = unitsPerLine.coerceAtLeast(10)
        val safeLines = maxLines.coerceAtLeast(2)
        val normalized = text.trim()
        if (normalized.isEmpty()) return emptyList()

        data class WrappedLine(val text: String, val paragraphId: Int)

        val visualLines = mutableListOf<WrappedLine>()
        val paragraphs = normalized.split('\n')
        var paraId = 0
        for (para in paragraphs) {
            val trimmed = para.trim()
            if (trimmed.isEmpty()) continue
            paraId++
            val tempLines = mutableListOf<String>()
            wrapParagraphIntoLines(trimmed, safeUnits.toFloat(), tempLines)
            for (line in tempLines) {
                visualLines.add(WrappedLine(line, paraId))
            }
        }

        if (visualLines.isEmpty()) return emptyList()

        val pages = mutableListOf<String>()
        var idx = 0
        while (idx < visualLines.size) {
            val end = (idx + safeLines).coerceAtMost(visualLines.size)
            val slice = visualLines.subList(idx, end)
            val pageBuilder = StringBuilder()
            var prevPara = -1
            for (item in slice) {
                if (pageBuilder.isNotEmpty()) {
                    if (item.paragraphId != prevPara) {
                        pageBuilder.append('\n')
                    } else if (needsSpaceBetween(pageBuilder.last(), item.text.first())) {
                        pageBuilder.append(' ')
                    }
                }
                pageBuilder.append(item.text)
                prevPara = item.paragraphId
            }
            val pageText = pageBuilder.toString().trim()
            if (pageText.isNotEmpty()) {
                pages.add(pageText)
            }
            idx = end
        }
        return pages
    }

    private fun needsSpaceBetween(prev: Char, next: Char): Boolean {
        val prevAscii = prev.code in 0x21..0x7E
        val nextAscii = next.code in 0x21..0x7E
        return prevAscii && nextAscii && prev != '(' && prev != '/' && prev != '-' && next != ')' && next != ',' && next != '.'
    }

    private fun wrapParagraphIntoLines(
        paragraph: String,
        maxWidth: Float,
        out: MutableList<String>,
    ) {
        var pos = 0
        val len = paragraph.length
        while (pos < len) {
            while (pos < len && paragraph[pos] == ' ') pos++
            if (pos >= len) break

            var curWidth = 0f
            var breakPos = pos
            var lastSoftBreak = -1

            var i = pos
            while (i < len) {
                val ch = paragraph[i]
                val w = charVisualWidth(ch)
                if (curWidth + w > maxWidth && i > pos) {
                    break
                }
                curWidth += w
                i++
                breakPos = i
                if (isGoodLineBreakAfter(ch)) {
                    lastSoftBreak = i
                }
            }

            if (breakPos < len && lastSoftBreak > pos) {
                // Only use soft break if it doesn't waste more than 40% of the line.
                val usedFraction = (lastSoftBreak - pos).toFloat() / (breakPos - pos).coerceAtLeast(1)
                if (usedFraction >= 0.60f) {
                    breakPos = lastSoftBreak
                }
            }

            // Avoid breaking inside an ASCII word/number if possible.
            if (breakPos < len && breakPos > pos &&
                isAsciiWordChar(paragraph[breakPos - 1]) &&
                isAsciiWordChar(paragraph[breakPos])
            ) {
                var back = breakPos - 1
                while (back > pos && isAsciiWordChar(paragraph[back - 1])) {
                    back--
                }
                if (back > pos && (back - pos).toFloat() / (breakPos - pos) >= 0.55f) {
                    breakPos = back
                }
            }

            val line = paragraph.substring(pos, breakPos).trim()
            if (line.isNotEmpty()) {
                out.add(line)
            }
            pos = breakPos
        }
    }

    private fun charVisualWidth(ch: Char): Float {
        return when {
            ch == ' ' -> 0.35f
            ch.code in 0x20..0x7E -> 0.56f
            ch in '⁰'..'⁹' || ch in '₀'..'₉' -> 0.55f
            ch in "·•°±×÷≤≥≠≈→⇒⇔" -> 0.72f
            else -> 1.0f // CJK & full-width punctuation
        }
    }

    private fun isGoodLineBreakAfter(ch: Char): Boolean =
        ch in "，。；：、！？）】》 ,;:!?)】"

    private fun isAsciiWordChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.'

    private fun unwrapLatexCommands(input: String): String {
        var text = input
        for (pass in 0 until 3) {
            var changed = false
            for (cmd in LATEX_WRAPPER_CMDS) {
                var searchFrom = 0
                while (true) {
                    val idx = text.indexOf(cmd, searchFrom)
                    if (idx < 0) break
                    val braceStart = skipSpaces(text, idx + cmd.length)
                    if (braceStart < text.length && text[braceStart] == '{') {
                        val braceEnd = findMatchingBrace(text, braceStart)
                        if (braceEnd > braceStart) {
                            val inner = text.substring(braceStart + 1, braceEnd)
                            text = text.substring(0, idx) + inner + text.substring(braceEnd + 1)
                            searchFrom = idx + inner.length
                            changed = true
                            continue
                        }
                    }
                    searchFrom = idx + cmd.length
                }
            }
            if (!changed) break
        }
        return text
    }

    private fun replaceLatexFractions(input: String): String {
        var text = input
        val fracCmds = listOf("\\dfrac", "\\tfrac", "\\frac")
        for (pass in 0 until 4) {
            var changed = false
            for (cmd in fracCmds) {
                var searchFrom = 0
                while (true) {
                    val idx = text.indexOf(cmd, searchFrom)
                    if (idx < 0) break
                    val numStart = skipSpaces(text, idx + cmd.length)
                    if (numStart < text.length && text[numStart] == '{') {
                        val numEnd = findMatchingBrace(text, numStart)
                        if (numEnd > numStart) {
                            val denStart = skipSpaces(text, numEnd + 1)
                            if (denStart < text.length && text[denStart] == '{') {
                                val denEnd = findMatchingBrace(text, denStart)
                                if (denEnd > denStart) {
                                    val num = text.substring(numStart + 1, numEnd).trim()
                                    val den = text.substring(denStart + 1, denEnd).trim()
                                    val numStr = if (isSimpleToken(num)) num else "($num)"
                                    val denStr = if (isSimpleToken(den)) den else "($den)"
                                    val repl = "$numStr/$denStr"
                                    text = text.substring(0, idx) + repl + text.substring(denEnd + 1)
                                    searchFrom = idx + repl.length
                                    changed = true
                                    continue
                                }
                            }
                        }
                    }
                    searchFrom = idx + cmd.length
                }
            }
            if (!changed) break
        }
        return text
    }

    private fun replaceLatexSqrt(input: String): String {
        var text = input
        for (pass in 0 until 3) {
            var changed = false
            var searchFrom = 0
            while (true) {
                val idx = text.indexOf("\\sqrt", searchFrom)
                if (idx < 0) break
                var cursor = skipSpaces(text, idx + 5)
                var degreePrefix = ""
                if (cursor < text.length && text[cursor] == '[') {
                    val closeBracket = text.indexOf(']', cursor + 1)
                    if (closeBracket > cursor) {
                        val deg = text.substring(cursor + 1, closeBracket).trim()
                        degreePrefix = convertScriptChars(deg, SUPERSCRIPT_MAP) ?: deg
                        cursor = skipSpaces(text, closeBracket + 1)
                    }
                }
                if (cursor < text.length && text[cursor] == '{') {
                    val endBrace = findMatchingBrace(text, cursor)
                    if (endBrace > cursor) {
                        val inner = text.substring(cursor + 1, endBrace).trim()
                        val repl = if (isSimpleToken(inner)) {
                            "${degreePrefix}√$inner"
                        } else {
                            "${degreePrefix}√($inner)"
                        }
                        text = text.substring(0, idx) + repl + text.substring(endBrace + 1)
                        searchFrom = idx + repl.length
                        changed = true
                        continue
                    }
                }
                searchFrom = idx + 5
            }
            if (!changed) break
        }
        return text
    }

    private fun replaceScripts(
        input: String,
        marker: Char,
        map: Map<Char, Char>,
    ): String {
        val sb = StringBuilder(input.length)
        var i = 0
        val len = input.length
        while (i < len) {
            val ch = input[i]
            if (ch == marker && i + 1 < len) {
                val next = input[i + 1]
                if (next == '{') {
                    val end = findMatchingBrace(input, i + 1)
                    if (end > i + 1) {
                        val inner = input.substring(i + 2, end).trim()
                        val converted = convertScriptChars(inner, map)
                        if (converted != null) {
                            sb.append(converted)
                        } else {
                            sb.append(marker)
                            if (isSimpleToken(inner)) sb.append(inner) else sb.append("($inner)")
                        }
                        i = end + 1
                        continue
                    }
                } else {
                    val mapped = map[next]
                    if (mapped != null) {
                        sb.append(mapped)
                        i += 2
                        continue
                    }
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun convertScriptChars(text: String, map: Map<Char, Char>): String? {
        if (text.isEmpty()) return null
        val sb = StringBuilder(text.length)
        for (c in text) {
            if (c == ' ') continue
            val m = map[c] ?: return null
            sb.append(m)
        }
        return sb.toString()
    }

    private fun isSimpleToken(s: String): Boolean =
        s.length <= 2 && s.all { it.isLetterOrDigit() }

    private fun skipSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] == ' ') i++
        return i
    }

    private fun findMatchingBrace(text: String, openIdx: Int): Int {
        var depth = 0
        for (i in openIdx until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    @Suppress("unused")
    fun estimateLineCount(text: String, unitsPerLine: Int): Int {
        val safeUnits = unitsPerLine.coerceAtLeast(10).toFloat()
        return text.split('\n').sumOf { line ->
            if (line.isEmpty()) 1 else ceil(line.sumOf { charVisualWidth(it).toDouble() } / safeUnits).toInt().coerceAtLeast(1)
        }
    }
}
