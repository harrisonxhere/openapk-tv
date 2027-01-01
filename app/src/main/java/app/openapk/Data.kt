package app.openapk

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.os.Build
import android.os.StatFs
import android.util.JsonReader
import android.util.JsonToken
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.Locale
import kotlin.random.Random

/**
 * 一个可下载的 APK。
 *
 * [pkg] / [ver] / [code] / [sdk] 只有「更新索引」和手工标注过的条目会给：一个 Release 里可能挂了
 * 多个**包名不同、最低系统也不同**的包（Aerial TV 的 guard / lite / standard），光靠 ABI 挑不出来。
 *
 * 实测 v2.24：lite = `app.orchard.tv.lite` / minSdk 14（只给 Android 4.0–4.4），
 * standard 与 guard 都是 `app.orchard.tv` / minSdk 21。挑错不是「版本旧」，是装不上。
 */
data class Apk(
    val name: String,
    val abi: String,
    val url: String,
    val size: Long,
    val pkg: String? = null,
    val ver: String? = null,
    val code: Long = 0L,
    /** APK 自己声明的最低系统（API level）。0 = 不知道，按「能装」处理，别误杀 */
    val sdk: Int = 0,
    /**
     * 这个变体适用的**最高**系统。0 = 不限制。
     *
     * 上游常把「给老系统单独编的包」和新包挂在同一个 Release 里，包名、versionCode 都一样，
     * ABI 都是 any，只有体积差一点 —— 只靠 minSdk 区分不出来（两边都 ≤ 本机 SDK，
     * 全都能装），最后会被「体积大的优先」挑中，等于给新电视装老系统的包。
     * 例：BT 的 `BT-v0.9.44-universal-api19-22.apk`（API 19–22 专用）。
     */
    val maxSdk: Int = 0,
    /**
     * [size] 是否精确到字节。目录 / 服务端索引里的体积来自 APK 实物（精确）；
     * 直查解析 GitHub 网页只能拿到两位小数的展示值（`3.12 MB`），置 false。
     * 近似值不能拿来切 Range 分片（差几百字节就会截掉包尾）或判缓存完整，
     * 下载前由 Installer 用 HEAD 取真实 Content-Length。
     */
    val sizeExact: Boolean = true,
)
data class Release(val tag: String, val date: String)

data class AppArt(val banner: String?, val feature: String?, val icon: String?, val shots: List<String>) {
    val wall: String? get() = shots.firstOrNull() ?: feature ?: banner
    val tile: String? get() = banner ?: feature ?: shots.firstOrNull()
    val gallery: List<String> get() = (shots + listOfNotNull(feature, banner)).distinct()
}

data class App(
    val id: String,
    val repo: String,
    val name: String,
    val pkg: String,
    /**
     * 这个应用**以前用过的包名**（上游改过包名：Aerial tv 的 lite `app.orchard.tv.lite`
     * → standard `app.orchard.tv`）。
     *
     * 换包名在 Android 里等于换应用：装过旧包名的电视收不到「更新」，安装会话按新包名开、
     * APK 里写的是另一个包名，系统回 `INSTALL_FAILED_INVALID_APK: specified package`，
     * 用户看到的就是「要更新此应用吗 → 软件包似乎无效」。只能先卸旧再装新，
     * 这里记住旧包名，客户端才知道电视上那份是「同一个应用的旧版」而不是另一个应用。
     */
    val pkgAliases: List<String> = emptyList(),
    val versionCode: Long,
    val versionName: String?,
    val minSdk: Int?,
    /** 上游原始标签（18 个，英文），用于「同房间」这类细粒度场景 */
    val room: String,
    /** 一级分类 key（12 个，ASCII），分类页磁贴用它分组；显示名走 groupName() */
    val group: String,
    /** 二级分类 key（房间页 chips 用），默认等于上游 room；显示名走 roomName() */
    val sub: String,
    val note: String,
    val desc: String,
    val maker: String,
    val stars: Int,
    val licence: String?,
    val archived: Boolean,
    val streams: Boolean,
    val version: String,
    val date: String,
    val certSha256: String?,
    val art: AppArt,
    val apks: List<Apk>,
    val releases: List<Release>,
    val forkOf: String?,
    val parentStars: Int,
    /**
     * 内容标签（英文 slug，2026-12 起由 tools/taxonomy 写进 catalog.json 的 `tags`）。
     *
     * 与 [room]/[sub] 的分工：房间回答「这是什么类型的应用」，标签回答「它里面有什么」——
     * Streaming 里同时有 YouTube 前端、B 站客户端、短剧聚合，只看房间分不出来。
     * 网站已用标签做筛选，这里同一份 slug；显示名走 [tagName]。
     */
    val tags: List<String> = emptyList(),
    /**
     * Apps whose APKs live outside GitHub Releases, on a self-hosted directory (buildbot).
     * Value is a directory URL with a `{v}` placeholder, e.g.
     * `https://buildbot.libretro.com/stable/{v}/android/`.
     *
     * Official RetroArch ships only source in its GitHub Release; the APKs are all on
     * buildbot. When set, both fetch_updates.py and DirectCheck read versions and APKs
     * from that directory. Empty keeps the original GitHub Release behavior for all
     * other entries.
     */
    val apkFeed: String? = null,
    /**
     * 服务端更新索引不跟踪这条（上游 tag 与 TV 包版本脱节的跨平台仓库，`fetch_updates.py`
     * 会跳过）：客户端直查同样必须跳过，否则拿 Release tag（如 PandaTv 的 v1.2.14）当应用
     * 版本，实际 TV 包只有 1.2.9 —— 装完仍提示有更新、再点又装同一个包。
     *
     * [versionFromApk] 条目在 catalog 里通常仍保留本标志，给不认识 versionFromApk 的
     * 旧版 APK 兜底跳过（见 [UpdateIndex.latestOf]）；新版按 [versionFromApk] 处理。
     */
    val skipUpdates: Boolean = false,
    /**
     * 上游仓库已 404（删除或转私有）：目录与详情页保留信息作参考，但安装包无法再获取。
     * 与 [archived]（归档 = 仍在、不再更新）不同，dead 是仓库整个没了；巡检按此口径复核后可摘除。
     */
    val dead: Boolean = false,
    /**
     * 版本以 Release 里**本应用包名 APK 的 versionName / versionCode** 为准，不能拿 Release tag 当版本。
     *
     * 跨平台仓库的 tag 跟桌面 / 手机主包走（PandaTv：tag v1.2.19，TV 包 `Panda-TV-1.2.12.apk`
     * 才是 `app.panda.tv` 的 1.2.12），而同一个 Release 还挂着别的端的 APK。
     * 索引端（`fetch_updates.py`）对此类条目只收本应用包名的 APK 并强制注解 `pkg/ver/code`；
     * 客户端 [UpdateIndex] 只信带注解的 APK 版本（缺注解就不提示），[DirectCheck] 也跳过
     * 这类应用（直查拿不到远端 APK manifest 版本，且可能混进手机包），交给服务端索引。
     */
    val versionFromApk: Boolean = false,
    /**
     * 实际应用名（APK 桌面显示名 / 应用自称名），可为英文或非英语。
     * 界面显示用 [displayName] / AppTitle：项目名为主，实际名放在括号里缩小展示，
     * 如 `Watch TV（看电视）`、`Puretone（MELUNE 弥音）`。
     */
    val appName: String = "",
) {
    /** 实际名与项目名实质不同时才展示（去空白、忽略大小写相同则视为同名） */
    val altName: String
        get() = appName.trim().let { if (it.isEmpty() || it.equals(name.trim(), ignoreCase = true)) "" else it }
    val displayName: String get() = if (altName.isEmpty()) name else "$name（$altName）"
    val runsHere: Boolean get() = (minSdk ?: 0) <= Build.VERSION.SDK_INT
}

/**
 * 人工专题里的一款应用，以及一句话「为什么选它」。
 *
 * [why] 缺失时 UI 退回应用自己的多语言简介（[Summaries]），不会出现空行。
 */
data class TopicApp(val id: String, val why: Map<String, String> = emptyMap())

/**
 * 人工专题：一个编辑意图 + 6~12 款应用，数据来自 catalog.json 的**根级** `topics`
 * （人工源文件是 `data/topics.json`，用 `tools/apply_topics.py` 注入）。
 *
 * 注意与 [App.tags] / 应用级 `topics` 的区别：根级 topics 是人挑的专题，
 * 应用内 `topics` 是 GitHub 仓库标签。两处字段同名但不在同一层，别混。
 *
 * 为什么放在快照里而不是 APK 资产：远程目录每几小时刷新一次，加一期专题只改 JSON，
 * 老客户端用 `opt*` / [JsonReader] 的 `else -> skipValue()` 直接忽略，不用发版。
 */
data class Topic(
    val id: String,
    /** 语言 tag → 标题（zh-CN / zh-TW / en / … 13 种） */
    val name: Map<String, String> = emptyMap(),
    /** 语言 tag → 一段导语：这批应用为什么凑在一起 */
    val blurb: Map<String, String> = emptyMap(),
    val apps: List<TopicApp> = emptyList(),
) {
    fun title(): String = pickText(name)
    fun lead(): String = pickText(blurb)

    /** 卡片副标用的一句话；没有就返回 null，让调用方退回简介 */
    fun whyOf(appId: String): String? =
        apps.firstOrNull { it.id == appId }?.let { pickText(it.why) }?.takeIf { it.isNotBlank() }

    /** 按专题顺序解开成真目录条目：目录里没有的 id 直接跳过（远程目录可能换过） */
    fun resolved(): List<App> = apps.mapNotNull { Catalog.byId(it.id) }
}

/**
 * 从「语言 tag → 文案」里取当前界面语言的一条。
 *
 * 回退链与 [Summaries.text] 一致：精确 tag → 语言码 → 繁中转简中 → 英文 → 第一条。
 * 用 Locale.getDefault() 而不是系统 Locale，因为 [L.init] 之后进程默认 Locale
 * 就是 App 内选定的界面语言。
 */
internal fun pickText(m: Map<String, String>): String {
    if (m.isEmpty()) return ""
    val loc = Locale.getDefault()
    val tag = loc.toLanguageTag().replace('_', '-')
    val lang = loc.language.lowercase(Locale.ROOT).let { if (it == "in") "id" else it }
    val order = buildList {
        add(tag)
        /* Android 的 toLanguageTag() 常给出 `zh-Hans-CN` / `zh-Hant-TW` 这种带脚本的完整 tag，
           而数据里只写 zh / zh-TW（与网站 locales.ts、简介快照的 LOCALES 同一套键）。
           只按 tag 精确匹配会让简体用户掉到英文稿，所以这里先归一到语言键。 */
        if (lang == "zh") {
            val hant = tag.contains("Hant", true) || tag.contains("TW") ||
                tag.contains("HK") || tag.contains("MO")
            if (hant) add("zh-TW")
            add("zh")
        } else {
            add(lang)
        }
        add("en")
    }
    for (k in order) m[k]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return m.values.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
}

object Catalog {
    var apps by mutableStateOf<List<App>>(emptyList())
        private set
    var generated: String = ""
        private set

    /** 人工专题（根级 `topics`）。目录整体替换时跟着换，缓存命中时从 [BinCache] 恢复 */
    var topics by mutableStateOf<List<Topic>>(emptyList())
        private set

    /**
     * 每次目录被整体替换（远程拉到新的 / 缓存命中）+1。
     *
     * [visible] / [homeFeed] 不是 State：它们是 `apps` 的纯派生 getter，目录换了之后
     * 依赖它们的 `remember(Prefs.filterKey)` 不会自己重算。filterKey 并入这个值，
     * 各处就都能感知到「目录换了」。见 [Prefs.filterKey] 的注释。
     */
    var epoch by mutableIntStateOf(0)
        private set

