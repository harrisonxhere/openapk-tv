package app.openapk

import android.content.Context
import android.content.res.Resources
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * 下载链路的选择：封面图（raw.githubusercontent.com）与安装包（github.com/…/releases），
 * 以及应用自己的更新索引，三处都从这里取候选地址。
 *
 * 三种模式（设置 → 下载源，见 [Prefs.source]）：
 * - **自动**（默认）：下载/索引按系统语言判断（简体中文走国内镜像，其它直连 GitHub）；
 *   **图片另按当前网络实测直连**（[imageCandidates]）：能直连就原链优先、不通才走公共镜像；
 *   图片候选始终不含自建 `/gh`（2026-12-20 用户定，省 Workers 额度）；
 * - **直连**：永远先试 GitHub 原链，哪怕超时；
 * - **国内镜像**：永远先试镜像，失败再回退原链。
 *
 * 「自动」下载的理由：中文电视盒子多半在国内网络里，直连 GitHub 经常超时或只有几十 KB/s；
 * 而英文系统多半在墙外，绕一层公共代理只会更慢。判断看**系统语言**（[systemLocale]），
 * 不看 App 内语言 —— 界面被设成中文不代表这台机器在国内。
 *
 * 只有传输路径变。APK 字节、catalog.json 与 [Installer.checkSignature] 的证书指纹都不动，
 * 所以一个坏心眼的镜像无法变成一次静默安装。
 *
 * 2026-11-14 在国内网络无代理实测：
 *   gh-proxy.com .... 200 on raw, 206 on release APK, ~174 KB/s for 1 MB
 *   ghproxy.net ..... 200 on raw, 206 on release APK,  ~96 KB/s for 1 MB
 *   cdn.jsdelivr.net / raw.gitmirror.com ... unreachable
 * 公共代理来去无常，所以留不止一个，并且永远把原链放最后兜底。
 *
 * 2026-11-30 复测（同一线路、同一个 30 MB Release）：
 *   gh-proxy.com 单流 124 KB/s，4 路 568 KB/s，16 路 1.87 MB/s，而本机带宽基线是 15.5 MB/s
 *     —— 慢的是**单个连接**，不是镜像总出口；
 *   ghproxy.net 已基本不可用（0.7 KB/s），直连 GitHub 20 s 拿不到一个字节。
 * 所以真正提速度的是 [Installer] 的 Range 分片并行，换镜像只能救「不可达」，救不了「慢」。
 */
object Mirror {
    private const val GITHUB = "https://github.com/"
    private const val RAW = "https://raw.githubusercontent.com/"
    /** Git LFS 文件的真实地址（raw 那边只给一段指针文本，见 Images.download 的 LFS 兜底） */
    private const val MEDIA = "https://media.githubusercontent.com/"
    /** 自建 GitHub 中转，挂在本项目网站域名下（web 项目 workers/relay.ts 的 /gh/ 前缀）。
     *  走 Cloudflare 自有域名，不依赖公共代理的运营状态；转发 Range / gzip 原样字节，
     *  已实测 APK 206 分片与 catalog.json.gz 验签均正常。
     *  **2026-12-19 用户定：固定放候选末尾当兜底**——公共镜像都不行了才轮到我们，
     *  哪怕下载成功也不按评分前移（自建 relay 有 Workers 免费额度，省着用）。
     *  **2026-12-20 用户定：可被远程配置覆盖**——见 [MirrorConfig]，万一这个域名将来要换
     *  （被墙/被滥用封锁/迁移），不用发版就能切，默认值仍是这个硬编码地址。 */
    private const val RELAY_DEFAULT = "https://openapktv.com/gh/"
    private var RELAY = RELAY_DEFAULT

