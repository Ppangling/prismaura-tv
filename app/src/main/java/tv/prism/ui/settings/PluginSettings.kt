package tv.prism.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.sources.AccountFeedType
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.sources.PluginRenew
import tv.prism.sources.Plugins
import tv.prism.sources.SourcePlatforms
import tv.prism.sources.accountCredentialsFingerprint
import tv.prism.sources.accountInfoState
import tv.prism.sources.clearAccountFeeds
import tv.prism.sources.clearAccountInfo
import tv.prism.sources.fetchAccountInfo
import tv.prism.sources.markAccountFeedSessionConfirmed
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfigChoice
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PluginConfig(
    plugin: Plugin,
    entry: FocusAnchor,
    memory: MutableState<FocusRequester?>,
    onBack: () -> Unit,
    plugins: Plugins,
    busy: Boolean,
    operationScope: kotlinx.coroutines.CoroutineScope,
    onStatus: (String) -> Unit,
    searchSource: () -> Unit,
    onPhoneForm:
        (List<Pair<String, String>>, Map<String, String>, () -> Unit, (Map<String, String>) -> Unit) -> Unit,
    returningFeed: AccountFeedType? = null,
    onFeedReturnHandled: (AccountFeedType) -> Unit = {},
    onOpenAccountFeed: (AccountFeedType) -> Unit = {},
    onAccountFeedsCleared: () -> Unit = {},
    canAutoFocus: () -> Boolean = { true },
    onAutoFocusDone: () -> Unit = {},
    navFocus: FocusRequester? = null,
) {
    val c = LocalPrismColors.current
    val context = LocalContext.current
    val deviceProfile = LocalDeviceProfile.current
    val viewport = LocalPrismViewport.current
    val compactWidth = viewport.isCompactWidth
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val inputMode = LocalInputModeManager.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    fun shouldAutoFocus(): Boolean = canAutoFocus() && !latestInTouchMode
    val fields = plugin.metadata.optJSONArray("userVariables") ?: JSONArray()
    /* 缺 key 的字段不画，也不进焦点链：两边数量对不上会留下一环永远按不到的空位。 */
    val entries =
        remember(plugin.id) {
            buildList {
                for (i in 0 until fields.length()) {
                    val declared = fields.optJSONObject(i) ?: continue
                    val declaredKey = declared.optString("key")
                    if (declaredKey.isNotBlank()) add(declared to declaredKey)
                }
            }
        }
    val values =
        remember(plugin.id) {
            mutableStateMapOf<String, String>().also { map ->
                for (i in 0 until fields.length()) fields.optJSONObject(i)?.let { f ->
                    val k = f.optString("key")
                    if (k.isNotBlank()) map[k] = plugin.variables.optString(k)
                }
            }
        }
    val canAccountInfo = plugin.capabilities.has("accountInfo")
    val feedTypes = buildList {
        if (plugin.capabilities.userPlaylists) add(AccountFeedType.USER_PLAYLISTS)
        if (plugin.capabilities.dailyRecommend) add(AccountFeedType.DAILY_RECOMMEND)
        if (plugin.capabilities.personalRadar) add(AccountFeedType.PERSONAL_RADAR)
    }
    val accountCache by plugins.accountInfoState(context).collectAsState()
    val accountInfo = accountCache[plugin.id]
    var accountLoading by remember(plugin.id) { mutableStateOf(false) }
    var accountRefreshToken by remember(plugin.id) { mutableIntStateOf(0) }
    /* 手动「刷新账号状态」时顺带续期：renewing 是进行态，renewLabel 是临时的结果提示（10 秒后自动清空） */
    var accountRenewing by remember(plugin.id) { mutableStateOf(false) }
    var accountRenewLabel by remember(plugin.id) { mutableStateOf<String?>(null) }
    var clockTick by remember(plugin.id) { mutableLongStateOf(System.currentTimeMillis()) }
    val hasFields = entries.isNotEmpty()
    val canLoginQr = plugin.metadata.optBoolean("loginQr")
    val loginOpen = remember(plugin.id) { mutableStateOf(false) }
    var manualOpen by remember(plugin.id) { mutableStateOf(false) }
    var infoOpen by remember(plugin.id) { mutableStateOf(false) }
    var platformOpen by remember(plugin.id) { mutableStateOf(false) }
    var resetOpen by remember(plugin.id) { mutableStateOf(false) }
    var resetting by remember(plugin.id) { mutableStateOf(false) }
    var saving by remember(plugin.id) { mutableStateOf(false) }
    var error by remember(plugin.id) { mutableStateOf("") }
    val backFocus = remember(plugin.id) { FocusRequester() }
    val accountRefreshFocus = remember(plugin.id) { FocusRequester() }
    val feedFocuses = remember(plugin.id) { AccountFeedType.entries.associateWith { FocusRequester() } }
    val manualFocus = remember(plugin.id) { FocusRequester() }
    val infoFocus = remember(plugin.id) { FocusRequester() }
    val resetFocus = remember(plugin.id) { FocusRequester() }
    val platformFocus = remember(plugin.id) { FocusRequester() }
    val loginFocus = remember(plugin.id) { FocusRequester() }
    val bottomFocus = remember(plugin.id) { FocusRequester() }
    var lastSettingsRowFocus by remember(plugin.id) { mutableStateOf(infoFocus) }
    val scope = rememberCoroutineScope()
    val firstFeedFocus = feedTypes.firstOrNull()?.let { feedFocuses.getValue(it) }
    val lastFeedFocus = feedTypes.lastOrNull()?.let { feedFocuses.getValue(it) }
    val firstFocus =
        when {
            canLoginQr -> loginFocus
            hasFields -> manualFocus
            firstFeedFocus != null -> firstFeedFocus
            else -> infoFocus
        }
    val afterAccount =
        when {
            canLoginQr -> loginFocus
            hasFields -> manualFocus
            firstFeedFocus != null -> firstFeedFocus
            else -> infoFocus
        }
    val afterLogin =
        when {
            hasFields -> manualFocus
            firstFeedFocus != null -> firstFeedFocus
            else -> infoFocus
        }
    val afterManual = firstFeedFocus ?: infoFocus
    val beforeFeeds =
        when {
            hasFields -> manualFocus
            canLoginQr -> loginFocus
            canAccountInfo -> accountRefreshFocus
            else -> backFocus
        }
    val beforeSettings =
        when {
            lastFeedFocus != null -> lastFeedFocus
            hasFields -> manualFocus
            canLoginQr -> loginFocus
            canAccountInfo -> accountRefreshFocus
            else -> backFocus
        }
    val dirty = entries.any { (_, key) -> values[key].orEmpty() != plugin.variables.optString(key) }
    /* Display-only account check: never gates playback, quality selection, or plugin invocation.
       allowRenew 只在用户亲手点「刷新账号状态」时为 true：先让插件续一次凭据，再用最新凭据查状态。
       自动检查（进入页面、凭据变更后）保持原路径，不会主动换票。 */
    fun refreshAccountInfo(target: Plugin? = null, allowRenew: Boolean = false) {
        if (!canAccountInfo) return
        val resolved =
            target ?: plugins.state.value.plugins.firstOrNull { it.id == plugin.id } ?: plugin
        val token = ++accountRefreshToken
        accountLoading = true
        if (allowRenew) {
            accountRenewing = true
            accountRenewLabel = null
        }
        operationScope.launch {
            var current = resolved
            var renewed: PluginRenew.RenewResult? = null
            try {
                if (allowRenew && resolved.capabilities.has("renewLogin")) {
                    renewed = try {
                        PluginRenew.renewNow(plugins, resolved, context)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        PluginRenew.RenewResult(PluginRenew.RenewOutcome.FAILED, e.message)
                    }
                    /* 续期会写回新凭据：重新取一次音源，否则查状态用的还是旧凭据 */
                    if (renewed.outcome == PluginRenew.RenewOutcome.ROTATED) {
                        current = plugins.state.value.plugins.firstOrNull { it.id == plugin.id } ?: current
                    }
                }
                if (accountRefreshToken == token) accountRenewing = false
                plugins.fetchAccountInfo(current, context)
            } finally {
                if (accountRefreshToken == token) {
                    accountLoading = false
                    accountRenewing = false
                    clockTick = System.currentTimeMillis()
                    when (renewed?.outcome) {
                        PluginRenew.RenewOutcome.ROTATED -> accountRenewLabel = "已续期"
                        PluginRenew.RenewOutcome.SKIPPED -> accountRenewLabel = "无需续期"
                        PluginRenew.RenewOutcome.FAILED -> accountRenewLabel = "续期失败"
                        PluginRenew.RenewOutcome.NEEDS_LOGIN -> accountRenewLabel = "需重新登录"
                        null -> Unit
                    }
                }
            }
        }
    }

    /* 续期结果只在副标题位置停留 10 秒，不占常驻位置 */
    LaunchedEffect(accountRenewLabel) {
        if (accountRenewLabel != null) {
            delay(10_000)
            accountRenewLabel = null
        }
    }
    LaunchedEffect(plugin.id, canAccountInfo) {
        if (!canAccountInfo) return@LaunchedEffect
        val existing = plugins.accountInfoState(context).value[plugin.id]
        val stale =
            existing == null ||
                existing.credentialsFingerprint != plugin.accountCredentialsFingerprint() ||
                (System.currentTimeMillis() - existing.checkedAt) >= ACCOUNT_AUTO_REFRESH_MS
        if (stale && plugin.source.isNotBlank()) {
            refreshAccountInfo(plugin)
        }
        while (isActive) {
            delay(30_000)
            clockTick = System.currentTimeMillis()
        }
    }
    val tabActive = LocalShellTabActive.current
    val latestTabActive by rememberUpdatedState(tabActive)
    RestoreFocusAfterDialog(manualOpen, manualFocus, backFocus, enabled = tabActive)
    RestoreFocusAfterDialog(resetOpen, resetFocus, backFocus, enabled = tabActive)
    RestoreFocusAfterDialog(loginOpen.value, loginFocus, backFocus, enabled = tabActive)
    RestoreFocusAfterDialog(platformOpen, platformFocus, backFocus, enabled = tabActive)
    RestoreFocusAfterDialog(infoOpen, infoFocus, backFocus, enabled = tabActive)
    fun closeManual() {
        if (saving) return
        values.keys.toList().forEach { key -> values[key] = plugin.variables.optString(key) }
        manualOpen = false
        error = ""
    }
    fun saveManual() {
        if (saving) return
        if (!dirty) {
            closeManual()
            return
        }
        operationScope.launch {
            saving = true
            error = ""
            try {
                val merged = JSONObject(plugin.variables.toString())
                values.forEach { (key, value) -> merged.put(key, value) }
                plugins.setVariables(plugin.id, merged)
                if (canAccountInfo && plugin.source.isNotBlank()) {
                    refreshAccountInfo(plugin.copy(variables = merged))
                }
                onStatus("配置已保存")
                manualOpen = false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "保存失败"
            } finally {
                saving = false
            }
        }
    }
    var entryFocused by remember(plugin.id) { mutableStateOf(false) }
    LaunchedEffect(plugin.id, windowFocused, tabActive) {
        if (entryFocused || !windowFocused || !tabActive) return@LaunchedEffect
        val returnTarget = returningFeed
        if (!shouldAutoFocus()) {
            if (returnTarget != null) onFeedReturnHandled(returnTarget)
            entryFocused = true
            onAutoFocusDone()
            return@LaunchedEffect
        }
        val target = returnTarget?.takeIf { it in feedTypes }?.let { feedFocuses.getValue(it) } ?: firstFocus
        repeat(8) {
            withFrameNanos {}
            if (!windowFocused || !latestTabActive) return@LaunchedEffect
            if (!shouldAutoFocus()) {
                if (returnTarget != null) onFeedReturnHandled(returnTarget)
                entryFocused = true
                onAutoFocusDone()
                return@LaunchedEffect
            }
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            if (runCatching { target.requestFocus() }.getOrDefault(false)) {
                entryFocused = true
                if (returnTarget != null) onFeedReturnHandled(returnTarget)
                onAutoFocusDone()
                return@LaunchedEffect
            }
        }
        if (windowFocused && latestTabActive && shouldAutoFocus()) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            runCatching { backFocus.requestFocus() }
            entryFocused = true
            if (returnTarget != null) onFeedReturnHandled(returnTarget)
            onAutoFocusDone()
        }
    }
    /* Reset restores a freshly-installed source: variables emptied, cookies cleared, cached
    URLs invalidated. Partial success must report exactly which half failed. */
    fun resetConfiguration() {
        if (resetting) return
        operationScope.launch {
            resetting = true
            error = ""
            try {
                val failures = plugins.resetConfiguration(plugin.id)
                plugins.clearAccountInfo(plugin.id, context)
                plugins.clearAccountFeeds(plugin.id)
                onAccountFeedsCleared()
                val updated = plugins.state.value.plugins.firstOrNull { it.id == plugin.id }
                val stored = updated?.variables
                values.keys.toList().forEach { key ->
                    values[key] = stored?.optString(key).orEmpty()
                }
                if (canAccountInfo && updated != null && updated.source.isNotBlank()) {
                    refreshAccountInfo(updated)
                }
                if (failures.isEmpty()) onStatus("配置已重置") else error = failures.joinToString("；")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "重置失败"
            } finally {
                resetting = false
                if (!resetOpen && !latestInTouchMode && latestTabActive) {
                    scope.launch {
                        withFrameNanos {}
                        runCatching { resetFocus.requestFocus() }
                    }
                }
            }
        }
    }
    fun closeReset() {
        resetOpen = false
    }
    fun closeQr() {
        loginOpen.value = false
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlatformIcon(plugin.platform, Modifier.size(if (compactWidth) 32.dp else 42.dp))
            Spacer(Modifier.width(if (compactWidth) 10.dp else 14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (compactWidth) 2.dp else 4.dp)) {
                Text(
                    "${plugin.displayName}配置",
                    fontSize = if (compactWidth) 18.sp else 22.sp,
                    color = c.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        plugin.metadata
                            .optString("version")
                            .takeIf { it.isNotBlank() }
                            ?.let { "v$it" },
                        if (plugin.enabled) "已启用" else "已停用",
                    ).joinToString(" · "),
                    color = c.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            PrismAction(
                if (compactWidth) "返回" else "返回音源",
                { if (!saving) onBack() },
                Modifier.focusRequester(backFocus)
                    .focusProperties {
                        if (navFocus != null) up = navFocus
                        down = if (canAccountInfo) accountRefreshFocus else firstFocus
                    }
                    .rememberFocus(memory),
                compact = compactWidth,
            )
        }
        val configRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides configRevealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
        val configScroll = rememberScrollState()
        Column(
            Modifier.weight(1f)
                .fillMaxWidth()
                .viewportScrollFade(configScroll)
                .verticalScroll(configScroll)
                .padding(horizontal = 6.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (canAccountInfo) {
                PluginAccountCard(
                    info = accountInfo,
                    loading = accountLoading,
                    nowMs = clockTick,
                    renewing = accountRenewing,
                    renewLabel = accountRenewLabel,
                    refreshAction = {
                        PluginAccountRefreshAction(
                            loading = accountLoading,
                            renewing = accountRenewing,
                            onClick = { if (!accountLoading) refreshAccountInfo(allowRenew = true) },
                            modifier = Modifier.keepFocusVisible()
                                .focusRequester(accountRefreshFocus)
                                .focusProperties {
                                    up = backFocus
                                    down = afterAccount
                                }
                                .rememberFocus(memory),
                        )
                    },
                )
            }
            if (canLoginQr || hasFields) {
                /* The count only counts keys with a value: it neither validates required
                fields nor blocks saving. */
                if (canLoginQr)
                    PrismConfigChoice(
                        "扫码登录",
                        "使用对应平台 App 扫码，成功后自动保存",
                        "qr",
                        {
                            manualOpen = false
                            loginOpen.value = true
                        },
                        Modifier.fillMaxWidth()
                            .focusRequester(loginFocus)
                            .focusAnchor(entry)
                            .focusProperties {
                                up = if (canAccountInfo) accountRefreshFocus else backFocus
                                down = afterLogin
                            }
                            .rememberFocus(memory),
                    )
                if (hasFields) {
                    val filled =
                        entries.count { plugin.variables.optString(it.second).isNotBlank() }
                    PrismConfigChoice(
                        title = "手动填写",
                        subtitle = "${entries.size} 项 · 已填 $filled",
                        icon = "keyboard",
                        onClick = {
                            values.keys.toList().forEach { key ->
                                values[key] = plugin.variables.optString(key)
                            }
                            error = ""
                            manualOpen = true
                        },
                        modifier =
                            Modifier.fillMaxWidth()
                                .focusRequester(manualFocus)
                                .then(
                                    if (!canLoginQr)
                                        Modifier.focusAnchor(entry)
                                    else Modifier
                                )
                                .focusProperties {
                                    up =
                                        when {
                                            canLoginQr -> loginFocus
                                            canAccountInfo -> accountRefreshFocus
                                            else -> backFocus
                                        }
                                    down = afterManual
                                }
                                .rememberFocus(memory),
                    )
                }
            }
            if (feedTypes.isNotEmpty()) {
                Text(
                    "账号内容",
                    color = c.muted,
                    fontSize = 11.sp,
                    letterSpacing = 1.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
                feedTypes.forEachIndexed { index, feedType ->
                    val feedFocus = feedFocuses.getValue(feedType)
                    val upTarget =
                        feedTypes.getOrNull(index - 1)?.let { feedFocuses.getValue(it) }
                            ?: beforeFeeds
                    val downTarget =
                        feedTypes.getOrNull(index + 1)?.let { feedFocuses.getValue(it) }
                            ?: infoFocus
                    val (feedSubtitle, feedIcon) =
                        when (feedType) {
                            AccountFeedType.USER_PLAYLISTS ->
                                (if (plugin.enabled) "浏览当前账号下的歌单并打开曲目列表" else "该音源已停用，启用后可查看") to "queue"
                            AccountFeedType.DAILY_RECOMMEND ->
                                (if (plugin.enabled) "查看当前账号的今日推荐歌曲" else "该音源已停用，启用后可查看") to "aurora"
                            AccountFeedType.PERSONAL_RADAR ->
                                (if (plugin.enabled) "查看当前账号的个性化推荐歌曲" else "该音源已停用，启用后可查看") to "radio"
                        }
                    PrismConfigChoice(
                        title = feedType.title,
                        subtitle = feedSubtitle,
                        icon = feedIcon,
                        onClick = {
                            if (!plugin.enabled) onStatus("请先在音源列表中启用「${plugin.displayName}」")
                            else onOpenAccountFeed(feedType)
                        },
                        modifier =
                            Modifier.fillMaxWidth()
                                .focusRequester(feedFocus)
                                .then(
                                    if (!canLoginQr && !hasFields && index == 0)
                                        Modifier.focusAnchor(entry)
                                    else Modifier
                                )
                                .focusProperties {
                                    up = upTarget
                                    down = downTarget
                                }
                                .rememberFocus(memory),
                    )
                }
            }
            val footerMayWrap = compactWidth || viewport.isLargeFont || viewport.pageBodyWidth < 540.dp
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrismAction(
                    "音源信息",
                    {
                        infoOpen = true
                        platformOpen = false
                    },
                    Modifier.keepFocusVisible()
                        .focusRequester(infoFocus)
                        .onFocusChanged { if (it.isFocused) lastSettingsRowFocus = infoFocus }
                        .then(
                            if (firstFeedFocus == null && !canLoginQr && !hasFields)
                                Modifier.focusAnchor(entry)
                            else Modifier
                        )
                        .focusProperties {
                            up = beforeSettings
                            if (!footerMayWrap) down = bottomFocus
                            right = platformFocus
                        }
                        .rememberFocus(memory),
                    icon = "info",
                )
                var platformAnchor by remember { mutableStateOf(Rect.Zero) }
                Box(Modifier.onGloballyPositioned { platformAnchor = it.boundsInWindow() }) {
                    val platforms = remember {
                        listOf<MusicPlatform?>(null) +
                            MusicPlatform.entries.filterNot {
                                it in
                                    setOf(
                                        MusicPlatform.LOCAL,
                                        MusicPlatform.CUSTOM,
                                        MusicPlatform.OTHER,
                                    )
                            }
                    }
                    fun closePlatforms() {
                        platformOpen = false
                    }
                    val currentPlatform = SourcePlatforms.get(plugin.id)
                    PrismAction(
                        "平台 · ${currentPlatform?.label ?: "自动识别"}",
                        {
                            platformOpen = true
                            infoOpen = false
                        },
                        Modifier.keepFocusVisible()
                            .focusRequester(platformFocus)
                            .onFocusChanged { if (it.isFocused) lastSettingsRowFocus = platformFocus }
                            .focusProperties {
                                if (!footerMayWrap) {
                                    up = beforeSettings
                                    down = bottomFocus
                                }
                                left = infoFocus
                                right = resetFocus
                            }
                            .rememberFocus(memory),
                        compact = viewport.isLargeFont && currentPlatform == MusicPlatform.SUBSONIC,
                        leading = {
                            if (currentPlatform == null) Glyph("compass", Modifier.size(18.dp), c.accent)
                            else PlatformIcon(currentPlatform, Modifier.size(18.dp))
                        },
                        trailingIcon = "chev",
                    )
                    if (platformOpen)
                        ChoicePopup(
                            platforms,
                            platforms.indexOf(SourcePlatforms.get(plugin.id)),
                            label = { it?.label ?: "自动识别" },
                            onDismiss = { closePlatforms() },
                            onSelect = {
                                closePlatforms()
                                SourcePlatforms.set(plugin.id, it)
                            },
                            icon = {
                                if (it == null) Glyph("compass", Modifier.size(22.dp), c.muted)
                                else PlatformIcon(it, Modifier.size(22.dp))
                            },
                            anchor = platformAnchor,
                            title = "选择所属平台",
                        )
                }
                PrismAction(
                    if (resetting) "重置中…" else "重置配置",
                    { if (!resetting) resetOpen = true },
                    Modifier.keepFocusVisible()
                        .focusRequester(resetFocus)
                        .onFocusChanged { if (it.isFocused) lastSettingsRowFocus = resetFocus }
                        .focusProperties {
                            left = platformFocus
                            if (!footerMayWrap) up = beforeSettings
                            down = bottomFocus
                        }
                        .rememberFocus(memory),
                    icon = "trash",
                    destructive = true,
                )
            }
        }
        }
        if (error.isNotBlank())
            Text(
                error,
                color = c.accent,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("配置保存在本机", color = c.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            PrismAction(
                "完成",
                onBack,
                Modifier.focusRequester(bottomFocus)
                    .focusProperties { up = lastSettingsRowFocus }
                    .rememberFocus(memory),
                primary = true,
            )
        }
    }
    if (manualOpen)
        PluginManualConfigDialog(
            plugin = plugin,
            entries = entries,
            values = values,
            saving = saving,
            error = error,
            onDismiss = { closeManual() },
            onSave = { saveManual() },
        )
    if (loginOpen.value)
        PluginLoginQr(
            plugin,
            plugins.client,
            onClose = { closeQr() },
            onApplied = { returned ->
                val current =
                    plugins.state.value.plugins.firstOrNull { it.id == plugin.id } ?: error("音源已移除")
                val merged = JSONObject(current.variables.toString())
                returned.keys().forEach { key -> merged.put(key, returned.optString(key)) }
                // Let the login dialog show completion only after the settings have been saved.
                plugins.setVariables(plugin.id, merged)
                // Always invalidate account feeds first, then mark session confirmed for Cookie-only QR login.
                plugins.clearAccountFeeds(plugin.id)
                plugins.markAccountFeedSessionConfirmed(plugin.id)
                if (canAccountInfo && current.source.isNotBlank()) {
                    refreshAccountInfo(current.copy(variables = merged))
                }
                returned.keys().forEach { key ->
                    if (key in values) values[key] = returned.optString(key)
                }
                onStatus(
                    if (returned.length() > 0) "扫码登录成功，已写入 ${returned.length()} 项配置"
                    else "扫码登录成功，登录状态已生效"
                )
            },
        )
    if (infoOpen)
        PluginInfoDialog(
            plugin,
            busy,
            onSearch = {
                runCatching { searchSource() }
                    .onSuccess { infoOpen = false }
                    .onFailure { onStatus(it.message ?: "无法切换音源") }
            },
        ) {
            infoOpen = false
        }
    if (resetOpen)
        PrismConfirmDialog(
            "重置音源配置？",
            "将清除该音源填写的参数和本机保存的登录信息，之后可重新登录或填写配置。音源、收藏和歌单会保留。",
            "重置配置",
            onDismiss = { closeReset() },
            onConfirm = {
                resetOpen = false
                resetConfiguration()
            },
            destructive = true, confirmIcon = "trash",
        )
}

private const val ACCOUNT_AUTO_REFRESH_MS = 60_000L

internal fun importHints(plugin: Plugin): List<String> = plugin.capabilities.importHints()
