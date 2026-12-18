package tv.prism.sources

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import tv.prism.R

/** A user-selected default applies only when the item does not identify its platform. */
object SourcePlatforms {
    private val overrides = mutableStateMapOf<String, MusicPlatform>()
    private var preferences: android.content.SharedPreferences? = null

    fun initialize(context: Context) {
        val (prefs, loaded) = readOverrides(context)
        applyOverrides(prefs, loaded)
    }

    internal fun readOverrides(context: Context): Pair<android.content.SharedPreferences, Map<String, MusicPlatform>> {
        val prefs = context.applicationContext.getSharedPreferences("source_platforms", Context.MODE_PRIVATE)
        val loaded = buildMap {
            prefs.all.forEach { (id, value) ->
                MusicPlatform.entries.firstOrNull { it.id == value && it != MusicPlatform.OTHER }?.let { put(id, it) }
            }
        }
        return prefs to loaded
    }

    internal fun applyOverrides(
        prefs: android.content.SharedPreferences,
        loaded: Map<String, MusicPlatform>,
    ) {
        preferences = prefs
        overrides.clear()
        overrides.putAll(loaded)
    }

    fun get(pluginId: String): MusicPlatform? = overrides[pluginId]
    // Manual platform selection supplies a missing label, but never renames a known source.
    internal fun forLabel(pluginId: String, identified: MusicPlatform): MusicPlatform =
        if (identified == MusicPlatform.OTHER) get(pluginId) ?: identified else identified

    internal fun snapshot(): Map<String, MusicPlatform> = overrides.toMap()

    fun set(pluginId: String, platform: MusicPlatform?) {
        if (platform == null) overrides.remove(pluginId) else overrides[pluginId] = platform
        preferences?.edit()?.apply { if (platform == null) remove(pluginId) else putString(pluginId, platform.id) }?.apply()
    }
}

/** IDs from MusicFree items, common aliases, and source URLs map to a single display identity. */
enum class MusicPlatform(val id: String, val label: String, val icon: Int?) {
    QQ("qqmusic", "QQ音乐", R.drawable.platform_qqmusic),
    NETEASE("netease", "网易云音乐", R.drawable.platform_netease),
    KUGOU("kugou", "酷狗音乐", R.drawable.platform_kugou),
    FIVESING("fivesing", "5sing", R.drawable.platform_fivesing),
    QISHUI("qishui", "汽水音乐", R.drawable.platform_qishui),
    KUWO("kuwo", "酷我音乐", R.drawable.platform_kuwo),
    MIGU("migu", "咪咕音乐", R.drawable.platform_migu),
    BILIBILI("bilibili", "哔哩哔哩", R.drawable.platform_bilibili),
    SPOTIFY("spotify", "Spotify", R.drawable.platform_spotify),
    YOUTUBE("youtube", "YouTube", R.drawable.platform_youtube),
    JOOX("joox", "JOOX", R.drawable.platform_joox),
    LIZHI("lizhi", "荔枝FM", R.drawable.platform_lizhi),
    HUAWEI("huawei", "华为音乐", R.drawable.platform_huawei_music),
    APPLE_MUSIC("applemusic", "Apple Music", R.drawable.platform_applemusic),
    XIMALAYA("ximalaya", "喜马拉雅", R.drawable.platform_ximalaya),
    FANQIE("fanqie", "番茄畅听", R.drawable.platform_fanqie),
    QIANQIAN("qianqian", "千千音乐", R.drawable.platform_qianqian),
    STREETVOICE("streetvoice", "StreetVoice", R.drawable.platform_streetvoice),
    MISSEVAN("missevan", "猫耳FM", R.drawable.platform_missevan),
    QINGTING("qingting", "蜻蜓FM", R.drawable.platform_qingting),
    SUBSONIC("subsonic", "OpenSubsonic", R.drawable.platform_subsonic),
    AGGREGATE("aggregate", "聚合音源", null),
    LOCAL("local", "本地音乐", null),
    CUSTOM("custom", "自建歌单", null),
    OTHER("other", "其他音源", null);

    // Independent Subsonic servers share an icon, not a catalog or playlist IDs.
    val isConcreteService: Boolean
        get() = this != SUBSONIC && this != AGGREGATE && this != LOCAL && this != CUSTOM && this != OTHER

