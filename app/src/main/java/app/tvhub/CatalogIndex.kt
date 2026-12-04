package app.tvhub

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.GZIPInputStream

/**
 * 远程目录：`catalog.json.gz` + `catalog.json.gz.sig`，由 `.github/workflows/updates.yml`
 * 在 catalog 变更时签名后写到 `updates` release。
 *
 * 为什么要做这条链路：
 *   目录原本只打包在 APK 的 assets 里，编译那一刻就冻住了 —— 收录一款新应用必须重新发版，
 *   用户不升级就永远搜不到。这条链路让目录变成「启动期变量」：首帧仍读内置快照（秒开、
 *   断网可用），首帧后静默拉一次远端快照替换掉。内置那份始终保留作兜底。
 *
 * 为什么要签名（这条链路的全部安全性都压在这里）：
 *   目录走 [Mirror] 的公共反代时，**传输路径不再可信**。目录里同时带着 `apks[].url`
 *   和 `certSha256`，一个坏镜像只要把这两个字段一起改掉，就能让用户装上任意包 ——
 *   而 [Installer.checkSignature] 拿的正是被改过的指纹去校验，等于自废武功。
 *   所以签名校验必须发生在**解压和解析之前**：验签不过就当这次请求失败，
 *   一字节都不解析，继续用内置目录。
 *
 * 验签的是 gzip 原始字节，不是解压后的 JSON：解压后再验签等于让攻击者先决定解析什么。
 */
object CatalogIndex {
    enum class State {
        /** 功能没配（地址或公钥缺失），不发任何请求 */
        DISABLED,
        /** 还没跑过 */
        IDLE,
        /** 正在拉 */
        CHECKING,
        /** 远端和本地一致（304） */
        UP_TO_DATE,
        /** 换上了新的远程目录 */
        UPDATED,
        /** 拉不到 / 验签全失败，继续用内置目录 */
        FAILED,
    }

    var state by mutableStateOf(State.IDLE)
        private set

    /** 最近一次同步的结果说明（新增条数 / 失败原因），空串 = 还没跑过 */
    var note by mutableStateOf("")
        private set

    /** 上次成功同步的时间戳；0 = 从没成功过 */
    var checkedAt by mutableLongStateOf(0L)
        private set

    private lateinit var dir: File
    private lateinit var appCtx: Context

    private val dataFile get() = File(dir, "catalog.json")
    private val sigFile get() = File(dir, "catalog.json.sig")
    private val etagFile get() = File(dir, "etag")

    /** 构建期配置的目录地址（catalog.json.gz 的完整 URL）；空串 = 功能整体关闭 */
    private val url: String get() = BuildConfig.CATALOG_INDEX_URL.trim()

    /** 内置公钥（X.509 / SPKI 的 Base64）。没配 = 不接受任何远程目录 */
    private val pubKey: String get() = BuildConfig.CATALOG_PUBKEY.trim()

    val enabled: Boolean get() = url.isNotEmpty() && pubKey.isNotEmpty()

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        dir = File(ctx.filesDir, "catalog").apply { mkdirs() }
    }

    /**
     * 冷启动先读上次验签通过的缓存，再在首帧后联网刷新。
     *
     * 缓存也要过一遍验签：磁盘不是可信来源（root、恢复备份、换机），
     * 而这份文件直接决定「用户会装什么包」。
     */
    suspend fun refresh(delayMs: Long = 2_500) {
        if (!enabled) { state = State.DISABLED; return }
        loadCache()
        delay(delayMs)
        withContext(Dispatchers.IO) { runCatching { sync() } }
    }

    private suspend fun loadCache() {
        if (!dataFile.isFile || !sigFile.isFile) return
        withContext(Dispatchers.IO) {
            runCatching {
                val gz = dataFile.readBytes()
                val sig = sigFile.readBytes()
                if (!verify(gz, sig)) {
                    /* 缓存被改过：删掉，回落到内置目录 */
                    dataFile.delete(); sigFile.delete(); etagFile.delete()
                    state = State.FAILED
                    note = "本地缓存校验失败，已回退内置目录"
                    return@runCatching
                }
                Catalog.loadRemoteCache(appCtx, gunzip(gz))
                state = State.UP_TO_DATE
                note = "已用上次同步的目录"
            }
        }
    }

    private suspend fun sync() {
        state = State.CHECKING
        /* 签名和目录必须来自同一个源：分开取会让攻击者有机可乘（拿 A 的签名配 B 的内容） */
        for (candidate in Mirror.candidates(url)) {
            try {
                val sig = fetch("$candidate.sig", "", 15_000) ?: continue
                val etag = runCatching { etagFile.readText().trim() }.getOrNull().orEmpty()
                val body = fetch(candidate, etag, 30_000)
                if (body == null) {
                    /* 304：远端目录和本地缓存一致 */
                    state = State.UP_TO_DATE
                    note = "目录已是最新"
                    checkedAt = System.currentTimeMillis()
                    return
                }
                /* 验签失败 = 这个源不可信，换下一个源重试，绝不解析这批字节 */
                if (!verify(body, sig)) continue
                /* 先落盘再替换：中途断电不会留下「内存是新的、磁盘是旧的」 */
                val tmp = File(dir, "catalog.json.tmp")
                tmp.writeBytes(body)
                val sigTmp = File(dir, "catalog.json.sig.tmp")
                sigTmp.writeBytes(sig)
                if (!tmp.renameTo(dataFile) || !sigTmp.renameTo(sigFile)) {
                    tmp.delete(); sigTmp.delete(); continue
                }
                val before = Catalog.apps.size
                Catalog.replaceFromRemote(appCtx, gunzip(body))
                checkedAt = System.currentTimeMillis()
                note = if (Catalog.apps.size >= before) "${Catalog.apps.size - before} 款新增" else "目录已更新"
                state = State.UPDATED
                return
            } catch (_: Exception) {
                // 换下一个候选（镜像 / 原链）
            }
        }
        state = State.FAILED
        note = "拉取失败，继续用内置目录"
    }

    /**
     * 条件请求。
     * @return null = 304（内容没变）；非 2xx 抛异常，让调用方换下一个源。
     */
    private fun fetch(target: String, etag: String, readTimeoutMs: Int): ByteArray? {
        val conn = (URL(target).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "TVHub/${BuildConfig.VERSION_NAME} (Android TV)")
            setRequestProperty("Accept-Encoding", "identity")   // 直接拿 .gz 字节，自己解压
            if (etag.isNotEmpty()) setRequestProperty("If-None-Match", etag)
        }
        return try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) return null
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val raw = conn.inputStream.use { it.readBytes() }
            conn.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }?.let { etagFile.writeText(it) }
            raw
        } finally {
            conn.disconnect()
        }
    }

    /** SHA256withRSA 验签。签的是 gzip 原始字节；任何异常都按「不可信」处理 */
    private fun verify(data: ByteArray, sig: ByteArray): Boolean = runCatching {
        val der = Base64.decode(pubKey, Base64.DEFAULT)
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(data)
            verify(sig)
        }
    }.getOrDefault(false)

    private fun gunzip(raw: ByteArray): ByteArray =
        if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
            GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
}
