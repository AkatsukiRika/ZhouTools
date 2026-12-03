package ui.widget.markdown

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Standalone, business-agnostic visual configuration for [MarkdownRenderer].
 */
@Immutable
data class MarkdownStyle(
    val textColor: Color = Color(0xFF1A1A1A),
    val secondaryTextColor: Color = Color(0xFF555555),
    val accentColor: Color = Color(0xFFD685A9),
    val linkColor: Color = Color(0xFFB85A84),
    val inlineCodeTextColor: Color = Color(0xFF9E3B68),
    val inlineCodeBackgroundColor: Color = Color(0x16000000),
    val codeBackgroundColor: Color = Color(0xFF202124),
    val codeHeaderBackgroundColor: Color = Color(0xFF2B2D31),
    val codeTextColor: Color = Color(0xFFE8EAED),
    val codeHeaderTextColor: Color = Color(0xFFBDC1C6),
    val isDarkCodeBlock: Boolean = true,
    val quoteStripeColor: Color = Color(0xFFD685A9),
    val quoteBackgroundColor: Color = Color(0x0A000000),
    val tableBackgroundColor: Color = Color.White,
    val tableHeaderBackgroundColor: Color = Color(0xFFF7F8FA),
    val dividerColor: Color = Color(0x22000000),
    val bodyFontSize: TextUnit = 15.sp,
    val bodyLineHeight: TextUnit = 22.sp,
    val codeFontSize: TextUnit = 13.sp,
    val codeLineHeight: TextUnit = 19.sp,
    val inlineCodeFontSize: TextUnit = 13.5.sp,
    val tableFontSize: TextUnit = 14.sp,
    val tableLineHeight: TextUnit = 20.sp,
    val h1FontSize: TextUnit = 22.sp,
    val h1LineHeight: TextUnit = 30.sp,
    val h2FontSize: TextUnit = 19.sp,
    val h2LineHeight: TextUnit = 26.sp,
    val h3FontSize: TextUnit = 17.sp,
    val h3LineHeight: TextUnit = 24.sp,
    val h4FontSize: TextUnit = 16.sp,
    val h4LineHeight: TextUnit = 23.sp,
    val h5FontSize: TextUnit = 15.sp,
    val h5LineHeight: TextUnit = 22.sp,
    val h6FontSize: TextUnit = 14.sp,
    val h6LineHeight: TextUnit = 20.sp,
    val cornerRadius: Dp = 10.dp,
    val blockSpacing: Dp = 3.dp
) {
    companion object {
        val Default = MarkdownStyle()
    }
}