    /** 当前目录来自哪里：builtin = APK 内置，remote = 联网拉到并验签通过 */
    var source by mutableStateOf("builtin")
        private set

    /** 加载进度 0..1，Splash 用来画进度条（按已读字节估算） */
    var progress by mutableStateOf(0f)
        private set

    private var idIndex: Map<String, App> = emptyMap()
    private var repoIndex: Map<String, App> = emptyMap()
    private var forkIndex: Map<String, List<App>> = emptyMap()

    /**
     * 流式解析 catalog.json：JsonReader 边读边建 App，
     * 不再先 readText() 成 3.3MB 字符串再建整棵 JSONObject 树（峰值内存约为原来的 1/3，低端电视明显更快）。
     */
    suspend fun load(ctx: Context) {
        if (apps.isNotEmpty()) return
        /* 先试二进制缓存：命中时跳过 JSON 解析，二次启动近乎秒开 */
        val key = cacheKey(ctx)
        val cached = withContext(Dispatchers.IO) { BinCache.read(ctx, key) }
        if (cached != null) {
            generated = cached.first
            /* 专题属于目录的一部分：缓存里没有它，冷启动「专题」这一行就会消失，
               所以 BinCache 格式里也存了一份（见 BinCache.FORMAT） */
            topics = cached.third
            publish(cached.second)
            return
        }
        val parsed = withContext(Dispatchers.Default) {
            val total = runCatching { ctx.assets.openFd("catalog.json").use { it.length } }.getOrDefault(-1L)
            val counting = CountingStream(ctx.assets.open("catalog.json", android.content.res.AssetManager.ACCESS_STREAMING))
            parseStream(counting, total) { f -> withContext(Dispatchers.Main) { progress = f } }
        }
        publish(parsed)
        /* 缓存写盘放后台，不挡首屏；失败只是下次再解析一遍 */
        val gen = generated
        val tps = topics
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { BinCache.write(ctx, key, gen, parsed, tps) }
    }

    /**
     * 解析一份已经落在内存里的 catalog JSON（远程拉回来解压后的字节）。
     *
     * 和 [load] 共用同一条解析路径，schema 只有一个定义：远程目录和内置目录必须完全同构，
     * 否则一边能解析一边崩。差别只在进度回调 —— 远程替换发生在首帧之后，不需要再动画进度条。
     */
    suspend fun parseBytes(bytes: ByteArray): Pair<String, List<App>> = withContext(Dispatchers.Default) {
        var gen = ""
        var tps: List<Topic> = emptyList()
        /* 快照里到底有没有 topics 这个键。没有 = 这是还没带专题的旧快照（或第三方镜像裁过字段），
           不能拿它把内置专题清空；有但是空数组 = 编辑真的把专题撤了，那就该清空。 */
        var sawTopics = false
        val out = ArrayList<App>(3000)
        JsonReader(InputStreamReader(BufferedInputStream(bytes.inputStream(), 64 * 1024), Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) when (r.nextName()) {
                "generated" -> gen = r.nextString()
                "apps" -> {
                    r.beginArray()
                    while (r.hasNext()) out += readApp(r)
                    r.endArray()
                }
                "topics" -> { tps = readTopics(r); sawTopics = true }
                else -> r.skipValue()
            }
            r.endObject()
        }
        /* 和 parseStream 一样直接落到对象状态上：调用方紧接着 publish，不需要多一层返回值 */
        if (sawTopics) topics = tps
        gen to out
    }

    /** 解析 JSON 字节并整体替换当前目录（CatalogIndex 验签通过后调它） */
    suspend fun replaceFromRemote(ctx: Context, bytes: ByteArray) {
        val (gen, parsed) = parseBytes(bytes)
        /* 空目录一律视为坏数据：宁可继续用内置的，也不要把界面清空 */
        if (parsed.isEmpty()) return
        generated = gen
        source = "remote"
        publish(parsed)
        /* 远程目录也写一份二进制缓存，下次冷启动不用再等网络 */
        val key = cacheKey(ctx)
        val tps = topics
        withContext(Dispatchers.IO) { BinCache.write(ctx, key, gen, parsed, tps) }
    }

    /** 冷启动读上次验签通过的远程目录（CatalogIndex 调用） */
    suspend fun loadRemoteCache(ctx: Context, bytes: ByteArray) {
        if (apps.isNotEmpty()) return
        val (gen, parsed) = parseBytes(bytes)
        if (parsed.isEmpty()) return
        generated = gen
        source = "remote"
        publish(parsed)
    }

    private suspend fun parseStream(
        input: InputStream,
        total: Long,
        onProgress: suspend (Float) -> Unit,
    ): List<App> {
        val counting = CountingStream(input)
        val out = ArrayList<App>(3000)
        var tps: List<Topic> = emptyList()
        JsonReader(InputStreamReader(BufferedInputStream(counting, 64 * 1024), Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) when (r.nextName()) {
                "generated" -> generated = r.nextString()
                "apps" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        out += readApp(r)
                        if (total > 0 && out.size % 100 == 0) {
                            onProgress((counting.count.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                    r.endArray()
                }
                "topics" -> tps = readTopics(r)
                else -> r.skipValue()
            }
            r.endObject()
        }
        topics = tps
        return out
    }

    /** APK 更新（assets 可能换了）或格式升级时缓存自动失效 */
    private fun cacheKey(ctx: Context): String {
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val size = runCatching { ctx.assets.openFd("catalog.json").use { it.length } }.getOrDefault(-1L)
        /* source 必须进 key：远程目录和内置目录是两份不同的数据，共用一个 key 会互相覆盖缓存 */
        val code = pi?.let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode
            else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        return "v${BinCache.FORMAT}|$source|${pi?.lastUpdateTime}|$code|$size"
    }

    /** 全目录（含不可见）每个一级分类 / 上游房间的款数 */
    var groupAll: Map<String, Int> = emptyMap(); private set
    var roomAll: Map<String, Int> = emptyMap(); private set
    /** 可见目录按一级分类 / 房间分好、按星标排好的列表；visible 一变（epoch）就重建 */
    var byGroup: Map<String, List<App>> = emptyMap(); private set
    var byRoom: Map<String, List<App>> = emptyMap(); private set
    private var indexedEpoch = -1

    /** 按 [visible] 重建分组索引。visible 是派生 getter，这里按 epoch 懒重建，调用方无感 */
    fun indexVisible() {
        if (indexedEpoch == epoch) return
        val v = visible
        byGroup = v.groupBy { it.group }.mapValues { (_, l) -> l.sortedByDescending { it.stars } }
        byRoom = v.groupBy { it.room }.mapValues { (_, l) -> l.sortedByDescending { it.stars } }
        indexedEpoch = epoch
    }

    private fun publish(parsed: List<App>) {
        /* 与原 firstOrNull 语义一致：重复键保留第一条 */
        idIndex = HashMap<String, App>(parsed.size * 2).also { m -> parsed.forEach { m.putIfAbsent(it.id, it) } }
        repoIndex = HashMap<String, App>(parsed.size * 2).also { m -> parsed.forEach { m.putIfAbsent(it.repo, it) } }
        forkIndex = parsed.filter { it.forkOf != null }.groupBy { it.forkOf!! }
        /* 分类 / 房间的计数和列表：目录读完一次算好。以前分类卡、详情页「同房间 N 款」每次重组都
           把 3600 款过一遍；下载中进度每秒刷新几十次，详情页就跟着遍历几十遍 */
        groupAll = parsed.groupingBy { it.group }.eachCount()
        roomAll = parsed.groupingBy { it.room }.eachCount()
        progress = 1f
        apps = parsed
        epoch++
        indexVisible()
    }

    private class CountingStream(inner: InputStream) : FilterInputStream(inner) {
        @Volatile var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    private fun JsonReader.strOrNull(): String? =
        if (peek() == JsonToken.NULL) { nextNull(); null } else nextString()

    private fun JsonReader.intOrNull(): Int? =
        if (peek() == JsonToken.NULL) { nextNull(); null } else nextInt()

    private fun JsonReader.strings(): List<String> {
        if (peek() == JsonToken.NULL) { nextNull(); return emptyList() }
        val l = ArrayList<String>(4); beginArray(); while (hasNext()) strOrNull()?.let { l += it }; endArray(); return l
    }

    private fun readApp(r: JsonReader): App {
        var id = ""; var repo = ""; var name = ""; var appName = ""; var pkg = ""; var aliases: List<String> = emptyList()
        var vc = 0L; var vn: String? = null
        var minSdk: Int? = null; var room = ""; var group = ""; var sub = ""; var note = ""; var desc = ""
        var maker = ""; var stars = 0; var licence: String? = null; var archived = false
        var version = ""; var date = ""; var cert: String? = null; var forkOf: String? = null; var parentStars = 0
        var topics: List<String> = emptyList()
        var tags: List<String> = emptyList()
        var apkFeed: String? = null
        var skipUpdates = false
        var versionFromApk = false
        var dead = false
        var art = AppArt(null, null, null, emptyList())
        val apks = ArrayList<Apk>(4); val releases = ArrayList<Release>(4)
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "id" -> id = r.nextString()
            "repo" -> repo = r.nextString()
            "name" -> name = r.nextString()
            "appName" -> appName = r.strOrNull().orEmpty()
            /* 旧快照兼容：v1.1.15 及更早字段叫 nativeName */
            "nativeName" -> { val v = r.strOrNull().orEmpty(); if (appName.isEmpty()) appName = v }
            "package" -> pkg = r.nextString()
            "pkgAliases" -> aliases = r.strings()
            "versionCode" -> vc = r.nextLong()
            "versionName" -> vn = r.strOrNull()
            "minSdk" -> minSdk = r.intOrNull()
            "room" -> room = r.nextString()
            "group" -> group = r.strOrNull().orEmpty()
            "sub" -> sub = r.strOrNull().orEmpty()
            "note" -> note = r.strOrNull().orEmpty()
            "desc" -> desc = r.strOrNull().orEmpty()
            "topics" -> topics = r.strings()
            "tags" -> tags = r.strings()
            "apkFeed" -> apkFeed = r.strOrNull()
            "skipUpdates" -> skipUpdates = if (r.peek() == JsonToken.NULL) { r.nextNull(); false } else r.nextBoolean()
            "dead" -> dead = if (r.peek() == JsonToken.NULL) { r.nextNull(); false } else r.nextBoolean()
            "versionFromApk" -> versionFromApk = if (r.peek() == JsonToken.NULL) { r.nextNull(); false } else r.nextBoolean()
            "maker" -> maker = r.nextString()
            "stars" -> stars = r.nextInt()
            "licence" -> licence = r.strOrNull()
            "archived" -> archived = if (r.peek() == JsonToken.NULL) { r.nextNull(); false } else r.nextBoolean()
            "version" -> version = r.nextString()
            "date" -> date = r.nextString()
            "certSha256" -> cert = r.strOrNull()
            "forkOf" -> forkOf = r.strOrNull()
            "parentStars" -> parentStars = r.intOrNull() ?: 0
            "art" -> art = readArt(r)
            "apks" -> { r.beginArray(); while (r.hasNext()) apks += readApk(r); r.endArray() }
            "releases" -> { r.beginArray(); while (r.hasNext()) releases += readRelease(r); r.endArray() }
            else -> r.skipValue()
        }
        r.endObject()
        return App(
            id = id, repo = repo, name = name, pkg = pkg, pkgAliases = aliases,
            versionCode = vc, versionName = vn, minSdk = minSdk,
            room = room,
            /* 数据里已按 12 组重新分配；万一拿到没有 group 的旧文件，按 room 现算一份兜底 */
            group = group.ifBlank { groupOfRoom(room) },
            /* 二级 key：旧文件没有这个字段时退回 room */
            sub = sub.ifBlank { room },
            note = note, desc = desc, maker = maker, stars = stars, licence = licence, archived = archived,
            streams = STREAMS.containsMatchIn("$name $note $desc $repo $pkg ${topics.joinToString(" ")}"),
            /* dead：上游仓库整个没了，图必然拉不到，直接不带 art（2026-12-31 用户要求）——
               列表/详情/搜索全走 NameCard 文本兜底，不发无谓的图片请求 */
            version = version, date = date, certSha256 = cert,
            art = if (dead) AppArt(null, null, null, emptyList()) else art,
            apks = apks, releases = releases,
            forkOf = forkOf, parentStars = parentStars,
            tags = tags, apkFeed = apkFeed, skipUpdates = skipUpdates,
            dead = dead,
            versionFromApk = versionFromApk,
            appName = appName,
        )
    }

    private fun readArt(r: JsonReader): AppArt {
        if (r.peek() == JsonToken.NULL) { r.nextNull(); return AppArt(null, null, null, emptyList()) }
        var banner: String? = null; var feature: String? = null; var icon: String? = null; var shots: List<String> = emptyList()
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "banner" -> banner = r.strOrNull()
            "feature" -> feature = r.strOrNull()
            "icon" -> icon = r.strOrNull()
            "shots" -> shots = r.strings()
            else -> r.skipValue()
        }
        r.endObject()
        return AppArt(banner, feature, icon, shots)
    }

    private fun readApk(r: JsonReader): Apk {
        var name = ""; var abi = ""; var url = ""; var size = 0L
        var pkg: String? = null; var ver: String? = null; var code = 0L; var sdk = 0; var maxSdk = 0
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "name" -> name = r.nextString(); "abi" -> abi = r.nextString()
            "url" -> url = r.nextString(); "size" -> size = r.nextLong()
            "pkg" -> pkg = r.nextString().takeIf { it.isNotBlank() }
            "ver" -> ver = r.nextString().takeIf { it.isNotBlank() }
            "code" -> code = r.nextLong()
            "sdk" -> sdk = r.intOrNull() ?: 0
            "maxSdk" -> maxSdk = r.intOrNull() ?: 0
            else -> r.skipValue()
        }
        r.endObject()
        return Apk(name, abi, url, size, pkg, ver, code, sdk, maxSdk)
    }

