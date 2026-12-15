package tv.prism.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.sources.AccountEntitlementStatus
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.AccountStatus
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.sources.accountCredentialsFingerprint
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedStateVersion
import tv.prism.sources.accountInfoState
import tv.prism.sources.clearAccountFeeds
import tv.prism.sources.clearAccountInfo
import tv.prism.sources.fetchAccountInfo
import tv.prism.sources.markAccountFeedSessionConfirmed
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.tvClickable

private const val CLOUD_ACCOUNT_AUTO_REFRESH_MS = 60_000L

internal fun Plugin.supportsCloudAccount(): Boolean =
    capabilities.hasAccountFeeds ||
        capabilities.has("accountInfo") ||
        metadata.optBoolean("loginQr")

internal fun settingsCloudFeedFocusKey(pluginId: String, type: AccountFeedType): String =
    "settings-cloud-feed:$pluginId:${type.wireValue}"

internal fun settingsCloudPlaylistFocusKey(pluginId: String, item: AccountPlaylistItem): String =
    "settings-cloud-sheet:$pluginId:${item.id.ifBlank { item.dedupKey }}"

private enum class CloudAccountVisualState {
    LOGGED_IN,
    LOGGED_OUT,
    EXPIRED,
    DISABLED,
}

private fun resolveCloudAccountVisualState(
    plugin: Plugin,
    info: PluginAccountInfo?,
    plugins: Plugins,
): CloudAccountVisualState {
    if (!plugin.enabled) return CloudAccountVisualState.DISABLED
    if (plugin.capabilities.has("accountInfo")) {
        when (info?.status) {
            AccountStatus.AUTHENTICATED -> return CloudAccountVisualState.LOGGED_IN
            AccountStatus.EXPIRED -> return CloudAccountVisualState.EXPIRED
            AccountStatus.UNAUTHENTICATED -> return CloudAccountVisualState.LOGGED_OUT
            AccountStatus.UNKNOWN, null -> Unit
        }
    }
    if (plugin.capabilities.hasAccountFeeds) {
        return if (plugins.accountFeedEligibility(plugin, info) == AccountFeedEntryEligibility.READY) {
            CloudAccountVisualState.LOGGED_IN
        } else {
            CloudAccountVisualState.LOGGED_OUT
        }
    }
    return CloudAccountVisualState.LOGGED_OUT
}

