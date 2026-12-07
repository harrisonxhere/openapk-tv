package app.tvhub

import android.content.Context
import android.content.res.Resources
import java.util.Locale

/**
 * 下载链路的选择：封面图（raw.githubusercontent.com）与安装包（github.com/…/releases），
 * 以及应用自己的更新索引，三处都从这里取候选地址。
 *
 * 三种模式（设置 → 下载源，见 [Prefs.source]）：
 * - **自动**（默认）：系统语言是简体中文才走国内镜像，其它语言直连 GitHub；
 * - **直连**：永远先试 GitHub 原链，哪怕超时；
 * - **国内镜像**：永远先试镜像，失败再回退原链。
 *
 * 「自动」的理由：中文电视盒子多半在国内网络里，直连 GitHub 经常超时或只有几十 KB/s；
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

    /** 镜像站点，按国内实测速度排序，**第一个失败自动试下一个**。
     *
     *  2026-12-03 全量实测（同一台机器、同一时刻；16 MB 大文件测分片，3.4 MB 整包测完整性）：
     *
     *  | 源 | 大文件分片 | 整包单流 | 结论 |
     *  |---|---|---|---|
     *  | gh-proxy.org | 3.45 MB/s | 2.5 s，SHA 正确 | **全场景可用，首选** |
     *  | gh.ddlc.top | 5.49 MB/s | 60 s 只下 2.5 MB，卡死 | 仅分片可用 |
     *  | ghproxy.imciel.com | 2.72 MB/s | 60 s 0 字节 | 仅分片可用 |
     *  | gh-proxy.com | 85 KB/s，常假 206 | 慢 | 最后兜底 |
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
     *  但加之前先按上表那样实测「分片 + 整包」两项，只测小文件容易被缓存骗。 */
    private val proxies = listOf(
        "https://gh-proxy.org/",
        "https://gh.ddlc.top/",
        "https://ghproxy.imciel.com/",
        "https://gh-proxy.com/",
    )

    private fun githubHosted(url: String) = url.startsWith(GITHUB) || url.startsWith(RAW)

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

    /** Ordered list to try: mirrors first (when in use), original URL last.
     *
     *  顺序不是死的：上一次**完整下完**的那个镜像排第一（见 [recordOk]）。
     *  公共反代的速度今天和下周能差一个数量级，每次从 gh-proxy.org 重试一遍
     *  等于让用户先白等一轮超时。记住上次成功的那个，失败时再顺着原顺序往下试，
     *  一旦别的源成功就把记忆改写过去 —— 不需要人工干预。 */
    fun candidates(url: String): List<String> =
        if (!githubHosted(url) || !usingMirror()) listOf(url)
        else ordered().map { it + url } + url

    /* ---------------- 上次成功的镜像 ---------------- */

    private const val PREFS = "mirror"
    private const val KEY_LAST_OK = "last_ok"

    @Volatile private var appCtx: Context? = null
    @Volatile private var lastOk: String? = null

    /** 在 Application/Activity 启动时调一次，之后 [candidates] 就能读到记忆值 */
    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        lastOk = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_OK, null)
    }

    /** 上次成功过的镜像排第一，其余保持原顺序（列表里已经没有的忽略） */
    private fun ordered(): List<String> {
        val ok = lastOk ?: return proxies
        if (ok !in proxies) return proxies
        if (!loggedOrder) {
            loggedOrder = true
            android.util.Log.i("Mirror", "prefer last ok mirror: $ok")
        }
        return listOf(ok) + proxies.filter { it != ok }
    }

    @Volatile private var loggedOrder = false

    /** 记录这次是哪个镜像下完的。只认 [proxies] 里的 base，原链直连不记。 */
    fun recordOk(candidate: String) {
        val base = proxies.firstOrNull { candidate.startsWith(it) } ?: return
        if (base == lastOk) return
        lastOk = base
        android.util.Log.i("Mirror", "remember ok mirror: $base")
        appCtx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_LAST_OK, base)?.apply()
    }
}
