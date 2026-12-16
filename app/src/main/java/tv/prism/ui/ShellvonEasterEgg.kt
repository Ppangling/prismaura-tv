package tv.prism.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.R
import tv.prism.catalog.SearchEntity
import tv.prism.ui.widgets.AuraThemeCard
import tv.prism.ui.widgets.FocusRowRevealSpec
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDetailHero
import tv.prism.ui.widgets.PrismShelfHeader
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismColors
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.revealFocusRow
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.viewportScrollFade
import java.util.Calendar

internal const val CUSTOM_THEME_ID = "custom"
internal const val DEFAULT_CUSTOM_THEME_HUE = 195
internal const val EASTER_EGG_PLUGIN_ID = "__prism_easter_egg__"
internal const val EASTER_EGG_ARTIST_ID = "shellvon"
internal const val EASTER_EGG_ARTWORK_ICON = "shellvon"

internal fun normalizeThemeHue(hue: Int): Int = ((hue % 360) + 360) % 360

internal val customHuePresets: List<Pair<Int, String>> = listOf(
    195 to "深海微光（195°）",
    225 to "夜幕冰蓝（225°）",
    265 to "暮光星紫（265°）",
    325 to "晚霞玫瑰（325°）",
    350 to "玫瑰绯夜（350°）",
    22 to "复古赤陶（22°）",
    45 to "暖金琥珀（45°）",
    105 to "松林微雾（105°）",
    155 to "苔青夜雾（155°）",
)

internal fun customHueName(hue: Int): String = when (normalizeThemeHue(hue)) {
    in 0..14, in 345..359 -> "玫瑰绯夜"
    in 15..44 -> "复古赤陶"
    in 45..74 -> "暖金琥珀"
    in 75..134 -> "松林微雾"
    in 135..174 -> "苔青夜雾"
    in 175..214 -> "深海微光"
    in 215..249 -> "夜幕冰蓝"
    in 250..294 -> "暮光星紫"
    else -> "晚霞玫瑰"
}

internal fun nextCustomHuePreset(currentHue: Int): Int {
    val normalized = normalizeThemeHue(currentHue)
    val exactIndex = customHuePresets.indexOfFirst { it.first == normalized }
    if (exactIndex >= 0) return customHuePresets[(exactIndex + 1) % customHuePresets.size].first
    val currentName = customHueName(normalized)
    return customHuePresets.firstOrNull { customHueName(it.first) != currentName }?.first
        ?: customHuePresets.first().first
}

internal fun isShellvonArtistQuery(searchType: String, query: String): Boolean =
    searchType == "artist" && query.trim().equals(EASTER_EGG_ARTIST_ID, ignoreCase = true)

internal fun isShellvonEntity(pluginId: String, kind: String, item: JSONObject?): Boolean =
    pluginId == EASTER_EGG_PLUGIN_ID &&
        kind == "artist" &&
        item?.optString("id") == EASTER_EGG_ARTIST_ID

internal fun shellvonSearchEntity(): SearchEntity =
    SearchEntity(
        pluginId = EASTER_EGG_PLUGIN_ID,
        sourceName = "富贵与阿刁",
        data = JSONObject()
            .put("id", EASTER_EGG_ARTIST_ID)
            .put("name", EASTER_EGG_ARTIST_ID)
            .put("title", EASTER_EGG_ARTIST_ID)
            .put("description", "富贵与阿刁的铲屎官"),
    )

internal fun shellvonGreeting(hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): String {
    val tail = when (hourOfDay) {
        in 5..11 -> "早安，希望今天的音乐陪你开启好心情。"
        in 12..17 -> "午后好，希望此刻的音乐陪你放松片刻。"
        in 18..23 -> "晚上好，希望你今晚听得开心。"
        else -> "夜深了，听完这几首就早点休息吧。"
    }
    return "被你找到啦。$tail"
}

@Composable
internal fun ShellvonAvatar(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.easter_egg_shellvon),
        contentDescription = "富贵与阿刁",
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize().clip(CircleShape),
    )
}

private data class ShellvonStudioNote(
    val icon: String,
    val title: String,
    val body: String,
)

