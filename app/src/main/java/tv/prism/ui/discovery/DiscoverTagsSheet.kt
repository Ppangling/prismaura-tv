package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.json.JSONObject
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.viewportScrollFade

internal data class DiscoverTagGroup(
    val title: String,
    val tags: List<Pair<String, JSONObject>>,
)

private fun defaultRecommendTag(): JSONObject = JSONObject().put("id", "").put("title", "推荐")

/**
 * Resolves recommendation category groups strictly from plugin-provided structure:
 * - Honors `pinned` + native `(groupTitle, tags)` groups from [nativeGroups].
 * - When the plugin returns flat untitled tags (no pinned, no named groups), emits a single
 *   untitled [DiscoverTagGroup] (`title = ""`) so the sheet renders a clean `.tagset.flat` grid
 *   without fabricating arbitrary category buckets.
 */
internal fun groupDiscoveryTags(
    choices: List<Pair<String, JSONObject>>,
    pinnedCount: Int,
    nativeGroups: List<Pair<String, List<JSONObject>>> = emptyList(),
): List<DiscoverTagGroup> {
    if (choices.isEmpty() && nativeGroups.isEmpty()) return emptyList()
    val defaultEntry = "全部" to defaultRecommendTag()
    val clampedPinned = pinnedCount.coerceIn(0, choices.size)
    val usedIds = HashSet<String>()
    val pinnedEntries = choices.take(clampedPinned).filter { (_, tag) ->
        val id = tag.optString("id")
        id.isNotBlank() && usedIds.add(id)
    }

    if (nativeGroups.isNotEmpty()) {
        val hasNamedGroup = nativeGroups.any { (title, items) ->
            title.isNotBlank() && items.any { it.optString("id").isNotBlank() }
        }
        if (pinnedEntries.isEmpty() && !hasNamedGroup) {
            val flat = buildList {
                add(defaultEntry)
                nativeGroups.forEach { (_, items) ->
                    items.forEach { tag ->
                        val id = tag.optString("id")
                        val label = tag.optString("title").trim()
                        if (id.isNotBlank() && label.isNotBlank() && usedIds.add(id)) {
                            add(label to tag)
                        }
                    }
                }
            }
            return if (flat.size > 1) listOf(DiscoverTagGroup("", flat)) else emptyList()
        }

        val groups = mutableListOf<DiscoverTagGroup>()
        if (pinnedEntries.isNotEmpty()) {
            groups += DiscoverTagGroup("置顶", listOf(defaultEntry) + pinnedEntries)
        } else {
            groups += DiscoverTagGroup("", listOf(defaultEntry))
        }
        nativeGroups.forEach { (rawTitle, items) ->
            val mapped = items.mapNotNull { tag ->
                val id = tag.optString("id")
                val label = tag.optString("title").trim()
                if (id.isNotBlank() && label.isNotBlank() && usedIds.add(id)) label to tag else null
            }
            if (mapped.isNotEmpty()) {
                groups += DiscoverTagGroup(rawTitle.trim(), mapped)
            }
        }
        // Keep any remaining choices that weren't covered by nativeGroups (defensive).
        val leftovers = choices.filter { (_, tag) ->
            val id = tag.optString("id")
            id.isNotBlank() && usedIds.add(id)
        }
        if (leftovers.isNotEmpty()) {
            groups += DiscoverTagGroup("", leftovers)
        }
        return groups
    }

    // Fallback when caller did not pass nativeGroups: preserve pinned vs flat remainder cleanly.
    if (pinnedEntries.isEmpty()) {
        val flat = buildList {
            add(defaultEntry)
            choices.forEach { entry ->
                val id = entry.second.optString("id")
                if (id.isNotBlank() && usedIds.add(id)) add(entry)
            }
        }
        return if (flat.size > 1) listOf(DiscoverTagGroup("", flat)) else emptyList()
    }
    val groups = mutableListOf(DiscoverTagGroup("置顶", listOf(defaultEntry) + pinnedEntries))
    val remaining = choices.filter { (_, tag) ->
        val id = tag.optString("id")
        id.isNotBlank() && usedIds.add(id)
    }
    if (remaining.isNotEmpty()) {
        groups += DiscoverTagGroup("", remaining)
    }
    return groups
}

