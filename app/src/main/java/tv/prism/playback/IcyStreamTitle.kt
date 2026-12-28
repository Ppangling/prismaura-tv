@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism.playback

import android.os.Bundle
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.icy.IcyInfo

private val titleWhitespace = Regex("[\\p{Cc}\\p{Z}\\u202a-\\u202e\\u2066-\\u2069]+")

/** A missing ICY block leaves the title alone. An explicit empty StreamTitle clears it. */
internal fun Metadata.icyStreamTitle(): String? {
    for (index in length() - 1 downTo 0) {
        val title = (get(index) as? IcyInfo)?.title ?: continue
        return title.replace(titleWhitespace, " ").trim().take(256).trimEnd { it.isHighSurrogate() }
    }
    return null
}

internal const val ICY_TITLE = "tv.prism.icyTitle"
internal const val ICY_MEDIA_ID = "tv.prism.icyMediaId"

internal fun icyExtras(mediaId: String, title: String) = Bundle().apply {
    putString(ICY_MEDIA_ID, mediaId)
    putString(ICY_TITLE, title)
}