private val shellvonStudioNotes = listOf(
    ShellvonStudioNote(
        icon = "heart",
        title = "富贵与阿刁",
        body = "两只小家伙守在屏幕旁，陪你把客厅变成安静舒适的私人音乐厅。",
    ),
    ShellvonStudioNote(
        icon = "palette",
        title = "暗室微光",
        body = "私藏色相仅调校高光与余晖，始终保留深邃暗场层次与远距大屏可读性。",
    ),
    ShellvonStudioNote(
        icon = "qr",
        title = "360° 自由调色",
        body = "除上方预设外，打开「手机调色」可在手机端滑动色环无级微调，并随备份同步。",
    ),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShellvonEasterEggDetailView(
    modifier: Modifier,
    title: String,
    theme: String,
    customThemeUnlocked: Boolean,
    customThemeHue: Int,
    hasQueue: Boolean,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    pageScope: CoroutineScope,
    onBack: () -> Unit,
    onUnlockCustomTheme: (applyNow: Boolean) -> Unit,
    onUpdatePreference: (key: String, value: String) -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenPhoneThemeHub: (FocusRequester?) -> Unit,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val easterEggGreeting = remember { shellvonGreeting() }
    val isCustomActive = customThemeUnlocked && theme == CUSTOM_THEME_ID
    val normalizedHue = normalizeThemeHue(customThemeHue)
    val phoneActionFocus = remember { FocusRequester() }
    val presetRowState = rememberLazyListState()
    val presetRequesters = remember { List(customHuePresets.size) { FocusRequester() } }
    val notesFocus = remember { FocusRequester() }
    var lastPresetIndex by remember {
        mutableIntStateOf(customHuePresets.indexOfFirst { it.first == normalizedHue }.coerceAtLeast(0))
    }
    var heroActionsFocused by remember { mutableStateOf(false) }
    var presetRowFocused by remember { mutableStateOf(false) }

    val defaultReveal = LocalBringIntoViewSpec.current
    val detailReveal = remember(defaultReveal) {
        FocusRowRevealSpec(defaultReveal) { heroActionsFocused || presetRowFocused }
    }

    LaunchedEffect(heroActionsFocused) {
        if (heroActionsFocused) {
            if (motion) shellFocus.browseSongListState.animateScrollToItem(0)
            else shellFocus.browseSongListState.scrollToItem(0)
        }
    }
    LaunchedEffect(presetRowFocused) {
        if (presetRowFocused) {
            withFrameNanos { }
            shellFocus.browseSongListState.revealFocusRow(2, motion)
        }
    }

    fun focusPresetShelf(): Boolean {
        val idx = lastPresetIndex.coerceIn(0, customHuePresets.lastIndex)
        val target = presetRequesters[idx]
        if (runCatching { target.requestFocus() }.getOrDefault(false)) return true
        pageScope.launch {
            shellFocus.browseSongListState.revealFocusRow(2, motion)
            target.requestAfterScroll { presetRowState.scrollToItem(idx) }
        }
        return true
    }

    fun focusHeroTop() {
        pageScope.launch {
            if (motion) shellFocus.browseSongListState.animateScrollToItem(0)
            else shellFocus.browseSongListState.scrollToItem(0)
            repeat(6) {
                if (shellFocus.detailHeaderFocus.requestIfAttached()) return@launch
                withFrameNanos { }
            }
            runCatching { navTabFocus.requestFocus() }
        }
    }

    fun applyPresetHue(hue: Int) {
        if (!customThemeUnlocked) {
            onUnlockCustomTheme(true)
        } else if (!isCustomActive) {
            onUpdatePreference("theme", CUSTOM_THEME_ID)
        }
        onUpdatePreference("customThemeHue", hue.toString())
    }

    val actionLabel = when {
        !customThemeUnlocked -> "解锁「私藏配色」"
        !isCustomActive -> "启用「私藏配色」"
        else -> "换个配色 · ${customHueName(customThemeHue)}"
    }

    val bottomClearance = maxOf(24.dp, LocalMiniPlayerClearance.current)
    CompositionLocalProvider(LocalBringIntoViewSpec provides detailReveal) {
        LazyColumn(
            state = shellFocus.browseSongListState,
            modifier = modifier.viewportScrollFade(shellFocus.browseSongListState),
            contentPadding = PaddingValues(bottom = bottomClearance),
        ) {
            item {
                PrismDetailHero(
                    title = title,
                    eyebrow = "EASTER EGG / 隐藏彩蛋",
                    meta = "富贵与阿刁的铲屎官 · ${customHuePresets.size} 款私藏色相",
                    description = easterEggGreeting,
                    artwork = "",
                    portrait = true,
                    customAvatar = { ShellvonAvatar(Modifier.fillMaxSize()) },
                    onBack = onBack,
                    onActionsFocusChanged = {
                        heroActionsFocused = it
                        shellFocus.detailHeaderFocused = it
                    },
                    modifier = Modifier.padding(bottom = 20.dp),
                ) {
                    val heroEdge = Modifier.focusProperties { up = navTabFocus }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                focusPresetShelf()
                            } else {
                                false
                            }
                        }
                    PrismAction(
                        actionLabel,
                        {
                            if (!customThemeUnlocked) {
                                onUnlockCustomTheme(true)
                            } else if (!isCustomActive) {
                                onUpdatePreference("theme", CUSTOM_THEME_ID)
                            } else {
                                val nextHue = nextCustomHuePreset(customThemeHue)
                                onUpdatePreference("customThemeHue", nextHue.toString())
                            }
                        },
                        heroEdge.focusAnchor(shellFocus.detailHeaderFocus),
                        primary = true,
                        icon = if (isCustomActive) "refresh" else "palette",
                    )
                    if (customThemeUnlocked) {
                        PrismAction(
                            "外观设置",
                            onOpenAppearanceSettings,
                            heroEdge,
                            icon = "settings",
                        )
                        if (!LocalDeviceProfile.current.isHandset) {
                            PrismAction(
                                "手机调色",
                                { onOpenPhoneThemeHub(phoneActionFocus) },
                                heroEdge.focusRequester(phoneActionFocus),
                                icon = "qr",
                            )
                        }
                    }
                }
            }
            item {
                PrismShelfHeader("私藏色相", customHuePresets.size, "", {}, countUnit = "款")
            }
            item {
                val rowEdgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
                CompositionLocalProvider(LocalBringIntoViewSpec provides rowEdgeReveal) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth()
                            .onFocusChanged { presetRowFocused = it.hasFocus }
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (event.key) {
                                    Key.DirectionUp -> {
                                        focusHeroTop()
                                        true
                                    }
                                    Key.DirectionDown -> {
                                        if (runCatching { notesFocus.requestFocus() }.getOrDefault(false)) {
                                            true
                                        } else {
                                            pageScope.launch {
                                                shellFocus.browseSongListState.revealFocusRow(4, motion)
                                                notesFocus.requestAfterScroll { }
                                            }
                                            true
                                        }
                                    }
                                    else -> false
                                }
                            }
                            .focusGroup(),
                        state = presetRowState,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                    ) {
                        itemsIndexed(customHuePresets, key = { _, pair -> pair.first }) { idx, (hue, _) ->
                            val selected = isCustomActive && normalizedHue == hue
                            AuraThemeCard(
                                label = customHueName(hue),
                                subtitle = "${hue}° · ${if (selected) "当前启用" else if (inTouchMode) "轻点切换" else "按确定切换"}",
                                colors = prismColors(CUSTOM_THEME_ID, hue),
                                selected = selected,
                                onClick = { applyPresetHue(hue) },
                                modifier = Modifier.width(172.dp)
                                    .focusRequester(presetRequesters[idx])
                                    .onFocusChanged { if (it.isFocused) lastPresetIndex = idx }
                                    .focusProperties {
                                        if (idx == 0) left = FocusRequester.Cancel
                                        if (idx == customHuePresets.lastIndex) right = FocusRequester.Cancel
                                    },
                            )
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(10.dp))
                PrismShelfHeader("客厅手记", null, "", {})
            }
            item {
                val notesContainerModifier = Modifier.fillMaxWidth()
                    .padding(top = 4.dp)
                    .focusRequester(notesFocus)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                            focusPresetShelf()
                        } else {
                            false
                        }
                    }
                    .focusProperties {
                        if (hasQueue) down = shellFocus.miniFocus
                    }
                    .rowFocus(cornerRadius = 16.dp)
                    .focusable()
                    .padding(4.dp)
                if (viewport.isCompactBody) {
                    Column(
                        modifier = notesContainerModifier,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        shellvonStudioNotes.forEach { note ->
                            ShellvonStudioNoteCard(note, Modifier.fillMaxWidth())
                        }
                    }
                } else {
                    Row(
                        modifier = notesContainerModifier,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        shellvonStudioNotes.forEach { note ->
                            ShellvonStudioNoteCard(note, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShellvonStudioNoteCard(
    note: ShellvonStudioNote,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(c.panel.copy(alpha = .58f))
            .border(1.dp, c.line.copy(alpha = .60f), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.accent.copy(alpha = .12f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(note.icon, Modifier.size(15.dp), c.accent)
            }
            Text(
                note.title,
                color = c.foreground,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Text(
            note.body,
            color = c.muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}
