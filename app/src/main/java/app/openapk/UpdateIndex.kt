package app.openapk

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * 更新索引：一张「应用 → 最新 Release」的小表，由 `.github/workflows/updates.yml`
 * 每天跑一次生成，客户端只读这一个文件。
 *
 * 为什么不在设备上直接问 GitHub API：
 *   匿名调用只有 60 次/小时，一个用户翻两屏就把额度烧光；api.github.com 在国内也不稳。
 *   索引文件 gzip 后几十 KB，一次拉全库，还带 ETag，没更新时 304 直接结束。
 *
 * 为什么索引里没有 versionCode：
 *   versionCode 必须下 APK 才能拿到，而判断「有没有新版」只要 tag。
 *   所以这里按 tag 的数字段比较；真正安装时 Android 会拿本地已装包比对，
 *   签名校验也走 PackageManager，不需要远端提供 certSha256。
 */
object UpdateIndex {
    data class Latest(val tag: String, val date: String, val apks: List<Apk>)

    /** 索引里的 `self` 段：OpenAPK TV 自己的最新 Release。apk 可能为空（发布时忘了传附件） */
    data class SelfRelease(val tag: String, val date: String, val apk: Apk?)

    /** id → 最新版本。只包含「和内置 catalog 版本不同」的条目，没有条 = 已是最新 */
    var latest by mutableStateOf<Map<String, Latest>>(emptyMap())
        private set

    /** 自己的最新版；null = 索引没带 self 段（旧格式 / 抓取失败） */
    var self by mutableStateOf<SelfRelease?>(null)
        private set

    /** 服务端索引的原始条目（不含直查合并）；[latest] = 它叠加 [direct] 的结果 */
    private var serverLatest: Map<String, Latest> = emptyMap()

    /** 直查补上的条目：服务端索引滞后时顶上来，落盘 direct.json，跨重启/索引刷新保留 */
    private var direct: Map<String, Latest> = emptyMap()

    /** 每次同步成功 +1。UI 的 remember 以它为 key，索引到了自动重算「可更新」 */
    var epoch by mutableIntStateOf(0)
        private set

    var checkedAt by mutableLongStateOf(0L)
        private set

    /** 上一次成功同步（含 304）的时间戳，供安装前预检节流；只读缓存不算 */
    private var lastSyncOkAt = 0L

    /** 手动检查是否进行中；设置页用它把副标换成「正在检查…」并挡住重复点击 */
    var checking by mutableStateOf(false)
        private set