/**
 * Room 06.3 "全部分类" modal dialog (.tagsPanel):
 * - Displays plugin native groups (`置顶` + each native group) in 4-col (narrow 2-col) `.tagset` grids.
 * - Renders flat untitled tags cleanly without a left title column (`.tagset.flat`).
 * - Focuses the active tag on open and clamps horizontal D-pad traversal per grid row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiscoverTagsSheet(
    sourceName: String,
    choices: List<Pair<String, JSONObject>>,
    pinnedCount: Int,
    selectedTagId: String,
    onSelect: (JSONObject) -> Unit,
    onDismiss: () -> Unit,
    nativeGroups: List<Pair<String, List<JSONObject>>> = emptyList(),
) {
    val c = LocalPrismColors.current
    val currentDismiss by rememberUpdatedState(onDismiss)
    val groups = remember(choices, pinnedCount, nativeGroups) {
        groupDiscoveryTags(choices, pinnedCount, nativeGroups)
    }

    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0.56f, blurRadius = 10)
        val reveal by rememberPrismDialogReveal()
        val viewport = LocalPrismViewport.current
        val deviceProfile = LocalDeviceProfile.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        val view = LocalView.current

        val compact = viewport.isCompactWidth || viewport.isShortHeight
        val columns = if (viewport.isCompactWidth) 2 else 4
        val firstSelectedFocus = remember { FocusRequester() }
        val closeFocus = remember { FocusRequester() }
        val firstGroupIndex = remember(groups) { groups.indexOfFirst { it.tags.isNotEmpty() } }
        val firstRowSize = minOf(columns, groups.getOrNull(firstGroupIndex)?.tags?.size ?: 0)
        val firstRow = remember(firstRowSize) { List(firstRowSize) { FocusRequester() } }
        // Down from the fixed header should retrace Up, even when the selected tag is elsewhere.
        var returnFocus by remember(firstRow) { mutableStateOf(firstRow.firstOrNull() ?: FocusRequester.Cancel) }
        val hasSelectedMatch = remember(groups, selectedTagId) {
            groups.any { g -> g.tags.any { it.second.optString("id") == selectedTagId } }
        }

        LaunchedEffect(windowFocused, hasSelectedMatch) {
            if (!windowFocused) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (latestInTouchMode) return@LaunchedEffect
            val target = if (hasSelectedMatch) firstSelectedFocus else firstRow.firstOrNull() ?: closeFocus
            repeat(8) {
                withFrameNanos { }
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .matchParentSize()
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            val scrollState = rememberScrollState()
            val sheetShape = RoundedCornerShape(18.dp)
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .prismSafeDrawingPadding()
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                        .widthIn(max = 500.dp)
                        .fillMaxWidth(0.94f)
                        .heightIn(max = (viewport.availableHeight - 32.dp).coerceAtLeast(200.dp))
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(sheetShape, c, isDialog = true)
                        .focusGroup()
                        .padding(
                            horizontal = if (compact) 16.dp else 22.dp,
                            vertical = if (compact) 14.dp else 18.dp,
                        ),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "全部分类",
                                color = c.foreground,
                                fontFamily = FontFamily.Serif,
                                fontSize = if (compact) 18.sp else 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            if (sourceName.isNotBlank()) {
                                Text(
                                    text = sourceName,
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        AuraIconButton(
                            icon = "close",
                            description = "关闭分类",
                            onClick = onDismiss,
                            modifier = Modifier.focusRequester(closeFocus).focusProperties {
                                down = returnFocus
                                up = FocusRequester.Cancel
                                left = FocusRequester.Cancel
                                right = FocusRequester.Cancel
                            },
                            size = 34.dp,
                        )
                    }
                    Spacer(Modifier.height(if (compact) 10.dp else 12.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    Spacer(Modifier.height(if (compact) 8.dp else 10.dp))

                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .viewportScrollFade(scrollState, topFade = 12.dp, bottomFade = 16.dp)
                            .verticalScroll(scrollState)
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
                    ) {
                        var assignedSelected = false

                        groups.forEachIndexed { groupIndex, group ->
                            val tagRows = remember(group.tags, columns) { group.tags.chunked(columns) }
                            val gridContent: @Composable (Modifier) -> Unit = { gridModifier ->
                                Column(
                                    gridModifier,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    tagRows.forEachIndexed { rowIndex, rowItems ->
                                        val isFirstGridRow = groupIndex == firstGroupIndex && rowIndex == 0
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            rowItems.forEachIndexed { colIndex, (label, tag) ->
                                                val id = tag.optString("id")
                                                val isSelected = id == selectedTagId
                                                val rowFocus = if (isFirstGridRow) firstRow[colIndex] else null
                                                val reqMod = if (isSelected && !assignedSelected) {
                                                    assignedSelected = true
                                                    Modifier.focusRequester(firstSelectedFocus)
                                                } else Modifier
                                                PrismInteractiveSurface(
                                                    onClick = {
                                                        onSelect(tag)
                                                        onDismiss()
                                                    },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .heightIn(min = 36.dp)
                                                        .then(reqMod)
                                                        .then(if (rowFocus != null) Modifier.focusRequester(rowFocus) else Modifier)
                                                        .focusProperties {
                                                            if (colIndex == 0) left = FocusRequester.Cancel
                                                            if (colIndex == rowItems.lastIndex) right = FocusRequester.Cancel
                                                            if (isFirstGridRow) up = closeFocus
                                                        },
                                                    onFocusedChanged = { focused ->
                                                        if (focused && rowFocus != null) returnFocus = rowFocus
                                                    },
                                                    shape = RoundedCornerShape(8.dp),
                                                    selected = isSelected,
                                                    focusScale = 1f,
                                                    focusRing = c.focus,
                                                    revealOnFocus = true,
                                                    role = Role.Button,
                                                    backgroundColor = if (isSelected) {
                                                        c.accent.copy(alpha = if (c.isLight) 0.14f else 0.18f)
                                                    } else {
                                                        c.lift
                                                    },
                                                    borderColor = if (isSelected) c.accent.copy(alpha = 0.32f) else null,
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 7.dp),
                                                ) { focused ->
                                                    Text(
                                                        text = label,
                                                        color = when {
                                                            isSelected -> c.accent
                                                            focused -> c.foreground
                                                            else -> c.foreground.copy(alpha = 0.88f)
                                                        },
                                                        fontSize = if (compact) 12.5.sp else 13.5.sp,
                                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            }
                                            repeat(columns - rowItems.size) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }

                            if (group.title.isNotBlank()) {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = group.title,
                                        color = c.muted,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .width(if (compact) 44.dp else 54.dp)
                                            .padding(top = 8.dp),
                                    )
                                    gridContent(Modifier.weight(1f))
                                }
                            } else {
                                gridContent(Modifier.fillMaxWidth().padding(vertical = 2.dp))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
    }
}
