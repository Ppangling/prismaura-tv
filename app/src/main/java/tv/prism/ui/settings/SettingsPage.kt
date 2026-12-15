package tv.prism.ui.settings

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.prism.BuildConfig
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.playback.GalleryStyle
import tv.prism.ui.playback.LYRIC_HEADING_HINT
import tv.prism.ui.playback.lyricFontLevels
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.AuraGalleryStyleCard
import tv.prism.ui.widgets.AuraThemeCard
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRailItem
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismColors
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.viewportScrollFade
import tv.prism.updates.AppUpdateState

/** Actual horizontal width available to the right-hand Settings detail pane. */
internal val LocalSettingsPanelWidth = compositionLocalOf { 640.dp }

/** Normalizes legacy or display-label section identifiers onto the 8 canonical Room 06.3 keys. */
internal fun canonicalSettingsSection(section: String): String = when (section) {
    "更新与订阅", "音源管理" -> "音源"
    "首页布局" -> "推荐"
    "播放与搜索" -> "播放"
    "外观与护屏" -> "外观"
    "关于与数据" -> "关于"
    else -> section
}

/** Maps internal stable section keys to Room 06.3 8-category sidebar display labels. */
internal fun settingsSectionLabel(section: String): String = when (section) {
    "音源", "更新与订阅" -> "音源管理"
    "云端账号" -> "云端账号"
    "推荐" -> "首页布局"
    "播放" -> "播放与搜索"
    "歌词" -> "歌词"
    "外观" -> "外观与护屏"
    "手机遥控与聚会" -> "手机遥控与聚会"
    "关于" -> "关于与数据"
    else -> section
}

