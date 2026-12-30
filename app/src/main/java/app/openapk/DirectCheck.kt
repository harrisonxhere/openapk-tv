package app.openapk

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/**
 * 客户端直查：对**这台电视上装了的**应用，直接问 GitHub 有没有新的 Release。
 *
 * 为什么需要它：[UpdateIndex] 是服务端每天生成的全库索引。服务端按活跃度把沉寂应用
 * 退避到最多 7 天查一次，GitHub Actions 的 schedule 还偶尔整轮被丢 —— 于是用户装的应用
 * 发了新版，索引里好几天没有。这里给一个兜底：只查已装的那几十个，成本可控。
 *
 * 为什么不走 GitHub API：
 *   匿名额度 60 次/小时，一台盒子装三四十个应用就烧光了；自建中转的出口 IP 还和别人共享。
 *   改用两个**网页端点**，都不吃 API 额度：
 *     1. GET /{owner}/{repo}/releases/latest → 302 Location 里带 tag
 *     2. GET /{owner}/{repo}/releases/expanded_assets/{tag} → 该 Release 的 APK 链接片段
 *   GitHub 的网页 HTML 是服务端渲染的，这两个端点稳定多年，返回的都是几 KB。
 *
 * 结果不直接改 UI：合并进 [UpdateIndex]，复用它那套 target/needsInstall/effective，
 * 由 epoch 触发界面重算。这样详情页、卡片角标、「我的」页、批量更新全部自动跟上，
 * 不需要在多处分支判断「这个版本是索引来的还是直查来的」。
 *
 * 节流：每个仓库记 checkedAt + 上次 tag，6 小时内不重复查；一轮最多 [MAX_PER_RUN] 个，
 * 并发 [CONCURRENCY] 个。手动检查（force）跳过时间判据，但仍写缓存、仍守上限 ——
 * 上限只按「真正发出请求的仓库数」计，不连累积失败的一起算。
 *
 * 2026-12-25 提速（见 DECISIONS §153）：
 *   - 先拿 tag 和本地 / 索引比，不新就不再拉 expanded_assets（已是最新只发 1 个请求）；
 *   - 直查单独记每个源对 `latest` / `assets` 的成败，成功源优先、失败源冷却 30 分钟
 *     （下载评分衡量的是速度，和「网页端点通不通」不是一回事）；
 *   - 接受自身跟随重定向的镜像返回 200（从 og:url / 页面里解析 tag）；
 *   - 超时收紧到 connect 3s / read 6s，并发 6 路；
 *   - 手动点击撞上自动轮时取消在途自动轮，不再干等它跑完再返回旧结果。
 */
object DirectCheck {
    private const val GITHUB = "https://github.com"
    private const val RELAY = "https://openapktv.com/gh/"
    private const val TTL = 6 * 60 * 60 * 1000L
    private const val MAX_PER_RUN = 20
    private const val CONCURRENCY = 6
    private const val CONNECT_TIMEOUT = 3_000
    private const val READ_TIMEOUT = 6_000
    /** 直查某个源失败后的冷却期：期间排到最后，其他源都不可用时依然会兜底尝试 */
    private const val COOL_MS = 30 * 60 * 1000L
    private const val UA = "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)"
    private const val TAG = "DirectCheck"

    /** 一轮检查的汇总，给设置页 / 「我的」页显示结果 */
    data class Result(val asked: Int, val found: Int, val failed: Int)

    /** 正在检查（手动或自动），UI 用它挡住重复点击 */
    var checking by mutableStateOf(false)
        private set

    var lastResult by mutableStateOf<Result?>(null)
        private set

    private data class Entry(val at: Long, val tag: String)

    private lateinit var dir: File
    private val cache = ConcurrentHashMap<String, Entry>()

    /** 串行化：自动轮与手动轮不并发；手动点击撞上自动轮时取消自动轮并自己重查 */
    private val gate = Mutex()

    /** 在途那一轮的 Job 与是否手动，供手动点击取消自动轮 */
    @Volatile private var activeJob: Job? = null
    @Volatile private var activeForce = false

    /* ---------------- 直查专用源健康度 ---------------- */

