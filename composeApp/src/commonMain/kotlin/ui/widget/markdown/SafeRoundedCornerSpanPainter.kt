package ui.widget.markdown

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpanPainter
import com.mikepenz.markdown.compose.extendedspans.SpanDrawInstructions

/**
 * Drop-in replacement for `RoundedCornerSpanPainter` that fixes empty rounded boxes
 * appearing at line ends or line starts during line wrapping.
 */
internal class SafeRoundedCornerSpanPainter(
    private val cornerRadius: TextUnit = 5.sp,
    private val stroke: StrokeSpec? = null,
    private val padding: TextPaddingValues = TextPaddingValues(horizontal = 0.5.sp, vertical = 1.sp),
    private val topMargin: TextUnit = 1.sp,
    private val bottomMargin: TextUnit = 1.sp
) : ExtendedSpanPainter() {

    private data class PreparedSpan(
        val backgroundColor: Color,
        val boxes: List<Rect>
    )

    data class StrokeSpec(
        val color: (background: Color) -> Color,
        val width: TextUnit = 1.sp
    )

    data class TextPaddingValues(
        val horizontal: TextUnit = 0.sp,
        val vertical: TextUnit = 0.sp
    )

    private val path = Path()

    override fun decorate(
        span: SpanStyle,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder
    ): SpanStyle {
        return if (span.background.isUnspecified) {
            span
        } else {
            builder.addStringAnnotation(
                tag = TAG,
                annotation = span.background.value.toString(),
                start = start,
                end = end
            )
            span.copy(background = Color.Unspecified)
        }
    }

    override fun decorate(
        linkAnnotation: LinkAnnotation,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder
    ): LinkAnnotation {
        val styles = linkAnnotation.styles
        val defaultStyle = styles?.style
        if (defaultStyle == null || defaultStyle.background.isUnspecified) {
            return linkAnnotation
        }
        builder.addStringAnnotation(
            tag = TAG,
            annotation = defaultStyle.background.value.toString(),
            start = start,
            end = end
        )
        val updatedStyles = TextLinkStyles(
            style = defaultStyle.copy(background = Color.Unspecified),
            focusedStyle = styles.focusedStyle,
            hoveredStyle = styles.hoveredStyle,
            pressedStyle = styles.pressedStyle
        )
        return when (linkAnnotation) {
            is LinkAnnotation.Url -> LinkAnnotation.Url(
                url = linkAnnotation.url,
                styles = updatedStyles,
                linkInteractionListener = linkAnnotation.linkInteractionListener
            )

            is LinkAnnotation.Clickable -> LinkAnnotation.Clickable(
                tag = linkAnnotation.tag,
                styles = updatedStyles,
                linkInteractionListener = linkAnnotation.linkInteractionListener
            )

            else -> linkAnnotation
        }
    }

    override fun drawInstructionsFor(layoutResult: TextLayoutResult, color: Color?): SpanDrawInstructions {
        val text = layoutResult.layoutInput.text
        val annotations = text.getStringAnnotations(TAG, start = 0, end = text.length)
        if (annotations.isEmpty()) {
            return SpanDrawInstructions { }
        }

        val preparedSpans = ArrayList<PreparedSpan>(annotations.size)
        annotations.fastForEach { annotation ->
            val rawValue = annotation.item.toULongOrNull() ?: return@fastForEach
            val backgroundColor = Color(rawValue)
            val segments = MarkdownInlineCodeHelper.computeLineSpanSegments(
                text = text,
                spanStart = annotation.start,
                spanEnd = annotation.end,
                lineForOffset = layoutResult::getLineForOffset,
                lineStartForLine = layoutResult::getLineStart,
                lineVisibleEndForLine = { line ->
                    layoutResult.getLineEnd(line, visibleEnd = true)
                }
            )
            if (segments.isEmpty()) return@fastForEach

            val boxes = ArrayList<Rect>(segments.size)
            segments.fastForEach { segment ->
                var minLeft = Float.POSITIVE_INFINITY
                var maxRight = Float.NEGATIVE_INFINITY
                for (offset in segment.startOffset until segment.endOffset) {
                    val charBox = layoutResult.getBoundingBox(offset)
                    if (charBox.width > 0f) {
                        if (charBox.left < minLeft) minLeft = charBox.left
                        if (charBox.right > maxRight) maxRight = charBox.right
                    }
                }
                if (minLeft.isFinite() && maxRight.isFinite() && maxRight > minLeft) {
                    boxes.add(
                        Rect(
                            left = minLeft,
                            top = layoutResult.getLineTop(segment.lineIndex),
                            right = maxRight,
                            bottom = layoutResult.getLineBottom(segment.lineIndex)
                        )
                    )
                }
            }
            if (boxes.isNotEmpty()) {
                preparedSpans.add(PreparedSpan(backgroundColor = backgroundColor, boxes = boxes))
            }
        }

        return SpanDrawInstructions {
            val radius = CornerRadius(cornerRadius.toPx())
            val horizontalPad = padding.horizontal.toPx()
            val verticalPad = padding.vertical.toPx()
            val topInset = topMargin.toPx()
            val bottomInset = bottomMargin.toPx()

            preparedSpans.fastForEach { span ->
                val boxes = span.boxes
                boxes.fastForEachIndexed { index, box ->
                    val rectTop = box.top - verticalPad + topInset
                    val rectBottom = box.bottom + verticalPad - bottomInset
                    if (rectBottom <= rectTop) return@fastForEachIndexed

                    path.rewind()
                    path.addRoundRect(
                        RoundRect(
                            rect = Rect(
                                left = box.left - horizontalPad,
                                top = rectTop,
                                right = box.right + horizontalPad,
                                bottom = rectBottom
                            ),
                            topLeft = if (index == 0) radius else CornerRadius.Zero,
                            bottomLeft = if (index == 0) radius else CornerRadius.Zero,
                            topRight = if (index == boxes.lastIndex) radius else CornerRadius.Zero,
                            bottomRight = if (index == boxes.lastIndex) radius else CornerRadius.Zero
                        )
                    )
                    drawPath(
                        path = path,
                        color = span.backgroundColor,
                        style = Fill
                    )
                    if (stroke != null) {
                        drawPath(
                            path = path,
                            color = stroke.color(span.backgroundColor),
                            style = Stroke(width = stroke.width.toPx())
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "safe_rounded_corner_span"
    }
}
