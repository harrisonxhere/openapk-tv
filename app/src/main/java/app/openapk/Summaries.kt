package app.openapk

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * 多语言简介快照：`summaries.json.gz`，由网站 D1 导出、`.github/workflows/updates.yml`
 * 每天写到 `updates` release，和版本索引是两个独立文件、两套 ETag。
 *
 * 为什么和 [UpdateIndex] 分开：
 *   版本索引每天变、每台设备都要拉；简介几个月才改一句。混在一个文件里，改个错别字
 *   就会让整份版本索引重下。这里整文件替换（不做增量合并），因为快照带 revision，
 *   内容没变就是 304，客户端连写盘都不用。
 *
 * 为什么读缓存优先：电视常年待机、网络时好时坏，冷启动先把磁盘上这份读进来，
 * 详情页立刻有中文；联网只是「有机会就刷新」，失败保持安静，下一次再试。
 */
object Summaries {
    /** id → (locale → 简介)。读的地方会因此订阅重组 */
    var map by mutableStateOf<Map<String, Map<String, String>>>(emptyMap())
        private set

    /** 快照的内容哈希，等于远端 ETag */
    var revision by mutableStateOf("")
        private set

    /** 每次换上新的快照 +1 */
    var epoch by mutableIntStateOf(0)
        private set

    private lateinit var dir: File
    private lateinit var appCtx: Context

    private val dataFile get() = File(dir, "summaries.json")
    private val etagFile get() = File(dir, "etag")

    /** APK 里内置的一份中文快照（`tools/bundle_summaries.py` 产出，随版本走） */
    private val bundledAsset = "summaries-zh.json"

    private val url: String get() = BuildConfig.SUMMARY_INDEX_URL.trim()

    /** 没配地址 = 这个功能整体关闭，不发任何请求，UI 自动退回 note/desc */
    val enabled: Boolean get() = url.isNotEmpty()

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        dir = File(ctx.filesDir, "summaries").apply { mkdirs() }
    }

    /**
     * 冷启动：网络快照缓存 → 内置快照 → 等首帧后联网刷新（和更新索引同样的节奏）。
     *
     * 内置那份只在「本地还没有网络快照」时读（首装、或从没联网成功过），
     * 正常用户一次都不会碰它——90KB 的 JSON 解析放在主线程会掉帧。
     */
    suspend fun refresh(delayMs: Long = 3_000) {
        loadCache()
        if (map.isEmpty()) loadBundled()
        if (!enabled) return
        delay(delayMs)
        withContext(Dispatchers.IO) { runCatching { sync() } }
    }

    private suspend fun loadBundled() {
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = appCtx.assets.open(bundledAsset).use { it.readBytes() }
                val root = JSONObject(String(bytes, Charsets.UTF_8))
                val apps = root.optJSONObject("apps") ?: return@runCatching
                val out = HashMap<String, Map<String, String>>(apps.length() * 2)
                val keys = apps.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val t = apps.optString(id).trim()
                    if (t.isNotEmpty()) out[id] = mapOf("zh" to t)
                }
                if (out.isNotEmpty()) apply(out, "builtin:" + root.optString("revision"))
            }
        }
    }

    private suspend fun loadCache() {
        if (!enabled || !dataFile.exists()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val p = parse(dataFile.readBytes())
                if (p.first.isNotEmpty()) apply(p.first, p.second)
            }
        }
    }

    private fun apply(m: Map<String, Map<String, String>>, rev: String) {
        map = m
        revision = rev
        epoch++
    }

    private fun sync() {
        val etag = runCatching { etagFile.readText().trim() }.getOrNull().orEmpty()
        for (candidate in Mirror.candidates(url)) {
            val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
                setRequestProperty("Accept-Encoding", "identity")   // 直接拿 .gz 字节，自己解压
                if (etag.isNotEmpty()) setRequestProperty("If-None-Match", etag)
            }
            try {
                if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) return
                if (conn.responseCode !in 200..299) continue
                val raw = conn.inputStream.use { it.readBytes() }
                val json = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
                    GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
                val (parsed, rev) = parse(json)
                if (parsed.isEmpty()) continue
                /* 先写临时文件再改名：中途断电/进程被杀也不会留下半份 JSON，
                   下次冷启动读到的仍然是上一份完整的快照。 */
                val tmp = File(dir, "summaries.json.tmp")
                tmp.writeBytes(json)
                if (!tmp.renameTo(dataFile)) { tmp.delete(); continue }
                conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { etagFile.writeText(it) }
                apply(parsed, rev)
                return
            } catch (_: Exception) {
                // 换下一个候选（镜像 / 原链）
            } finally {
                conn.disconnect()
            }
        }
    }

    private class Bad : Exception()

    private fun parse(bytes: ByteArray): Pair<Map<String, Map<String, String>>, String> {
        val root = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrElse { throw Bad() }
        val rev = root.optString("revision").trim()
        val apps = root.optJSONObject("apps") ?: throw Bad()
        val out = HashMap<String, Map<String, String>>(apps.length())
        val keys = apps.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val o = apps.optJSONObject(id) ?: continue
            val one = HashMap<String, String>(2)
            for (loc in LOCALES) {
                val t = o.optString(loc).trim()
                if (t.isNotEmpty()) one[loc] = t
            }
            if (one.isNotEmpty()) out[id] = one
        }
        return out to rev
    }

    /**
     * 当前界面语言下的简介。没有就返回 null，调用方继续退回 `desc` / `note`。
     *
     * 用 `Locale.getDefault()` 而不是系统 Locale：`L.init()` 之后进程默认 Locale 就是
     * App 内选定的界面语言，简介要跟着界面走（用户在设置页切成英文，简介也该是英文）。
     *
     * 回退链：精确 tag → 语言码 → 繁中转简中 → 英文。繁中必须先看 `zh-TW`：
     * `Locale("zh","TW").language` 是 `zh`，只按 language 取会把繁体用户送进简体稿。
     */
    fun text(a: App): String? {
        val one = map[a.id] ?: return null
        val loc = Locale.getDefault()
        val tag = loc.toLanguageTag().replace('_', '-')
        // Locale("in","ID") 是 Android 资源限定符的旧码，部分版本会原样保留 language
        val lang = loc.language.lowercase(Locale.ROOT).let { if (it == "in") "id" else it }

        one[tag]?.let { return it }
        if (tag.equals("pt-BR", true)) one["pt"]?.let { return it }
        if (lang == "zh") {
            if (tag.startsWith("zh-Hant", true)) one["zh-TW"]?.let { return it }
            return one["zh"] ?: one["en"]
        }
        return one[lang] ?: one["en"]
    }

    /** 与网站 locales.ts / 导出接口 / fetch_summaries.py 的清单一一对应，顺序不要动 */
    private val LOCALES = arrayOf("zh", "en", "zh-TW", "es", "pt", "ru", "id", "hi", "de", "fr", "ja", "ko", "it")
}
