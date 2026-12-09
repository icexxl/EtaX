package io.github.icexxl.etax.enhance.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.enhance.model.ModelGroup
import io.github.icexxl.etax.enhance.model.ModelGroupMember
import io.github.icexxl.etax.enhance.model.ModelGroupRepository
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.glass.Add
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class ModelPickerTarget {
    GROUP_ADD_MEMBER,
    LIGHTWEIGHT_TITLE,
    LIGHTWEIGHT_COMPACTION,
    LIGHTWEIGHT_SUBAGENT,
}

@Composable
internal fun ModelGroupsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by ModelGroupRepository.stateFlow.collectAsStateWithLifecycle()
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow().collectAsStateWithLifecycle(initialValue = null)

    LaunchedEffect(context) {
        ModelGroupRepository.init(context)
    }

    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }

    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }
    var activePickerTarget by remember { mutableStateOf<ModelPickerTarget?>(null) }
    var memberTargetGroupId by remember { mutableStateOf<String?>(null) }

    val followText = stringResource(R.string.model_groups_follow_main)
    fun modelLabel(modelId: String?): String {
        val id = modelId?.takeIf { it.isNotBlank() } ?: return followText
        val resolved = providers.enabledModel(id) ?: return id
        return "${resolved.provider.name} / ${resolved.model.displayName}"
    }

    ScaffoldPage(
        title = stringResource(R.string.route_model_groups),
        onBack = onBack,
        modifier = modifier,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Glass.Add,
                contentDescription = stringResource(R.string.model_groups_add),
                onClick = {
                    newGroupName = ""
                    showCreateGroupDialog = true
                },
            )
        },
        overlay = {
            val backdrop = currentGlassOverlayBackdrop()
            GlassDialog(
                show = showCreateGroupDialog,
                backdrop = backdrop,
                title = stringResource(R.string.model_groups_add),
                summary = stringResource(R.string.settings_model_groups_summary),
                onDismissRequest = { showCreateGroupDialog = false },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsTextField(
                        label = stringResource(R.string.model_groups_add),
                        value = newGroupName,
                        onChange = { newGroupName = it },
                    )
                    DialogActions(
                        confirmText = stringResource(R.string.action_confirm),
                        confirmEnabled = newGroupName.isNotBlank(),
                        onCancel = { showCreateGroupDialog = false },
                        onConfirm = {
                            val name = newGroupName.trim()
                            showCreateGroupDialog = false
                            if (name.isNotEmpty()) {
                                val created = ModelGroup(name = name)
                                ModelGroupRepository.upsertGroup(created)
                                if (state.activeGroupId == null) {
                                    ModelGroupRepository.setActiveGroupId(created.id)
                                }
                            }
                        },
                    )
                }
            }

            val pickerTarget = activePickerTarget
            GlassBottomSheet(
                show = pickerTarget != null,
                backdrop = backdrop,
                progressiveBlur = false,
                title = when (pickerTarget) {
                    ModelPickerTarget.LIGHTWEIGHT_TITLE -> stringResource(R.string.model_groups_role_title)
                    ModelPickerTarget.LIGHTWEIGHT_COMPACTION -> stringResource(R.string.model_groups_role_compaction)
                    ModelPickerTarget.LIGHTWEIGHT_SUBAGENT -> stringResource(R.string.model_groups_role_subagent)
                    else -> stringResource(R.string.model_groups_add)
                },
                onDismissRequest = { activePickerTarget = null },
                insideMargin = DpSize(0.dp, 0.dp),
            ) { _ ->
                val selectedId = when (pickerTarget) {
                    ModelPickerTarget.LIGHTWEIGHT_TITLE -> state.lightweightRouting.titleModelId
                    ModelPickerTarget.LIGHTWEIGHT_COMPACTION -> state.lightweightRouting.compactionModelId
                    ModelPickerTarget.LIGHTWEIGHT_SUBAGENT -> state.lightweightRouting.subagentModelId
                    else -> null
                }
                OptionalModelPickerContent(
                    pickerState = pickerState,
                    selectedSecondaryModelId = selectedId,
                    followTitle = followText,
                    followSubtitle = stringResource(R.string.model_groups_lightweight_summary),
                    onSelectModel = { pickedModelId ->
                        activePickerTarget = null
                        val lr = state.lightweightRouting
                        when (pickerTarget) {
                            ModelPickerTarget.LIGHTWEIGHT_TITLE -> ModelGroupRepository.setLightweightRouting(
                                lr.copy(titleModelId = pickedModelId),
                            )
                            ModelPickerTarget.LIGHTWEIGHT_COMPACTION -> ModelGroupRepository.setLightweightRouting(
                                lr.copy(compactionModelId = pickedModelId),
                            )
                            ModelPickerTarget.LIGHTWEIGHT_SUBAGENT -> ModelGroupRepository.setLightweightRouting(
                                lr.copy(subagentModelId = pickedModelId),
                            )
                            ModelPickerTarget.GROUP_ADD_MEMBER -> {
                                val gid = memberTargetGroupId
                                val resolved = pickedModelId?.let { providers.enabledModel(it) }
                                val targetGroup = state.groups.firstOrNull { it.id == gid }
                                if (targetGroup != null && resolved != null) {
                                    val updatedMembers = targetGroup.members + ModelGroupMember(
                                        providerId = resolved.provider.id,
                                        modelId = resolved.model.id,
                                    )
                                    ModelGroupRepository.upsertGroup(targetGroup.copy(members = updatedMembers))
                                }
                            }
                            null -> Unit
                        }
                    },
                )
            }
        },
    ) {
        item(key = "lr_title") {
            SmallTitle(stringResource(R.string.model_groups_lightweight_title))
        }
        item(key = "lr_card") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = stringResource(R.string.model_groups_lightweight_toggle),
                    summary = stringResource(R.string.model_groups_lightweight_summary),
                    checked = state.lightweightRouting.enabled,
                    onCheckedChange = { checked ->
                        ModelGroupRepository.setLightweightRouting(
                            state.lightweightRouting.copy(enabled = checked),
                        )
                    },
                    startAction = {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MiuixTheme.colorScheme.primary,
                        )
                    },
                )
                if (state.lightweightRouting.enabled) {
                    ArrowPreference(
                        title = stringResource(R.string.model_groups_role_title),
                        summary = modelLabel(state.lightweightRouting.titleModelId),
                        onClick = { activePickerTarget = ModelPickerTarget.LIGHTWEIGHT_TITLE },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.model_groups_role_compaction),
                        summary = modelLabel(state.lightweightRouting.compactionModelId),
                        onClick = { activePickerTarget = ModelPickerTarget.LIGHTWEIGHT_COMPACTION },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.model_groups_role_subagent),
                        summary = modelLabel(state.lightweightRouting.subagentModelId),
                        onClick = { activePickerTarget = ModelPickerTarget.LIGHTWEIGHT_SUBAGENT },
                    )
                }
            }
        }

        item(key = "groups_title") {
            SmallTitle(stringResource(R.string.model_groups_section_title))
        }

        if (state.groups.isEmpty()) {
            item(key = "groups_empty") {
                ListEmptyState(
                    title = stringResource(R.string.model_groups_empty_title),
                    summary = stringResource(R.string.model_groups_empty_summary),
                    icon = Icons.Rounded.Layers,
                    action = {
                        TextButton(
                            text = stringResource(R.string.model_groups_add),
                            onClick = {
                                newGroupName = ""
                                showCreateGroupDialog = true
                            },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    },
                )
            }
        } else {
            itemsIndexed(
                items = state.groups,
                key = { _, g -> g.id },
            ) { index, group ->
                val isActive = state.activeGroupId == group.id
                PreferenceGroupItem(
                    isFirst = index == 0,
                    isLast = index == state.groups.lastIndex,
                ) {
                    BasicComponent(
                        title = group.name,
                        summary = if (group.members.isEmpty()) {
                            stringResource(R.string.model_groups_empty_summary)
                        } else {
                            group.members.joinToString(" → ") { member -> modelLabel(member.modelId) }
                        },
                        startAction = {
                            IconButton(
                                onClick = {
                                    ModelGroupRepository.setActiveGroupId(if (isActive) null else group.id)
                                },
                            ) {
                                Icon(
                                    imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                    contentDescription = stringResource(R.string.model_groups_active_badge),
                                    tint = if (isActive) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        },
                        endActions = {
                            Row {
                                IconButton(
                                    onClick = {
                                        memberTargetGroupId = group.id
                                        activePickerTarget = ModelPickerTarget.GROUP_ADD_MEMBER
                                    },
                                ) {
                                    Icon(
                                        imageVector = MiuixIcons.Glass.Add,
                                        contentDescription = stringResource(R.string.model_groups_add),
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                IconButton(
                                    onClick = { ModelGroupRepository.deleteGroup(group.id) },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.action_delete),
                                        tint = MiuixTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                        onClick = {
                            memberTargetGroupId = group.id
                            activePickerTarget = ModelPickerTarget.GROUP_ADD_MEMBER
                        },
                    )
                }
            }
        }

        item(key = "groups_footer") {
            FooterHint(text = stringResource(R.string.settings_model_groups_summary))
        }
    }
}