    private fun readRelease(r: JsonReader): Release {
        var tag = ""; var date = ""
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "tag" -> tag = r.nextString(); "date" -> date = r.nextString()
            else -> r.skipValue()
        }
        r.endObject()
        return Release(tag, date)
    }

    /* ---------------- 人工专题（根级 topics） ---------------- */

    private fun readTopics(r: JsonReader): List<Topic> {
        if (r.peek() == JsonToken.NULL) { r.nextNull(); return emptyList() }
        val out = ArrayList<Topic>(4)
        r.beginArray()
        while (r.hasNext()) out += readTopic(r)
        r.endArray()
        return out
    }

    private fun readTopic(r: JsonReader): Topic {
        var id = ""
        var name: Map<String, String> = emptyMap()
        var blurb: Map<String, String> = emptyMap()
        var apps: List<TopicApp> = emptyList()
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "id" -> id = r.nextString()
            "name" -> name = readStrMap(r)
            "blurb" -> blurb = readStrMap(r)
            "apps" -> {
                if (r.peek() == JsonToken.NULL) { r.nextNull() } else {
                    val l = ArrayList<TopicApp>(12)
                    r.beginArray()
                    while (r.hasNext()) l += readTopicApp(r)
                    r.endArray()
                    apps = l
                }
            }
            else -> r.skipValue()
        }
        r.endObject()
        return Topic(id, name, blurb, apps)
    }

    private fun readTopicApp(r: JsonReader): TopicApp {
        var id = ""
        var why: Map<String, String> = emptyMap()
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "id" -> id = r.nextString()
            "why" -> why = readStrMap(r)
            else -> r.skipValue()
        }
        r.endObject()
        return TopicApp(id, why)
    }

    /** 语言 tag → 文案的小对象（专题标题/导语/理由共用） */
    private fun readStrMap(r: JsonReader): Map<String, String> {
        if (r.peek() == JsonToken.NULL) { r.nextNull(); return emptyMap() }
        val m = LinkedHashMap<String, String>(16)
        r.beginObject()
        while (r.hasNext()) {
            val k = r.nextName()
            r.strOrNull()?.takeIf { it.isNotBlank() }?.let { m[k] = it }
        }
        r.endObject()
        return m
    }

    /* 保留 streams 派生字段只为兼容 BinCache 的序列化格式；2026-12-02 起不再用于过滤，
       目录里所有 IPTV / 串流应用始终显示（见 DECISIONS.md §24）。 */
    private val STREAMS = Regex("iptv|\\bm3u8?\\b|xtream|debrid|torbox|torrserv|stremio|cloudstream|live ?tv\\b|电视直播|直播源|tvbox", RegexOption.IGNORE_CASE)

    /* 2026-12-15：去掉「显示 VPN 与网络工具」开关，这类应用一律显示。
       原 isNetTool / netToolCount / shown 过滤已删，目录不再按内容过滤。 */

    /* 2026-12-26：展示层不再按星标筛条目（用户口径：收录没有星标门槛，目录里有的就都能在分类 / 搜索里找到）。
       星标只作排序与推荐参考；`parentStars` 仍解析保留，不改 BinCache 格式。 */
    private val isSelf = { a: App -> a.pkg == BuildConfig.SELF_CATALOG_PKG }

    /** 目录全部条目（含自家）：分类、搜索、统计统一用它 */
    val visible: List<App>
        get() = apps

    /* 首页货架的取数池：自家条目收录在目录里是给「分类›应用商店」翻的，
       首页（主推 / 本周热门 / 最近更新 / 分类栏）不给自己打广告，从池子里摘掉。 */
    val homeFeed: List<App>
        get() = visible.filterNot(isSelf)

    /**
     * 首页「最近更新」：优先取**更新索引里比内置目录新的 Release**，按发布日期倒序。
     *
     * 不能直接按目录自带的 `date` 排：那是打包 APK 那天的快照，排出来的永远是快照当天
     * 碰巧发版的那几款，下一次发版前一直不变（实测 11-22 快照的 5 款挂了十天）。
     * 索引每天刷新，这一行才会真的「最近」。索引还没到 / 不足 [n] 条时，用目录日期补齐，
     * 首装离线时这一行也不会空。
     */
    /**
     * 分类货架每天轮换：从星标前 [poolSize] 款里按「日期 + id」稳定哈希取 [n] 款，
     * 同一天顺序固定，跨天换一批；结果再按星标排，栏首仍是这批里最热门的那款。
     * 以前固定取星标前 4，常来的用户每次看到的都是同一批。
     */
    fun shelfPicks(all: List<App>, n: Int = 4, poolSize: Int = 20,
                   day: String = Dates.today()): List<App> {
        val top = all.sortedByDescending { it.stars }.take(poolSize)
        if (top.size <= n) return top
        val seed = day.hashCode()
        return top.sortedBy { a -> ((a.id.hashCode() * 0x9E3779B1.toInt()) xor (seed * 0x85EBCA6B.toInt())) ushr 1 }
            .take(n).sortedByDescending { it.stars }
    }

    fun recentUpdates(n: Int = 5): List<App> {
        val pool = homeFeed
        val fresh = pool.mapNotNull { a -> UpdateIndex.effective(a).takeIf { it !== a } }
            .sortedByDescending { it.date }
        val rest = pool.filter { a -> fresh.none { it.id == a.id } }.sortedByDescending { it.date }
        return (fresh + rest).take(n)
    }

    /* ---------------- 首页「每日发现」 ----------------

       每天换一批 4 款，给目录里翻不到的条目一个露面的机会。
       首页总共只放得下 ~65 个位置（主推 8 + 右栏 4 + 最近更新 5 + 12 栏 × 4），
       分母 3,584，中位星标是 2 —— 长尾原本永远见不到。

       所以它刻意跟别处反过来挑：**星标不高**（50–2,000）、近期还在更新、有横幅、
       本机装得上。排法不用随机数（每次重组都会跳），而是「日期 + id」的稳定哈希：
       同一天内顺序固定，跨天整批换人。

       两个刻意的取舍：
       - 不依赖更新索引：离线 / 索引没拉到时，这一栏照样每天换（日期是本地算的）；
       - 一组只取一个：4 张卡来自 4 个不同分类，看起来像人挑的，不像按分数筛的；
       - VPN / 代理类工具不参与：这类条目在 system 里占比高，容易把「每日发现」变成工具推荐。 */
    const val PICK_MIN_STARS = 50
    const val PICK_MAX_STARS = 2_000
    const val PICK_DAYS = 90L

    data class Pick(val app: App, val last: String)

    /** VPN / 代理类工具不进「每日发现」：首页四个位置留给内容与应用本身
     *  （2026-12-16 用户要求「尽量不要出现 vpn 工具」）。
     *  目录里除 `system/VPN & network` 外，还有一批误分到其它分类、note 只写
     *  “Open-source Android TV app.” 的条目，所以名称/仓库/简介也一起认。
     *  正文只认协议与「代理客户端」等强特征，避免误伤「零 VPN 防火墙」「经 WireGuard 共享」这类描述。 */
    private val VPN_HEAD_WORDS = listOf(
        "vpn", "v2ray", "xray", "clash", "mihomo", "shadowsocks", "trojan",
        "sing-box", "hysteria", "tun2socks", "vless", "vmess",
        "代理客户端", "代理工具", "翻墙", "梯子", "科学上网", "proxy client",
    )
    private val VPN_DESC_WORDS = listOf(
        "v2ray", "xray", "clash", "mihomo", "shadowsocks", "trojan",
        "sing-box", "hysteria", "tun2socks", "vless", "vmess",
        "代理客户端", "代理工具", "翻墙", "梯子", "科学上网", "proxy client",
    )

    private fun App.isVpnTool(): Boolean {
        if (sub.contains("vpn", ignoreCase = true) || room.contains("vpn", ignoreCase = true) ||
            tags.any { it.equals("vpn", ignoreCase = true) }
        ) return true
        val head = listOf(id, repo, name, pkg, note).joinToString(" ").lowercase()
        if (VPN_HEAD_WORDS.any { it in head }) return true
        val body = desc.lowercase()
        return VPN_DESC_WORDS.any { it in body }
    }

    fun dailyPicks(limit: Int = 4, exclude: Set<String> = emptySet(),
                   day: String = Dates.today()): List<Pick> {
        val pool = homeFeed.filter {
            !it.archived && it.id !in exclude && it.runsHere && it.art.banner != null && !it.isVpnTool()
        }
        if (pool.isEmpty()) return emptyList()

        /* 近 PICK_DAYS 天有过发布：死项目不进「试试」，否则点进去是两年前的版本。
           窗口以数据里最新的发布日为准，不是 System 当前时间：索引没拉到 / 离线时
           目录是死快照，用今天当锚，越久这栏越空，半年后就只剩空气。 */
        var ref = generated.ifEmpty { "0000-00-00" }
        for (a in pool) {
            if (a.date > ref) ref = a.date
            for (r in a.releases) if (r.date > ref) ref = r.date
        }
        val cut = runCatching {
            Dates.minusDays(ref.take(10), PICK_DAYS)
        }.getOrDefault("")

        val seed = day.hashCode()
        val scored = pool.mapNotNull { a ->
            val last = a.releases.firstOrNull()?.date?.takeIf { it > a.date } ?: a.date
            if (last < cut) return@mapNotNull null
            /* 拆位混合：单纯 hashCode 相加会让同一作者 / 同一前缀的 id 挤在一起 */
            val h = (a.id.hashCode() * 0x9E3779B1.toInt()) xor (seed * 0x85EBCA6B.toInt())
            Triple(h ushr 1, last, a)
        }.sortedBy { it.first }

        /* 两轮：先只从星标区间内挑（这才是「中小项目」的定义），
           一轮下来凑不满 4 个不同分类，才放开区间补齐 —— 别让栏位空着。
           两轮都按同一个哈希序走，所以放宽时挑的仍是「今天的」那批，不会退化成按目录顺序取。 */
        val out = ArrayList<Pick>(limit)
        val groups = HashSet<String>(limit)
        for (pass in 0..1) {
            for ((_, last, a) in scored) {
                val inRange = a.stars in PICK_MIN_STARS..PICK_MAX_STARS
                if (inRange != (pass == 0)) continue
                if (groups.add(a.group)) out += Pick(a, last)
                if (out.size >= limit) return out
            }
        }
        return out
    }

    fun forksOf(a: App): List<App> = forkIndex[a.repo].orEmpty()

    fun byRepo(repo: String): App? = repoIndex[repo]

    fun sibling(a: App, i: Installed): App? =
        apps.firstOrNull { it.pkg == a.pkg && it.id != a.id && it.certSha256 != null && it.certSha256 in i.certs }

    fun byId(id: String): App? = idIndex[id]
}

