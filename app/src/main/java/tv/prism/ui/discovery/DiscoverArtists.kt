package tv.prism.ui.discovery

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.MusicPlatform
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

internal sealed interface DiscoverArtistEntry {
    val focusKey: String
    val title: String
    val artwork: String
    val sourceLabel: String
    val pluginId: String

    data class Saved(val subject: SavedSubject) : DiscoverArtistEntry {
        override val focusKey: String = "discover-artist:${subject.key}"
        override val title: String get() = subject.title
        override val artwork: String get() = subject.artwork
        override val sourceLabel: String get() = subject.sourceName.trim()
        override val pluginId: String get() = subject.pluginId
    }

    data class Seed(val song: Song) : DiscoverArtistEntry {
        override val focusKey: String = "seed:${song.key}"
        override val title: String get() = song.artist
        override val artwork: String get() = song.data.optString("artistArtwork").ifBlank { song.artwork }
        override val sourceLabel: String get() = song.sourceLabel.trim()
        override val pluginId: String get() = song.pluginId
    }
}

internal data class MergedDiscoverArtists(
    val entries: List<DiscoverArtistEntry>,
    val savedCount: Int,
    val seedCount: Int,
) {
    val isEmpty: Boolean get() = entries.isEmpty()
    val isNotEmpty: Boolean get() = entries.isNotEmpty()
    val sectionTitle: String
        get() = when {
            savedCount > 0 && seedCount > 0 -> "常听与收藏歌手"
            savedCount > 0 -> "收藏歌手"
            else -> "最近听过的歌手"
        }
}

private data class ArtistIdentitySignature(
    val pluginId: String,
    val subPlatform: String,
    val explicitId: String,
    val normalizedName: String,
)

private val WHITESPACE_RE = Regex("\\s+")

private fun normalizeArtistName(raw: String): String =
    Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .trim()
        .replace(WHITESPACE_RE, " ")
        .lowercase(Locale.ROOT)

private fun explicitSubPlatform(data: JSONObject): String {
    val rawSource = data.optString("source").trim()
    val rawPlatform = data.optString("platform").trim()
    val rawNested = data.optJSONObject("_rawData")?.optString("source").orEmpty().trim()
    val identified = MusicPlatform.identify(rawSource, rawPlatform, rawNested)
    if (identified != MusicPlatform.OTHER) return "platform:${identified.name}"
    val raw = rawSource.ifBlank { rawNested }.ifBlank { rawPlatform }
    return raw.lowercase(Locale.ROOT)
}

private fun signatureOf(subject: SavedSubject): ArtistIdentitySignature = ArtistIdentitySignature(
    pluginId = subject.pluginId.trim(),
    subPlatform = explicitSubPlatform(subject.data),
    explicitId = subject.data.optString("id").trim(),
    normalizedName = normalizeArtistName(subject.title),
)

private fun signatureOf(song: Song): ArtistIdentitySignature = ArtistIdentitySignature(
    pluginId = song.pluginId.trim(),
    subPlatform = explicitSubPlatform(song.data),
    explicitId = song.data.optString("artistId").trim(),
    normalizedName = normalizeArtistName(song.artist),
)

/**
 * Matches two artist references ONLY within the same plugin and compatible sub-platform.
 * - Different plugins never merge (preserves per-source catalog identity).
 * - Conflicting non-blank sub-platforms (e.g. aggregate plugin QQ vs Netease) never merge.
 * - When both carry explicit artist IDs, they merge strictly on equal IDs (protects homonyms).
 * - When at least one lacks an explicit ID, they merge on exact normalized artist name.
 */
private fun sameSourceArtist(a: ArtistIdentitySignature, b: ArtistIdentitySignature): Boolean {
    if (a.pluginId.isEmpty() || a.pluginId != b.pluginId) return false
    if (a.subPlatform.isNotEmpty() && b.subPlatform.isNotEmpty() && a.subPlatform != b.subPlatform) {
        return false
    }
    if (a.explicitId.isNotEmpty() && b.explicitId.isNotEmpty()) {
        return a.explicitId == b.explicitId
    }
    return a.normalizedName.isNotEmpty() && a.normalizedName == b.normalizedName
}

/**
 * Combines saved artists and frequent-listening artist seeds into a single deduplicated shelf:
 * 1) Every saved artist is kept verbatim (no truncation, no identity loss).
 * 2) Frequent seeds that refer to the same artist on the same source are deduplicated in favor
 *    of the saved artist; distinct sources or distinct explicit artist IDs stay separate.
 */