    /** 上一次手动检查的结果：null = 这次还没查过，true = 成功，false = 连不上 */
    var lastCheckOk by mutableStateOf<Boolean?>(null)
        private set

    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "updates").apply { mkdirs() }
        direct = runCatching { parseDirect(File(dir, "direct.json")) }.getOrDefault(emptyMap())
    }

    private val dataFile get() = File(dir, "updates.json")
    private val etagFile get() = File(dir, "etag")

    /** 构建期配置的索引地址；空字符串 = 这个功能整体关闭 */
    private val url: String get() = BuildConfig.UPDATE_INDEX_URL.trim()

    val enabled: Boolean get() = url.isNotEmpty()

    /** 先读上次的缓存：冷启动就能显示「可更新」，不用等网络 */
    suspend fun loadCache() {
        if (!enabled || !dataFile.exists()) return
        withContext(Dispatchers.IO) {
            runCatching { parse(dataFile.readBytes()) }.getOrNull()?.let { apply(it) }
        }
    }

    private fun apply(p: Parsed) {
        serverLatest = p.apps
        latest = overlay(serverLatest)
        self = p.self
        epoch++
    }

    /** 把直查补上的条目叠到服务端索引上：同一 id 服务端已追平/更新则听服务端的（带 pkg/ver/code） */
    private fun overlay(server: Map<String, Latest>): Map<String, Latest> {
        if (direct.isEmpty()) return server
        val out = HashMap(server)
        for ((id, l) in direct) {
            val s = server[id]
            if (s != null && (s.tag == l.tag || newer(s.tag, l.tag))) continue
            out[id] = l
        }
        return out
    }

    /** 读直查落盘条目；格式与服务端 apps 段相近，字段缺省按直查的粗元数据兜底 */
    private fun parseDirect(f: File): Map<String, Latest> {
        if (!f.isFile) return emptyMap()
        val root = JSONObject(f.readText())
        val out = HashMap<String, Latest>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val o = root.optJSONObject(id) ?: continue
            val tag = o.optString("tag").trim()
            if (tag.isEmpty()) continue
            val arr = o.optJSONArray("apks")
            val apks = buildList {
                if (arr != null) for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    val u = a.optString("url")
                    if (u.isBlank()) continue
                    add(
                        Apk(
                            name = a.optString("name"),
                            abi = a.optString("abi"),
                            url = u,
                            size = a.optLong("size"),
                            pkg = a.optString("pkg").takeIf { it.isNotBlank() },
                            ver = a.optString("ver").takeIf { it.isNotBlank() },
                            code = a.optLong("code"),
                            sdk = a.optInt("sdk", 0),
                            maxSdk = a.optInt("maxSdk", 0),
                            sizeExact = a.optBoolean("sizeExact", false),
                        )
                    )
                }
            }
            if (apks.isNotEmpty()) out[id] = Latest(tag, o.optString("date"), apks)
        }
        return out
    }

    @Synchronized
    private fun saveDirect() {
        runCatching {
            val root = JSONObject()
            for ((id, l) in direct) {
                val arr = JSONArray()
                for (a in l.apks) {
                    val o = JSONObject()
                        .put("name", a.name).put("abi", a.abi).put("url", a.url)
                        .put("size", a.size).put("code", a.code)
                        .put("sdk", a.sdk).put("maxSdk", a.maxSdk).put("sizeExact", a.sizeExact)
                    a.pkg?.let { o.put("pkg", it) }
                    a.ver?.let { o.put("ver", it) }
                    arr.put(o)
                }
                root.put(id, JSONObject().put("tag", l.tag).put("date", l.date).put("apks", arr))
            }
            File(dir, "direct.json").writeText(root.toString())
        }
    }

    /**
     * 首帧之后再联网刷新。失败保持安静：电视端没有合适的报错位置，
     * 而且索引是「锦上添花」——拿不到就继续用上一次的结果 / 内置数据。
     */
    suspend fun refresh(ctx: Context, delayMs: Long = 2_500) {
        if (!enabled) return
        loadCache()
        delay(delayMs)
        withContext(Dispatchers.IO) {
            runCatching { sync() }.onFailure { /* 静默：下一轮再试 */ }
        }
    }

    /**
     * 用户点了「检查更新」：立刻真的去拉一次，不等节流、也不吃 304。
     *
     * 后台那轮用的是 ETag 条件请求——内容没变服务端只回 304，此时「索引没变」和
     * 「网络根本不通」在客户端看起来一样。所以要给一个「刚才确实问过一次」的明确反馈，
     * 这里必须绕开 If-None-Match，强制拿一次完整响应。
     *
     * @return true = 请求成功（无论有没有新版）；false = 所有候选源都失败 / 功能未配置
     */
    suspend fun checkNow(): Boolean {
        if (!enabled) return false
        if (checking) return lastCheckOk == true       /* 并发点击只跑一次 */
        checking = true
        lastCheckOk = null
        val ok = withContext(Dispatchers.IO) { runCatching { sync(force = true) }.getOrDefault(false) }
        lastCheckOk = ok
        checking = false
        return ok
    }

    /**
     * 安装前预检：距上次成功同步不足 [maxAgeMs] 就跳过，否则强制拉一次全库索引（绕开 ETag）。
     * 与 [refresh] 的后台延迟刷新不同，这里要的是「点安装这一刻的目标版本尽量新」，
     * 避免拿过期索引装了旧包、装完立刻又提示更新。
     */
    suspend fun ensureFresh(maxAgeMs: Long = 5 * 60 * 1000L): Boolean {
        if (!enabled) return false
        if (System.currentTimeMillis() - lastSyncOkAt < maxAgeMs) return true
        return withContext(Dispatchers.IO) { runCatching { sync(force = true) }.getOrDefault(false) }
    }

    private fun sync(force: Boolean = false): Boolean {
        val etag = if (force) "" else
            runCatching { etagFile.readText().trim() }.getOrNull().orEmpty()
        for (candidate in Mirror.candidates(url)) {
            val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
                setRequestProperty("Accept-Encoding", "identity")   // 直接拿 .gz 的字节，自己解压
                if (etag.isNotEmpty()) setRequestProperty("If-None-Match", etag)
            }
            try {
                if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    checkedAt = System.currentTimeMillis()
                    lastSyncOkAt = checkedAt
                    return true
                }
                if (conn.responseCode !in 200..299) continue
                val raw = conn.inputStream.use { it.readBytes() }
                val json = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
                    GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
                val parsed = parse(json)
                dataFile.writeBytes(json)
                conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { etagFile.writeText(it) }
                apply(parsed)
                checkedAt = System.currentTimeMillis()
                lastSyncOkAt = checkedAt
                return true
            } catch (_: Exception) {
                // 换下一个候选（镜像 / 原链）
            } finally {
                conn.disconnect()
            }
        }
        return false
    }

    private class Parsed(val apps: Map<String, Latest>, val self: SelfRelease?)

    private fun parse(bytes: ByteArray): Parsed {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val apps = root.optJSONObject("apps")
        val out = HashMap<String, Latest>(apps?.length() ?: 0)
        if (apps != null) {
            val keys = apps.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val o = apps.optJSONObject(id) ?: continue
                val tag = o.optString("tag").trim()
                if (tag.isEmpty()) continue
                val arr = o.optJSONArray("apks")
                val apks = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        val u = a.optString("url")
                        if (u.isBlank()) continue
                        add(
                            Apk(
                                name = a.optString("name"),
                                abi = a.optString("abi"),
                                url = u,
                                size = a.optLong("size"),
                                pkg = a.optString("pkg").takeIf { it.isNotBlank() },
                                ver = a.optString("ver").takeIf { it.isNotBlank() },
                                code = a.optLong("code"),
                                sdk = a.optInt("sdk", 0),
                                maxSdk = a.optInt("maxSdk", 0),
                            )
                        )
                    }
                }
                out[id] = Latest(tag, o.optString("date"), apks)
            }
        }
        return Parsed(out, parseSelf(root))
    }

    /** `self` 段存的是远端最新版（可能就等于本机这版），要不要升级看 [selfNewer] */
    private fun parseSelf(root: JSONObject): SelfRelease? {
        val o = root.optJSONObject("self") ?: return null
        val tag = o.optString("tag").trim()
        if (tag.isEmpty()) return null
        val a = o.optJSONObject("apk")
        val apk = a?.let {
            val u = it.optString("url")
            if (u.isBlank()) null
            else Apk(it.optString("name"), it.optString("abi"), u, it.optLong("size"))
        }
        return SelfRelease(tag, o.optString("date"), apk)
    }

    /** OpenAPK TV 自己有没有新版：按 versionName 的数字段比（发版必须同时改 versionName） */
    fun selfNewer(): Boolean {
        val s = self ?: return false
        return newer(s.tag, BuildConfig.VERSION_NAME)
    }

    /**
     * 索引给这个包提供的 APK；null = 索引没带包名信息，或这条 Release 里没有这个包。
     *
     * 同一个包可能挂多个包（Aerial tv 的 guard / standard 同包名同 versionCode），
     * 优先 standard（variantRank），再看 versionCode、体积。索引侧已经做过一次去重，
     * 这里是兜底 —— 老索引或上游换了命名方式时不至于装成 guard。
     */
    /**
     * 这条 Release 里「这台机器该装哪个包」。
     *
     * 不能只按包名挑：Aerial 的 lite 是 Android 4.x 专用（包名 `app.orchard.tv.lite`），
     * standard 要 5.0。选包逻辑和安装时必须是**同一个**（都走 [pickApk]），
     * 否则会出现「按 2.24 提示更新、实际装的是 lite 1.46」这种永远追不上的状态。
     */
    private fun apkFor(a: App, apks: List<Apk>): Apk? {
        val annotated = apks.filter { it.pkg != null }
        val pool = if (annotated.isEmpty()) apks else annotated
        return pickApk(a.copy(apks = pool)).takeIf { it.url.isNotBlank() }
    }

    /**
     * 索引里「这个包」应该装成什么版本。
     *
     * 优先用 APK 里读出来的 versionName，而不是 Release tag：多包 Release 的 tag 只描述
     * 主包（Aerial TV v2.23 的 lite 包实际是 1.45），拿 tag 比会让 lite 永远「落后」。
     *
     * 三种情况分开处理，别让「多包」的改动把「单包」带崩：
     *   1. 索引没带包名（旧格式 / 单包条目）→ 退回 tag，和以前完全一样
     *   2. 带了包名但这条 Release 没有这个包 → null（上游下掉了这个变体，别提示更新）
     *   3. 带了包名且命中 → 用 APK 自己的 versionName
     */
    /**
     * 这条应用的最新索引条目。
     *
     * `skipUpdates` 应用一律当作没有（§122）；但标了 [App.versionFromApk] 的条目例外 ——
     * 它的索引条目带按 manifest 注解的 `pkg/ver/code`，新客户端按 APK 版本比是安全的。
     * catalog 对这类条目同时保留 `skipUpdates` 只是为旧版 APK 兜底，旧版不认
     * `versionFromApk`，会按 `skipUpdates` 继续跳过，升级期不会回到死循环。
     */
    private fun latestOf(a: App): Latest? =
        if (a.skipUpdates && !a.versionFromApk) null else latest[a.id]

    private fun pkgVersion(a: App): String? {
        val l = latestOf(a) ?: return null
        if (l.apks.none { it.pkg != null }) {
            /* versionFromApk：版本只认带 pkg/ver 的 APK 注解（索引端按真实 manifest 注解）。
               没注解的旧格式 / 直查残留条目不能退回用 tag 当版本 —— PandaTv 这类跨平台
               仓库的 tag 是桌面主包版本（v1.2.19 vs TV 1.2.12），拿它比会装完仍提示更新。 */
            if (a.versionFromApk) return null
            return l.tag.takeIf { newer(it, a.version) }
        }
        val apk = apkFor(a, l.apks) ?: return null
        val v = apk.ver?.takeIf { it.isNotBlank() }
        if (v == null && a.versionFromApk) return null
        return v ?: l.tag.takeIf { newer(it, a.version) }
    }

    /**
     * 这个应用「应该装成什么版本」：索引里有这个包的更新就用索引的，否则用 catalog 记录的
     * **APK 实际 versionName**（`a.versionName`），不是 Release tag（`a.version`）。
     *
     * 两者不再同一套数字时，拿 tag 去比已装的 versionName 会永远判「目标更新」：
     * caliph21/MeowTV 的 tag 是日期 `20240331-1227`，APK 自己写的是 `1.0.20240403_2354`，
     * 数字段 [20240331,…] 比 [1,0,…] 大，装完同一版照样显示「更新」。
     * 没有索引条目时，catalog 里的 versionName 就是目标包的 versionName，应该直接比它；
     * versionName 为空才退回 tag。
     */
    fun target(a: App): String = pkgVersion(a) ?: a.versionName.takeUnless { it.isNullOrBlank() } ?: a.version

    /**
     * Whether the installed copy is behind the target version (i.e. should be installed/updated).
     *
     * **The comparison must be "installed vs target", not "catalog vs index".** The latter stays
     * true even after the indexed version is installed (the index tag is still newer than the
     * catalog), so the detail page would keep showing "Update" instead of "Open", and the user
     * would download the same APK again and again.
     *
     * Compare only the **common numeric prefix**: an APK's versionName often carries a build
     * number (`1.2.3.456`) while the release tag is just `v1.2.3`; the extra segment must not
     * count as "newer", or every install would keep reporting an update. When neither side has
     * numbers (nightly / empty), fall back to versionCode comparison — better to miss one.
     */
    fun needsInstall(a: App, i: Installed): Boolean {
        /* If the indexed release cannot run on this TV (ABI / min SDK mismatch), do not prompt
           an update: the button would say "Update" but the download precheck would block it. */
        if (chooseApk(effective(a)).compat != ApkCompat.OK) return false
        val c = compareVersion(target(a), i.versionName.orEmpty())
        if (c == true) return true
        /* When versionName does not report "newer" (equal / older / unparseable), fall back to
           versionCode. Some apps put the incrementing version only in versionCode while the APK's
           versionName stays fixed (myMusic is always `1.1`; the real increment is 78 -> 166 ->
           167), so comparing versionName alone always says "up to date". Prefer the code of the
           APK selected from the index: the catalog snapshot's versionCode is frozen at build
           time, so comparing against it changes nothing. Both codes must be > 0: with no
           trustworthy value, treat it as no update — better to miss one than to prompt an
           update to an APK that cannot be installed. */
        val wantCode = targetCode(a)
        return wantCode > 0L && i.versionCode > 0L && i.versionCode < wantCode
    }

    /** The versionCode the target release should install: only trust the code annotated on
        the APK this device will actually install. Direct-check entries carry no code (0);
        falling back to the catalog snapshot's [App.versionCode] there is wrong twice over —
        it is frozen at build time and may belong to another ABI variant (CupO-X arm64 2021
        vs arm32 1039), so a TV that already installed the newest arm32 build still looks
        "behind" and prompts forever. Unknown code (0) disables the versionCode fallback. */
    private fun targetCode(a: App): Long {
        val l = latestOf(a)
        if (l == null) {
            /* No index entry: target is the catalog snapshot. Multi-APK (ABI-split) apps
               have different versionCodes per ABI while the catalog records only one
               (usually arm64); comparing it with an installed 32-bit build misreports the
               same version as older. Only a single-APK entry has an unambiguous code. */
            return if (a.apks.size <= 1) a.versionCode else 0L
        }
        val apk = apkFor(a, l.apks) ?: return 0L
        return apk.code.takeIf { it > 0 } ?: 0L
    }

    /**
     * Boolean version check for [DirectCheck]: whether the remote tag is newer than the local
     * version. Same semantics as [newer] (numeric segments only; unparseable input means no
     * update). Better to miss one than to falsely report — a false positive makes the user
     * download an APK that cannot be installed.
     */
    fun isNewer(remote: String, local: String): Boolean = newer(remote, local)

    /**
     * Merge versions discovered by the client. Only write entries that are genuinely newer
     * than the current index, so direct checks can cover gaps when the server index has not
     * caught up; once it does, the coarse direct-check metadata (no pkg/ver/code) cannot roll
     * it back.
     *
     * Do not write when apks is empty: a tag-only entry would make [effective] replace a good
     * APK list with an empty one.
     */
    fun mergeDirect(id: String, tag: String, date: String, apks: List<Apk>): Boolean {
        if (tag.isBlank() || apks.isEmpty()) return false
        val cur = latest[id]
        if (cur != null && !newer(tag, cur.tag)) return false
        val entry = Latest(tag, date, apks)
        direct = direct + (id to entry)
        saveDirect()
        latest = latest + (id to entry)
        epoch++
        return true
    }

    /** true = want is newer; null = cannot tell (neither side has numeric segments) */
    private fun compareVersion(want: String, have: String): Boolean? {
        val r = key(want)
        val l = key(have)
        if (r.isEmpty() || l.isEmpty()) return null
        for (i in 0 until minOf(r.size, l.size)) {
            if (r[i] != l[i]) return r[i] > l[i]
        }
        return false
    }

    /** 把最新版本 / APK 列表叠到 App 上；没有更新时原样返回，调用方不用判空 */
    fun effective(a: App): App {
        val l = latestOf(a) ?: return a
        /* 版本取「这个包」的，不是 Release tag：多包 Release 的 tag 只描述主包 */
        val v = pkgVersion(a) ?: return a
        val date = l.date.ifBlank { a.date }
        return a.copy(
            version = v,
            versionName = v,
            date = date,
            apks = if (l.apks.isEmpty()) a.apks else l.apks,
            /* 版本脉络也跟着往前挪一格，否则详情页最上面那条还是打包时的旧版本。
               补的是 Release tag（脉络里都是 tag），但先看 catalog 是否已经记过这一版 ——
               catalog 的 releases 更新过时不该再插一条，否则同一版出现两次 */
            releases = if (a.releases.any { it.tag == l.tag || it.tag == v }) a.releases
            else listOf(Release(l.tag, date)) + a.releases,
        )
    }

    /**
     * 只比数字段：v1.18.2 / 1.18.2 / release-1.18.2 视为同一版；
     * `1.18.2-beta` 和 `1.18.2` 数字段相同，也算同一版（不催用户上 beta）。
     * 任一边没有数字（nightly、latest）时返回 false —— 宁可漏报，也不要天天误报。
     *
     * 例外：上游把 tag 从「只有修订号」换成「版本号 + 修订号」（myBV：
     * alpha-r1125 → v1.1.0.r1241.e916647f.release）后，直接比数字段会把
     * [1,1,0,1241] 和 [1125] 判成更旧。两边都带 rN 且有一边是老式修订号时按 rN 比。
     */
    private fun newer(remote: String, local: String): Boolean {
        val r = key(remote)
        val l = key(local)
        if (r.isEmpty() || l.isEmpty()) return false
        val rr = revOf(remote)
        val lr = revOf(local)
        if (rr != null && lr != null && (revOnly(remote) || revOnly(local))) return rr > lr
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** 显式修订号 rN（alpha-r1125 / v1.1.0.r1241... / 13.7.1-r63）。
     *  `r0.6.5` 的 r0 不算：只有位于开头且紧跟 `.数字` 的才排除；版本后的 `.rN.<hex>`
     *  （v1.1.0.r1251.239b4ebb.release，hex 以数字开头）必须认。 */
    private val REV_RE = Regex("(?<![A-Za-z0-9])[rR](\\d+)(?![0-9A-Za-z])")
    private val REV_DOTTED_HEAD = Regex("^\\.\\d")

    private fun revMatch(tag: String): MatchResult? =
        REV_RE.findAll(tag).firstOrNull { m ->
            !(m.range.first == 0 && REV_DOTTED_HEAD.containsMatchIn(tag.substring(m.range.last + 1)))
        }

    private fun revOf(tag: String): Long? = revMatch(tag)?.groupValues?.get(1)?.toLongOrNull()

    /** 只有修订号、没有其他版本数字的老式 tag（alpha-r1125 / bridge-r1057 / R6）。
     *  带日期或别处数字的（v7a-stable-20260706-r5）不算，仍按原来的数字段比。 */
    private fun revOnly(tag: String): Boolean {
        val m = revMatch(tag) ?: return false
        val rest = tag.substring(0, m.range.first) + tag.substring(m.range.last + 1)
        return rest.none { it.isDigit() }
    }

    private fun key(tag: String): List<Int> {
        val head = tag.substringBefore('+')          // 丢掉 +build 元数据
        val out = ArrayList<Int>(4)
        var i = 0
        while (i < head.length && out.size < 4) {
            if (head[i].isDigit()) {
                var j = i
                while (j < head.length && head[j].isDigit()) j++
                out.add(head.substring(i, j).toIntOrNull() ?: 0)
                i = j
            } else i++
        }
        return out
    }
}
