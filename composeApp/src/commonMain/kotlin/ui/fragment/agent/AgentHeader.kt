package ui.fragment.agent

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import global.AppColors
import hideSoftwareKeyboard
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import ui.fragment.AgentModel
import ui.fragment.AgentState
import zhoutools.composeapp.generated.resources.Res
import zhoutools.composeapp.generated.resources.agent
import zhoutools.composeapp.generated.resources.agent_model
import zhoutools.composeapp.generated.resources.ic_arrow_down
import zhoutools.composeapp.generated.resources.ic_menu
import zhoutools.composeapp.generated.resources.ic_tick

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AgentHeader(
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
    val arrowRotation by animateFloatAsState(if (expanded) 180f else 0f)

    Box {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .clickable(role = Role.Button) { expanded = true }
                .padding(start = 12.dp, top = 8.dp, end = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = selectedModel.displayName,
                modifier = Modifier.weight(1f, fill = false),
                color = AppColors.Theme,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Icon(
                painter = painterResource(Res.drawable.ic_arrow_down),
                contentDescription = stringResource(Res.string.agent_model),
                tint = Color.Gray,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(10.dp)
                    .rotate(arrowRotation)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(304.dp).selectableGroup(),
            offset = DpOffset(0.dp, 6.dp),
            shape = RoundedCornerShape(18.dp),
            containerColor = Color.White
        ) {
            models.forEach { model ->
                AgentModelMenuItem(
                    model = model,
                    selected = model.id == selectedModel.id,
                    onClick = {
                        onSelectModel(model.id)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun AgentModelMenuItem(model: AgentModel, selected: Boolean, onClick: () -> Unit) {
    val accent = Color(0xFF963E68)
    Column(
        modifier = Modifier
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) AppColors.Theme.copy(alpha = 0.12f) else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = model.displayName,
                modifier = Modifier.weight(1f),
                color = if (selected) accent else Color(0xFF27242A),
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (selected) {
                Icon(
                    painter = painterResource(Res.drawable.ic_tick),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (model.description.isNotBlank()) {
            Text(
                text = model.description,
                modifier = Modifier.fillMaxWidth().modelDescriptionMarquee(),
                color = Color(0xFF69636D),
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

private fun Modifier.modelDescriptionMarquee(): Modifier {
    val edge = 6.dp
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val fade = (edge.toPx() / size.width).coerceAtMost(0.5f)
            val mask = Brush.horizontalGradient(
                0f to Color.Transparent,
                fade to Color.Black,
                1f - fade to Color.Black,
                1f to Color.Transparent
            )
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }
        .basicMarquee(
            iterations = Int.MAX_VALUE,
            initialDelayMillis = 1500,
            repeatDelayMillis = 1800,
            spacing = MarqueeSpacing(24.dp),
            velocity = 32.dp
        )
        // Keep the first and last characters clear of the fade while at rest.
        .padding(horizontal = edge)
}
