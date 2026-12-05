package ui.fragment.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import global.AppColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ui.fragment.AgentMessage
import ui.fragment.AgentMessageStatus
import ui.fragment.AgentRole

private const val SCROLLBAR_HIDE_DELAY_MS = 900L

private data class BottomScrollSnapshot(
    val totalItemsCount: Int,
    val expectedLastIndex: Int,
    val firstVisibleIndex: Int,
    val firstVisibleScrollOffset: Int,
    val lastVisibleIndex: Int?,
    val lastVisibleSize: Int,
    val lastVisibleBottom: Int,
    val viewportEndOffset: Int,
    val afterContentPadding: Int,
    val canScrollForward: Boolean,
    val shouldAutoScroll: Boolean
)

@Composable
internal fun AgentChatContent(
    conversationId: String,
    messages: List<AgentMessage>,
    scrollToTopSignal: Int,
    onCopyMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (messages.isEmpty()) {
        AgentEmptyGuide(modifier = modifier)
        return
    }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val isUserDragged by listState.interactionSource.collectIsDraggedAsState()
    var autoScrollPinned by remember(conversationId) { mutableStateOf(true) }
    var hasActiveUserScroll by remember(conversationId) { mutableStateOf(false) }
    var isAutoFollowScroll by remember(conversationId) { mutableStateOf(false) }
    var isExplicitJumpActive by remember(conversationId) { mutableStateOf(false) }
    var explicitScrollPulse by remember(conversationId) { mutableIntStateOf(0) }
    var handledScrollToTopSignal by remember(conversationId) { mutableIntStateOf(scrollToTopSignal) }
    var jumpScrollJob by remember { mutableStateOf<Job?>(null) }
    val currentMessagesCount by rememberUpdatedState(messages.size)
    val lastMessageId = messages.lastOrNull()?.id

    LaunchedEffect(listState, conversationId) {
        snapshotFlow {
            Triple(
                isUserDragged,
                listState.isScrollInProgress,
                listState.canScrollForward
            )
        }.collect { (dragged, scrolling, canScrollForward) ->
            if (dragged) {
                hasActiveUserScroll = true
                if (canScrollForward) {
                    autoScrollPinned = false
                }
            } else if (hasActiveUserScroll) {
                if (canScrollForward) {
                    autoScrollPinned = false
                }
                if (!scrolling) {
                    hasActiveUserScroll = false
                    if (!canScrollForward) {
                        autoScrollPinned = true
                    }
                }
            } else if (!scrolling && !canScrollForward) {
                autoScrollPinned = true
            }
        }
    }

    LaunchedEffect(conversationId, messages.size, lastMessageId) {
        if (messages.isNotEmpty()) {
            jumpScrollJob?.cancel()
            jumpScrollJob = null
            hasActiveUserScroll = false
            autoScrollPinned = true
        }
    }

    LaunchedEffect(scrollToTopSignal, conversationId) {
        if (scrollToTopSignal <= handledScrollToTopSignal) return@LaunchedEffect
        handledScrollToTopSignal = scrollToTopSignal
        if (!listState.canScrollBackward) return@LaunchedEffect

        jumpScrollJob?.cancel()
        hasActiveUserScroll = false
        autoScrollPinned = false
        explicitScrollPulse++
        jumpScrollJob = coroutineScope.launch {
            listState.animateScrollToItem(index = 0, scrollOffset = 0)
        }
    }

    LaunchedEffect(listState, conversationId) {
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()
            BottomScrollSnapshot(
                totalItemsCount = info.totalItemsCount,
                expectedLastIndex = currentMessagesCount - 1,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
                lastVisibleIndex = lastVisible?.index,
                lastVisibleSize = lastVisible?.size ?: 0,
                lastVisibleBottom = lastVisible?.let { it.offset + it.size } ?: 0,
                viewportEndOffset = info.viewportEndOffset,
                afterContentPadding = info.afterContentPadding,
                canScrollForward = listState.canScrollForward,
                shouldAutoScroll = autoScrollPinned && !isUserDragged && !hasActiveUserScroll && !isExplicitJumpActive
            )
        }.collect { snapshot ->
            if (!snapshot.shouldAutoScroll) return@collect
            val targetLastIndex = minOf(snapshot.totalItemsCount - 1, snapshot.expectedLastIndex)
            if (targetLastIndex < 0) return@collect

            val lastVisibleIndex = snapshot.lastVisibleIndex
            isAutoFollowScroll = true
            try {
                if (lastVisibleIndex == null || lastVisibleIndex < targetLastIndex) {
                    listState.scrollToItem(targetLastIndex)
                } else {
                    val overflow = calculateBottomOverflowPx(
                        lastVisibleIndex = lastVisibleIndex,
                        lastVisibleBottom = snapshot.lastVisibleBottom,
                        targetLastIndex = targetLastIndex,
                        viewportEndOffset = snapshot.viewportEndOffset,
                        afterContentPadding = snapshot.afterContentPadding
                    )
                    if (overflow > 0 && snapshot.canScrollForward) {
                        listState.scrollBy(overflow.toFloat())
                    }
                }
            } finally {
                isAutoFollowScroll = false
            }
        }
    }

    val showScrollToBottomButton by remember(listState, conversationId) {
        derivedStateOf {
            listState.canScrollForward && (!autoScrollPinned || isUserDragged || hasActiveUserScroll)
        }
    }

    fun jumpToBottomImmediately() {
        jumpScrollJob?.cancel()
        hasActiveUserScroll = false
        autoScrollPinned = true
        explicitScrollPulse++
        isExplicitJumpActive = true
        jumpScrollJob = coroutineScope.launch {
            try {
                val targetLastIndex = minOf(
                    listState.layoutInfo.totalItemsCount - 1,
                    currentMessagesCount - 1
                )
                if (targetLastIndex < 0) return@launch

                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()
                if (lastVisible == null || lastVisible.index < targetLastIndex) {
                    listState.scrollToItem(targetLastIndex)
                    withFrameNanos { }
                }
                val updatedInfo = listState.layoutInfo
                val updatedLast = updatedInfo.visibleItemsInfo.lastOrNull()
                val overflow = calculateBottomOverflowPx(
                    lastVisibleIndex = updatedLast?.index,
                    lastVisibleBottom = updatedLast?.let { it.offset + it.size } ?: 0,
                    targetLastIndex = targetLastIndex,
                    viewportEndOffset = updatedInfo.viewportEndOffset,
                    afterContentPadding = updatedInfo.afterContentPadding
                )
                if (overflow > 0) {
                    listState.scrollBy(overflow.toFloat())
                }
            } finally {
                isExplicitJumpActive = false
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(
                items = messages,
                key = { it.id }
            ) { message ->
                when {
                    message.isThinkingPlaceholder -> {
                        ThinkingIndicator()
                    }

                    message.role == AgentRole.User -> {
                        UserMessageBubble(
                            text = message.content,
                            onCopy = onCopyMessage
                        )
                    }

                    else -> {
                        AssistantMessageText(
                            text = message.content,
                            isStreaming = message.status != AgentMessageStatus.Sent,
                            onCopy = onCopyMessage
                        )
                    }
                }
            }
        }

        ChatVerticalScrollbar(
            listState = listState,
            conversationId = conversationId,
            isUserScrolling = isUserDragged || hasActiveUserScroll || (listState.isScrollInProgress && !isAutoFollowScroll),
            explicitScrollPulse = explicitScrollPulse,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
        )

        AnimatedVisibility(
            visible = showScrollToBottomButton,
            enter = fadeIn(animationSpec = tween(180)) + scaleIn(animationSpec = tween(180), initialScale = 0.85f),
            exit = fadeOut(animationSpec = tween(150)) + scaleOut(animationSpec = tween(150), targetScale = 0.85f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 12.dp)
        ) {
            ScrollToBottomButton(onClick = ::jumpToBottomImmediately)
        }
    }
}

