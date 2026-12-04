package ui.widget.markdown

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.Markdown
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.MarkdownSuccess
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownDivider
import com.mikepenz.markdown.compose.elements.MarkdownHeader
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans
import com.mikepenz.markdown.model.DefaultMarkdownColors
import com.mikepenz.markdown.model.DefaultMarkdownTypography
import com.mikepenz.markdown.model.MarkdownColors
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownExtendedSpans
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.rememberMarkdownState
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor

private const val IMMEDIATE_PARSE_CHAR_LIMIT = 32_768

/**
 * Business-agnostic, standalone Markdown renderer built on Compose Multiplatform.
 *
 * Supports CommonMark & GitHub Flavored Markdown (headings, bold/italic/strikethrough,
 * inline code, syntax-highlighted fenced/indented code blocks with copy support,
 * ordered/unordered/nested lists, task checkboxes, blockquotes, GFM tables,
 * horizontal rules, and safe external links), as well as flicker-free incremental streaming.
 */
@Composable
fun MarkdownRenderer(
    markdown: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
    style: MarkdownStyle = MarkdownStyle.Default,
    onCopyCode: ((String) -> Unit)? = null,
    onLinkClick: ((String) -> Unit)? = null
) {
    if (markdown.isBlank()) {
        return
    }

    val normalizedContent = remember(markdown, isStreaming) {
        MarkdownNormalizer.normalize(markdown = markdown, isStreaming = isStreaming)
    }
    if (normalizedContent.isEmpty()) {
        return
    }

    val flavour = remember { GFMFlavourDescriptor() }
    val parseImmediately = normalizedContent.length <= IMMEDIATE_PARSE_CHAR_LIMIT
    val markdownState = rememberMarkdownState(
        content = normalizedContent,
        flavour = flavour,
        immediate = parseImmediately
    )
    val currentState by markdownState.state.collectAsState()

    var retainedSuccessState by remember { mutableStateOf<State.Success?>(null) }
    if (currentState is State.Success) {
        retainedSuccessState = currentState as State.Success
    }

    val colors = rememberMarkdownColors(style)
    val typography = rememberMarkdownTypography(style)
    val padding = markdownPadding(
        block = style.blockSpacing,
        list = 3.dp,
        listItemTop = 2.dp,
        listItemBottom = 2.dp,
        listIndent = 12.dp,
        codeBlock = PaddingValues(12.dp),
        blockQuote = PaddingValues(start = 14.dp, top = 6.dp, end = 10.dp, bottom = 6.dp),
        blockQuoteText = PaddingValues(vertical = 2.dp)
    )
    val dimens = markdownDimens(
        dividerThickness = 1.dp,
        codeBackgroundCornerSize = style.cornerRadius,
        blockQuoteThickness = 3.dp,
        tableCellWidth = 140.dp,
        tableCellPadding = 10.dp,
        tableCornerSize = style.cornerRadius
    )
    val extendedSpans = markdownExtendedSpans {
        remember {
            ExtendedSpans(
                SafeRoundedCornerSpanPainter(
                    cornerRadius = 5.sp,
                    padding = SafeRoundedCornerSpanPainter.TextPaddingValues(
                        horizontal = 0.5.sp,
                        vertical = 0.5.sp
                    ),
                    topMargin = 1.5.sp,
                    bottomMargin = 1.5.sp
                )
            )
        }
    }
    val animations = markdownAnimations(
        animateTextSize = { this }
    )
    val inlineCodeSpanStyle = remember(typography, style) {
        typography.inlineCode.copy(background = style.inlineCodeBackgroundColor).toSpanStyle()
    }
    val inlineCodePaddingSpanStyle = remember(style) {
        SpanStyle(
            fontFamily = FontFamily.Default,
            fontSize = style.inlineCodeFontSize
        )
    }
    val annotator = remember(typography, style, inlineCodeSpanStyle, inlineCodePaddingSpanStyle) {
        markdownAnnotator(
            annotate = { content, child ->
                when (child.type) {
                    MarkdownElementTypes.IMAGE -> {
                        val imageRef = MarkdownLinkHelper.extractImageReference(content, child)
                        val destination = imageRef.sanitizedDestination
                        if (destination != null) {
                            withLink(LinkAnnotation.Url(destination, typography.textLink)) {
                                append(imageRef.label)
                            }
                        } else {
                            withStyle(SpanStyle(color = style.secondaryTextColor)) {
                                append(imageRef.label)
                            }
                        }
                        true
                    }

                    MarkdownElementTypes.CODE_SPAN -> {
                        val codeText = MarkdownInlineCodeHelper.extractInlineCodeText(content, child)
                        if (codeText.isNotEmpty()) {
                            if (MarkdownInlineCodeHelper.shouldInsertLeadingBreakOpportunity(content, child.startOffset)) {
                                append(MarkdownInlineCodeHelper.ZERO_WIDTH_SPACE)
                            }
                            withStyle(inlineCodeSpanStyle) {
                                withStyle(inlineCodePaddingSpanStyle) {
                                    append(MarkdownInlineCodeHelper.NO_BREAK_SPACE)
                                }
                                append(codeText)
                                withStyle(inlineCodePaddingSpanStyle) {
                                    append(MarkdownInlineCodeHelper.NO_BREAK_SPACE)
                                }
                            }
                            if (MarkdownInlineCodeHelper.shouldInsertTrailingBreakOpportunity(content, child.endOffset)) {
                                append(MarkdownInlineCodeHelper.ZERO_WIDTH_SPACE)
                            }
                        }
                        true
                    }

                    else -> false
                }
            }
        )
    }
    val components = rememberCustomMarkdownComponents(
        style = style,
        typography = typography,
        onCopyCode = onCopyCode
    )

    val parentUriHandler = LocalUriHandler.current
    val safeUriHandler = remember(parentUriHandler, onLinkClick) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val sanitized = MarkdownLinkHelper.sanitizeExternalUri(uri) ?: return
                if (onLinkClick != null) {
                    onLinkClick(sanitized)
                } else {
                    runCatching { parentUriHandler.openUri(sanitized) }
                }
            }
        }
    }

    CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
        Markdown(
            state = currentState,
            colors = colors,
            typography = typography,
            modifier = modifier.fillMaxWidth(),
            padding = padding,
            dimens = dimens,
            annotator = annotator,
            extendedSpans = extendedSpans,
            components = components,
            animations = animations,
            loading = { mod ->
                val fallbackSuccess = retainedSuccessState?.takeIf { prev ->
                    isStreaming || normalizedContent.startsWith(prev.content.take(64))
                }
                if (fallbackSuccess != null) {
                    MarkdownSuccess(state = fallbackSuccess, components = components, modifier = mod)
                } else {
                    Box(mod)
                }
            },
            error = { mod ->
                BasicText(
                    text = markdown,
                    modifier = mod,
                    style = typography.text
                )
            }
        )
    }
}

