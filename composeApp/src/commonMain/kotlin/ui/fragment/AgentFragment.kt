package ui.fragment

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.material.TextFieldDefaults
import androidx.compose.material.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import constant.TabConstants
import extension.clickableNoRipple
import global.AppColors
import hideSoftwareKeyboard
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import setClipboardContent
import ui.widget.AutoSyncIndicator
import ui.widget.BaseImmersiveScene
import ui.widget.markdown.MarkdownRenderer
import ui.widget.markdown.MarkdownStyle
import zhoutools.composeapp.generated.resources.Res
import zhoutools.composeapp.generated.resources.agent
import zhoutools.composeapp.generated.resources.agent_empty_subtitle
import zhoutools.composeapp.generated.resources.agent_empty_title
import zhoutools.composeapp.generated.resources.agent_message_hint
import zhoutools.composeapp.generated.resources.agent_model
import zhoutools.composeapp.generated.resources.agent_new_chat
import zhoutools.composeapp.generated.resources.agent_thinking
import zhoutools.composeapp.generated.resources.copied
import zhoutools.composeapp.generated.resources.copy
import zhoutools.composeapp.generated.resources.ic_add
import zhoutools.composeapp.generated.resources.ic_agent
import zhoutools.composeapp.generated.resources.ic_arrow_down
import zhoutools.composeapp.generated.resources.ic_menu
import zhoutools.composeapp.generated.resources.ic_send

