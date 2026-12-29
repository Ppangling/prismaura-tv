package tv.prism.ui.playback

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricProbe
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.audioQualityLabel
import tv.prism.ui.widgets.ChoicePopup

internal enum class PlayerVisualMode { Standard, Immersion, Gallery, IdleGallery }

@Composable
internal fun PrismPlayerOverlays(
    song: Song?,
    sourceSong: Song?,
    artistName: String?,
    albumName: String?,
    stream: String,
    playingTier: String,
    lyrics: List<LyricLine>,
    lyricStatus: LyricStatus,
    streamTitle: String,
    showLyricPane: Boolean,
    lyricReader: LazyListState?,
    lyricManualScrollTick: Int,
    transportClock: State<Long>,
    lyricPosition: State<Long>,
    duration: Long,
    active: Int,
    immersionSizes: LyricSizes,
    subLyrics: Boolean,
    playing: Boolean,
    phase: PlaybackPhase,
    fullVisual: Boolean,
    immersive: Boolean,
    gallery: Boolean,
    l2Level: Int,
    l2Bar: Boolean,
    motion: Boolean,
    l2Focus: FocusRequester,
    dotsFocus: FocusRequester,
    supportsSeek: Boolean,
    externalSeekVersion: Int,
    seekRevision: Int,
    fullVisualTouchOverride: Boolean?,
    seekHint: String,
    fullVisualTransportMessage: String,
    skipNotice: Triple<Int, String, String>?,
    oledPixelShift: Boolean,
    visible: Boolean,
    showQuietBack: Boolean,
    lyricOffsetMs: Long,
    galleryStyle: String,
    viewsMenuVisible: Boolean,
    qualityPickerVisible: Boolean,
    qualityOptions: List<String>,
    menuOpen: Boolean,
    menuRow: String?,
    ladder: List<String>,
    tiers: List<String>,
    qualityEnabled: Boolean,
    qualitySwitching: String,
    qualityNotice: String,
    playMode: PlaybackMode,
    radioActive: Boolean,
    radioLoading: Boolean,
    hideHeading: Boolean,
    lyricFontLevel: String,
    lyricSource: String,
    lyricSourceLabel: String,
    lyricActiveSource: String,
    lyricSearch: tv.prism.LyricSearch?,
    lyricPluginSearch: Boolean,
    lyricLrclib: Boolean,
    lyricKugou: Boolean,
    lyricNetease: Boolean,
    lyricProbes: Map<String, LyricProbe>,
    timedLyrics: Boolean,
    hasMv: Boolean,
    favorite: Boolean,
    onFullVisualSettledChange: (Boolean) -> Unit,
    onCommitSeek: (Long) -> Unit,
    onCommitLyricSeek: (Long) -> Unit,
    onScrubPreview: (Long?) -> Unit,
    onScrubDragging: (Boolean) -> Unit,
    onPlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onFullVisualPrevious: () -> Unit,
    onFullVisualNext: () -> Unit,
    onFullVisualInteraction: () -> Unit,
    onExitFullVisual: () -> Unit,
    onSeekUnavailable: () -> Unit,
    onBrowseActivity: () -> Unit,
    onDismissViewsMenu: () -> Unit,
    onOpenImmersion: () -> Unit,
    onOpenGallery: () -> Unit,
    onScreenOff: () -> Unit,
    onDismissQualityPicker: () -> Unit,
    onSelectQuality: (String) -> Unit,
    onCloseMenu: ((() -> Unit)?) -> Unit,
    onAddToPlaylist: ((Song, FocusRequester) -> Unit)?,
    onSongMenu: (Song, FocusRequester) -> Unit,
    onRemoveFromQueue: (() -> Unit)?,
    onArtist: (() -> Unit)?,
    onAlbum: (() -> Unit)?,
    onOtherSources: (() -> Unit)?,
    onMv: () -> Unit,
    onHideHeading: (Boolean) -> Unit,
    onLyricFontLevel: (String) -> Unit,
    onSubLyrics: (Boolean) -> Unit,
    onLyricCalibration: (Long) -> Unit,
    onProbeLyrics: () -> Unit,
    onLyricSource: (String?) -> Unit,
    onShuffle: () -> Unit,
    onModeStep: (Int) -> Unit,
    onRadioToggle: () -> Unit,
    onFavorite: () -> Unit,
) {
    val roomDim = remember { Animatable(0f) }
    LaunchedEffect(fullVisual, motion) {
        if (!fullVisual) onFullVisualSettledChange(false)
        val target = if (fullVisual) .62f else 0f
        if (motion) roomDim.animateTo(target, tween(620, easing = FastOutSlowInEasing)) else roomDim.snapTo(target)
        if (fullVisual) onFullVisualSettledChange(true)
    }
    Box(Modifier.fillMaxSize().zIndex(3f).graphicsLayer { alpha = roomDim.value }.background(Color.Black))

    AnimatedVisibility(
        visible = immersive,
        modifier = Modifier.zIndex(3f),
        enter = fadeIn(tween(if (motion) 200 else 0, easing = LinearEasing)) +
            scaleIn(tween(if (motion) 620 else 0, easing = FastOutSlowInEasing), initialScale = .968f),
        exit = fadeOut(tween(if (motion) 260 else 0)) +
            scaleOut(tween(if (motion) 300 else 0, easing = FastOutSlowInEasing), targetScale = 1.025f),
    ) {
        Immersion(
            streamTitle = streamTitle,
            song = song, lyrics = lyrics, lyricStatus = lyricStatus, showLyricPane = showLyricPane,
            plainReader = lyricReader,
            externalScrollTick = lyricManualScrollTick,
            clock = transportClock, lyricClock = lyricPosition, duration = duration,
            active = active, sizes = immersionSizes, subLyrics = subLyrics, playing = playing, phase = phase,
            level = l2Level, barVisible = l2Bar, motion = motion, focus = l2Focus,
            canSeek = supportsSeek, onSeek = onCommitSeek, onSeekLine = onCommitLyricSeek,
            onScrubPreview = onScrubPreview,
            onScrubDragging = onScrubDragging,
            externalSeekVersion = externalSeekVersion + seekRevision,
            onPlay = onPlay, onPrevious = onFullVisualPrevious, onNext = onFullVisualNext,
            touchUi = fullVisualTouchOverride,
            onInteraction = onFullVisualInteraction, seekHint = seekHint,
            message = fullVisualTransportMessage,
            skipHud = skipNotice?.let { it.second to it.third },
            oledPixelShift = oledPixelShift && visible,
            onExit = onExitFullVisual,
            showQuietBack = showQuietBack,
            lyricOffsetMs = lyricOffsetMs,
            onSeekUnavailable = onSeekUnavailable,
            onBrowseActivity = onBrowseActivity,
        )
    }

    AnimatedVisibility(
        visible = gallery,
        modifier = Modifier.zIndex(3f),
        enter = fadeIn(tween(if (motion) 260 else 0, easing = LinearEasing)) +
            scaleIn(tween(if (motion) 620 else 0, easing = FastOutSlowInEasing), initialScale = .976f),
        exit = fadeOut(tween(if (motion) 240 else 0)) +
            scaleOut(tween(if (motion) 280 else 0, easing = FastOutSlowInEasing), targetScale = 1.018f),
    ) {
        AmbientGallery(
            streamTitle = streamTitle,
            song = song, lyrics = lyrics, lyricStatus = lyricStatus, active = active,
            clock = transportClock, duration = duration,
            playing = playing, phase = phase,
            level = l2Level, barVisible = l2Bar, motion = motion, focus = l2Focus,
            canSeek = supportsSeek, onSeek = onCommitSeek,
            onScrubPreview = onScrubPreview,
            onScrubDragging = onScrubDragging,
            onPlay = onPlay, onPrevious = onFullVisualPrevious, onNext = onFullVisualNext,
            touchUi = fullVisualTouchOverride,
            onInteraction = onFullVisualInteraction, seekHint = seekHint,
            message = fullVisualTransportMessage,
            skipHud = skipNotice?.let { it.second to it.third },
            oledPixelShift = oledPixelShift && visible,
            galleryStyle = galleryStyle,
            onExit = onExitFullVisual,
            showQuietBack = showQuietBack,
        )
    }

    if (viewsMenuVisible) {
        PlayerViewsMenu(
            galleryStyle = galleryStyle,
            onDismiss = onDismissViewsMenu,
            onOpenImmersion = onOpenImmersion,
            onOpenGallery = onOpenGallery,
            onScreenOff = onScreenOff,
        )
    }

    if (qualityPickerVisible) {
        ChoicePopup(
            options = qualityOptions,
            selectedIndex = qualityOptions.indexOfFirst { it == playingTier },
            label = { audioQualityLabel(it) },
            onDismiss = onDismissQualityPicker,
            onSelect = { tier ->
                onDismissQualityPicker()
                onSelectQuality(tier)
            },
            icon = {},
            title = "音源档位",
        )
    }

    if (menuOpen) {
        Box(Modifier.fillMaxSize().zIndex(5f)) {
            PlayerMenu(
                song = song,
                artistName = artistName, albumName = albumName,
                sourceLabel = sourceSong?.sourceLabel.orEmpty(), stream = stream, playingTier = playingTier,
                platform = sourceSong?.platform,
                ladder = ladder, tiers = tiers,
                qualityEnabled = qualityEnabled, qualitySwitching = qualitySwitching, qualityNotice = qualityNotice,
                playMode = playMode, radioActive = radioActive, radioLoading = radioLoading,
                canArtist = artistName != null && onArtist != null, canAlbum = albumName != null && onAlbum != null,
                hideHeading = hideHeading, onHideHeading = onHideHeading,
                fontLevel = lyricFontLevel, subLyrics = subLyrics, offsetMs = lyricOffsetMs,
                lyricSource = lyricSource, lyricSourceLabel = lyricSourceLabel,
                lyricActiveSource = lyricActiveSource,
                lyricSearch = lyricSearch, lyricPluginSearch = lyricPluginSearch,
                lrclibEnabled = lyricLrclib, kugouEnabled = lyricKugou, neteaseEnabled = lyricNetease,
                lyricStatus = lyricStatus, probes = lyricProbes, onProbe = onProbeLyrics,
                onLyricSource = onLyricSource,
                canCalibrate = timedLyrics,
                startRowId = menuRow,
                onClose = onCloseMenu,
                onQuality = onSelectQuality,
                onAddToPlaylist = song?.let { currentSong ->
                    { (onAddToPlaylist ?: onSongMenu)(currentSong, dotsFocus) }
                },
                onRemoveFromQueue = onRemoveFromQueue,
                onArtist = { onArtist?.invoke() }, onAlbum = { onAlbum?.invoke() },
                onOtherSources = onOtherSources,
                onMv = if (hasMv) onMv else null,
                onFontLevel = onLyricFontLevel, onSubLyrics = onSubLyrics, onCalibration = onLyricCalibration,
                onMode = onShuffle, onModeStep = onModeStep, onRadio = onRadioToggle,
                playing = playing,
                favorite = favorite,
                onTogglePlay = onPlay,
                onPrevious = onPrevious,
                onNext = onNext,
                onToggleFavorite = onFavorite,
            )
        }
    }
}
