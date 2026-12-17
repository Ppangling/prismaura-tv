package tv.prism.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.sources.Plugins
import tv.prism.sources.PluginsState
import tv.prism.sources.SyncResult
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberFocus

/**
 * Coordinates legacy deep-links targeting `"更新与订阅"` so they smoothly land on
 * `"音源管理"` and immediately open the merged「订阅与更新」dialog.
 */
internal object SourcesMaintenanceBridge {
    var openSubscriptionsOnEnter by mutableStateOf(false)
}

/**
 * Room 06.3 merged「订阅与更新」panel opened from「音源管理」toolbar.
 * Combines automatic source updates, adding subscriptions, per-subscription sync progress,
 * and destructive subscription removal confirmation.
 */
@Composable
internal fun SourcesSubscriptionsAndUpdateDialog(
    subscriptions: List<String>,
    plugins: Plugins,
    busyState: MutableState<Boolean>,
    updateProgress: MutableState<Pair<String, String>?>,
    operationScope: CoroutineScope,
    autoUpdateSubscriptions: Boolean,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onAddSubscription: () -> Unit,
    onSourceNotice: (String) -> Unit,
    onImport: (SyncResult) -> Unit,
    onStatus: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val activity = androidx.compose.ui.platform.LocalContext.current as? tv.prism.MainActivity
    val tracker = remember(activity) { activity?.syncNoticeTracker ?: tv.prism.sources.SyncNoticeTracker() }
    val closeFocus = remember { FocusRequester() }
    val autoUpdateFocus = remember { FocusRequester() }
    val addSubFocus = remember { FocusRequester() }
    val subRemoveFocusMap = remember { mutableMapOf<String, FocusRequester>() }
    var removingSubscription by remember { mutableStateOf<String?>(null) }
    var lastRemovingSubscriptionUrl by remember { mutableStateOf<String?>(null) }

    PrismContentDialog(
        title = "订阅与更新",
        subtitle = "自动更新已安装音源，或手动同步与管理订阅源",
        onDismiss = onDismiss,
        initialFocus = autoUpdateFocus,
        width = 620.dp,
        closeFocus = closeFocus,
    ) {
        RestoreFocusAfterDialog(
            open = removingSubscription != null,
            origin = lastRemovingSubscriptionUrl?.let { subRemoveFocusMap[it] } ?: addSubFocus,
            fallback = { addSubFocus },
        )
        SettingsCard {
            PrismSwitchRow(
                label = "自动更新已安装音源",
                checked = autoUpdateSubscriptions,
                onCheckedChange = onToggleAutoUpdate,
                modifier = Modifier.focusRequester(autoUpdateFocus),
                description = "后台检查将跳过已锁定和已停用的音源",
            )
            SettingsDivider()
            SettingsRow(
                label = "添加订阅",
                description = "导入订阅链接（.json）以批量同步音源",
                leadingIcon = "plus",
                modifier = Modifier.focusRequester(addSubFocus),
                onActivate = onAddSubscription,
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
        }
        SourcesSubscriptionListContent(
            subscriptions = subscriptions,
            plugins = plugins,
            tracker = tracker,
            busyState = busyState,
            updateProgress = updateProgress,
            operationScope = operationScope,
            subRemoveFocusMap = subRemoveFocusMap,
            onSourceNotice = onSourceNotice,
            onImport = onImport,
            onStatus = onStatus,
            onRequestRemove = { url ->
                lastRemovingSubscriptionUrl = url
                removingSubscription = url
            },
            sectionHint = "已保存订阅（${subscriptions.size}） · 移除仅删订阅地址，保留已安装音源",
            emptyPaddingVertical = 6.dp,
            emptyPaddingHorizontal = 4.dp,
        )
    }

    removingSubscription?.let { url ->
        RemoveSubscriptionConfirmDialog(
            url = url,
            subscriptions = subscriptions,
            plugins = plugins,
            tracker = tracker,
            operationScope = operationScope,
            onNextFocusUrl = { lastRemovingSubscriptionUrl = it },
            onStatus = onStatus,
            onDismiss = { removingSubscription = null },
        )
    }
}

/**
 * Legacy compatibility section kept so callers referencing `"更新与订阅"` remain source-compatible;
 * in Room 06.3 navigation redirects `"更新与订阅"` into「音源管理」→「订阅与更新」.
 */
@Composable
internal fun SourcesMaintenanceSection(
    plugins: Plugins,
    state: PluginsState,
    busyState: MutableState<Boolean>,
    updateProgress: MutableState<Pair<String, String>?>,
    operationScope: CoroutineScope,
    autoUpdateSubscriptions: Boolean,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onImport: (SyncResult) -> Unit,
    onStatus: (String) -> Unit,
) {
    val c = LocalPrismColors.current
    val activity = androidx.compose.ui.platform.LocalContext.current as? tv.prism.MainActivity
    var busy by busyState
    var updateNotice by remember { mutableStateOf("") }
    val trackedNotice = activity?.syncNoticeTracker?.latestSourceNotice.orEmpty()
    LaunchedEffect(trackedNotice) {
        if (trackedNotice.isNotBlank()) updateNotice = trackedNotice
    }
    var subscriptionsOpen by remember { mutableStateOf(false) }
    var batchOpen by remember { mutableStateOf(false) }
    val updateSourcesFocus = remember { FocusRequester() }
    val subscriptionsRowFocus = remember { FocusRequester() }
    val batchRowFocus = remember { FocusRequester() }

    val totalPlugins = state.plugins.size
    val subscriptionsCount = state.subscriptions.size
    val updatableCount = remember(state.plugins) {
        state.plugins.count {
            !it.pinnedVersion && (it.subscriptionManaged || it.updateCandidates().isNotEmpty())
        }
    }
    val showUpdateAll = totalPlugins > 0 || subscriptionsCount > 0

    val tabActive = LocalShellTabActive.current
    LaunchedEffect(batchOpen, state.plugins.isEmpty()) {
        if (batchOpen && state.plugins.isEmpty()) batchOpen = false
    }
    RestoreFocusAfterDialog(subscriptionsOpen, subscriptionsRowFocus, entry.requester, enabled = tabActive)
    RestoreFocusAfterDialog(batchOpen, batchRowFocus, entry.requester, enabled = tabActive)

    fun updateAllInstalledSources() {
        if (busy) return
        operationScope.launch {
            busy = true
            try {
                val result = plugins.updateAllInstalled { done, total, label ->
                    updateNotice = "正在更新 $done/$total：$label"
                }
                updateNotice = result.message
                onImport(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateNotice = "更新失败：${e.message}"
                onStatus(updateNotice)
            } finally {
                busy = false
            }
        }
    }

    val bannerSubtitle = if (totalPlugins > 0) {
        "已安装 $totalPlugins 个 · 可检查 $updatableCount 个"
    } else if (subscriptionsCount > 0) {
        "暂无已安装音源 · 已保存 $subscriptionsCount 个订阅"
    } else {
        "暂无已安装的音源"
    }

    SettingsCategoryBanner(
        title = "更新与订阅",
        subtitle = bannerSubtitle,
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )

    SettingsCard {
        if (showUpdateAll) {
            SettingsRow(
                label = if (busy) "更新中…" else "全部更新",
                description = when {
                    updateNotice.isNotBlank() -> updateNotice
                    busy -> "正在检查并更新已安装音源…"
                    else -> "检查已安装音源，跳过版本锁定项"
                },
                leadingIcon = "refresh",
                modifier = Modifier
                    .focusAnchor(entry)
                    .focusRequester(updateSourcesFocus)
                    .then(entryEdge)
                    .rememberFocus(bodyFocusMemory),
                onActivate = ::updateAllInstalledSources,
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
            SettingsDivider()
        }
        PrismSwitchRow(
            label = "自动更新已安装音源",
            checked = autoUpdateSubscriptions,
            onCheckedChange = onToggleAutoUpdate,
            modifier = (if (!showUpdateAll) Modifier.focusAnchor(entry).then(entryEdge) else edgeToRail)
                .rememberFocus(bodyFocusMemory),
        )
        Text(
            text = "后台检查将跳过已锁定和已停用的音源。",
            color = c.muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 10.dp),
        )
        SettingsDivider()
        SettingsRow(
            label = "订阅管理",
            description = "$subscriptionsCount 个订阅",
            leadingIcon = "link",
            modifier = Modifier
                .focusRequester(subscriptionsRowFocus)
                .then(edgeToRail)
                .rememberFocus(bodyFocusMemory),
            onActivate = { subscriptionsOpen = true },
        ) {
            Glyph("chevR", Modifier.size(16.dp), c.muted)
        }
        if (totalPlugins > 0) {
            SettingsDivider()
            SettingsRow(
                label = "批量管理",
                description = "启用、停用或移除",
                leadingIcon = "checklist",
                modifier = Modifier
                    .focusRequester(batchRowFocus)
                    .then(edgeToRail)
                    .rememberFocus(bodyFocusMemory),
                onActivate = { if (!busy) batchOpen = true },
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
        }
    }

    if (subscriptionsOpen) {
        SourceSubscriptionsDialog(
            subscriptions = state.subscriptions,
            plugins = plugins,
            busyState = busyState,
            updateProgress = updateProgress,
            operationScope = operationScope,
            onSourceNotice = { updateNotice = it },
            onImport = onImport,
            onStatus = onStatus,
            onDismiss = { subscriptionsOpen = false },
        )
    }

    if (batchOpen && state.plugins.isNotEmpty()) {
        SourcesBatchManageDialog(
            installedPlugins = state.plugins,
            plugins = plugins,
            busyState = busyState,
            operationScope = operationScope,
            onStatus = onStatus,
            onDismiss = { batchOpen = false },
        )
    }
}