    /** 镜像站点。**顺序不再是死的**：每次下载后按实测速度×成功率重排（见 [score]），
     *  连续失败的源进冷却（见 [cooling]）。下面的静态顺序只是**冷启动无数据**时的初始排位。
     *
     *  2026-12-03 全量实测（同一台机器、同一时刻；16 MB 大文件测分片，3.4 MB 整包测完整性）：
     *
     *  | 源 | 大文件分片 | 整包单流 | 结论 |
     *  |---|---|---|---|
     *  | gh-proxy.org | 3.45 MB/s | 2.5 s，SHA 正确 | 全场景可用 |
     *  | gh.ddlc.top | 5.49 MB/s | 60 s 只下 2.5 MB，卡死 | 仅分片可用 |
     *  | ghproxy.imciel.com | 2.72 MB/s | 60 s 0 字节 | 仅分片可用 |
     *  | gh-proxy.com | 85 KB/s，常假 206 | 慢 | 最后兜底 |
     *
     *  2026-12-13 本机 8 路 Range 实测：自建 RELAY 1.36 MB/s > gh-proxy.org 0.85 MB/s。
     *  **2026-12-19 起 RELAY 固定排最后兜底**：不参与 [score] 动态排序，成功也不前移
     *  （见 [ordered]，仅 APK 下载用）。
     *  **2026-12-20 起图片候选彻底不含 RELAY**：图片只用公共镜像，公网全挂则原链兜底，
     *  把自建中转的 Workers 额度全留给下载（见 [imageCandidates]）。
     *
     *  其余 20 多个常见域名（ghfast.top / github.moeyy.xyz / hub.gitmirror.com /
     *  ghproxy.cc / gh.llkk.cc / ghps.cc / ghproxy.cn / 7ed.net …）当天全部超时或返回错误页，
     *  列进来只会让每次下载白等一轮连接超时，所以不放。
     *
     *  **「仅分片可用」的源放在这里仍然有价值**：分片走 Range，正好是它们快的路径；
     *  但一旦看门狗判定假 Range，不能在同源退回单流（那会卡满 60 s）。所以
     *  `Installer.download` 在分片失败时**直接换下一个源**，不在同源重试单流。
     *
     *  2026-12-20 第二轮批量实测（68 个候选先筛 raw+64KB Range，存活者再测 2MB 处 4×512KB
     *  Range 两轮 + raw/前 64KB SHA-256 交叉核对；直连 KB/s）：
     *  | 源 | 4 路两轮 | | 源 | 4 路两轮 |
     *  | gh.inkchills.cn | 270 / 372 | | xsadwsd.kdns.fr | 269 / 255 |
     *  | git.669966.xyz | 245 / 335 | | jiashu.1win.eu.org | 260 / 283 |
     *  | gh.catmak.name | 240 / 365 | | cdn.gh-proxy.org | 229 / 240 |
     *  | gh.3w.pm | 245 / 313 | | cdn.akaere.online | 274 / 301（HEAD 无 Content-Length）|
     *  | gh-proxy.org（原有） | 159 / 165 |
     *  raw 图标与 jsDelivr 参考字节一致；新的 7 个全部收进下表，静态顺序按实测从快到慢。
     *  当天不可用/过慢未收：ghfast.top（DNS 失败/502）、ghfile.geekertao.top、cors.isteed.cc、
     *  gh.felicity.ac.cn、down.mxw.xx.kg、gitproxy.mrhjx.cn、gh.idayer.com（429）、
     *  ghproxy.net、gh.llkk.cc、raw.githack.com、ghproxy.com（超时）、gh.monlor.com（复测断流）、
     *  github.tbap.top（94 KB/s 且不完整）、gh.dpik.top（142–153 KB/s）、tvv.tw（73–85 KB/s）。
     *  另 gh.ddlc.top（429）与 ghproxy.imciel.com（APK 403）这两天已不可用，降到最后保留观察。
     *
     *  注意：公共反代没有 SLA，今天的排序下周可能就反了。新增站点加之前先按上表那样
     *  实测「分片 + 整包 + 哈希」三项，只测小文件容易被缓存骗。
     *  动态排序会自己把快的顶上来，静态顺序只需保证冷启动第一枪别打太偏。 */
    /** **2026-12-20 用户定：可被远程配置覆盖**——见 [MirrorConfig.apply]。远程拉取失败或
     *  未联网时，这份硬编码列表就是唯一来源，所以永远保留、永远不清空。 */
    private val defaultProxies = listOf(
        "https://gh.inkchills.cn/",
        "https://git.669966.xyz/",
        "https://gh.catmak.name/",
        "https://xsadwsd.kdns.fr/",
        "https://jiashu.1win.eu.org/",
        "https://gh.3w.pm/",
        "https://cdn.gh-proxy.org/",
        "https://gh-proxy.org/",
        "https://cdn.akaere.online/",
        "https://gh-proxy.com/",
        "https://gh.ddlc.top/",
        "https://ghproxy.imciel.com/",
        RELAY_DEFAULT,
    )
    private var proxies = defaultProxies