/**
 * 目录的二进制缓存：filesDir/catalog.bin。
 * 格式：魔数 + key + generated + 条数 + 每条 App 的定长字段序列（字符串 = int 字节长度 + UTF-8，-1 表示 null）。
 * 任何读错（版本不符、截断、损坏）都返回 null，调用方回落到 JSON 解析并重写缓存。
 * 改了 App / AppArt / Apk / Release / Topic 的字段 → 必须把 FORMAT +1。
 */
private object BinCache {
    const val FORMAT = 12
    private const val MAGIC = 0x54564842 // "TVHB"
    private fun file(ctx: Context) = File(ctx.filesDir, "catalog.bin")

    fun read(ctx: Context, key: String): Triple<String, List<App>, List<Topic>>? = runCatching {
        val f = file(ctx)
        if (!f.isFile) return null
        DataInputStream(BufferedInputStream(f.inputStream(), 128 * 1024)).use { d ->
            if (d.readInt() != MAGIC) return null
            if (d.s() != key) return null
            val gen = d.s().orEmpty()
            val n = d.readInt()
            val out = ArrayList<App>(n)
            repeat(n) { out += d.app() }
            val m = d.readInt()
            val topics = ArrayList<Topic>(m)
            repeat(m) { topics += d.topic() }
            Triple(gen, out, topics)
        }
    }.getOrElse { file(ctx).delete(); null }

    fun write(ctx: Context, key: String, gen: String, apps: List<App>, topics: List<Topic>) {
        val f = file(ctx)
        val tmp = File(f.parentFile, "catalog.bin.tmp")
        runCatching {
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 128 * 1024)).use { d ->
                d.writeInt(MAGIC); d.s(key); d.s(gen); d.writeInt(apps.size)
                apps.forEach { d.app(it) }
                d.writeInt(topics.size)
                topics.forEach { d.topic(it) }
            }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { tmp.delete() }
    }

    private fun DataOutputStream.s(v: String?) {
        if (v == null) { writeInt(-1); return }
        val b = v.toByteArray(Charsets.UTF_8); writeInt(b.size); write(b)
    }
    private fun DataInputStream.s(): String? {
        val n = readInt(); if (n < 0) return null
        val b = ByteArray(n); readFully(b); return String(b, Charsets.UTF_8)
    }
    private fun DataOutputStream.ss(l: List<String>) { writeInt(l.size); l.forEach { s(it) } }
    private fun DataInputStream.ss(): List<String> { val n = readInt(); return List(n) { s().orEmpty() } }

    /** 语言 → 文案的小表（专题标题/导语/理由）。条数很少（≤13），按字符串对存 */
    private fun DataOutputStream.sm(m: Map<String, String>) { writeInt(m.size); m.forEach { (k, v) -> s(k); s(v) } }
    private fun DataInputStream.sm(): Map<String, String> {
        val n = readInt()
        val m = LinkedHashMap<String, String>(n.coerceAtLeast(0) * 2)
        repeat(n) { val k = s().orEmpty(); m[k] = s().orEmpty() }
        return m
    }

    private fun DataOutputStream.topic(t: Topic) {
        s(t.id); sm(t.name); sm(t.blurb)
        writeInt(t.apps.size)
        t.apps.forEach { s(it.id); sm(it.why) }
    }

    private fun DataInputStream.topic(): Topic {
        val id = s().orEmpty(); val name = sm(); val blurb = sm()
        val apps = List(readInt()) { TopicApp(s().orEmpty(), sm()) }
        return Topic(id, name, blurb, apps)
    }

    private fun DataOutputStream.app(a: App) {
        s(a.id); s(a.repo); s(a.name); s(a.pkg); ss(a.pkgAliases); writeLong(a.versionCode); s(a.versionName)
        writeInt(a.minSdk ?: Int.MIN_VALUE)
        s(a.room); s(a.group); s(a.sub); s(a.note); s(a.desc); s(a.maker); writeInt(a.stars); s(a.licence)
        writeBoolean(a.archived); writeBoolean(a.streams); s(a.version); s(a.date); s(a.certSha256)
        /* dead 不写 art（解析侧已清，这里是双保险，缓存里也省一段字符串） */
        val art = if (a.dead) AppArt(null, null, null, emptyList()) else a.art
        s(art.banner); s(art.feature); s(art.icon); ss(art.shots)
        writeInt(a.apks.size); a.apks.forEach { s(it.name); s(it.abi); s(it.url); writeLong(it.size); s(it.pkg); s(it.ver); writeLong(it.code); writeInt(it.sdk); writeInt(it.maxSdk) }
        writeInt(a.releases.size); a.releases.forEach { s(it.tag); s(it.date) }
        s(a.forkOf); writeInt(a.parentStars); ss(a.tags); s(a.apkFeed); s(a.appName)
        writeBoolean(a.skipUpdates); writeBoolean(a.versionFromApk); writeBoolean(a.dead)
    }

    private fun DataInputStream.app(): App {
        val id = s()!!; val repo = s()!!; val name = s()!!; val pkg = s()!!; val aliases = ss()
        val vc = readLong(); val vn = s()
        val min = readInt().let { if (it == Int.MIN_VALUE) null else it }
        val room = s()!!; val group = s()!!; val sub = s()!!; val note = s()!!; val desc = s()!!; val maker = s()!!
        val stars = readInt(); val licence = s()
        val archived = readBoolean(); val streams = readBoolean(); val version = s()!!; val date = s()!!; val cert = s()
        val art = AppArt(s(), s(), s(), ss())
        val apks = List(readInt()) { Apk(s()!!, s()!!, s()!!, readLong(), s(), s(), readLong(), readInt(), readInt()) }
        val rels = List(readInt()) { Release(s()!!, s()!!) }
        val forkOf = s(); val ps = readInt(); val tags = ss(); val apkFeed = s(); val appName = s().orEmpty()
        val skipUpd = readBoolean(); val verFromApk = readBoolean(); val dead = readBoolean()
        return App(id, repo, name, pkg, aliases, vc, vn, min, room, group, sub, note, desc, maker, stars, licence,
            archived, streams, version, date, cert,
            /* 兜底：dead 应用不消费缓存里可能残留的 art */
            if (dead) AppArt(null, null, null, emptyList()) else art,
            apks, rels, forkOf, ps, tags, apkFeed,
            skipUpdates = skipUpd, dead = dead, versionFromApk = verFromApk, appName = appName)
    }
}

/**
 * 首页主推位的数据源。
 *
 * 两种来源，[playlist] 按顺序取第一个非空的：
 *   1. [featured] —— assets/featured.json 写死的 id 顺序，人工策划，不加权不打散；
 *   2. [hot] —— 可见 → 有横幅图 → 能在本机装 → 未归档 → 图取得到，
 *      再按「星标 × 新鲜度」排序，一个房间最多占一个位，最后按当天的种子打散。
 *
 * 策划表跟 APK 走；远程目录换了之后表里某个 id 没了，那一条自动跳过，
 * 全没了才回落到热门榜。
 */
object Hero {
    private const val SLOTS = 6
    private const val FEATURED_ASSET = "featured.json"

    /**
     * 人工精选的 id 顺序（assets/featured.json）。空表 = 没有策划表 / 读失败，
     * 回落到 [hot]。在 MainActivity.onCreate 通过 [init] 读一次，之后不随目录刷新变：
     * 策划表跟 APK 走，远程目录只换 App 数据，不换「推哪几个」的决定。
     */
    private var featuredIds: List<String> = emptyList()

    fun init(ctx: Context) {
        featuredIds = runCatching {
            val bytes = ctx.assets.open(FEATURED_ASSET).use { it.readBytes() }
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val ids = root.optJSONArray("ids") ?: return@runCatching emptyList()
            List(ids.length()) { ids.getString(it) }.distinct()
        }.getOrDefault(emptyList())
    }

    fun playlist(): List<App> = featured().ifEmpty { hot() }

    /** 同一天里顺序固定（重启、切语言都不跳），跨天才换一批 */
    private fun seed(): Int = (Dates.todayEpochDay() and 0x7FFFFFFFL).toInt()

    /** 起点：同一天接着上次的下一张，跨天从第一张开始 */
    fun start(size: Int): Int {
        if (size <= 0) return 0
        if (Prefs.heroDay != Dates.todayEpochDay()) return 0
        return Math.floorMod(Prefs.heroCursor + 1, size)
    }

    /**
     * 精选位：按 featured.json 里写死的 id 顺序上轮播。
     *
     * 和 [hot] 不同，这里**不做新鲜度加权、不 shuffle、也不限每类一个** —— 策划说先推谁就先推谁。
     * 只挡两种不该占主推位的情况：目录里已经没有这条（远程目录换过），或横幅被判死图。
     * 条目不足 6 个不补热门：精选位宁可少，也不要混进没挑过的 app。
     * 一个都不剩时 [playlist] 自然会回落到 [hot]。
     */
    private fun featured(): List<App> = featuredIds.mapNotNull(Catalog::byId).filter { a ->
        val b = a.art.banner
        b != null && !Images.knownBad(b)
    }

    private fun hot(): List<App> {
        val pool = Catalog.homeFeed.filter { a ->
            val b = a.art.banner
            b != null && a.runsHere && !a.archived && !Images.knownBad(b)
        }
        val ranked = pool.sortedWith(
            compareByDescending<App> { weight(it) }.thenByDescending { it.stars }
        )
        val out = ArrayList<App>(SLOTS)
        val rooms = HashSet<String>(SLOTS)
        for (a in ranked) {
            if (out.size >= SLOTS) break
            if (rooms.add(a.group)) out += a
        }
        /* 房间不够 6 个时放宽：同房间可以补位，别让主推位空着 */
        if (out.size < SLOTS) for (a in ranked) {
            if (out.size >= SLOTS) break
            if (out.none { it.id == a.id }) out += a
        }
        return out.shuffled(Random(seed()))
    }

    /** 近期有发布的往上抬，避免主推常年挂着不更新的项目 */
    private fun weight(a: App): Double {
        val days = runCatching {
            Dates.daysBetween(a.date.take(10), Dates.today()) ?: 9_999L
        }.getOrDefault(9_999L)
        val boost = when {
            days in 0..7 -> 1.4
            days in 8..30 -> 1.2
            else -> 1.0
        }
        return a.stars * boost
    }
}

