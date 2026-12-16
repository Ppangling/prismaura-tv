package tv.prism.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.sources.Plugins
import tv.prism.sources.PluginsState
import tv.prism.sources.SyncResult
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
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
@OptIn(ExperimentalLayoutApi::class)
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
    val compactWidth = LocalPrismViewport.current.isCompactWidth
    val activity = androidx.compose.ui.platform.LocalContext.current as? tv.prism.MainActivity
    val tracker = remember(activity) { activity?.syncNoticeTracker ?: tv.prism.sources.SyncNoticeTracker() }
    var busy by busyState
    var subscriptionUpdateProgress by updateProgress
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
        if (subscriptions.isEmpty()) {
            Text(
                text = "还没有保存的订阅源",
                color = c.muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            )
        } else {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "已保存订阅（${subscriptions.size}） · 移除仅删订阅地址，保留已安装音源",
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
                val currentSubUrls = subscriptions.toSet()
                SideEffect {
                    subRemoveFocusMap.keys.retainAll(currentSubUrls)
                }
                subscriptions.forEach { url ->
                    key(url) {
                        val title = plugins.subscriptionLabel(url)
                        val activeProgressForRow = subscriptionUpdateProgress?.takeIf { it.first == url }?.second
                        val syncingThis = activeProgressForRow != null
                        val rowNotice = if (!syncingThis) tracker.subscriptionNotices[url] else null
                        val syncBtnFocus = remember(url) { FocusRequester() }
                        val removeBtnFocus = remember(url) { FocusRequester().also { subRemoveFocusMap[url] = it } }
                        val syncReady = !busy && subscriptionUpdateProgress == null
                        val subtitleText = when {
                            activeProgressForRow != null -> activeProgressForRow
                            rowNotice != null -> rowNotice.message
                            else -> url
                        }
                        val subtitleColor = when {
                            syncingThis -> c.accent
                            rowNotice != null -> if (rowNotice.failed) c.danger else c.accent
                            else -> c.muted
                        }
                        val syncButton = @Composable {
                            PrismAction(
                                if (syncingThis) "同步中…" else "同步",
                                {
                                    if (!busy && subscriptionUpdateProgress == null) {
                                        operationScope.launch {
                                            busy = true
                                            tracker.clearSubscriptionNotice(url)
                                            subscriptionUpdateProgress = url to "正在获取订阅清单…"
                                            try {
                                                val result = plugins.importUrl(url) { current, total, itemLabel ->
                                                    val detail = itemLabel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                                    subscriptionUpdateProgress = url to "同步进度 $current/$total$detail"
                                                }
                                                val tagged = if (result.subscriptionUrl.isNullOrBlank()) result.copy(subscriptionUrl = url) else result
                                                tracker.recordImportResult(tagged)
                                                onSourceNotice(tagged.message)
                                                onImport(tagged)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                val errText = "同步失败：${e.message}"
                                                tracker.setSubscriptionNotice(url, errText, failed = true)
                                                onSourceNotice(errText)
                                                onStatus(errText)
                                            } finally {
                                                subscriptionUpdateProgress = null
                                                busy = false
                                            }
                                        }
                                    }
                                },
                                Modifier.keepFocusVisible()
                                    .focusRequester(syncBtnFocus)
                                    .focusProperties { right = removeBtnFocus },
                                enabled = syncReady,
                                compact = compactWidth,
                            )
                        }
                        val removeButton = @Composable {
                            PrismAction(
                                "移除",
                                {
                                    if (syncReady) {
                                        lastRemovingSubscriptionUrl = url
                                        removingSubscription = url
                                    }
                                },
                                Modifier.keepFocusVisible()
                                    .focusRequester(removeBtnFocus)
                                    .focusProperties { left = syncBtnFocus },
                                enabled = syncReady,
                                destructive = true,
                                compact = compactWidth,
                            )
                        }
                        val cardModifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.panel.copy(alpha = .55f))
                            .border(
                                1.dp,
                                if (syncingThis) c.accent.copy(alpha = .38f) else c.line,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                        if (compactWidth) {
                            Column(cardModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(title, color = c.foreground, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(subtitleText, color = subtitleColor, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                FlowRow(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    syncButton()
                                    removeButton()
                                }
                            }
                        } else {
                            Row(
                                cardModifier,
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(title, color = c.foreground, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(subtitleText, color = subtitleColor, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                syncButton()
                                removeButton()
                            }
                        }
                    }
                }
            }
        }
    }

    removingSubscription?.let { url ->
        PrismConfirmDialog(
            "移除订阅？",
            "仅移除此订阅地址，已安装的音源、歌单和收藏都会保留",
            "移除订阅",
            destructive = true,
            onDismiss = { removingSubscription = null },
            onConfirm = {
                val subsBefore = subscriptions
                val removeIdx = subsBefore.indexOf(url)
                val nextUrl = if (removeIdx >= 0) {
                    subsBefore.getOrNull(removeIdx + 1) ?: subsBefore.getOrNull(removeIdx - 1)
                } else {
                    subsBefore.firstOrNull { it != url }
                }
                operationScope.launch {
                    try {
                        plugins.removeSubscription(url)
                        tracker.clearSubscriptionNotice(url)
                        lastRemovingSubscriptionUrl = nextUrl
                        onStatus("已移除订阅")
                    } catch (e: Exception) {
                        onStatus(e.message ?: "移除失败")
                    } finally {
                        removingSubscription = null
                    }
                }
            },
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