    private fun githubHosted(url: String) = url.startsWith(GITHUB) || url.startsWith(RAW) || url.startsWith(MEDIA)

    /**
     * 系统语言。**不能用 `Locale.getDefault()`**：`L.apply()` 会把进程默认 Locale 改成 App 选择的
     * 语言，之后 `getDefault()` 返回的是界面语言而不是系统语言；而且语言变化时 Activity 会重建，
     * 进程通常还活着，读到的仍是旧值。`Resources.getSystem()` 的 configuration 才是系统全局的那一份。
     */
    fun systemLocale(): Locale = runCatching {
        Resources.getSystem().configuration.locales[0]
    }.getOrNull() ?: Locale.getDefault()

    /** 简体中文：语言是 zh，且不是港澳台（zh-HK/TW/MO 用繁体，它们的网络位置与语言无关，保持直连） */
    fun isSimplifiedChinese(locale: Locale): Boolean =
        locale.language.equals("zh", ignoreCase = true) &&
            locale.country.uppercase() !in setOf("TW", "HK", "MO")

    fun systemIsSimplifiedChinese(): Boolean = isSimplifiedChinese(systemLocale())

    /**
     * 当前是否真的在走镜像。手动两档是用户钉死的结果；自动档 2026-12-20 起不再按系统语言猜，
     * 而是复用图片的直连探测结果（[probeFresh]）：DNS/TCP 到 raw 通就是直连，不通才走镜像。
     * 探测还没跑完时（冷启动头几秒）按语言兜底一次，探测落地后自动切到实测口径。
     */
    fun usingMirror(): Boolean = when (Prefs.source) {
        Prefs.SOURCE_GITHUB -> false
        Prefs.SOURCE_MIRROR -> true
        else -> probeFresh()?.not() ?: systemIsSimplifiedChinese()
    }

    /** 候选顺序：mirrors first (when in use), original URL last.
     *
     *  顺序按 [score] 动态排：实测速度 × 成功率。公共反代的速度今天和下周能差一个数量级，
     *  每次都从静态第一名重试等于让用户白等一轮超时。每次下载结束把速度/成败写进统计，
     *  下次直接把快的源顶到前面 —— 不需要人工干预，也不用发版改静态顺序。
     *  连续失败的源进 [cooling] 冷却，避免死磕已经挂掉的镜像。
     *
     *  2026-12-20：自动档改按实测直连（[usingMirror]），不再按系统语言猜网络位置。
     *  **2026-12-20 修正**：自动档直连不通时必须能回退镜像 —— 探测端点只是
     *  `raw.githubusercontent.com`（图片），而 APK 走 `github.com/.../releases`；
     *  常见「raw 通、github.com 被墙/超时」的网络里，只给原链一个候选会让下载
     *  在 8 s 连接超时后直接失败（模拟器实测 Animeko：`candidates=1 first=github.com`）。
     *  现在自动档顺序 = 原链 → ordered() 全部镜像 → RELAY → 原链最后（实际已试过，
     *  只为保持结构一致）；「直连」档仍钉死只给原链（用户明确选的）。 */
    fun candidates(url: String): List<String> {
        if (!githubHosted(url)) return listOf(url)
        val mirror = usingMirror()
        val out = when {
            mirror -> ordered().map { it + url } + url
            Prefs.source == Prefs.SOURCE_GITHUB -> listOf(url)
            else -> listOf(url) + ordered().map { it + url }
        }
        if (BuildConfig.DEBUG && githubHosted(url)) {
            Log.i(TAG, "download route mirror=$mirror probe=${probeFresh()} lang=${systemIsSimplifiedChinese()} " +
                "candidates=${out.size} first=${out.first().take(60)}")
        }
        return out
    }

    /**
     * 直查（[DirectCheck] 的网页端点）专用候选：当前档位/探测只决定**优先顺序**，失败后仍回退
     * 全部镜像（含自建 RELAY）再到原链。直查只发几 KB 请求，失败可承受；
     * 常见「raw HEAD 探测通、github.com 网页端点却不稳/被拦」的网络需要这层回退。
     * （2026-12-20 起自动档下载也带回退，直连档仍只给原链；直接复用 [candidates] 的结果即可。）
     */
    fun candidatesWithFallback(url: String): List<String> {
        if (!githubHosted(url)) return listOf(url)
        return (candidates(url) + ordered().map { it + url } + url).distinct()
    }

