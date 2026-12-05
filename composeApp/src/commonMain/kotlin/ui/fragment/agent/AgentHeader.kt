package ui.fragment.agent

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import constant.TabConstants
import global.AppColors
import hideSoftwareKeyboard
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import ui.fragment.AgentModel
import ui.fragment.AgentState
import ui.widget.AutoSyncIndicator
import zhoutools.composeapp.generated.resources.Res
import zhoutools.composeapp.generated.resources.agent
import zhoutools.composeapp.generated.resources.agent_model
import zhoutools.composeapp.generated.resources.ic_arrow_down
import zhoutools.composeapp.generated.resources.ic_menu

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AgentHeader(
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
