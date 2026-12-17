package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.model.provider.acp.AcpArmorMode
import io.github.mangi.eta.agent.model.provider.acp.AcpIntegrationsState
import io.github.mangi.eta.agent.model.provider.acp.AntigravityAcpIntegrationsClient
import io.github.mangi.eta.data.model.AntigravityAcpProviderSetting
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusIdle
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Router
import top.yukonga.miuix.kmp.icon.symbol.Security2
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 当前对话绑定的 Antigravity ACP 电脑网关扩展控制器（Armor + billion-context）。
 *
 * 仅在当前选中供应商为 [AntigravityAcpProviderSetting] 时非空；
 * 通过 [LocalAcpSessionIntegrations] 向下提供给底部输入栏胶囊与上下文统计气泡。
 */
@Stable
internal class AcpSessionIntegrationsController(
    val provider: AntigravityAcpProviderSetting,
    val conversationId: String?,
    private val scope: CoroutineScope,
    private val onSubmitPrompt: (String) -> Unit,
) {
    var state by mutableStateOf<AcpIntegrationsState?>(null)
        private set

    var isLoading by mutableStateOf(false)
        private set

    var isMutating by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    val canUseSessionScope: Boolean
        get() = !conversationId.isNullOrBlank()

    val isConfigured: Boolean
        get() = ProviderUrls.isValidHttpBaseUrl(ProviderUrls.normalizeBaseUrl(provider.baseUrl))

    fun refresh() {
        if (!isConfigured || isLoading) return
        scope.launch {
            isLoading = true
            AntigravityAcpIntegrationsClient.fetchState(provider, conversationId)
                .onSuccess {
                    state = it
                    error = null
                }
                .onFailure {
                    error = it.message ?: it.javaClass.simpleName
                }
            isLoading = false
        }
    }

    fun updateArmorMode(
        sessionScoped: Boolean,
        enabled: Boolean? = null,
        inject: Boolean? = null,
        policy: Boolean? = null,
        rewrite: Boolean? = null,
        splitForkSummary: Boolean? = null,
        trimGuidelines: Boolean? = null,
        toolInput: Boolean? = null,
    ) {
        if (!isConfigured || isMutating) return
        scope.launch {
            isMutating = true
            val result = if (sessionScoped && !conversationId.isNullOrBlank()) {
                AntigravityAcpIntegrationsClient.updateArmorSessionScope(
                    provider = provider,
                    etaSessionId = conversationId,
                    enabled = enabled,
                    inject = inject,
                    policy = policy,
                    rewrite = rewrite,
                    splitForkSummary = splitForkSummary,
                    trimGuidelines = trimGuidelines,
                    toolInput = toolInput,
                )
            } else {
                AntigravityAcpIntegrationsClient.updateArmorGlobalMode(
                    provider = provider,
                    etaSessionId = conversationId,
                    enabled = enabled,
                    inject = inject,
                    policy = policy,
                    rewrite = rewrite,
                    splitForkSummary = splitForkSummary,
                    trimGuidelines = trimGuidelines,
                    toolInput = toolInput,
                )
            }
            result
                .onSuccess {
                    state = it
                    error = null
                }
                .onFailure {
                    error = it.message ?: it.javaClass.simpleName
                }
            isMutating = false
        }
    }

    fun clearArmorSessionOverride() {
        val sid = conversationId?.takeIf(String::isNotBlank) ?: return
        if (!isConfigured || isMutating) return
        scope.launch {
            isMutating = true
            AntigravityAcpIntegrationsClient.updateArmorSessionScope(
                provider = provider,
                etaSessionId = sid,
                clear = true,
            )
                .onSuccess {
                    state = it
                    error = null
                }
                .onFailure {
                    error = it.message ?: it.javaClass.simpleName
                }
            isMutating = false
        }
    }

    fun setBiliCompression(enabled: Boolean) {
        if (!isConfigured || isMutating) return
        scope.launch {
            isMutating = true
            AntigravityAcpIntegrationsClient.setBiliCompression(
                provider = provider,
                compressionEnabled = enabled,
                etaSessionId = conversationId,
            )
                .onSuccess {
                    state = it
                    error = null
                }
                .onFailure {
                    error = it.message ?: it.javaClass.simpleName
                }
            isMutating = false
        }
    }

    fun sendViaArmorInbox(
        text: String,
        onDelivered: () -> Unit,
    ) {
        val trimmed = text.trim()
        if (!isConfigured || isMutating || trimmed.isEmpty()) return
        scope.launch {
            isMutating = true
            AntigravityAcpIntegrationsClient.writeArmorInbox(
                provider = provider,
                text = trimmed,
                hint = conversationId,
                etaSessionId = conversationId,
            )
                .onSuccess { inbox ->
                    error = null
                    onDelivered()
                    onSubmitPrompt(inbox.prompt)
                }
                .onFailure {
                    error = it.message ?: it.javaClass.simpleName
                }
            isMutating = false
        }
    }
}