    /* ---------------- 线路统计 / 评分 / 冷却 ---------------- */

    private const val PREFS = "mirror"
    /** 每源统计：base|ok次数|成功累计bps|fail次数|连续失败次数|上次失败时间戳。
     *  bps 用累计值，score 里取均值；时间戳用于指数退避。 */
    private const val KEY_STATS = "stats_v1"
    private const val SEP = "\u0001"

    /* 冷却参数：连续失败达到 [COOL_STREAK] 次起，退避 5min × 2^(n-2)，封顶 30min。
       与 release-downloader 的 route_cooling 同口径：连挂两次才冷却，单次抖动不罚。 */
    private const val COOL_STREAK = 2
    private const val COOL_BASE_MS = 5 * 60 * 1000L
    private const val COOL_MAX_MS = 30 * 60 * 1000L

    /** 一条线路的累计表现。**纯数据类**，评分/冷却在伴生对象里做成可单测的纯函数。 */
    private data class Stat(
        val ok: Int = 0, val sumBps: Double = 0.0,
        val fail: Int = 0, val streak: Int = 0, val lastFail: Long = 0L,
    ) {
        fun serialize(): String =
            listOf(ok, sumBps.toLong(), fail, streak, lastFail).joinToString("|")

        companion object {
            fun parse(s: String): Stat? = runCatching {
                val p = s.split("|")
                if (p.size != 5) return null
                Stat(p[0].toInt(), p[1].toLong().toDouble(), p[2].toInt(), p[3].toInt(), p[4].toLong())
            }.getOrNull()
        }
    }

    /** 评分纯函数：速度 × (0.25 + 0.75×成功率)。无历史返回 -1，排在有数据的后面。
     *  成功率打折很重要：一个偶尔极快但经常挂的源，不该仅凭峰值速度霸占第一。 */
    internal fun score(ok: Int, sumBps: Double, fail: Int): Double {
        val uses = ok + fail
        if (uses == 0) return -1.0
        val bps = if (ok > 0) sumBps / ok else 0.0
        val rate = ok.toDouble() / uses
        return bps * (0.25 + 0.75 * rate)
    }

    /** 冷却纯函数：连续失败 ≥2 次后指数退避，返回 true 表示这次先跳过。
     *  成功会把 streak 清零（见 [recordOk]），所以冷却是临时的，不是永久拉黑。 */
    internal fun cooling(streak: Int, lastFail: Long, now: Long): Boolean {
        if (streak < COOL_STREAK) return false
        val shift = (streak - COOL_STREAK).coerceAtMost(6)   // 防溢出
        val backoff = (COOL_BASE_MS shl shift).coerceAtMost(COOL_MAX_MS)
        return now - lastFail < backoff
    }

