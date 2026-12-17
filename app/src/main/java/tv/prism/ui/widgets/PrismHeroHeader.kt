package tv.prism.ui.widgets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.rememberInTouchMode

@Composable
fun PrismHero(
    song: Song?, onContinue: () -> Unit,
    continueAnchor: FocusAnchor? = null,
    modifier: Modifier = Modifier,
    hasSources: Boolean = true,
    favorite: Boolean = false,
    playing: Boolean = false,
    compactOverride: Boolean? = null,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val shape = RoundedCornerShape(18.dp)
    val ambience = rememberAmbience(song)
    val targetWash = remember(song?.key, ambience) {
        if (song == null) null else ambience.firstOrNull()?.let { Color(it) }
    }
    val heroWash by animateColorAsState(
        targetWash ?: Color.Transparent,
        tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 650, easing = FastOutSlowInEasing),
        label = "hero wash",
    )
    @Composable
    fun HeroSurface(compact: Boolean, rootModifier: Modifier) {
        var focused by remember { mutableStateOf(false) }
        val visualFocused = rememberVisualFocusActive(focused)
        Box(
            rootModifier
                .then(if (continueAnchor != null) Modifier.focusAnchor(continueAnchor) else Modifier)
                .fillMaxWidth().heightIn(min = 172.dp)
                /* The page clips its bounds, so any scale would push the rounded corner and the
                   focus ring past the clip edge at top-left. The ring alone must carry focus. */
                .auraFocus(shape, 1f)
                .onFocusChanged { focused = it.isFocused }
                .prismOpticalSurface(shape, c, tier, washColor = if (heroWash.alpha > .01f) heroWash else null)
                .semantics {
                    contentDescription = when {
                        song != null -> "继续播放 ${song.title}"
                        hasSources -> "探索音乐"
                        else -> "连接音乐世界"
                    }
                }
                .tvClickable(onContinue, onLongPress, role = Role.Button),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 172.dp)
                    .padding(start = if (compact) 22.dp else 26.dp, end = 16.dp, top = 20.dp, bottom = 20.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(song?.title ?: "让音乐，有光。", color = c.foreground, fontSize = if (compact) 27.sp else 34.sp, lineHeight = if (compact) 34.sp else 42.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.focusedMarquee(song != null && visualFocused))
                    Spacer(Modifier.height(6.dp))
                    /* The source is the last word on this line, so its icon belongs right after it —
                       in the play row below the icon only repeated what the text already says. */
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            song?.let { s -> listOfNotNull(s.artist.takeIf(String::isNotBlank),
                                s.album.takeIf { it.isNotBlank() && it != s.title }, s.sourceLabel).joinToString(" · ") }
                                ?: "把喜欢的声音，留给此刻的自己。",
                            color = c.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        if (song != null) {
                            Spacer(Modifier.width(7.dp))
                            PlatformIcon(song.platform, Modifier.size(15.dp))
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    if (song != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            NowPlayingBars(if (playing) c.accent else c.muted, height = 14.dp, barWidth = 2.5.dp, active = playing)
                            Spacer(Modifier.width(9.dp))
                            Text(if (playing) "正在播放" else "继续播放", color = if (playing) c.accent else c.muted, fontSize = 11.sp, letterSpacing = .4.sp)
                            if (favorite) {
                                Spacer(Modifier.weight(1f))
                            }
                            /* A saved song is a state, not a task: a filled heart says it
                               without another focus target. Toggling stays in the player
                               and the mini bar. */
                            FavoriteHeartBadge(
                                favorite = favorite,
                                itemKey = song.key,
                                color = c.accent,
                                size = 18.dp,
                            )
                        }
                    } else {
                        Text(if (hasSources) "探索音乐  →" else "连接音乐世界  →", color = c.accent, fontSize = 12.sp, letterSpacing = .4.sp)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(if (compact) 104.dp else 124.dp), contentAlignment = Alignment.Center) {
                    if (song != null) {
                        CoverArt(song, Modifier.fillMaxSize(.9f), 12.dp, sampleSize = 320)
                    } else {
                        AuraOrbit(Modifier.fillMaxSize())
                        AuraMark(Modifier.fillMaxSize(.8f))
                    }
                }
            }
        }
    }
    /* Home keeps a rail to the right of this card, so the card is never as wide as it looks in
       a design mock. When Home supplies compactOverride directly from pageBodyWidth, skip
       SubcomposeLayout completely on first mount. */
    val resolvedCompact = compactOverride ?: !currentPrismViewport().isExpandedWidth
    HeroSurface(compact = resolvedCompact, rootModifier = modifier)
}

