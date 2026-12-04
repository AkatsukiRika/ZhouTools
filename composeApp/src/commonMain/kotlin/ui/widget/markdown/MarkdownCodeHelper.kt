package ui.widget.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.CodeHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode

/**
 * Extracted representation of a Markdown code block.
 */
data class ExtractedCodeBlock(
    val code: String,
    val language: String?
)

/**
 * Pure-Kotlin helper for extracting code blocks from Markdown AST nodes,
 * resolving syntax highlighter languages, and safely building highlighted text spans.
 */
object MarkdownCodeHelper {

    private const val DEFAULT_CODE_LABEL = "code"
    private const val INDENTED_CODE_BLOCK_COLUMNS = 4

    /**
     * Extracts code content and normalized language identifier from a `CODE_FENCE` AST node.
     *
     * Handles both closed and unclosed (streaming) fenced code blocks without dropping
     * trailing lines or introducing leading blank lines, while preserving intentional
     * first-line indentation.
     */
    fun extractFencedCode(content: String, node: ASTNode): ExtractedCodeBlock {
        val rawInfo = node.findChildOfType(MarkdownTokenTypes.FENCE_LANG)
            ?.getTextInNode(content)
            ?.toString()
        val language = normalizeLanguageTag(rawInfo)

        val children = node.children
        val firstEolIndex = children.indexOfFirst { it.type == MarkdownTokenTypes.EOL }
        if (firstEolIndex < 0) {
            return ExtractedCodeBlock(code = "", language = language)
        }

        val fenceEndIndex = children.indexOfLast { it.type == MarkdownTokenTypes.CODE_FENCE_END }
        val bodyEndExclusive = if (fenceEndIndex >= 0) {
            var idx = fenceEndIndex
            if (idx - 1 > firstEolIndex && children[idx - 1].type == MarkdownTokenTypes.WHITE_SPACE) {
                idx--
            }
            if (idx - 1 > firstEolIndex && children[idx - 1].type == MarkdownTokenTypes.EOL) {
                idx--
            }
            idx
        } else {
            children.size
        }

        if (firstEolIndex + 1 >= bodyEndExclusive) {
            return ExtractedCodeBlock(code = "", language = language)
        }

        val code = buildString {
            for (i in (firstEolIndex + 1) until bodyEndExclusive) {
                val child = children[i]
                when (child.type) {
                    MarkdownTokenTypes.CODE_FENCE_CONTENT,
                    MarkdownTokenTypes.EOL -> {
                        append(child.getTextInNode(content))
                    }
                }
            }
        }

        return ExtractedCodeBlock(code = code, language = language)
    }

    /**
     * Extracts code content from an indented `CODE_BLOCK` AST node, stripping up to 4 columns
     * of CommonMark structural indentation per line while preserving inner indentation.
     */
    fun extractIndentedCode(content: String, node: ASTNode): ExtractedCodeBlock {
        val children = node.children
        if (children.isEmpty()) {
            return ExtractedCodeBlock(code = "", language = null)
        }

        val code = buildString {
            for (child in children) {
                when (child.type) {
                    MarkdownTokenTypes.CODE_LINE -> {
                        append(stripIndentedBlockPrefix(child.getTextInNode(content).toString()))
                    }

                    MarkdownTokenTypes.EOL -> {
                        append(child.getTextInNode(content))
                    }
                }
            }
        }.trimEnd('\n')

        return ExtractedCodeBlock(code = code, language = null)
    }

    internal fun stripIndentedBlockPrefix(line: String): String {
        var idx = 0
        var columnsRemoved = 0
        while (idx < line.length && columnsRemoved < INDENTED_CODE_BLOCK_COLUMNS) {
            when (line[idx]) {
                ' ' -> {
                    columnsRemoved++
                    idx++
                }

                '\t' -> {
                    columnsRemoved = INDENTED_CODE_BLOCK_COLUMNS
                    idx++
                }

                else -> break
            }
        }
        return line.substring(idx)
    }

