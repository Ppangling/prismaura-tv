package tv.prism.ui.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlin.math.sin
import tv.prism.catalog.SearchSuggestion
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode

/* An irregular comb of light, not a music visualiser: it stands for the strand the station was
   folded from. When the radio stream is live on Capable hardware, a gentle ~18fps breathing drift
   keeps the comb alive without pretending to FFT-sample audio. */
private const val SPECTRUM_FPS = 18L

@Composable fun AuraSpectrum(modifier: Modifier = Modifier, active: Boolean = true) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val moving = active && LocalAuraMotion.current && LocalPlaybackActive.current && tier != AuraVisualTier.Lite
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving, lifecycle) {
        if (!moving) return@LaunchedEffect
        val stepMs = 1_000L / SPECTRUM_FPS
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                phase.floatValue = android.os.SystemClock.uptimeMillis() / 1_000f
                delay(stepMs)
            }
        }
    }
    Canvas(modifier) {
        val bars = 26
        val step = size.width / bars
        val barWidth = step * .52f
        val t = if (moving) phase.floatValue else 0f
        for (i in 0 until bars) {
            val n = ((i * 37 + 11) % 17) / 16f
            val baseRatio = .16f + .84f * n
            val ratio = if (moving) (baseRatio * (1f + .18f * sin(t * 2.2f + i * .55f))).coerceIn(.14f, 1f) else baseRatio
            val h = size.height * ratio
            val alpha = if (active) .28f + .5f * ratio else .1f
            drawRoundRect(
                color = c.accent.copy(alpha = alpha),
                topLeft = Offset(i * step, size.height - h),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

/** One home entry for the same continuous FM session used by discovery and the player. */
@Composable fun AuraRadioCard(active: Boolean, loading: Boolean, status: String, onPlay: () -> Unit,
                             modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val inTouchMode = rememberInTouchMode()
    val narrowCard = LocalPrismViewport.current.isTightBody
    Column(
        modifier.auraFocus(PrismCardShape)
            .prismOpticalSurface(PrismCardShape, c, tier)
            .semantics {
                if (loading) stateDescription = "准备中"
                else if (active) stateDescription = "播放中"
            }
            .tvClickable(onPlay, onLongPress, role = Role.Button)
            .padding(horizontal = if (narrowCard) 10.dp else 14.dp, vertical = if (narrowCard) 8.dp else 10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (narrowCard) 5.dp else 6.dp)) {
            Glyph("radio", Modifier.size(if (narrowCard) 16.dp else 18.dp), c.accent)
            Text("极光电台", color = c.foreground, fontSize = if (narrowCard) 13.5.sp else 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val actionText = when {
                loading -> "准备中"
                active -> if (narrowCard) "播放中" else "继续收听"
                narrowCard -> ""
                inTouchMode -> "轻点开启"
                else -> "确定开启"
            }
            if (actionText.isNotEmpty()) {
                Text(actionText, color = c.accent, fontSize = 11.sp, maxLines = 1)
            }
        }
        Spacer(Modifier.height(2.dp))
        if (loading) PrismSkeletonLine("电台准备中", Modifier.width(if (narrowCard) 104.dp else 140.dp).height(15.dp))
        else Text(status.ifBlank { "熟悉的旋律，穿插一些新发现" },
            color = c.muted, fontSize = if (narrowCard) 11.5.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        AuraSpectrum(Modifier.fillMaxWidth().height(if (narrowCard) 14.dp else 18.dp), active = active && !loading)
    }
}

@Composable
internal fun AuraHotCard(
    title: String, onOpen: () -> Unit, modifier: Modifier = Modifier,
    status: String = "", loading: Boolean = false,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val shape = PrismCardShape
    val narrowCard = LocalPrismViewport.current.isTightBody
    Row(
        modifier.auraFocus(shape)
            .prismOpticalSurface(shape, c, tier)
            .tvClickable(onClick = onOpen, role = Role.Button)
            .padding(horizontal = if (narrowCard) 10.dp else 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (narrowCard) 7.dp else 10.dp),
    ) {
        Glyph("trendUp", Modifier.size(if (narrowCard) 18.dp else 22.dp), c.accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("平台热榜", color = c.foreground, fontSize = if (narrowCard) 13.5.sp else 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (loading && title.isBlank()) {
                PrismSkeletonLine("榜单加载中", Modifier.width(if (narrowCard) 84.dp else 104.dp).height(13.dp))
            } else {
                Text(title.ifBlank { status }, color = c.muted, fontSize = if (narrowCard) 11.5.sp else 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Glyph("chevR", Modifier.size(if (narrowCard) 12.dp else 14.dp), c.muted)
    }
}

@Composable
internal fun prismSheetCaptionHeight(): Dp = with(LocalDensity.current) { 52.sp.toDp() } + 3.dp

@Composable
internal fun RecommendationSkeleton() {
    val captionHeight = prismSheetCaptionHeight()
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 12.dp)
            .semantics { contentDescription = "正在加载内容" },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(4) { index ->
            Column(Modifier.width(132.dp).padding(6.dp)) {
                PrismSkeletonLine("", Modifier.fillMaxWidth().aspectRatio(1f))
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.fillMaxWidth().heightIn(min = captionHeight),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    PrismSkeletonLine("", Modifier.fillMaxWidth(if (index % 2 == 0) .84f else .74f).height(14.dp))
                    PrismSkeletonLine("", Modifier.fillMaxWidth(if (index % 2 == 0) .56f else .48f).height(14.dp))
                    PrismSkeletonLine("", Modifier.fillMaxWidth(.42f).height(12.dp))
                }
            }
        }
    }
}

/** One cover card on a shelf. The whole tile is the target, not a button under it. */
@Composable
fun PrismCoverCard(song: Song, index: Int, onClick: () -> Unit, modifier: Modifier = Modifier, current: Boolean = false, onLongPress: (() -> Unit)? = null) {
    val c = LocalPrismColors.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val activeFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !activeFocused
    Column(
        modifier
            .width(132.dp)
            .auraFocus(PrismCardShape)
            .onFocusChanged { focused = it.isFocused }
            .clip(PrismCardShape)
            .background(
                when {
                    activeFocused -> c.accent.copy(alpha = .12f)
                    anchoredFocused -> c.accent.copy(alpha = .035f)
                    else -> Color.Transparent
                },
            )
            .semantics { if (current) stateDescription = "正在播放" }
            .tvClickable(onClick, onLongPress, role = Role.Button)
            .padding(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            CoverArt(song, Modifier.fillMaxSize().border(0.5.dp, c.foreground.copy(alpha = .08f), RoundedCornerShape(10.dp)), 10.dp, sampleSize = 280)
            if (current) NowPlayingBars(c.accent, Modifier.align(Alignment.BottomEnd).padding(8.dp), height = 12.dp, barWidth = 2.dp)
        }
        Spacer(Modifier.height(8.dp))
        Text(song.title, color = c.foreground, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.focusedMarquee(activeFocused))
        Spacer(Modifier.height(2.dp))
        Text(song.artist.ifBlank { "未知" }, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The control 管理模式 puts in front of every row and card. Empty when unselected so the
    list still reads as a list while you browse for what to remove. */
@Composable
fun PrismCheckmark(checked: Boolean, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(size * .3f)
    Box(modifier.size(size).clip(shape)
        .background(if (checked) c.accent else Color.Transparent)
        .border(if (checked) 0.dp else 1.dp, c.muted.copy(alpha = .55f), shape),
        contentAlignment = Alignment.Center) {
        if (checked) Glyph("check", Modifier.size(size * .76f), c.onAccent)
    }
}

/** A recommended sheet: same tile as a song card, but the subtitle is the source. */
@Composable
fun PrismSheetCard(title: String, artwork: String, subtitle: String, modifier: Modifier = Modifier,
                   selected: Boolean? = null, portrait: Boolean = false, onLongPress: (() -> Unit)? = null, shelfFocused: Boolean? = null, onShelfFocusChanged: (Boolean) -> Unit = {}, artworkIcon: String? = null, collageArtworks: List<String> = emptyList(), cardWidth: Dp? = 132.dp, onClick: () -> Unit) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val rawHighlighted = shelfFocused ?: focused
    val activeHighlighted = rememberVisualFocusActive(rawHighlighted)
    val anchoredHighlighted = rawHighlighted && !windowFocused && !activeHighlighted
    val activeShelfCursor = shelfFocused == true && activeHighlighted
    val shelfBorder = when {
        activeShelfCursor || (shelfFocused != null && selected == true && windowFocused) -> if (tier == AuraVisualTier.Lite) {
            Modifier.border(2.dp, c.accent, PrismCardShape)
        } else {
            Modifier.border(
                1.8.dp,
                Brush.linearGradient(
                    0f to lerp(c.accent, Color.White, .26f).copy(alpha = .96f),
                    .55f to c.accent.copy(alpha = .88f),
                    1f to c.accent.copy(alpha = .65f),
                ),
                PrismCardShape,
            )
        }
        shelfFocused == true && anchoredHighlighted -> Modifier.border(1.dp, c.accent.copy(alpha = .24f), PrismCardShape)
        selected == true -> Modifier.border(1.dp, c.accent, PrismCardShape)
        else -> Modifier
    }
    Column(
        modifier.then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier)
            .then(if (shelfFocused == null) Modifier.auraFocus(PrismCardShape) else Modifier.hoverable(interaction))
            .onFocusChanged {
                if (shelfFocused == null) focused = it.isFocused else onShelfFocusChanged(it.isFocused)
            }
            .clip(PrismCardShape)
            .background(
                when {
                    activeHighlighted || selected == true -> c.accent.copy(alpha = .12f)
                    anchoredHighlighted -> c.accent.copy(alpha = .035f)
                    shelfFocused != null && hovered -> c.accent.copy(alpha = .05f)
                    else -> Color.Transparent
                },
            )
            .then(shelfBorder)
            .semantics { if (selected != null) this.selected = selected }
            .tvClickable(onClick, onLongPress, role = if (selected != null) Role.Checkbox else Role.Button)
            .padding(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            Box(Modifier.matchParentSize().clip(if (portrait) CircleShape else RoundedCornerShape(10.dp))) {
                if (artworkIcon == null) {
                    val effectiveArtworks = when {
                        isValidArtworkUrl(artwork) -> listOf(artwork.trim())
                        !portrait -> collageArtworks
                        else -> emptyList()
                    }
                    MusicCollageArtwork(title, effectiveArtworks, Modifier.matchParentSize(), sampleSize = 280)
                } else if (artworkIcon == tv.prism.ui.EASTER_EGG_ARTWORK_ICON) {
                    tv.prism.ui.ShellvonAvatar(Modifier.matchParentSize())
                } else Box(Modifier.matchParentSize().background(c.accent.copy(alpha = .09f)), contentAlignment = Alignment.Center) {
                    Glyph(artworkIcon, Modifier.size(34.dp), c.accent)
                }
            }
            if (selected != null) PrismCheckmark(selected, Modifier.align(Alignment.TopEnd).padding(6.dp), 22.dp)
        }
        Spacer(Modifier.height(8.dp))
        // Keep the caption together; short titles leave space below the source, not between.
        val captionHeight = prismSheetCaptionHeight()
        Column(
            Modifier.fillMaxWidth().heightIn(min = if (portrait) 0.dp else captionHeight),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(title, color = c.foreground, fontSize = if (portrait) 15.sp else 14.sp,
                fontWeight = FontWeight.Medium, lineHeight = if (portrait) 20.sp else 18.sp,
                maxLines = if (portrait) 1 else 2, overflow = TextOverflow.Ellipsis,
                modifier = if (portrait) Modifier.focusedMarquee(activeHighlighted) else Modifier)
            Text(subtitle, color = c.muted, fontSize = 12.sp, lineHeight = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Section header: name, count, and the way out. */
@Composable
fun PrismShelfHeader(
    title: String, count: Int?, action: String, onAction: () -> Unit, actionFocus: FocusRequester? = null,
    actionEdges: Modifier = Modifier, actionIcon: String? = null, primaryAction: Boolean = false,
    countUnit: String = "首",
) {
    val c = LocalPrismColors.current
    val compact = LocalPrismViewport.current.isCompactWidth
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        /* 标题+计数收进一个占满剩余宽度的容器。
           标题用 weight(fill = false) 限制在「半行以内」避免长标题挤掉按钮，但这份没用完的
           份额不会被回收，若与按钮同处一个 Row，剩余空白会落在按钮右侧、把按钮推离右边缘。
           因此把标题与按钮分到两层：内层吃掉全部剩余宽度，按钮始终贴住右边缘。 */
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                color = c.foreground,
                fontSize = if (compact) 17.sp else 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (count != null) {
                Spacer(Modifier.width(8.dp))
                Text("$count $countUnit", color = c.muted, fontSize = 12.sp, maxLines = 1)
            }
        }
        /* The action sits flush against the page's clipped edge; its focus scale would push
           the ring past the clip, so keep a small inset the scale can live inside. */
        if (action.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            PrismAction(
                action,
                onAction,
                (if (actionFocus != null) Modifier.focusRequester(actionFocus) else Modifier).then(actionEdges).padding(end = 6.dp),
                icon = actionIcon,
                primary = primaryAction,
                compact = compact,
            )
        }
    }
}

/** Empty collection: the sentence and its way out sit together, at one fixed
    spot with one fixed padding. Each tab used to lay out its own version, so
    switching tabs made the hint jump sideways and up/down. */
@Composable
fun PrismEmptyState(hint: String, action: String? = null, onAction: (() -> Unit)? = null, actionModifier: Modifier = Modifier,
                    centered: Boolean = false) {
    val c = LocalPrismColors.current
    if (centered) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val topPad = if (maxHeight < 220.dp) (maxHeight * .16f).coerceIn(8.dp, 84.dp) else 84.dp
            val gap = if (maxHeight < 180.dp) 10.dp else 18.dp
            Column(
                Modifier.fillMaxWidth().padding(top = topPad),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(hint, color = c.muted, fontSize = 15.sp, textAlign = TextAlign.Center)
                if (action != null && onAction != null) {
                    Spacer(Modifier.height(gap))
                    PrismAction(action, onAction, actionModifier, primary = true)
                }
            }
        }
    } else {
        Column(Modifier.padding(start = 6.dp, top = 4.dp), horizontalAlignment = Alignment.Start) {
            Text(hint, color = c.muted, fontSize = 12.sp, textAlign = TextAlign.Start)
            if (action != null && onAction != null) {
                Spacer(Modifier.height(10.dp))
                PrismAction(action, onAction, actionModifier, primary = false)
            }
        }
    }
}

/** A suggestion is a promise: OK starts that search, no second field to confirm. */
@Composable
fun PrismSuggestionRow(term: String, badge: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                       artwork: String = "", subtitle: String = "") {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    Row(
        modifier.fillMaxWidth().height(if (subtitle.isNotBlank() || artwork.isNotBlank()) 54.dp else 46.dp)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .prismRowVisual(focused = focused, cornerRadius = 10.dp)
            .semantics {
                contentDescription = if (inTouchMode) "$term，$badge" else "$term，$badge，确定即搜索"
            }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isValidArtworkUrl(artwork)) {
            MusicArtwork(
                title = term,
                artwork = artwork,
                modifier = Modifier.size(38.dp).clip(RoundedCornerShape(6.dp)),
                sampleSize = 128,
                contentDescription = null,
            )
        } else {
            Glyph(if (badge == "历史") "history" else "search", Modifier.size(15.dp), if (visualFocused) c.accent else c.muted)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(term, color = c.foreground, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = c.muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(badge, color = c.muted, fontSize = 10.sp, maxLines = 1)
        if (!inTouchMode) {
            Spacer(Modifier.width(12.dp))
            Text(if (visualFocused) "确定搜索" else "", Modifier.width(52.dp), color = c.accent, fontSize = 10.sp, textAlign = TextAlign.End, maxLines = 1)
        }
    }
}

@Composable
internal fun PrismSearchSuggestionCard(item: SearchSuggestion, type: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val imageShape = if (type == "artist") CircleShape else RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    Row(
        modifier
            .height(84.dp)
            .keepFocusVisible()
            .auraFocus(PrismCardShape, scale = 1.022f)
            .onFocusChanged { focused = it.isFocused }
            .prismOpticalSurface(PrismCardShape, c, tier)
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MusicArtwork(
            title = item.title,
            artwork = item.artwork,
            modifier = Modifier
                .size(64.dp)
                .clip(imageShape)
                .border(0.5.dp, c.accent.copy(alpha = .18f), imageShape),
            sampleSize = 192,
            contentDescription = null,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                item.title,
                color = c.foreground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.focusedMarquee(visualFocused),
            )
            Text(
                item.subtitle.ifBlank { when (type) { "artist" -> "搜索歌手作品"; "album" -> "搜索专辑"; else -> "搜索歌单" } },
                color = c.muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(c.accent.copy(alpha = .10f))
                    .padding(horizontal = 6.dp, vertical = 1.5.dp),
            ) {
                Text(item.badge, color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}
