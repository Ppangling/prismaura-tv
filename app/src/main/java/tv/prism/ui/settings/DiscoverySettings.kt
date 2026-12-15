package tv.prism.ui.settings

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import tv.prism.resolveEffectiveRadioSources
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedStateVersion
import tv.prism.supportsRadioSources
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberFocus

private data class RadioSourceChoice(
    val id: String,
    val label: String,
    val description: String,
    val plugin: Plugin? = null,
)

internal fun radioSourceChoices(activePlugins: List<Plugin>, plugins: Plugins): List<Plugin> =
    activePlugins
        .filter { it.supportsRadioSources() }
        .sortedByDescending { it.capabilities.dailyRecommend || it.capabilities.personalRadar }

internal fun radioSourceCapabilitySummary(plugin: Plugin, plugins: Plugins): String {
    val caps = plugin.capabilities
    val personalized = buildList {
        if (caps.dailyRecommend) add("每日推荐")
        if (caps.personalRadar) add("私人雷达")
    }
    val general = buildList {
        if (caps.recommendations) add("推荐歌单")
        if (caps.charts) add("排行榜")
    }
    val parts = (personalized + general).toMutableList()
    if (personalized.isNotEmpty()) {
        val eligibility = plugins.accountFeedEligibility(plugin)
        if (eligibility == AccountFeedEntryEligibility.NEEDS_LOGIN) {
            parts += "待登录"
        }
    }
    return parts.joinToString(" · ")
}

internal fun radioSourcesSummary(activePlugins: List<Plugin>, radioSourceIds: Set<String>): String {
    val capable = activePlugins.filter { it.supportsRadioSources() }
    if (capable.isEmpty()) return "暂无可用音源"
    val effective = resolveEffectiveRadioSources(radioSourceIds, activePlugins)
    return when (effective.size) {
        0 -> "全部音源"
        1 -> capable.firstOrNull { it.id in effective }?.displayName ?: "已选 1 个音源"
        else -> "已选 ${effective.size} 个音源"
    }
}

