package ui.fragment

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import constant.RouteConstants
import extension.clickableNoRipple
import global.AppColors
import helper.AgentLlmErrorType
import helper.NetworkHelper
import hideSoftwareKeyboard
import org.jetbrains.compose.resources.stringResource
import setClipboardContent
import store.AppStore
import ui.fragment.agent.AgentChatContent
import ui.fragment.agent.AgentChatInputBar
import ui.fragment.agent.AgentConversationDrawer
import ui.fragment.agent.AgentErrorBanner
import ui.fragment.agent.AgentHeader
import ui.widget.BaseImmersiveScene
import zhoutools.composeapp.generated.resources.Res
import zhoutools.composeapp.generated.resources.agent_login_required
import zhoutools.composeapp.generated.resources.agent_not_qualified
import zhoutools.composeapp.generated.resources.agent_refresh
import zhoutools.composeapp.generated.resources.copied
import zhoutools.composeapp.generated.resources.login

@Composable
fun AgentFragment(
    navController: NavHostController,
    showSnackbar: (String) -> Unit = {}
) {
    val viewModel = viewModel { AgentViewModel() }
    val state by viewModel.uiState.collectAsState()
    val copiedMessage = stringResource(Res.string.copied)
    val loginRequiredMessage = stringResource(Res.string.agent_login_required)
    val notQualifiedMessage = stringResource(Res.string.agent_not_qualified)
    val loginActionText = stringResource(Res.string.login)
    val refreshActionText = stringResource(Res.string.agent_refresh)
    val currentToken = AppStore.loginToken
    val currentBaseUrl = NetworkHelper.getBaseUrl()
    var showDrawerOverlay by remember { mutableStateOf(false) }
    val drawerVisibleState = remember { MutableTransitionState(false) }
    var scrollToTopSignal by remember { mutableIntStateOf(0) }

    LaunchedEffect(currentBaseUrl, currentToken) {
        viewModel.dispatch(AgentAction.RefreshModels(force = false))
    }

    fun openDrawer() {
        showDrawerOverlay = true
        drawerVisibleState.targetState = true
    }

    fun closeDrawer() {
        drawerVisibleState.targetState = false
    }

    LaunchedEffect(viewModel) {
        viewModel.conversationDeleted.collect { closeDrawer() }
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
            Column(
                modifier = Modifier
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

                AgentChatContent(
                    conversationId = state.currentConversationId,
                    messages = state.messages,
                    scrollToTopSignal = scrollToTopSignal,
                    onCopyMessage = { content ->
                        setClipboardContent(content)
                        showSnackbar(copiedMessage)
                    },
                    modifier = Modifier.weight(1f)
                )

                when {
                    state.requiresLogin -> {
                        AgentErrorBanner(
                            message = state.errorMessage ?: loginRequiredMessage,
                            actionText = loginActionText,
                            onAction = {
                                AppStore.loginToken = ""
                                navController.navigate(RouteConstants.ROUTE_LOGIN) {
                                    launchSingleTop = true
                                    navController.graph.startDestinationRoute?.let { startRoute ->
                                        popUpTo(startRoute) {
                                            inclusive = true
                                        }
                                    }
                                }
                            }
                        )
                    }

                    state.isAiQualified == false -> {
                        AgentErrorBanner(
                            message = state.errorMessage
                                ?.takeIf { state.errorType == AgentLlmErrorType.NotQualified }
                                ?: notQualifiedMessage,
                            actionText = refreshActionText,
                            actionEnabled = !state.isLoadingModels,
                            onAction = {
                                viewModel.dispatch(AgentAction.RefreshModels(force = true))
                            }
                        )
                    }

                    else -> {
                        AgentErrorBanner(
                            message = state.errorMessage,
                            onDismiss = {
                                viewModel.dispatch(AgentAction.DismissError)
                            }
                        )
                    }
                }

                AgentChatInputBar(
                    value = state.inputText,
                    enabled = state.canSend,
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
                    },
                    onDeleteConversation = {
                        viewModel.dispatch(AgentAction.DeleteConversation(it))
                    }
                )
            }
        }
    }
}