/**
 * 这个应用能装的那几个 APK。
 *
 * 更新索引里带了包名时只认**本应用自己的包**：一个 Release 可能同时挂多个包名不同的 APK
 * （Aerial TV v2.23 = guard(app.orchard.tv) / lite(app.orchard.tv.lite) / standard），
 * 它们的 abi 全是 any，按 ABI 挑必然挑到别人的包，装上去系统报
 * `INSTALL_FAILED_INVALID_APK: specified package`，用户看到的就是「装完还提示可更新」。
 *
 * 旧包名（[App.pkgAliases]）也算自己人：Aerial 的 lite 是 Android 4.x 专用包，
 * 包名不同但确实是同一个应用的另一个变体。
 *
 * 索引里没带包名（旧格式 / 单包条目）时原样返回，行为不变。
 */
fun apkCandidates(apks: List<Apk>, app: App): List<Apk> {
    if (apks.none { it.pkg != null }) return apks
    val mine = setOf(app.pkg) + app.pkgAliases
    return apks.filter { it.pkg == null || it.pkg in mine }
}

/**
 * 同一个包名有多个 APK 时的偏好。
 *
 * Aerial tv 的 standard 和 guard 是**同一个包名、同一个 versionCode**（180），
 * 只有 versionName 差个 `-guard` 后缀、体积差 145 字节 —— ABI 和体积都区分不出来。
 * 上游说明是「standard 先装，guard 只在 standard 装不上时用」，所以按文件名定优先级：
 * 无后缀（standard / universal）> guard > lite。
 */
internal fun variantRank(a: Apk): Int {
    val n = a.name.lowercase(Locale.ROOT)
    return when {
        "guard" in n -> 1
        "lite" in n -> 2
        else -> 0
    }
}

/** ABI 偏好：本机支持的架构 > universal > any > 其它（保持原来「精确匹配优先」的语义） */
private fun abiRank(abi: String): Int {
    val i = Build.SUPPORTED_ABIS.indexOf(abi)
    return when {
        i >= 0 -> i
        abi == "universal" -> 50
        abi == "any" -> 60
        else -> 99
    }
}

/**
 * 文件名里写死的 API 区间，比如 `BT-v0.9.44-universal-api19-22.apk` → 19..22。
 *
 * 上游习惯把「给老系统单独编的包」直接标在文件名上，而 JSON 里没有对应字段。
 * 只认**双端区间**：单值 `-api21` 语义含糊（是「21 专用」还是「21 起」说不清），
 * 宁可不动它，交给 `maxSdk` 字段去表达。
 */
private val API_RANGE = Regex("""[-_.]api(\d{1,2})-(\d{1,2})(?=[-_.]|$)""", RegexOption.IGNORE_CASE)

private fun apiRangeOf(name: String): IntRange? {
    val m = API_RANGE.find(name) ?: return null
    val lo = m.groupValues[1].toIntOrNull() ?: return null
    val hi = m.groupValues[2].toIntOrNull() ?: return null
    return if (lo <= hi) lo..hi else null
}

fun pickApk(app: App): Apk = chooseApk(app).apk

/**
 * 这台电视能不能装这个应用。UI 的按钮、下载入口和安装前预检共用这一份结论，
 * 避免出现「按钮说能装、下完几十 MB 才被系统告不支持」。
 */
enum class ApkCompat { OK, NEEDS_ANDROID, ANDROID_TOO_NEW, ABI }

/**
 * 预检结果。[apk] 在不可装时仍是当前最优候选（用来显示体积/架构），
 * 但调用方**不得**再下载它。
 */
data class ApkChoice(
    val apk: Apk,
    val compat: ApkCompat = ApkCompat.OK,
    /** NEEDS_ANDROID：应用要求的最低 API */
    val needSdk: Int = 0,
    /** ANDROID_TOO_NEW：这个包支持的最高 API */
    val maxSdk: Int = 0,
)

/** `any` / `universal` / 空值表示不挑架构；其余必须命中本机 ABILIST */
private fun abiFits(abi: String): Boolean =
    abi.isBlank() || abi == "any" || abi == "universal" ||
        Build.SUPPORTED_ABIS.any { it.equals(abi, ignoreCase = true) }

private fun sdkFits(apk: Apk, sdkNow: Int): Boolean {
    val range = apiRangeOf(apk.name)
    return (apk.sdk == 0 || apk.sdk <= sdkNow) &&
        (apk.maxSdk == 0 || apk.maxSdk >= sdkNow) &&
        (range == null || sdkNow in range)
}

private fun bestApk(app: App, pool: List<Apk>): Apk =
    pool.minWithOrNull(
        compareBy(
            { if (it.pkg == null || it.pkg == app.pkg) 0 else 1 },
            { abiRank(it.abi) },
            { variantRank(it) },
            { -it.size },
        )
    ) ?: Apk(name = app.name, abi = "any", url = "", size = 0L)

fun chooseApk(app: App): ApkChoice {
    val pool = apkCandidates(app.apks, app)
    if (pool.isEmpty()) return ApkChoice(Apk(name = app.name, abi = "any", url = "", size = 0L))
    val sdkNow = Build.VERSION.SDK_INT
    /* App.minSdk 是所有变体的下限；它高于本机时，选哪个变体都装不上。
       不能因为某个 APK 自己没写 sdk 就放行 —— catalog 里大量老条目的 APK 都没这个字段。 */
    val appNeed = app.minSdk ?: 0
    if (appNeed > sdkNow) {
        return ApkChoice(bestApk(app, pool), ApkCompat.NEEDS_ANDROID, needSdk = appNeed)
    }
    val sdkOk = pool.filter { sdkFits(it, sdkNow) }
    val fits = sdkOk.filter { abiFits(it.abi) }
    if (fits.isNotEmpty()) return ApkChoice(bestApk(app, fits))
    /* 系统版本够、但没有一个变体支持本机 ABI：报 ABI，别误报成「需要更高 Android」。
       模拟器 x86_64 只有 x86_64 + arm64-v8a，armeabi-v7a 专用的包就落在这里。 */
    if (sdkOk.isNotEmpty()) return ApkChoice(bestApk(app, sdkOk), ApkCompat.ABI)
    /* 系统版本不够：优先说「需要更高」；只有全部是老系统专用包时才说「太新」。 */
    val need = pool.map { it.sdk }.filter { it > sdkNow }.minOrNull()
    if (need != null) return ApkChoice(bestApk(app, pool), ApkCompat.NEEDS_ANDROID, needSdk = need)
    val capped = pool.mapNotNull { a ->
        maxOf(a.maxSdk, apiRangeOf(a.name)?.last ?: 0).takeIf { it in 1 until sdkNow }
    }.minOrNull()
    if (capped != null) {
        return ApkChoice(bestApk(app, pool), ApkCompat.ANDROID_TOO_NEW, maxSdk = capped)
    }
    /* 字段全没写却过滤后不剩（理论上不会发生）：保持旧行为交给系统。 */
    return ApkChoice(bestApk(app, pool))
}

/** 给 UI / 失败弹层用的一句话原因。只在 [ApkChoice.compat] != OK 时调用。 */
fun compatMessage(c: ApkChoice): String = when (c.compat) {
    ApkCompat.OK -> ""
    ApkCompat.NEEDS_ANDROID -> str(
        R.string.err_unsupported_android,
        androidName(c.needSdk), androidName(Build.VERSION.SDK_INT),
    )
    ApkCompat.ANDROID_TOO_NEW -> str(
        R.string.err_unsupported_new,
        androidName(Build.VERSION.SDK_INT), androidName(c.maxSdk),
    )
    ApkCompat.ABI -> str(
        R.string.err_unsupported_abi,
        abiLabel(c.apk.abi),
        Build.SUPPORTED_ABIS.joinToString(" / ") { abiLabel(it) },
    )
}

object L {
    /** 当前语言下的 Resources。语言一换就整个重建，所以别在别处缓存它 */
    lateinit var res: Resources
        private set

    /**
     * 语言版本号。str() 会读它，于是所有在组合里调用 str() 的地方都会在切语言时失效重绘。
     * 只在 [applyLang] 里自增，绝不要放到组合过程中。
     */
    var rev by mutableIntStateOf(0)
        private set

    private lateinit var app: Context
    private var systemLocale: Locale = Locale.getDefault()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        // 进程刚起来时的 getDefault() 就是系统语言，留作「跟随系统」的还原值
        systemLocale = Locale.getDefault()
        apply()
    }

    /** 设置页切语言后调用：重建 Resources、复位 Locale.getDefault()，再自增 rev 通知重绘 */
    fun applyLang() = apply()

    private fun apply() {
        val loc = Langs.locale(Prefs.lang) ?: systemLocale
        Locale.setDefault(loc) // Fmt 里的日期/数字格式化也跟着走
        val cfg = Configuration(app.resources.configuration)
        cfg.setLocale(loc)
        cfg.setLayoutDirection(loc)
        res = app.createConfigurationContext(cfg).resources
        rev++
    }
}

/**
 * 支持的语言表。下标 0 固定是「跟随系统」，其余就是 [Prefs.lang] 能取到的 1..n。
 * 加一门语言：这里追加一行（BCP-47 tag + 对应的 Locale + 母语名），再补一份
 * values-xx/strings.xml，设置页的语言选择会自动多一项，UI 不用改。
 *
 * 这里的顺序只是**下标**顺序，不是设置页的显示顺序（显示顺序见 [Langs.picker]，按语种名排序）。
 * [Prefs.lang] 存的就是这个下标——**只能往后追加**，中间插一行会让老用户存下的数字指向另一种语言。
 *
 * 语言清单与网站（openapk-web/app/lib/locales.ts）一一对应：站点做 SEO 的 13 种语言
 * 就是 App 里可选的全部语言，两边不再各留一套。繁中用 `zh-TW`、
 * 印尼用 `in`（Android 资源限定符的旧码，`values-in` 才是能生效的那个目录名）。
 */
data class Lang(val tag: String, val locale: Locale?, val endonym: String)

object Langs {
    val all: List<Lang> = listOf(
        Lang("system", null, ""),
        Lang("zh-CN", Locale.SIMPLIFIED_CHINESE, "简体中文"),
        Lang("en", Locale.ENGLISH, "English"),
        Lang("zh-TW", Locale.TRADITIONAL_CHINESE, "繁體中文"),
        Lang("es", Locale.forLanguageTag("es-ES"), "Español"),
        Lang("pt-BR", Locale.forLanguageTag("pt-BR"), "Português (Brasil)"),
        Lang("ru", Locale.forLanguageTag("ru-RU"), "Русский"),
        // Android 资源限定符是旧码 `values-in`，但 Locale 用标准 BCP-47 码 `id`；
        // `Locale("in","ID")` 已弃用，系统会把它解析回 values-in
        Lang("id", Locale.forLanguageTag("id-ID"), "Bahasa Indonesia"),
        Lang("hi", Locale.forLanguageTag("hi-IN"), "हिन्दी"),
        Lang("de", Locale.forLanguageTag("de-DE"), "Deutsch"),
        Lang("fr", Locale.forLanguageTag("fr-FR"), "Français"),
        Lang("ja", Locale.forLanguageTag("ja-JP"), "日本語"),
        Lang("ko", Locale.forLanguageTag("ko-KR"), "한국어"),
        Lang("it", Locale.forLanguageTag("it-IT"), "Italiano"),
    )

    /** 弹层实际显示顺序，元素是 [all] 里的**真实下标**，不是位置。
     *
     *  规则只有一条：跟随系统固定第一，其余按语言**英文名**字母序
     *  （Chinese (Simplified) → Chinese (Traditional) → English → French → German → …）。
     *  中文的 C 本来就靠前，简繁中文自然落在最上面，不必为它写特例。
     *
     *  顺序与存储解耦：[Prefs.lang] 存的仍是 [all] 的下标，所以调顺序不会让老用户串语言，
     *  以后加语言也只在下面按字母插一行，`all` 末尾照旧追加。 */
    private val PICKER_TAGS = listOf(
        "system",
        "zh-CN", "zh-TW",                              // Chinese (Simplified) / (Traditional)
        "en",                                          // English
        "fr", "de", "hi", "id", "it", "ja", "ko",      // French → Korean
        "pt-BR", "ru", "es",                           // Portuguese → Spanish
    )