@Composable
internal fun DiscoverySettings(
    activePlugins: List<Plugin>,
    plugins: Plugins,
    recommendationPluginId: String,
    chartPluginId: String,
    radioSourceIds: Set<String>,
    homeShelfHidden: Set<String>,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
    onToggleShelf: (String) -> Unit,
) {
    SettingsCategoryBanner(
        title = "首页布局",
        subtitle = "配置推荐歌单、排行榜、极光电台音源与首页展示栏目",
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )
    SettingsCard("内容来源") {
        val recOptions = activePlugins.filter { it.capabilities.recommendations }
        SettingsChoiceRow(
            "推荐歌单音源",
            recOptions.map { it.id to it.displayName },
            recOptions.firstOrNull { it.id == recommendationPluginId }?.id ?: recOptions.firstOrNull()?.id.orEmpty(),
            { updatePreference("recommendationSource", it) },
            Modifier.focusAnchor(entry).then(entryEdge).rememberFocus(bodyFocusMemory),
            optionIcon = { option ->
                recOptions.firstOrNull { it.id == option.first }?.let { PlatformIcon(it.platform, Modifier.size(22.dp)) }
            },
        )
        SettingsDivider()
        val chartOptions = activePlugins.filter { it.capabilities.charts }
        SettingsChoiceRow(
            "排行榜音源",
            chartOptions.map { it.id to it.displayName },
            chartOptions.firstOrNull { it.id == chartPluginId }?.id ?: chartOptions.firstOrNull()?.id.orEmpty(),
            { updatePreference("chartSource", it) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            optionIcon = { option ->
                chartOptions.firstOrNull { it.id == option.first }?.let { PlatformIcon(it.platform, Modifier.size(22.dp)) }
            },
        )
        SettingsDivider()
        RadioSourcesChoiceRow(
            activePlugins = activePlugins,
            plugins = plugins,
            radioSourceIds = radioSourceIds,
            entry = entry,
            edgeToRail = edgeToRail,
            bodyFocusMemory = bodyFocusMemory,
            onUpdateRadioSources = { next ->
                updatePreference("radioSources", next.joinToString(","))
            },
        )
    }
    val shelfOptions = tv.prism.ui.home.homeSectionOptions
    SettingsCard("首页栏目", "已显示 ${shelfOptions.count { it.first !in homeShelfHidden }} / ${shelfOptions.size}") {
        shelfOptions.forEachIndexed { index, (id, label) ->
            if (index > 0) SettingsDivider()
            PrismSwitchRow(
                label = label,
                checked = id !in homeShelfHidden,
                onCheckedChange = { onToggleShelf(id) },
                modifier = edgeToRail.rememberFocus(bodyFocusMemory),
                description = if (id == "frequent") "收录近四周播放至少两次的歌曲" else null,
            )
        }
    }
}

@Composable
private fun RadioSourcesChoiceRow(
    activePlugins: List<Plugin>,
    plugins: Plugins,
    radioSourceIds: Set<String>,
    entry: FocusAnchor,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onUpdateRadioSources: (Set<String>) -> Unit,
) {
    val c = LocalPrismColors.current
    val feedStateVersion by plugins.accountFeedStateVersion().collectAsState()
    val radioPlugins = remember(activePlugins) { radioSourceChoices(activePlugins, plugins) }
    val effectiveSelected = remember(radioSourceIds, activePlugins) {
        resolveEffectiveRadioSources(radioSourceIds, activePlugins)
    }
    val singleSelectedPlugin = remember(effectiveSelected, radioPlugins) {
        if (effectiveSelected.size == 1) radioPlugins.firstOrNull { it.id in effectiveSelected } else null
    }
    val choices = remember(radioPlugins, feedStateVersion) {
        if (radioPlugins.isEmpty()) {
            emptyList()
        } else {
            buildList {
                add(
                    RadioSourceChoice(
                        id = "",
                        label = "全部参与（默认）",
                        description = "混合所有已启用音源的日推、雷达与推荐内容",
                    ),
                )
                radioPlugins.forEach { plugin ->
                    add(
                        RadioSourceChoice(
                            id = plugin.id,
                            label = plugin.displayName,
                            description = radioSourceCapabilitySummary(plugin, plugins),
                            plugin = plugin,
                        ),
                    )
                }
            }
        }
    }
    val summary = radioSourcesSummary(activePlugins, radioSourceIds)
    var open by remember { mutableStateOf(false) }
    val trigger = remember { FocusRequester() }
    SettingsRow(
        label = "极光电台音源",
        description = "指定参与极光电台选歌的音源；默认全部参与，不限制本机熟悉曲目",
        modifier = edgeToRail.focusRequester(trigger).rememberFocus(bodyFocusMemory),
        onActivate = { if (choices.isNotEmpty()) open = true },
    ) {
        val motion = LocalAuraMotion.current
        val tier = LocalAuraVisualTier.current
        val chevDeg by animateFloatAsState(
            if (open) 180f else 0f,
            tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 200, easing = FastOutSlowInEasing),
            label = "radio sources chevron",
        )
        var anchor by remember { mutableStateOf(Rect.Zero) }
        Box(Modifier.onGloballyPositioned { anchor = it.boundsInWindow() }) {
            SettingsButton(
                label = summary,
                onClick = { if (choices.isNotEmpty()) open = true },
                passive = true,
                trailingIcon = "chev",
                trailingRotation = chevDeg,
                leading = singleSelectedPlugin?.let { plugin ->
                    { PlatformIcon(plugin.platform, Modifier.size(20.dp)) }
                },
            )
            if (open) {
                ChoicePopup(
                    options = choices,
                    selectedIndex = 0,
                    label = { it.label },
                    description = { it.description },
                    checked = { choice ->
                        if (choice.id.isEmpty()) effectiveSelected.isEmpty()
                        else choice.id in effectiveSelected
                    },
                    onSelect = { choice ->
                        val next = if (choice.id.isEmpty()) {
                            emptySet()
                        } else if (choice.id in effectiveSelected) {
                            effectiveSelected - choice.id
                        } else {
                            effectiveSelected + choice.id
                        }
                        onUpdateRadioSources(next)
                    },
                    onDismiss = { open = false },
                    icon = { choice ->
                        val plugin = choice.plugin
                        if (plugin != null) {
                            PlatformIcon(plugin.platform, Modifier.size(22.dp))
                        } else {
                            Glyph("radio", Modifier.size(20.dp), c.accent)
                        }
                    },
                    anchor = anchor,
                    title = "极光电台音源",
                )
            }
        }
    }
    RestoreFocusAfterDialog(
        open = open,
        origin = trigger,
        fallback = { entry.requester },
        enabled = LocalShellTabActive.current,
    )
}
