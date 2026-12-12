package app.tvhub

/**
 * 内容标签的显示名与排序。
 *
 * 数据侧只给英文 slug（catalog.json 的 `tags` 数组，由 tools/taxonomy 生成），显示名在这里。
 * 只做中文 / 英文两套：网站（openapk-web/app/lib/tags.ts）也是同一口径 —— 标签是内容名词，
 * YouTube、Jellyfin、M3U 这些本来就没有译名，逐语言翻译只会把「短剧」「弹幕」这类词弄丢一致性。
 * 其余 11 种语言回退英文，与网站 tr(l)(zh, en) 的行为一致。
 *
 * 改这里请同步改 web 的 TAG_ZH / TAG_EN 与 D1 的 tag_i18n 表。
 */
private val TAG_ZH = mapOf(
    "web-wrapper" to "壳应用",
    "live" to "直播",
    "youtube" to "YouTube",
    "movies" to "电影",
    "m3u" to "M3U 播放列表",
    "download" to "下载",
    "anime" to "动漫",
    "jellyfin" to "Jellyfin",
    "music" to "音乐",
    "self-hosted" to "自建服务",
    "xtream" to "Xtream",
    "series" to "剧集",
    "ad-free" to "广告屏蔽",
    "casting" to "投屏",
    "stremio" to "Stremio",
    "lan" to "局域网",
    "tvbox" to "TVBox",
    "bilibili" to "B 站",
    "plex" to "Plex",
    "netflix" to "Netflix",
    "emby" to "Emby",
    "danmaku" to "弹幕",
    "short-drama" to "短剧",
    "twitch" to "Twitch",
    "sports" to "体育",
    "radio" to "电台",
    "douyin" to "抖音",
    "kodi" to "Kodi",
    "kids" to "儿童",
    "disney-plus" to "Disney+",
    "prime-video" to "Prime Video",
)

private val TAG_EN = mapOf(
    "web-wrapper" to "Web wrapper",
    "live" to "Live TV",
    "movies" to "Movies",
    "m3u" to "M3U playlist",
    "download" to "Downloads",
    "anime" to "Anime",
    "music" to "Music",
    "self-hosted" to "Self-hosted",
    "series" to "Series",
    "ad-free" to "Ad blocking",
    "casting" to "Casting",
    "lan" to "LAN",
    "bilibili" to "Bilibili",
    "danmaku" to "Danmaku",
    "short-drama" to "Short drama",
    "sports" to "Sports",
    "radio" to "Radio",
    "kids" to "Kids",
)

/** 标签显示名。中文环境取中文名；没有译名的 slug（纯品牌/协议名）原样露出。 */
fun tagName(t: String): String {
    L.rev // 切语言时整棵文案重算，与 str() 同一套机制
    val zh = L.res.configuration.locales.get(0).language == "zh"
    return if (zh) TAG_ZH[t] ?: TAG_EN[t] ?: t else TAG_EN[t] ?: t
}

/**
 * 标签排序：内容源在前、内容类型其次、能力最后，同一类里按人工定的顺序。
 * 与网站 tags.ts 的 tagRank 完全同一份表 —— 一次筛选看到的前几个标签，两边顺序一致。
 */
private val RANK: Map<String, Int> = buildMap {
    val groups = listOf(
        listOf("youtube", "bilibili", "netflix", "disney-plus", "prime-video", "twitch", "douyin", "plex", "jellyfin", "emby", "kodi", "stremio", "tvbox", "xtream", "m3u", "live"),
        listOf("movies", "series", "anime", "short-drama", "sports", "music", "radio", "kids"),
        listOf("web-wrapper", "casting", "download", "self-hosted", "ad-free", "danmaku", "lan"),
    )
    groups.forEachIndexed { i, list -> list.forEachIndexed { j, t -> put(t, i * 1000 + j) } }
}

fun tagRank(t: String): Int = RANK[t] ?: 5000
