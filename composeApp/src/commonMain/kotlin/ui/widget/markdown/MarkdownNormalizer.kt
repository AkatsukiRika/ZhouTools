package ui.widget.markdown

/**
 * Pure-Kotlin Markdown text preprocessor decoupled from UI and business logic.
 *
 * Handles cross-platform line-ending normalization and streaming edge cases
 * (such as trailing opening code fences before the first newline arrives).
 */
object MarkdownNormalizer {

    private data class OpenFence(
        val quotePrefix: String,
        val indentSpaces: Int,
        val markerChar: Char,
        val markerLength: Int
    )

    /**
     * Normalizes raw Markdown input for rendering.
     *
     * @param markdown Raw Markdown text (may be partial during streaming).
     * @param isStreaming Whether the Markdown content is currently streaming incrementally.
     */
    fun normalize(markdown: String, isStreaming: Boolean = false): String {
        if (markdown.isBlank()) return ""

        val normalized = markdown
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trimStart('\n')

        if (!isStreaming) {
            return normalized.trimEnd('\n')
        }

        val unclosedFence = findUnclosedFence(normalized)
        if (unclosedFence == null) {
            return normalized.trimEnd('\n')
        }

        val closingLine = buildString {
            append(unclosedFence.quotePrefix)
            repeat(unclosedFence.indentSpaces) {
                append(' ')
            }
            repeat(unclosedFence.markerLength) {
                append(unclosedFence.markerChar)
            }
        }
        return if (normalized.endsWith('\n')) {
            "$normalized$closingLine"
        } else {
            "$normalized\n$closingLine"
        }
    }

    private fun findUnclosedFence(text: String): OpenFence? {
        var openFence: OpenFence? = null
        var inListContext = false
        var sawBlankLineInList = false
        val lines = text.split('\n')
        for (line in lines) {
            val (quotePrefix, strippedLine) = splitBlockQuotePrefix(line)
            val currentFence = openFence
            if (currentFence == null) {
                if (strippedLine.isBlank()) {
                    if (inListContext) {
                        sawBlankLineInList = true
                    }
                    continue
                }
                if (isListMarkerLine(strippedLine)) {
                    inListContext = true
                    sawBlankLineInList = false
                } else if (sawBlankLineInList && strippedLine.takeWhile { it == ' ' }.isEmpty()) {
                    inListContext = false
                    sawBlankLineInList = false
                }
                openFence = parseOpeningFence(
                    quotePrefix = quotePrefix,
                    line = strippedLine,
                    allowListIndent = inListContext
                )
            } else if (isClosingFence(strippedLine, currentFence)) {
                openFence = null
            }
        }
        return openFence
    }

    private fun isListMarkerLine(line: String): Boolean {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        if (leadingSpaces > 11 || leadingSpaces >= line.length) return false
        val rest = line.substring(leadingSpaces)
        if (rest.length >= 2 && (rest[0] == '-' || rest[0] == '*' || rest[0] == '+') &&
            (rest[1] == ' ' || rest[1] == '\t')
        ) {
            return true
        }
        val digits = rest.takeWhile { it.isDigit() }.length
        if (digits in 1..9 && digits + 1 < rest.length) {
            val delimiter = rest[digits]
            val after = rest[digits + 1]
            if ((delimiter == '.' || delimiter == ')') && (after == ' ' || after == '\t')) {
                return true
            }
        }
        return false
    }

    private fun splitBlockQuotePrefix(line: String): Pair<String, String> {
        var idx = 0
        val length = line.length
        var lastQuoteEnd = 0
        while (idx < length) {
            var spaces = 0
            while (idx < length && line[idx] == ' ' && spaces < 3) {
                idx++
                spaces++
            }
            if (idx < length && line[idx] == '>') {
                idx++
                if (idx < length && line[idx] == ' ') {
                    idx++
                }
                lastQuoteEnd = idx
            } else {
                break
            }
        }
        return if (lastQuoteEnd == 0) {
            "" to line
        } else {
            line.substring(0, lastQuoteEnd) to line.substring(lastQuoteEnd)
        }
    }

    private fun parseOpeningFence(
        quotePrefix: String,
        line: String,
        allowListIndent: Boolean
    ): OpenFence? {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        val maxOpeningSpaces = if (allowListIndent) 11 else 3
        if (leadingSpaces > maxOpeningSpaces) return null

        val rest = line.substring(leadingSpaces)
        if (rest.length < 3) return null

        val firstChar = rest[0]
        if (firstChar != '`' && firstChar != '~') return null

        val markerLength = rest.takeWhile { it == firstChar }.length
        if (markerLength < 3) return null

        val infoString = rest.substring(markerLength)
        // Per CommonMark §4.5, backtick code fence info strings cannot contain backticks
        // (e.g. ```inline``` on one line is an inline code span, not a code fence).
        if (firstChar == '`' && infoString.contains('`')) {
            return null
        }

        return OpenFence(
            quotePrefix = quotePrefix,
            indentSpaces = leadingSpaces,
            markerChar = firstChar,
            markerLength = markerLength
        )
    }

    private fun isClosingFence(line: String, openFence: OpenFence): Boolean {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        // Per CommonMark §4.5, a closing code fence may be indented by at most 3 spaces
        // relative to the enclosing block's content offset; 4+ extra spaces are code content.
        if (leadingSpaces > openFence.indentSpaces + 3) return false

        val rest = line.substring(leadingSpaces)
        val markerLength = rest.takeWhile { it == openFence.markerChar }.length
        if (markerLength < openFence.markerLength) return false

        val trailing = rest.substring(markerLength)
        return trailing.all { it == ' ' || it == '\t' }
    }
}