@Composable
private fun rememberMarkdownColors(style: MarkdownStyle): MarkdownColors {
    return remember(style) {
        DefaultMarkdownColors(
            text = style.textColor,
            codeBackground = style.codeBackgroundColor,
            inlineCodeBackground = style.inlineCodeBackgroundColor,
            dividerColor = style.dividerColor,
            tableBackground = style.tableBackgroundColor
        )
    }
}

@Composable
private fun rememberMarkdownTypography(style: MarkdownStyle): MarkdownTypography {
    return remember(style) {
        val baseBody = TextStyle(
            color = style.textColor,
            fontSize = style.bodyFontSize,
            lineHeight = style.bodyLineHeight
        )
        val linkSpan = SpanStyle(
            color = style.linkColor,
            fontWeight = FontWeight.Medium,
            textDecoration = TextDecoration.Underline
        )
        DefaultMarkdownTypography(
            h1 = TextStyle(
                color = style.textColor,
                fontSize = style.h1FontSize,
                lineHeight = style.h1LineHeight,
                fontWeight = FontWeight.Bold
            ),
            h2 = TextStyle(
                color = style.textColor,
                fontSize = style.h2FontSize,
                lineHeight = style.h2LineHeight,
                fontWeight = FontWeight.Bold
            ),
            h3 = TextStyle(
                color = style.textColor,
                fontSize = style.h3FontSize,
                lineHeight = style.h3LineHeight,
                fontWeight = FontWeight.Bold
            ),
            h4 = TextStyle(
                color = style.textColor,
                fontSize = style.h4FontSize,
                lineHeight = style.h4LineHeight,
                fontWeight = FontWeight.SemiBold
            ),
            h5 = TextStyle(
                color = style.textColor,
                fontSize = style.h5FontSize,
                lineHeight = style.h5LineHeight,
                fontWeight = FontWeight.SemiBold
            ),
            h6 = TextStyle(
                color = style.secondaryTextColor,
                fontSize = style.h6FontSize,
                lineHeight = style.h6LineHeight,
                fontWeight = FontWeight.SemiBold
            ),
            text = baseBody,
            code = TextStyle(
                color = style.codeTextColor,
                fontSize = style.codeFontSize,
                lineHeight = style.codeLineHeight,
                fontFamily = FontFamily.Monospace
            ),
            inlineCode = baseBody.copy(
                color = style.inlineCodeTextColor,
                fontSize = style.inlineCodeFontSize,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            ),
            quote = baseBody.copy(
                color = style.secondaryTextColor,
                fontStyle = FontStyle.Normal
            ),
            paragraph = baseBody,
            ordered = baseBody,
            bullet = baseBody,
            list = baseBody,
            textLink = TextLinkStyles(
                style = linkSpan,
                pressedStyle = linkSpan.copy(background = style.accentColor.copy(alpha = 0.14f))
            ),
            table = TextStyle(
                color = style.textColor,
                fontSize = style.tableFontSize,
                lineHeight = style.tableLineHeight
            )
        )
    }
}