@Composable
private fun ChatVerticalScrollbar(
    listState: LazyListState,
    conversationId: String,
    isUserScrolling: Boolean,
    explicitScrollPulse: Int,
    modifier: Modifier = Modifier
) {
    val cachedItemHeights = remember(conversationId) { mutableMapOf<Int, Int>() }
    val scrollbarMetrics by remember(listState, conversationId) {
        derivedStateOf {
            val info = listState.layoutInfo
            val visibleItems = info.visibleItemsInfo
            visibleItems.forEach { item ->
                cachedItemHeights[item.index] = item.size
            }
            calculateScrollbarMetrics(
                totalItemsCount = info.totalItemsCount,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                visibleItems = visibleItems.map { it.index to it.size },
                cachedItemHeights = cachedItemHeights,
                viewportHeightPx = info.viewportSize.height,
                beforeContentPaddingPx = info.beforeContentPadding,
                afterContentPaddingPx = info.afterContentPadding,
                itemSpacingPx = info.mainAxisItemSpacing,
                canScrollBackward = listState.canScrollBackward,
                canScrollForward = listState.canScrollForward
            )
        }
    }
    val canScrollVertically = scrollbarMetrics != null
    var showScrollbar by remember(conversationId) { mutableStateOf(false) }
    var handledExplicitPulse by remember(conversationId) { mutableIntStateOf(explicitScrollPulse) }

    LaunchedEffect(isUserScrolling, canScrollVertically, explicitScrollPulse, conversationId) {
        val hasNewExplicitPulse = explicitScrollPulse != handledExplicitPulse
        if (hasNewExplicitPulse) {
            handledExplicitPulse = explicitScrollPulse
        }
        if (!canScrollVertically) {
            showScrollbar = false
        } else if (isUserScrolling) {
            showScrollbar = true
        } else if (hasNewExplicitPulse || showScrollbar) {
            showScrollbar = true
            delay(SCROLLBAR_HIDE_DELAY_MS)
            showScrollbar = false
        }
    }

    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (showScrollbar && canScrollVertically) 1f else 0f,
        animationSpec = tween(durationMillis = if (showScrollbar) 150 else 320)
    )

    if (scrollbarAlpha <= 0.01f) {
        return
    }

    Canvas(
        modifier = modifier
            .width(10.dp)
            .padding(top = 8.dp, bottom = 8.dp, end = 3.dp)
    ) {
        val metrics = scrollbarMetrics ?: return@Canvas
        val trackHeight = size.height
        if (trackHeight <= 0f) return@Canvas

        val barWidth = 4.dp.toPx()
        val minThumbHeight = 36.dp.toPx().coerceAtMost(trackHeight)
        val thumbHeight = maxOf(trackHeight * metrics.thumbHeightFraction, minThumbHeight)
        val maxTravel = (trackHeight - thumbHeight).coerceAtLeast(0f)
        val thumbTop = maxTravel * metrics.scrollProgress
        val cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)

        drawRoundRect(
            color = Color.Black.copy(alpha = 0.28f * scrollbarAlpha),
            topLeft = Offset(x = size.width - barWidth, y = thumbTop),
            size = Size(width = barWidth, height = thumbHeight),
            cornerRadius = cornerRadius
        )
    }
}

@Composable
private fun ScrollToBottomButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .shadow(elevation = 4.dp, shape = CircleShape)
            .clip(CircleShape)
            .background(Color.White)
            .border(width = 0.5.dp, color = Color.Black.copy(alpha = 0.08f), shape = CircleShape)
            .semantics {
                contentDescription = "Scroll to bottom"
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(18.dp)) {
            val strokeWidth = 2.dp.toPx()
            val centerX = size.width / 2f
            val shaftTop = size.height * 0.16f
            val arrowTipY = size.height * 0.80f
            val chevronWingX = size.width * 0.28f
            val chevronWingY = size.height * 0.54f

            drawLine(
                color = AppColors.Theme,
                start = Offset(centerX, shaftTop),
                end = Offset(centerX, arrowTipY),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round
            )
            val chevronPath = Path().apply {
                moveTo(centerX - chevronWingX, chevronWingY)
                lineTo(centerX, arrowTipY)
                lineTo(centerX + chevronWingX, chevronWingY)
            }
            drawPath(
                path = chevronPath,
                color = AppColors.Theme,
                style = Stroke(
                    width = strokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}
