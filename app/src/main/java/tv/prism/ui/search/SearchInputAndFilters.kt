package tv.prism.ui.search

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import tv.prism.catalog.matchesQuickFind
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.DrawerScrim
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismBottomSheetInset
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.resolveDrawerLayout
import tv.prism.ui.widgets.drawerMotion
import tv.prism.ui.widgets.drawerSurface
import tv.prism.ui.widgets.drawerOptionVisual
import tv.prism.ui.widgets.viewportScrollFade

private enum class PhoneFillReturnTarget {
    Submit,
    Origin,
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun SearchInputAndFilters(
    keyword: String,
    busy: Boolean,
    actionBlocked: Boolean,
    searchFiltersOpen: Boolean,
    searchType: String,
    searchSources: Set<String>,
    searchTypeOptions: List<Pair<String, String>>,
    activePlugins: List<Plugin>,
    focus: SearchPageFocus,
    searchContentFocus: FocusAnchor,
    clearHistoryFocus: FocusAnchor,
    phoneFillFocus: FocusAnchor,
    pageScope: CoroutineScope,
    ime: SoftwareKeyboardController?,
    resultMotion: Boolean,
    shouldAutoFocus: () -> Boolean,
    chipAnchor: (String) -> FocusAnchor,
    chipRequester: (String) -> FocusRequester?,
    revealOnDown: (FocusAnchor) -> Modifier,
    onEditDraft: (String) -> Unit,
    onShowFilters: (Boolean) -> Unit,
    onSubmitSearch: (String) -> Unit,
    actions: SearchPageActions,
    includeInput: Boolean = true,
    includeFilters: Boolean = true,
    compactFilters: Boolean = false,
    onApplySources: ((Set<String>) -> Unit)? = null,
    currentDraft: () -> String = { keyword },
) {
    val c = LocalPrismColors.current
    val inputColors = remember(c) {
        c.copy(
            panel = c.lift,
            line = Color.Transparent,
        )
    }
    val viewport = currentPrismViewport()
    val deviceProfile = LocalDeviceProfile.current
    val narrowLayout = viewport.isCompactBody
    val compactBar = compactFilters || viewport.isShortHeight

    val typeAnchor = chipAnchor(searchType)
    val submitAnchor = remember { FocusAnchor() }
    var typePickerOpen by remember { mutableStateOf(false) }
    var typePickerBounds by remember { mutableStateOf(Rect.Zero) }
    val latestCurrentDraft by rememberUpdatedState(currentDraft)
    val latestShouldAutoFocus by rememberUpdatedState(shouldAutoFocus)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val tabActive = LocalShellTabActive.current
    val view = LocalView.current
    val inputMode = LocalInputModeManager.current
    val inTouchMode = rememberInTouchMode()
    var phoneFillActive by remember { mutableStateOf(false) }
    var phoneFillDraftBefore by remember { mutableStateOf("") }
    var phoneFillUpdatedNonEmpty by remember { mutableStateOf(false) }
    var pendingPhoneFillTarget by remember { mutableStateOf<PhoneFillReturnTarget?>(null) }

    if (includeInput) {
        LaunchedEffect(phoneFillActive, keyword) {
            if (phoneFillActive && keyword != phoneFillDraftBefore) {
                phoneFillUpdatedNonEmpty = keyword.trim().isNotEmpty()
            }
        }
        LaunchedEffect(windowFocused, pendingPhoneFillTarget, tabActive) {
            val target = pendingPhoneFillTarget ?: return@LaunchedEffect
            if (!windowFocused || !tabActive) return@LaunchedEffect
            val touchActive = inTouchMode || view.isInTouchMode ||
                (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (touchActive || !latestShouldAutoFocus()) {
                pendingPhoneFillTarget = null
                return@LaunchedEffect
            }
            val primary = when (target) {
                PhoneFillReturnTarget.Submit -> submitAnchor
                PhoneFillReturnTarget.Origin -> phoneFillFocus
            }
            var restored = primary.requestIfAttached()
            if (!restored) {
                for (attempt in 0 until 6) {
                    withFrameNanos {}
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    if (view.isInTouchMode ||
                        (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) ||
                        !latestShouldAutoFocus()
                    ) {
                        pendingPhoneFillTarget = null
                        return@LaunchedEffect
                    }
                    if (primary.requestIfAttached()) {
                        restored = true
                        break
                    }
                }
            }
            if (!restored && !focus.input.requestIfAttached()) {
                for (attempt in 0 until 4) {
                    withFrameNanos {}
                    if (focus.input.requestIfAttached()) break
                }
            }
            pendingPhoneFillTarget = null
        }
    }

    val typeLabel = searchTypeLabel(searchType, searchTypeOptions)
    val placeholder = searchInputPlaceholder(searchType)
    val canPickType = searchTypeOptions.size > 1 ||
        (searchTypeOptions.isNotEmpty() && searchTypeOptions.none { it.first == searchType })
    val searchablePlugins = remember(activePlugins, searchType) {
        activePlugins.filter { it.supportsSearchType(searchType) }
    }
    val canPickSources = searchablePlugins.size > 1
    val showPhoneFill = !deviceProfile.isHandset

    val validSelectedSources = remember(searchablePlugins, searchSources) {
        searchablePlugins.filter { it.id in searchSources }
    }
    val hasFilteredSources =
        validSelectedSources.isNotEmpty() && validSelectedSources.size < searchablePlugins.size
    val sourceSummary = when {
        !hasFilteredSources -> "全部音源"
        validSelectedSources.size == 1 -> validSelectedSources.first().displayName
        else -> "已选 ${validSelectedSources.size} 个音源"
    }

    val tier = LocalAuraVisualTier.current
    val sourceChevDeg by animateFloatAsState(
        targetValue = if (searchFiltersOpen && canPickSources) 180f else 0f,
        animationSpec = tween(
            durationMillis = if (tier == AuraVisualTier.Lite || !resultMotion) 0 else 200,
            easing = FastOutSlowInEasing,
        ),
        label = "source filter chevron",
    )

    fun commitSources(next: Set<String>) {
        if (next == searchSources) return
        if (onApplySources != null) {
            onApplySources(next)
            return
        }
        if (next.isEmpty()) {
            actions.selectSource(null)
        } else if (next.size == 1) {
            actions.selectSource(next.first())
        } else {
            val toRemove = searchSources - next
            val toAdd = next - searchSources
            toRemove.forEach { actions.toggleSource(it) }
            toAdd.forEach { actions.toggleSource(it) }
        }
    }

    fun triggerSubmit() {
        phoneFillActive = false
        if (!busy) {
            ime?.hide()
            if (keyword.isBlank()) {
                if (shouldAutoFocus()) focus.input.requestIfAttached()
            } else {
                onSubmitSearch(keyword)
            }
        }
    }

    fun openSourceScope() {
        if (!actionBlocked && canPickSources) {
            phoneFillActive = false
            ime?.hide()
            actions.cancelResultsFocus()
            onShowFilters(true)
        }
    }

    fun openTypePicker() {
        if (!actionBlocked && canPickType) {
            phoneFillActive = false
            ime?.hide()
            typePickerOpen = true
        }
    }

    fun openPhoneFill() {
        if (actionBlocked) return
        ime?.hide()
        actions.cancelResultsFocus()
        val draftSnapshot = latestCurrentDraft()
        phoneFillDraftBefore = draftSnapshot
        phoneFillActive = true
        phoneFillUpdatedNonEmpty = false
        pendingPhoneFillTarget = null
        actions.fillOnPhone(draftSnapshot) {
            val latestDraft = latestCurrentDraft()
            val filledNonEmpty = latestDraft.trim().isNotEmpty() &&
                (phoneFillUpdatedNonEmpty || latestDraft != phoneFillDraftBefore)
            phoneFillActive = false
            phoneFillUpdatedNonEmpty = false
            pendingPhoneFillTarget = if (filledNonEmpty) {
                PhoneFillReturnTarget.Submit
            } else {
                PhoneFillReturnTarget.Origin
            }
        }
    }

    @Composable
    fun RenderSourceControl(compact: Boolean, modifier: Modifier) {
        when {
            canPickSources -> SearchSourceFilterButton(
                label = sourceSummary,
                active = searchFiltersOpen,
                filtered = hasFilteredSources,
                chevronRotation = sourceChevDeg,
                onClick = ::openSourceScope,
                modifier = modifier,
                compact = compact,
            )
            searchablePlugins.size == 1 -> Text(
                text = searchablePlugins.first().displayName,
                color = c.muted,
                fontSize = if (compact) 12.sp else 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = if (compact) 120.dp else 132.dp)
                    .padding(horizontal = 4.dp),
            )
            else -> PrismInteractiveSurface(
                onClick = { if (!actionBlocked) actions.addSource() },
                modifier = modifier.height(if (compact) 38.dp else 46.dp),
                shape = RoundedCornerShape(10.dp),
                focusScale = 1f,
                focusRing = c.focus,
                role = Role.Button,
                contentDescription = "添加音源",
                backgroundColor = c.lift,
                contentPadding = PaddingValues(horizontal = if (compact) 10.dp else 12.dp),
            ) { focused ->
                Text(
                    text = "添加音源",
                    color = if (focused) c.foreground else c.muted,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = if (compact) 12.5.sp else 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }

    if (narrowLayout) {
        val row1DownTarget = when {
            typeAnchor.attached -> typeAnchor
            focus.source.attached -> focus.source
            else -> searchContentFocus
        }
        if (includeInput) {
            val tight = viewport.isUltraTightBody && !deviceProfile.isHandset
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(if (tight) 6.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalPrismColors provides inputColors) {
                    Input(
                        value = keyword,
                        onChange = onEditDraft,
                        hint = placeholder,
                        modifier = Modifier
                            .weight(1f)
                            .focusAnchor(focus.input)
                            .focusProperties {
                                up = focus.nav
                                left = FocusRequester.Cancel
                                if (submitAnchor.attached) right = submitAnchor.requester
                                if (row1DownTarget.attached) down = row1DownTarget.requester
                            }
                            .then(revealOnDown(row1DownTarget)),
                        manualKeyboard = true,
                        onSubmit = { if (!busy && keyword.isNotBlank()) onSubmitSearch(keyword) },
                        downTarget = row1DownTarget,
                    )
                }
                PrismInteractiveSurface(
                    onClick = ::triggerSubmit,
                    modifier = Modifier
                        .height(42.dp)
                        .widthIn(min = 44.dp)
                        .focusAnchor(submitAnchor)
                        .focusProperties {
                            up = focus.nav
                            if (focus.input.attached) left = focus.input.requester
                            right = if (phoneFillFocus.attached) phoneFillFocus.requester else FocusRequester.Cancel
                            val downTarget = if (focus.source.attached) focus.source else row1DownTarget
                            if (downTarget.attached) down = downTarget.requester
                        }
                        .then(revealOnDown(if (focus.source.attached) focus.source else row1DownTarget)),
                    shape = RoundedCornerShape(10.dp),
                    focusScale = 1f,
                    focusRing = c.focus,
                    role = Role.Button,
                    contentDescription = if (busy) "搜索中" else "搜索",
                    backgroundColor = c.accent,
                    contentPadding = PaddingValues(horizontal = 13.dp),
                ) {
                    Glyph("search", Modifier.size(18.dp), c.onAccent)
                }
                if (showPhoneFill) {
                    SearchPhoneInputButton(
                        onClick = ::openPhoneFill,
                        compact = true,
                        modifier = Modifier
                            .focusAnchor(phoneFillFocus)
                            .focusProperties {
                                up = focus.nav
                                if (submitAnchor.attached) left = submitAnchor.requester
                                right = FocusRequester.Cancel
                                if (row1DownTarget.attached) down = row1DownTarget.requester
                            }
                            .then(revealOnDown(row1DownTarget)),
                    )
                }
            }
        }
        if (includeFilters) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = if (compactFilters || !includeInput) 4.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchTypePickerButton(
                    label = typeLabel,
                    onClick = ::openTypePicker,
                    compact = true,
                    interactive = canPickType,
                    onBoundsChanged = { typePickerBounds = it },
                    modifier = if (canPickType) {
                        Modifier
                            .focusAnchor(typeAnchor)
                            .focusProperties {
                                if (focus.input.attached) up = focus.input.requester
                                left = FocusRequester.Cancel
                                right = if (focus.source.attached) focus.source.requester else FocusRequester.Cancel
                                if (searchContentFocus.attached) down = searchContentFocus.requester
                            }
                            .then(revealOnDown(searchContentFocus))
                    } else {
                        Modifier
                    },
                )
                Spacer(Modifier.weight(1f))
                RenderSourceControl(
                    compact = true,
                    modifier = Modifier
                        .focusAnchor(focus.source)
                        .focusProperties {
                            val upTarget = if (submitAnchor.attached) submitAnchor else focus.input
                            if (upTarget.attached) up = upTarget.requester
                            left = if (typeAnchor.attached) typeAnchor.requester else FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            if (searchContentFocus.attached) down = searchContentFocus.requester
                        }
                        .then(revealOnDown(searchContentFocus)),
                )
            }
        }
    } else if (includeInput) {
        // Wide / TV unified single-row `.unitSearch`:
        // 1. [搜索类型 ▾]  2. [大输入框] (default focus)  3. [🔍 搜索] (immediately right of input!)  4. [全部音源 ▾]  5. [手机代填] (TV only)
        val barHeight = if (compactBar) 42.dp else 46.dp
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = if (compactBar) 2.dp else 4.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compactBar) 8.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchTypePickerButton(
                label = typeLabel,
                onClick = ::openTypePicker,
                compact = compactBar,
                interactive = canPickType,
                onBoundsChanged = { typePickerBounds = it },
                modifier = if (canPickType) {
                    Modifier
                        .focusAnchor(typeAnchor)
                        .focusProperties {
                            up = focus.nav
                            left = FocusRequester.Cancel
                            if (focus.input.attached) right = focus.input.requester
                            if (searchContentFocus.attached) down = searchContentFocus.requester
                        }
                        .then(revealOnDown(searchContentFocus))
                } else {
                    Modifier
                },
            )
            CompositionLocalProvider(LocalPrismColors provides inputColors) {
                Input(
                    value = keyword,
                    onChange = onEditDraft,
                    hint = placeholder,
                    modifier = Modifier
                        .weight(1f)
                        .focusAnchor(focus.input)
                        .focusProperties {
                            up = focus.nav
                            left = if (typeAnchor.attached) typeAnchor.requester else FocusRequester.Cancel
                            if (submitAnchor.attached) right = submitAnchor.requester
                            if (searchContentFocus.attached) down = searchContentFocus.requester
                        }
                        .then(revealOnDown(searchContentFocus)),
                    manualKeyboard = true,
                    onSubmit = { if (!busy && keyword.isNotBlank()) onSubmitSearch(keyword) },
                    downTarget = searchContentFocus,
                )
            }
            PrismInteractiveSurface(
                onClick = ::triggerSubmit,
                modifier = Modifier
                    .height(barHeight)
                    .focusAnchor(submitAnchor)
                    .focusProperties {
                        up = focus.nav
                        if (focus.input.attached) left = focus.input.requester
                        right = when {
                            focus.source.attached -> focus.source.requester
                            phoneFillFocus.attached -> phoneFillFocus.requester
                            else -> FocusRequester.Cancel
                        }
                        if (searchContentFocus.attached) down = searchContentFocus.requester
                    }
                    .then(revealOnDown(searchContentFocus)),
                shape = RoundedCornerShape(if (viewport.isTv) 10.dp else 12.dp),
                focusScale = 1f,
                focusRing = c.focus,
                role = Role.Button,
                contentDescription = if (busy) "搜索中" else "搜索",
                backgroundColor = c.accent,
                contentPadding = PaddingValues(
                    horizontal = when {
                        compactBar -> 14.dp
                        !viewport.isExpandedWidth -> 15.dp
                        else -> 20.dp
                    },
                ),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Glyph("search", Modifier.size(16.dp), c.onAccent)
                    Text(
                        text = if (busy) "搜索中" else "搜索",
                        color = c.onAccent,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            RenderSourceControl(
                compact = compactBar,
                modifier = Modifier
                    .focusAnchor(focus.source)
                    .focusProperties {
                        up = focus.nav
                        if (submitAnchor.attached) left = submitAnchor.requester
                        right = if (phoneFillFocus.attached) phoneFillFocus.requester else FocusRequester.Cancel
                        if (searchContentFocus.attached) down = searchContentFocus.requester
                    }
                    .then(revealOnDown(searchContentFocus)),
            )
            if (showPhoneFill) {
                SearchPhoneInputButton(
                    onClick = ::openPhoneFill,
                    compact = compactBar,
                    height = barHeight,
                    modifier = Modifier
                        .focusAnchor(phoneFillFocus)
                        .focusProperties {
                            up = focus.nav
                            left = when {
                                focus.source.attached -> focus.source.requester
                                submitAnchor.attached -> submitAnchor.requester
                                else -> FocusRequester.Cancel
                            }
                            right = FocusRequester.Cancel
                            if (searchContentFocus.attached) down = searchContentFocus.requester
                        }
                        .then(revealOnDown(searchContentFocus)),
                )
            }
        }
    }

    // Host dialogs only in the invocation that renders the triggers (avoids double dialogs when split for IME scroll).
    val hostDialogs = if (narrowLayout) includeFilters else includeInput
    if (hostDialogs) {
        RestoreFocusAfterDialog(
            open = typePickerOpen,
            origin = typeAnchor.requester,
            fallback = focus.input.requester,
        )
        if (typePickerOpen && canPickType) {
            ChoicePopup(
                options = searchTypeOptions,
                selectedIndex = searchTypeOptions.indexOfFirst { it.first == searchType }.coerceAtLeast(0),
                label = { it.second },
                onDismiss = { typePickerOpen = false },
                onSelect = { (type, _) ->
                    typePickerOpen = false
                    if (!actionBlocked && searchType != type) {
                        actions.changeType(type, false)
                    }
                },
                icon = { (type, _) ->
                    val selected = type == searchType
                    Glyph(
                        kind = searchTypeGlyphKind(type),
                        modifier = Modifier.size(16.dp),
                        color = if (selected) c.accent else c.muted,
                    )
                },
                anchor = if (!viewport.isCompactWidth) typePickerBounds else Rect.Zero,
            )
        }

        RestoreFocusAfterDialog(
            open = searchFiltersOpen && canPickSources,
            origin = focus.source.requester,
            fallback = focus.input.requester,
        )
        if (searchFiltersOpen && canPickSources) {
            SearchSourceScopeDialog(
                activePlugins = searchablePlugins,
                selectedSources = searchSources,
                onDismiss = { onShowFilters(false) },
                onApply = { next ->
                    if (!actionBlocked) commitSources(next)
                },
            )
        }
    }
}

internal fun searchPluginCapabilitiesLabel(plugin: Plugin): String {
    if (!plugin.capabilities.has("search")) return "不支持搜索"
    val supported = listOf(
        "music" to "歌曲",
        "artist" to "歌手",
        "album" to "专辑",
        "sheet" to "歌单",
    ).filter { (type, _) -> plugin.supportsSearchType(type) }.map { it.second }
    return when {
        supported.isEmpty() -> "不支持搜索"
        supported == listOf("歌曲") -> "仅歌曲"
        else -> supported.joinToString("、")
    }
}

/**
 * Room 06.3 multi-select source scope drawer/sheet (`.scopePanel`).
 * Toggling items edits local draft selection without triggering network requests;
 * pressing「应用」/「应用 N」commits the scope and closes the panel.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun SearchSourceScopeDialog(
    activePlugins: List<Plugin>,
    selectedSources: Set<String>,
    onDismiss: () -> Unit,
    onApply: (Set<String>) -> Unit,
) {
    val c = LocalPrismColors.current
    val currentDismiss by rememberUpdatedState(onDismiss)
    val currentApply by rememberUpdatedState(onApply)
    var draftSelected by remember(activePlugins, selectedSources) {
        val validIds = activePlugins.mapTo(HashSet()) { it.id }
        mutableStateOf(selectedSources.filterTo(LinkedHashSet()) { it in validIds }.toSet())
    }
    var filterOpen by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }
    var filterEditing by remember { mutableStateOf(false) }
    val showSearchToggle = activePlugins.size > 6

    fun commitApply() {
        val effective = if (draftSelected.size >= activePlugins.size) emptySet() else draftSelected
        currentApply(effective)
        currentDismiss()
    }

    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 12)
        val reveal = rememberPrismDialogReveal()
        val profile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val layout = resolveDrawerLayout(viewport, liftedForIme = filterOpen && (filterEditing || viewport.imeOpen))
        Box(Modifier.fillMaxSize()) {
            DrawerScrim(
                reveal = { reveal.value },
                isBottomSheet = layout.isBottomSheet,
                onDismiss = { currentDismiss() },
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(
                                sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                includeIme = true,
                            )
                        } else {
                            Modifier.prismSafeDrawingPadding(includeIme = true)
                        },
                    ),
            ) {
                val visiblePlugins = remember(activePlugins, filterQuery) {
                    val term = filterQuery.trim()
                    if (term.isEmpty()) activePlugins
                    else activePlugins.filterIndexed { index, plugin -> plugin.matchesQuickFind(term, index + 1) }
                }
                val totalRows = 1 + visiblePlugins.size
                val allRowAnchor = remember { FocusAnchor() }
                val pluginAnchors = remember { HashMap<String, FocusAnchor>() }
                fun rowAnchorAt(rowIndex: Int): FocusAnchor? = when {
                    rowIndex == 0 -> allRowAnchor
                    rowIndex in 1..visiblePlugins.size -> pluginAnchors.getOrPut(visiblePlugins[rowIndex - 1].id) { FocusAnchor() }
                    else -> null
                }
                val findFocus = remember { FocusRequester() }
                val applyFocus = remember { FocusRequester() }
                val closeFocus = remember { FocusRequester() }
                val filterInputFocus = remember { FocusRequester() }
                var lastFocusedRow by remember { mutableIntStateOf(0) }
                var focusedRow by remember { mutableIntStateOf(-1) }
                var userMoved by remember { mutableStateOf(false) }
                fun headerDownTarget(): FocusRequester {
                    if (filterOpen) return filterInputFocus
                    val target = rowAnchorAt(lastFocusedRow.coerceIn(0, (totalRows - 1).coerceAtLeast(0)))
                    if (target != null && target.attached) return target.requester
                    if (allRowAnchor.attached) return allRowAnchor.requester
                    return FocusRequester.Default
                }

                val view = LocalView.current
                val inputMode = LocalInputModeManager.current
                val windowFocused = LocalWindowInfo.current.isWindowFocused

                LaunchedEffect(Unit) {
                    withFrameNanos {}
                    inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                }
                LaunchedEffect(totalRows, windowFocused) {
                    if (!windowFocused || totalRows <= 0 || filterOpen) return@LaunchedEffect
                    val target = lastFocusedRow.coerceIn(0, totalRows - 1)
                    repeat(20) {
                        withFrameNanos {}
                        if (filterOpen || userMoved || focusedRow == target) return@LaunchedEffect
                        if (view.isInTouchMode || (profile.touchFirst && inputMode.inputMode == InputMode.Touch)) {
                            return@LaunchedEffect
                        }
                        val anchor = rowAnchorAt(target) ?: allRowAnchor
                        if (anchor.attached) anchor.requestIfAttached()
                    }
                }
                LaunchedEffect(filterOpen) {
                    if (filterOpen) {
                        withFrameNanos {}
                        runCatching { filterInputFocus.requestFocus() }
                    }
                }

                val availableWidth = (maxWidth - layout.outerHorizontalMargin * 2).coerceAtLeast(240.dp)
                val sheetWidth = minOf(380.dp, availableWidth)
                val sheetMaxHeight = if (layout.isBottomSheet) {
                    (maxHeight * 0.82f).coerceAtLeast(minOf(200.dp, maxHeight))
                } else {
                    (maxHeight - layout.outerVerticalMargin * 2).coerceAtLeast(minOf(180.dp, maxHeight))
                }
                val panelModifier = if (layout.isBottomSheet) {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = sheetMaxHeight)
                        .drawerMotion({ reveal.value }, isBottomSheet = true)
                } else {
                    Modifier
                        .padding(horizontal = layout.outerHorizontalMargin, vertical = layout.outerVerticalMargin)
                        .width(sheetWidth)
                        .heightIn(max = sheetMaxHeight)
                        .drawerMotion({ reveal.value }, isBottomSheet = false)
                }
                val listState = rememberLazyListState()
                val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                val crampedFilterIme = filterOpen && showSearchToggle &&
                    (filterEditing || viewport.imeOpen) &&
                    (maxHeight < 195.dp || viewport.isShortHeight)
                val applyLabel = if (draftSelected.isNotEmpty()) "应用 ${draftSelected.size}" else "应用"

                Box(Modifier.align(layout.alignment)) {
                    Column(
                        panelModifier
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown &&
                                    event.key in setOf(
                                        Key.DirectionUp,
                                        Key.DirectionDown,
                                        Key.DirectionLeft,
                                        Key.DirectionRight,
                                    )
                                ) {
                                    userMoved = true
                                }
                                false
                            }
                            .focusGroup()
                            .drawerSurface(layout.shape, c)
                            .then(
                                if (layout.isBottomSheet) {
                                    Modifier.prismBottomSheetInset()
                                } else {
                                    Modifier
                                },
                            )
                            .padding(
                                horizontal = if (crampedFilterIme) 12.dp else if (layout.compact) 14.dp else 18.dp,
                                vertical = if (crampedFilterIme) 8.dp else if (layout.compact) 12.dp else 16.dp,
                            ),
                        verticalArrangement = Arrangement.spacedBy(if (crampedFilterIme) 6.dp else 10.dp),
                    ) {
                        if (!crampedFilterIme) {
                            Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "搜索音源",
                                color = c.foreground,
                                fontSize = if (layout.compact) 15.5.sp else 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (showSearchToggle) {
                                PrismInteractiveSurface(
                                    onClick = {
                                        filterOpen = !filterOpen
                                        if (!filterOpen) {
                                            filterQuery = ""
                                            filterEditing = false
                                        }
                                    },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .focusRequester(findFocus)
                                        .focusProperties {
                                            left = FocusRequester.Cancel
                                            right = applyFocus
                                            down = headerDownTarget()
                                        },
                                    shape = CircleShape,
                                    selected = filterOpen || filterQuery.isNotBlank(),
                                    focusScale = 1f,
                                    focusRing = c.focus,
                                    role = Role.Button,
                                    contentDescription = "查找音源",
                                    backgroundColor = if (filterOpen || filterQuery.isNotBlank()) {
                                        c.accent.copy(alpha = if (c.isLight) .13f else .16f)
                                    } else {
                                        c.lift
                                    },
                                ) {
                                    Glyph(
                                        "search",
                                        Modifier.size(16.dp),
                                        if (filterOpen || filterQuery.isNotBlank()) c.accent else c.foreground,
                                    )
                                }
                            }
                            PrismInteractiveSurface(
                                onClick = ::commitApply,
                                modifier = Modifier
                                    .height(36.dp)
                                    .widthIn(min = 56.dp)
                                    .focusRequester(applyFocus)
                                    .focusProperties {
                                        left = if (showSearchToggle) findFocus else FocusRequester.Cancel
                                        right = closeFocus
                                        down = headerDownTarget()
                                    },
                                shape = RoundedCornerShape(10.dp),
                                focusScale = 1f,
                                focusRing = c.focus,
                                role = Role.Button,
                                contentDescription = applyLabel,
                                backgroundColor = c.accent,
                                contentPadding = PaddingValues(horizontal = if (layout.compact) 10.dp else 14.dp),
                            ) {
                                Text(
                                    text = applyLabel,
                                    color = c.onAccent,
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            PrismInteractiveSurface(
                                onClick = { currentDismiss() },
                                modifier = Modifier
                                    .size(36.dp)
                                    .focusRequester(closeFocus)
                                    .focusProperties {
                                        left = applyFocus
                                        right = FocusRequester.Cancel
                                        down = headerDownTarget()
                                    },
                                shape = CircleShape,
                                focusScale = 1f,
                                focusRing = c.focus,
                                role = Role.Button,
                                contentDescription = "关闭",
                                backgroundColor = c.lift,
                            ) {
                                Glyph("close", Modifier.size(15.dp), c.foreground.copy(alpha = 0.84f))
                            }
                        }
                        }

                        if (filterOpen && showSearchToggle) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Input(
                                    value = filterQuery,
                                    onChange = { filterQuery = it },
                                    hint = "名称、拼音首字母、脚本名或序号",
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(filterInputFocus)
                                        .focusProperties {
                                            if (!crampedFilterIme) {
                                                up = findFocus
                                                if (allRowAnchor.attached) down = allRowAnchor.requester
                                            }
                                        },
                                    manualKeyboard = true,
                                    onSubmit = {
                                        filterEditing = false
                                        keyboard?.hide()
                                        allRowAnchor.requestIfAttached()
                                    },
                                    onEditingChange = { filterEditing = it },
                                )
                                if (crampedFilterIme) {
                                    PrismAction(
                                        label = "完成",
                                        onClick = {
                                            filterEditing = false
                                            keyboard?.hide()
                                            focusManager.clearFocus()
                                        },
                                        primary = true,
                                        compact = true,
                                    )
                                }
                            }
                        }

                        if (!crampedFilterIme) {
                        CompositionLocalProvider(
                            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                            LocalFocusRevealInScroll provides true,
                        ) {
                            val topTerm = filterQuery.trim()
                            val allChecked = draftSelected.isEmpty()
                            val topShape = RoundedCornerShape(10.dp)
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .viewportScrollFade(listState, topFade = 10.dp, bottomFade = 10.dp),
                                contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                item(key = "__all__", contentType = "all") {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .keepFocusVisible()
                                            .focusAnchor(allRowAnchor)
                                            .onFocusChanged {
                                                if (it.isFocused) {
                                                    focusedRow = 0
                                                    lastFocusedRow = 0
                                                }
                                            }
                                            .focusProperties {
                                                up = if (filterOpen && showSearchToggle) filterInputFocus else applyFocus
                                                right = applyFocus
                                                left = if (showSearchToggle) findFocus else FocusRequester.Cancel
                                            }
                                            .auraFocus(shape = topShape, scale = 1f, ring = c.focus)
                                            .drawerOptionVisual(
                                                focused = false,
                                                selected = topTerm.isEmpty() && allChecked,
                                                cornerRadius = 10.dp,
                                            )
                                            .clip(topShape)
                                            .toggleable(
                                                value = topTerm.isEmpty() && allChecked,
                                                role = if (topTerm.isEmpty()) Role.Checkbox else Role.Button,
                                                onValueChange = {
                                                    if (topTerm.isNotEmpty()) {
                                                        filterQuery = ""
                                                    } else {
                                                        draftSelected = emptySet()
                                                    }
                                                },
                                            )
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (topTerm.isNotEmpty()) {
                                            Glyph("close", Modifier.size(16.dp), c.accent)
                                            Text(
                                                text = "清除筛选 · $topTerm",
                                                color = c.foreground,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        } else {
                                            SearchScopeCheckBox(checked = allChecked)
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = "全部音源",
                                                    color = if (allChecked) c.accent else c.foreground,
                                                    fontSize = 14.sp,
                                                    fontWeight = if (allChecked) FontWeight.SemiBold else FontWeight.Medium,
                                                    maxLines = 1,
                                                )
                                                Text(
                                                    text = "搜索全部 ${activePlugins.size} 个支持当前分类的音源",
                                                    color = c.muted,
                                                    fontSize = 11.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }

                                itemsIndexed(
                                    items = visiblePlugins,
                                    key = { _, plugin -> plugin.id },
                                    contentType = { _, _ -> "plugin" },
                                ) { idx, plugin ->
                                    val rowIndex = idx + 1
                                    val checked = plugin.id in draftSelected
                                    val capability = remember(plugin) { searchPluginCapabilitiesLabel(plugin) }
                                    val anchor = remember(plugin.id) { pluginAnchors.getOrPut(plugin.id) { FocusAnchor() } }
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .keepFocusVisible()
                                            .focusAnchor(anchor)
                                            .onFocusChanged {
                                                if (it.isFocused) {
                                                    focusedRow = rowIndex
                                                    lastFocusedRow = rowIndex
                                                }
                                            }
                                            .focusProperties {
                                                right = applyFocus
                                                left = if (showSearchToggle) findFocus else FocusRequester.Cancel
                                            }
                                            .auraFocus(shape = topShape, scale = 1f, ring = c.focus)
                                            .drawerOptionVisual(
                                                focused = false,
                                                selected = checked,
                                                cornerRadius = 10.dp,
                                            )
                                            .clip(topShape)
                                            .toggleable(
                                                value = checked,
                                                role = Role.Checkbox,
                                                onValueChange = {
                                                    draftSelected = if (plugin.id in draftSelected) {
                                                        draftSelected - plugin.id
                                                    } else {
                                                        draftSelected + plugin.id
                                                    }
                                                },
                                            )
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        SearchScopeCheckBox(checked = checked)
                                        PlatformIcon(plugin.platform, Modifier.size(18.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = plugin.displayName,
                                                color = if (checked) c.accent else c.foreground,
                                                fontSize = 14.sp,
                                                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = capability,
                                                color = c.muted,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }

                                if (visiblePlugins.isEmpty()) {
                                    item(key = "__empty__", contentType = "empty") {
                                        Text(
                                            text = "没有匹配的音源",
                                            color = c.muted,
                                            fontSize = 12.5.sp,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        )
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScopeCheckBox(checked: Boolean) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier
            .size(18.dp)
            .clip(shape)
            .background(if (checked) c.accent else c.foreground.copy(alpha = 0.06f))
            .border(
                1.dp,
                if (checked) c.accent else c.muted.copy(alpha = 0.45f),
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Glyph("check", Modifier.size(11.dp), c.onAccent)
    }
}
