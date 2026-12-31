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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextAlign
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
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.SecurityCheck
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 当前对话绑定的 Antigravity ACP 电脑网关扩展控制器（Armor 与 billion-context 状态解耦消费）：
 * - Armor 胶囊与抽屉仅消费 `armor` 分支；
 * - 对话框原生上下文气泡（`ContextUsageStatsPopoverPopup`）仅消费 `bili` 分支。
 */
@Stable
internal class AcpSessionIntegrationsController(
    val provider: AntigravityAcpProviderSetting,
    val conversationId: String?,
    private val scope: CoroutineScope,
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

    val isArmorActive: Boolean
        get() = state?.armor?.let { it.online && it.activeMode.enabled } == true

    val isArmorToolInputActive: Boolean
        get() = state?.armor?.let { it.online && it.activeMode.enabled && it.activeMode.toolInput } == true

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
}

internal val LocalAcpSessionIntegrations =
    staticCompositionLocalOf<AcpSessionIntegrationsController?> { null }

@Composable
internal fun rememberAcpSessionIntegrations(
    provider: AntigravityAcpProviderSetting?,
    conversationId: String?,
    isStreaming: Boolean,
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
 * 底部输入栏左侧的纯 Armor 状态胶囊（与上下文压缩彻底分离）：
 * - 视觉规范与 [ThinkingEffortChip] 完全对齐（30dp 高度、CircleShape、0.5dp 描边、glassPress 触感）。
 * - 当开启「默认以工具消息发送」时显示 `Armor · 工具`，直观提示当前主输入框将走工具消息通道。
 */
@Composable
internal fun AcpArmorPillChip(
    controller: AcpSessionIntegrationsController,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    var showSheet by remember { mutableStateOf(false) }

    val armor = controller.state?.armor
    val armorOnline = armor?.online == true
    val armorActive = controller.isArmorActive
    val toolInputActive = controller.isArmorToolInputActive

    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val containerColor by animateColorAsState(
        targetValue = when {
            armorActive -> MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.18f else 0.11f)
            armorOnline -> MiuixTheme.colorScheme.surfaceContainerHighest.copy(alpha = if (isDark) 0.55f else 0.65f)
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "armor_pill_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            armorActive -> MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.42f else 0.30f)
            else -> MiuixTheme.colorScheme.outline.copy(alpha = if (isDark) 0.50f else 0.42f)
        },
        animationSpec = tween(160),
        label = "armor_pill_border",
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            armorActive -> MiuixTheme.colorScheme.primary
            armorOnline -> MiuixTheme.colorScheme.onSurface
            else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        },
        animationSpec = tween(160),
        label = "armor_pill_content",
    )

    val label = if (toolInputActive) {
        stringResource(R.string.acp_ext_pill_armor_tool)
    } else {
        stringResource(R.string.acp_ext_pill_armor)
    }
    val accessibilityLabel = stringResource(R.string.acp_ext_armor_pill_a11y, label)

    Row(
        modifier = modifier
            .height(30.dp)
            .glassPress(interactionSource = interactionSource)
            .clip(CircleShape)
            .background(containerColor, CircleShape)
            .border(0.5.dp, borderColor, CircleShape)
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
            .semantics { contentDescription = accessibilityLabel }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.SecurityCheck),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = contentColor,
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.sp,
                fontWeight = if (armorActive) FontWeight.Medium else FontWeight.Normal,
            ),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    AcpArmorBottomSheet(
        show = showSheet,
        controller = controller,
        onDismiss = { showSheet = false },
    )
}

/**
 * 独立纯净的 AntiGravity Armor 底部控制抽屉（Miuix Liquid Glass）：
 * - 视觉分层清晰：顶部精简状态栏 → 作用域切换 → 核心开关（总开关 + 默认工具消息发送）→ 整形规则 → 运行状态统计。
 * - 不混入 billion-context（上下文压缩归属输入框右侧原生上下文组件）。
 */
