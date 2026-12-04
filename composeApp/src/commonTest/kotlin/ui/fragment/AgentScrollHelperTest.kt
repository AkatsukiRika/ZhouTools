package ui.fragment

import kotlin.test.Test
import kotlin.test.assertEquals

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
}
