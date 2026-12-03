package ui.widget.markdown

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode

/**
 * Extracted metadata from a Markdown `![alt](destination)` image node.
 */
data class MarkdownImageReference(
    val label: String,
    val sanitizedDestination: String?
)

/**
 * Pure-Kotlin URI sanitizer and link/image AST helper for Markdown rendering.
 *
 * Ensures only safe, externally openable schemes are forwarded to platform URI handlers,
 * preventing crashes or unsafe scheme execution when LLM responses include relative paths,
 * anchors, or pseudo-URIs.
 */
object MarkdownLinkHelper {

    private const val DEFAULT_IMAGE_LABEL = "Image"

    private val allowedSchemePrefixes = listOf(
        "https://",
        "http://",
        "mailto:",
        "tel:"
    )

    fun sanitizeExternalUri(rawUri: String): String? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return null
        }

        val lower = trimmed.lowercase()
        if (allowedSchemePrefixes.any { lower.startsWith(it) }) {
            return trimmed
        }

        if (lower.startsWith("www.") && trimmed.length > 4 && !trimmed.contains(' ')) {
            return "https://$trimmed"
        }

        return null
    }

    /**
     * Extracts human-readable alt text and optional sanitized external URL from an `IMAGE` AST node.
     */
    fun extractImageReference(content: String, imageNode: ASTNode): MarkdownImageReference {
        val linkTextNode = findDescendant(imageNode, MarkdownElementTypes.LINK_TEXT)
        val rawAlt = linkTextNode
            ?.getTextInNode(content)
            ?.toString()
            ?.removePrefix("[")
            ?.removeSuffix("]")
            ?.trim()
            .orEmpty()
        val label = if (rawAlt.isNotEmpty()) "[Image: $rawAlt]" else "[$DEFAULT_IMAGE_LABEL]"

        val destinationNode = findDescendant(imageNode, MarkdownElementTypes.LINK_DESTINATION)
        val rawDestination = destinationNode
            ?.getTextInNode(content)
            ?.toString()
            ?.trim()
            ?.removeSurrounding("<", ">")
            .orEmpty()

        return MarkdownImageReference(
            label = label,
            sanitizedDestination = sanitizeExternalUri(rawDestination)
        )
    }

    private fun findDescendant(node: ASTNode, targetType: org.intellij.markdown.IElementType): ASTNode? {
        if (node.type == targetType) return node
        for (child in node.children) {
            findDescendant(child, targetType)?.let { return it }
        }
        return null
    }
}