private fun cloudAccountBadgeText(info: PluginAccountInfo?): String {
    if (info == null) return ""
    val level = info.level.trim()
    val activeEntitlement = info.entitlements
        .firstOrNull { it.status == AccountEntitlementStatus.ACTIVE }
        ?.name
        ?.trim()
        .orEmpty()
    return listOf(level, activeEntitlement).filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

private fun cloudFeedCapabilitiesSummary(plugin: Plugin): String {
    val parts = buildList {
        if (plugin.capabilities.dailyRecommend) add("每日推荐")
        if (plugin.capabilities.personalRadar) add("私人雷达")
        if (plugin.capabilities.userPlaylists) add("账号歌单")
    }
    return if (parts.isEmpty()) {
        "前往「我的 → 云端」浏览该音源的云端内容"
    } else {
        "前往「我的 → 云端」查看${parts.joinToString("、")}"
    }
}

/**
 * Room-06.3「设置 → 云端账号」: dedicated solely to account lifecycle management
 * (status inspection, QR/config login, enable disabled sources, safe per-source logout,
 * and a shortcut to「我的 → 云端」), without duplicating cloud feeds or playlists here.
 */
@Composable
internal fun CloudAccountsSection(
    allPlugins: List<Plugin>,
    plugins: Plugins,
    @Suppress("UNUSED_PARAMETER") feedRefreshNonce: Int,
    operationScope: CoroutineScope,
    navFocus: FocusRequester,
    entry: FocusAnchor,
    entryEdge: Modifier,
    entryUpScrollsBack: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    sourceConfigFocus: (String) -> FocusAnchor,
    @Suppress("UNUSED_PARAMETER") detailFocus: (String) -> FocusRequester,
    onOpenPluginConfig: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenAccountFeed: (Plugin, AccountFeedType, String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenPlaylist: (Plugin, AccountPlaylistItem, String) -> Unit,
    onAddSource: () -> Unit,
    onOpenSources: () -> Unit,
    onStatus: (String) -> Unit,
    onOpenCloudLibrary: ((String) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val context = LocalContext.current
    val viewport = currentPrismViewport()
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val panelWidth = minOf(LocalSettingsPanelWidth.current, viewport.pageBodyWidth)
    val accountCache by plugins.accountInfoState(context).collectAsState()
    val accountFeedVersion by plugins.accountFeedStateVersion().collectAsState()

    val accountPlugins = remember(allPlugins) {
        val supported = allPlugins.filter { it.supportsCloudAccount() }
        supported.filter { it.enabled } + supported.filterNot { it.enabled }
    }

    var selectedPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    val activePlugin = remember(accountPlugins, selectedPluginId) {
        accountPlugins.firstOrNull { it.id == selectedPluginId } ?: accountPlugins.firstOrNull()
    }

    var qrLoginPlugin by remember { mutableStateOf<Plugin?>(null) }
    var logoutConfirmPlugin by remember { mutableStateOf<Plugin?>(null) }
    var loggingOutId by remember { mutableStateOf<String?>(null) }
    var enablingId by remember { mutableStateOf<String?>(null) }
    var refreshingAccountId by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    val qrLoginFocus = remember { FocusRequester() }
    val logoutFocus = remember { FocusRequester() }
    val cardRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val pluginIdsKey = remember(accountPlugins) { accountPlugins.map { it.id } }
    remember(pluginIdsKey) {
        accountPlugins.forEach { cardRequesters.getOrPut(it.id) { FocusRequester() } }
        true
    }
    SideEffect {
        val activeIds = accountPlugins.mapTo(HashSet()) { it.id }
        cardRequesters.keys.retainAll(activeIds)
    }
    var logoutReturnToCard by remember { mutableStateOf(false) }
    val tabActive = LocalShellTabActive.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused

    RestoreFocusAfterDialog(
        open = qrLoginPlugin != null,
        origin = qrLoginFocus,
        fallback = { activePlugin?.let { cardRequesters[it.id] } ?: entry.requester },
        enabled = tabActive,
    )
    RestoreFocusAfterDialog(
        open = logoutConfirmPlugin != null,
        origin = if (logoutReturnToCard) {
            activePlugin?.let { cardRequesters[it.id] } ?: entry.requester
        } else {
            logoutFocus
        },
        fallback = { activePlugin?.let { cardRequesters[it.id] } ?: entry.requester },
        enabled = tabActive,
    )

    // Auto-refresh stale display-only account info for the active plugin (never fetches feeds/playlists).
    LaunchedEffect(activePlugin?.id, activePlugin?.enabled, refreshNonce) {
        val target = activePlugin ?: return@LaunchedEffect
        if (!target.enabled || !target.capabilities.has("accountInfo") || target.source.isBlank()) return@LaunchedEffect
        val existing = plugins.accountInfoState(context).value[target.id]
        val stale =
            existing == null ||
                existing.credentialsFingerprint != target.accountCredentialsFingerprint() ||
                (System.currentTimeMillis() - existing.checkedAt) >= CLOUD_ACCOUNT_AUTO_REFRESH_MS
        if (stale) {
            refreshingAccountId = target.id
            try {
                plugins.fetchAccountInfo(target, context)
            } finally {
                if (refreshingAccountId == target.id) refreshingAccountId = null
            }
        }
    }

    if (accountPlugins.isEmpty()) {
        SettingsCategoryBanner(
            title = "云端账号",
            subtitle = if (allPlugins.isEmpty()) "尚未添加音源" else "暂无支持云端账号的音源",
            warmVinyl = false,
            hideSubtitleOnShort = true,
        )
        Text(
            text = if (allPlugins.isEmpty()) {
                "添加支持云端账号或扫码登录的音源后，即可在此登录、管理账号状态，并在「我的 → 云端」浏览同步内容。"
            } else {
                "当前已安装的 ${allPlugins.size} 个音源未声明账号登录或云端歌单能力。添加支持账号的音源后，即可在此管理。"
            },
            color = c.muted,
            fontSize = 13.5.sp,
            lineHeight = 22.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        SettingsCard {
            SettingsRow(
                label = "添加音源",
                description = "粘贴插件或订阅地址 · 支持手机扫码代填",
                leadingIcon = "plus",
                modifier = Modifier
                    .focusAnchor(entry)
                    .then(entryEdge)
                    .rememberFocus(bodyFocusMemory),
                onActivate = onAddSource,
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
            SettingsDivider()
            SettingsRow(
                label = "音源管理",
                description = if (allPlugins.isEmpty()) "前往音源管理页面" else "查看或管理已安装的 ${allPlugins.size} 个音源",
                leadingIcon = "layers",
                modifier = edgeToRail.rememberFocus(bodyFocusMemory),
                onActivate = onOpenSources,
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
        }
        return
    }

    val accountStates = remember(accountPlugins, accountCache, accountFeedVersion) {
        accountPlugins.associate { it.id to resolveCloudAccountVisualState(it, accountCache[it.id], plugins) }
    }
    val loggedInCount = accountStates.values.count { it == CloudAccountVisualState.LOGGED_IN }
    val expiredCount = accountStates.values.count { it == CloudAccountVisualState.EXPIRED }
    val disabledCount = accountStates.values.count { it == CloudAccountVisualState.DISABLED }
    val bannerSubtitle = buildList {
        if (loggedInCount > 0) add("$loggedInCount 个已登录")
        if (expiredCount > 0) add("$expiredCount 个登录已过期")
        if (disabledCount > 0 && loggedInCount == 0 && expiredCount == 0) add("$disabledCount 个已停用")
        if (isEmpty()) add("${accountPlugins.size} 个支持账号的音源 · 尚未登录")
    }.joinToString(" · ")

    SettingsCategoryBanner(
        title = "云端账号",
        subtitle = bannerSubtitle,
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )

    val columns = if (panelWidth >= 420.dp) 2 else 1
    val rows = remember(accountPlugins, columns) { accountPlugins.chunked(columns) }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rows.forEachIndexed { rowIndex, rowPlugins ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowPlugins.forEachIndexed { colIndex, plugin ->
                    val globalIndex = rowIndex * columns + colIndex
                    val info = accountCache[plugin.id]
                    val state = accountStates.getValue(plugin.id)
                    val isSelected = plugin.id == activePlugin?.id
                    val requester = remember(plugin.id) { cardRequesters.getOrPut(plugin.id) { FocusRequester() } }
                    val leftRequester = if (colIndex > 0) cardRequesters[rowPlugins[colIndex - 1].id] else null
                    val rightRequester = if (colIndex + 1 < rowPlugins.size) cardRequesters[rowPlugins[colIndex + 1].id] else null

                    val navModifier = Modifier
                        .then(if (globalIndex == 0) Modifier.focusAnchor(entry) else Modifier)
                        .focusRequester(requester)
                        .then(
                            when {
                                rowIndex == 0 && (colIndex == 0 || !viewport.isTwoColumnSettingsCapable) -> entryEdge
                                colIndex == 0 -> edgeToRail
                                else -> Modifier
                            },
                        )
                        .then(if (rowIndex == 0 && colIndex > 0 && viewport.isTwoColumnSettingsCapable) entryUpScrollsBack else Modifier)
                        .focusProperties {
                            if (rowIndex == 0 && colIndex > 0 && viewport.isTwoColumnSettingsCapable) {
                                up = navFocus
                            }
                            if (leftRequester != null) left = leftRequester
                            right = rightRequester ?: FocusRequester.Cancel
                        }
                        .rememberFocus(bodyFocusMemory)

                    CloudAccountProfileCard(
                        plugin = plugin,
                        info = info,
                        state = state,
                        loading = refreshingAccountId == plugin.id,
                        selected = isSelected,
                        avatarIndex = globalIndex,
                        onClick = { selectedPluginId = plugin.id },
                        modifier = Modifier
                            .weight(1f)
                            .then(navModifier),
                    )
                }
                if (columns == 2 && rowPlugins.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    val current = activePlugin ?: return
    val currentInfo = accountCache[current.id]
    val currentState = accountStates.getValue(current.id)
    val currentCanLoginQr = current.metadata.optBoolean("loginQr")
    val currentBadge = remember(currentInfo) { cloudAccountBadgeText(currentInfo) }
    val currentHasCloudContent =
        currentState == CloudAccountVisualState.LOGGED_IN && current.capabilities.hasAccountFeeds
    var enableRowFocused by remember(current.id) { mutableStateOf(false) }
    var cloudContentRowFocused by remember(current.id) { mutableStateOf(false) }
    var logoutRowFocused by remember(current.id) { mutableStateOf(false) }
    val latestCurrentState by rememberUpdatedState(currentState)
    val latestHasCloudContent by rememberUpdatedState(currentHasCloudContent)
    LaunchedEffect(
        current.id,
        currentState,
        currentHasCloudContent,
        windowFocused,
        tabActive,
        logoutConfirmPlugin != null,
        qrLoginPlugin != null,
    ) {
        val enableLost = enableRowFocused && currentState != CloudAccountVisualState.DISABLED
        val cloudLost = cloudContentRowFocused && !currentHasCloudContent
        val logoutLost = logoutRowFocused && currentState != CloudAccountVisualState.LOGGED_IN
        if ((enableLost || cloudLost || logoutLost) &&
            windowFocused &&
            tabActive &&
            logoutConfirmPlugin == null &&
            qrLoginPlugin == null
        ) {
            if (enableLost) enableRowFocused = false
            if (cloudLost) cloudContentRowFocused = false
            if (logoutLost) logoutRowFocused = false
            if (!latestInTouchMode) {
                withFrameNanos { }
                val configAnchor = sourceConfigFocus(current.id)
                val recovered =
                    cardRequesters[current.id]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true ||
                        configAnchor.requestIfAttached() ||
                        entry.requestIfAttached()
                if (!recovered) {
                    runCatching { entry.requester.requestFocus() }
                }
            }
        }
    }
    val currentStateHint = when (currentState) {
        CloudAccountVisualState.LOGGED_IN -> listOf("已登录", currentBadge).filter { it.isNotBlank() }.joinToString(" · ")
        CloudAccountVisualState.EXPIRED -> "登录已过期"
        CloudAccountVisualState.LOGGED_OUT -> if (refreshingAccountId == current.id) "检查中…" else "未登录"
        CloudAccountVisualState.DISABLED -> "已停用 · 不可用"
    }

    if (currentState == CloudAccountVisualState.EXPIRED) {
        Text(
            text = "${current.displayName} 的登录状态已过期，请重新登录或更新账号配置。",
            color = c.danger,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }

    SettingsCard(
        title = "${current.displayName} · 账号管理",
        hint = currentStateHint,
    ) {
        var hasPreviousRow = false

        if (currentState == CloudAccountVisualState.DISABLED) {
            val enablingThis = enablingId == current.id
            SettingsRow(
                label = if (enablingThis) "正在启用…" else "启用音源",
                description = "当前音源已停用，启用后即可登录账号并使用云端功能",
                leadingIcon = "enabled",
                modifier = edgeToRail
                    .onFocusChanged { if (it.hasFocus || latestCurrentState == CloudAccountVisualState.DISABLED) enableRowFocused = it.hasFocus }
                    .rememberFocus(bodyFocusMemory),
                onActivate = {
                    if (enablingId != null) return@SettingsRow
                    operationScope.launch {
                        enablingId = current.id
                        try {
                            plugins.setEnabled(current.id, true)
                            refreshNonce++
                            onStatus("已启用「${current.displayName}」")
                            if (!latestInTouchMode) {
                                withFrameNanos {}
                                runCatching {
                                    (cardRequesters[current.id] ?: entry.requester).requestFocus()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onStatus(e.message ?: "启用音源失败")
                        } finally {
                            if (enablingId == current.id) enablingId = null
                        }
                    }
                },
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
            hasPreviousRow = true
        } else {
            if (currentHasCloudContent) {
                SettingsRow(
                    label = "查看云端内容",
                    description = cloudFeedCapabilitiesSummary(current),
                    leadingIcon = "cloud",
                    modifier = edgeToRail
                        .onFocusChanged { if (it.hasFocus || latestHasCloudContent) cloudContentRowFocused = it.hasFocus }
                        .rememberFocus(bodyFocusMemory),
                    onActivate = {
                        if (onOpenCloudLibrary != null) {
                            onOpenCloudLibrary(current.id)
                        } else {
                            onStatus("请前往「我的 → 云端」查看「${current.displayName}」")
                        }
                    },
                ) {
                    Glyph("chevR", Modifier.size(16.dp), c.muted)
                }
                hasPreviousRow = true
            }

            if (currentCanLoginQr) {
                if (hasPreviousRow) SettingsDivider()
                val qrLabel = when (currentState) {
                    CloudAccountVisualState.EXPIRED -> "重新登录"
                    CloudAccountVisualState.LOGGED_IN -> "重新扫码登录"
                    CloudAccountVisualState.LOGGED_OUT -> "扫码登录"
                    CloudAccountVisualState.DISABLED -> "扫码登录"
                }
                val qrDescription = when (currentState) {
                    CloudAccountVisualState.EXPIRED -> "重新扫码恢复登录状态，成功后自动保存"
                    CloudAccountVisualState.LOGGED_IN -> "重新扫码刷新凭据或切换登录账号"
                    CloudAccountVisualState.LOGGED_OUT -> "使用对应平台 App 扫描二维码确认，成功后自动保存"
                    CloudAccountVisualState.DISABLED -> ""
                }
                SettingsRow(
                    label = qrLabel,
                    description = qrDescription,
                    leadingIcon = "qr",
                    modifier = Modifier
                        .focusRequester(qrLoginFocus)
                        .then(edgeToRail)
                        .rememberFocus(bodyFocusMemory),
                    onActivate = { qrLoginPlugin = current },
                ) {
                    Glyph("chevR", Modifier.size(16.dp), c.muted)
                }
                hasPreviousRow = true
            }
        }

        if (hasPreviousRow) SettingsDivider()
        val configDesc = when (currentState) {
            CloudAccountVisualState.DISABLED -> "查看或编辑音源参数与账号配置"
            CloudAccountVisualState.LOGGED_IN -> listOfNotNull(
                currentInfo?.profile?.nickname?.trim()?.takeIf { it.isNotBlank() },
                currentBadge.takeIf { it.isNotBlank() },
                "查看或编辑 Cookie、重置配置",
            ).joinToString(" · ")
            CloudAccountVisualState.EXPIRED -> "手动更新 Cookie 或重置当前音源配置"
            CloudAccountVisualState.LOGGED_OUT -> if (currentCanLoginQr) {
                "手动填写 Cookie 或查看音源配置信息"
            } else {
                "填写账号 Cookie 或配置参数以登录"
            }
        }
        SettingsRow(
            label = "账号配置",
            description = configDesc,
            leadingIcon = "settings",
            modifier = Modifier
                .focusAnchor(sourceConfigFocus(current.id))
                .then(edgeToRail)
                .rememberFocus(bodyFocusMemory),
            onActivate = { onOpenPluginConfig(current.id) },
        ) {
            Glyph("chevR", Modifier.size(16.dp), c.muted)
        }
    }

    if (currentState == CloudAccountVisualState.LOGGED_IN) {
        val loggingOutThis = loggingOutId == current.id
        SettingsCard("管理") {
            CloudAccountDestructiveRow(
                label = if (loggingOutThis) "正在退出登录…" else "退出登录",
                description = "仅清除「${current.displayName}」的登录凭据与账号缓存，不影响本机收藏和其他音源",
                leadingIcon = "trash",
                onActivate = {
                    if (loggingOutId == null) {
                        logoutReturnToCard = false
                        logoutConfirmPlugin = current
                    }
                },
                modifier = Modifier
                    .focusRequester(logoutFocus)
                    .onFocusChanged { if (it.hasFocus || latestCurrentState == CloudAccountVisualState.LOGGED_IN) logoutRowFocused = it.hasFocus }
                    .then(edgeToRail)
                    .rememberFocus(bodyFocusMemory),
            )
        }
    }

    SettingsCard("音源") {
        SettingsRow(
            label = "音源管理",
            description = "管理全部 ${allPlugins.size} 个音源的添加、启停与排序",
            leadingIcon = "layers",
            modifier = edgeToRail.rememberFocus(bodyFocusMemory),
            onActivate = onOpenSources,
        ) {
            Glyph("chevR", Modifier.size(16.dp), c.muted)
        }
    }

    qrLoginPlugin?.let { target ->
        PluginLoginQr(
            plugin = target,
            client = plugins.client,
            onClose = { qrLoginPlugin = null },
            onApplied = { returned ->
                val latest = plugins.state.value.plugins.firstOrNull { it.id == target.id } ?: error("音源已移除")
                val merged = JSONObject(latest.variables.toString())
                returned.keys().forEach { key -> merged.put(key, returned.optString(key)) }
                plugins.setVariables(target.id, merged)
                plugins.clearAccountFeeds(target.id)
                plugins.markAccountFeedSessionConfirmed(target.id)
                if (latest.capabilities.has("accountInfo") && latest.source.isNotBlank()) {
                    operationScope.launch {
                        refreshingAccountId = target.id
                        try {
                            plugins.fetchAccountInfo(latest.copy(variables = merged), context)
                        } finally {
                            if (refreshingAccountId == target.id) refreshingAccountId = null
                        }
                    }
                }
                refreshNonce++
                onStatus(
                    if (returned.length() > 0) "扫码登录成功，已写入 ${returned.length()} 项配置"
                    else "扫码登录成功，登录状态已生效",
                )
            },
        )
    }

    logoutConfirmPlugin?.let { target ->
        PrismConfirmDialog(
            title = "退出「${target.displayName}」登录？",
            message = "将清除该音源的登录凭据、Cookie 与账号缓存，之后可随时重新登录。本机收藏、自建歌单及其他音源账号均不受影响。",
            confirmLabel = "退出登录",
            onDismiss = {
                logoutReturnToCard = false
                logoutConfirmPlugin = null
            },
            onConfirm = {
                logoutReturnToCard = true
                logoutConfirmPlugin = null
                operationScope.launch {
                    loggingOutId = target.id
                    try {
                        val failures = plugins.resetConfiguration(target.id)
                        plugins.clearAccountInfo(target.id, context)
                        plugins.clearAccountFeeds(target.id)
                        val updated = plugins.state.value.plugins.firstOrNull { it.id == target.id }
                        if (updated != null && updated.enabled && updated.capabilities.has("accountInfo") && updated.source.isNotBlank()) {
                            runCatching { plugins.fetchAccountInfo(updated, context) }
                        }
                        refreshNonce++
                        onStatus(
                            if (failures.isEmpty()) "已退出「${target.displayName}」登录"
                            else failures.joinToString("；"),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onStatus(e.message ?: "退出登录失败")
                    } finally {
                        if (loggingOutId == target.id) loggingOutId = null
                    }
                }
            },
            confirmIcon = "trash",
            destructive = true,
        )
    }
}

@Composable
private fun CloudAccountDestructiveRow(
    label: String,
    description: String,
    leadingIcon: String,
    onActivate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val compact = currentPrismViewport().isCompactWidth
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .keepFocusVisible()
            .rowFocus(destructive = true)
            .tvClickable(onActivate, role = Role.Button)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
    ) {
        Glyph(leadingIcon, Modifier.size(19.dp), c.danger)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                color = c.danger,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 21.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
                color = c.muted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph("chevR", Modifier.size(16.dp), c.danger.copy(alpha = 0.8f))
    }
}

@Composable
private fun CloudAccountProfileCard(
    plugin: Plugin,
    info: PluginAccountInfo?,
    state: CloudAccountVisualState,
    loading: Boolean,
    selected: Boolean,
    avatarIndex: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(14.dp)
    val nickname = info?.profile?.nickname?.trim().orEmpty()
    val avatarUrl = info?.profile?.avatar?.trim().orEmpty()
    val badge = remember(info) { cloudAccountBadgeText(info) }
    val expired = state == CloudAccountVisualState.EXPIRED
    val disabled = state == CloudAccountVisualState.DISABLED
    val loggedIn = state == CloudAccountVisualState.LOGGED_IN

    val primaryLabel = when {
        loggedIn && nickname.isNotBlank() -> nickname
        else -> plugin.displayName
    }
    val secondaryLabel = when (state) {
        CloudAccountVisualState.LOGGED_IN -> buildList {
            if (nickname.isNotBlank()) add(plugin.displayName)
            add("已登录")
            if (badge.isNotBlank()) add(badge)
            if (loading) add("刷新中…")
        }.joinToString(" · ")
        CloudAccountVisualState.EXPIRED -> buildList {
            if (nickname.isNotBlank()) add(nickname)
            add("登录已过期")
        }.joinToString(" · ")
        CloudAccountVisualState.LOGGED_OUT -> if (loading) "正在检查登录状态…" else "未登录"
        CloudAccountVisualState.DISABLED -> "已停用 · 不可用"
    }

    val bgBrush = if (selected) {
        Brush.linearGradient(
            listOf(
                c.accent.copy(alpha = 0.16f),
                c.accent.copy(alpha = 0.04f),
            ),
        )
    } else {
        Brush.linearGradient(listOf(c.lift, c.lift))
    }
    val borderColor = when {
        selected -> c.accent.copy(alpha = 0.48f)
        expired -> c.danger.copy(alpha = 0.36f)
        else -> c.line
    }

    Row(
        modifier
            .heightIn(min = 66.dp)
            .keepFocusVisible()
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, borderColor, shape)
            .semantics { this.selected = selected }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CloudAccountAvatar(
            nickname = if (loggedIn) nickname else "",
            avatarUrl = if (loggedIn) avatarUrl else "",
            plugin = plugin,
            avatarIndex = avatarIndex,
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = primaryLabel,
                color = when {
                    expired -> c.danger
                    disabled -> c.muted
                    else -> c.foreground
                },
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = secondaryLabel,
                color = when {
                    expired -> c.danger.copy(alpha = 0.85f)
                    loggedIn -> c.accent.copy(alpha = 0.90f)
                    else -> c.muted
                },
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Glyph("check", Modifier.size(16.dp), c.accent)
        }
    }
}

@Composable
private fun CloudAccountAvatar(
    nickname: String,
    avatarUrl: String,
    plugin: Plugin,
    avatarIndex: Int,
) {
    val c = LocalPrismColors.current
    if (avatarUrl.isNotBlank()) {
        MusicArtwork(
            title = nickname.ifBlank { plugin.displayName },
            artwork = avatarUrl,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .border(1.dp, c.line, CircleShape),
            sampleSize = 128,
            circular = true,
        )
        return
    }
    if (nickname.isNotBlank()) {
        val initial = remember(nickname) {
            String(Character.toChars(nickname.codePointAt(0))).uppercase(Locale.ROOT)
        }
        val gradient = if (avatarIndex % 2 == 0) {
            listOf(Color(0xFFE7B38B), Color(0xFF874350))
        } else {
            listOf(Color(0xFF7693CF), Color(0xFF3B4366))
        }
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(gradient)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                color = Color(0xFFFFF2DF),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        return
    }
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(c.panel)
            .border(1.dp, c.line, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        PlatformIcon(plugin.platform, Modifier.size(22.dp))
    }
}
