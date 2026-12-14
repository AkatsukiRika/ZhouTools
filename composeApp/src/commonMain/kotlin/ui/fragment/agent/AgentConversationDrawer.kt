package ui.fragment.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import extension.clickableNoRipple
import global.AppColors
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import ui.dialog.ConfirmDialog
import ui.fragment.AgentConversation
import zhoutools.composeapp.generated.resources.Res
import zhoutools.composeapp.generated.resources.agent_delete_chat_confirm
import zhoutools.composeapp.generated.resources.agent_new_chat
import zhoutools.composeapp.generated.resources.delete
import zhoutools.composeapp.generated.resources.delete_confirm_title
import zhoutools.composeapp.generated.resources.ic_add
import zhoutools.composeapp.generated.resources.ic_close

@Composable
internal fun AgentConversationDrawer(
    modifier: Modifier = Modifier,
    conversations: List<AgentConversation>,
    currentConversationId: String,
    onCreateConversation: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit
) {
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }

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
                    onClick = { onOpenConversation(conversation.id) },
                    onDelete = { pendingDeleteId = conversation.id }
                )
            }
        }
    }

    pendingDeleteId?.let { id ->
        val conversation = conversations.firstOrNull { it.id == id } ?: return@let
        val title = conversation.title.lines().joinToString(" ")
        ConfirmDialog(
            title = stringResource(Res.string.delete_confirm_title),
            content = stringResource(Res.string.agent_delete_chat_confirm, title),
            confirm = stringResource(Res.string.delete),
            onCancel = { pendingDeleteId = null },
            onConfirm = {
                pendingDeleteId = null
                onDeleteConversation(id)
            }
        )
    }
}

@Composable
private fun ConversationHistoryItem(
    conversation: AgentConversation,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) AppColors.Theme.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = conversation.title,
            color = if (selected) AppColors.Theme else Color.Black,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Box(
            modifier = Modifier
                .size(48.dp)
                .clickableNoRipple(onClick = onDelete)
                .semantics { role = Role.Button },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_close),
                contentDescription = stringResource(Res.string.delete),
                tint = Color.Gray.copy(alpha = 0.6f),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