    val picker: List<Int> = run {
        val byTag = all.withIndex().associate { it.value.tag to it.index }
        val ordered = PICKER_TAGS.mapNotNull { byTag[it] }
        // 兜底：加了语言却忘了写进 PICKER_TAGS 时也要显示出来，不能被静默吞掉
        ordered + all.indices.filter { it !in ordered }
    }

    fun locale(i: Int): Locale? = all.getOrNull(i)?.locale

    /** 列表里显示的名字：「跟随系统」跟着当前语言翻译，其余用母语名，任何界面语言下都认得出 */
    fun label(i: Int): String =
        all.getOrNull(i)?.takeIf { it.locale != null }?.endonym ?: str(R.string.lang_system)
}

fun str(id: Int, vararg args: Any): String {
    L.rev // 订阅语言版本号，切语言时整棵文案重算
    return L.res.getString(id, *args)
}

fun strArray(id: Int): List<String> {
    L.rev
    return L.res.getStringArray(id).toList()
}

fun plural(id: Int, n: Int, vararg args: Any): String {
    L.rev
    return L.res.getQuantityString(id, n, *args)
}

private val roomNames = mapOf(
    "Launchers" to R.string.room_launchers, "Screensavers" to R.string.room_screensavers, "VPN & network" to R.string.room_vpn,
    "Streaming" to R.string.room_streaming, "App stores" to R.string.room_stores, "Games" to R.string.room_games,
    "Music" to R.string.room_music, "Video" to R.string.room_video, "Smart home" to R.string.room_home,
    "Video players" to R.string.room_local_players,
    /* 影视组 2026-12-12 重划的二级货架：点播内容 / 直播 / 本地播放 / 媒体库 / 待分类 */
    "Live TV" to R.string.room_live_tv, "Media servers" to R.string.room_media_servers,
    "Unclassified" to R.string.room_unclassified,
    "Photos" to R.string.room_photos, "Reading" to R.string.room_reading, "Learning" to R.string.room_learning,
    "Chat & social" to R.string.room_chat, "AI" to R.string.room_ai, "Browsers" to R.string.room_browsers,
    "Files & downloads" to R.string.room_files, "Tools" to R.string.room_tools, "Other" to R.string.room_other,
)

fun roomName(room: String) = roomNames[room]?.let { str(it) } ?: room

/* ---------------- 一级分类 ----------------
   key 用 ASCII，跟 catalog.json 的 group 字段一一对应；显示名只存在于字符串资源里，
   所以以后加语言只要加一套 values-xx，数据、代码都不用动。 */
val GROUP_KEYS = listOf(
    "video", "photos", "music", "games", "reading", "social",
    "browser", "home", "desktop", "stores", "ai", "system",
)

/** 兜底容器，不做一级磁贴，单独一条入口排在分类页底部 */
const val GROUP_OTHER = "other"

private val groupNames = mapOf(
    "video" to R.string.group_video, "photos" to R.string.group_photos,
    "music" to R.string.group_music, "games" to R.string.group_games,
    "reading" to R.string.group_reading, "social" to R.string.group_social,
    "browser" to R.string.group_browser, "home" to R.string.group_home,
    "desktop" to R.string.group_desktop, "stores" to R.string.group_stores,
    "ai" to R.string.group_ai, "system" to R.string.group_system,
    GROUP_OTHER to R.string.group_other,
)

fun groupName(key: String) = groupNames[key]?.let { str(it) } ?: key

/** 旧数据没有 group 字段时按 room 现算，规则与 tools/reclassify.py 保持一致 */
internal fun groupOfRoom(room: String): String = when (room) {
    "Streaming", "Video", "Live TV", "Media servers", "Video players", "Unclassified" -> "video"
    "Photos" -> "photos"
    "Music" -> "music"
    "Games" -> "games"
    "Reading", "Learning" -> "reading"
    "Chat & social" -> "social"
    "Browsers" -> "browser"
    "Smart home" -> "home"
    "Launchers", "Screensavers" -> "desktop"
    "App stores" -> "stores"
    "AI" -> "ai"
    "Tools", "Files & downloads", "VPN & network" -> "system"
    else -> GROUP_OTHER
}

fun abiLabel(abi: String): String = when (abi) {
    "arm64-v8a" -> str(R.string.abi_arm64)
    "armeabi-v7a" -> str(R.string.abi_arm32)
    "x86_64" -> str(R.string.abi_x86_64)
    "x86" -> "x86"
    else -> abi
}

private val androidNames = mapOf(
    21 to "5", 22 to "5.1", 23 to "6", 24 to "7", 25 to "7.1", 26 to "8", 27 to "8.1", 28 to "9",
    29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15", 36 to "16",
)

fun androidName(sdk: Int) = "Android ${androidNames[sdk] ?: "API $sdk"}"

object Fmt {
    private fun fmt(pattern: Int, d: String) =
        Dates.format(str(pattern), d)
    fun date(d: String) = fmt(R.string.fmt_date, d)
    fun shortDate(d: String) = fmt(R.string.fmt_short_date, d)
    fun monthYear(d: String) = fmt(R.string.fmt_month_year, d)
    fun mb(bytes: Long): String = String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
    fun gb(bytes: Long): String = String.format(Locale.getDefault(), "%.1f GB", bytes / 1_000_000_000.0)
    fun gbNum(bytes: Long): String = String.format(Locale.getDefault(), "%.1f", bytes / 1_000_000_000.0)
    fun count(n: Int): String = NumberFormat.getIntegerInstance(Locale.getDefault()).format(n)
    /** 相对时间：今天 / 昨天 / N 天前；超过 30 天退回短日期 */
    fun ago(d: String): String = runCatching {
        val days = Dates.daysBetween(d.take(10), Dates.today()) ?: 9_999L
        when {
            days <= 0L -> str(R.string.ago_today)
            days == 1L -> str(R.string.ago_yesterday)
            days < 30L -> str(R.string.ago_days, days.toInt())
            else -> shortDate(d)
        }
    }.getOrDefault("")
    fun stars(n: Int): String = if (n >= 1000) String.format(Locale.getDefault(), "%.1fk", n / 1000.0).replace(Regex("[.,]0k$"), "k") else "$n"
}

object Images {
    /* 内存缓存：进程可用堆的 1/8，夹在 32–96 MB（以前固定 32 MB，一屏 16 张 480 宽的横幅
       就占掉一半，翻回上一屏经常要重新解码）。按真实字节数计：RGB_565 每像素 2 字节 */
    private val memory = object : LruCache<String, ImageBitmap>(
        (Runtime.getRuntime().maxMemory() / 8).coerceIn(32L * 1024 * 1024, 96L * 1024 * 1024).toInt(),
    ) {
        override fun sizeOf(key: String, value: ImageBitmap) =
            value.asAndroidBitmap().allocationByteCount
    }
    private val locks = HashMap<String, Mutex>()
    private lateinit var dir: File

    /* UI 正在等网络的请求数。预热协程据此让路：用户翻页时先紧着当前这一屏，
       别让后台预取把代理的带宽和连接数占满 */
    private val inflight = java.util.concurrent.atomic.AtomicInteger(0)
    val busy: Int get() = inflight.get()

    /* 取不到的图（镜像全挂 / 代理返回错误页）。主推位据此把这一项踢掉，别让纯色块占着轮播位 */
    private val bad = HashSet<String>()

    /** 坏图集合变动时 +1，给主推列表当 remember key 用 */
    var epoch by mutableIntStateOf(0)
        private set

    fun knownBad(url: String): Boolean = bad.contains(url)

    private fun mark(url: String, failed: Boolean) {
        synchronized(bad) {
            val changed = if (failed) bad.add(url) else bad.remove(url)
            if (changed) epoch++
        }
    }

    fun init(ctx: Context) { dir = File(ctx.cacheDir, "img").apply { mkdirs() }; trimDisk() }

    fun cached(url: String, maxWidth: Int): ImageBitmap? = memory.get("$maxWidth|$url")

    suspend fun load(url: String, maxWidth: Int): ImageBitmap? {
        val key = "$maxWidth|$url"
        memory.get(key)?.let { return it }
        val lock = synchronized(locks) { locks.getOrPut(url) { Mutex() } }
        val bmp = lock.withLock {
            memory.get(key) ?: withContext(Dispatchers.IO) {
                inflight.incrementAndGet()
                try {
                    runCatching {
                        val file = File(dir, hash(url))
                        // A cached file is keyed by the ORIGINAL url, so switching
                        // download sources never invalidates the image cache.
                        val bitmap = if (file.exists()) { file.setLastModified(System.currentTimeMillis()); decode(file, maxWidth) }
                        else download(url, file, maxWidth)
                        bitmap?.also { memory.put(key, it) }
                    }.getOrNull()
                } finally {
                    inflight.decrementAndGet()
                }
            }
        }
        mark(url, failed = bmp == null)
        return bmp
    }

    /**
     * 列表提前加载：把「马上要滚到」的几张图先下载并解码进内存，用户滑到时直接命中 [memory]。
     * 和 UI 自己的 [load] 共用同一把 url 锁，不会重复下载；但**不计入 [busy]**——
     * 预取不该让后台预热让路，也不该在 UI 上表现成「正在等」。
     * 每个列表一次最多同时 4 张（见 [prefetchLanes]），多的排队；已在内存的直接跳过。
     */
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetchLanes = kotlinx.coroutines.sync.Semaphore(4)
    private val prefetching = java.util.Collections.synchronizedSet(HashSet<String>())

    fun prefetch(urls: List<Pair<String, Int>>) {
        for ((url, w) in urls) {
            val key = "$w|$url"
            if (memory.get(key) != null || knownBad(url) || !prefetching.add(key)) continue
            prefetchScope.launch {
                try {
                    prefetchLanes.acquire()
                    try {
                        val lock = synchronized(locks) { locks.getOrPut(url) { Mutex() } }
                        lock.withLock {
                            if (memory.get(key) == null) runCatching {
                                val file = File(dir, hash(url))
                                val bmp = if (file.exists()) decode(file, w) else download(url, file, w)
                                bmp?.let { memory.put(key, it) }
                            }
                        }
                    } finally { prefetchLanes.release() }
                } finally { prefetching.remove(key) }
            }
        }
    }

    /**
     * 磁盘缓存上限：超过 [DISK_MAX] 就按最久没用（mtime）删到 [DISK_KEEP]。启动时跑一次。
     * 以前从不清理，用久了 cache/img 会一直长；系统空间紧张时整个 cacheDir 被清掉反而更糟。
     */
    private const val DISK_MAX = 200L * 1024 * 1024
    private const val DISK_KEEP = 160L * 1024 * 1024

    fun trimDisk() {
        prefetchScope.launch {
            runCatching {
                val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: return@runCatching
                var total = files.sumOf { it.length() }
                if (total <= DISK_MAX) return@runCatching
                for (f in files.sortedBy { it.lastModified() }) {
                    if (total <= DISK_KEEP) break
                    total -= f.length()
                    f.delete()
                }
            }
        }
    }

    /** 图已经在磁盘上（预热过 / 之前打开过），UI 只需要本地解码 */
    fun onDisk(url: String): Boolean = runCatching { File(dir, hash(url)).exists() }.getOrDefault(false)

    fun bytesOnDisk(url: String): Long = runCatching { File(dir, hash(url)).length() }.getOrDefault(0L)