@Composable
internal fun SettingsPage(
    sectionName: String,
    sections: List<String>,
    settingsScroll: ScrollState,
    navFocus: FocusRequester,
    sectionFocus: Map<String, FocusAnchor>,
    sectionEntryFocus: Map<String, FocusAnchor>,
    selectSection: (String) -> Unit,
    lazyContent: Boolean = false,
    content: @Composable ColumnScope.(
        edgeToRail: Modifier,
        entryUpScrollsBack: Modifier,
        entryEdge: Modifier,
    ) -> Unit,
) {
    val pageScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val displaySections = remember(sections) { sections.filterNot { it == "更新与订阅" } }
    val effectiveSection = remember(sectionName, displaySections) {
        val mapped = canonicalSettingsSection(sectionName)
        if (mapped in displaySections) mapped else displaySections.firstOrNull() ?: sectionName
    }
    LaunchedEffect(sectionName, displaySections) {
        if (sectionName == "更新与订阅" && "音源" in displaySections) {
            SourcesMaintenanceBridge.openSubscriptionsOnEnter = true
            selectSection("音源")
        }
    }
    val topSectionStrip = !viewport.isTwoColumnSettingsCapable
    val compactRail = !viewport.isExpandedWidth
    val railWidth = if (compactRail) 156.dp else 188.dp
    val railPadEnd = if (compactRail) 12.dp else 18.dp
    val panelPadStart = if (compactRail) 14.dp else 24.dp
    val panelWidth = if (topSectionStrip) {
        viewport.pageBodyWidth
    } else {
        (viewport.pageBodyWidth - railWidth - railPadEnd - 1.dp - panelPadStart).coerceAtLeast(180.dp)
    }
    var lastSection by remember { mutableStateOf(effectiveSection) }
    var railSelection by remember { mutableStateOf(false) }
    var suppressRailFallbackSync by remember { mutableStateOf(false) }
    if (effectiveSection != lastSection) {
        if (!railSelection) {
            suppressRailFallbackSync = true
        }
        lastSection = effectiveSection
        railSelection = false
    }
    LaunchedEffect(effectiveSection) {
        if (suppressRailFallbackSync) {
            withFrameNanos { }
            suppressRailFallbackSync = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        /* The rail and the panel are separate focus spaces, so a
        geometric Left from the content falls back to whichever
        rail row is nearest and swaps the section under the
        remote. Every left edge names the open section. */
        val edgeToRail =
            if (topSectionStrip) Modifier
            else Modifier.focusProperties {
                val anchor = sectionFocus[effectiveSection] ?: sectionFocus[sectionName]
                if (anchor?.attached == true) left = anchor.requester
            }
        /* Walking back up only half-reveals a scrolled section:
        bringIntoView stops once the first control is visible, so
        the header texts above it stay off-screen and the next Up
        leaves the panel. On a scrolled panel, Up from the first
        control scrolls back to the top first; the next Up leaves. */
        val entryUpScrollsBack =
            Modifier.onPreviewKeyEvent { event ->
                if (
                    event.type == KeyEventType.KeyDown &&
                    event.key == Key.DirectionUp &&
                    settingsScroll.value > 0
                ) {
                    pageScope.launch { settingsScroll.animateScrollTo(0) }
                    true
                } else false
            }
        /* Up from the top row used to fall back to the nearest rail
        row, which swapped the section under the remote. It goes
        to the bar instead, like every other page. */
        val entryEdge =
            Modifier.focusProperties {
                val anchor = sectionFocus[effectiveSection] ?: sectionFocus[sectionName]
                if (topSectionStrip) {
                    up = if (anchor?.attached == true) anchor.requester else navFocus
                } else {
                    if (anchor?.attached == true) left = anchor.requester
                    up = navFocus
                }
            }.then(entryUpScrollsBack)
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 5.dp)) {
            val deviceProfile = LocalDeviceProfile.current
            val inputMode = LocalInputModeManager.current
            val view = LocalView.current
            val inTouchMode = rememberInTouchMode()
            LaunchedEffect(Unit) { inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode) }
            var pendingKeySection by remember { mutableStateOf<String?>(null) }
            val renderSectionItems = @Composable { horizontal: Boolean ->
                displaySections.forEachIndexed { index, section ->
                    if (!horizontal && index > 0 && section in setOf("推荐", "首页布局", "手机遥控与聚会")) {
                        Spacer(Modifier.height(10.dp))
                    }
                    val icon = when (section) {
                        "外观", "外观与护屏" -> "palette"
                        "推荐", "首页布局" -> "compass"
                        "音源", "音源管理" -> "layers"
                        "云端账号" -> "cloud"
                        "播放", "播放与搜索" -> "playOutline"
                        "歌词" -> "lyric"
                        "手机遥控与聚会" -> "remote"
                        "开发者诊断" -> "diagnostics"
                        else -> "info"
                    }
                    val focusAnchorForSection = sectionFocus[section]
                    SettingsRailItem(
                        settingsSectionLabel(section),
                        icon,
                        effectiveSection == section,
                        {
                            pendingKeySection = null
                            railSelection = true
                            selectSection(section)
                            if (!inTouchMode) {
                                /* The panel for the new section is composed in
                                the next frame. Ask for its first control by
                                name instead of trusting a geometric Right,
                                which has no target during recomposition. */
                                pageScope.launch {
                                    repeat(4) {
                                        withFrameNanos {}
                                        if (sectionEntryFocus[section]?.requestIfAttached() == true) return@launch
                                    }
                                    focusManager.moveFocus(if (horizontal) FocusDirection.Down else FocusDirection.Right)
                                }
                            }
                        },
                        Modifier
                            .then(if (focusAnchorForSection != null) Modifier.focusAnchor(focusAnchorForSection) else Modifier)
                            /* Only the selected section's content is composed; pointing
                            Right/Down anywhere else would target a node that isn't there. */
                            .focusProperties {
                                val entry = sectionEntryFocus[section]
                                if (horizontal) {
                                    up = navFocus
                                    if (section == effectiveSection && entry?.attached == true) down = entry.requester
                                } else {
                                    if (section == effectiveSection && entry?.attached == true) right = entry.requester
                                    if (index == 0) up = navFocus
                                }
                            }
                            .onPreviewKeyEvent {
                                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                if (!horizontal && it.key == Key.DirectionRight && section != effectiveSection) return@onPreviewKeyEvent true
                                if (horizontal && it.key == Key.DirectionDown && section != effectiveSection) return@onPreviewKeyEvent true
                                val targetIndex = if (horizontal) {
                                    when (it.key) {
                                        Key.DirectionLeft -> index - 1
                                        Key.DirectionRight -> index + 1
                                        else -> -1
                                    }
                                } else {
                                    when (it.key) {
                                        Key.DirectionUp -> index - 1
                                        Key.DirectionDown -> index + 1
                                        else -> -1
                                    }
                                }
                                if (targetIndex in displaySections.indices) {
                                    val destSection = displaySections[targetIndex]
                                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                                    pendingKeySection = destSection
                                    if (sectionFocus[destSection]?.requestIfAttached() == true) {
                                        pendingKeySection = null
                                        if (!suppressRailFallbackSync && effectiveSection != destSection) {
                                            railSelection = true
                                            selectSection(destSection)
                                        }
                                        return@onPreviewKeyEvent true
                                    }
                                } else {
                                    pendingKeySection = null
                                }
                                false
                            },
                        horizontalChip = horizontal,
                        onFocused = {
                            val fromRailKey = pendingKeySection == section
                            if (fromRailKey) pendingKeySection = null
                            if (fromRailKey && !suppressRailFallbackSync && effectiveSection != section) {
                                railSelection = true
                                selectSection(section)
                            }
                        },
                    )
                }
            }
            val revealSpec = rememberEdgeBringIntoViewSpec()
            val settingsPanel = @Composable { panelMod: Modifier ->
                @OptIn(ExperimentalFoundationApi::class)
                CompositionLocalProvider(
                    LocalSettingsPanelWidth provides panelWidth,
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(panelMod) {
                        if (lazyContent) {
                            Column(Modifier.weight(1f).fillMaxWidth()) {
                                content(edgeToRail, entryUpScrollsBack, entryEdge)
                            }
                        } else {
                            val bottomPad = maxOf(16.dp, LocalMiniPlayerClearance.current)
                            Column(
                                Modifier.weight(1f)
                                    .viewportScrollFade(settingsScroll)
                                    .verticalScroll(settingsScroll)
                                    .padding(end = if (topSectionStrip) 0.dp else 6.dp, bottom = bottomPad),
                                verticalArrangement = Arrangement.spacedBy(if (topSectionStrip) 18.dp else 26.dp),
                            ) {
                                CompositionLocalProvider(
                                    LocalListScrolling provides { settingsScroll.isScrollInProgress },
                                ) {
                                    content(edgeToRail, entryUpScrollsBack, entryEdge)
                                }
                            }
                        }
                    }
                }
            }
            if (topSectionStrip) {
                val stripScroll = rememberScrollState()
                @OptIn(ExperimentalFoundationApi::class)
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .horizontalScroll(stripScroll)
                                .onFocusChanged { if (!it.hasFocus) pendingKeySection = null },
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            renderSectionItems(true)
                        }
                        settingsPanel(Modifier.weight(1f).fillMaxWidth())
                    }
                }
            } else {
                val railScroll = rememberScrollState()
                val railBottomPad = maxOf(16.dp, LocalMiniPlayerClearance.current)
                Row(Modifier.fillMaxSize()) {
                    BoxWithConstraints(
                        Modifier
                            .width(railWidth + railPadEnd)
                            .fillMaxHeight()
                            .padding(end = railPadEnd),
                    ) {
                        val needsRailScroll = maxHeight < (displaySections.size * 54 + 24).dp + railBottomPad
                        if (needsRailScroll) {
                            @OptIn(ExperimentalFoundationApi::class)
                            CompositionLocalProvider(
                                LocalBringIntoViewSpec provides revealSpec,
                                LocalFocusRevealInScroll provides true,
                            ) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .onFocusChanged { if (!it.hasFocus) pendingKeySection = null }
                                        .viewportScrollFade(railScroll)
                                        .verticalScroll(railScroll)
                                        .padding(bottom = railBottomPad),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    renderSectionItems(false)
                                }
                            }
                        } else {
                            Column(
                                Modifier.fillMaxWidth()
                                    .onFocusChanged { if (!it.hasFocus) pendingKeySection = null },
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                renderSectionItems(false)
                            }
                        }
                    }
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .padding(vertical = 4.dp)
                            .width(1.dp)
                            .background(c.line),
                    )
                    Spacer(Modifier.width(panelPadStart))
                    settingsPanel(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
internal fun AboutSettings(
    updateState: AppUpdateState,
    cacheBytes: Long?,
    clearingCache: Boolean,
    developerMode: Boolean,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    checkAppUpdates: () -> Unit,
    onReminder: (Boolean) -> Unit,
    onSetDeveloperMode: (Boolean) -> Unit,
    onStatus: (String) -> Unit,
    clearCache: () -> Unit,
    onBackup: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalPrismColors.current
    val topSectionStrip = !currentPrismViewport().isTwoColumnSettingsCapable
    val versionName = remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
            .getOrDefault("")
            .ifBlank { BuildConfig.VERSION_NAME }
    }
    var versionTapCount by remember { mutableIntStateOf(0) }
    var lastVersionTapAt by remember { mutableLongStateOf(0L) }
    fun onRepoRowTap() {
        val now = android.os.SystemClock.elapsedRealtime()
        val nextCount = if (now - lastVersionTapAt <= 3_000L) versionTapCount + 1 else 1
        lastVersionTapAt = now
        if (nextCount >= 5) {
            versionTapCount = 0
            val nextEnabled = !developerMode
            val navLocation = if (topSectionStrip) "顶部" else "左侧"
            onSetDeveloperMode(nextEnabled)
            onStatus(if (nextEnabled) "已开启开发者模式，可在${navLocation}「开发者诊断」查看" else "已关闭开发者模式")
        } else {
            versionTapCount = nextCount
            if (nextCount >= 2) {
                val remain = 5 - nextCount
                onStatus("再按 $remain 次${if (developerMode) "关闭" else "开启"}开发者模式")
            }
        }
    }
    SettingsCategoryBanner(
        title = "PrismAura",
        subtitle = "版本 $versionName · 缓存清理与备份恢复",
        brandVinylHero = true,
        hideSubtitleOnShort = true,
    )
    SettingsCard("版本") {
        SettingsRow(
            "PrismAura $versionName",
            "Build ${BuildConfig.VERSION_CODE} · ${updateState.message}",
            modifier = Modifier.focusAnchor(entry).then(entryEdge).rememberFocus(bodyFocusMemory),
            onActivate = { checkAppUpdates() },
        ) {
            SettingsButton(
                if (updateState.checking) "正在检查…" else if (updateState.release != null) "查看更新" else "检查更新",
                { checkAppUpdates() },
                icon = "refresh",
                passive = true,
            )
        }
        SettingsDivider()
        PrismSwitchRow("新版本提醒", updateState.remind, onReminder, edgeToRail.rememberFocus(bodyFocusMemory))
        SettingsDivider()
        val repoHint = when {
            versionTapCount in 2..4 -> "再按 ${5 - versionTapCount} 次${if (developerMode) "关闭" else "开启"}开发者模式"
            developerMode -> "shellvon / prismaura-tv · 开发者模式已开启"
            else -> "shellvon / prismaura-tv"
        }
        SettingsRow("开源仓库", repoHint, modifier = edgeToRail.rememberFocus(bodyFocusMemory), onActivate = ::onRepoRowTap) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Glyph("github", Modifier.size(18.dp), c.muted)
                Text("GitHub", color = c.muted, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
            }
        }
    }
    SettingsCard("缓存") {
        SettingsRow("磁盘缓存", modifier = edgeToRail.rememberFocus(bodyFocusMemory), onActivate = clearCache) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    cacheBytes?.let(::formatBytes) ?: "…",
                    color = c.muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                )
                SettingsButton(if (clearingCache) "清理中…" else "清理", { clearCache() }, icon = "trash", passive = true)
            }
        }
    }
    SettingsCard("数据") {
        val isHandset = LocalDeviceProfile.current.isHandset
        SettingsRow("备份与恢复", "曲库、音源和设置", modifier = edgeToRail.rememberFocus(bodyFocusMemory), onActivate = onBackup) {
            if (isHandset) SettingsButton("网页管理", onBackup, passive = true)
            else SettingsButton("用手机管理", onBackup, icon = "qr", passive = true)
        }
    }
}