@Composable
fun AgentFragment(
    navController: NavHostController,
    showSnackbar: (String) -> Unit = {}
) {
    val viewModel = viewModel { AgentViewModel() }
    val state by viewModel.uiState.collectAsState()
    val copiedMessage = stringResource(Res.string.copied)
    var showDrawerOverlay by remember { mutableStateOf(false) }
    val drawerVisibleState = remember { MutableTransitionState(false) }
    var scrollToTopSignal by remember { mutableIntStateOf(0) }

    fun openDrawer() {
        showDrawerOverlay = true
        drawerVisibleState.targetState = true
    }

    fun closeDrawer() {
        drawerVisibleState.targetState = false
    }

    LaunchedEffect(drawerVisibleState.currentState, drawerVisibleState.targetState, drawerVisibleState.isIdle) {
        if (drawerVisibleState.isIdle && !drawerVisibleState.currentState && !drawerVisibleState.targetState) {
            showDrawerOverlay = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        BaseImmersiveScene(
            modifier = Modifier
                .imePadding()
                .fillMaxSize()
                .background(AppColors.Background),
            navigationBarPadding = false
        ) {
            Column(modifier = Modifier
                .fillMaxSize()
                .clickableNoRipple {
                    hideSoftwareKeyboard()
                }
            ) {
                AgentHeader(
                    navController = navController,
                    state = state,
                    onOpenDrawer = {
                        openDrawer()
                    },
                    onSelectModel = {
                        viewModel.dispatch(AgentAction.SelectModel(it))
                    },
                    onDoubleTapHeader = {
                        if (state.messages.isNotEmpty()) {
                            scrollToTopSignal++
                        }
                    }
                )

                ChatContent(
                    conversationId = state.currentConversationId,
                    messages = state.messages,
                    scrollToTopSignal = scrollToTopSignal,
                    onCopyMessage = { content ->
                        setClipboardContent(content)
                        showSnackbar(copiedMessage)
                    },
                    modifier = Modifier.weight(1f)
                )

                AgentErrorBanner(
                    message = state.errorMessage,
                    onDismiss = {
                        viewModel.dispatch(AgentAction.DismissError)
                    }
                )

                ChatInputBar(
                    value = state.inputText,
                    enabled = !state.isSending,
                    onValueChange = {
                        viewModel.dispatch(AgentAction.InputChanged(it))
                    },
                    onSend = {
                        viewModel.dispatch(AgentAction.SendMessage)
                    }
                )
            }
        }

        if (showDrawerOverlay) {
            AnimatedVisibility(
                visibleState = drawerVisibleState,
                enter = fadeIn(animationSpec = tween(220)),
                exit = fadeOut(animationSpec = tween(220))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.28f))
                        .clickableNoRipple {
                            closeDrawer()
                        }
                )
            }

            AnimatedVisibility(
                visibleState = drawerVisibleState,
                enter = slideInHorizontally(animationSpec = tween(260)) { -it },
                exit = slideOutHorizontally(animationSpec = tween(220)) { -it },
                modifier = Modifier.align(Alignment.CenterStart)
            ) {
                AgentConversationDrawer(
                    conversations = state.conversations,
                    currentConversationId = state.currentConversationId,
                    onCreateConversation = {
                        viewModel.dispatch(AgentAction.CreateConversation)
                        closeDrawer()
                    },
                    onOpenConversation = {
                        viewModel.dispatch(AgentAction.OpenConversation(it))
                        closeDrawer()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AgentHeader(
    navController: NavHostController,
    state: AgentState,
    onOpenDrawer: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDoubleTapHeader: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { hideSoftwareKeyboard() },
                onDoubleClick = {
                    hideSoftwareKeyboard()
                    onDoubleTapHeader()
                }
            )
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HeaderIconButton(onClick = onOpenDrawer) {
            Icon(
                painter = painterResource(Res.drawable.ic_menu),
                contentDescription = null,
                tint = Color.Gray,
                modifier = Modifier.size(18.dp)
            )
        }

        Text(
            text = stringResource(Res.string.agent).uppercase(),
            fontSize = 24.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(start = 12.dp)
        )

        AutoSyncIndicator(navController, TabConstants.TAB_AGENT)

        Spacer(modifier = Modifier.weight(1f))

        AgentModelSelector(
            models = state.availableModels,
            selectedModel = state.selectedModel,
            onSelectModel = onSelectModel
        )
    }
}

@Composable
private fun HeaderIconButton(onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.White)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}

@Composable
private fun AgentModelSelector(
    models: List<AgentModel>,
    selectedModel: AgentModel,
    onSelectModel: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .clickable { expanded = true }
                .padding(start = 12.dp, top = 8.dp, end = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = selectedModel.displayName,
                color = AppColors.Theme,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )

            Icon(
                painter = painterResource(Res.drawable.ic_arrow_down),
                contentDescription = stringResource(Res.string.agent_model),
                tint = Color.Gray,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(10.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            models.forEach { model ->
                DropdownMenuItem(
                    onClick = {
                        onSelectModel(model.id)
                        expanded = false
                    }
                ) {
                    Text(
                        text = model.displayName,
                        color = if (model.id == selectedModel.id) AppColors.Theme else Color.Black,
                        fontWeight = if (model.id == selectedModel.id) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentConversationDrawer(
    modifier: Modifier = Modifier,
    conversations: List<AgentConversation>,
    currentConversationId: String,
    onCreateConversation: () -> Unit,
    onOpenConversation: (String) -> Unit
) {
    Column(
        modifier = modifier
            .width(304.dp)
            .fillMaxHeight()
            .background(Color.White)
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(bottom = 16.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(AppColors.Theme)
                .clickable(onClick = onCreateConversation)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_add),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )

            Text(
                text = stringResource(Res.string.agent_new_chat),
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(
                items = conversations,
                key = { it.id }
            ) { conversation ->
                ConversationHistoryItem(
                    conversation = conversation,
                    selected = conversation.id == currentConversationId,
                    onClick = {
                        onOpenConversation(conversation.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun ConversationHistoryItem(
    conversation: AgentConversation,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) AppColors.Theme.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = conversation.title,
            color = if (selected) AppColors.Theme else Color.Black,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ChatContent(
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
private fun AgentEmptyGuide(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(AppColors.Theme.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_agent),
                    contentDescription = null,
                    tint = AppColors.Theme,
                    modifier = Modifier.size(28.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(Res.string.agent_empty_title),
                color = Color.Black,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(Res.string.agent_empty_subtitle),
                color = Color.Gray,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ThinkingIndicator() {
    val transition = rememberInfiniteTransition()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            repeat(3) { index ->
                val alpha by transition.animateFloat(
                    initialValue = 0.28f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(
                            durationMillis = 600,
                            delayMillis = index * 160,
                            easing = LinearEasing
                        ),
                        repeatMode = RepeatMode.Reverse
                    )
                )
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .alpha(alpha)
                        .clip(CircleShape)
                        .background(AppColors.Theme)
                )
            }
        }

        Text(
            text = stringResource(Res.string.agent_thinking),
            color = Color.Gray,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 20.sp
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserMessageBubble(
    text: String,
    onCopy: (String) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    var menuExpanded by remember { mutableStateOf(false) }
    var pressOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press) {
                pressOffset = interaction.pressPosition
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.End
    ) {
        Box {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(AppColors.Theme)
                    .combinedClickable(
                        enabled = text.isNotBlank(),
                        interactionSource = interactionSource,
                        indication = ripple(color = Color.White),
                        onClick = { hideSoftwareKeyboard() },
                        onLongClick = { menuExpanded = true }
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .widthIn(max = 280.dp)
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 20.sp
                )
            }

            Box(
                modifier = Modifier.offset {
                    IntOffset(
                        x = pressOffset.x.roundToInt(),
                        y = pressOffset.y.roundToInt()
                    )
                }
            ) {
                MessageContextMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    onCopy = { onCopy(text) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AssistantMessageText(
    text: String,
    isStreaming: Boolean,
    onCopy: (String) -> Unit
) {
    val markdownStyle = remember {
        MarkdownStyle(
            textColor = Color.Black,
            accentColor = AppColors.Theme,
            quoteStripeColor = AppColors.Theme,
            codeBackgroundColor = AppColors.DarkBackground
        )
    }
    val interactionSource = remember { MutableInteractionSource() }
    var menuExpanded by remember { mutableStateOf(false) }
    var pressOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press) {
                pressOffset = interaction.pressPosition
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .combinedClickable(
                enabled = text.isNotBlank(),
                interactionSource = interactionSource,
                indication = null,
                onClick = { hideSoftwareKeyboard() },
                onLongClick = { menuExpanded = true }
            )
    ) {
        MarkdownRenderer(
            markdown = text,
            isStreaming = isStreaming,
            style = markdownStyle,
            onCopyCode = ::setClipboardContent,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        )

        Box(
            modifier = Modifier.offset {
                IntOffset(
                    x = pressOffset.x.roundToInt(),
                    y = pressOffset.y.roundToInt()
                )
            }
        ) {
            MessageContextMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                onCopy = { onCopy(text) }
            )
        }
    }
}

@Composable
private fun MessageContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onCopy: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest
    ) {
        DropdownMenuItem(
            onClick = {
                onDismissRequest()
                onCopy()
            }
        ) {
            Text(
                text = stringResource(Res.string.copy),
                color = Color.Black,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun AgentErrorBanner(
    message: String?,
    onDismiss: () -> Unit
) {
    if (message == null) {
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(AppColors.Red.copy(alpha = 0.12f))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            color = AppColors.Red,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ChatInputBar(
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Background)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                placeholder = {
                    Text(text = stringResource(Res.string.agent_message_hint))
                },
                colors = TextFieldDefaults.textFieldColors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    backgroundColor = Color.Transparent
                )
            )

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (enabled && value.isNotBlank()) AppColors.Theme else Color.LightGray)
                    .clickable(enabled = enabled && value.isNotBlank()) {
                        onSend()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_send),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
