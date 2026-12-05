package ui.fragment.agent

internal data class ScrollbarMetrics(
    val scrollProgress: Float,
    val thumbHeightFraction: Float
)

internal fun calculateBottomOverflowPx(
    lastVisibleIndex: Int?,
    lastVisibleBottom: Int,
    targetLastIndex: Int,
    viewportEndOffset: Int,
    afterContentPadding: Int
): Int {
    if (targetLastIndex < 0 || lastVisibleIndex == null || lastVisibleIndex != targetLastIndex) {
        return 0
    }
    val viewportContentEnd = viewportEndOffset - afterContentPadding
    return (lastVisibleBottom - viewportContentEnd).coerceAtLeast(0)
}

/**
 * Estimates vertical scrollbar thumb size and scroll progress for a variable-height LazyColumn.
 *
 * Uses exact measured heights for visible and previously seen items so long single messages
 * (e.g. multi-screen Markdown replies) produce smooth, pixel-accurate scrollbar movement.
 */
internal fun calculateScrollbarMetrics(
    totalItemsCount: Int,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    visibleItems: List<Pair<Int, Int>>,
    cachedItemHeights: Map<Int, Int>,
    viewportHeightPx: Int,
    beforeContentPaddingPx: Int,
    afterContentPaddingPx: Int,
    itemSpacingPx: Int,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
    minThumbFraction: Float = 0.08f
): ScrollbarMetrics? {
    if (totalItemsCount <= 0 || viewportHeightPx <= 0 || visibleItems.isEmpty()) {
        return null
    }
    if (!canScrollBackward && !canScrollForward) {
        return null
    }

    val visibleMap = HashMap<Int, Int>(visibleItems.size)
    var visibleHeightSum = 0
    for ((index, size) in visibleItems) {
        visibleMap[index] = size
        visibleHeightSum += size
    }
    val fallbackHeight = (visibleHeightSum.toFloat() / visibleItems.size).coerceAtLeast(1f)

    var itemsHeightSum = 0f
    var offsetBeforeFirstVisible = 0f
    val clampedFirstIndex = firstVisibleItemIndex.coerceIn(0, totalItemsCount - 1)
    for (index in 0 until totalItemsCount) {
        val itemHeight = (visibleMap[index] ?: cachedItemHeights[index])
            ?.takeIf { it > 0 }
            ?.toFloat()
            ?: fallbackHeight
        if (index < clampedFirstIndex) {
            offsetBeforeFirstVisible += itemHeight + itemSpacingPx
        }
        itemsHeightSum += itemHeight
    }

    val totalSpacing = ((totalItemsCount - 1).coerceAtLeast(0) * itemSpacingPx).toFloat()
    val totalContentHeight = (beforeContentPaddingPx + itemsHeightSum + totalSpacing + afterContentPaddingPx)
        .coerceAtLeast(viewportHeightPx + 1f)

    val scrollProgress = when {
        !canScrollBackward -> 0f
        !canScrollForward -> 1f
        else -> {
            val estimatedScrollOffset = (offsetBeforeFirstVisible + firstVisibleItemScrollOffset)
                .coerceAtLeast(0f)
            val maxScroll = (totalContentHeight - viewportHeightPx).coerceAtLeast(1f)
            (estimatedScrollOffset / maxScroll).coerceIn(0f, 1f)
        }
    }

    val thumbHeightFraction = (viewportHeightPx.toFloat() / totalContentHeight)
        .coerceIn(minThumbFraction.coerceIn(0.02f, 1f), 1f)

    return ScrollbarMetrics(
        scrollProgress = scrollProgress,
        thumbHeightFraction = thumbHeightFraction
    )
}