    /**
     * 预热：只把图落到磁盘，**不解码**。
     *
     * 解码后的位图留在 [memory] 里会挤掉用户正在看的这一屏，而本地解码本身只要几十毫秒，
     * 所以预热做到「文件在盘上」就够了。取不到时**不**标 bad——预热失败多半是临时网络抖动，
     * 标了就会把这张图永久降级成文字，让真正去取的那次再判定。
     */
    suspend fun warm(url: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(dir, hash(url))
        if (file.exists()) return@withContext true
        val lock = synchronized(locks) { locks.getOrPut(url) { Mutex() } }
        var ok = false
        lock.withLock {
            ok = file.exists()
            if (!ok) {
                /* 预热用短超时：catalog 里总有取不到的图，别让一个坏 URL 把整条通道堵上十几秒 */
                for (candidate in Mirror.imageCandidates(url)) {
                    val code = fetch(candidate, file, connectMs = 4_000, readMs = 8_000)
                    if (urlMissing(code)) {
                        if (candidate == url) break else continue
                    }
                    if (code !in 200..299) {
                        Mirror.imageResult(candidate, false)
                        continue
                    }
                    if (probe(file)) {
                        Mirror.imageResult(candidate, true)
                        ok = true
                        break
                    }
                    Mirror.imageResult(candidate, false)
                    file.delete()
                }
                if (!ok) File(file.path + ".part").delete()
            }
        }
        ok
    }

    /** Try each candidate until one yields an actual decodable image. */
    private suspend fun download(url: String, file: File, maxWidth: Int): ImageBitmap? {
        for (candidate in Mirror.imageCandidates(url)) {
            val code = fetch(candidate, file)
            /* 404/410 是这条 URL 本身不存在（坏图），不算通道失败；原链 404 直接放弃，别白试镜像 */
            if (urlMissing(code)) {
                if (candidate == url) break else continue
            }
            if (code !in 200..299) {
                Mirror.imageResult(candidate, false)
                continue
            }
            decode(file, maxWidth)?.let {
                Mirror.imageResult(candidate, true)
                return it
            }
            /* 用 Git LFS 存图的仓库（如 zhashut/goread）：raw.githubusercontent.com 返回的是
               一段 130 字节的指针文本，不是图片。认出来后改到 media.githubusercontent.com 取真图 */
            if (isLfsPointer(file)) {
                file.delete()
                lfsUrl(url)?.let { media ->
                    for (c in Mirror.imageCandidates(media)) {
                        val ccode = fetch(c, file)
                        if (urlMissing(ccode)) {
                            if (c == media) break else continue
                        }
                        if (ccode !in 200..299) {
                            Mirror.imageResult(c, false)
                            continue
                        }
                        decode(file, maxWidth)?.let {
                            Mirror.imageResult(c, true)
                            return it
                        }
                        Mirror.imageResult(c, false)
                        file.delete()
                    }
                }
                break
            }
            // 200 OK but not an image (proxy error page): discard and try the next source.
            Mirror.imageResult(candidate, false)
            file.delete()
        }
        File(file.path + ".part").delete()
        return null
    }

    private fun urlMissing(code: Int) = code == 404 || code == 410

    private fun isLfsPointer(file: File): Boolean = runCatching {
        file.length() in 1..1024 && file.readText().startsWith("version https://git-lfs.github.com/spec/")
    }.getOrDefault(false)

    /** raw.githubusercontent.com/{owner}/{repo}/{ref}/{path} → media.githubusercontent.com/media/{owner}/{repo}/{ref}/{path} */
    private fun lfsUrl(url: String): String? {
        val prefix = "https://raw.githubusercontent.com/"
        if (!url.startsWith(prefix)) return null
        return "https://media.githubusercontent.com/media/" + url.removePrefix(prefix)
    }

