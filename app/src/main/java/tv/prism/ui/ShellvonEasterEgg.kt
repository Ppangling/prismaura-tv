package tv.prism.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import org.json.JSONObject
import tv.prism.R
import tv.prism.catalog.SearchEntity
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
