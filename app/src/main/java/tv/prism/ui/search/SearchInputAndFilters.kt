package tv.prism.ui.search

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismPillChip
import tv.prism.ui.widgets.PrismUnderlineTab
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.horizontalStripWheelScroll
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestIfAttached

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
) {
    val c = LocalPrismColors.current
    val inputColors = remember(c) {
        c.copy(
            panel = c.lift,
            line = c.line.copy(alpha = c.line.alpha * 0.65f),
        )
    }
    val viewport = currentPrismViewport()
    val deviceProfile = LocalDeviceProfile.current
    val narrowFilters = viewport.isCompactBody
    val sourceRowState = rememberLazyListState()
    if (narrowFilters) {
        val inputRowDownTarget =
            if (chipAnchor(searchType).attached) chipAnchor(searchType)
            else searchContentFocus
        if (includeInput) {
            val compactSearchBtnPad = viewport.isUltraTightBody && !deviceProfile.isHandset
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compactSearchBtnPad) 6.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalPrismColors provides inputColors) {
                    Input(
                        keyword,
                        onEditDraft,
                        "搜索歌曲、歌手、专辑或歌单",
                        Modifier.weight(1f)
                            .focusAnchor(focus.input)
                            .focusProperties {
                                if (inputRowDownTarget.attached) down = inputRowDownTarget.requester
                                up = focus.nav
                            }
                            .then(revealOnDown(inputRowDownTarget)),
                        manualKeyboard = true,
                        onSubmit = { if (!busy && keyword.isNotBlank()) onSubmitSearch(keyword) },
                        downTarget = inputRowDownTarget,
                    )
                }
                PrismInteractiveSurface(
                    onClick = {
                        if (!busy) {
                            ime?.hide()
                            if (keyword.isBlank()) {
                                if (shouldAutoFocus()) focus.input.requestIfAttached()
                            } else onSubmitSearch(keyword)
                        }
                    },
                    modifier = Modifier.height(42.dp)
                        .focusProperties {
                            up = focus.nav
                            if (focus.input.attached) left = focus.input.requester
                            right = if (phoneFillFocus.attached) phoneFillFocus.requester else FocusRequester.Cancel
                            if (inputRowDownTarget.attached) down = inputRowDownTarget.requester
                        }
                        .then(revealOnDown(inputRowDownTarget)),
                    shape = RoundedCornerShape(12.dp),
                    focusScale = 1f,
                    focusRing = c.foreground,
                    role = Role.Button,
                    backgroundColor = c.accent,
                    contentPadding = PaddingValues(horizontal = if (compactSearchBtnPad) 12.dp else 16.dp),
                ) {
                    Text(
                        if (busy) "搜索中" else "搜索",
                        color = c.onAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                PhoneFillButton(
                    "手机代填搜索词",
                    {
                        actions.fillOnPhone(keyword) {
                            pageScope.launch {
                                repeat(2) { withFrameNanos {} }
                                if (shouldAutoFocus() && !phoneFillFocus.requestIfAttached()) focus.input.requestIfAttached()
                            }
                        }
                    },
                    Modifier.focusAnchor(phoneFillFocus)
                        .focusProperties {
                            up = focus.nav
                            if (inputRowDownTarget.attached) down = inputRowDownTarget.requester
                        }
                        .then(revealOnDown(inputRowDownTarget)),
                )
            }
        }
        if (!includeFilters) return
        val visibleSourceAnchor = remember { FocusAnchor() }
        val tabDownTarget = when {
            focus.source.attached -> focus.source
            focus.chips.attached -> focus.chips
            visibleSourceAnchor.attached -> visibleSourceAnchor
            else -> searchContentFocus
        }
        val compactChipDensity = compactFilters || viewport.isTightBody
        val edgeRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        // Row 1: Type underline tabs (歌曲 / 歌手 / 专辑 / 歌单) — directional keys browse only, OK/tap commits
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides edgeRevealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(top = if (compactFilters || !includeInput) 4.dp else 10.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(if (compactChipDensity) 4.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                searchTypeOptions.forEachIndexed { index, (type, label) ->
                    val isSelected = searchType == type
                    PrismUnderlineTab(
                        label = label,
                        selected = isSelected,
                        onClick = {
                            if (searchType != type) {
                                if (!actionBlocked) actions.changeType(type, false)
                            } else if (shouldAutoFocus()) {
                                tabDownTarget.requestIfAttached()
                            }
                        },
                        modifier = Modifier.focusAnchor(chipAnchor(type))
                            .focusProperties {
                                if (focus.input.attached) up = focus.input.requester
                                left = if (index == 0) FocusRequester.Cancel
                                else chipRequester(searchTypeOptions[index - 1].first) ?: FocusRequester.Cancel
                                right = if (index < searchTypeOptions.lastIndex)
                                    chipRequester(searchTypeOptions[index + 1].first) ?: FocusRequester.Cancel
                                else if (clearHistoryFocus.attached) clearHistoryFocus.requester
                                else FocusRequester.Cancel
                                if (tabDownTarget.attached) down = tabDownTarget.requester
                            }
                            .then(revealOnDown(tabDownTarget)),
                        compact = compactChipDensity,
                        revealOnFocus = true,
                    )
                }
            }
            // Row 2: Always-visible horizontal source strip (全部 / 网易云 / QQ音乐 ...)
            val chipUpDownProps = Modifier.focusProperties {
                val upReq = chipRequester(searchType) ?: (if (focus.input.attached) focus.input.requester else null)
                if (upReq != null) up = upReq
                if (searchContentFocus.attached) down = searchContentFocus.requester
            }.then(revealOnDown(searchContentFocus))
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(top = if (compactFilters) 3.dp else 6.dp),
                state = sourceRowState,
                horizontalArrangement = Arrangement.spacedBy(if (compactChipDensity) 6.dp else 8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 3.dp),
            ) {
                item {
                    val allSelected = searchSources.isEmpty()
                    PrismPillChip(
                        label = "全部",
                        onClick = { if (!actionBlocked) actions.selectSource(null) },
                        modifier = Modifier.focusAnchor(focus.source)
                            .then(
                                if (sourceRowState.firstVisibleItemIndex == 0)
                                    Modifier.focusAnchor(visibleSourceAnchor)
                                else Modifier
                            )
                            .then(chipUpDownProps)
                            .focusProperties {
                                left = FocusRequester.Cancel
                            },
                        selected = allSelected,
                        compact = compactChipDensity,
                        role = Role.Checkbox,
                    )
                }
                itemsIndexed(activePlugins) { idx, p ->
                    val isSelected = p.id in searchSources
                    PrismPillChip(
                        label = p.displayName,
                        onClick = { if (!actionBlocked) actions.toggleSource(p.id) },
                        modifier = Modifier
                            .then(if (idx == 0) Modifier.focusAnchor(focus.chips) else Modifier)
                            .then(
                                if (sourceRowState.firstVisibleItemIndex == idx + 1)
                                    Modifier.focusAnchor(visibleSourceAnchor)
                                else Modifier
                            )
                            .then(chipUpDownProps)
                            .focusProperties {
                                if (idx == activePlugins.lastIndex) right = FocusRequester.Cancel
                            },
                        selected = isSelected,
                        compact = compactChipDensity,
                        role = Role.Checkbox,
                        leading = { PlatformIcon(p.platform, Modifier.size(14.dp)) },
                    )
                }
                if (activePlugins.isEmpty()) {
                    item {
                        PrismPillChip(
                            label = "添加音源",
                            onClick = actions.addSource,
                            modifier = Modifier
                                .then(
                                    if (sourceRowState.firstVisibleItemIndex == 1)
                                        Modifier.focusAnchor(visibleSourceAnchor)
                                    else Modifier
                                )
                                .then(chipUpDownProps)
                                .focusProperties { right = FocusRequester.Cancel },
                            selected = false,
                            compact = compactChipDensity,
                            role = Role.Button,
                        )
                    }
                }
            }
        }
        return
    }
    val firstSelectedSourceIndex =
        remember(activePlugins, searchSources) {
            if (searchSources.isEmpty()) -1
            else activePlugins.indexOfFirst { it.id in searchSources }
        }
    val sourceSummary =
        when {
            searchSources.isEmpty() -> "全部音源"
            searchSources.size == 1 ->
                activePlugins.firstOrNull { it.id in searchSources }?.displayName ?: "音源 1"
            else -> "音源 ${searchSources.size}"
        }
    val tier = LocalAuraVisualTier.current
    val sourceChevDeg by animateFloatAsState(
        if (searchFiltersOpen) 180f else 0f,
        tween(
            if (tier == AuraVisualTier.Lite || !resultMotion) 0 else 200,
            easing = FastOutSlowInEasing,
        ),
        label = "source filter chevron",
    )
    /* Room-04 search bar: soft c.lift input + crisp focus border + right-side lightweight source filter. */
    if (includeInput) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalPrismColors provides inputColors) {
                Input(
                    keyword,
                    onEditDraft,
                    "搜索歌曲、歌手、专辑或歌单",
                    Modifier.weight(1f).focusAnchor(focus.input).focusProperties {
                        /* The list below changes shape, so name the first row
                           explicitly instead of trusting geometry. While a
                           search is still loading there is nothing below yet;
                           letting the geometric search run would drop focus
                           onto the mini player, which is hard to climb back
                           from. Keep the remote in the field until a list
                           exists. */
                        /* 下键直达联想／结果；类型条从内容区按上回去。 */
                        if (searchContentFocus.attached) down = searchContentFocus.requester
                        else chipRequester(searchType)?.let { down = it }
                        up = focus.nav
                    },
                    manualKeyboard = true,
                    onSubmit = { if (!busy && keyword.isNotBlank()) onSubmitSearch(keyword) },
                    downTarget =
                        if (searchContentFocus.attached) searchContentFocus
                        else chipAnchor(searchType),
                )
            }
            AuraIconButton(
                "search",
                if (busy) "搜索中" else "搜索",
                {
                    /* Do not clearFocus here: this button already holds focus, and
                       clearing it leaves the whole screen without a focus target.
                       Hiding the IME is enough to get it out of the way. */
                    if (!busy) {
                        ime?.hide()
                        if (keyword.isBlank()) {
                            if (shouldAutoFocus()) focus.input.requestIfAttached()
                        } else onSubmitSearch(keyword)
                    }
                },
                Modifier.focusProperties {
                        if (searchContentFocus.attached) down = searchContentFocus.requester
                        up = focus.nav
                    }
                    .then(revealOnDown(searchContentFocus)),
                primary = true,
                size = 42.dp,
            )
            PhoneFillButton(
                "手机代填搜索词",
                {
                    actions.fillOnPhone(keyword) {
                        pageScope.launch {
                            repeat(2) { withFrameNanos {} }
                            if (shouldAutoFocus() && !phoneFillFocus.requestIfAttached()) focus.input.requestIfAttached()
                        }
                    }
                },
                Modifier.focusAnchor(phoneFillFocus).focusProperties {
                    up = focus.nav
                    if (searchContentFocus.attached) down = searchContentFocus.requester
                }.then(revealOnDown(searchContentFocus)),
            )
            val sourceDownTarget =
                if (searchFiltersOpen) focus.chips
                else if (chipAnchor(searchType).attached) chipAnchor(searchType)
                else searchContentFocus
            SearchSourceFilterButton(
                label = sourceSummary,
                active = searchFiltersOpen || searchSources.isNotEmpty(),
                chevronRotation = sourceChevDeg,
                onClick = {
                    /* Opening the row is an invitation to use it, so hand the remote to
                       the chips — but only on the press that opened it. */
                    val open = !searchFiltersOpen
                    onShowFilters(open)
                    if (open) actions.cancelResultsFocus()
                    if (open) {
                        pageScope.launch {
                            val targetChip = if (firstSelectedSourceIndex >= 0) firstSelectedSourceIndex + 1 else 0
                            repeat(2) { withFrameNanos {} }
                            sourceRowState.scrollToItem(targetChip)
                            withFrameNanos {}
                            if (shouldAutoFocus()) focus.chips.requestIfAttached()
                        }
                    }
                },
                modifier = Modifier
                    .focusAnchor(focus.source)
                    .focusProperties {
                        up = focus.nav
                        right = FocusRequester.Cancel
                        if (sourceDownTarget.attached) down = sourceDownTarget.requester
                    }
                    .then(revealOnDown(sourceDownTarget)),
            )
        }
    }
    if (!includeFilters) return
    /* Category underline tabs (歌曲 / 歌手 / 专辑 / 歌单):
       D-pad Left/Right only browses; OK/tap commits to prevent accidental search fetches.
       Left from the first tab jumps directly to 「全部音源」 for one-step source filtering. */
    val edgeRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides edgeRevealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = if (compactFilters || !includeInput) 4.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(if (compactFilters) 8.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                searchTypeOptions.forEachIndexed { index, (type, label) ->
                    PrismUnderlineTab(
                        label = label,
                        selected = searchType == type,
                        onClick = {
                            if (searchType != type) {
                                if (!actionBlocked) actions.changeType(type, false)
                            } else {
                                val target = if (searchFiltersOpen) focus.chips else searchContentFocus
                                target.requestIfAttached()
                            }
                        },
                        modifier = Modifier.focusAnchor(chipAnchor(type))
                            .focusProperties {
                                if (focus.input.attached) up = focus.input.requester
                                left =
                                    if (index == 0) focus.source.requester
                                    else
                                        chipRequester(searchTypeOptions[index - 1].first)
                                            ?: focus.source.requester
                                right =
                                    if (index < searchTypeOptions.lastIndex)
                                        chipRequester(searchTypeOptions[index + 1].first)
                                            ?: FocusRequester.Cancel
                                    else if (clearHistoryFocus.attached) clearHistoryFocus.requester
                                    else FocusRequester.Cancel
                                val target =
                                    if (searchFiltersOpen) focus.chips else searchContentFocus
                                if (target.attached) down = target.requester
                            }
                            .then(
                                revealOnDown(
                                    if (searchFiltersOpen) focus.chips else searchContentFocus
                                )
                            ),
                        compact = compactFilters,
                        revealOnFocus = true,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (searchFiltersOpen && activePlugins.size > 1 && viewport.isExpandedWidth) {
                Text(
                    "可多选 · 再按一次取消",
                    color = c.muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (searchFiltersOpen) {
            Spacer(Modifier.height(if (compactFilters) 6.dp else 10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("音源", color = c.muted, fontSize = 11.sp, modifier = Modifier.width(30.dp))
                LazyRow(
                    modifier = Modifier.horizontalStripWheelScroll(sourceRowState, pageScope),
                    state = sourceRowState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 3.dp),
                ) {
                    val chipVerticalEdges =
                        Modifier.focusProperties {
                                if (focus.source.attached) up = focus.source.requester
                                else if (focus.input.attached) up = focus.input.requester
                                if (searchContentFocus.attached) down = searchContentFocus.requester
                            }
                            .then(revealOnDown(searchContentFocus))
                    item {
                        val allSelected = searchSources.isEmpty()
                        PrismPillChip(
                            label = "全部音源",
                            onClick = { if (!actionBlocked) actions.selectSource(null) },
                            modifier = Modifier.then(
                                    if (firstSelectedSourceIndex < 0) Modifier.focusAnchor(focus.chips)
                                    else Modifier
                                )
                                .then(chipVerticalEdges)
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    if (activePlugins.isEmpty()) right = FocusRequester.Cancel
                                },
                            selected = allSelected,
                            compact = compactFilters,
                            role = Role.Checkbox,
                            trailing = if (allSelected) {
                                { Glyph("check", Modifier.size(12.dp), c.accent) }
                            } else null,
                        )
                    }
                    itemsIndexed(activePlugins) { chipIndex, p ->
                        val isSelected = p.id in searchSources
                        PrismPillChip(
                            label = p.displayName,
                            onClick = {
                                /* Tap / OK toggles selection directly (unchecking all returns to
                                   「全部音源」), matching Phone Remote multi-select with no hidden
                                   long-press gesture. */
                                if (!actionBlocked) actions.toggleSource(p.id)
                            },
                            modifier = Modifier.then(
                                    if (chipIndex == firstSelectedSourceIndex)
                                        Modifier.focusAnchor(focus.chips)
                                    else Modifier
                                )
                                .then(chipVerticalEdges)
                                .focusProperties {
                                    if (chipIndex == activePlugins.lastIndex)
                                        right = FocusRequester.Cancel
                                },
                            selected = isSelected,
                            compact = compactFilters,
                            role = Role.Checkbox,
                            leading = { PlatformIcon(p.platform, Modifier.size(15.dp)) },
                            trailing = if (isSelected) {
                                { Glyph("check", Modifier.size(12.dp), c.accent) }
                            } else null,
                        )
                    }
                    if (activePlugins.isEmpty()) {
                        item {
                            PrismPillChip(
                                label = "添加音源",
                                onClick = actions.addSource,
                                modifier = chipVerticalEdges.focusProperties { right = FocusRequester.Cancel },
                                selected = false,
                                compact = compactFilters,
                                role = Role.Button,
                            )
                        }
                    }
                }
            }
        }
    }
}