@Composable
private fun rememberCustomMarkdownComponents(
    style: MarkdownStyle,
    typography: MarkdownTypography,
    onCopyCode: ((String) -> Unit)?
): MarkdownComponents {
    return remember(style, typography, onCopyCode) {
        markdownComponents(
            heading1 = {
                Box(Modifier.padding(top = 6.dp, bottom = 2.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h1)
                }
            },
            heading2 = {
                Box(Modifier.padding(top = 5.dp, bottom = 2.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h2)
                }
            },
            heading3 = {
                Box(Modifier.padding(top = 4.dp, bottom = 1.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h3)
                }
            },
            heading4 = {
                Box(Modifier.padding(top = 3.dp, bottom = 1.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h4)
                }
            },
            heading5 = {
                Box(Modifier.padding(top = 2.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h5)
                }
            },
            heading6 = {
                Box(Modifier.padding(top = 2.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h6)
                }
            },
            setextHeading1 = {
                Box(Modifier.padding(top = 6.dp, bottom = 2.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h1, MarkdownTokenTypes.SETEXT_CONTENT)
                }
            },
            setextHeading2 = {
                Box(Modifier.padding(top = 5.dp, bottom = 2.dp)) {
                    MarkdownHeader(it.content, it.node, it.typography.h2, MarkdownTokenTypes.SETEXT_CONTENT)
                }
            },
            codeFence = { model ->
                val extracted = remember(model.content, model.node) {
                    MarkdownCodeHelper.extractFencedCode(model.content, model.node)
                }
                MarkdownCodeBlockCard(
                    code = extracted.code,
                    language = extracted.language,
                    style = style,
                    onCopyCode = onCopyCode
                )
            },
            codeBlock = { model ->
                val extracted = remember(model.content, model.node) {
                    MarkdownCodeHelper.extractIndentedCode(model.content, model.node)
                }
                MarkdownCodeBlockCard(
                    code = extracted.code,
                    language = extracted.language,
                    style = style,
                    onCopyCode = onCopyCode
                )
            },
            blockQuote = { model ->
                StyledMarkdownBlockQuote(
                    content = model.content,
                    node = model.node,
                    style = style
                )
            },
            table = { model ->
                StyledMarkdownTable(
                    content = model.content,
                    node = model.node,
                    tableTextStyle = model.typography.table,
                    style = style
                )
            },
            checkbox = { model ->
                StyledMarkdownCheckbox(
                    content = model.content,
                    node = model.node,
                    style = style
                )
            },
            image = { model ->
                StyledMarkdownImageFallback(
                    content = model.content,
                    node = model.node,
                    typography = typography,
                    style = style
                )
            },
            horizontalRule = {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    MarkdownDivider(
                        color = style.dividerColor,
                        thickness = 1.dp
                    )
                }
            }
        )
    }
}

