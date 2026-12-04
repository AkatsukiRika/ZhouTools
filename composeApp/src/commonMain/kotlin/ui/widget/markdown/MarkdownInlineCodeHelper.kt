package ui.widget.markdown

import org.intellij.markdown.ast.ASTNode

/**
 * Pure-Kotlin helpers for inline code (`CODE_SPAN`) text extraction, line-break safety,
 * and line-segment clipping for rounded background drawing.
 */
internal object MarkdownInlineCodeHelper {

    internal const val NO_BREAK_SPACE: Char = '\u00A0'
    internal const val ZERO_WIDTH_SPACE: Char = '\u200B'

    private val LEADING_NO_BREAK_PREDECESSORS = setOf(
        '(', '（', '[', '【', '{', '「', '『', '《', '“', '‘', '<'
    )

    private val TRAILING_NO_BREAK_FOLLOWERS = setOf(
        ')', '）', ']', '】', '}', '」', '』', '》', '”', '’', '>',
        ',', '，', '.', '。', '、', ':', '：', ';', '；', '!', '！', '?', '？'
    )

    internal data class LineSegment(
        val lineIndex: Int,
        val startOffset: Int,
        val endOffset: Int
    )

    /**
     * Extracts raw inline code text from a Markdown `CODE_SPAN` AST node per CommonMark §6.1:
     * - Strips opening/closing backtick delimiters.
     * - Converts line endings inside the code span to spaces.
     * - Strips one leading and one trailing space if the content starts and ends with a space
     *   and is not entirely spaces.
     * - Replaces any remaining leading/trailing ASCII spaces with NBSP so non-blank code spans
     *   never split an isolated leading/trailing space onto an adjacent line.
     */
    fun extractInlineCodeText(content: String, node: ASTNode): String {
        val children = node.children
        if (children.size < 2) {
            return ""
        }
        val innerStart = children.first().endOffset
        val innerEnd = children.last().startOffset
        if (innerStart >= innerEnd || innerStart < 0 || innerEnd > content.length) {
            return ""
        }

        var text = content.substring(innerStart, innerEnd)
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')

        if (text.length >= 2 && text.first() == ' ' && text.last() == ' ' && text.any { it != ' ' }) {
            text = text.substring(1, text.length - 1)
        }

        if (text.any { !isBlankInlineChar(it) }) {
            text = protectBoundarySpaces(text)
        }

        return text
    }

    /**
     * Returns whether a zero-width break opportunity should be placed right before a `CODE_SPAN`
     * so non-breaking inner padding (`\u00A0`) does not glue the preceding CJK/word character
     * onto the next line, while still keeping opening brackets attached to the code span.
     */
    fun shouldInsertLeadingBreakOpportunity(content: String, nodeStartOffset: Int): Boolean {
        if (nodeStartOffset <= 0 || nodeStartOffset > content.length) return false
        val prev = content[nodeStartOffset - 1]
        if (prev.isWhitespace() || isInvisibleFormatChar(prev)) return false
        return prev !in LEADING_NO_BREAK_PREDECESSORS
    }

    /**
     * Returns whether a zero-width break opportunity should be placed right after a `CODE_SPAN`
     * so following CJK/word characters or opening brackets can wrap cleanly onto the next line,
     * while keeping closing brackets and trailing punctuation attached to the code span.
     */
    fun shouldInsertTrailingBreakOpportunity(content: String, nodeEndOffset: Int): Boolean {
        if (nodeEndOffset < 0 || nodeEndOffset >= content.length) return false
        val next = content[nodeEndOffset]
        if (next.isWhitespace() || isInvisibleFormatChar(next)) return false
        return next !in TRAILING_NO_BREAK_FOLLOWERS
    }

    /**
     * Returns true if [text] in `[start, end)` contains at least one visible (non-whitespace,
     * non-NBSP, non-zero-width) character.
     */
    fun hasVisibleContent(text: CharSequence, start: Int, end: Int): Boolean {
        val safeStart = start.coerceIn(0, text.length)
        val safeEnd = end.coerceIn(0, text.length)
        for (index in safeStart until safeEnd) {
            if (!isBlankInlineChar(text[index])) {
                return true
            }
        }
        return false
    }

    /**
     * Computes per-line visible character ranges `[startOffset, endOffset)` for an exclusive
     * span `[spanStart, spanEnd)`.
     *
     * Fixes two classic inline-code background issues:
     * 1. Computes `endLine` from `spanEnd - 1` (inclusive last char) instead of `spanEnd`,
     *    preventing an empty box at the start of the next line when a span ends right at a line wrap.
     * 2. Clips each line against its visible line end and skips blank-only line fragments when
     *    the overall span has visible characters, preventing empty boxes at line ends/starts.
     */
    fun computeLineSpanSegments(
        text: CharSequence,
        spanStart: Int,
        spanEnd: Int,
        lineForOffset: (Int) -> Int,
        lineStartForLine: (Int) -> Int,
        lineVisibleEndForLine: (Int) -> Int
    ): List<LineSegment> {
        val textLength = text.length
        if (textLength == 0) return emptyList()

        val safeStart = spanStart.coerceIn(0, textLength)
        val safeEnd = spanEnd.coerceIn(0, textLength)
        if (safeStart >= safeEnd) return emptyList()

        val startLine = lineForOffset(safeStart)
        val endLine = lineForOffset(safeEnd - 1)
        if (endLine < startLine) return emptyList()

        val spanHasVisible = hasVisibleContent(text, safeStart, safeEnd)
        val segments = ArrayList<LineSegment>(endLine - startLine + 1)

        for (lineIndex in startLine..endLine) {
            val lineStart = lineStartForLine(lineIndex)
            val lineVisibleEnd = lineVisibleEndForLine(lineIndex)
            val segStart = maxOf(safeStart, lineStart)
            val segEnd = minOf(safeEnd, lineVisibleEnd)
            if (segStart >= segEnd) continue
            if (spanHasVisible && !hasVisibleContent(text, segStart, segEnd)) continue

            segments.add(
                LineSegment(
                    lineIndex = lineIndex,
                    startOffset = segStart,
                    endOffset = segEnd
                )
            )
        }

        return segments
    }

    private fun protectBoundarySpaces(text: String): String {
        val firstVisible = text.indexOfFirst { !isBlankInlineChar(it) }
        val lastVisible = text.indexOfLast { !isBlankInlineChar(it) }
        if (firstVisible <= 0 && lastVisible == text.lastIndex) {
            return text
        }

        return buildString(text.length) {
            for (i in text.indices) {
                val ch = text[i]
                if ((i < firstVisible || i > lastVisible) && ch == ' ') {
                    append(NO_BREAK_SPACE)
                } else {
                    append(ch)
                }
            }
        }
    }

    private fun isBlankInlineChar(ch: Char): Boolean {
        return ch.isWhitespace() ||
            ch == NO_BREAK_SPACE ||
            ch == '\u202F' ||
            isInvisibleFormatChar(ch)
    }

    private fun isInvisibleFormatChar(ch: Char): Boolean {
        return ch == ZERO_WIDTH_SPACE || ch == '\u2060' || ch == '\uFEFF'
    }
}