    /**
     * Extracts the primary language identifier from a fence info string
     * (e.g. `"kotlin title=\"Main.kt\""` -> `"kotlin"`).
     */
    fun normalizeLanguageTag(rawInfo: String?): String? {
        if (rawInfo == null) return null
        val token = rawInfo
            .trim()
            .split(' ', '\t')
            .firstOrNull()
            ?.trim()
            ?.lowercase()
            .orEmpty()
        return token.ifEmpty { null }
    }

    /**
     * Formats a clean header label for displaying on a code block top bar.
     */
    fun displayLanguageLabel(language: String?): String {
        return normalizeLanguageTag(language) ?: DEFAULT_CODE_LABEL
    }

    /**
     * Maps common Markdown / LLM language tags and aliases to [SyntaxLanguage].
     */
    fun resolveSyntaxLanguage(language: String?): SyntaxLanguage? {
        val normalized = normalizeLanguageTag(language) ?: return null
        return when (normalized) {
            "kt", "kts", "kotlin" -> SyntaxLanguage.KOTLIN
            "java" -> SyntaxLanguage.JAVA
            "py", "python", "python3" -> SyntaxLanguage.PYTHON
            "js", "jsx", "mjs", "cjs", "javascript" -> SyntaxLanguage.JAVASCRIPT
            "ts", "tsx", "typescript" -> SyntaxLanguage.TYPESCRIPT
            "sh", "bash", "zsh", "shell", "console" -> SyntaxLanguage.SHELL
            "swift" -> SyntaxLanguage.SWIFT
            "c", "h" -> SyntaxLanguage.C
            "cpp", "c++", "cc", "cxx", "hpp", "hxx" -> SyntaxLanguage.CPP
            "cs", "c#", "csharp" -> SyntaxLanguage.CSHARP
            "go", "golang" -> SyntaxLanguage.GO
            "rs", "rust" -> SyntaxLanguage.RUST
            "rb", "ruby" -> SyntaxLanguage.RUBY
            "dart" -> SyntaxLanguage.DART
            "php" -> SyntaxLanguage.PHP
            "pl", "perl" -> SyntaxLanguage.PERL
            "coffee", "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
            else -> SyntaxLanguage.getByName(normalized)
        }
    }

    /**
     * Builds an [AnnotatedString] with syntax highlight spans safely clamped to `[0, code.length]`.
     */
    fun applySyntaxHighlights(
        code: String,
        highlights: List<CodeHighlight>
    ): AnnotatedString {
        if (code.isEmpty() || highlights.isEmpty()) {
            return AnnotatedString(code)
        }
        val length = code.length
        return buildAnnotatedString {
            append(code)
            for (highlight in highlights) {
                val start = highlight.location.start.coerceIn(0, length)
                val end = highlight.location.end.coerceIn(start, length)
                if (start < end) {
                    val spanStyle = when (highlight) {
                        is ColorHighlight -> SpanStyle(color = Color(highlight.rgb).copy(alpha = 1f))
                        is BoldHighlight -> SpanStyle(fontWeight = FontWeight.Bold)
                    }
                    addStyle(style = spanStyle, start = start, end = end)
                }
            }
        }
    }

    /**
     * Extends a previously highlighted [AnnotatedString] onto [newCode] synchronously during
     * incremental streaming so newly arrived characters appear immediately without unstyled flashes.
     */
    fun extendHighlightedCode(
        previous: AnnotatedString,
        newCode: String
    ): AnnotatedString {
        if (previous.text == newCode) {
            return previous
        }
        if (newCode.isEmpty() || previous.text.isEmpty() || !newCode.startsWith(previous.text)) {
            return AnnotatedString(newCode)
        }
        if (previous.spanStyles.isEmpty()) {
            return AnnotatedString(newCode)
        }
        val prefixLength = previous.text.length
        return buildAnnotatedString {
            append(newCode)
            for (span in previous.spanStyles) {
                val start = span.start.coerceIn(0, prefixLength)
                val end = span.end.coerceIn(start, prefixLength)
                if (start < end) {
                    addStyle(span.item, start, end)
                }
            }
        }
    }
}
