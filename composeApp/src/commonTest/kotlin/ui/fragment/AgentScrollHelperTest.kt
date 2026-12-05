package ui.fragment

import ui.fragment.agent.calculateBottomOverflowPx
import ui.fragment.agent.calculateScrollbarMetrics

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentScrollHelperTest {

    @Test
    fun calculateBottomOverflowPxReturnsPositiveOverflowWhenLastLineClippedBelowViewport() {
        val overflow = calculateBottomOverflowPx(
            lastVisibleIndex = 3,
            lastVisibleBottom = 1644,
            targetLastIndex = 3,
            viewportEndOffset = 1600,
            afterContentPadding = 24
        )
        assertEquals(68, overflow)
    }

    @Test
    fun calculateBottomOverflowPxReturnsZeroWhenAlreadyFullyVisibleOrTargetMismatch() {
        assertEquals(
            0,
            calculateBottomOverflowPx(
                lastVisibleIndex = 3,
                lastVisibleBottom = 1576,
                targetLastIndex = 3,
                viewportEndOffset = 1600,
                afterContentPadding = 24
            )
        )
        assertEquals(
            0,
            calculateBottomOverflowPx(
                lastVisibleIndex = 3,
                lastVisibleBottom = 900,
                targetLastIndex = 3,
                viewportEndOffset = 1600,
                afterContentPadding = 24
            )
        )
        assertEquals(
            0,
            calculateBottomOverflowPx(
                lastVisibleIndex = 2,
                lastVisibleBottom = 1700,
                targetLastIndex = 3,
                viewportEndOffset = 1600,
                afterContentPadding = 24
            )
        )
        assertEquals(
            0,
            calculateBottomOverflowPx(
                lastVisibleIndex = null,
                lastVisibleBottom = 0,
                targetLastIndex = 0,
                viewportEndOffset = 1600,
                afterContentPadding = 24
            )
        )
    }

    @Test
    fun calculateScrollbarMetricsReturnsNullWhenContentCannotScroll() {
        assertNull(
            calculateScrollbarMetrics(
                totalItemsCount = 2,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                visibleItems = listOf(0 to 120, 1 to 240),
                cachedItemHeights = emptyMap(),
                viewportHeightPx = 1500,
                beforeContentPaddingPx = 24,
                afterContentPaddingPx = 24,
                itemSpacingPx = 48,
                canScrollBackward = false,
                canScrollForward = false
            )
        )
        assertNull(
            calculateScrollbarMetrics(
                totalItemsCount = 0,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                visibleItems = emptyList(),
                cachedItemHeights = emptyMap(),
                viewportHeightPx = 1500,
                beforeContentPaddingPx = 24,
                afterContentPaddingPx = 24,
                itemSpacingPx = 48,
                canScrollBackward = false,
                canScrollForward = true
            )
        )
    }

    @Test
    fun calculateScrollbarMetricsTracksLongSingleReplyAccuratelyFromTopToBottom() {
        // User bubble (100px) + spacing (48px) + long assistant reply (3000px) + padding (24+24px) = 3196px
        // Viewport = 1500px -> maxScroll = 1696px
        val cachedHeights = mapOf(0 to 100, 1 to 3000)

        val topMetrics = assertNotNull(
            calculateScrollbarMetrics(
                totalItemsCount = 2,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                visibleItems = listOf(0 to 100, 1 to 3000),
                cachedItemHeights = cachedHeights,
                viewportHeightPx = 1500,
                beforeContentPaddingPx = 24,
                afterContentPaddingPx = 24,
                itemSpacingPx = 48,
                canScrollBackward = false,
                canScrollForward = true
            )
        )
        assertEquals(0f, topMetrics.scrollProgress)
        assertTrue(abs(topMetrics.thumbHeightFraction - (1500f / 3196f)) < 0.001f)

        // Halfway through scroll: offset = 848px -> index 1 with offset 700px (since item 0 + spacing = 148px)
        val midMetrics = assertNotNull(
            calculateScrollbarMetrics(
                totalItemsCount = 2,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 700,
                visibleItems = listOf(1 to 3000),
                cachedItemHeights = cachedHeights,
                viewportHeightPx = 1500,
                beforeContentPaddingPx = 24,
                afterContentPaddingPx = 24,
                itemSpacingPx = 48,
                canScrollBackward = true,
                canScrollForward = true
            )
        )
        assertTrue(abs(midMetrics.scrollProgress - 0.5f) < 0.001f)

        val bottomMetrics = assertNotNull(
            calculateScrollbarMetrics(
                totalItemsCount = 2,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 1548,
                visibleItems = listOf(1 to 3000),
                cachedItemHeights = cachedHeights,
                viewportHeightPx = 1500,
                beforeContentPaddingPx = 24,
                afterContentPaddingPx = 24,
                itemSpacingPx = 48,
                canScrollBackward = true,
                canScrollForward = false
            )
        )
        assertEquals(1f, bottomMetrics.scrollProgress)
    }

    @Test
    fun calculateScrollbarMetricsClampsThumbFractionForVeryLongConversation() {
        val metrics = assertNotNull(
            calculateScrollbarMetrics(
                totalItemsCount = 100,
                firstVisibleItemIndex = 50,
                firstVisibleItemScrollOffset = 0,
                visibleItems = listOf(50 to 500, 51 to 500),
                cachedItemHeights = emptyMap(),
                viewportHeightPx = 1200,
                beforeContentPaddingPx = 24,
                afterContentPaddingPx = 24,
                itemSpacingPx = 48,
                canScrollBackward = true,
                canScrollForward = true,
                minThumbFraction = 0.08f
            )
        )
        assertEquals(0.08f, metrics.thumbHeightFraction)
        assertTrue(metrics.scrollProgress in 0.45f..0.55f)
    }
}
