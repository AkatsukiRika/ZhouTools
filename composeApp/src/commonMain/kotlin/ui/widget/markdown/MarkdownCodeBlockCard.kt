package ui.widget.markdown

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxTheme
import dev.snipme.highlights.model.SyntaxThemes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val COPY_FEEDBACK_DURATION_MS = 1500L
private val COPIED_INDICATOR_COLOR = Color(0xFF8DECB4)

/**
 * Standalone syntax-highlighted code block card with language badge and copy action.
 */
@Composable
internal fun MarkdownCodeBlockCard(
    code: String,
    language: String?,
    style: MarkdownStyle,
    onCopyCode: ((String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val syntaxTheme = remember(style.isDarkCodeBlock) {
        SyntaxThemes.default(darkMode = style.isDarkCodeBlock)
    }
    val highlightedCode = rememberHighlightedCode(
        code = code,
        language = language,
        syntaxTheme = syntaxTheme
    )

    val shape = RoundedCornerShape(style.cornerRadius)
    val dividerColor = if (style.isDarkCodeBlock) {
        Color.White.copy(alpha = 0.09f)
    } else {
        style.dividerColor
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(style.codeBackgroundColor)
    ) {
        MarkdownCodeBlockHeader(
            languageLabel = MarkdownCodeHelper.displayLanguageLabel(language),
            code = code,
            style = style,
            onCopyCode = onCopyCode
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(dividerColor)
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            BasicText(
                text = highlightedCode,
                style = TextStyle(
                    color = style.codeTextColor,
                    fontSize = style.codeFontSize,
                    lineHeight = style.codeLineHeight,
                    fontFamily = FontFamily.Monospace
                )
            )
        }
    }
}

@Composable
private fun MarkdownCodeBlockHeader(
    languageLabel: String,
    code: String,
    style: MarkdownStyle,
    onCopyCode: ((String) -> Unit)?
) {
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(COPY_FEEDBACK_DURATION_MS)
            copied = false
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(style.codeHeaderBackgroundColor)
            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicText(
            text = languageLabel,
            style = TextStyle(
                color = style.codeHeaderTextColor,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            )
        )

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = code.isNotEmpty()) {
                    if (onCopyCode != null) {
                        onCopyCode(code)
                    } else {
                        clipboardManager.setText(AnnotatedString(code))
                    }
                    copied = true
                }
                .padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val activeColor = if (copied) COPIED_INDICATOR_COLOR else style.codeHeaderTextColor
            if (copied) {
                CopiedCheckIcon(color = activeColor, modifier = Modifier.size(13.dp))
            } else {
                CopySheetsIcon(color = activeColor, modifier = Modifier.size(13.dp))
            }
            BasicText(
                text = if (copied) "Copied" else "Copy",
                style = TextStyle(
                    color = activeColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }
}

@Composable
private fun CopySheetsIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = 1.35.dp.toPx()
        val boxWidth = size.width * 0.62f
        val boxHeight = size.height * 0.62f
        val corner = CornerRadius(1.8.dp.toPx(), 1.8.dp.toPx())

        // Back sheet (top-left)
        drawRoundRect(
            color = color.copy(alpha = 0.72f),
            topLeft = Offset(size.width * 0.08f, size.height * 0.08f),
            size = Size(boxWidth, boxHeight),
            cornerRadius = corner,
            style = Stroke(width = strokeWidth)
        )

        // Front sheet (bottom-right)
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.30f, size.height * 0.30f),
            size = Size(boxWidth, boxHeight),
            cornerRadius = corner,
            style = Stroke(width = strokeWidth)
        )
    }
}

@Composable
private fun CopiedCheckIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.16f, size.height * 0.54f)
            lineTo(size.width * 0.42f, size.height * 0.78f)
            lineTo(size.width * 0.85f, size.height * 0.24f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = 1.6.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
private fun rememberHighlightedCode(
    code: String,
    language: String?,
    syntaxTheme: SyntaxTheme
): AnnotatedString {
    var highlightedState by remember(language, syntaxTheme) {
        mutableStateOf(AnnotatedString(code))
    }
    val displayText = remember(code, highlightedState) {
        MarkdownCodeHelper.extendHighlightedCode(highlightedState, code)
    }

    LaunchedEffect(code, language, syntaxTheme) {
        if (code.isEmpty()) {
            highlightedState = AnnotatedString("")
            return@LaunchedEffect
        }

        val syntaxLanguage = MarkdownCodeHelper.resolveSyntaxLanguage(language) ?: SyntaxLanguage.DEFAULT
        val computed = withContext(Dispatchers.Default) {
            runCatching {
                val highlights = Highlights.Builder(
                    code = code,
                    language = syntaxLanguage,
                    theme = syntaxTheme
                ).build().getHighlights()
                MarkdownCodeHelper.applySyntaxHighlights(code, highlights)
            }.getOrElse {
                AnnotatedString(code)
            }
        }
        highlightedState = computed
    }

    return displayText
}