    /**
     * 直查每个源在 `latest` / `assets` 两个阶段的成败。和 [Mirror] 的下载评分分开：
     * 下载快不代表这两个网页端点可用（实测有的源下载很快但 `latest` 返回 200、
     * `assets` 直接 404），而且这里只关心「能不能通」，不关心速度。
     * 不落盘：进程内够用，重启后从静态顺序重新积累。
     */
    /** 不可变，更新时整条替换：并发读不用加锁也能看到最新值 */
    private data class Health(
        val ok: Int = 0,
        val fail: Int = 0,
        val lastOk: Long = 0L,
        val lastFail: Long = 0L,
    )

    private val health = ConcurrentHashMap<String, Health>()

    @Synchronized
    private fun markOk(phase: String, base: String) {
        val key = "$phase|$base"
        val h = health[key] ?: Health()
        health[key] = h.copy(ok = h.ok + 1, lastOk = System.currentTimeMillis())
    }

    @Synchronized
    private fun markFail(phase: String, base: String) {
        val key = "$phase|$base"
        val h = health[key] ?: Health()
        health[key] = h.copy(fail = h.fail + 1, lastFail = System.currentTimeMillis())
    }

    /** 候选来自 [Mirror.candidatesWithFallback]，base 就是镜像前缀（原链为空串） */
    private fun baseOf(candidate: String, target: String): String =
        if (candidate == target) "" else candidate.removeSuffix(target)