    companion object {
        fun identify(vararg values: String): MusicPlatform {
            values.forEach { value ->
                if (value.isEmpty()) return@forEach
                val v = value.trim().lowercase()
                if (v.isEmpty()) return@forEach
                val direct = when (v) {
                    "qqmusic", "qq_music", "qq音乐", "qq", "tx", "qq_wx" -> QQ
                    "netease", "net_easy", "neteasecloudmusic", "网易云", "网易云音乐", "wy" -> NETEASE
                    "kugou", "酷狗", "酷狗音乐", "kg" -> KUGOU
                    "5sing", "5sing音乐", "原创音乐基地", "我爱音乐" -> FIVESING
                    "qishui", "soda", "汽水", "汽水音乐" -> QISHUI
                    "kuwo", "coowoo", "酷我", "酷我音乐", "kw" -> KUWO
                    "migu", "咪咕", "咪咕音乐", "mg" -> MIGU
                    "bilibili", "b站", "哔哩哔哩", "bili" -> BILIBILI
                    "spotify", "sp" -> SPOTIFY
                    "youtube", "yt", "youtube music", "ytmusic" -> YOUTUBE
                    "joox" -> JOOX
                    "lizhi", "lizhi fm", "荔枝", "荔枝fm" -> LIZHI
                    "huawei", "huawei-music", "huaweimusic", "huawei music", "华为音乐" -> HUAWEI
                    "applemusic", "apple-music", "apple music", "苹果音乐" -> APPLE_MUSIC
                    "ximalaya", "喜马拉雅", "喜马拉雅fm" -> XIMALAYA
                    "fanqie", "番茄", "番茄畅听", "番茄听书" -> FANQIE
                    "qianqian", "taihe", "千千", "千千音乐", "百度音乐" -> QIANQIAN
                    "streetvoice", "street voice", "街声", "街聲" -> STREETVOICE
                    "missevan", "maoer", "猫耳", "猫耳fm", "m站" -> MISSEVAN
                    "qingting", "qingtingfm", "蜻蜓", "蜻蜓fm" -> QINGTING
                    "subsonic", "opensubsonic", "navidrome" -> SUBSONIC
                    "agg", "aggregate", "aggregator", "聚合", "聚合音源" -> AGGREGATE
                    "local", "本地", "本地音乐" -> LOCAL
                    "custom" -> CUSTOM
                    else -> null
                }
                if (direct != null) return direct
                if (!v.contains("://") && !v.startsWith("//")) return@forEach
                val uri = runCatching { java.net.URI(v) }.getOrNull() ?: return@forEach
                val host = uri.host?.lowercase() ?: return@forEach
                // This source names itself 聚合 and uses this versioned filename. Avoid a
                // substring match: unrelated source names must keep their own identity.
                val filename = uri.path.orEmpty().substringAfterLast('/')
                if (filename.startsWith("agg-source.plugin.v") && filename.endsWith(".js")) return AGGREGATE
                fun under(domain: String) = host == domain || host.endsWith(".$domain")
                when {
                    under("y.qq.com") || under("music.qq.com") -> return QQ
                    under("music.163.com") || under("163cn.tv") -> return NETEASE
                    /* 5sing 挂在 kugou.com 域下，必须排在酷狗自己的域名判断前面。 */
                    under("5sing.kugou.com") -> return FIVESING
                    under("kugou.com") -> return KUGOU
                    under("music.douyin.com") || under("qishui.com") -> return QISHUI
                    under("kuwo.cn") -> return KUWO
                    under("migu.cn") -> return MIGU
                    under("bilibili.com") || under("b23.tv") -> return BILIBILI
                    under("spotify.com") -> return SPOTIFY
                    under("youtube.com") || under("youtu.be") -> return YOUTUBE
                    under("joox.com") -> return JOOX
                }
            }
            return OTHER
        }

        fun forSong(pluginId: String, sourceName: String, data: org.json.JSONObject): MusicPlatform {
            val explicit = identify(data.optString("source"), data.optString("platform"), data.optJSONObject("_rawData")?.optString("source").orEmpty(), data.optString("url"))
            if (explicit != OTHER) return explicit
            return SourcePlatforms.get(pluginId) ?: identify(sourceName)
        }
    }
}