@Composable
internal fun DiscoverySettings(
    activePlugins: List<Plugin>,
    recommendationPluginId: String,
    chartPluginId: String,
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
        subtitle = "配置推荐歌单、排行榜音源与首页展示栏目",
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
            optionIcon = { option -> recOptions.firstOrNull { it.id == option.first }?.let { PlatformIcon(it.platform, Modifier.size(22.dp)) } },
        )
        SettingsDivider()
        val chartOptions = activePlugins.filter { it.capabilities.charts }
        SettingsChoiceRow(
            "排行榜音源",
            chartOptions.map { it.id to it.displayName },
            chartOptions.firstOrNull { it.id == chartPluginId }?.id ?: chartOptions.firstOrNull()?.id.orEmpty(),
            { updatePreference("chartSource", it) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            optionIcon = { option -> chartOptions.firstOrNull { it.id == option.first }?.let { PlatformIcon(it.platform, Modifier.size(22.dp)) } },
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

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(java.util.Locale.US, bytes / 1073741824.0)
    bytes >= 1L shl 20 -> "%.1f MB".format(java.util.Locale.US, bytes / 1048576.0)
    bytes >= 1L shl 10 -> "%d KB".format(java.util.Locale.US, bytes / 1024)
    else -> "$bytes B"
}

@Composable
internal fun AppearanceSettings(
    theme: String,
    customThemeUnlocked: Boolean,
    customThemeHue: Int,
    galleryStyle: String,
    reduceMotion: Boolean,
    oledPixelShift: Boolean,
    playerIdleEnabled: Boolean,
    playerIdleMinutes: Int,
    playerIdleAction: String,
    entry: FocusAnchor,
    rail: FocusRequester,
    pluginsFocus: FocusRequester,
    entryUpScrollsBack: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
) {
    val themes = remember(customThemeUnlocked, customThemeHue) {
        buildList {
            add(Triple("gold", "极夜暖金", "温暖、沉浸"))
            add(Triple("porcelain", "晨光白瓷", "明亮、柔和"))
            add(Triple("mono", "静谧黑白", "纯粹、克制"))
            if (customThemeUnlocked) {
                add(Triple(tv.prism.ui.CUSTOM_THEME_ID, "私藏配色", tv.prism.ui.customHueName(customThemeHue)))
            }
        }
    }
    val galleryStyles = remember { GalleryStyle.entries }
    val themeTargets = remember(themes.size) { List(themes.size) { FocusRequester() } }
    val galleryTargets = remember { List(galleryStyles.size) { FocusRequester() } }
    val showCustomHue = customThemeUnlocked && theme == tv.prism.ui.CUSTOM_THEME_ID
    val viewport = currentPrismViewport()
    val topSectionStrip = !viewport.isTwoColumnSettingsCapable
    val panelWidth = minOf(LocalSettingsPanelWidth.current, viewport.pageBodyWidth)
    val stackPreviewCards = panelWidth < 410.dp || viewport.isUltraShortHeight
    val leftEdgeTarget = if (topSectionStrip) FocusRequester.Cancel else rail
    val topEdgeTarget = if (topSectionStrip) rail else pluginsFocus
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val tabActive = LocalShellTabActive.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val latestShowCustomHue by rememberUpdatedState(showCustomHue)
    val latestPlayerIdleEnabled by rememberUpdatedState(playerIdleEnabled)

    SettingsCategoryBanner(
        title = "外观与护屏",
        subtitle = "主题配色、氛围画框风格与 OLED 护屏保护",
        warmVinyl = false,
        hideSubtitleOnShort = true,
        compactEditorialFallback = stackPreviewCards,
    )
    SettingsCard("主题") {
        var customHueRowFocused by remember { mutableStateOf(false) }
        LaunchedEffect(showCustomHue, windowFocused, tabActive) {
            if (!showCustomHue && customHueRowFocused && windowFocused && tabActive) {
                customHueRowFocused = false
                if (!latestInTouchMode) {
                    withFrameNanos {}
                    runCatching { themeTargets.firstOrNull()?.requestFocus() }
                }
            }
        }
        if (stackPreviewCards) {
            Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                themes.forEachIndexed { index, (id, label, subtitle) ->
                    val anchorMod = if (index == 0) Modifier.focusAnchor(entry) else Modifier
                    AuraThemeCard(
                        label = label,
                        subtitle = subtitle,
                        colors = prismColors(id, customThemeHue),
                        selected = theme == id,
                        onClick = { updatePreference("theme", id) },
                        horizontalCompact = true,
                        modifier = Modifier.fillMaxWidth()
                            .then(anchorMod)
                            .focusRequester(themeTargets[index])
                            .focusProperties {
                                left = leftEdgeTarget
                                right = FocusRequester.Cancel
                                up = if (index == 0) topEdgeTarget else themeTargets[index - 1]
                                if (index < themes.lastIndex) down = themeTargets[index + 1]
                                else if (!showCustomHue) down = galleryTargets.first()
                            }
                            .then(if (index == 0) entryUpScrollsBack else Modifier)
                            .rememberFocus(bodyFocusMemory),
                    )
                }
            }
        } else {
            Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                themes.forEachIndexed { index, (id, label, subtitle) ->
                    val anchorMod = if (index == 0) Modifier.focusAnchor(entry) else Modifier
                    AuraThemeCard(
                        label = label,
                        subtitle = subtitle,
                        colors = prismColors(id, customThemeHue),
                        selected = theme == id,
                        onClick = { updatePreference("theme", id) },
                        modifier = Modifier.weight(1f)
                            .then(anchorMod)
                            .focusRequester(themeTargets[index])
                            .focusProperties {
                                left = if (index > 0) themeTargets[index - 1] else leftEdgeTarget
                                right = themeTargets.getOrNull(index + 1) ?: FocusRequester.Cancel
                                up = topEdgeTarget
                                if (!showCustomHue) down = galleryTargets[index.coerceAtMost(galleryTargets.lastIndex)]
                            }
                            .then(entryUpScrollsBack)
                            .rememberFocus(bodyFocusMemory),
                    )
                }
            }
        }
        if (showCustomHue) {
            var huePopupOpen by remember { mutableStateOf(false) }
            var frozenHue by remember { mutableIntStateOf(customThemeHue) }
            if (!huePopupOpen) frozenHue = customThemeHue
            val hueOptions = remember(frozenHue) {
                val base = tv.prism.ui.customHuePresets
                if (base.any { it.first == frozenHue }) base
                else listOf(frozenHue to "${tv.prism.ui.customHueName(frozenHue)}（${frozenHue}°）") + base
            }
            Column(Modifier.onFocusChanged { if (it.hasFocus || latestShowCustomHue) customHueRowFocused = it.hasFocus }) {
                SettingsDivider()
                SettingsChoiceRow(
                    "私藏色相",
                    hueOptions,
                    customThemeHue,
                    { updatePreference("customThemeHue", it.toString()) },
                    edgeToRail.rememberFocus(bodyFocusMemory),
                    description = if (LocalDeviceProfile.current.isHandset) "选择色相自动派生整套 OLED 深色板"
                    else "选择色相自动派生整套 OLED 深色板；连接手机遥控支持 360° 连续调色",
                    fallback = { themeTargets.firstOrNull() },
                    onOpenChange = { huePopupOpen = it },
                )
            }
        }
    }
    SettingsCard("氛围画框", hint = if (stackPreviewCards) null else "播放页点「画框」直接进入所选风格") {
        if (stackPreviewCards) {
            Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                galleryStyles.forEachIndexed { index, style ->
                    AuraGalleryStyleCard(
                        styleId = style.id,
                        label = style.label,
                        subtitle = style.subtitle,
                        selected = galleryStyle == style.id,
                        onClick = { updatePreference("galleryStyle", style.id) },
                        horizontalCompact = true,
                        modifier = Modifier.fillMaxWidth()
                            .focusRequester(galleryTargets[index])
                            .focusProperties {
                                left = leftEdgeTarget
                                right = FocusRequester.Cancel
                                if (index > 0) up = galleryTargets[index - 1]
                                else if (!showCustomHue) up = themeTargets.last()
                                if (index < galleryStyles.lastIndex) down = galleryTargets[index + 1]
                            }
                            .rememberFocus(bodyFocusMemory),
                    )
                }
            }
        } else {
            Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                galleryStyles.forEachIndexed { index, style ->
                    AuraGalleryStyleCard(
                        styleId = style.id,
                        label = style.label,
                        subtitle = style.subtitle,
                        selected = galleryStyle == style.id,
                        onClick = { updatePreference("galleryStyle", style.id) },
                        modifier = Modifier.weight(1f)
                            .focusRequester(galleryTargets[index])
                            .focusProperties {
                                left = if (index > 0) galleryTargets[index - 1] else leftEdgeTarget
                                right = galleryTargets.getOrNull(index + 1) ?: FocusRequester.Cancel
                                if (!showCustomHue) up = themeTargets[index.coerceAtMost(themeTargets.lastIndex)]
                            }
                            .rememberFocus(bodyFocusMemory),
                    )
                }
            }
        }
    }
    SettingsCard("播放界面") {
        PrismSwitchRow(
            "减少动态效果",
            reduceMotion,
            { updatePreference("reduceMotion", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "关闭流光与过渡动画",
        )
    }
    val idleMinuteOptions = listOf(3 to "3 分钟", 5 to "5 分钟", 10 to "10 分钟")
    val idleActionOptions = listOf("gallery" to "氛围画框", "immersion" to "沉浸歌词", "screen_off" to "纯黑熄屏")
    val idleSwitchFocus = remember { FocusRequester() }
    var idleSubFocused by remember { mutableStateOf(false) }
    LaunchedEffect(playerIdleEnabled, windowFocused, tabActive) {
        if (!playerIdleEnabled && idleSubFocused && windowFocused && tabActive) {
            idleSubFocused = false
            if (!latestInTouchMode) {
                withFrameNanos {}
                runCatching { idleSwitchFocus.requestFocus() }
            }
        }
    }
    SettingsCard("护屏与画框") {
        PrismSwitchRow(
            "OLED 防烧屏微移",
            oledPixelShift,
            { updatePreference("oledPixelShift", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "沉浸与氛围画框模式每分钟微移画面，降低烧屏风险",
        )
        SettingsDivider()
        PrismSwitchRow(
            "无操作自动护屏",
            playerIdleEnabled,
            { updatePreference("playerIdleEnabled", it.toString()) },
            edgeToRail.focusRequester(idleSwitchFocus).rememberFocus(bodyFocusMemory),
            description = "播放页持续播放且无按键时自动切入护屏画面",
        )
        if (playerIdleEnabled) {
            Column(Modifier.onFocusChanged { if (it.hasFocus || latestPlayerIdleEnabled) idleSubFocused = it.hasFocus }) {
                SettingsDivider()
                SettingsChoiceRow(
                    "等待时长",
                    idleMinuteOptions,
                    playerIdleMinutes,
                    { updatePreference("playerIdleMinutes", it.toString()) },
                    edgeToRail.rememberFocus(bodyFocusMemory),
                    description = "持续无按键达到该时长后自动触发",
                    fallback = { idleSwitchFocus },
                )
                SettingsDivider()
                SettingsChoiceRow(
                    "护屏进入模式",
                    idleActionOptions,
                    playerIdleAction,
                    { updatePreference("playerIdleAction", it) },
                    edgeToRail.rememberFocus(bodyFocusMemory),
                    description = "触发自动护屏时切入的目标画面",
                    fallback = { idleSwitchFocus },
                )
            }
        }
    }
}

@Composable
internal fun PlaybackSettings(
    quality: String,
    autoSourceFallback: Boolean,
    autoResume: Boolean,
    loudnessNormalization: Boolean = false,
    loudnessTargetLufs: Int = tv.prism.playback.DEFAULT_LOUDNESS_TARGET_LUFS,
    pluginWorkerLimit: Int,
    automaticWorkers: Int,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
    setAutoSourceFallback: (Boolean) -> Unit,
) {
    val qualityTiers = listOf("low" to "流畅", "standard" to "标准", "high" to "高品", "super" to "无损优先")
    SettingsCategoryBanner(
        title = "播放与搜索",
        subtitle = "首选音质、自动换源、续播、音量均衡与搜索并发",
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )
    SettingsCard("播放与搜索") {
        SettingsChoiceRow(
            "首选音质",
            qualityTiers,
            quality,
            { updatePreference("quality", it) },
            Modifier.focusAnchor(entry).then(entryEdge).rememberFocus(bodyFocusMemory),
        )
        SettingsDivider()
        PrismSwitchRow(
            "播放失败自动换源",
            autoSourceFallback,
            { setAutoSourceFallback(it) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "改用其他音源的同一首歌",
        )
        SettingsDivider()
        PrismSwitchRow(
            "启动自动续播",
            autoResume,
            { updatePreference("autoResume", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "打开应用后自动从上次进度继续播放",
        )
        SettingsDivider()
        LoudnessSettingsRows(
            enabled = loudnessNormalization,
            targetLufs = loudnessTargetLufs,
            edgeToRail = edgeToRail,
            bodyFocusMemory = bodyFocusMemory,
            updatePreference = updatePreference,
        )
        SettingsDivider()
        val workerOptions = listOf(0 to "自动 · ${automaticWorkers} 个", 1 to "1 个", 2 to "2 个", 3 to "3 个", 4 to "4 个")
        SettingsChoiceRow(
            "搜索并发",
            workerOptions,
            pluginWorkerLimit,
            { updatePreference("pluginWorkerLimit", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "调大更快，也更占内存",
        )
    }
}

/* All lyric-display and lookup preferences live in this dedicated Room-04/05 section.
   Time calibration stays on the player page — it only makes sense while listening. */
@Composable
internal fun LyricsSettings(
    showMiniLyrics: Boolean,
    lyricFontLevel: String,
    hideHeading: Boolean,
    subLyrics: Boolean,
    lyricPluginSearch: Boolean,
    lyricLrclib: Boolean,
    lyricKugou: Boolean,
    lyricNetease: Boolean,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
) {
    SettingsCategoryBanner(
        title = "歌词",
        subtitle = "播放条歌词、字号、翻译注音与自动查找词库",
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )
    SettingsCard("显示样式") {
        PrismSwitchRow(
            "播放条歌词",
            showMiniLyrics,
            { updatePreference("miniLyrics", it.toString()) },
            Modifier.focusAnchor(entry).then(entryEdge).rememberFocus(bodyFocusMemory),
            description = "底部播放条显示当前一句",
        )
        SettingsDivider()
        val levels = lyricFontLevels.map { it to it }
        SettingsChoiceRow("字号", levels, lyricFontLevel, { updatePreference("lyricFontLevel", it) }, edgeToRail.rememberFocus(bodyFocusMemory))
        SettingsDivider()
        PrismSwitchRow(
            "隐藏片头信息",
            hideHeading,
            { updatePreference("hideHeading", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = LYRIC_HEADING_HINT,
        )
        SettingsDivider()
        PrismSwitchRow(
            "翻译与注音",
            subLyrics,
            { updatePreference("subLyrics", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "歌词来源提供翻译或注音时显示",
        )
    }
    SettingsCard("自动查找歌词") {
        PrismSwitchRow(
            "跨插件搜索歌词",
            lyricPluginSearch,
            { updatePreference("lyricPluginSearch", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "本源缺词或响应较慢时，将歌名或别名发给其他已启用的歌词插件",
        )
        SettingsDivider()
        val sources = listOf(
            LyricChoice("LRCLIB", "开放词库，部分歌曲支持逐词高亮", "lyricLrclib", lyricLrclib),
            LyricChoice("酷狗", "可查找中文歌曲的逐行歌词", "lyricKugou", lyricKugou),
            LyricChoice("网易云", "部分歌曲提供逐字歌词和翻译", "lyricNetease", lyricNetease),
        )
        var open by remember { mutableStateOf(false) }
        val trigger = remember { FocusRequester() }
        val names = sources.filter { it.checked }.map { it.name }
        val summary = names.take(3).joinToString("、").ifEmpty { "未选择" } + if (names.size > 3) " +${names.size - 3}" else ""
        SettingsRow(
            "补充词库",
            "缺少歌词时自动查找，可在播放页「更多」中切换来源。",
            modifier = edgeToRail.focusRequester(trigger).rememberFocus(bodyFocusMemory),
            onActivate = { open = true },
        ) {
            val motion = LocalAuraMotion.current
            val tier = LocalAuraVisualTier.current
            val chevDeg by animateFloatAsState(
                if (open) 180f else 0f,
                tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 200, easing = FastOutSlowInEasing),
                label = "lyric sources chevron",
            )
            var anchor by remember { mutableStateOf(Rect.Zero) }
            Box(Modifier.onGloballyPositioned { anchor = it.boundsInWindow() }) {
                SettingsButton(summary, { open = true }, passive = true, trailingIcon = "chev", trailingRotation = chevDeg)
                if (open) {
                    ChoicePopup(
                        options = sources,
                        selectedIndex = 0,
                        label = { it.name },
                        description = { it.description },
                        checked = { it.checked },
                        onSelect = { updatePreference(it.preference, (!it.checked).toString()) },
                        onDismiss = { open = false },
                        icon = {},
                        anchor = anchor,
                        title = "补充词库",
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
}

private data class LyricChoice(val name: String, val description: String, val preference: String, val checked: Boolean)

/** Left remains navigation; only OK opens choices, and Back never commits a preview. */
@Composable
internal fun <T> SettingsChoiceRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    optionDescription: ((Pair<T, String>) -> String)? = null,
    optionIcon: (@Composable (Pair<T, String>) -> Unit)? = null,
    origin: FocusRequester = remember { FocusRequester() },
    fallback: () -> FocusRequester? = { origin },
    restoreFocusEnabled: Boolean = true,
    onOpenChange: (Boolean) -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    fun setOpen(next: Boolean) {
        if (open != next) {
            open = next
            onOpenChange(next)
        }
    }
    val selectedIndex = options.indexOfFirst { it.first == selected }
    SettingsRow(
        label,
        description,
        modifier = modifier.focusRequester(origin),
        onActivate = { if (options.isNotEmpty()) setOpen(true) },
    ) {
        val motion = LocalAuraMotion.current
        val tier = LocalAuraVisualTier.current
        val chevDeg by animateFloatAsState(
            if (open) 180f else 0f,
            tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 200, easing = FastOutSlowInEasing),
            label = "choice chevron",
        )
        var anchor by remember { mutableStateOf(Rect.Zero) }
        Box(Modifier.onGloballyPositioned { anchor = it.boundsInWindow() }) {
            val selectedOption = options.getOrNull(selectedIndex)
            /* Every value row opens a sheet, so it wears the same down chevron;
               the glyph says "opens a list", not "this setting is a list". A source
               row also keeps its platform mark after choosing, matching the sheet. */
            SettingsButton(
                selectedOption?.second ?: if (options.isEmpty()) "暂无可选项" else "当前值不可用",
                { if (options.isNotEmpty()) setOpen(true) },
                passive = true,
                trailingIcon = "chev",
                trailingRotation = chevDeg,
                leading = if (selectedOption != null && optionIcon != null) {
                    { optionIcon.invoke(selectedOption) }
                } else null,
            )
            if (open) {
                ChoicePopup(
                    options = options,
                    selectedIndex = selectedIndex,
                    label = { it.second },
                    description = optionDescription,
                    onDismiss = { setOpen(false) },
                    onSelect = {
                        setOpen(false)
                        onSelect(it.first)
                    },
                    icon = optionIcon ?: {},
                    anchor = anchor,
                    title = label,
                )
            }
        }
    }
    RestoreFocusAfterDialog(
        open = open,
        origin = origin,
        fallback = fallback,
        enabled = restoreFocusEnabled && LocalShellTabActive.current,
    )
}