@Composable fun AuraEmptyState(title: String, detail: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Row(modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        AuraMark(Modifier.size(58.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.foreground, fontSize = 17.sp)
            Spacer(Modifier.height(6.dp))
            Text(detail, color = c.muted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(20.dp))
        PrismAction(action, onAction)
    }
}

/**
 * The head of an artist/album/playlist page: the source's own image, the name, a short
 * introduction, and the actions that belong to the subject. Text sits on a dark scrim so a
 * bright photo never swallows it, and the actions stay inside the card instead of floating
 * in a separate toolbar row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrismDetailHero(
    title: String,
    eyebrow: String,
    meta: String,
    description: String,
    artwork: String,
    modifier: Modifier = Modifier,
    portrait: Boolean = false,
    collageArtworks: List<String> = emptyList(),
    customAvatar: (@Composable () -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onActionsFocusChanged: (Boolean) -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(20.dp)
    val effectiveArtworks = remember(artwork, collageArtworks, portrait) {
        when {
            isValidArtworkUrl(artwork) -> listOf(artwork.trim())
            !portrait -> collageArtworks.map(String::trim).filter(::isValidArtworkUrl)
            else -> emptyList()
        }
    }
    val primaryArt = effectiveArtworks.firstOrNull().orEmpty()
    val hasArt = primaryArt.isNotEmpty()
    val artSource = rememberCoverArtworkSource(primaryArt, sampleSize = null)
    val currentOnBack by rememberUpdatedState(onBack)
    val isTv = LocalDeviceProfile.current.isTv
    val showBack = onBack != null && !isTv
    val viewport = currentPrismViewport()
    val compact = !viewport.isTwoColumnSettingsCapable
    val ultraCompact = viewport.isTightBody
    Box(modifier.fillMaxWidth()) {
        val desktopHeight = when {
            showBack && description.isNotBlank() -> 276.dp
            description.isNotBlank() -> 258.dp
            else -> 248.dp
        }
        Box(
            Modifier.fillMaxWidth()
                .heightIn(min = if (ultraCompact) 186.dp else if (compact) 248.dp else desktopHeight)
                .clip(shape),
        ) {
            Box(Modifier.matchParentSize().clip(shape).background(Brush.linearGradient(listOf(c.panel, c.background))))
            if (hasArt) {
                AsyncImage(
                    model = coverRequest(artSource.url, sampleSize = null, placeholderCacheKey = artSource.placeholderCacheKey),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize().graphicsLayer { alpha = .55f },
                    onError = { artSource.fallbackOnError() },
                )
            }
            Box(Modifier.matchParentSize().clip(shape).background(
                Brush.horizontalGradient(listOf(c.background.copy(alpha = .94f), c.background.copy(alpha = .72f), c.background.copy(alpha = .18f))),
            ))
            Box(Modifier.matchParentSize().clip(shape).background(
                Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = .55f))),
            ))
            Box(Modifier.matchParentSize().border(1.dp,
                Brush.linearGradient(0f to c.accent.copy(alpha = .28f), .45f to Color.Transparent, 1f to Color.Transparent), shape))
            val bodyContent = @Composable { bodyMod: Modifier ->
                Column(bodyMod) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showBack) {
                            Box(
                                Modifier.heightIn(min = 32.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.panel.copy(alpha = .72f))
                                    .border(1.dp, c.foreground.copy(alpha = .14f), RoundedCornerShape(999.dp))
                                    .focusProperties { canFocus = false }
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        contentDescription = "返回"
                                        onClick(label = "返回") { currentOnBack?.invoke(); true }
                                    }
                                    .pointerTapWithPress { currentOnBack?.invoke() }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Glyph("back", Modifier.size(14.dp), c.foreground)
                                    Text("返回", color = c.foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        Text(eyebrow, color = c.accent, fontSize = 10.sp, letterSpacing = 2.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    val leadingCh = title.firstOrNull()
                    val opticalTitleOffset = if (leadingCh != null && leadingCh in "（【「『《") {
                        if (compact) (-11).dp else (-14).dp
                    } else 0.dp
                    Text(
                        title,
                        color = c.foreground,
                        fontSize = if (ultraCompact) 21.sp else if (compact) 28.sp else 34.sp,
                        lineHeight = if (ultraCompact) 27.sp else if (compact) 34.sp else 42.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = if (ultraCompact) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (opticalTitleOffset != 0.dp) Modifier.offset(x = opticalTitleOffset) else Modifier,
                    )
                    if (meta.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(meta, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (description.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(description, color = c.foreground.copy(alpha = .76f), fontSize = 12.sp, lineHeight = 18.sp,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    if (compact) {
                        Spacer(Modifier.height(16.dp))
                        FlowRow(
                            Modifier.fillMaxWidth().onFocusChanged { onActionsFocusChanged(it.hasFocus) },
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            content = actions,
                        )
                    } else {
                        Spacer(Modifier.height(14.dp))
                        Spacer(Modifier.weight(1f))
                        FlowRow(
                            Modifier.fillMaxWidth().onFocusChanged { onActionsFocusChanged(it.hasFocus) },
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            content = actions,
                        )
                    }
                }
            }
            if (compact) {
                Row(
                    Modifier.fillMaxWidth().padding(
                        horizontal = if (ultraCompact) 16.dp else 22.dp,
                        vertical = if (ultraCompact) 16.dp else 22.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    bodyContent(Modifier.weight(1f))
                }
            } else {
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = desktopHeight)
                        .height(IntrinsicSize.Min)
                        .padding(horizontal = 30.dp, vertical = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    bodyContent(Modifier.weight(1f).fillMaxHeight())
                    if (hasArt || customAvatar != null) {
                        Spacer(Modifier.width(24.dp))
                        val sleeveShape = if (portrait) CircleShape else RoundedCornerShape(14.dp)
                        Box(Modifier.size(150.dp).clip(sleeveShape)
                            .background(c.panel).border(1.dp, c.accent.copy(alpha = .25f), sleeveShape)) {
                            if (customAvatar != null) {
                                customAvatar()
                            } else if (effectiveArtworks.size >= 4 && !portrait) {
                                MusicCollageArtwork(
                                    title = title,
                                    artworkUrls = effectiveArtworks,
                                    modifier = Modifier.fillMaxSize(),
                                    sampleSize = null,
                                    tileSampleSize = 200,
                                )
                            } else {
                                AsyncImage(
                                    model = coverRequest(artSource.url, sampleSize = null, placeholderCacheKey = artSource.placeholderCacheKey),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                    onError = { artSource.fallbackOnError() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PrismPageHead(title: String, trailing: @Composable RowScope.() -> Unit = {}) {
    val c = LocalPrismColors.current
    val stackHeader = !currentPrismViewport().isExpandedWidth
    Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        if (stackHeader) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    title,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    content = trailing,
                )
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.Bottom) {
                Text(
                    title,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeSourceGuide(
    installed: Boolean,
    actionModifier: Modifier,
    helpModifier: Modifier,
    onAdd: () -> Unit,
    onHelp: () -> Unit,
    showOnboardingSteps: Boolean = !installed,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(18.dp)
    val viewport = currentPrismViewport()
    val deviceProfile = LocalDeviceProfile.current
    val inTouchMode = rememberInTouchMode()
    val compactGuide = !viewport.isTwoColumnSettingsCapable
    val showSleeve = viewport.isTwoColumnSettingsCapable
    val titleSp = when {
        viewport.isTightBody -> 20.sp
        compactGuide -> 23.sp
        else -> 28.sp
    }
    val titleLineSp = when {
        viewport.isTightBody -> 26.sp
        compactGuide -> 30.sp
        else -> 35.sp
    }
    Box(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.horizontalGradient(listOf(lerp(c.panel, c.glow, .06f), c.panel)), shape)
                    .border(1.dp, c.line, shape)
                    .padding(horizontal = if (compactGuide) 16.dp else 24.dp, vertical = if (compactGuide) 14.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Spacer(Modifier.size(5.dp).background(c.accent, CircleShape))
                        Text("欢迎来到 PrismAura", color = c.accent, fontSize = 12.sp, letterSpacing = .6.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        if (installed) "启用音源，继续听歌" else "先添加音源，开始听歌",
                        color = c.foreground,
                        fontSize = titleSp,
                        lineHeight = titleLineSp,
                        letterSpacing = (-.4).sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (installed) "已安装的音源均已停用，可在设置中重新启用。"
                        else "音源连接音乐服务。添加后，就能探索它提供的歌曲和歌单。",
                        color = c.muted,
                        fontSize = if (compactGuide) 13.sp else 14.sp,
                        lineHeight = if (compactGuide) 18.sp else 20.sp,
                    )
                    Spacer(Modifier.height(3.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrismAction(if (installed) "管理音源" else "添加音源", onAdd, actionModifier, primary = true)
                        PrismAction(if (installed) "查看使用指南" else "我还没有音源", onHelp, helpModifier)
                    }
                }
                if (showSleeve) {
                    Spacer(Modifier.width(16.dp))
                    GuideRecordSleeve()
                }
            }
            if (!installed && showOnboardingSteps) {
                val step2Title = when {
                    deviceProfile.isHandset -> "添加音源地址"
                    deviceProfile.isTv -> "添加到电视"
                    else -> "添加音源地址"
                }
                val step2Body = if (deviceProfile.isHandset) "进入设置 → 音源，直接粘贴插件或订阅地址。" else "进入设置 → 音源。长地址可以用手机扫码代填。"
                val step3Body = if (inTouchMode) "打开搜索，输入歌名或歌手，点选歌曲即可播放。" else "打开搜索，输入歌名或歌手，选中歌曲按确定播放。"
                Text("三步开始听歌", color = c.foreground, fontSize = if (compactGuide) 16.sp else 18.sp, fontWeight = FontWeight.Medium)
                if (compactGuide) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GuideStepCard("01", "找到可信的音源", "到可信的 MusicFree 插件作者主页，复制插件或订阅地址。", Modifier.fillMaxWidth())
                        GuideStepCard("02", step2Title, step2Body, Modifier.fillMaxWidth())
                        GuideStepCard("03", "开始探索音乐", step3Body, Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GuideStepCard("01", "找到可信的音源", "到可信的 MusicFree 插件作者主页，复制插件或订阅地址。", Modifier.weight(1f).fillMaxHeight())
                        GuideStepCard("02", step2Title, step2Body, Modifier.weight(1f).fillMaxHeight())
                        GuideStepCard("03", "开始探索音乐", step3Body, Modifier.weight(1f).fillMaxHeight())
                    }
                }
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                Column(Modifier.padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("音源是什么？", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("音源是帮 PrismAura 从音乐服务里找歌、播放歌曲的插件。添加时请用插件作者提供的地址。",
                        color = c.foreground, fontSize = if (compactGuide) 13.sp else 14.sp, lineHeight = 20.sp)
                }
            }
        }
    }
}

@Composable
private fun GuideStepCard(number: String, title: String, detail: String, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Row(modifier.background(c.lift, RoundedCornerShape(12.dp)).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(26.dp).background(lerp(c.panel, c.glow, .16f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center) {
            Text(number, color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = c.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun GuideRecordSleeve() {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(14.dp)
    Box(Modifier.size(158.dp, 134.dp).clip(shape).background(c.panel)
        .border(1.dp, lerp(c.line, c.glow, .18f), shape)) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = size.height / 190f
            val disc = center.copy(y = center.y - 10 * unit)
            drawRect(Brush.radialGradient(listOf(lerp(c.panel, c.glow, .24f), c.panel), disc, 132 * unit))
            for (r in listOf(70f, 87.5f)) {
                drawCircle(c.glow.copy(alpha = if (r == 70f) .33f else .2f), r * unit, center, style = Stroke(unit))
            }
            drawCircle(Brush.radialGradient(listOf(c.glow.copy(alpha = .45f), Color.Transparent), disc, 65 * unit), 65 * unit, disc)
            drawCircle(lerp(c.panel, c.line, .28f), 41.5f * unit, disc)
            for (r in 5..40 step 5) drawCircle(c.muted.copy(alpha = .22f), r * unit, disc, style = Stroke(unit))
            drawCircle(c.glow, 41.5f * unit, disc, style = Stroke(unit))
            drawCircle(Brush.radialGradient(listOf(c.accent, Color.Transparent), disc, 20 * unit), 20 * unit, disc)
            drawCircle(c.accent, 10 * unit, disc)
        }
        Text("YOUR MUSIC, YOUR WAY", Modifier.align(Alignment.Center).offset(y = 39.dp),
            color = c.accent, fontSize = 8.sp, letterSpacing = 1.sp)
    }
}