internal val LocalAcpSessionIntegrations =
    staticCompositionLocalOf<AcpSessionIntegrationsController?> { null }

@Composable
internal fun rememberAcpSessionIntegrations(
    provider: AntigravityAcpProviderSetting?,
    conversationId: String?,
    isStreaming: Boolean,
    onSubmitPrompt: (String) -> Unit,
): AcpSessionIntegrationsController? {
    val scope = rememberCoroutineScope()
    val controller = remember(
        provider?.id,
        provider?.baseUrl,
        provider?.apiKey,
        conversationId,
    ) {
        provider?.let {
            AcpSessionIntegrationsController(
                provider = it,
                conversationId = conversationId,
                scope = scope,
                onSubmitPrompt = onSubmitPrompt,
            )
        }
    }

    LaunchedEffect(controller) {
        controller?.refresh()
    }

    var wasStreaming by remember(controller) { mutableStateOf(isStreaming) }
    LaunchedEffect(controller, isStreaming) {
        if (wasStreaming && !isStreaming) {
            controller?.refresh()
        }
        wasStreaming = isStreaming
    }

    return controller
}

/**
 * 底部输入框操作栏的 ACP 网关扩展胶囊按钮：
 * 视觉参数与 [ThinkingEffortChip] 完全对齐（30dp 高度、CircleShape、0.5dp 描边、glassPress 触感）。
 */
@Composable
internal fun AcpGatewayPillChip(
    controller: AcpSessionIntegrationsController,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val haptic = LocalHapticFeedback.current
    val state = controller.state
    val armorOnline = state?.armor?.online == true
    val armorActive = armorOnline && state?.armor?.activeMode?.enabled == true
    val biliOnline = state?.bili?.online == true
    val biliActive = biliOnline && state?.bili?.compressionEnabled == true
    val anyActive = armorActive || biliActive

    var showSheet by remember { mutableStateOf(false) }

    val ink = colors.onSurface.copy(alpha = 1f)
    val contentColor by animateColorAsState(
        targetValue = when {
            armorActive -> colors.primary
            biliActive -> colors.primary.copy(alpha = if (isDark) 0.88f else 0.84f)
            else -> ink.copy(alpha = if (isDark) 0.58f else 0.54f)
        },
        animationSpec = tween(durationMillis = 160),
        label = "acp_chip_content",
    )
    val bgColor by animateColorAsState(
        targetValue = if (anyActive) {
            colors.primary.copy(alpha = if (isDark) 0.18f else 0.10f)
        } else {
            ink.copy(alpha = if (isDark) 0.06f else 0.038f)
        },
        animationSpec = tween(durationMillis = 160),
        label = "acp_chip_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (anyActive) {
            colors.primary.copy(alpha = if (isDark) 0.30f else 0.22f)
        } else {
            ink.copy(alpha = if (isDark) 0.10f else 0.065f)
        },
        animationSpec = tween(durationMillis = 160),
        label = "acp_chip_border",
    )

    val chipLabel = when {
        state == null -> stringResource(R.string.acp_ext_chip_offline)
        armorActive -> stringResource(R.string.acp_ext_chip_armor)
        biliActive -> stringResource(R.string.acp_ext_chip_bili)
        armorOnline || biliOnline -> stringResource(R.string.acp_ext_chip_direct)
        else -> stringResource(R.string.acp_ext_chip_offline)
    }
    val chipIcon = if (armorActive || !biliActive) {
        MiuixIcons.Symbol.Security2
    } else {
        MiuixIcons.Symbol.Compress
    }
    val desc = stringResource(R.string.acp_ext_chip_desc)
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .heightIn(min = 30.dp)
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .border(0.5.dp, borderColor, CircleShape)
            .glassPress(interactionSource, enabled = true)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    controller.refresh()
                    showSheet = true
                },
            )
            .semantics { contentDescription = desc }
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(chipIcon),
            contentDescription = null,
            modifier = Modifier.size(14.5.dp),
            tint = contentColor,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = chipLabel,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = contentColor,
            maxLines = 1,
            softWrap = false,
        )
        if (armorActive && biliActive) {
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(StatusSuccess, CircleShape),
            )
        }
    }

    AcpIntegrationsBottomSheet(
        show = showSheet,
        controller = controller,
        isStreaming = isStreaming,
        onDismiss = { showSheet = false },
    )
}