@Composable
private fun StyledMarkdownBlockQuote(
    content: String,
    node: ASTNode,
    style: MarkdownStyle
) {
    val components = LocalMarkdownComponents.current
    val lineHeightDp = with(LocalDensity.current) { style.bodyFontSize.toDp() * 0.55f }
    val shape = RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .background(style.quoteBackgroundColor)
            .drawBehind {
                val stripeWidth = 3.dp.toPx()
                drawLine(
                    color = style.quoteStripeColor,
                    strokeWidth = stripeWidth,
                    start = Offset(stripeWidth / 2f, 0f),
                    end = Offset(stripeWidth / 2f, size.height)
                )
            }
            .padding(start = 12.dp, top = 6.dp, end = 10.dp, bottom = 6.dp)
    ) {
        node.children.forEach { child ->
            when (child.type) {
                MarkdownElementTypes.BLOCK_QUOTE -> {
                    StyledMarkdownBlockQuote(
                        content = content,
                        node = child,
                        style = style
                    )
                }

                MarkdownTokenTypes.EOL -> {
                    Spacer(Modifier.height(lineHeightDp))
                }

                else -> {
                    MarkdownElement(
                        node = child,
                        components = components,
                        content = content,
                        includeSpacer = false
                    )
                }
            }
        }
    }
}

@Composable
private fun StyledMarkdownTable(
    content: String,
    node: ASTNode,
    tableTextStyle: TextStyle,
    style: MarkdownStyle
) {
    val shape = RoundedCornerShape(style.cornerRadius)
    val firstRowNode = remember(node) {
        node.children.firstOrNull { it.type == GFMElementTypes.ROW }
    }
    Box(
        modifier = Modifier
            .padding(vertical = 6.dp)
            .clip(shape)
            .border(width = 1.dp, color = style.dividerColor, shape = shape)
    ) {
        MarkdownTable(
            content = content,
            node = node,
            style = tableTextStyle,
            headerBlock = { tableContent, headerNode, tableWidth, textStyle ->
                Box(modifier = Modifier.background(style.tableHeaderBackgroundColor)) {
                    MarkdownTableHeader(
                        content = tableContent,
                        header = headerNode,
                        tableWidth = tableWidth,
                        style = textStyle,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            rowBlock = { tableContent, rowNode, tableWidth, textStyle ->
                Column {
                    if (rowNode !== firstRowNode) {
                        MarkdownDivider(color = style.dividerColor.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                    MarkdownTableRow(
                        content = tableContent,
                        header = rowNode,
                        tableWidth = tableWidth,
                        style = textStyle,
                        maxLines = Int.MAX_VALUE,
                        overflow = TextOverflow.Clip
                    )
                }
            }
        )
    }
}

@Composable
private fun StyledMarkdownCheckbox(
    content: String,
    node: ASTNode,
    style: MarkdownStyle
) {
    val checked = node.getTextInNode(content).contains("[x]", ignoreCase = true)
    Box(
        modifier = Modifier
            .padding(top = 3.dp, end = 6.dp)
            .size(16.dp)
    ) {
        Canvas(modifier = Modifier.size(16.dp)) {
            val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            if (checked) {
                drawRoundRect(
                    color = style.accentColor,
                    cornerRadius = corner
                )
                val checkPath = Path().apply {
                    moveTo(size.width * 0.22f, size.height * 0.52f)
                    lineTo(size.width * 0.44f, size.height * 0.74f)
                    lineTo(size.width * 0.80f, size.height * 0.28f)
                }
                drawPath(
                    path = checkPath,
                    color = Color.White,
                    style = Stroke(
                        width = 1.8.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            } else {
                drawRoundRect(
                    color = style.secondaryTextColor.copy(alpha = 0.55f),
                    cornerRadius = corner,
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
        }
    }
}

@Composable
private fun StyledMarkdownImageFallback(
    content: String,
    node: ASTNode,
    typography: MarkdownTypography,
    style: MarkdownStyle
) {
    val imageRef = remember(content, node) {
        MarkdownLinkHelper.extractImageReference(content, node)
    }
    val annotated = remember(imageRef, typography, style) {
        buildAnnotatedString {
            val destination = imageRef.sanitizedDestination
            if (destination != null) {
                withLink(LinkAnnotation.Url(destination, typography.textLink)) {
                    append(imageRef.label)
                }
            } else {
                withStyle(SpanStyle(color = style.secondaryTextColor)) {
                    append(imageRef.label)
                }
            }
        }
    }
    BasicText(
        text = annotated,
        style = typography.text,
        modifier = Modifier.padding(vertical = 2.dp)
    )
}
