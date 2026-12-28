package tv.prism.ui.playback

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import tv.prism.library.Song
import tv.prism.playback.PlaybackMode
import tv.prism.playback.audioQualityLabel
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.ui.home.splitHeroTitleVersionTag
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.SongVinylDisc
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.favoriteHeartBurst
import tv.prism.ui.widgets.favoriteHeartScale
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberFavoriteHeartMotion
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

internal enum class CarQuickSubPage {
    Quick,
    Quality,
    More,
}

/**
 * Room 06.5 short-landscape / car split-screen (`540×300dp`, `960×300dp`) player quick menu:
 * - Left pane: current song artwork (or unified [SongVinylDisc]), primary-first title + downgraded
 *   version tag + artist, and centered 44–52dp transport controls.
 * - Right pane: 2×2 high-frequency action tiles (Favorite, Add to Playlist, Quality, Play Mode)
 *   + in-place "更多操作" / "音源档位" sub-views with strict single-layer Back navigation and focus return.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CarPlayerQuickMenu(
    song: Song?,
    artistName: String?,
    playing: Boolean,
    favorite: Boolean,
    playMode: PlaybackMode,
    qualityLabel: String,
    usableTiers: List<String>,
    currentTier: String,
    qualityEnabled: Boolean,
    qualitySwitching: String,
    qualityNotice: String,
    moreEntries: List<MenuEntry>,
    onTogglePlay: (() -> Unit)?,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onToggleFavorite: (() -> Unit)?,
    onAddToPlaylist: (() -> Unit)?,
    onSelectQuality: (String) -> Unit,
    onCycleMode: () -> Unit,
    onActivateMoreEntry: (MenuEntry) -> Unit,
    onDismiss: () -> Unit,
    subPage: CarQuickSubPage = CarQuickSubPage.Quick,
    onSubPageChange: (CarQuickSubPage) -> Unit = {},
    returnTarget: String = "fav",
    onReturnTargetChange: (String) -> Unit = {},
) {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()

    val favFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }
    val qualityFocus = remember { FocusRequester() }
    val modeFocus = remember { FocusRequester() }
    val moreFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val subBackFocus = remember { FocusRequester() }
    val subFirstFocus = remember { FocusRequester() }
    val prevFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }

    LaunchedEffect(subPage, inTouchMode) {
        if (inTouchMode) return@LaunchedEffect
        withFrameNanos { }
        val target = when (subPage) {
            CarQuickSubPage.Quick -> when (returnTarget) {
                "quality" -> qualityFocus
                "more" -> moreFocus
                else -> favFocus
            }
            CarQuickSubPage.Quality, CarQuickSubPage.More -> subFirstFocus
        }
        if (!runCatching { target.requestFocus() }.getOrDefault(false)) {
            runCatching { (if (subPage == CarQuickSubPage.Quick) closeFocus else subBackFocus).requestFocus() }
        }
    }

    fun navigateBack() {
        if (subPage != CarQuickSubPage.Quick) {
            onSubPageChange(CarQuickSubPage.Quick)
        } else {
            onDismiss()
        }
    }

    var menuKeyDown by remember { mutableIntStateOf(-1) }
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Back || event.key == Key.Escape) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                        navigateBack()
                    }
                    true
                } else if (event.key == Key.Menu) {
                    val code = event.nativeKeyEvent.keyCode
                    if (event.type == KeyEventType.KeyDown) {
                        if (event.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                    } else if (event.type == KeyEventType.KeyUp) {
                        val held = menuKeyDown == code
                        menuKeyDown = -1
                        if (held && !event.nativeKeyEvent.isCanceled) onDismiss()
                    }
                    true
                } else false
            },
    ) {
        // Left column: artwork / unified vinyl + title/version + transport controls
        CarQuickLeftTransportPane(
            song = song,
            artistName = artistName,
            playing = playing,
            prevFocus = prevFocus,
            playFocus = playFocus,
            nextFocus = nextFocus,
            rightTarget = if (subPage == CarQuickSubPage.Quick) favFocus else subFirstFocus,
            onPrevious = onPrevious,
            onTogglePlay = onTogglePlay,
            onNext = onNext,
            modifier = Modifier
                .weight(0.40f)
                .fillMaxHeight(),
        )

        Box(
            Modifier
                .fillMaxHeight()
                .width(1.dp)
                .background(c.line),
        )

        // Right column: Quick 2x2 grid or in-place sub-pane
        Column(
            modifier = Modifier
                .weight(0.60f)
                .fillMaxHeight()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .focusGroup(),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (subPage != CarQuickSubPage.Quick) {
                    PrismInteractiveSurface(
                        onClick = { onSubPageChange(CarQuickSubPage.Quick) },
                        modifier = Modifier
                            .focusRequester(subBackFocus)
                            .focusProperties {
                                right = closeFocus
                                down = subFirstFocus
                                if (onNext != null) left = nextFocus else if (onTogglePlay != null) left = playFocus
                            },
                        shape = RoundedCornerShape(8.dp),
                        focusScale = 1f,
                        focusRing = c.focus,
                        role = Role.Button,
                        contentDescription = "返回歌曲操作",
                        backgroundColor = Color.Transparent,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    ) { focused ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Glyph("back", Modifier.size(16.dp), if (focused) c.focus else c.foreground)
                            Text(
                                text = if (subPage == CarQuickSubPage.Quality) "音源档位" else "更多操作",
                                color = c.foreground,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                } else {
                    Text(
                        text = if (qualityNotice.isNotBlank()) qualityNotice else "歌曲操作",
                        color = if (qualityNotice.isNotBlank()) c.accent else c.foreground,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                PrismInteractiveSurface(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(40.dp)
                        .focusRequester(closeFocus)
                        .focusProperties {
                            if (subPage != CarQuickSubPage.Quick) left = subBackFocus
                            down = if (subPage == CarQuickSubPage.Quick) addFocus else subFirstFocus
                        },
                    shape = CircleShape,
                    focusScale = 1f,
                    focusRing = c.focus,
                    role = Role.Button,
                    contentDescription = "关闭菜单",
                    backgroundColor = Color.Transparent,
                ) { focused ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("close", Modifier.size(18.dp), if (focused) c.focus else c.muted)
                    }
                }
            }

            when (subPage) {
                CarQuickSubPage.Quick -> {
                    val leftExit = when {
                        onNext != null -> nextFocus
                        onTogglePlay != null -> playFocus
                        else -> FocusRequester.Cancel
                    }
                    val canPickQuality = qualityEnabled && qualitySwitching.isBlank() && usableTiers.size > 1
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CarQuickActionTile(
                                icon = if (favorite) "heartFilled" else "heart",
                                label = if (favorite) "已收藏" else "收藏",
                                active = favorite,
                                enabled = onToggleFavorite != null,
                                onClick = { onToggleFavorite?.invoke() },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .focusRequester(favFocus)
                                    .focusProperties {
                                        left = leftExit
                                        right = addFocus
                                        down = qualityFocus
                                        up = closeFocus
                                    },
                            )
                            CarQuickActionTile(
                                icon = "queueAdd",
                                label = "添加到歌单",
                                active = false,
                                enabled = song != null && onAddToPlaylist != null,
                                onClick = { onAddToPlaylist?.invoke() },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .focusRequester(addFocus)
                                    .focusProperties {
                                        left = favFocus
                                        down = modeFocus
                                        up = closeFocus
                                    },
                            )
                        }
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CarQuickActionTile(
                                icon = "fader",
                                label = if (qualitySwitching.isNotBlank()) "音质 · 切换中…" else "音质 · $qualityLabel",
                                active = false,
                                enabled = canPickQuality,
                                onClick = {
                                    onReturnTargetChange("quality")
                                    onSubPageChange(CarQuickSubPage.Quality)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .focusRequester(qualityFocus)
                                    .focusProperties {
                                        left = leftExit
                                        right = modeFocus
                                        up = favFocus
                                        down = moreFocus
                                    },
                            )
                            CarQuickActionTile(
                                icon = playbackModeIcon(playMode),
                                label = playMode.label,
                                active = false,
                                enabled = true,
                                onClick = onCycleMode,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .focusRequester(modeFocus)
                                    .focusProperties {
                                        left = qualityFocus
                                        up = addFocus
                                        down = moreFocus
                                    },
                            )
                        }
                    }

                    // Bottom "更多操作 ›" trigger
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PrismInteractiveSurface(
                            onClick = {
                                onReturnTargetChange("more")
                                onSubPageChange(CarQuickSubPage.More)
                            },
                            modifier = Modifier
                                .heightIn(min = 42.dp)
                                .focusRequester(moreFocus)
                                .focusProperties {
                                    up = qualityFocus
                                    left = leftExit
                                },
                            shape = RoundedCornerShape(10.dp),
                            focusScale = 1f,
                            focusRing = c.focus,
                            role = Role.Button,
                            contentDescription = "更多操作",
                            backgroundColor = Color.Transparent,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) { focused ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "更多操作",
                                    color = if (focused) c.focus else c.foreground.copy(alpha = 0.86f),
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Glyph("chevR", Modifier.size(15.dp), if (focused) c.focus else c.muted)
                            }
                        }
                    }
                }

                CarQuickSubPage.Quality -> {
                    val scroll = rememberScrollState()
                    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides edgeReveal,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .viewportScrollFade(scroll)
                                .verticalScroll(scroll)
                                .padding(bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            usableTiers.forEachIndexed { idx, tierKey ->
                                val selected = tierKey == currentTier
                                CarQuickSubRow(
                                    icon = "fader",
                                    label = audioQualityLabel(tierKey),
                                    trailing = if (selected) "当前" else "",
                                    selected = selected,
                                    destructive = false,
                                    onClick = {
                                        if (!selected) onSelectQuality(tierKey)
                                        onSubPageChange(CarQuickSubPage.Quick)
                                    },
                                    modifier = Modifier
                                        .then(if (idx == 0) Modifier.focusRequester(subFirstFocus) else Modifier)
                                        .focusProperties {
                                            if (idx == 0) up = subBackFocus
                                        },
                                )
                            }
                        }
                    }
                }

                CarQuickSubPage.More -> {
                    val scroll = rememberScrollState()
                    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides edgeReveal,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .viewportScrollFade(scroll)
                                .verticalScroll(scroll)
                                .padding(bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            moreEntries.forEachIndexed { idx, entry ->
                                if (entry.destructive && (idx == 0 || !moreEntries[idx - 1].destructive)) {
                                    if (idx > 0) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(top = 4.dp)
                                                .height(1.dp)
                                                .background(c.line),
                                        )
                                    }
                                    PlaybackDrawerSectionCaption("管理", topPadding = 4.dp)
                                }
                                val trailing = when {
                                    entry.kind == RowKind.Toggle -> if (entry.on) "已开启" else "已关闭"
                                    entry.value.isNotBlank() -> entry.value
                                    else -> ""
                                }
                                CarQuickSubRow(
                                    icon = entry.icon.ifBlank { "more" },
                                    label = entry.label,
                                    trailing = trailing,
                                    selected = entry.active || entry.on,
                                    destructive = entry.destructive,
                                    enabled = !entry.dim,
                                    showChevron = entry.kind == RowKind.Open && !entry.destructive,
                                    onClick = { onActivateMoreEntry(entry) },
                                    modifier = Modifier
                                        .then(if (idx == 0) Modifier.focusRequester(subFirstFocus) else Modifier)
                                        .focusProperties {
                                            if (idx == 0) up = subBackFocus
                                        },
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
private fun CarQuickLeftTransportPane(
    song: Song?,
    artistName: String?,
    playing: Boolean,
    prevFocus: FocusRequester,
    playFocus: FocusRequester,
    nextFocus: FocusRequester,
    rightTarget: FocusRequester,
    onPrevious: (() -> Unit)?,
    onTogglePlay: (() -> Unit)?,
    onNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val lite = tier == AuraVisualTier.Lite
    val isMono = c.isMonoPalette()
    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }
    val trimmedPrimary = effectivePlaybackArtwork(song).trim()
    val trimmedFallback = fallbackPlaybackArtwork(song).trim()
    val hasPrimary = isValidArtworkUrl(trimmedPrimary)
    val hasFallback = isValidArtworkUrl(trimmedFallback) && trimmedFallback != trimmedPrimary
    var primaryFailed by remember(trimmedPrimary) { mutableStateOf(false) }
    val useFallback = (!hasPrimary || primaryFailed) && hasFallback
    val activeArtwork = when {
        useFallback -> trimmedFallback
        hasPrimary -> trimmedPrimary
        else -> ""
    }
    val hasArtworkUrl = activeArtwork.isNotEmpty()
    val source = rememberCoverArtworkSource(activeArtwork, sampleSize = if (lite) 320 else 512)
    var loadFailed by remember(activeArtwork) { mutableStateOf(false) }
    val showPhoto = hasArtworkUrl && !loadFailed

    val rawTitle = song?.title?.trim().takeIf { !it.isNullOrBlank() } ?: (artistName ?: "未知歌曲")
    val isLiveStream = song?.hasLiveDuration == true
    val (mainTitle, rawVersionTag, versionNote) = remember(rawTitle, isLiveStream) {
        splitHeroTitleVersionTag(rawTitle, isLiveStream)
    }
    val versionTag = remember(rawVersionTag, versionNote) {
        listOfNotNull(rawVersionTag, versionNote).joinToString(" · ").ifBlank { null }
    }
    val displayArtist = artistName?.takeIf { it.isNotBlank() } ?: song?.artist?.takeIf { it.isNotBlank() } ?: "未知歌手"

    BoxWithConstraints(modifier.background(c.background)) {
        val shortPane = maxHeight <= 310.dp
        val sideBtnSize = if (shortPane) 40.dp else 44.dp
        val playBtnSize = if (shortPane) 48.dp else 52.dp
        val transportGap = if (shortPane) 10.dp else 12.dp
        val infoAndTransport = @Composable { blockMod: Modifier ->
            Column(
                modifier = blockMod,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (shortPane) 2.dp else 3.dp),
            ) {
                Text(
                    text = mainTitle,
                    color = c.foreground,
                    fontFamily = PrismDisplayFont,
                    fontSize = if (shortPane) 16.5.sp else 18.sp,
                    lineHeight = if (shortPane) 20.sp else 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().focusedMarquee(true),
                )
                if (!versionTag.isNullOrBlank()) {
                    Text(
                        text = versionTag,
                        color = c.muted,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = if (shortPane) 11.sp else 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    text = displayArtist,
                    color = c.muted.copy(alpha = 0.88f),
                    fontFamily = FontFamily.SansSerif,
                    fontSize = if (shortPane) 12.sp else 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(if (shortPane) 4.dp else 6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(transportGap),
                ) {
                    if (onPrevious != null) {
                        CarQuickTransportButton(
                            icon = "prev",
                            description = "上一首",
                            filled = false,
                            size = sideBtnSize,
                            onClick = onPrevious,
                            modifier = Modifier
                                .focusRequester(prevFocus)
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    right = if (onTogglePlay != null) playFocus else rightTarget
                                },
                        )
                    }
                    if (onTogglePlay != null) {
                        CarQuickTransportButton(
                            icon = if (playing) "pause" else "play",
                            description = if (playing) "暂停" else "播放",
                            filled = true,
                            size = playBtnSize,
                            onClick = onTogglePlay,
                            modifier = Modifier
                                .focusRequester(playFocus)
                                .focusProperties {
                                    if (onPrevious != null) left = prevFocus
                                    right = if (onNext != null) nextFocus else rightTarget
                                },
                        )
                    }
                    if (onNext != null) {
                        CarQuickTransportButton(
                            icon = "next",
                            description = "下一首",
                            filled = false,
                            size = sideBtnSize,
                            onClick = onNext,
                            modifier = Modifier
                                .focusRequester(nextFocus)
                                .focusProperties {
                                    if (onTogglePlay != null) left = playFocus
                                    right = rightTarget
                                },
                        )
                    }
                }
            }
        }

        if (showPhoto) {
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = if (lite) 320 else 512,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = "${mainTitle}封面",
                contentScale = ContentScale.Crop,
                alignment = BiasAlignment(0f, -0.22f),
                colorFilter = monoFilter,
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.64f)
                    .align(Alignment.TopCenter),
                onSuccess = {
                    if (!useFallback) primaryFailed = false
                    loadFailed = false
                },
                onError = {
                    if (!source.fallbackOnError()) {
                        if (!useFallback && hasFallback) {
                            primaryFailed = true
                            loadFailed = false
                        } else {
                            loadFailed = true
                        }
                    }
                },
            )
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val fade = Brush.verticalGradient(
                            0.00f to Color.Transparent,
                            0.36f to bg.copy(alpha = if (c.isLight) 0.40f else 0.25f),
                            0.54f to bg.copy(alpha = if (c.isLight) 0.94f else 0.90f),
                            0.64f to bg,
                            1.00f to bg,
                        )
                        onDrawBehind { drawRect(fade) }
                    },
            )
            infoAndTransport(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = if (shortPane) 8.dp else 12.dp),
            )
        } else {
            val maxDisc = if (shortPane) 92.dp else 116.dp
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = if (shortPane) 8.dp else 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (shortPane) 6.dp else 10.dp),
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = if (shortPane) 2.dp else 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SongVinylDisc(
                        songKey = song?.key,
                        title = mainTitle,
                        modifier = Modifier
                            .sizeIn(maxWidth = maxDisc, maxHeight = maxDisc)
                            .aspectRatio(1f, matchHeightConstraintsFirst = true),
                    )
                }
                infoAndTransport(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CarQuickTransportButton(
    icon: String,
    description: String,
    filled: Boolean,
    size: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val bg = when {
        filled && c.isLight -> c.foreground
        filled -> Color(0xFFF6E3C6)
        else -> Color.Transparent
    }
    val tint = when {
        filled && c.isLight -> c.background
        filled -> Color(0xFF1A1614)
        else -> c.foreground
    }
    Box(
        modifier = modifier
            .size(size)
            .auraFocus(CircleShape, scale = 1.03f, ring = c.focus)
            .clip(CircleShape)
            .background(bg)
            .semantics { contentDescription = description }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(if (filled) 20.dp else 18.dp), tint)
    }
}

@Composable
private fun CarQuickActionTile(
    icon: String,
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(12.dp)
    val heartMotion = rememberFavoriteHeartMotion(icon = icon)
    PrismInteractiveSurface(
        onClick = {
            heartMotion?.onUserToggle()
            onClick()
        },
        modifier = modifier.heightIn(min = 60.dp),
        shape = shape,
        enabled = enabled,
        focusScale = 1.015f,
        focusRing = c.focus,
        role = Role.Button,
        contentDescription = label,
        backgroundColor = if (active) {
            c.accent.copy(alpha = if (c.isLight) 0.14f else 0.16f)
        } else {
            c.panel.copy(alpha = if (c.isLight) 0.84f else 0.78f)
        },
        borderColor = if (active) c.accent.copy(alpha = 0.45f) else c.line,
        borderWidth = 0.75.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
    ) { focused ->
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .favoriteHeartBurst(heartMotion, accentColor = c.accent, radiusScale = 1.15f),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    kind = icon,
                    modifier = Modifier
                        .size(20.dp)
                        .favoriteHeartScale(heartMotion),
                    color = when {
                        !enabled -> c.muted.copy(alpha = 0.45f)
                        active -> c.accent
                        focused -> c.focus
                        else -> c.foreground
                    },
                )
            }
            Text(
                text = label,
                color = when {
                    !enabled -> c.muted.copy(alpha = 0.48f)
                    active -> c.accent
                    else -> c.foreground
                },
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.focusedMarquee(focused),
            )
        }
    }
}

@Composable
private fun CarQuickSubRow(
    icon: String,
    label: String,
    trailing: String,
    selected: Boolean,
    destructive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showChevron: Boolean = false,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(10.dp)
    val labelTint = when {
        destructive -> c.danger
        selected -> c.accent
        else -> c.foreground
    }
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp),
        shape = shape,
        enabled = enabled,
        destructive = destructive,
        focusScale = 1f,
        focusRing = if (destructive) c.danger else c.focus,
        revealOnFocus = true,
        role = Role.Button,
        contentDescription = label,
        backgroundColor = if (selected) {
            c.accent.copy(alpha = if (c.isLight) 0.10f else 0.12f)
        } else {
            Color.Transparent
        },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
    ) { focused ->
        val effectiveTint = if (focused && !destructive && !selected) c.focus else labelTint
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Glyph(icon, Modifier.size(17.dp), effectiveTint)
            Text(
                text = label,
                color = effectiveTint,
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailing.isNotBlank()) {
                Text(
                    text = trailing,
                    color = if (selected) c.accent else c.muted,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                )
            }
            if (showChevron) {
                Glyph("chevR", Modifier.size(15.dp), c.muted)
            }
        }
    }
}