/**
 * 原生 Miuix Liquid Glass 底部抽屉：
 * 统一承载 AntiGravity Armor 开关、一次性信箱投递与 billion-context 压缩控制及统计。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AcpIntegrationsBottomSheet(
    show: Boolean,
    controller: AcpSessionIntegrationsController,
    isStreaming: Boolean,
    onDismiss: () -> Unit,
) {
    val state = controller.state
    var scopeTab by rememberSaveable(controller.conversationId) {
        mutableIntStateOf(if (controller.canUseSessionScope) 0 else 1)
    }
    val sessionScoped = scopeTab == 0 && controller.canUseSessionScope
    val inboxState = rememberTextFieldState()

    val density = LocalDensity.current
    val maxSheetHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.80f

    GlassBottomSheet(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
        title = stringResource(R.string.acp_ext_sheet_title),
        insideMargin = DpSize(0.dp, 0.dp),
        headerBottomContent = {
            AcpIntegrationsSheetHeader(
                state = state,
                isLoading = controller.isLoading,
                error = controller.error,
                onRefresh = controller::refresh,
            )
        },
        onDismissRequest = onDismiss,
    ) { innerPadding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(scrollState)
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            // Section 1: AntiGravity Armor
            SmallTitle(text = stringResource(R.string.acp_ext_armor_section))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                val armor = state?.armor
                val armorOnline = armor?.online == true
                val displayedMode: AcpArmorMode = if (sessionScoped) {
                    armor?.effectiveMode ?: armor?.globalMode ?: AcpArmorMode()
                } else {
                    armor?.globalMode ?: AcpArmorMode()
                }
                val controlsEnabled = armorOnline && !controller.isMutating

                if (controller.canUseSessionScope) {
                    AcpScopeSegmentToggle(
                        selectedIndex = scopeTab,
                        labels = listOf(
                            stringResource(R.string.acp_ext_armor_scope_session),
                            stringResource(R.string.acp_ext_armor_scope_global),
                        ),
                        onSelect = { scopeTab = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp),
                    )
                }

                val enableSummary = when {
                    !armorOnline -> armor?.error ?: stringResource(R.string.acp_ext_status_offline)
                    sessionScoped && armor.hasSessionOverride ->
                        stringResource(R.string.acp_ext_armor_enable_summary_override)
                    sessionScoped ->
                        stringResource(R.string.acp_ext_armor_enable_summary_inherit)
                    else ->
                        stringResource(R.string.acp_ext_armor_enable_summary_global)
                }

                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_enable_title),
                    summary = enableSummary,
                    checked = displayedMode.enabled,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, enabled = checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_inject_title),
                    summary = stringResource(R.string.acp_ext_armor_inject_summary),
                    checked = displayedMode.inject,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, inject = checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_policy_title),
                    summary = stringResource(R.string.acp_ext_armor_policy_summary),
                    checked = displayedMode.policy,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, policy = checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_rewrite_title),
                    summary = stringResource(R.string.acp_ext_armor_rewrite_summary),
                    checked = displayedMode.rewrite,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, rewrite = checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_split_fork_title),
                    summary = stringResource(R.string.acp_ext_armor_split_fork_summary),
                    checked = displayedMode.splitForkSummary,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, splitForkSummary = checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_trim_title),
                    summary = stringResource(R.string.acp_ext_armor_trim_summary),
                    checked = displayedMode.trimGuidelines,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, trimGuidelines = checked)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_armor_tool_input_title),
                    summary = stringResource(R.string.acp_ext_armor_tool_input_summary),
                    checked = displayedMode.toolInput,
                    enabled = controlsEnabled,
                    onCheckedChange = { checked ->
                        controller.updateArmorMode(sessionScoped = sessionScoped, toolInput = checked)
                    },
                )

                if (sessionScoped && armor?.hasSessionOverride == true) {
                    BasicComponent(
                        title = stringResource(R.string.acp_ext_armor_clear_override),
                        summary = stringResource(R.string.acp_ext_armor_clear_override_summary),
                        enabled = controlsEnabled,
                        startAction = {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Reset),
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(end = 12.dp)
                                    .size(20.dp),
                                tint = MiuixTheme.colorScheme.primary,
                            )
                        },
                        onClick = controller::clearArmorSessionOverride,
                    )
                }

                armor?.stats?.let { stats ->
                    AcpMetricGridRow(
                        items = listOf(
                            stringResource(R.string.acp_ext_armor_stat_requests) to formatCompactCount(stats.requests),
                            stringResource(R.string.acp_ext_armor_stat_shaped) to formatCompactCount(stats.shaped),
                            stringResource(R.string.acp_ext_armor_stat_rules) to stats.rules.toString(),
                            stringResource(R.string.acp_ext_armor_stat_inbox) to stats.inboxCount.toString(),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
                    )
                }
            }

            // Section 2: One-Shot Armor Tool Input Inbox
            if (state?.armor?.online == true) {
                Spacer(modifier = Modifier.height(6.dp))
                SmallTitle(text = stringResource(R.string.acp_ext_inbox_section))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TextField(
                            state = inboxState,
                            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 6),
                            label = stringResource(R.string.acp_ext_inbox_placeholder),
                            useLabelAsPlaceholder = true,
                            enabled = !controller.isMutating && !isStreaming,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = stringResource(R.string.acp_ext_inbox_hint),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        val canSendInbox = !controller.isMutating &&
                            !isStreaming &&
                            inboxState.text.toString().isNotBlank()
                        TextButton(
                            text = stringResource(
                                if (controller.isMutating) R.string.acp_ext_inbox_sending else R.string.acp_ext_inbox_send,
                            ),
                            enabled = canSendInbox,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = {
                                val text = inboxState.text.toString()
                                controller.sendViaArmorInbox(text) {
                                    inboxState.clearText()
                                    onDismiss()
                                }
                            },
                        )
                    }
                }
            }

            // Section 3: billion-context Compression
            Spacer(modifier = Modifier.height(6.dp))
            SmallTitle(text = stringResource(R.string.acp_ext_bili_section))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                val bili = state?.bili
                val biliOnline = bili?.online == true
                SwitchPreference(
                    title = stringResource(R.string.acp_ext_bili_enable_title),
                    summary = when {
                        !biliOnline -> bili?.error ?: stringResource(R.string.acp_ext_status_offline)
                        bili.compressionEnabled -> stringResource(R.string.acp_ext_bili_enable_summary_on)
                        else -> stringResource(R.string.acp_ext_bili_enable_summary_off)
                    },
                    checked = bili?.compressionEnabled == true,
                    enabled = biliOnline && !controller.isMutating,
                    onCheckedChange = controller::setBiliCompression,
                )

                bili?.session?.let { session ->
                    AcpTelemetryBlock(
                        title = stringResource(R.string.acp_ext_bili_session_title),
                        rows = buildList {
                            if (session.contextTokens > 0L || session.contextWindow > 0L) {
                                val windowText = if (session.contextWindow > 0L) {
                                    "${formatCompactTokens(session.contextTokens)} / ${formatCompactTokens(session.contextWindow)}"
                                } else {
                                    formatCompactTokens(session.contextTokens)
                                }
                                add(stringResource(R.string.acp_ext_bili_stat_context) to windowText)
                            }
                            add(
                                stringResource(R.string.acp_ext_bili_stat_saved) to
                                    "${formatCompactTokens(session.tokensSaved.coerceAtLeast(session.netSaved))} tok",
                            )
                            add(
                                stringResource(R.string.acp_ext_bili_stat_blocks) to
                                    stringResource(
                                        R.string.acp_ext_bili_stat_blocks_value,
                                        session.activeBlocks,
                                        session.archivedBlocks,
                                        session.foldCount,
                                    ),
                            )
                            if (session.inputTokens > 0L) {
                                add(
                                    stringResource(R.string.acp_ext_bili_stat_cache_hit) to
                                        String.format(Locale.US, "%.1f%%", session.cacheHitPct),
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
                    )
                }

                bili?.global?.let { global ->
                    AcpTelemetryBlock(
                        title = stringResource(R.string.acp_ext_bili_global_title),
                        rows = listOf(
                            stringResource(R.string.acp_ext_bili_stat_global_saved) to
                                "${formatCompactTokens(global.netSavedTotal)} tok",
                            stringResource(R.string.acp_ext_bili_stat_global_folds) to
                                "${formatCompactCount(global.foldsTotal)} (${formatCompactCount(global.blocks)})",
                            stringResource(R.string.acp_ext_bili_stat_cache_hit) to
                                String.format(Locale.US, "%.1f%%", global.hitPct),
                            stringResource(R.string.acp_ext_bili_stat_global_usd) to
                                String.format(Locale.US, "$%.2f", global.savedUsdTotal),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AcpIntegrationsSheetHeader(
    state: AcpIntegrationsState?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AcpStatusPill(
                    label = "Armor",
                    online = state?.armor?.online == true,
                    active = state?.armor?.online == true && state.armor.activeMode.enabled,
                )
                val biliLabel = buildString {
                    append("billion-context")
                    state?.bili?.version?.let { append(" v").append(it) }
                }
                AcpStatusPill(
                    label = biliLabel,
                    online = state?.bili?.online == true,
                    active = state?.bili?.online == true && state.bili.compressionEnabled,
                )
            }
            IconButton(
                onClick = onRefresh,
                enabled = !isLoading,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                    contentDescription = stringResource(R.string.acp_ext_refresh_desc),
                    modifier = Modifier.size(18.dp),
                    tint = colors.onSurfaceVariantActions,
                )
            }
        }

        if (!state?.chain.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(
                        color = colors.surfaceVariant.copy(alpha = 0.55f),
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Router),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = colors.onSurfaceVariantSummary,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${stringResource(R.string.acp_ext_chain_label)} · ${state?.chain.orEmpty()}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!error.isNullOrBlank()) {
            Text(
                text = error,
                style = MiuixTheme.textStyles.footnote2,
                color = StatusError,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AcpStatusPill(
    label: String,
    online: Boolean,
    active: Boolean,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val dotColor = when {
        !online -> StatusIdle
        active -> StatusSuccess
        else -> StatusWarning
    }
    val bgColor = when {
        !online -> colors.surfaceVariant.copy(alpha = if (isDark) 0.55f else 0.70f)
        active -> StatusSuccess.copy(alpha = if (isDark) 0.16f else 0.11f)
        else -> StatusWarning.copy(alpha = if (isDark) 0.16f else 0.11f)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor, CircleShape),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
            color = colors.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun AcpScopeSegmentToggle(
    selectedIndex: Int,
    labels: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    Row(
        modifier = modifier
            .squircleSurface(
                color = colors.surfaceVariant.copy(alpha = if (isDark) 0.50f else 0.72f),
                cornerRadius = 12.dp,
            )
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) colors.surface else Color.Transparent,
                animationSpec = tween(150),
                label = "scope_tab_bg",
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) colors.primary else colors.onSurfaceVariantSummary,
                animationSpec = tween(150),
                label = "scope_tab_text",
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .squircleSurface(color = bg, cornerRadius = 9.dp)
                    .then(
                        if (selected) {
                            Modifier.squircleBorder(
                                width = 0.5.dp,
                                color = colors.outline.copy(alpha = if (isDark) 0.25f else 0.18f),
                                cornerRadius = 9.dp,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .padding(vertical = 7.dp),
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = textColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun AcpMetricGridRow(
    items: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    Row(
        modifier = modifier
            .squircleSurface(
                color = colors.surfaceVariant.copy(alpha = if (isDark) 0.40f else 0.55f),
                cornerRadius = 12.dp,
            )
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        items.forEach { (label, value) ->
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AcpTelemetryBlock(
    title: String,
    rows: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    Column(
        modifier = modifier
            .squircleSurface(
                color = colors.surfaceVariant.copy(alpha = if (isDark) 0.38f else 0.52f),
                cornerRadius = 12.dp,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurfaceVariantSummary,
        )
        rows.forEach { (label, value) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 供应商详情页中的 Antigravity ACP 电脑网关扩展配置卡（Miuix Card + SwitchPreference + BasicComponent）。
 */