@Composable
internal fun AcpArmorBottomSheet(
    show: Boolean,
    controller: AcpSessionIntegrationsController,
    onDismiss: () -> Unit,
) {
    val state = controller.state
    val armor = state?.armor
    var scopeTab by rememberSaveable(controller.conversationId) {
        mutableIntStateOf(if (controller.canUseSessionScope) 0 else 1)
    }
    val sessionScoped = scopeTab == 0 && controller.canUseSessionScope

    val backdrop = currentGlassOverlayBackdrop()
    val appearance = LocalAppearanceSettings.current
    val density = LocalDensity.current
    val maxSheetHeight = with(density) { (LocalWindowInfo.current.containerSize.height * 0.84f).toDp() }
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f

    val armorOnline = armor?.online == true
    val displayedMode: AcpArmorMode = remember(armor, sessionScoped) {
        when {
            armor == null -> AcpArmorMode()
            sessionScoped -> armor.activeMode
            else -> armor.globalMode ?: armor.activeMode
        }
    }
    val controlsEnabled = armorOnline && !controller.isMutating
    val statusDotColor = when {
        armor == null -> StatusIdle
        !armor.online -> StatusError
        armor.activeMode.enabled -> StatusSuccess
        else -> StatusWarning
    }
    val statusText = when {
        controller.isLoading && state == null -> stringResource(R.string.acp_ext_loading)
        armor == null || !armor.online -> stringResource(R.string.acp_ext_armor_status_offline)
        armor.activeMode.enabled && armor.activeMode.toolInput ->
            stringResource(R.string.acp_ext_armor_status_active_tool)
        armor.activeMode.enabled -> stringResource(R.string.acp_ext_armor_status_active)
        else -> stringResource(R.string.acp_ext_armor_status_paused)
    }

    GlassBottomSheet(
        show = show,
        backdrop = backdrop,
        progressiveBlur = appearance.progressiveBlurEnabled,
        title = stringResource(R.string.acp_ext_armor_sheet_title),
        insideMargin = DpSize(0.dp, 0.dp),
        onDismissRequest = onDismiss,
        headerBottomContent = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusDotColor, CircleShape),
                    )
                    Text(
                        text = statusText,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (armor?.hasSessionOverride == true && controller.canUseSessionScope) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    colors.primary.copy(alpha = if (isDark) 0.18f else 0.10f),
                                    CircleShape,
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.acp_ext_armor_override_tag),
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.primary,
                                maxLines = 1,
                            )
                        }
                    }
                    IconButton(
                        onClick = controller::refresh,
                        enabled = !controller.isLoading,
                        minWidth = 30.dp,
                        minHeight = 30.dp,
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Refresh),
                            contentDescription = stringResource(R.string.acp_ext_action_refresh),
                            modifier = Modifier.size(16.dp),
                            tint = colors.onSurfaceVariantSummary,
                        )
                    }
                }
                controller.error?.let { errMsg ->
                    Text(
                        text = errMsg,
                        style = MiuixTheme.textStyles.footnote1,
                        color = StatusError,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp)
                .padding(top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!armorOnline && state != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = armor?.error ?: stringResource(R.string.acp_ext_armor_offline_hint),
                        style = MiuixTheme.textStyles.body2,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
            } else {
                // 作用域切换（仅在对话内显示）
                if (controller.canUseSessionScope) {
                    ArmorScopeSegmentedControl(
                        selectedIndex = scopeTab,
                        onSelect = { scopeTab = it },
                    )
                }

                // 卡片 1：核心开关（总开关 + 默认以工具消息发送）
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = stringResource(R.string.acp_ext_armor_enable_title),
                        summary = when {
                            sessionScoped && armor?.hasSessionOverride == true ->
                                stringResource(R.string.acp_ext_armor_scope_overridden)
                            sessionScoped ->
                                stringResource(R.string.acp_ext_armor_scope_following)
                            else ->
                                stringResource(R.string.acp_ext_armor_scope_global_summary)
                        },
                        checked = displayedMode.enabled,
                        enabled = controlsEnabled,
                        onCheckedChange = { checked ->
                            controller.updateArmorMode(sessionScoped = sessionScoped, enabled = checked)
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        thickness = 0.5.dp,
                        color = colors.dividerLine.copy(alpha = 0.6f),
                    )
                    SwitchPreference(
                        title = stringResource(R.string.acp_ext_armor_tool_input),
                        summary = stringResource(R.string.acp_ext_armor_tool_input_summary),
                        checked = displayedMode.toolInput,
                        enabled = controlsEnabled,
                        onCheckedChange = { checked ->
                            controller.updateArmorMode(sessionScoped = sessionScoped, toolInput = checked)
                        },
                    )
                }

                // 卡片 2：精细整形规则（视觉次级分组，整齐清爽）
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallTitle(
                        text = stringResource(R.string.acp_ext_armor_rules_section),
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    )
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SwitchPreference(
                            title = stringResource(R.string.acp_ext_armor_inject),
                            summary = stringResource(R.string.acp_ext_armor_inject_summary),
                            checked = displayedMode.inject,
                            enabled = controlsEnabled,
                            onCheckedChange = { checked ->
                                controller.updateArmorMode(sessionScoped = sessionScoped, inject = checked)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = colors.dividerLine.copy(alpha = 0.5f),
                        )
                        SwitchPreference(
                            title = stringResource(R.string.acp_ext_armor_policy),
                            summary = stringResource(R.string.acp_ext_armor_policy_summary),
                            checked = displayedMode.policy,
                            enabled = controlsEnabled,
                            onCheckedChange = { checked ->
                                controller.updateArmorMode(sessionScoped = sessionScoped, policy = checked)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = colors.dividerLine.copy(alpha = 0.5f),
                        )
                        SwitchPreference(
                            title = stringResource(R.string.acp_ext_armor_split_fork),
                            summary = stringResource(R.string.acp_ext_armor_split_fork_summary),
                            checked = displayedMode.splitForkSummary,
                            enabled = controlsEnabled,
                            onCheckedChange = { checked ->
                                controller.updateArmorMode(sessionScoped = sessionScoped, splitForkSummary = checked)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = colors.dividerLine.copy(alpha = 0.5f),
                        )
                        SwitchPreference(
                            title = stringResource(R.string.acp_ext_armor_trim_guidelines),
                            summary = stringResource(R.string.acp_ext_armor_trim_guidelines_summary),
                            checked = displayedMode.trimGuidelines,
                            enabled = controlsEnabled,
                            onCheckedChange = { checked ->
                                controller.updateArmorMode(sessionScoped = sessionScoped, trimGuidelines = checked)
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = colors.dividerLine.copy(alpha = 0.5f),
                        )
                        SwitchPreference(
                            title = stringResource(R.string.acp_ext_armor_rewrite),
                            summary = stringResource(R.string.acp_ext_armor_rewrite_summary),
                            checked = displayedMode.rewrite,
                            enabled = controlsEnabled,
                            onCheckedChange = { checked ->
                                controller.updateArmorMode(sessionScoped = sessionScoped, rewrite = checked)
                            },
                        )
                    }
                }

                // 恢复跟随全局（仅当当前会话存在独立覆盖时出现）
                if (sessionScoped && armor?.hasSessionOverride == true) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        BasicComponent(
                            title = stringResource(R.string.acp_ext_armor_clear_override),
                            summary = stringResource(R.string.acp_ext_armor_clear_override_summary),
                            enabled = !controller.isMutating,
                            startAction = {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Reset),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 12.dp)
                                        .size(18.dp),
                                    tint = colors.primary,
                                )
                            },
                            onClick = controller::clearArmorSessionOverride,
                        )
                    }
                }

                // 卡片 3：精简 4 列运行指标条
                armor?.stats?.let { stats ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmallTitle(
                            text = stringResource(R.string.acp_ext_armor_stats_section),
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        )
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                        ) {
                            ArmorMetricsBar(
                                items = listOf(
                                    stringResource(R.string.acp_ext_armor_stat_requests) to stats.requests.toString(),
                                    stringResource(R.string.acp_ext_armor_stat_shaped) to stats.shaped.toString(),
                                    stringResource(R.string.acp_ext_armor_stat_tool_inputs) to stats.toolInputs.toString(),
                                    stringResource(R.string.acp_ext_armor_stat_rules) to stats.rules.toString(),
                                ),
                            )
                        }
                    }
                }

                // 底部低调单行链路注脚（不抢主体视觉焦点）
                state?.chain?.takeIf(String::isNotBlank)?.let { chain ->
                    Text(
                        text = chain,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                        color = colors.onSurfaceVariantSummary.copy(alpha = 0.78f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArmorScopeSegmentedControl(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val trackColor = if (isDark) {
        colors.surfaceContainerHighest.copy(alpha = 0.65f)
    } else {
        colors.surfaceContainerHighest.copy(alpha = 0.85f)
    }
    val labels = listOf(
        stringResource(R.string.acp_ext_scope_session),
        stringResource(R.string.acp_ext_scope_global),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = trackColor, cornerRadius = 14.dp)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bgColor by animateColorAsState(
                targetValue = if (selected) colors.surface else Color.Transparent,
                animationSpec = tween(150),
                label = "armor_scope_tab_bg",
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) colors.onSurface else colors.onSurfaceVariantSummary,
                animationSpec = tween(150),
                label = "armor_scope_tab_text",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .squircleSurface(color = bgColor, cornerRadius = 11.dp)
                    .then(
                        if (selected) {
                            Modifier.squircleBorder(
                                width = 0.5.dp,
                                color = colors.outline.copy(alpha = if (isDark) 0.32f else 0.22f),
                                cornerRadius = 11.dp,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clickable(
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ArmorMetricsBar(
    items: List<Pair<String, String>>,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, (label, value) ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .fillMaxHeight(0.62f)
                        .background(colors.dividerLine.copy(alpha = 0.65f)),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.body1.copy(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 供应商详情页共享状态控制器：
 * 让 AntiGravity Armor 与 billion-context 两张独立配置卡共享同一次 `/v1/integrations/state` 请求。
 */
@Stable
internal class AcpProviderExtensionsState(
    val provider: AntigravityAcpProviderSetting,
    private val scope: CoroutineScope,
) {
    var state by mutableStateOf<AcpIntegrationsState?>(null)
        private set

    var isLoading by mutableStateOf(false)
        private set

    var isMutating by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    val isValidUrl: Boolean
        get() = ProviderUrls.isValidHttpBaseUrl(ProviderUrls.normalizeBaseUrl(provider.baseUrl))

    fun refresh() {
        if (!isValidUrl || isLoading) return
        scope.launch {
            isLoading = true
            AntigravityAcpIntegrationsClient.fetchState(provider)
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

    fun updateArmorGlobal(
        enabled: Boolean? = null,
        toolInput: Boolean? = null,
    ) {
        if (!isValidUrl || isMutating) return
        scope.launch {
            isMutating = true
            AntigravityAcpIntegrationsClient.updateArmorGlobalMode(
                provider = provider,
                enabled = enabled,
                toolInput = toolInput,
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
        if (!isValidUrl || isMutating) return
        scope.launch {
            isMutating = true
            AntigravityAcpIntegrationsClient.setBiliCompression(
                provider = provider,
                compressionEnabled = enabled,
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
}

@Composable
internal fun rememberAcpProviderExtensionsState(
    provider: AntigravityAcpProviderSetting,
): AcpProviderExtensionsState {
    val scope = rememberCoroutineScope()
    val holder = remember(provider.id, provider.baseUrl, provider.apiKey) {
        AcpProviderExtensionsState(provider = provider, scope = scope)
    }
    LaunchedEffect(holder) {
        holder.refresh()
    }
    return holder
}

/**
 * 供应商详情页：独立的 AntiGravity Armor 全局配置卡。
 */
@Composable
internal fun AcpProviderArmorCardContent(
    holder: AcpProviderExtensionsState,
    enabled: Boolean,
) {
    val armor = holder.state?.armor
    val armorMode = armor?.globalMode ?: armor?.activeMode
    val canToggle = enabled && holder.isValidUrl && armor?.online == true && !holder.isMutating

    SwitchPreference(
        title = stringResource(R.string.acp_ext_provider_armor_title),
        summary = when {
            !holder.isValidUrl -> stringResource(R.string.acp_ext_provider_invalid_url)
            armor == null -> stringResource(R.string.acp_ext_loading)
            !armor.online -> armor.error ?: stringResource(R.string.acp_ext_armor_offline_hint)
            else -> stringResource(
                R.string.acp_ext_provider_armor_summary,
                armor.stats?.rules ?: 0L,
                armor.stats?.shaped ?: 0L,
            )
        },
        checked = armorMode?.enabled == true,
        enabled = canToggle,
        onCheckedChange = { checked -> holder.updateArmorGlobal(enabled = checked) },
    )

    if (armor?.online == true) {
        SwitchPreference(
            title = stringResource(R.string.acp_ext_armor_tool_input),
            summary = stringResource(R.string.acp_ext_armor_tool_input_summary),
            checked = armorMode?.toolInput == true,
            enabled = canToggle,
            onCheckedChange = { checked -> holder.updateArmorGlobal(toolInput = checked) },
        )
    }

    BasicComponent(
        title = stringResource(R.string.acp_ext_provider_chain_title),
        summary = holder.error
            ?: holder.state?.chain?.takeIf(String::isNotBlank)
            ?: stringResource(
                if (holder.isLoading) R.string.acp_ext_loading else R.string.acp_ext_provider_tap_refresh,
            ),
        enabled = enabled && holder.isValidUrl && !holder.isLoading,
        onClick = holder::refresh,
    )
}

/**
 * 供应商详情页：独立的 billion-context 上下文压缩配置卡。
 */
@Composable
internal fun AcpProviderBiliCardContent(
    holder: AcpProviderExtensionsState,
    enabled: Boolean,
) {
    val bili = holder.state?.bili
    val canToggle = enabled && holder.isValidUrl && bili?.online == true && !holder.isMutating

    SwitchPreference(
        title = stringResource(R.string.acp_ext_bili_enable_title),
        summary = when {
            !holder.isValidUrl -> stringResource(R.string.acp_ext_provider_invalid_url)
            bili == null -> stringResource(R.string.acp_ext_loading)
            !bili.online -> bili.error ?: stringResource(R.string.acp_ext_bili_offline_hint)
            bili.compressionEnabled -> stringResource(
                R.string.acp_ext_provider_bili_summary_on,
                bili.version ?: "",
                formatCompactTokens(bili.global?.netSavedTotal ?: 0L),
            )
            else -> stringResource(R.string.acp_ext_bili_enable_summary_off)
        },
        checked = bili?.compressionEnabled == true,
        enabled = canToggle,
        onCheckedChange = holder::setBiliCompression,
    )

    bili?.global?.takeIf { bili.online }?.let { global ->
        BasicComponent(
            title = stringResource(R.string.acp_ext_provider_bili_stats_title),
            summary = stringResource(
                R.string.acp_ext_provider_bili_stats_summary,
                formatCompactTokens(global.netSavedTotal),
                String.format(Locale.US, "%.1f%%", global.hitPct),
                String.format(Locale.US, "$%.2f", global.savedUsdTotal),
            ),
            enabled = enabled && holder.isValidUrl && !holder.isLoading,
            onClick = holder::refresh,
        )
    }
}

internal fun formatCompactTokens(tokens: Long): String {
    val abs = kotlin.math.abs(tokens)
    return when {
        abs >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", tokens / 1_000_000_000.0)
        abs >= 1_000_000L -> String.format(Locale.US, "%.2fM", tokens / 1_000_000.0)
        abs >= 1_000L -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
        else -> tokens.toString()
    }
}