internal fun mergeDiscoverArtists(
    savedArtists: List<SavedSubject>,
    artistSeeds: List<Song>,
): MergedDiscoverArtists {
    if (savedArtists.isEmpty() && artistSeeds.isEmpty()) {
        return MergedDiscoverArtists(emptyList(), savedCount = 0, seedCount = 0)
    }
    val savedSignatures = savedArtists.map(::signatureOf)
    val merged = ArrayList<DiscoverArtistEntry>(savedArtists.size + artistSeeds.size)
    savedArtists.forEach { merged.add(DiscoverArtistEntry.Saved(it)) }

    val acceptedSeedEntries = ArrayList<Pair<ArtistIdentitySignature, Int>>(artistSeeds.size)
    for (seed in artistSeeds) {
        val sig = signatureOf(seed)
        if (savedSignatures.any { sameSourceArtist(it, sig) }) continue
        val duplicateIndex = acceptedSeedEntries.indexOfFirst { (existing, _) -> sameSourceArtist(existing, sig) }
        if (duplicateIndex >= 0) {
            val (existingSig, entryPos) = acceptedSeedEntries[duplicateIndex]
            if (existingSig.explicitId.isEmpty() && sig.explicitId.isNotEmpty()) {
                acceptedSeedEntries[duplicateIndex] = sig to entryPos
                merged[entryPos] = DiscoverArtistEntry.Seed(seed)
            }
            continue
        }
        val pos = merged.size
        merged.add(DiscoverArtistEntry.Seed(seed))
        acceptedSeedEntries.add(sig to pos)
    }
    return MergedDiscoverArtists(
        entries = merged,
        savedCount = savedArtists.size,
        seedCount = acceptedSeedEntries.size,
    )
}

/**
 * Room 06.3 circular artist portrait tile for Discover:
 * - Pure circular avatar with NO square outer card border or box fill.
 * - Focus ring wraps ONLY the circular avatar (3.dp outer offset, converges to quiet anchor when window unfocused).
 * - Single-stage cover load via [MusicArtwork] (quiet pulse -> fade-in; monogram only on empty/error).
 */
@Composable
internal fun DiscoverArtistAvatarCard(
    title: String,
    artwork: String,
    subtitle: String = "",
    avatarSize: Dp = 98.dp,
    modifier: Modifier = Modifier,
    shelfFocused: Boolean? = null,
    onShelfFocusChanged: (Boolean) -> Unit = {},
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val suppressZoom = tier == AuraVisualTier.Lite || !motion
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var localFocused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressInteraction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val rawHighlighted = shelfFocused ?: localFocused
    val activeHighlighted = rememberVisualFocusActive(rawHighlighted)
    val anchoredHighlighted = rawHighlighted && !windowFocused && !activeHighlighted && !suppressForTouch
    val avatarScale by animateFloatAsState(
        targetValue = if (activeHighlighted && !suppressZoom) 1.02f else 1f,
        animationSpec = tween(if (suppressZoom) 0 else 150, easing = FastOutSlowInEasing),
        label = "artist avatar focus scale",
    )

    val ringModifier = when {
        activeHighlighted -> Modifier.border(2.dp, c.focus, CircleShape)
        anchoredHighlighted -> Modifier.border(1.dp, c.focus.copy(alpha = 0.28f), CircleShape)
        hovered -> Modifier.border(1.dp, c.focus.copy(alpha = 0.22f), CircleShape)
        else -> Modifier
    }

    Column(
        modifier
            .width(avatarSize + 10.dp)
            .hoverable(interaction)
            .onFocusChanged {
                if (shelfFocused == null) localFocused = it.isFocused else onShelfFocusChanged(it.isFocused)
            }
            .semantics { contentDescription = title }
            .tvClickable(
                onClick = onClick,
                onLongPress = onLongPress,
                role = Role.Button,
                interactionSource = pressInteraction,
                indication = null,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    scaleX = avatarScale
                    scaleY = avatarScale
                }
                .then(ringModifier)
                .padding(3.dp),
        ) {
            Box(
                Modifier
                    .size(avatarSize)
                    .clip(CircleShape)
                    .border(1.dp, c.rim, CircleShape)
                    .indication(pressInteraction, LocalIndication.current),
            ) {
                MusicArtwork(
                    title = title,
                    artwork = artwork,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 240,
                    circular = true,
                    contentDescription = null,
                )
            }
        }
        Text(
            text = title,
            color = c.foreground,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
                .focusedMarquee(activeHighlighted),
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = c.muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
            )
        }
    }
}