    /** 返回 HTTP 状态码；网络异常/超时返回 -1。2xx 时把正文写到 file。失败交给下一个候选。
     *  连接超时压到 4s（原来是 10s）：坏线路会直接黑掉 TCP，白等 10s 才能轮到下一个候选。 */
    private fun fetch(
        url: String,
        file: File,
        connectMs: Int = 4_000,
        readMs: Int = 15_000,
    ): Int = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = connectMs
            readTimeout = readMs
            setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
        }
        try {
            val code = conn.responseCode
            if (code in 200..299) {
                val part = File(file.path + ".part")
                conn.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
                part.renameTo(file)
            }
            code
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(-1)

    /** 只读图片头里的尺寸，用来判断「代理返回的 200 是不是一张真图」，不占内存 */
    private fun probe(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun decode(file: File, maxWidth: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
        /* JPEG 没有透明通道，按 RGB_565 解码省一半内存；PNG / WebP 可能有透明，保持 ARGB */
        val opaque = bounds.outMimeType == "image/jpeg"
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            if (opaque) inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeFile(file.path, opts)?.asImageBitmap()
    }

    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

data class Installed(val versionCode: Long, val versionName: String?, val certs: Set<String>)

object Device {
    var tick by mutableIntStateOf(0)

    private var snapshotTick = -1
    private var snapshot: Map<String, Installed> = emptyMap()

    /* 已装应用快照（2026-12-18 改为后台刷新）：getInstalledPackages(GET_SIGNING_CERTIFICATES) 在电视盒子上
       要 100–300 ms，以前在主线程、每次 tick++ 后第一次读时同步做，「更新全部」装完一个卡一下。
       现在：tick 变了先照旧返回上一份快照，后台线程重查，查完 [ready]++ 触发重组；
       只有第一次（还没有任何快照）才在调用线程同步查一次，保证不会拿到空表 */
    @Volatile private var refreshing = false
    /** 后台快照刷新完成时 +1。读 [all] 的 Composable 用它做 remember key，就能在刷新后重算 */
    var ready by mutableIntStateOf(0)
        private set

    private fun query(ctx: Context): Map<String, Installed> =
        ctx.packageManager.getInstalledPackages(certFlags())
            .associate { it.packageName to Installed(versionCodeOf(it), it.versionName, certs(it)) }

    fun all(ctx: Context): Map<String, Installed> {
        if (snapshotTick == -1) {
            snapshot = query(ctx)
            snapshotTick = tick
            return snapshot
        }
        if (snapshotTick != tick && !refreshing) {
            refreshing = true
            val want = tick
            val app = ctx.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                val fresh = runCatching { query(app) }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (fresh != null) { snapshot = fresh; snapshotTick = want; ready++ }
                    refreshing = false
                }
            }
        }
        return snapshot
    }

    fun installed(ctx: Context, pkg: String): Installed? = all(ctx)[pkg]

    /**
     * 电视上装的是这个应用的**旧包名**（上游换过包名）：返回 `旧包名 to 那一份`。
     * 换包名不能覆盖安装，只能先卸旧再装新，调用方拿这个旧包名去开卸载流程。
     */
    fun staleAs(ctx: Context, a: App): Pair<String, Installed>? {
        if (a.pkgAliases.isEmpty()) return null
        val all = all(ctx)
        for (p in a.pkgAliases) all[p]?.let { return p to it }
        return null
    }

    fun installedAs(ctx: Context, a: App): Installed? =
        (installed(ctx, a.pkg) ?: staleAs(ctx, a)?.second)?.takeIf { i ->
            a.certSha256 == null || i.certs.isEmpty() || a.certSha256 in i.certs || Catalog.sibling(a, i) == null
        }

    /** 电视上这个应用**实际用的包名**：正常是 `a.pkg`，装的是旧版时是那个旧包名。 */
    fun installedPkg(ctx: Context, a: App): String? =
        if (installed(ctx, a.pkg) != null) a.pkg else staleAs(ctx, a)?.first

    /** API 28 起用 GET_SIGNING_CERTIFICATES 拿完整签名历史；23–27 退回 GET_SIGNATURES */
    private fun certFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES

    private fun versionCodeOf(pi: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()

    fun archiveCerts(ctx: Context, file: File): Set<String> =
        ctx.packageManager.getPackageArchiveInfo(file.path, certFlags())
            ?.let { certs(it) }.orEmpty()

    private fun certs(pi: PackageInfo): Set<String> {
        if (Build.VERSION.SDK_INT >= 28) {
            val si = pi.signingInfo ?: return emptySet()
            val all = (si.apkContentsSigners.orEmpty().toList() + si.signingCertificateHistory.orEmpty().toList())
            return all.map { sha256(it.toByteArray()) }.toSet()
        }
        @Suppress("DEPRECATION")
        return pi.signatures?.map { sha256(it.toByteArray()) }?.toSet().orEmpty()
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    fun freeBytes(ctx: Context): Long = StatFs(ctx.filesDir.path).availableBytes
    fun totalBytes(ctx: Context): Long = StatFs(ctx.filesDir.path).totalBytes

    fun cacheDir(ctx: Context) = File(ctx.cacheDir, "apks")
    fun cacheBytes(ctx: Context): Long = cacheDir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
    fun clearCache(ctx: Context) { cacheDir(ctx).listFiles()?.forEach { it.delete() } }
}

object Prefs {
    /* 强调色（accent）已于 2026-12-17 删除：存了 5 种但界面上没有任何地方读它，选哪个都一样。
       旧的 SharedPreferences 键 "accent" 留着不读，无影响。 */

    /* ---------- 静默更新（Android 12+）：更新已装应用时不弹系统确认框，默认开 ---------- */
    var silentUpdate by mutableStateOf(true)
        private set

    /* 低于 Android 12 的系统没有这个能力：开关恒为关，也不接受打开（设置页那一行显示为禁用态） */
    fun useSilentUpdate(on: Boolean) {
        val v = on && silentSupported
        if (v == silentUpdate) return
        silentUpdate = v
        file.edit().putBoolean("silentUpdate", v).apply()
    }

    /** 这台电视的系统支持「免确认更新」吗（Android 12 / API 31 起）。不支持时设置页那一行关闭并禁用 */
    val silentSupported: Boolean get() = Build.VERSION.SDK_INT >= 31

    /* ---------- 特权安装通道（issue #3）：0 自动 / 1 系统 / 2 Root / 3 Shizuku / 4 Dhizuku ----------
       默认自动：设备上有 Root / Dhizuku / Shizuku 就用特权通道静默装，否则完全维持原来的
       系统 PackageInstaller 流程，不打扰没有 root 的普通电视。 */
    const val INSTALL_AUTO = 0
    const val INSTALL_NATIVE = 1
    const val INSTALL_ROOT = 2
    const val INSTALL_SHIZUKU = 3
    const val INSTALL_DHIZUKU = 4
    const val INSTALL_LAST = INSTALL_DHIZUKU

    var installMode by mutableIntStateOf(INSTALL_AUTO)
        private set

    fun useInstallMode(i: Int) {
        val next = i.coerceIn(INSTALL_AUTO, INSTALL_LAST)
        if (next == installMode) return
        installMode = next
        file.edit().putInt("installMode", next).apply()
    }

    /* 背景固定为「动态」（封面色雾）。2026-12-17 去掉了「动态 / 简洁」两档选项，
       旧的 SharedPreferences 键 "wallStyle" 留着不读，无影响。 */

    /* ---------- 搜索历史：最近在前，最多 5 条。只在「选了某个词」或「从结果点进详情」时记，
       逐字母输入的中间态不进历史 ---------- */
    var recents by mutableStateOf<List<String>>(emptyList())
        private set

    private const val RECENT_MAX = 5
    private const val RECENT_SEP = "\u0001"

    fun pushRecent(q: String) {
        val word = q.trim()
        if (word.isEmpty()) return
        val next = (listOf(word) + recents.filter { it != word }).take(RECENT_MAX)
        if (next == recents) return
        recents = next
        file.edit().putString("recents", recents.joinToString(RECENT_SEP)).apply()
    }

    fun clearRecents() {
        if (recents.isEmpty()) return
        recents = emptyList()
        file.edit().putString("recents", "").apply()
    }

    /* ---------- VPN 与网络工具 ----------
       2026-12-15 已去掉「显示 VPN 与网络工具」开关：用户要求目录全部显示，
       不再按内容隐藏。旧的 SharedPreferences 键 showNetTools 留着不读，无影响。 */

    /**
     * 目录整体的合并键，给 UI 的 `remember(...)` 用。
     *
     * `Catalog.visible` 不是 State —— 单靠它不会触发重组。组合期间读这个 State
     * 就能建立订阅；远程目录整体替换后 [Catalog.epoch] +1，`visible` / `homeFeed`
     * 这些派生 getter 的返回值也变了，各处 key 变化重算，搜索结果、分类列表、首页都跟上。
     */
    val filterKey: Int get() = Catalog.epoch

    /* ---------- 分类列表页：排序方式 + 是否隐藏已安装（所有分类共用一份，记住上次的选择） ---------- */
    const val SORT_POPULAR = 0
    const val SORT_RECENT = 1
    const val SORT_NAME = 2
    var roomSort by mutableIntStateOf(SORT_POPULAR)
        private set
    var hideInstalled by mutableStateOf(false)
        private set

    fun useRoomSort(i: Int) {
        val next = i.coerceIn(SORT_POPULAR, SORT_NAME)
        if (next == roomSort) return
        roomSort = next
        file.edit().putInt("roomSort", next).apply()
    }

    fun useHideInstalled(on: Boolean) {
        if (on == hideInstalled) return
        hideInstalled = on
        file.edit().putBoolean("hideInstalled", on).apply()
    }

    /* ---------- 下载源：0 自动 / 1 直连 GitHub / 2 国内镜像（见 Mirror） ---------- */
    const val SOURCE_AUTO = 0
    const val SOURCE_GITHUB = 1
    const val SOURCE_MIRROR = 2

    /** 默认「自动」：非中文系统直连 GitHub，简中系统才走国内镜像 */
    var source by mutableIntStateOf(SOURCE_AUTO)
        private set

    /** 系统语言刚切成简体中文、而当前并没走镜像时置真，由 UI 弹一次询问框 */
    var askMirror by mutableStateOf(false)

    fun useSource(i: Int) {
        val next = i.coerceIn(SOURCE_AUTO, SOURCE_MIRROR)
        if (next == source) return
        source = next
        file.edit().putInt("source", next).apply()
        askMirror = false
    }

    /**
     * 系统语言变更检测，只在 `onCreate` 调一次。
     *
     * manifest 的 `configChanges` 不含 `locale`，所以系统语言一改 Activity 必然重建 —— 不需要
     * 常驻监听，重建路径上比一次「上次见到的语言」就够了。只问「刚切成简中」那一趟：
     * 首次安装没有上一条记录（不弹）；已经走镜像时也不弹（自动档对简中已经生效，手动选了镜像更不必问）。
     */
    fun noteSystemLanguage() {
        val now = Mirror.systemLocale().toLanguageTag()
        val last = file.getString("sysLang", null)
        if (now != last) file.edit().putString("sysLang", now).apply()
        if (last == null || last == now) return
        val wasZh = runCatching { Mirror.isSimplifiedChinese(Locale.forLanguageTag(last)) }.getOrDefault(false)
        if (!wasZh && Mirror.systemIsSimplifiedChinese() && !Mirror.usingMirror()) askMirror = true
    }

    /** 0 跟随电视 / 1 浅色 / 2 深色 / 3 暖夜。新配色追加在末尾，别插在中间 —— 老用户存的是下标 */
    val themes = listOf(
        R.string.theme_match, R.string.theme_light, R.string.theme_dark, R.string.theme_warm,
        R.string.theme_midnight, R.string.theme_forest, R.string.theme_graphite, R.string.theme_paper,
    )
    var theme by mutableIntStateOf(0)
        private set

    /** 界面语言下标，取值见 [Langs.all]：0 跟随系统，1..n 是具体语言 */
    var lang by mutableIntStateOf(0)
        private set

    fun useLang(i: Int) {
        val next = i.coerceIn(Langs.all.indices)
        if (next == lang) return
        lang = next
        file.edit().putInt("lang", lang).apply()
        L.applyLang()
    }

    var systemDark by mutableStateOf(false)

    /** 深色系：深色和暖夜共用同一套「深色分支」逻辑（图片遮罩、反色聚焦、投影），只有色值不同 */
    val dark: Boolean get() = C.dark
    private lateinit var file: android.content.SharedPreferences

    fun init(ctx: Context) {
        file = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        roomSort = file.getInt("roomSort", SORT_POPULAR).coerceIn(SORT_POPULAR, SORT_NAME)
        hideInstalled = file.getBoolean("hideInstalled", false)
        silentUpdate = silentSupported && file.getBoolean("silentUpdate", true)
        installMode = file.getInt("installMode", INSTALL_AUTO).coerceIn(INSTALL_AUTO, INSTALL_LAST)
        theme = file.getInt("theme", 0).coerceIn(themes.indices)
        lang = file.getInt("lang", 0).coerceIn(Langs.all.indices)
        recents = file.getString("recents", "").orEmpty().split(RECENT_SEP).filter { it.isNotBlank() }.take(RECENT_MAX)
        /* 旧版的 mirrorAuto 布尔迁到三档：当时手动关掉的算「直连」，其余交给「自动」按语言重判 */
        source = when {
            file.contains("source") -> file.getInt("source", SOURCE_AUTO)
            file.getBoolean("mirrorAuto", true) -> SOURCE_AUTO
            else -> SOURCE_GITHUB
        }.coerceIn(SOURCE_AUTO, SOURCE_MIRROR)
        heroCursor = file.getInt("heroCursor", 0)
        heroDay = file.getLong("heroDay", 0L)
    }

    fun nextTheme() {
        theme = (theme + 1) % themes.size
        file.edit().putInt("theme", theme).apply()
    }

    /** 设置页的分段控件直接指定配色（1 = 浅色，2 = 深色，3 = 暖夜） */
    fun useTheme(i: Int) {
        theme = i.coerceIn(themes.indices)
        file.edit().putInt("theme", theme).apply()
    }

    /* ---------- 首页主推位的游标：电视盒子一天开关机好几次，每次都从第 1 张开始的话
       后几张永远没有曝光 ---------- */
    var heroCursor by mutableIntStateOf(0)
        private set
    var heroDay by mutableStateOf(0L)
        private set

    fun useHero(i: Int) {
        heroCursor = i
        heroDay = Dates.todayEpochDay()
        file.edit().putInt("heroCursor", heroCursor).putLong("heroDay", heroDay).apply()
    }
}

/**
 * 图片预热。
 *
 * 慢的地方不在渲染而在网络：一张 GitHub raw 的图经代理单次要 300–800ms，进一个分类页要同时取
 * 十几张，于是有 2–4 秒的空白。这里在目录读完后按「最可能先看到的顺序」把图先落到磁盘，
 * 真正显示时只差一次本地解码（几十毫秒）。
 *
 * 三条约束：
 * - **顺序**：主推位 → 首页热门/最近 → 各分类首屏，越可能先看到越靠前；
 * - **让路**：[Images.busy] > 0 说明用户正在等当前这一屏，预热暂停，不抢带宽和连接数；
 * - **预算**：单次启动最多下 [BUDGET] 字节，超了就停，剩下的等真要用时再取。
 *
 * 只写磁盘不解码（见 [Images.warm]），所以不会把内存缓存里用户正在看的图挤掉。
 */
object Warm {
    private const val BUDGET = 96L * 1024 * 1024

    /** 5 条通道：代理单张就要 1–3 秒，3 条太慢；再多会挤到 UI 的请求（靠 [Images.busy] 让路兜底） */
    private const val LANES = 5

    /** 每个分类预热前 40 款（约两屏多）：分类列表一屏 12–15 张，以前只备 18 张，往下滑一屏就要现场下 */
    private const val SCREEN = 40

    private var job: Job? = null

    /** 已装应用的包名（由 UI 在拿到 Context 后传进来）：「我的应用」的图标排在预热队列最前 */
    @Volatile var installedPkgs: Set<String> = emptySet()

    fun start() {
        if (job?.isActive == true) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { drain(queue()) }
    }

    /** 打开某个页面时插队预热一批图（详情页推荐、专题页……），不受启动预算限制，只下磁盘 */
    fun soon(urls: List<String>) {
        if (urls.isEmpty()) return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            urls.distinct().forEach { u -> if (!Images.onDisk(u)) Images.warm(u) }
        }
    }

    /** 预热队列：按「先看到的先下」排，同一张图只排一次（磁盘缓存只按 url 存，与宽度无关） */
    private fun queue(): List<String> {
        val pool = Catalog.visible
        if (pool.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()

        /* 卡片主图：有横幅就横幅（显示的就是它），没有才退到图标 */
        fun card(a: App) {
            (a.art.banner ?: a.art.icon)?.let { out += it }
        }

        /* 首页的横幅和图标都要：横幅取不到（或纯色假图）时卡片会退到 NameCard，那时要图标 */
        fun tile(a: App) {
            a.art.banner?.let { out += it }
            a.art.icon?.let { out += it }
        }

        /* 「我的应用」：已装的那几款最先 —— 这一页每次打开都是同一批，没理由每次现下 */
        val mine = installedPkgs
        if (mine.isNotEmpty()) pool.filter { it.pkg in mine || it.pkgAliases.any { p -> p in mine } }.forEach { card(it) }

        val hero = Hero.playlist()
        hero.forEach { tile(it) }
        /* 专题卡用首位应用的横幅打底、专题页每行还要各自的横幅：都是首屏可见，先落盘 */
        Catalog.topics.forEach { t -> t.resolved().forEach { tile(it) } }
        val heroIds = hero.map { it.id }.toSet()
        /* 首页/分类页实际会显示的几批图都备着：星标前 4（各分类首卡）、
           「最近更新」两种口径、以及「每日发现」——否则预热的是另一批 */
        val home = Catalog.homeFeed
        home.filter { it.id !in heroIds }.sortedByDescending { it.stars }.take(4).forEach { tile(it) }
        /* 索引缓存可能还没读完，只按索引排会漏掉目录那一批 */
        Catalog.recentUpdates().forEach { tile(it) }
        Catalog.dailyPicks(4, heroIds).forEach { tile(it.app) }
        home.sortedByDescending { it.date }.take(5).forEach { tile(it) }

        /* 分类页：按一级分类预热（other 垫底）。
           分两批铺：先把每个分类的首行（6 张）都备好，这样不管点哪个分类，第一行立刻有图；
           再回头补后两行。按分类整块下的话，排在后面的分类要等好几分钟才轮到。 */
        val groups = pool.groupBy { it.group }
            .entries
            .sortedWith(compareBy({ it.key == GROUP_OTHER }, { -it.value.size }))
            .map { (_, all) -> all.sortedByDescending { it.stars }.take(SCREEN) }

        groups.forEach { g -> g.take(6).forEach { card(it) } }
        groups.forEach { g -> g.drop(6).forEach { card(it) } }

        return out.toList()
    }

    private suspend fun drain(urls: List<String>) {
        if (urls.isEmpty()) return
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val spent = java.util.concurrent.atomic.AtomicLong(0L)
        coroutineScope {
            repeat(LANES) {
                launch {
                    while (true) {
                        /* 用户正在翻页：先让当前这一屏取完 */
                        while (Images.busy > 0) delay(260)
                        if (spent.get() >= BUDGET) break
                        val i = next.getAndIncrement()
                        if (i >= urls.size) break
                        val url = urls[i]
                        if (Images.onDisk(url)) continue
                        if (Images.warm(url)) spent.addAndGet(Images.bytesOnDisk(url))
                        /* 每张之间留缝，避免把代理的连接池打满 */
                        delay(60)
                    }
                }
            }
        }
    }
}