    /**
     * 直查专用的候选顺序：沿用镜像候选池，但按本阶段自己的健康度重排 ——
     * 最近成功过的源优先（越近越前），没数据的维持原顺序，失败过且还在冷却期的排最后。
     * 冷却不是剔除：前面全失败时仍会按序兜底尝试。
     */
    private fun phaseCandidates(
        phase: String,
        target: String,
        preferBase: String? = null,
    ): List<Pair<String, String>> {
        val all = Mirror.candidatesWithFallback(target)
            .map { it to baseOf(it, target) }
            .distinctBy { it.first }
        val now = System.currentTimeMillis()
        val healthy = ArrayList<Pair<String, String>>()
        val unknown = ArrayList<Pair<String, String>>()
        val cooling = ArrayList<Pair<String, String>>()
        for (p in all) {
            val h = health["$phase|${p.second}"]
            when {
                h == null || h.ok + h.fail == 0 -> unknown += p
                h.lastFail > h.lastOk && now - h.lastFail < COOL_MS -> cooling += p
                else -> healthy += p
            }
        }
        healthy.sortByDescending { health["$phase|${it.second}"]?.lastOk ?: 0L }
        cooling.sortBy { health["$phase|${it.second}"]?.lastFail ?: 0L }

        val out = ArrayList<Pair<String, String>>(all.size)
        /* 上一步（latest）刚成功的源，本步优先试同一个 —— 但它在本步若已知在冷却，就别硬撞 */
        if (preferBase != null) {
            val hit = all.firstOrNull { it.second == preferBase }
            if (hit != null && cooling.none { it.second == preferBase }) {
                out += hit
                healthy.remove(hit)
                unknown.remove(hit)
            }
        }
        out += healthy
        out += unknown
        out += cooling
        return out
    }

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "direct-check").apply { mkdirs() }
        runCatching {
            val f = File(dir, "cache.json")
            if (!f.exists()) return@runCatching
            val root = JSONObject(f.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = root.optJSONObject(k) ?: continue
                cache[k] = Entry(o.optLong("at"), o.optString("tag"))
            }
        }
    }

    @Synchronized
    private fun saveCache() {
        runCatching {
            val root = JSONObject()
            for ((k, v) in cache) {
                root.put(k, JSONObject().put("at", v.at).put("tag", v.tag))
            }
            File(dir, "cache.json").writeText(root.toString())
        }
    }

    /**
     * 检查一批已安装应用。
     *
     * @param force true = 手动点「检查」，忽略 6 小时节流；false = 回前台/进页面的自动轮
     */
    suspend fun run(ctx: Context, apps: List<App>, force: Boolean = false): Result {
        val self = currentCoroutineContext()[Job]
        /* 手动点击撞上在途自动轮：自动轮只是后台补查（最多 20 个、还带 6h 节流），
           不能让用户干等它跑完再返回旧结果。直接取消它，自己立刻查全量。
           在途的是另一个手动轮时不取消，排队等它结束再照常跑一遍。 */
        if (force && !activeForce && gate.isLocked) activeJob?.cancel()

        gate.withLock {
            checking = true
            activeJob = self
            activeForce = force
            try {
                val t0 = System.currentTimeMillis()
                val r = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val eligible = apps.mapNotNull { a ->
                        /* skipUpdates：服务端索引明确不跟踪（上游 tag 与 TV 包版本脱节，如 PandaTv
                           tag v1.2.14 / TV 包 1.2.9），直查拿 tag 当版本会装完仍提示有更新。
                           versionFromApk：版本只认索引里按 manifest 注解的 TV 包 ver/code；直查
                           拿不到远端 APK 版本且可能混进同 Release 的手机包，同样交给服务端索引。 */
                        if (a.skipUpdates || a.versionFromApk) return@mapNotNull null
                        val repo = a.repo.trim()
                        if (repo.isEmpty() || '/' !in repo) return@mapNotNull null
                        val c = cache[repo.lowercase()]
                        if (!force && c != null && now - c.at < TTL) return@mapNotNull null
                        a to repo
                    }
                        /* 最久没查的先查，保证自动轮每次推进不同的一批，不会永远卡在目录前几项 */
                        .sortedBy { cache[it.second.lowercase()]?.at ?: 0L }
                    /* 自动轮每批最多 20 个（省请求）；手动同步要覆盖全部已装应用 */
                    val todo = if (force) eligible else eligible.take(MAX_PER_RUN)

                    if (todo.isEmpty()) {
                        Result(0, 0, 0)
                    } else {
                        /* 两阶段：并发阶段只做网络读，不碰共享状态；串行阶段统一写缓存和索引。
                           UpdateIndex.latest 是 mutableStateOf Map，并发写会丢更新；epoch++ 也不是原子。 */
                        val byRepo = todo.associate { (a, repo) -> repo to a }
                        val probes = todo.chunked(CONCURRENCY).flatMap { chunk ->
                            chunk.map { (a, repo) -> async { probe(a, repo) } }.awaitAll()
                        }
                        var found = 0
                        var failed = 0
                        for (p in probes) {
                            /* tag 为空 = 网络失败 / 仓库没发过 Release。后者也写缓存，
                               别每次唤醒都白跑一趟 —— 这两种情况外层都算 failed，UI 按网络失败提示。 */
                            if (p.tag == null) { failed++; continue }
                            cache[p.repo.lowercase()] = Entry(now, p.tag)
                            val a = byRepo[p.repo] ?: continue
                            if (p.newApks != null && UpdateIndex.mergeDirect(a.id, p.tag, p.date, p.newApks)) found++
                        }
                        saveCache()
                        Result(probes.size, found, failed)
                    }
                }
                if (BuildConfig.DEBUG) android.util.Log.i(
                    TAG, "run force=$force asked=${r.asked} found=${r.found} failed=${r.failed} " +
                        "elapsed=${System.currentTimeMillis() - t0}ms",
                )
                lastResult = r
                return r
            } finally {
                checking = false
                activeJob = null
                activeForce = false
            }
        }
    }

    /**
     * 安装前对单个应用直查一次（不查已装列表、不吃 6 小时 TTL）。
     *
     * 给 [UpdateIndex.ensureFresh] 兜底：服务端索引拉取失败或滞后时，点安装前仍有机会
     * 追到上游最新 Release，避免装完旧包立刻又提示更新。只查这一个仓库，并复用 [probe]
     * 的「先比 tag、不新就不拉 APK 列表」与 [UpdateIndex.mergeDirect] 的合并规则；
     * 同样排除 [App.skipUpdates] / [App.versionFromApk]，免得把 tag 当版本引入误报。
     *
     * @return true = 发现并合并了比索引更新的条目
     */
    suspend fun checkOne(app: App): Boolean {
        if (app.skipUpdates || app.versionFromApk) return false
        val repo = app.repo.trim()
        if (repo.isEmpty() || '/' !in repo) return false
        return gate.withLock {
            /* 5 分钟内已经查过就不再重复发请求（取消后重装等场景） */
            val c = cache[repo.lowercase()]
            if (c != null && System.currentTimeMillis() - c.at < 5 * 60 * 1000L) return@withLock false
            withContext(Dispatchers.IO) {
                val p = runCatching { probe(app, repo) }.getOrNull() ?: return@withContext false
                if (p.tag == null) return@withContext false
                cache[repo.lowercase()] = Entry(System.currentTimeMillis(), p.tag)
                saveCache()
                p.newApks != null && UpdateIndex.mergeDirect(app.id, p.tag, p.date, p.newApks)
            }
        }
    }

    /**
     * 一个仓库的探测结果。[tag]==null 表示网络失败；[newApks]!=null 表示发现新版本待合并。
     * [date] 是 Release 发布日期（`yyyy-MM-dd`），取不到为空串
     */
    private class Probe(val repo: String, val tag: String?, val newApks: List<Apk>?, val date: String = "")

    /**
     * 纯网络探测：拿 tag → 比当前版本 → 只有真的更新才去拉 APK 链接。
     * 不写缓存、不写 UpdateIndex —— 那些留给 [run] 的串行阶段。
     */
    private fun probe(a: App, repo: String): Probe = try {
        /* Apps whose APKs live outside GitHub Releases (e.g. official RetroArch on
           libretro's buildbot): the GitHub release only carries source, so both the tag
           and the APK list come from the buildbot directory instead. */
        val feed = a.apkFeed?.takeIf { it.isNotBlank() }

        /* Never overwrite an index entry that is already at or beyond this version:
           the index carries pkg/ver/code metadata, so its package selection is more
           precise. Direct check only fills the gap the server index missed.
           先拿 tag 比、只有真更新才拉第二页 APK 列表 —— 已是最新的应用只发 1 个请求。 */
        fun isStale(tag: String): Boolean {
            val inIndex = UpdateIndex.latest[a.id]?.tag
            return (inIndex == null || UpdateIndex.isNewer(tag, inIndex)) &&
                UpdateIndex.isNewer(tag, a.version)
        }

        if (feed != null) {
            val t = feedTag(feed)
            if (t.isNullOrBlank()) return Probe(repo, null, null)
            if (!isStale(t)) return Probe(repo, t, null)
            val apks = feedApks(feed, t, a.apks)
            /* tag 已更新但 APK 列表拉不到：按失败处理（不写 6h 缓存），下轮重试，
               别把一个没拉全的新版本当成「已查过」冻结六小时 */
            if (apks.isEmpty()) return Probe(repo, null, null)
            Probe(repo, t, apks, "")
        } else {
            val look = latestTag(repo) ?: return Probe(repo, null, null)
            if (!isStale(look.tag)) return Probe(repo, look.tag, null)
            val rel = releaseAssets(
                repo, look.tag, a, UpdateIndex.latest[a.id]?.apks.orEmpty(), look.base,
            )
            if (rel.apks.isEmpty()) return Probe(repo, null, null)
            Probe(repo, look.tag, rel.apks, rel.date)
        }
    } catch (_: Exception) {
        Probe(repo, null, null)
    }

    /**
     * Latest version directory on an external APK feed. The URL template contains `{v}`;
     * everything before it is the version index (an h5ai directory listing). Pick the
     * greatest numeric directory name; directories without digits are ignored.
     */
    private fun feedTag(template: String): String? {
        val index = template.substringBefore("{v}")
        val html = fetchHtml(index) ?: return null
        val versions = Regex("href=\"[^\"]*/([0-9][0-9.]*)/\"").findAll(html)
            .map { it.groupValues[1] }.toList()
        return versions.maxWithOrNull(compareBy<String> { versionSortKey(it) })
    }

    /** Fixed-width numeric key so directory names sort like versions (`1.9` < `1.22`). */
    private fun versionSortKey(tag: String): String = Regex("\\d+").findAll(tag)
        .map { it.value.toIntOrNull() ?: 0 }.take(4)
        .joinToString(".") { it.toString().padStart(6, '0') }

    /**
     * APKs in one version directory of an external feed. Package name and ABI are not in
     * the listing, so inherit them from the same-named APK in the catalog (file names are
     * stable across versions); url/size come from the directory page. Leave ver/code empty
     * on purpose: hardcoding them would freeze every future release at the current one.
     */
    private fun feedApks(template: String, tag: String, catalogApks: List<Apk>): List<Apk> {
        val dir = template.replace("{v}", tag).let { if (it.endsWith("/")) it else "$it/" }
        val html = fetchHtml(dir) ?: return emptyList()
        val byName = catalogApks.associateBy { it.name }
        val row = Regex(
            "<td class=\"fb-n\"><a href=\"[^\"]*/([^\"/]+)\">[^<]*</a></td>" +
                "<td class=\"fb-d\">[^<]*</td><td class=\"fb-s\">([\\d.]+) KB</td>"
        )
        val out = LinkedHashMap<String, Apk>()
        for (m in row.findAll(html)) {
            val name = m.groupValues[1]
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val ref = byName[name]
            val size = (m.groupValues[2].toDoubleOrNull() ?: 0.0).toLong() * 1024L
            out[name] = Apk(
                name = name,
                abi = ref?.abi ?: abiOf(name),
                url = dir + name,
                size = size,
                pkg = ref?.pkg,
                ver = null,
                code = 0L,
                sdk = ref?.sdk ?: 0,
            )
        }
        return out.values.toList()
    }

    /** 一步 `latest` 的结果：tag + 实际成功的源（下一步 `assets` 优先用同一个源） */
    private class TagLook(val tag: String, val base: String)

    /**
     * GET /releases/latest。两种正常形态都接受：
     *   - 3xx：Location 带 `/releases/tag/<tag>`（GitHub 原链和多数反代走这种）；
     *   - 200：源自己跟随了重定向，直接返回 tag 页（如 gh.inkchills.cn）——
     *     从 `og:url` / canonical / 页面里的 `/releases/tag/` 链接解析 tag。
     * 不走 API，不吃 60 次/小时额度；成败按源记进 [health]，坏的源冷却 30 分钟。
     */
    private fun latestTag(repo: String): TagLook? {
        val target = "$GITHUB/$repo/releases/latest"
        for ((candidate, base) in phaseCandidates("latest", target)) {
            val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                instanceFollowRedirects = false      /* 必须自己读 Location，跟随重定向就拿不到 tag 了 */
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html")
            }
            try {
                val code = conn.responseCode
                var tag: String? = null
                if (code in 300..399) {
                    tag = tagFromUrl(conn.getHeaderField("Location").orEmpty())
                } else if (code == 200) {
                    tag = tagFromUrl(conn.url?.toString().orEmpty())
                    if (tag == null) {
                        val body = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                        tag = tagFromHtml(body)
                    }
                }
                if (tag != null) {
                    markOk("latest", base)
                    if (BuildConfig.DEBUG) android.util.Log.i(
                        TAG, "latest $repo via ${base.ifEmpty { "direct" }} = $tag (http $code)",
                    )
                    return TagLook(tag, base)
                }
                markFail("latest", base)
            } catch (_: Exception) {
                markFail("latest", base)
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    /** 从 URL / Location 里拆 `/releases/tag/<tag>`；自建中转的 /gh/https://... 形式也命中 */
    private fun tagFromUrl(url: String): String? {
        val marker = "/releases/tag/"
        val i = url.indexOf(marker)
        if (i < 0) return null
        val raw = url.substring(i + marker.length).substringBefore('?').substringBefore('#').substringBefore('"')
        if (raw.isBlank()) return null
        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).takeIf { it.isNotBlank() }
    }

    /** 200 返回的 tag 页：优先 og:url / canonical，退一步扫页面里任意 `/releases/tag/` 链接 */
    private fun tagFromHtml(html: String): String? {
        val meta = Regex("(?is)<meta[^>]+(?:property|name)=[\"']og:url[\"'][^>]+content=[\"']([^\"']+)[\"']")
            .find(html)?.groupValues?.get(1)
        val canon = Regex("(?is)<link[^>]+rel=[\"']canonical[\"'][^>]+href=[\"']([^\"']+)[\"']")
            .find(html)?.groupValues?.get(1)
        tagFromUrl(meta.orEmpty())?.let { return it }
        tagFromUrl(canon.orEmpty())?.let { return it }
        val raw = Regex("/releases/tag/([^\"'<>?#\\s]+)").find(html)?.groupValues?.get(1) ?: return null
        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).takeIf { it.isNotBlank() }
    }

    /** 更新说明缓存：repo@tag → 纯文本（"" = 这个版本没写说明）。进程内有效 */
    private val notes = ConcurrentHashMap<String, String>()

    /**
     * 某个 Release 的更新说明（纯文本）。取 GitHub 的 `/releases/tag/{tag}` 网页，
     * 截出 `markdown-body` 那一块再去掉标签：列表项变「• 」、标题 / 段落换行，图片和表格丢掉。
     * 返回 null = 取不到（网络 / 镜像都失败）；"" = 页面在但没写说明。
     */
    suspend fun notesOf(repo: String, tag: String): String? {
        val key = "$repo@$tag"
        notes[key]?.let { return it }
        val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val html = fetchHtml("$GITHUB/$repo/releases/tag/$tag", phase = "tag") ?: return@runCatching null
                htmlToText(markdownBody(html) ?: "")
            }.getOrNull()
        } ?: return null
        notes[key] = text
        return text
    }

    /** 从 `class="markdown-body` 起，按 div 深度找到它自己的结束标签 */
    private fun markdownBody(html: String): String? {
        val mark = html.indexOf("markdown-body")
        if (mark < 0) return null
        val start = html.lastIndexOf("<div", mark).takeIf { it >= 0 } ?: return null
        val open = Regex("<div[\\s>]")
        val close = "</div>"
        var depth = 0
        var i = start
        while (i < html.length) {
            val o = open.find(html, i)?.range?.first ?: Int.MAX_VALUE
            val c = html.indexOf(close, i).let { if (it < 0) Int.MAX_VALUE else it }
            if (o == Int.MAX_VALUE && c == Int.MAX_VALUE) return null
            if (o < c) { depth++; i = o + 4 } else {
                depth--; i = c + close.length
                if (depth == 0) return html.substring(html.indexOf('>', start) + 1, c)
            }
        }
        return null
    }

    private fun htmlToText(h: String): String {
        var t = h
        t = t.replace(Regex("(?is)<(table|picture|svg|video)[^>]*>.*?</\\1>"), "")
        t = t.replace(Regex("(?i)<img[^>]*>"), "")
        t = t.replace(Regex("(?i)<li[^>]*>"), "\n• ")
        /* 标题打一个 \u0001 前缀标记（不可见控制字符，纯文本里不会自然出现）：
           下游（Screens.kt 的 parseNotes）靠它把标题行和正文行区分开来，
           在弹窗里标题可以加大加粗单独成行，而不是和正文一样一截截纯文本堆在一起 */
        t = t.replace(Regex("(?i)<h[1-6][^>]*>"), "\n\n\u0001")
        t = t.replace(Regex("(?i)</(p|h[1-6]|li|ul|ol|pre|blockquote)>"), "\n")
        t = t.replace(Regex("(?i)<br\\s*/?>"), "\n")
        t = t.replace(Regex("<[^>]+>"), "")
        t = t.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        return t.lines().map { it.trim().let { s -> if (s.startsWith("\u0001")) "\u0001" + s.removePrefix("\u0001").trim() else s } }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** 一个 Release 的资产信息：发布日期（`yyyy-MM-dd`，取不到为空串）+ APK 列表。 */
    private class ReleaseAssets(val date: String, val apks: List<Apk>)

    /** 详情页「安装历史版本」用：取任意一个 tag 的 APK 列表（走镜像候选，IO 线程） */
    suspend fun apksOf(repo: String, tag: String, app: App? = null): List<Apk> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { releaseAssets(repo, tag, app, emptyList()).apks }.getOrDefault(emptyList())
        }

    /**
     * 这个 Release 的 APK 资源与日期。expanded_assets 是 GitHub 网页异步加载的几 KB 片段。
     *
     * 体积必须从片段里解析（`3.12 MB` / `996 KB`，按 1024 进位）：
     *   以前写死 `size = 0L`，只靠直查发现的新版在详情页显示「0.0 MB」、「我的应用」合计 0.0 MB，
     *   下载进度按 0/0 永远停在 0%，连缓存命中判断（文件长度 == size）都失效、每次都重下。
     * 包名 / ABI / minSdk 从同名 APK 的旧记录（目录 + 索引里上一版）继承 —— 文件名跨版本稳定；
     * ver/code 不继承（那是上一版的数字），留给 UpdateIndex 退回 tag / 目录 versionCode 比较。
     */
    private fun releaseAssets(
        repo: String,
        tag: String,
        app: App?,
        prev: List<Apk>,
        preferBase: String? = null,
    ): ReleaseAssets {
        val target = "$GITHUB/$repo/releases/expanded_assets/$tag"
        val html = fetchHtml(target, phase = "assets", preferBase = preferBase)
            ?: return ReleaseAssets("", emptyList())
        val refs = HashMap<String, Apk>()
        app?.apks?.forEach { refs[it.name] = it }
        /* 索引里上一版的记录比目录新（多包 Release 的 pkg 标注常在这里），后写覆盖 */
        prev.forEach { refs[it.name] = it }

        val out = LinkedHashMap<String, Apk>()
        var date = ""
        val linkRe = Regex("href=\"/[^\"]+/releases/download/[^\"]+?\\.apk\"")
        val blocks = Regex("<li\\b[^>]*>(.*?)</li>", RegexOption.DOT_MATCHES_ALL).findAll(html)
        for (b in blocks) {
            val chunk = b.groupValues[1]
            val m = linkRe.find(chunk) ?: continue
            val path = m.value.substringAfter('"').substringBefore('"')
            val name = path.substringAfterLast('/')
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = resolveDownloadUrl(path)
            if (date.isEmpty()) {
                date = Regex("datetime=\"(\\d{4}-\\d{2}-\\d{2})").find(chunk)?.groupValues?.get(1).orEmpty()
            }
            val ref = refs[name]
            out.putIfAbsent(
                name,
                Apk(
                    name = name,
                    abi = ref?.abi ?: abiOf(name),
                    url = url,
                    size = parseAssetSize(chunk),
                    pkg = ref?.pkg,
                    ver = null,
                    code = 0L,
                    sdk = ref?.sdk ?: 0,
                    /* 网页上的 `3.12 MB` 是四舍五入的展示值，不是精确字节数 */
                    sizeExact = false,
                ),
            )
        }
        /* 页面结构变了（找不到 <li> 块）时退回整页抓链接：体积留 0，UI 显示「正在下载…」
           而不是「0%」，链接和安装不受影响 */
        if (out.isEmpty()) {
            for (m in linkRe.findAll(html)) {
                val path = m.value.substringAfter('"').substringBefore('"')
                val name = path.substringAfterLast('/')
                if (name.isBlank()) continue
                out.putIfAbsent(name, Apk(name = name, abi = abiOf(name), url = resolveDownloadUrl(path), size = 0L))
            }
        }
        return ReleaseAssets(date, out.values.toList())
    }

    /** 中转返回的是 /gh/https://github.com/... 形式时，去掉 /gh/ 前缀；相对路径补回 github.com */
    private fun resolveDownloadUrl(path: String): String {
        var p = path
        if (p.startsWith("/gh/")) p = p.substring(4)
        return if (p.startsWith("http")) p else GITHUB + p
    }

    /** GitHub expanded_assets 里的体积（`3.12 MB` / `996 KB` / `512 B`），按 1024 进位换算成字节 */
    private fun parseAssetSize(chunk: String): Long {
        val raw = Regex(">\\s*([\\d.,]+)\\s*(GB|MB|KB|B)\\s*<").find(chunk) ?: return 0L
        val v = raw.groupValues[1].replace(",", "").toDoubleOrNull() ?: return 0L
        val mul = when (raw.groupValues[2]) {
            "GB" -> 1024.0 * 1024 * 1024
            "MB" -> 1024.0 * 1024
            "KB" -> 1024.0
            else -> 1.0
        }
        return (v * mul).toLong()
    }

    /** 走镜像候选取一段 HTML；全部失败返回 null。按 [phase] 独立记源健康度 */
    private fun fetchHtml(target: String, phase: String = "html", preferBase: String? = null): String? {
        for ((candidate, base) in phaseCandidates(phase, target, preferBase)) {
            val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "text/html")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    markFail(phase, base)
                    continue
                }
                val body = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                markOk(phase, base)
                if (BuildConfig.DEBUG) android.util.Log.i(
                    TAG, "$phase via ${base.ifEmpty { "direct" }} len=${body.length}",
                )
                return body
            } catch (_: Exception) {
                markFail(phase, base)
                // 换下一个候选
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    /** 从文件名猜 ABI。猜不出就当通用包（any）—— chooseApk 会把 any 视为不挑架构。 */
    private fun abiOf(name: String): String {
        val n = name.lowercase()
        return when {
            "arm64-v8a" in n || "aarch64" in n || "arm64" in n -> "arm64-v8a"
            "armeabi-v7a" in n || "armv7" in n -> "armeabi-v7a"
            "armeabi" in n || n.contains("arm-") -> "armeabi"
            "x86_64" in n || "x64" in n -> "x86_64"
            "x86" in n -> "x86"
            else -> "any"
        }
    }
}