@Composable
internal fun AcpProviderExtensionsCardContent(
    provider: AntigravityAcpProviderSetting,
    enabled: Boolean,
) {
    val scope = rememberCoroutineScope()
    val validUrl = remember(provider.baseUrl) {
        ProviderUrls.isValidHttpBaseUrl(ProviderUrls.normalizeBaseUrl(provider.baseUrl))
    }
    var state by remember(provider.id, provider.baseUrl, provider.apiKey) {
        mutableStateOf<AcpIntegrationsState?>(null)
    }
    var isLoading by remember { mutableStateOf(false) }
    var isMutating by remember { mutableStateOf(false) }
    var error by remember(provider.id, provider.baseUrl, provider.apiKey) {
        mutableStateOf<String?>(null)
    }

    fun reload() {
        if (!validUrl || isLoading) return
        scope.launch {
            isLoading = true
            AntigravityAcpIntegrationsClient.fetchState(provider, etaSessionId = null)
                .onSuccess {
                    state = it
                    error = null
                }
                .onFailure {
                    error = it.message ?: it.javaClass.simpleName
                }
            isLoading = false
        }
    }

    LaunchedEffect(provider.id, provider.baseUrl, provider.apiKey, validUrl) {
        if (validUrl) reload()
    }

    if (!validUrl) {
        BasicComponent(
            title = stringResource(R.string.acp_ext_chain_label),
            summary = stringResource(R.string.acp_ext_provider_unavailable),
            enabled = false,
        )
        return
    }

    val current = state
    val chainSummary = when {
        isLoading && current == null -> stringResource(R.string.acp_ext_provider_loading)
        !error.isNullOrBlank() -> error
        !current?.chain.isNullOrBlank() -> current?.chain
        else -> stringResource(R.string.acp_ext_status_offline)
    }
    BasicComponent(
        title = stringResource(R.string.acp_ext_chain_label),
        summary = chainSummary,
        enabled = enabled && !isLoading,
        onClick = { reload() },
    )

    val armorOnline = current?.armor?.online == true
    val armorGlobal = current?.armor?.globalMode
    SwitchPreference(
        title = stringResource(R.string.acp_ext_armor_enable_title),
        summary = when {
            !armorOnline -> current?.armor?.error ?: stringResource(R.string.acp_ext_status_offline)
            else -> {
                val rules = current?.armor?.stats?.rules ?: 0L
                val shaped = current?.armor?.stats?.shaped ?: 0L
                "${stringResource(R.string.acp_ext_armor_scope_global)} · " +
                    "${stringResource(R.string.acp_ext_armor_stat_rules)} $rules · " +
                    "${stringResource(R.string.acp_ext_armor_stat_shaped)} ${formatCompactCount(shaped)}"
            }
        },
        checked = armorGlobal?.enabled == true,
        enabled = enabled && armorOnline && !isMutating,
        onCheckedChange = { checked ->
            scope.launch {
                isMutating = true
                AntigravityAcpIntegrationsClient.updateArmorGlobalMode(
                    provider = provider,
                    enabled = checked,
                )
                    .onSuccess {
                        state = it
                        error = null
                    }
                    .onFailure { error = it.message ?: it.javaClass.simpleName }
                isMutating = false
            }
        },
    )

    val biliOnline = current?.bili?.online == true
    val biliVer = current?.bili?.version?.let { "v$it" }.orEmpty()
    val biliSummary = when {
        !biliOnline -> current?.bili?.error ?: stringResource(R.string.acp_ext_status_offline)
        else -> {
            val saved = current?.bili?.global?.netSavedTotal ?: 0L
            val hit = current?.bili?.global?.hitPct ?: 0.0
            val modeText = stringResource(
                if (current?.bili?.compressionEnabled == true) {
                    R.string.acp_ext_bili_popover_mode_active
                } else {
                    R.string.acp_ext_bili_popover_mode_passthrough
                },
            )
            buildString {
                if (biliVer.isNotEmpty()) append(biliVer).append(" · ")
                append(modeText)
                if (saved > 0L) {
                    append(" · ")
                    append(formatCompactTokens(saved))
                    append(" tok")
                }
                if (hit > 0.0) {
                    append(" · ")
                    append(String.format(Locale.US, "%.1f%%", hit))
                }
            }
        }
    }
    SwitchPreference(
        title = stringResource(R.string.acp_ext_bili_enable_title),
        summary = biliSummary,
        checked = current?.bili?.compressionEnabled == true,
        enabled = enabled && biliOnline && !isMutating,
        onCheckedChange = { checked ->
            scope.launch {
                isMutating = true
                AntigravityAcpIntegrationsClient.setBiliCompression(
                    provider = provider,
                    compressionEnabled = checked,
                )
                    .onSuccess {
                        state = it
                        error = null
                    }
                    .onFailure { error = it.message ?: it.javaClass.simpleName }
                isMutating = false
            }
        },
    )

    BasicComponent(
        title = stringResource(R.string.acp_ext_provider_refresh),
        enabled = enabled && !isLoading && !isMutating,
        onClick = { reload() },
    )
}

internal fun formatCompactTokens(tokens: Long): String {
    val abs = kotlin.math.abs(tokens)
    val sign = if (tokens < 0L) "-" else ""
    return when {
        abs >= 1_000_000_000L -> String.format(Locale.US, "%s%.2fB", sign, abs / 1_000_000_000.0)
        abs >= 1_000_000L -> String.format(Locale.US, "%s%.2fM", sign, abs / 1_000_000.0)
        abs >= 10_000L -> String.format(Locale.US, "%s%.1fK", sign, abs / 1_000.0)
        abs >= 1_000L -> String.format(Locale.US, "%s%.2fK", sign, abs / 1_000.0)
        else -> "$sign$abs"
    }
}

private fun formatCompactCount(count: Long): String = when {
    count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
    count >= 10_000L -> String.format(Locale.US, "%.1fK", count / 1_000.0)
    else -> count.toString()
}
