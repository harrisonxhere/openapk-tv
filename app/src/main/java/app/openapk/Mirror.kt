package app.openapk

import android.content.Context
import android.content.res.Resources
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
     *  哪怕下载成功也不按评分前移（自建 relay 有 Workers 免费额度，省着用）。 */
    private const val RELAY = "https://openapktv.com/gh/"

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
     *  注意：公共反代没有 SLA，今天的排序下周可能就反了。新增站点追加在末尾即可，
     *  但加之前先按上表那样实测「分片 + 整包」两项，只测小文件容易被缓存骗。
     *  动态排序会自己把快的顶上来，静态顺序只需保证冷启动第一枪别打太偏。 */
    private val proxies = listOf(
        "https://gh-proxy.org/",
        "https://gh.ddlc.top/",
        "https://ghproxy.imciel.com/",
        "https://gh-proxy.com/",
        RELAY,
    )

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

    /** 当前是否真的在走镜像。自动档要看系统语言，另外两档就是用户钉死的结果 */
    fun usingMirror(): Boolean = when (Prefs.source) {
        Prefs.SOURCE_GITHUB -> false
        Prefs.SOURCE_MIRROR -> true
        else -> systemIsSimplifiedChinese()
    }

    /** 候选顺序：mirrors first (when in use), original URL last.
     *
     *  顺序按 [score] 动态排：实测速度 × 成功率。公共反代的速度今天和下周能差一个数量级，
     *  每次都从静态第一名重试等于让用户白等一轮超时。每次下载结束把速度/成败写进统计，
     *  下次直接把快的源顶到前面 —— 不需要人工干预，也不用发版改静态顺序。
     *  连续失败的源进 [cooling] 冷却，避免死磕已经挂掉的镜像。 */
    fun candidates(url: String): List<String> =
        if (!githubHosted(url) || !usingMirror()) listOf(url)
        else ordered().map { it + url } + url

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

    /** 在 Application/Activity 启动时调一次，之后 [candidates] 就能读到统计值 */
    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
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
            Log.i(TAG, "image direct probe=$ok net=$key")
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