    @Volatile private var appCtx: Context? = null
    @Volatile private var stats: Map<String, Stat> = emptyMap()
    @Volatile private var loggedOrder = false
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 在 Application/Activity 启动时调一次，之后 [candidates] 就能读到统计值 */
    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        /* 远程镜像配置：先读本地缓存（离线也能用上次拉到的列表），联网刷新见 [refresh]。
           必须在下面解析 stats 之前调用，stats 的 key 校验要用当前 proxies 列表。 */
        MirrorConfig.loadCache(c)
        /* 2026-12-20：下载也按实测直连判线路，启动时预热一次探测，
           免得冷启动头几秒下载只能按语言兜底。图片首屏本来也会单飞探测，这里有缓存不会重复打。 */
        probeScope.launch { directReachable() }
        val raw = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATS, "") ?: ""
        stats = raw.split(SEP).mapNotNull { line ->
            val cut = line.indexOf('=')
            if (cut <= 0) null else {
                val base = line.substring(0, cut)
                if (base in proxies) Stat.parse(line.substring(cut + 1))?.let { base to it } else null
            }
        }.toMap()
    }

    private fun saveStats() {
        val raw = stats.entries.sortedBy { it.key }.joinToString(SEP) { "${it.key}=${it.value.serialize()}" }
        appCtx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_STATS, raw)?.apply()
    }

    /**
     * 远程镜像候选配置：候选域名表从硬编码改为可远程更新的 `mirrors.json`，换一批代理站
     * 不用再发版。托管在本项目自己的域名下（见 [openapk-web] 的 `workers/app.ts`
     * `/mirrors.json` 路由），**不托管在 GitHub 上** —— 这份名单本来就是给「GitHub 连不上
     * 时」用的后备候选，若配置本身也要经 GitHub 才能拉到，就成了鸡生蛋蛋生鸡。
     *
     * 请求方式完全照搬 [UpdateIndex] 的节流模型：ETag 条件请求 + 本地文件缓存 + 启动延迟
     * 联网。区别是这里**不经过 [Mirror.candidates]**（target 本身不是 GitHub 域名，直连
     * `openapktv.com`，走正常 CDN 路径，不需要走镜像选择）。
     *
     * 远程彻底失败或未配置地址时，[proxies]/[RELAY] 保持硬编码默认值，不会变得比没有
     * 这个功能更差。
     */
    private object MirrorConfig {
        /** 构建期配置的远程地址；留空＝功能关闭，不发任何请求（和 [UpdateIndex] 同款开关）。 */
        private val url: String get() = BuildConfig.MIRRORS_URL.trim()
        private val enabled: Boolean get() = url.isNotEmpty()

        /** 候选数量上限：防止被污染的配置塞进几百个域名，让每次下载都要走一轮超时。 */
        private const val MAX_PROXIES = 24

        private lateinit var file: java.io.File
        private lateinit var etagFile: java.io.File
        private val lock = Mutex()

        private fun initFiles(ctx: Context) {
            val dir = java.io.File(ctx.filesDir, "mirror-config").apply { mkdirs() }
            file = java.io.File(dir, "mirrors.json")
            etagFile = java.io.File(dir, "etag")
        }

        /** 冷启动读本地缓存，不联网。格式校验不通过（被污染/损坏）就当没有缓存，保持默认值。 */
        fun loadCache(ctx: Context) {
            initFiles(ctx)
            if (!file.isFile) return
            runCatching { apply(file.readText()) }
        }

        /** 首帧之后联网拉取一次；失败静默，下次启动再试（和 [UpdateIndex.refresh] 同一节奏）。 */
        suspend fun refresh(delayMs: Long = 4_000) {
            if (!enabled) return
            delay(delayMs)
            withContext(Dispatchers.IO) { runCatching { sync() }.onFailure { } }
        }

        private suspend fun sync() = lock.withLock {
            val etag = runCatching { etagFile.readText().trim() }.getOrNull().orEmpty()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
                if (etag.isNotEmpty()) setRequestProperty("If-None-Match", etag)
            }
            try {
                if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) return@withLock
                if (conn.responseCode !in 200..299) return@withLock
                val text = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                apply(text)
                file.writeText(text)
                conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { etagFile.writeText(it) }
            } finally {
                conn.disconnect()
            }
        }

        /** 校验 + 落地：域名格式必须是 `https://` 开头、`/` 结尾（和 [proxies] 里手填的格式一致），
         *  数量超限截断，空列表视为无效（不能让一次坏响应把候选表清空）。
         *  RELAY 字段可选；缺省时保留当前值（默认是硬编码地址），不因为远程配置没带这个字段就清空。 */
        private fun apply(text: String) {
            val root = JSONObject(text)
            val arr = root.optJSONArray("proxies") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.startsWith("https://") && v.endsWith("/")) add(v)
                    if (size >= MAX_PROXIES) break
                }
            }
            val relay = root.optString("relay").trim().takeIf { it.startsWith("https://") && it.endsWith("/") }
            if (list.isEmpty()) return   // 格式不对/空名单：不采用，保留原值
            relay?.let { RELAY = it }
            // relay 必须在候选表里兜底；远程没单独给 relay 字段时沿用当前 RELAY（可能还是默认值）
            proxies = if (list.contains(RELAY)) list else list + RELAY
        }
    }

    /** 供 [MainActivity] 在首帧之后调用：联网刷新镜像候选配置。 */
    suspend fun refreshConfig() = MirrorConfig.refresh()

    /* ---------------- 下载前并行探测（TTFB 选路）---------------- */

    /** 只探前 N 个候选：候选池可能有十几个，全探一遍的开销会超过它要节省的时间；
     *  前面几名已经是历史评分 / 静态顺序排过一轮的，真正值得「现在哪个更快」这个问题的
     *  也就是这几个。 */
    private const val PROBE_REORDER_TOP_N = 6

    /** 单个探针的连接超时：比正式下载的 8 s 短很多——这只是比大小，不是真的要连上去
     *  传数据，很慢的源早点判负即可，别让一个烂源拖累整体探测耗时。 */
    private const val PROBE_REORDER_TIMEOUT_MS = 3_000

    /** 整轮探测的硬上限：所有探针都挂了/都很慢时，不能让「选路」本身比「不选路」还慢。
     *  并行发出，等的是最慢那个探针，而不是总和，所以这个值略大于单探针超时即可。 */
    private const val PROBE_REORDER_BUDGET_MS = 3_500L

    /**
     * 下载前对候选池做一次并行 TTFB（首字节时间）探测，按「现在谁握手最快」重排前
     * [PROBE_REORDER_TOP_N] 名，其余候选顺序不变地接在后面。
     *
     * 和 [ordered] 的历史评分是两层不同的信号，互不冲突：评分回答的是「这个源通常表现
     * 如何」（分钟到天级别的统计），这里回答的是「这一刻它握手快不快」（当次连接的实况）。
     * 评分决定进入探测范围的候选是谁，探测只决定这几个候选**这一次**的先后。
     *
     * 探测失败是正常情况（候选本来就有一堆会超时的公共代理），只影响排序质量，不影响
     * 正确性——即使全部探测失败，也原样返回输入顺序，后面 `fetchApk` 的候选轮询逻辑
     * 完全不知道、也不需要知道这一步发生过。
     *
     * 只用一个原链（githubHosted 判断为真的 URL）就不探测，直接原样返回——没有「选」
     * 的必要。
     *
     * 注意：[probeTtfbMs] 内部是同步阻塞的 `HttpURLConnection` 调用，`withTimeout` 到期后
     * 只会让这个函数本身提前返回、不再等那些慢探针——被取消的探针协程背后的线程仍会
     * 阻塞到自己的 connect/read 超时（最多 [PROBE_REORDER_TIMEOUT_MS]）才真正释放，
     * 不会内存泄漏或无限挂起，只是会在后台再占用线程池几百毫秒，属于可接受的代价。
     */
    suspend fun probeReorder(candidates: List<String>): List<String> {
        if (candidates.size <= 1) return candidates
        val head = candidates.take(PROBE_REORDER_TOP_N)
        val tail = candidates.drop(PROBE_REORDER_TOP_N)
        val ranked = withContext(Dispatchers.IO) {
            runCatching {
                withTimeout(PROBE_REORDER_BUDGET_MS) {
                    head.map { c -> async { c to probeTtfbMs(c) } }.awaitAll()
                }
            }.getOrNull()
        } ?: return candidates   // 整轮超预算或其他异常：别折腾，原样返回
        // null（探测失败/超时）排最后，但保持原有相对顺序——不能让「测不出来」等价于「最快」
        val reordered = ranked
            .sortedBy { it.second ?: Long.MAX_VALUE }
            .map { it.first }
        if (BuildConfig.DEBUG) Log.i(
            TAG, "probe reorder: " + ranked.joinToString(" | ") {
                "${hostOfQuiet(it.first)}=${it.second?.let { ms -> "${ms}ms" } ?: "x"}"
            },
        )
        return reordered + tail
    }

    private fun hostOfQuiet(url: String): String = runCatching { java.net.URI(url).host ?: url }.getOrDefault(url)

    /** 单个候选的 TTFB：HEAD 请求，只测连接到收到响应头的耗时，不读响应体、不关心内容。
     *  失败/超时统一返回 null，调用方把 null 排到最后，不抛异常打断其他探针。 */
    private fun probeTtfbMs(url: String): Long? = runCatching {
        val t0 = System.currentTimeMillis()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            connectTimeout = PROBE_REORDER_TIMEOUT_MS
            readTimeout = PROBE_REORDER_TIMEOUT_MS
            setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
        }
        try {
            val code = conn.responseCode   // 触发实际请求；到这里响应头已经收到
            if (code in 200..299 || code == 206) System.currentTimeMillis() - t0 else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /** 按 score 降序排；无数据（-1）保持静态顺序；冷却中的源提到最后但不清空。
     *  **RELAY（我们自己的 /gh）永远固定最后兜底**：不参与评分排序、成功也不前移，
     *  其他公共镜像全试完才轮到它。原链永远在它之后（[candidates] 里追加）。 */
    private fun ordered(): List<String> {
        val now = System.currentTimeMillis()
        val withData = mutableListOf<Pair<String, Double>>()
        val noData = mutableListOf<String>()
        val cooled = mutableListOf<String>()
        for (base in proxies) {
            if (base == RELAY) continue          /* 固定末尾，见下方 out + RELAY */
            val s = stats[base]
            when {
                s == null || s.ok + s.fail == 0 -> noData += base
                cooling(s.streak, s.lastFail, now) -> cooled += base
                else -> withData += base to score(s.ok, s.sumBps, s.fail)
            }
        }
        val out = withData.sortedByDescending { it.second }.map { it.first } + noData + cooled + RELAY
        if (!loggedOrder) {
            loggedOrder = true
            android.util.Log.i(
                "Mirror", "score order: ${withData.sortedByDescending { it.second }} " +
                    "noData=$noData cooled=$cooled",
            )
        }
        return out
    }

    /** 记录一次成功：bps 是**本次整包平均字节/秒**（由 Installer 传进来）。
     *  只认 [proxies] 里的 base，原链直连不记（原链没有中转层，不参与评分）。 */
    fun recordOk(candidate: String, bps: Double) {
        val base = proxies.firstOrNull { candidate.startsWith(it) } ?: return
        val old = stats[base] ?: Stat()
        stats = stats + (base to old.copy(
            ok = old.ok + 1, sumBps = old.sumBps + bps.coerceAtLeast(0.0), streak = 0,
        ))
        saveStats()
    }

    /** 记录一次失败：连续失败次数 +1，供 [cooling] 判定。取消下载不算失败（调用方保证不调）。 */
    fun recordFail(candidate: String) {
        val base = proxies.firstOrNull { candidate.startsWith(it) } ?: return
        val old = stats[base] ?: Stat()
        val streak = old.streak + 1
        stats = stats + (base to old.copy(fail = old.fail + 1, streak = streak, lastFail = System.currentTimeMillis()))
        saveStats()
    }

    /* ---------------- 图片专用：按网络环境自适应（2026-12-19） ---------------- */

    private const val TAG = "Mirror"
    private const val JSDELIVR = "https://cdn.jsdelivr.net/gh/"
    /** 探测直连用的极小文件（仓库 README，几百字节） */
    private const val PROBE_URL = "https://raw.githubusercontent.com/harrisonxhere/openapk-tv/main/README.md"
    private const val PROBE_TTL_MS = 30 * 60 * 1000L

    private const val KIND_DIRECT = "direct"
    private const val KIND_JSDELIVR = "jsdelivr"
    private const val KIND_MIRROR = "mirror"
    private const val KIND_RELAY = "relay"

    private data class Health(val streak: Int = 0, val lastFail: Long = 0L)
    @Volatile private var imgHealth: Map<String, Health> = emptyMap()

    private val probeLock = Mutex()
    @Volatile private var probeOk: Boolean? = null
    @Volatile private var probeAt: Long = 0L
    @Volatile private var probeNet: String = ""

    /** raw.githubusercontent.com/owner/repo/{ref}/path → cdn.jsdelivr.net/gh/owner/repo@ref/path。
     *  ref 带 `/` 时会切错，但地址查不到自然会落到下一个候选；只对 raw 路径有意义。 */
    internal fun jsdelivrUrl(url: String): String? {
        if (!url.startsWith(RAW)) return null
        val p = url.removePrefix(RAW).split("/", limit = 4)
        if (p.size < 4 || p.any { it.isEmpty() }) return null
        return "$JSDELIVR${p[0]}/${p[1]}@${p[2]}/${p[3]}"
    }

    private fun netKey(): String = runCatching {
        val cm = appCtx?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return ""
        val net = cm.activeNetwork ?: return "none"
        val caps = cm.getNetworkCapabilities(net)
        "${net.hashCode()}|${caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true}|" +
            "${caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true}|" +
            "${caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true}|" +
            "${caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true}"
    }.getOrDefault("")

    /**
     * 同步读取直连探测结果，供 [usingMirror] 在同步上下文里用。
     * 探测没跑完 / 缓存过期 / 换了网络都返回 null，调用方按语言兜底。
     */
    private fun probeFresh(): Boolean? {
        val ok = probeOk ?: return null
        val now = System.currentTimeMillis()
        return if (netKey() == probeNet && now - probeAt < PROBE_TTL_MS) ok else null
    }

    /** 直连 raw 探测：单飞（首屏并发几十张图只测一次），结果缓存 30 分钟，换网络立即失效。 */
    private suspend fun directReachable(): Boolean = withContext(Dispatchers.IO) {
        val key = netKey()
        val now = System.currentTimeMillis()
        probeOk?.let { if (key == probeNet && now - probeAt < PROBE_TTL_MS) return@withContext it }
        probeLock.withLock {
            val t = System.currentTimeMillis()
            probeOk?.let { if (key == probeNet && t - probeAt < PROBE_TTL_MS) return@withContext it }
            val ok = runCatching {
                val conn = (URL(PROBE_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    connectTimeout = 1_500
                    readTimeout = 3_000
                    setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
                }
                try { conn.responseCode in 200..299 } finally { conn.disconnect() }
            }.getOrDefault(false)
            probeOk = ok
            probeAt = System.currentTimeMillis()
            probeNet = key
            Log.i(TAG, "direct probe=$ok net=$key (images + downloads)")
            ok
        }
    }

    private fun imageKind(candidate: String): String? = when {
        candidate.startsWith(RELAY) -> KIND_RELAY
        candidate.startsWith(JSDELIVR) -> KIND_JSDELIVR
        candidate.startsWith(RAW) || candidate.startsWith(GITHUB) || candidate.startsWith(MEDIA) -> KIND_DIRECT
        proxies.any { candidate.startsWith(it) } -> KIND_MIRROR
        else -> null   // 非 GitHub 图（如 art.openapktv.com 直出）不参与通道健康统计
    }

    /** 图片候选结果回传：成功清连败；失败连败 +1，由 [cooling] 决定临时降级。仅存内存。 */
    fun imageResult(candidate: String, ok: Boolean) {
        val kind = imageKind(candidate) ?: return
        val old = imgHealth[kind] ?: Health()
        val next = if (ok) old.copy(streak = 0)
        else Health(streak = old.streak + 1, lastFail = System.currentTimeMillis())
        imgHealth = imgHealth + (kind to next)
        if (BuildConfig.DEBUG && !ok) Log.d(TAG, "image fail $kind streak=${next.streak} ${candidate.take(76)}")
    }

    /**
     * 图片专用候选（[candidates] 仍只给 APK 下载 / 更新索引，顺序不受影响）。
     * **任何档位都不含自建 `/gh`**（2026-12-20 用户定）：图片只用 GitHub 原链 + 公共镜像，
     * 自建中转的 Workers 额度全留给下载。
     *
     * 自动档不再只看系统语言，而是**实测当前网络能否直连 GitHub**（30 分钟缓存、换网失效）：
     * - 能直连：原链 → jsDelivr → 公共镜像；
     * - 不能直连：jsDelivr → 公共镜像 → 原链兜底。
     * 「直连」「国内镜像」两档保持原来的语义：钉死对应路径，不探测；
     * 「国内镜像」档同样过滤掉 RELAY（[ordered] 末尾那一项）。
     */
    suspend fun imageCandidates(url: String): List<String> {
        if (!githubHosted(url)) return listOf(url)
        return when (Prefs.source) {
            Prefs.SOURCE_GITHUB -> listOf(url)
            Prefs.SOURCE_MIRROR -> ordered().filter { it != RELAY }.map { it + url } + url
            else -> autoImageCandidates(url, directReachable())
        }
    }

    private fun autoImageCandidates(url: String, directOk: Boolean): List<String> {
        val entries = ArrayList<Pair<String, String>>()   // 地址 to 通道
        if (directOk) entries += url to KIND_DIRECT
        jsdelivrUrl(url)?.let { entries += it to KIND_JSDELIVR }
        for (base in proxies) {
            if (base == RELAY) continue
            entries += (base + url) to KIND_MIRROR
        }
        val now = System.currentTimeMillis()
        val cool = { kind: String ->
            val h = imgHealth[kind] ?: Health()
            cooling(h.streak, h.lastFail, now)
        }
        val out = LinkedHashSet<String>()
        entries.filter { !cool(it.second) }.forEach { out += it.first }
        entries.filter { cool(it.second) }.forEach { out += it.first }
        /* 2026-12-20：图片不再用自建 relay；公网全不通时只有原链兜底 */
        if (!directOk) out += url
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "image order directOk=$directOk: " + out.joinToString(" | ") { it.take(72) })
        }
        return out.toList()
    }
}
