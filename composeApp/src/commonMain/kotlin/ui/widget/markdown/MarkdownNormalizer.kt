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
        val lines = text.split('\n')
        for (line in lines) {
            val (quotePrefix, strippedLine) = splitBlockQuotePrefix(line)
            val currentFence = openFence
            if (currentFence == null) {
                openFence = parseOpeningFence(quotePrefix, strippedLine)
            } else if (isClosingFence(strippedLine, currentFence)) {
                openFence = null
            }
        }
        return openFence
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

    private fun parseOpeningFence(quotePrefix: String, line: String): OpenFence? {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        // Allow up to 3 spaces at top-level, or indented fences inside lists (up to 11 spaces)
        if (leadingSpaces > 11) return null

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
            markerChar = firstChar,
            markerLength = markerLength
        )
    }

    private fun isClosingFence(line: String, openFence: OpenFence): Boolean {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        if (leadingSpaces > 11) return false

        val rest = line.substring(leadingSpaces)
        val markerLength = rest.takeWhile { it == openFence.markerChar }.length
        if (markerLength < openFence.markerLength) return false

        val trailing = rest.substring(markerLength)
        return trailing.all { it == ' ' || it == '\t' }
    }
}
