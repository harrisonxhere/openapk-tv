package app.openapk

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job as CoroJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

sealed interface Job {
    data class Downloading(val done: Long, val total: Long) : Job {
        val fraction get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    }
    data object Checking : Job
    data object Installing : Job
    data class Failed(val message: String) : Job
    /** 被预检拦下、等用户决定（签名不同）：详情页据此给「先卸载再装 / 仍然尝试」的出口。 */
    data class Held(val message: String) : Job
    /**
     * 上游换过包名，电视上装的是旧包名的那一份：Android 不允许跨包名覆盖安装，
     * 只能先卸旧再装新。等用户确认（卸载会丢掉旧版的设置）。
     *
     * [conflict] 是另一种情况：同包名、不同签名的两个条目（FongMi 官方版 vs WebHTV），
     * 系统同样只允许留一个，走的是同一套「卸载 → 自动接着装」的流程，只是文案不同。
     */
    data class Migrate(
        val message: String,
        val oldPkg: String,
        val conflict: Boolean = false,
        /* 冲突时把「电视上现在装着的那一个」带进对话框，给用户看图标和名字 */
        val otherName: String? = null,
        val otherIcon: String? = null,
    ) : Job
}

object Installer {
    /** 自更新用的任务 id；和 catalog 的 `owner-repo` 形式不会撞 */
    const val SELF_ID = "__self__"

    /** 换源提示，交给应用内 ToastHost 显示。
     *
     *  **不用系统 Toast**：Android TV 上 `Toast.makeText().show()` 会被系统以
     *  `Toast already killed` 取消（2026-12-03 模拟器实测，日志里能看到这条警告，
     *  屏幕上什么都没有）。`ToastHost` 是本项目自己的底部胶囊，跟设置页的
     *  「已切换下载源」等提示同一套视觉，不会被窗口变化打断。
     *  UI 读到后请置空（见 `Screens.OpenApkApp` 的 LaunchedEffect），避免下次进界面又弹一次。 */
    var mirrorNotice by mutableStateOf<String?>(null)

    /** logcat 过滤用：`adb logcat -s OpenApkDl` */
    private const val TAG = "OpenApkDl"

    val jobs = mutableStateMapOf<String, Job>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * 在途下载任务：id → 可取消的协程句柄。
     *
     * 没有它，「取消」就只能把 [jobs] 清掉、界面恢复可点，但下载仍在后台跑完并落盘，
     * 下一次点安装明明该重新选源，却因为目标文件已完整被 `download()` 直接跳过。
     * 所以按钮必须能真正掐掉协程；仅靠 [jobs] 的状态做不到。
     */
    private val tasks = HashMap<String, CoroJob>()

    /** 和 [tasks] 一一对应，但要在取消时先于协程 cancel 拿到它去断连接 */
    private val tokens = HashMap<String, CancelToken>()

    /**
     * 每个任务的取消令牌：携带在途连接集合。
     *
     * 为什么要同时有「协程取消」和「主动 disconnect」：下载卡在 `input.read()` 这种
     * 阻塞 IO 上时，协程的 cancel 打断不了 socket（看门狗那段有同样的注释）。
     * 取消时必须把连接全断开，read 才会立刻抛异常退出；再配合 [Cancelled] 在循环里
     * 主动检查，两步缺一不可 —— 只断连接、不检查，会被 `download()` 当成「换源」
     * 继续跑下一个候选；只取消协程、不断连接，用户点了取消还在后台偷偷下完。
     */
    private class CancelToken {
        @Volatile var cancelled = false
        val conns = ConcurrentHashMap.newKeySet<HttpURLConnection>()

        fun cancel() {
            cancelled = true
            conns.forEach { runCatching { it.disconnect() } }
        }

        fun check() {
            if (cancelled) throw Cancelled()
        }
    }

    /** 内部控制信号，不展示给用户：被 [CancelToken] 抛出，catch 里据此不显示「安装失败」。 */
    private class Cancelled : IOException("cancelled by user")

    /**
     * 在途安装：id → 包名。
     *
     * 为什么需要它：PackageInstaller 的最终结果由 `InstallResultReceiver` 回传，但**部分
     * TV ROM 不会回**——用户从系统确认框点「安装」之后，session 换成系统安装器在跑，我们的
     * PendingIntent 再也收不到 STATUS_SUCCESS。于是一条 `Job.Installing` 会永远留在 [jobs]
     * 里：界面一直显示「正在安装」，`busy()` 也一直为真，用户再也点不动这个应用。
     * 包安装广播（PACKAGE_ADDED / REPLACED）是唯一可靠的落地信号，用它收尾。
     */
    private val installingPkg = HashMap<String, String>()
    private var watcher: BroadcastReceiver? = null

    /** 当前前台 Activity。Android 10+ 禁止后台启动 Activity：PackageInstaller 的确认框
     *  如果从 [InstallResultReceiver] 的 BroadcastReceiver context 直接 startActivity，
     *  第一个弹窗一出现我们的主界面就退到后台，后面几个确认框会被系统静默丢掉，
     *  只剩「正在安装」挂着；用户取消回到前台再点安装才又能弹，就是这个原因。 */
    private var foreground: Activity? = null

    /** 最近一个还活着的 Activity。和 [foreground] 的区别见 [launcher]：
     *  小米电视（MiTV Android 9）连装几个包时实测过系统安装确认页抢焦点失败、窗口被压到本应用下面，
     *  AMS 把那条确认页当 resumed、本应用永远停在 paused——onResume 不再回调，[foreground] 一直为 null，
     *  之后所有确认框都只能塞进 [pendingConfirm] 等一个不会来的 resume，表现为「再也不弹窗」。 */
    private var aliveActivity: Activity? = null

    /** 当前任务创建的系统安装会话：id → sessionId。取消 / 失败 / 超时时要主动 abandon，
     *  否则会话以 sealed 状态长期留在 PackageInstaller 里（这台电视上攒了 148 个），
     *  每个都占着一份 stage 目录；卡死的确认页也会一直挂着。 */
    private val sessionIds = ConcurrentHashMap<String, Int>()

    /** 能用来启动系统确认框的 Activity。除了正常前台，还接受「AMS 认为 paused、但窗口仍在焦点上」
     *  的存活 Activity：此时按键仍派给本界面（用户就在我们界面上点安装），
     *  在这种窗口上 startActivity 是系统允许的；真正退到后台时 hasWindowFocus() 为 false，照旧排队等 resume。 */
    private fun launcher(): Activity? {
        val fg = foreground
        if (fg != null && !fg.isFinishing && !fg.isDestroyed) return fg
        val alive = aliveActivity ?: return null
        if (alive.isFinishing || alive.isDestroyed) return null
        return if (alive.window?.decorView?.hasWindowFocus() == true) alive else null
    }

    /** 丢弃某任务名下的系统安装会话（已结束的会话系统已删，runCatching 兜住即可） */
    private fun dropSession(id: String) {
        val sid = sessionIds.remove(id) ?: return
        val c = appCtx ?: return
        runCatching { c.packageManager.packageInstaller.abandonSession(sid) }
    }

    /** 收到 STATUS_PENDING_USER_ACTION 时不在前台、没能弹出的确认 Intent：等回到前台再弹。 */
    private val pendingConfirm = LinkedHashMap<String, Intent>()

    /** 串行安装会话：下载仍然并发，但「向 PackageInstaller 提交」一次只做一个。
     *  同时 commit 多个会话时，系统确认框会互相顶掉，且部分 TV ROM 只保留一个 pending 会话。 */
    private class QueuedInstall(val id: String, val pkg: String, val file: File, val app: App)
    private val installQueue = ArrayDeque<QueuedInstall>()
    private var activeInstall: String? = null
    private var appCtx: Context? = null

    /** 提交到落地之间的兜底时限：超时就把「正在安装」放掉，避免按钮永久卡死 */
    private const val INSTALL_TIMEOUT = 3 * 60_000L

    /** 注册一次包安装广播与 Activity 生命周期监听（进程级常驻）。重复调用是空操作。 */
    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        if (watcher != null) return
        /* 新进程启动时本应用名下的系统安装会话全是上一轮遗留的孤儿（进程都换了，内存里没有在途任务）：
           卡死 / 撤掉的确认页不会自己 abandon，留着只会白占 stage 目录并可能继续压制确认框。
           逐一丢弃；不是本应用创建的会话系统会拒绝（SecurityException），runCatching 忽略。 */
        runCatching {
            val pi = c.packageManager.packageInstaller
            pi.allSessions.forEach { s -> runCatching { pi.abandonSession(s.sessionId) } }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                val id = installingPkg.entries.firstOrNull { it.value == pkg }?.key ?: return
                settle(c.applicationContext, id)
            }
        }
        runCatching { c.registerReceiver(r, filter) }.onSuccess { watcher = r }
        if (c is Application) c.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                foreground = activity
                aliveActivity = activity
                /* 等 resume 走完再补弹被后台启动限制拦下的确认框 */
                Handler(Looper.getMainLooper()).post { flushPendingConfirm() }
            }
            override fun onActivityPaused(activity: Activity) {
                if (foreground === activity) foreground = null
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                aliveActivity = activity
            }
            override fun onActivityStarted(activity: Activity) {
                aliveActivity = activity
            }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (aliveActivity === activity) aliveActivity = null
                if (foreground === activity) foreground = null
            }
        })
    }

    /** 包已落地：稍等 PMS 的版本号稳定，再清任务，让界面按新版本重算「打开 / 更新」 */
    private fun settle(ctx: Context, id: String) {
        if (jobs[id] != Job.Installing) return
        scope.launch {
            delay(350)
            put(id, null)
            Device.tick++
            releaseInstall(id)
        }
    }

    /**
     * 进入「安装中」并挂 watchdog。兜底分三种结局：
     * 包已装好且版本不落后 → 当成功；包在了但版本仍旧 → 也算落地（可能用户装的是旧包）；
     * 包根本没出现 → 静默放掉，按钮回到可点，别让用户面对一个永远转圈的界面。
     */
    private fun markInstalling(ctx: Context, id: String, app: App, pkg: String = app.pkg) {
        installingPkg[id] = pkg
        put(id, Job.Installing)
        scope.launch {
            delay(INSTALL_TIMEOUT)
            if (jobs[id] != Job.Installing || installingPkg[id] != pkg) return@launch
            Device.tick++                                  // 先把包列表快照打失效
            if (Device.installed(ctx, pkg) != null) finished(id)
            else {
                /* 3 分钟都没落地：别让那条 sealed 会话烂在系统里，丢掉它（卡住的确认页也该跟着结束） */
                dropSession(id)
                put(id, null); Device.tick++; releaseInstall(id)
            }
        }
    }

    /** 把一个已下好的包排进安装队列；队空且无在途会话时立刻提交 */
    private fun enqueueInstall(item: QueuedInstall) {
        val first = synchronized(installQueue) {
            if (activeInstall == null && installQueue.isEmpty()) {
                activeInstall = item.id
                true
            } else {
                installQueue.addLast(item)
                false
            }
        }
        if (first) commitNext(item)
    }

    /** 从队列里取消一个尚未提交的任务（用户点了取消） */
    private fun dropQueued(id: String) {
        synchronized(installQueue) { installQueue.removeAll { it.id == id } }
    }

    /** 一个安装会话结束：放掉队首，按顺序提交下一个 */
    private fun releaseInstall(id: String) {
        synchronized(pendingConfirm) { pendingConfirm.remove(id) }
        if (activeInstall == null && installQueue.isEmpty()) return
        val next = synchronized(installQueue) {
            if (activeInstall != id) null
            else {
                activeInstall = null
                installQueue.removeFirstOrNull()
            }
        } ?: return
        activeInstall = next.id
        commitNext(next)
    }

    /** 提交下一个安装会话：markInstalling 必须在主线程写 Compose 状态，commit 在 IO */
    private fun commitNext(item: QueuedInstall) {
        val c = appCtx ?: return
        markInstalling(c, item.id, item.app, item.pkg)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { commit(c, item.pkg, item.id, item.file) }
            } catch (e: Exception) {
                /* 写会话 / commit 失败时可能已经建了会话：丢掉再交给系统安装界面兜底 */
                dropSession(item.id)
                /* 系统安装器提交失败（部分 ROM 会直接拒）：交给系统安装界面兜底 */
                if (!handOff(c, item.id, item.file)) {
                    failed(item.id, e.message ?: str(R.string.err_generic))
                }
                releaseInstall(item.id)
            }
        }
    }

    /**
     * 系统安装确认框。只能在前台 Activity 里启动；否则 Android 10+ 后台启动限制会静默丢弃，
     * 表现为「正在安装」一直挂着、没有弹窗。被拦下的先存起来，回到前台再按序弹出。
     */
    fun showConfirm(id: String, confirm: Intent, apk: File?) {
        val act = launcher()
        if (act == null) {
            synchronized(pendingConfirm) { pendingConfirm[id] = confirm }
            return
        }
        synchronized(pendingConfirm) { pendingConfirm.remove(id) }
        val shown = runCatching {
            act.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!shown) {
            val handed = apk != null && handOff(act, id, apk, keepState = true)
            if (!handed) failed(id, str(R.string.err_blocked))
            releaseInstall(id)
        }
    }

    /** 回到前台：补弹之前被后台启动限制拦下的确认框，一次只弹一个 */
    private fun flushPendingConfirm() {
        val act = launcher() ?: return
        val entry = synchronized(pendingConfirm) {
            pendingConfirm.entries.firstOrNull()?.let { e ->
                pendingConfirm.remove(e.key)
                e.key to e.value
            }
        } ?: return
        val shown = runCatching {
            act.startActivity(entry.second.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!shown) {
            failed(entry.first, str(R.string.err_blocked))
            releaseInstall(entry.first)
        }
    }

    /**
     * 回到前台时对一次账：用户可能刚在系统安装界面装完就切回来了，而包安装广播在我们
     * 恢复之前就发过了（进程被系统挂起时收不到）。只要包真的在了、版本也不落后，就收掉。
     */
    fun reconcile(ctx: Context) {
        if (installingPkg.isEmpty()) return
        for ((id, pkg) in installingPkg.toMap()) {
            if (jobs[id] != Job.Installing) continue
            /* 自更新装完本进程会被替换重启，不存在「回到前台还挂着旧状态」这回事 */
            if (id == SELF_ID) continue
            val now = Device.installed(ctx, pkg) ?: continue
            val app = Catalog.apps.firstOrNull { it.id == id } ?: continue
            if (!UpdateIndex.needsInstall(app, now)) finished(id)
        }
    }

    fun busy(id: String) = jobs[id].let { it is Job.Downloading || it == Job.Checking || it == Job.Installing }

    /** 是否还有任务在跑（下载 / 校验 / 安装）。
     *  **刻意用独立的 `mutableStateOf`，而不是从 `jobs.values` 现算**：后者要依赖
     *  SnapshotStateMap 的集合读取被 Compose 追踪，实测存在「已经在下载、窗口却没拿到
     *  KEEP_SCREEN_ON」的漏触发；这里每一次任务变更都由 [put] 主动刷新，读取方拿到的
     *  就是一个普通 State<Boolean>，不会漏。
     *  `MainActivity` 用它给窗口挂 FLAG_KEEP_SCREEN_ON，避免电视在安装途中进屏保/休眠把下载掐断。 */
    var active by mutableStateOf(false)
        private set

    /** 所有对 [jobs] 的写入都走这里，顺带同步 [active]。 */
    /* 下载进度限频：每收到一块数据就 put 一次，所有读进度的界面都跟着重组（一秒几十次）。
       现在同一任务最多每 250 ms 推一次，下载完（done == total）那一下总是推出去 */
    private val lastProgressAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun progress(id: String, done: Long, total: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        val last = lastProgressAt[id] ?: 0L
        if (done < total && now - last < 250) return
        lastProgressAt[id] = now
        put(id, Job.Downloading(done, total))
    }

    private fun put(id: String, job: Job?) {
        if (job == null) jobs.remove(id) else jobs[id] = job
        /* 离开安装态就别再等包安装广播了，否则旧任务会一直占着 busy() */
        if (job != Job.Installing) installingPkg.remove(id)
        active = jobs.values.any { it is Job.Downloading || it == Job.Checking || it == Job.Installing }
    }

    /* API 26 才有「安装未知应用」运行时权限；Android 6/7 直接允许侧载 */
    fun canInstall(ctx: Context) =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** 特权通道就绪时跳过「安装未知应用」开关；显式选了不可用通道则提前给原因 */
    private fun applyGate(ctx: Context, appCtx: Context, id: String): Boolean {
        val gate = ElevatedInstall.gate(appCtx)
        if (gate.ok) return true
        put(id, Job.Failed(gate.message ?: str(R.string.err_generic)))
        gate.ask?.invoke()
        return false
    }

    fun openInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
            .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    /**
     * @param force 用户看过「签名不同」的说明、选了「仍然尝试」：跳过签名预检，交给系统拒绝并回显原文
     */
    fun start(ctx: Context, requested: App, force: Boolean = false, pinned: Boolean = false) {
        val appCtx = ctx.applicationContext
        if (busy(requested.id)) return
        if (pinned) {
            startNow(appCtx, requested, force, pinned = true)
            return
        }
        /* 安装前预检：尽量把目标版本刷新到最新再选包，避免拿过期索引装了旧包、
           装完立刻又提示更新。期间占住 Job.Checking（按钮转圈、防重复点）；
           用 token 做身份校验，取消或另一个任务接管后旧协程不会继续推进。 */
        val token = CancelToken()
        tokens[requested.id] = token
        put(requested.id, Job.Checking)
        val task = scope.launch {
            try {
                val indexOk = UpdateIndex.ensureFresh()
                if (tokens[requested.id] !== token || jobs[requested.id] != Job.Checking) return@launch
                /* 索引刷新成功且已有该应用条目时不必再直查（probe 只会白跑一次 latest）；
                   索引不可用或该应用不在索引里（绝大多数未变更应用）才补一次单应用直查 */
                if (!indexOk || UpdateIndex.latest[requested.id] == null) {
                    DirectCheck.checkOne(requested)
                }
                if (tokens[requested.id] !== token || jobs[requested.id] != Job.Checking) return@launch
                put(requested.id, null)
                startNow(appCtx, requested, force, pinned = false)
            } finally {
                /* startNow 会换上新的 token/task，这里按身份清理，不会误删新任务 */
                if (tokens.remove(requested.id, token)) {
                    if (tasks[requested.id] === this) tasks.remove(requested.id)
                }
            }
        }
        tasks[requested.id] = task
    }

    private fun startNow(ctx: Context, requested: App, force: Boolean, pinned: Boolean) {
        /* 装哪个包以更新索引为准：catalog 里的 apks 是打包那天的，
           索引里才有最新 Release 的下载地址。没配置索引 / 没更新时原样返回。
           pinned = 用户指定了版本（安装历史版本）：原样装，别被索引换回最新版 */
        val app = if (pinned) requested else UpdateIndex.effective(requested)
        val appCtx = ctx.applicationContext
        if (busy(app.id)) return
        /* 安装前预检：架构 / 最低系统装不上的，连安装权限都不要问，更不要下几十 MB。
           以前选包逻辑会在「没有可用变体」时退回全量，结果下载完才由系统报不支持。 */
        val choice = chooseApk(app)
        if (choice.compat != ApkCompat.OK) {
            put(app.id, Job.Failed(compatMessage(choice)))
            return
        }
        if (!applyGate(ctx, appCtx, app.id)) return
        /* 先选包，再决定装给谁：一个 Release 里可能既有 Android 4.x 专用的 lite
           （包名 app.orchard.tv.lite），也有 5.0+ 的 standard（app.orchard.tv）。
           选包和版本判定共用 [pickApk]，两边口径不一致就会出现「按 2.24 提示更新、
           实际装的是 lite 1.46」这种永远追不上的状态。 */
        val apk = choice.apk
        /* 索引里这条 Release 没有这个包（上游把某个变体下掉了）：别拿空地址去下载，
           直接说清楚，别让用户对着一个转圈的按钮等超时 */
        if (apk.url.isBlank()) {
            put(app.id, Job.Failed(str(R.string.err_no_apk)))
            return
        }
        val targetPkg = apk.pkg ?: app.pkg
        /* 同包名的另一个条目已经装着（FongMi 官方版 vs WebHTV，签名不同）：
           覆盖安装必然被系统拒，55 MB 下完再报错太浪费，这里直接拦住。 */
        Device.installed(appCtx, targetPkg)?.let { inst ->
            Catalog.sibling(app, inst)?.let { other ->
                put(app.id, Job.Migrate(
                    str(R.string.conflict_body, other.name, other.repo, app.name),
                    targetPkg, conflict = true,
                    otherName = other.name,
                    otherIcon = other.art.banner ?: other.art.icon,
                ))
                return
            }
            /* 降级保护：上游同一个 Release 可能给老系统单独编包（BT 的 api19-22 包
               versionCode 60 比现代系统用的 universal 59 还大）。已装的老系统变体在
               现代电视上覆盖装 universal 时，59 < 60 会被系统以
               INSTALL_FAILED_VERSION_DOWNGRADE 拒绝；提前拦住并说清楚原因，
               别等下载完几十 MB 才吐一串英文。apk.code 为 0 表示没注解，不知道就不拦。 */
            if (apk.code > 0L && inst.versionCode > 0L && apk.code < inst.versionCode) {
                put(app.id, Job.Failed(str(
                    R.string.err_downgrade,
                    inst.versionName ?: "?",
                    inst.versionCode,
                    apk.ver ?: app.versionName ?: app.version,
                    apk.code,
                )))
                return
            }
        }
        /* 选中的包和电视上那份不是同一个包名（Aerial lite → standard）：覆盖安装必然被系统
           以 `specified package` 拒绝。这里先问一句，确认后走「卸旧 → 装新」。
           注意判据是「要装的包没装、旧包名装了」——两个都在时按正常更新处理，别误卸。 */
        if (Device.installed(appCtx, targetPkg) == null) {
            Device.staleAs(appCtx, app)?.let { (oldPkg, _) ->
                put(app.id, Job.Migrate(str(R.string.migrate_body, app.name, oldPkg, targetPkg), oldPkg))
                return
            }
        }
        val file = File(Device.cacheDir(appCtx), "${app.id}-${app.version}-${apk.abi}.apk")
        val token = CancelToken()
        tokens[app.id] = token
        put(app.id, Job.Downloading(0, apk.size))
        val task = scope.launch {
            try {
                download(appCtx, apk, file, token) { done, total -> progress(app.id, done, total) }
                put(app.id, Job.Checking)
                /* force 只在用户看过「签名不同」的说明、主动选「仍然尝试」时传 true：
                   预检已经给过结论，再挡一次就变成死循环，交给系统去拒绝并回显原文。 */
                if (!force) {
                    val held = withContext(Dispatchers.IO) { checkSignature(appCtx, app, targetPkg, file) }
                    if (held != null) {
                        put(app.id, Job.Held(held))
                        return@launch
                    }
                }
                /* 只把下载好的包排进串行安装队列：多个应用同时「全部更新」时，
                   确认框一次只弹一个，装完上一个再提交下一个（见 [installQueue]） */
                enqueueInstall(QueuedInstall(app.id, targetPkg, file, app))
            } catch (e: Cancelled) {
                /* 用户主动取消：不弹失败、不改状态（cancel() 已经清过） */
            } catch (e: Exception) {
                put(app.id, Job.Failed(e.message ?: str(R.string.err_generic)))
            } finally {
                /* 用 token 做身份校验：取消时 token 已被 cancel() 拿走，这里 remove 返回 false，
                   不会再动 task；新任务若已启动，它的 token/task 也不能被这一轮旧协程删掉。 */
                if (tokens.remove(app.id, token)) tasks.remove(app.id)
            }
        }
        tasks[app.id] = task
    }

    /**
     * 更新 OpenAPK TV 自己。和目录应用走同一条下载 + PackageInstaller 链路，
     * 但**不做** certSha256 比对：Android 本身就会拒绝签名不一致的覆盖安装，
     * 这里再挡一次，反而会在「将来换正式签名」时把用户卡在装不上的状态。
     */
    fun startSelfUpdate(ctx: Context, apk: Apk) {
        val appCtx = ctx.applicationContext
        if (busy(SELF_ID)) return
        if (!applyGate(ctx, appCtx, SELF_ID)) return
        val file = File(Device.cacheDir(appCtx), "openapk-${apk.name}")
        val token = CancelToken()
        tokens[SELF_ID] = token
        put(SELF_ID, Job.Downloading(0, apk.size))
        val task = scope.launch {
            try {
                download(appCtx, apk, file, token) { d, t -> progress(SELF_ID, d, t) }
                /* 换过包名的新版本装不进来：安装会话是按**当前**包名开的，而 APK 里写的是
                   新包名，系统会在 commit 之后异步回 INSTALL_FAILED_INVALID_APK
                   「specified package app.xxx does not match…」，用户只看到一串原文。
                   下载完先读一眼 APK 的包名，不一致就直接交给系统安装器按「另一个应用」装 ——
                   这是唯一可行的路径（覆盖安装跨包名本来就不允许）。 */
                val declared = withContext(Dispatchers.IO) { declaredPackage(appCtx, file) }
                if (declared != null && declared != appCtx.packageName) {
                    val note = str(R.string.self_pkg_changed, declared)
                    put(SELF_ID, Job.Failed(note))
                    if (!handOff(appCtx, SELF_ID, file, keepState = true)) {
                        put(SELF_ID, Job.Failed(str(R.string.self_pkg_changed_manual, declared)))
                    }
                    return@launch
                }
                /* 自更新也登记包名：装完一样可能收不到 InstallResultReceiver 的终态 */
                installingPkg[SELF_ID] = appCtx.packageName
                put(SELF_ID, Job.Installing)
                try {
                    withContext(Dispatchers.IO) { commit(appCtx, appCtx.packageName, SELF_ID, file) }
                } catch (e: Exception) {
                    if (!handOff(appCtx, SELF_ID, file)) throw e
                }
            } catch (e: Cancelled) {
                /* 用户主动取消 */
            } catch (e: Exception) {
                put(SELF_ID, Job.Failed(e.message ?: str(R.string.err_generic)))
            } finally {
                if (tokens.remove(SELF_ID, token)) tasks.remove(SELF_ID)
            }
        }
        tasks[SELF_ID] = task
    }

    private suspend fun download(
        ctx: Context, apk: Apk, file: File, token: CancelToken, progress: (Long, Long) -> Unit,
    ) {
        /* 直查解析出来的体积是网页展示值（`3.12 MB`，四舍五入），先 HEAD 取一次精确 Content-Length：
           近似值既切不准 Range 分片（差几百字节就会截掉包尾），也无法判断缓存是否完整。
           取不到就只走单流，不拿近似值去算分片。 */
        var size = apk.size
        var exact = apk.sizeExact
        if (!exact) {
            withContext(Dispatchers.IO) { resolveExactSize(apk.url) }.takeIf { it > 0 }?.let {
                size = it
                exact = true
            }
        }
        /* 完整缓存（.part 已改名过来）直接复用：精确体积必须等长；
           体积未知 / 近似时只要非空就信它（正式文件只在下载完成后改名生成） */
        if (file.exists() && file.length() > 0 && (!exact || file.length() == size)) return
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            val meta = File(part.path + ".meta")
            var lastFailure: String? = null
            /* 体积是近似值（HEAD 全失败才会到这里）：不能拿残留 .part 的长度当续传偏移
               （分片残留是预分配到全长的），清掉上次断点从头下，避免误拼/416。 */
            if (!exact) {
                part.delete()
                meta.delete()
            }
            /* 有没有候选是「分片走不通」的。全部试完后要拿一个源做纯单流兜底 ——
               如果整个网络环境都不认 Range（某些代理会把 206 改成 200），
               分片这条路一条也走不通，但不能因此让用户下不了包。 */
            var sawRangeUnsupported = false
            // Mirrors first, original GitHub URL last. A half-downloaded file must
            // never be handed to the next candidate (or to PackageInstaller) —
            // but a half-downloaded .part is kept across candidates/retries so a
            // flaky TV network can resume instead of starting over every time.
            // 2026-12-20：历史评分排出的顺序是「平均经验」，不是「此刻路况」。真正开始分片
            // 分片下载前，并行探一圈候选池前几名的 TTFB（首字节时间），谁现在握手快就排谁
            // 在前面——比挨个顺序试、超时了才知道换源快得多。探测失败不影响正确性，只影响顺序。
            val candidates = Mirror.probeReorder(Mirror.candidates(apk.url))
            if (BuildConfig.DEBUG) Log.i(
                TAG, "candidates=${candidates.size} first=${hostOf(candidates.first())} " +
                    "all=" + candidates.joinToString(" → ", transform = ::hostOf),
            )
            /* 已经下到多少字节。**不能用 .part 的长度**：分片下载会把文件预分配到全长，
               长度从第一秒起就等于总大小。只能记进度回调里的值。
               有上次失败留下的断点时从这里接着算：否则已下字节会被算进第一个候选的速度评分，
               「快下完同源重试」的 70% 判定也会按 0 起算。 */
            val got = java.util.concurrent.atomic.AtomicLong(0)
            if (exact) Plan.read(meta, size)?.let { got.set(it.totalDone()) }
            for ((i, candidate) in candidates.withIndex()) {
                token.check()
                val next = candidates.getOrNull(i + 1)
                var attempt = 0
                /* 这个源从开始到结束的墙钟时间 + 期间实际下到的字节 → 平均 bps，
                   交给 Mirror 做线路评分。同源重试（continue）不重置计时：评分关心
                   「从这个源拿完整包要多久」，重试和等待都算它的成本。 */
                val startedAt = System.currentTimeMillis()
                val gotStart = got.get()
                fun measuredBps(): Double {
                    val secs = (System.currentTimeMillis() - startedAt) / 1000.0
                    val bytes = got.get() - gotStart
                    return if (secs >= 0.5 && bytes > 0) bytes / secs else 0.0
                }
                while (true) {
                    try {
                        fetchApk(ctx, candidate, part, size, exact, token) { d, t ->
                            got.set(d)
                            progress(d, t)
                        }
                        token.check()
                        if (!part.renameTo(file)) throw IOException(str(R.string.err_save))
                        /* 记下这个源的速度与成功，供下次按 score 重排 */
                        val bps = measuredBps()
                        Mirror.recordOk(candidate, bps)
                        if (BuildConfig.DEBUG) Log.i(
                            TAG, "download ok source=${hostOf(candidate)} " +
                                "avg=${"%.0f".format(bps / 1024)}KB/s",
                        )
                        meta.delete()
                        return@withContext
                    } catch (e: Cancelled) {
                        throw e
                    } catch (e: RangeUnsupported) {
                        /* 这个源的分片走不通。**不在同源退回单流**：gh.ddlc.top / ghproxy.imciel.com
                          这类源分片能跑 3–5 MB/s、普通 GET 却会卡满 60 s（2026-12-03 实测），
                          硬退单流等于把 6 秒的看门狗换成 60 秒的读超时。直接换下一个候选：
                          快源留给分片，全场景源（gh-proxy.org）留给单流。
                          **不清 .part/.meta**：断点是上一个源已经下到的字节，换一个支持 Range
                          的源可以从断点接着下，不必从头再来（见 DECISIONS §140）。 */
                        token.check()   /* 断连后的异常别被当成「这个源不行」再换源 */
                        sawRangeUnsupported = true
                        Mirror.recordFail(candidate)
                        lastFailure = e.message
                        if (next != null) toastSwitch(candidate, next)
                        break
                    } catch (e: SourceHttpError) {
                        /* 429 / 403 / 5xx：这个源此刻不可用。不是用户取消，也不说明「Range
                           走不通」（不置 sawRangeUnsupported）；同样保留断点换下一个源。 */
                        token.check()
                        Mirror.recordFail(candidate)
                        lastFailure = e.message
                        if (next != null) toastSwitch(candidate, next)
                        break
                    } catch (e: Exception) {
                        /* 取消会主动 disconnect，read 抛 SocketException 落到这里。
                           不 token.check() 的话会被当成网络失败，继续试下一个源，
                           还弹「已切换下载源」——用户刚点完取消就看到换源提示。 */
                        token.check()
                        lastFailure = e.message
                        /* 快下完时别急着换源：公共镜像经常在最后几片断流，而 .part/.meta
                           都还在，重试同一个源是从断点接着下；换源也接着下（§140）。 */
                        val ratio = if (size > 0) got.get().toDouble() / size else 0.0
                        if (ratio >= RESUME_RETRY_RATIO && attempt < RESUME_RETRIES) {
                            attempt++
                            Log.i(TAG, "retry same mirror at ${(ratio * 100).toInt()}% (try $attempt): " +
                                hostOf(candidate))
                            delay(500L * attempt)
                            continue
                        }
                        if (next != null) toastSwitch(candidate, next)
                        Mirror.recordFail(candidate)   /* 只有放弃这个源才记失败，同源重试上方 continue 不算 */
                        break
                    }
                }
            }
            /* 所有候选都撑不起分片、而且**一个字节都没下到**：拿首选源走一次纯单流
               （不带 Range，不会再触发看门狗）。路的初衷是「整个网络都不认 Range」，
               这种情况分片进度必然是 0。已有分片断点时绝不能走单流：fetchSingle 会把预分配的
               .part 删掉重写，断点就白留了 —— 保留断点让下次点击续传（§144）。 */
            if (sawRangeUnsupported && candidates.isNotEmpty() && got.get() <= 0) {
                token.check()
                try {
                    fetchSingle(candidates.first(), part, size, token) { d, t ->
                        got.set(d)
                        progress(d, t)
                    }
                    token.check()
                    if (part.renameTo(file)) {
                        /* 单流兜底成功：速度记 0（单流本就慢，不该靠它把 score 顶高），
                           但记一次 ok 说明这个源可用。下一次仍优先用分片更快的源。 */
                        Mirror.recordOk(candidates.first(), 0.0)
                        meta.delete()
                        return@withContext
                    }
                } catch (e: Cancelled) {
                    throw e
                } catch (e: Exception) {
                    token.check()
                    lastFailure = e.message
                }
            }
            /* 全部候选都试完仍失败：**保留 .part/.meta 断点**，用户再点安装/更新时从断点续下
               （见 DECISIONS §144）。完全零进展时没有可续的东西，空文件/全零计划反而白占缓存，
               才清掉。用户想主动丢弃断点可在设置里「清理缓存」。 */
            if (got.get() <= 0) {
                part.delete()
                meta.delete()
            }
            throw IOException(lastFailure ?: str(R.string.err_download_all))
        }
    }

    /** 换源时提示一句。下载面板可能在设置页、也可能在详情页，用户不一定盯着那一行，
     *  静默换源会让人以为卡住了。走应用内 ToastHost，原因见 [mirrorNotice]。 */
    private fun toastSwitch(from: String, to: String) {
        val fromHost = hostOf(from)
        val toHost = hostOf(to)
        Log.i(TAG, "switch mirror: $fromHost → $toHost")
        /* **必须在主线程写**：download() 跑在 Dispatchers.IO，跨线程写 Compose 的
           mutableStateOf 不保证触发重组（实测：日志有、屏幕没提示）。 */
        val msg = str(R.string.dl_switch_source, fromHost, toHost)
        Handler(Looper.getMainLooper()).post { mirrorNotice = msg }
    }

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host ?: url }.getOrDefault(url)

    /** 单个连接在公共镜像上通常只有 100–200 KB/s。2026-11-30 在国内网络实测 gh-proxy.com
     *  拉同一个 30 MB Release：单流 124 KB/s、4 路 568 KB/s、8 路 1.27 MB/s、16 路 1.87 MB/s，
     *  而同一条线路走国内 CDN 是 15 MB/s —— 瓶颈是「一个 TCP 连接能跑多快」，不是用户带宽。
     *  所以这里按 Range 分片并发拉，是唯一有效的提速手段。
     *
     *  **门槛是 1 MB，不是 4 MB。** 原来写 4 MB 是怕「小包多开连接反而更慢」，但那是按
     *  10 MB/s 的链路估的：镜像一旦掉到 5 KB/s 量级（2026-12-02 实测 gh-proxy 就这个速度），
     *  3.4 MB 的自更新包走单流要 11 分钟，4 路能砍到 3 分钟以内 —— 这时候多开连接的开销
     *  完全不值一提。分片数由 [Plan.chunkOf] 兜底（片小按 1 MB 起，小包自然只有 3–4 片）。 */
    private const val PARALLEL_MIN = 1L * 1024 * 1024

    /** 路数按体积分档。没有无脑拉满：公共镜像会按 IP 风控并发，电视台式机也扛不住十几条
     *  TCP 抢同一个信道。
     *
     *  分档位置来自 2026-11-30 的小米电视 MiTV-NSOP0（4 核 / Android 9 / 1920×1080）实测，
     *  同一个 30.3 MB 的包、同一个镜像、交替各跑 3–4 次：
     *
     *  | 路数 | 耗时中位数 | 平均速率 |
     *  |---|---|---|
     *  | 4 | 27.2 s | 1.09 MB/s |
     *  | 6 | 19.2 s | 1.55 MB/s |
     *  | 8 | 13.4 s | 2.17 MB/s |
     *
     *  8 路在这个体积上就已经明显划算，所以分档线下移到 24 MB —— 目录里绝大多数包都在
     *  24 MB 以上，按 96 MB 起才给 8 路等于把收益全让掉了。CPU 不是瓶颈：8 路平均占
     *  1.14 核（共 4 核），每 MB 的 CPU 时间与 4 路持平（约 0.53 CPU 秒/MB），
     *  说明开销在解密和落盘，而不在连接数。
     *
     *  [BuildConfig.LANE_OVERRIDE] 是实测用的开关（`-Popenapk.lanes=N`），发版恒为 0。 */
    private fun laneCount(size: Long) = when {
        BuildConfig.LANE_OVERRIDE > 0 -> BuildConfig.LANE_OVERRIDE
        size >= 24L * 1024 * 1024 -> 8
        else -> 4
    }

    /** 分片计划：把文件切成 [count] 个等大的 [chunk]，`done[i]` 是第 i 片已完成的字节数。
     *
     *  为什么是「切片 + 抢占」而不是「均分给固定几条连接」：实测把 34 MB 均分给 6 条连接时，
     *  各条速度差 3–5 倍（镜像不同边缘节点），快的那几条下完就闲着，最后只剩一条 120 KB/s
     *  的连接在收尾 —— 进度表上就是 80% 之后开始爬。切片之后谁空谁取下一片，尾巴被摊平。
     *
     *  片数上限 64：每片都要多一次 Range 握手（TTFB 1–2 s），片太小的话光握手就吃掉几秒。
     */
    private class Plan(val size: Long, val chunk: Long, val count: Int) {
        val done = Array(count) { AtomicLong(0) }

        fun start(i: Int) = i * chunk
        fun end(i: Int) = minOf(size - 1, start(i) + chunk - 1)
        fun len(i: Int) = end(i) - start(i) + 1
        fun totalDone() = (0 until count).sumOf { done[it].get() }
        fun complete() = (0 until count).all { done[it].get() >= len(it) }

        companion object {
            private const val MB = 1024L * 1024
            private const val TARGET_CHUNKS = 96

            /* 片小一点，尾巴才短：队列空了以后剩最后 [laneCount] 片，它们必须能同时跑，
               否则收尾那一段又退回单连接速度（实测 2 MB 片在 100 KB/s 的连接上要多花 20 s）。
               代价是每片多一次请求，这条由「读完不 disconnect、连接放回池子复用」抵掉。 */
            fun chunkOf(size: Long) = (size / TARGET_CHUNKS).coerceIn(1 * MB, 8 * MB)

            fun fresh(size: Long): Plan {
                val c = chunkOf(size)
                return Plan(size, c, ((size + c - 1) / c).toInt())
            }

            fun read(meta: File, expectedSize: Long): Plan? = try {
                if (!meta.isFile) null else {
                    val lines = meta.readLines()
                    if (lines.size < 4 || lines[0] != "v2") null else {
                        val size = lines[1].trim().toLong()
                        val chunk = lines[2].trim().toLong()
                        val count = lines[3].trim().toInt()
                        /* 切片规则改过、或这是另一个版本的残留：对不上就别硬续，从头来 */
                        if (size != expectedSize || chunk != chunkOf(size)) null else {
                            val plan = Plan(size, chunk, count)
                            lines.drop(4).forEach { line ->
                                val p = line.trim().split(' ')
                                if (p.size >= 2) {
                                    val i = p[0].toIntOrNull()
                                    val d = p[1].toLongOrNull()
                                    if (i != null && d != null && i in 0 until count) {
                                        plan.done[i].set(d.coerceIn(0, plan.len(i)))
                                    }
                                }
                            }
                            plan
                        }
                    }
                }
            } catch (e: Exception) {
                null
            }

            fun write(meta: File, plan: Plan) {
                runCatching {
                    val tmp = File(meta.path + ".tmp")
                    tmp.writeText(buildString {
                        appendLine("v2")
                        appendLine(plan.size)
                        appendLine(plan.chunk)
                        appendLine(plan.count)
                        for (i in 0 until plan.count) appendLine("$i ${plan.done[i].get()}")
                    })
                    if (!tmp.renameTo(meta)) {
                        meta.delete()
                        tmp.renameTo(meta)
                    }
                }
            }
        }
    }

    /** 镜像不认 Range（回了 200 而不是 206）。内部信号，不展示给用户。 */
    private class RangeUnsupported : IOException("range not supported")

    /** 镜像返回非 2xx/非 206（403 / 429 / 5xx 等）：这个源此刻不可用。
     *  与 [RangeUnsupported] 分开，避免把 HTTP 错误当成「整条分片路不通」触发单流兜底。 */
    private class SourceHttpError(message: String) : IOException(message)

    private fun open(url: String, range: String?): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            /* 8 秒建连，不是 15 秒：候选源有 4–5 个，其中可能有整站超时的（2026-12-03
               实测 20 多个常见反代里一大半直接不可达）。每个等 15 秒，用户会盯着
               「正在下载」十几秒什么都没发生。建连本身是毫秒级的事，8 秒还没连上
               这个源就废了。读超时保持 30 秒 —— 慢速源是「有数据但慢」，不是连不上。 */
            connectTimeout = 8_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "OpenAPK/${BuildConfig.VERSION_NAME} (Android TV)")
            if (range != null) setRequestProperty("Range", range)
        }

    /** Downloads one candidate into [part]; throws on any failure so the loop can fall back. */
    /**
     * @param exactSize [expectedSize] 是否精确到字节；false 时只走单流（分片边界必须精确，
     *   拿近似值算会少下包尾一截）
     */
    private suspend fun fetchApk(
        ctx: Context, url: String, part: File, expectedSize: Long, exactSize: Boolean,
        token: CancelToken, progress: (Long, Long) -> Unit,
    ) {
        val meta = File(part.path + ".meta")
        var plan = Plan.read(meta, expectedSize)
        if (plan == null && exactSize && expectedSize >= PARALLEL_MIN) plan = Plan.fresh(expectedSize)

        if (plan != null) {
            try {
                runParallel(url, part, plan, meta, token, progress)
                if (!plan.complete()) throw IOException(str(R.string.err_download_cut))
                meta.delete()
                return
            } catch (e: Cancelled) {
                /* 取消也是半截文件：留着 .part/.meta，下次点安装还能接着下。
                   但不要在这里写 Plan —— 上面 runParallel 的 finally 已写过实时进度。 */
                throw e
            } catch (e: Exception) {
                /* 只下了一半（含这个源不认 Range / 返回 429）：把每片进度写进 meta，
                   下一个候选 / 下一次点击接着下。**不删 .part/.meta** —— 断点是已下到的
                   字节，换源只换传输路径（见 DECISIONS §140）。 */
                Plan.write(meta, plan)
                throw e
            }
        }

        fetchSingle(url, part, expectedSize, token, progress)
    }

    /**
     * HEAD 取一个 APK 的真实字节数（直查网页只给四舍五入的 `3.12 MB`）。
     * 走镜像候选，哪个源返回 200 + Content-Length 就用它；全失败返回 0（调用方按单流下）。
     */
    private fun resolveExactSize(url: String): Long {
        for (candidate in Mirror.candidates(url)) {
            val conn = open(candidate, null)
            try {
                conn.requestMethod = "HEAD"
                if (conn.responseCode in 200..299) {
                    val len = conn.contentLengthLong
                    if (len > 0) return len
                }
            } catch (_: Exception) {
                // 换下一个候选
            } finally {
                conn.disconnect()
            }
        }
        return 0L
    }

    /** 下到多少比例以后，失败先重试同一个源，而不是换源。
     *  公共镜像的断流大多发生在收尾（最后几片），这时换源等于从 0 重来。 */
    private const val RESUME_RETRY_RATIO = 0.7

    /** 高进度时同一个源最多再试几次（不含第一次） */
    private const val RESUME_RETRIES = 2

    /* ---- 慢连接自愈阈值（对齐 release-downloader 的实测值） ----
       核心原则：主动重握（kick / boost）不算失败、不换线路，只是断开连接从断点重连，
       让同一地址重新握手落到更快的 CDN 节点。换线路只留给真正的连接失败。 */
    /** 采样周期：每 1.5 秒算一次各 lane 与整体速度 */
    private const val HEAL_SAMPLE_MS = 1_500L
    /** 某 lane 速度 < 同伴均速的 1/N 判为拖后腿 */
    private const val KICK_RATIO = 3.0
    /** 只剩一条在跑时的绝对低速门槛（没有同伴可比，不能按 1/3 判） */
    private const val KICK_LAST_RATE = 80_000.0
    /** 剩余量不足就不踢了：收尾阶段重握反而更慢 */
    private const val KICK_MIN_REMAIN = 256 * 1024L
    /** 单条 lane 最多被踢几次，防止反复重握 */
    private const val KICK_MAX = 3
    /** 掉到历史峰值这个比例以下算「整体被限速」 */
    private const val BOOST_DROP_RATIO = 0.45
    /** 峰值要够高，掉速判定才有意义（开局永远到不了的值不算） */
    private const val BOOST_MIN_PEAK = 800_000.0
    /** 开局这么久还一直慢，试探性重启一次（历史峰值起不来时的兜底） */
    private const val BOOST_EARLY_MS = 20_000L
    private const val BOOST_EARLY_RATE = 600_000.0
    private const val BOOST_COOLDOWN_MS = 40_000L
    private const val BOOST_MAX = 3
    /** 剩余量不足不重启，快下完时重启反而更慢 */
    private const val BOOST_MIN_REMAIN = 8L * 1024 * 1024
    /** 单片连续重握这么多次仍零进展，才当作源坏了冒泡换源 */
    private const val RECONNECT_MAX = 20
    /** 单片单条连接读流超时 / 被 reset / 对端提前关流时：同片重连后仍连续零进展这么多次，
     *  才放弃这个源；只要有一次前进就清零，不因偶发断流把整个源判死。 */
    private const val STALL_MAX = 2

    /** 分片下载：预分配整文件，[laneCount] 条连接从同一个片队列里抢活干。
     *  任何一条看到非 206 就抛 [RangeUnsupported]，由 [fetchApk] 退回单流。 */
    private suspend fun runParallel(
        url: String, part: File, plan: Plan, meta: File,
        token: CancelToken, progress: (Long, Long) -> Unit,
    ) {
        RandomAccessFile(part, "rw").use { it.setLength(plan.size) }
        val total = plan.size
        val startDone = plan.totalDone()
        val done = AtomicLong(startDone)
        val queue = AtomicInteger(0)
        /* 每条连接各自完成了多少字节。只有日志用，但它是判断「8 路到底有没有用」的唯一依据：
           如果第 7、8 条只分到几 MB 而总时长不变，说明瓶颈已经不在单连接限速上。 */
        val lanes = minOf(laneCount(plan.size), plan.count)
        val perLane = Array(lanes) { AtomicLong(0) }
        /* 在途连接。看门狗判定「假 Range」时要**主动断开**它们：读阻塞在 socket 上，
           协程取消打断不了阻塞 IO，只 disconnect() 才能让 read 立刻抛 SocketException。
           不这么做，看门狗抛了异常，coroutineScope 仍要等每个 worker 卡满 30 s 读超时。 */
        /* 和取消令牌共用同一个连接集合：看门狗判「假 Range」时断它们，
           用户点取消时 [CancelToken.cancel] 也断它们 —— 都是为了让阻塞的
           input.read() 立刻抛错，不必等 30 s 读超时。 */
        val conns = token.conns
        val t0 = System.currentTimeMillis()
        /* 慢连接自愈信号：kick 让单条 lane 断开重握，boostGen 让全体断开重握。
           两者都只断连接、不动断点 —— worker 从 pos 重新发 Range 即可，
           相当于自动化的「暂停→继续」，重新握手有机会落到更快的 CDN 节点。 */
        val kick = Array(lanes) { AtomicBoolean(false) }
        val boostGen = AtomicInteger(0)

        coroutineScope {
            /* 进度由一个 ticker 统一上报：几条连接各自回调会打成一团，
               而且每条都往主线程 post 一次，进度条会来回抖。
               **按时间节流，不按字节门槛**：原来要求「比上次多 256 KB 才报」，
               慢链路上（镜像 4 KB/s 时 256 KB 要一分钟）用户会盯着 0% 很久，
               以为下载没开始。现在只要有变化就每 250 ms 报一次，慢也不会卡在 0%。 */
            val ticker = launch {
                var shown = -1L
                while (isActive) {
                    delay(250)
                    val now = done.get()
                    if (now != shown) {
                        shown = now
                        withContext(Dispatchers.Main) { progress(now, total) }
                    }
                }
            }
            /* 每 2 秒把进度落盘。只在运行期写，失败时由 catch 再补一次 */
            val saver = launch {
                while (isActive) {
                    delay(2_000)
                    Plan.write(meta, plan)
                }
            }
            /* 看门狗：镜像「假支持 Range」—— 回 206 却一个字节也不给 —— 几条连接会各自
               卡到 30 s 读超时，比单流（至少一个连接在挪）还慢。这里 6 秒内聚合进度仍为 0
               就直接判定这个源不能用分片，抛 [RangeUnsupported] 让调用方退回单流。
               **刻意不做「预检请求」**：预检要白花流量，而且小 Range 能通、大 Range 装死的
               情况它照样测不出来；看门狗看的是真实吞吐，代价只有 6 秒延迟。
               每路 1 KB/s 这种慢链路在 6 秒里也有约 24 KB，不会误判。 */
            val watchdog = launch {
                delay(6_000)
                if (done.get() <= startDone) {
                    if (BuildConfig.DEBUG) Log.i(TAG, "watchdog: 6s 零进展 → 判定假 Range，退回单流")
                    conns.forEach { runCatching { it.disconnect() } }
                    throw RangeUnsupported()
                }
            }
            /* 慢连接自愈：每 1.5 s 采样各 lane 与整体速度。
               - kick：某条 lane 掉到同伴均速 1/3（或只剩它且绝对低速），单独重握；
               - boost：整体掉到历史峰值 45% 以下连续两轮（或开局一直慢），全体重握。
               两者都只是断开 conns，由 worker 的单片重试从断点重连，**不换线路、不清断点**。
               注意 watchdog 与它并存：真·零进展（假 Range）仍由 watchdog 6 s 判死换源，
               healer 只处理「在爬但慢」的情况。 */
            val healer = launch {
                /* 等连接建起来、速度爬起来再采样；太早会把建连空窗误判成掉速。
                   起步后 2 s 采样，第一轮 dt 才有意义。 */
                delay(2_000)
                val started = System.currentTimeMillis()
                var lastAt = started
                var lastDone = done.get()
                /* 每条 lane 上轮累计字节，用来算这一轮的瞬时速度 */
                val laneSnap = LongArray(lanes) { perLane[it].get() }
                val kickCnt = IntArray(lanes)
                var bestRate = 0.0          // 本次下载见过的最好整体速度
                var slowStreak = 0          // 连续判定「变慢」的采样轮数
                var boostCnt = 0            // 全程用掉几次全体重握
                var lastBoost = started - BOOST_COOLDOWN_MS - 1

                while (isActive) {
                    delay(HEAL_SAMPLE_MS)
                    val now = System.currentTimeMillis()
                    val dt = (now - lastAt) / 1000.0
                    lastAt = now
                    val cur = done.get()
                    val totalRate = if (dt > 0) (cur - lastDone) / dt else 0.0
                    lastDone = cur
                    val remainTotal = total - cur

                    /* 各 lane 瞬时速度（perLane 是累计值，取本轮差值） */
                    var sum = 0.0
                    var n = 0
                    val rates = DoubleArray(lanes)
                    for (l in 0 until lanes) {
                        val v = perLane[l].get()
                        val r = if (dt > 0) (v - laneSnap[l]) / dt else 0.0
                        laneSnap[l] = v
                        rates[l] = r
                        if (r > 0) { sum += r; n++ }
                    }

                    /* kick：拖后腿的 lane 单独断开重握。
                       同伴判定要 n>=2；只剩一条时用绝对低速门槛，避免最后一段在爬时被反复踢。 */
                    if (remainTotal > KICK_MIN_REMAIN) {
                        val avg = if (n > 0) sum / n else 0.0
                        for (l in 0 until lanes) {
                            /* 只判本轮真正在下（r>0）的 lane：空闲/已完成的 lane 速度为 0，
                               不排除会被当成拖后腿反复踢（release-downloader 里这类段是 None 直接跳过）。 */
                            if (rates[l] <= 0) continue
                            val slowVsPeers = n >= 2 && rates[l] * KICK_RATIO < avg
                            val slowLastOne = n == 1 && rates[l] < KICK_LAST_RATE
                            if ((slowVsPeers || slowLastOne) && kickCnt[l] < KICK_MAX) {
                                kickCnt[l]++
                                kick[l].set(true)
                                if (BuildConfig.DEBUG) Log.i(
                                    TAG, "heal kick lane=$l rate=${"%.0f".format(rates[l] / 1024)}KB/s " +
                                        "avg=${"%.0f".format(avg / 1024)}KB/s cnt=${kickCnt[l]}",
                                )
                            }
                        }
                    }

                    /* boost：整体掉速 → 全体重握（自动版「暂停→继续」）。 */
                    if (totalRate > bestRate) bestRate = totalRate
                    val dropped = n >= 2 && bestRate > BOOST_MIN_PEAK && totalRate < bestRate * BOOST_DROP_RATIO
                    val earlySlow = boostCnt == 0 && n >= 2 &&
                        now - started >= BOOST_EARLY_MS && totalRate < BOOST_EARLY_RATE
                    if ((dropped || earlySlow) && remainTotal > BOOST_MIN_REMAIN) slowStreak++ else slowStreak = 0
                    /* 连续两轮（约 3 s）都慢才动手，避开速度抖动；重启后峰值清零，别把爬坡误判成又变慢。 */
                    if (slowStreak >= 2 && boostCnt < BOOST_MAX && now - lastBoost >= BOOST_COOLDOWN_MS) {
                        boostCnt++
                        lastBoost = now
                        slowStreak = 0
                        bestRate = 0.0
                        boostGen.incrementAndGet()
                        conns.forEach { runCatching { it.disconnect() } }
                        if (BuildConfig.DEBUG) Log.i(
                            TAG, "heal boost #$boostCnt rate=${"%.0f".format(totalRate / 1024)}KB/s " +
                                "remain=${remainTotal / 1048576}MB",
                        )
                    }
                }
            }
            try {
                token.check()
                (0 until lanes).map { lane ->
                    async(Dispatchers.IO) {
                        worker(lane, url, part, plan, queue, done, perLane[lane], conns, token, kick[lane], boostGen)
                    }
                }.awaitAll()
                token.check()
            } finally {
                ticker.cancel()
                saver.cancel()
                watchdog.cancel()
                healer.cancel()
            }
        }

        if (BuildConfig.DEBUG) {
            val secs = (System.currentTimeMillis() - t0) / 1000.0
            val moved = done.get() - startDone
            val rate = if (secs > 0) moved / 1024.0 / secs else 0.0
            Log.i(
                TAG, "parallel size=${total / 1024}KB lanes=$lanes chunks=${plan.count} " +
                    "resumed=${startDone / 1024}KB took=${"%.1f".format(secs)}s " +
                    "avg=${"%.0f".format(rate)}KB/s " +
                    "perLane=" + perLane.joinToString(",") {
                        "%.1fMB".format(it.get() / 1048576.0)
                    },
            )
        }
    }

    /** 一条连接：反复从队列取下一片，取不到就退出。[mine] 记这条连接搬了多少字节。
     *  [conns] 登记在途连接，供看门狗在「假 Range」自愈时强制断开。
     *
     *  **单片可从断点自愈重连**：三条路都只断这一条连接、从当前 pos 重新发 Range，不清断点：
     *   - healer 的 kick/boost 信号（提速重握，见 [runParallel]）；
     *   - 读流超时 / 被 reset / 对端提前关流：单条连接或单个 CDN 节点的事，同片重连即可，
     *     连续零进展 [STALL_MAX] 次才判源坏；
     *   - 还没拿到响应头就失败（建连失败 / 等响应超时）：直接判源不可用，快速换下一个源。
     *  镜像主动回 4xx/5xx 或忽略 Range 回 200 时判源不可用（先断开其余在途连接，别让它们
     *  各自卡满 30 s 读超时）。 */
    private suspend fun worker(
        lane: Int, url: String, part: File, plan: Plan, queue: AtomicInteger, done: AtomicLong,
        mine: AtomicLong, conns: MutableSet<HttpURLConnection>, token: CancelToken,
        kick: AtomicBoolean, boostGen: AtomicInteger,
    ) = withContext(Dispatchers.IO) {
        /* 本 lane 判定这个源不可用：先断开同一任务的全部在途连接（别的 lane 的 read 会立刻
           抛 SocketException），再抛异常让 coroutineScope 收尾。 */
        fun abort(e: Throwable): Nothing {
            conns.forEach { runCatching { it.disconnect() } }
            throw e
        }
        while (true) {
            token.check()
            val i = queue.getAndIncrement()
            if (i >= plan.count) break
            var pos = plan.start(i) + plan.done[i].get()
            val end = plan.end(i)
            if (pos > end) continue
            /* 单片自愈预算：防止信号异常时无限重连；用完才当源坏了冒泡 */
            var selfHealed = 0
            /* 本片连续零进展的可恢复失败次数（读流超时 / 提前关流）：有前进就清零 */
            var stalls = 0
            while (pos <= end) {
                token.check()
                if (selfHealed >= RECONNECT_MAX) abort(IOException(str(R.string.err_download_cut)))
                val myGen = boostGen.get()
                val posBefore = pos
                var clean = false       // 这一轮把本片剩余部分读完了
                var selfHeal = false    // 这一轮是被 healer 信号打断的（计划内）
                var retryable = false   // 这一轮是读流中断 / 对端提前关流，可从 pos 重连
                var connected = false   // 是否已拿到 206 响应头
                val conn = open(url, "bytes=$pos-$end")
                conns.add(conn)
                try {
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_OK) throw RangeUnsupported()
                    if (code != HttpURLConnection.HTTP_PARTIAL) {
                        throw SourceHttpError(str(R.string.err_download_http, code))
                    }
                    connected = true
                    RandomAccessFile(part, "rw").use { raf ->
                        raf.seek(pos)
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (pos <= end) {
                                token.check()
                                /* 自愈信号放在 read 前及时响应：被踢、或全体重握代际变了 */
                                if (boostGen.get() != myGen || kick.getAndSet(false)) {
                                    selfHeal = true
                                    break
                                }
                                val want = minOf(buf.size.toLong(), end - pos + 1).toInt()
                                val n = input.read(buf, 0, want)
                                if (n <= 0) break
                                token.check()
                                raf.write(buf, 0, n)
                                pos += n
                                done.addAndGet(n.toLong())
                                mine.addAndGet(n.toLong())
                                plan.done[i].set(pos - plan.start(i))
                            }
                        }
                    }
                    clean = pos > end
                    /* 对端提前关流（没读满本片）：不判死整个源，从 pos 重连接着读 */
                    if (!clean) retryable = true
                } catch (e: Cancelled) {
                    throw e
                } catch (e: RangeUnsupported) {
                    abort(e)
                } catch (e: SourceHttpError) {
                    abort(e)
                } catch (e: IOException) {
                    if (boostGen.get() != myGen) {
                        /* healer 主动 disconnect 的提速信号：吞掉，从断点重连 */
                        selfHeal = true
                    } else if (connected) {
                        /* 已收到 206、读流时超时/被 reset：单条连接的事，同片重连即可 */
                        retryable = true
                    } else {
                        /* 还没拿到响应头（建连失败 / 等响应超时）：这个源不可用，快速换 */
                        abort(e)
                    }
                } finally {
                    conns.remove(conn)
                    /* 读完放回池子复用（省 1 s 握手）；中断/出错才 disconnect。 */
                    if (!clean) runCatching { conn.disconnect() }
                }
                if (clean) break                       // 本片完成，回外层抢下一片
                if (selfHeal) {
                    selfHealed++
                    delay(150)                         // 缓一下再重握，避免立刻落回同一节点
                    continue                           // 从 pos 断点重连，不冒泡
                }
                if (retryable) {
                    if (pos > posBefore) stalls = 0 else stalls++
                    if (stalls >= STALL_MAX) abort(IOException(str(R.string.err_download_cut)))
                    selfHealed++
                    delay(200L * stalls)               // 缓一下再重连，避免立刻打回同一坏节点
                    continue
                }
                /* 既没读完也不是自愈/重试：真截断，冒泡 */
                throw IOException(str(R.string.err_download_cut))
            }
        }
    }

    /** 单流下载。源站不支持分片、或包太小、或上一次是分片但镜像换了不认 Range 时走这里。 */
    private suspend fun fetchSingle(
        url: String, part: File, expectedSize: Long,
        token: CancelToken, progress: (Long, Long) -> Unit,
    ) {
        token.check()
        /* 单流写入会覆盖 .part 开头，和分片计划的 done[] 不再对应：清掉 meta，
           否则下次会把旧分片进度当成已完成，拼出坏包（Range 预分配的 .part 仍由下面的
           resumeFrom 判断兜住，长度==expectedSize 时不续传而是从头写）。 */
        File(part.path + ".meta").delete()
        val resumeFrom = if (part.exists() && part.length() in 1 until expectedSize) part.length() else 0L
        if (resumeFrom == 0L) part.delete()
        val conn = open(url, if (resumeFrom > 0) "bytes=$resumeFrom-" else null)
        /* 建连可能耗时（8 s 超时），这期间用户可能已经点了取消：先登记再复查，
           取消信号会由 [CancelToken.cancel] 把这条连接一起断开。 */
        token.conns.add(conn)
        token.check()
        try {
            val code = conn.responseCode
            // 206 confirms the server honoured Range and resumed; any other code with a
            // pending resume means it ignored Range (some mirrors do) — restart from zero
            // against this same candidate rather than appending onto the wrong offset.
            val resumed = resumeFrom > 0 && code == HttpURLConnection.HTTP_PARTIAL
            if (resumeFrom > 0 && !resumed) {
                conn.disconnect()
                token.conns.remove(conn)
                part.delete()
                return fetchSingle(url, part, expectedSize, token, progress)
            }
            if (code !in 200..299) throw IOException(str(R.string.err_download_http, code))
            val total = expectedSize
            var done = if (resumed) resumeFrom else 0L
            var lastShown = if (resumed) resumeFrom else 0L
            var lastAt = System.currentTimeMillis()
            conn.inputStream.use { input ->
                FileOutputStream(part, resumed).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        token.check()
                        val n = input.read(buf)
                        if (n < 0) break
                        token.check()
                        out.write(buf, 0, n)
                        done += n
                        /* 和分片那条路同一个口径：按时间节流（200 ms），不设字节门槛。
                           原来要求 256 KB 才报一次，慢链路上首包就要一分钟，界面一直是 0%。 */
                        val now = System.currentTimeMillis()
                        if (done != lastShown && now - lastAt >= 200) {
                            lastShown = done
                            lastAt = now
                            val d = done
                            withContext(Dispatchers.Main) { progress(d, total) }
                        }
                    }
                }
            }
        } finally {
            token.conns.remove(conn)
            conn.disconnect()
        }
    }

    private fun checkSignature(ctx: Context, app: App, pkg: String, file: File): String? {
        val fileCerts = Device.archiveCerts(ctx, file)
        if (fileCerts.isNotEmpty() && app.certSha256 != null && app.certSha256 !in fileCerts) {
            return str(R.string.held_key_changed, app.name)
        }
        val installed = Device.installed(ctx, pkg)
        if (installed != null && installed.certs.isNotEmpty() && fileCerts.isNotEmpty() && installed.certs.intersect(fileCerts).isEmpty()) {
            Catalog.sibling(app, installed)?.let { return str(R.string.held_sibling, app.name, it.repo) }
            return str(R.string.held_other_build, app.name)
        }
        return null
    }

    private suspend fun commit(ctx: Context, pkg: String, id: String, file: File) {
        /* 特权通道（issue #3）：自动档只在「通道本身没跑通」时回退系统安装器；
           pm 明确拒绝（签名冲突 / 空间不足 / 不兼容）就是真实失败，回退也只会再失败一次。 */
        val link = ElevatedInstall.active(ctx)
        if (link != null) {
            when (val r = ElevatedInstall.perform(ctx, file)) {
                PmReply.Ok -> { withContext(Dispatchers.Main) { finished(id) }; return }
                is PmReply.Error -> {
                    if (r.transport && Prefs.installMode == Prefs.INSTALL_AUTO) {
                        Log.w(TAG, "Elevated $link transport failed, falling back to PackageInstaller: ${r.detail}")
                    } else {
                        withContext(Dispatchers.Main) { failed(id, ElevatedInstall.messageOf(r)) }
                        return
                    }
                }
            }
        }
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            setSize(file.length())
            /* 静默更新（Android 12+，设置里的开关）：告诉系统「这次不需要用户确认」。
               只有满足系统条件时才真的免确认：本应用是这个包的安装来源、是更新而不是首次安装、
               目标 API 够新。不满足时系统照旧回 STATUS_PENDING_USER_ACTION，
               InstallResultReceiver 会把确认框弹出来，所以这个标记只会「少弹」，不会让安装卡住。 */
            if (Build.VERSION.SDK_INT >= 31 && Prefs.silentUpdate) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = pi.createSession(params)
        sessionIds[id] = sessionId
        pi.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java).putExtra("appId", id).putExtra("apk", file.path)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(ctx, sessionId, intent, flags).intentSender)
        }
    }

    /** @param keepState 交出去之后保留行上的提示（换包时要在安装器上面留一句话，不能被清掉） */
    fun handOff(ctx: Context, id: String, file: File, keepState: Boolean = false): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.apks", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(intent)
        if (!keepState) {
            put(id, null)
            dropQueued(id)
            releaseInstall(id)
        }
    }.isSuccess

    /** APK 里声明的包名。读不出来就返回 null —— 那种情况交给系统去拒绝，不在这里编造结论。 */
    private fun declaredPackage(ctx: Context, file: File): String? = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageArchiveInfo(file.path, 0)?.packageName
    }.getOrNull()

    fun finished(id: String) {
        dropSession(id)
        put(id, null)
        Device.tick++
        releaseInstall(id)
    }

    fun failed(id: String, message: String) {
        dropSession(id)
        put(id, Job.Failed(message))
        Device.tick++
        dirtyQueue(id)
    }

    /** 失败/取消时把该 id 清出队列，并放掉在途会话让下一个继续 */
    private fun dirtyQueue(id: String) {
        dropQueued(id)
        releaseInstall(id)
    }

    /**
     * 用户点「取消」。真正掐掉在途下载：取消协程 + 断开所有在途连接，避免取消后
     * 后台还在偷偷把包下完（那样下次点安装会命中已完整的文件，跳过选源直接装）。
     *
     * 已经进入安装阶段（[Job.Installing]）时没有可断的连接，协程也已在 commit 阶段，
     * 此时只把界面状态清掉 —— 系统安装器那一步无法从这里撤回，用户可在系统确认框取消。
     */
    fun cancel(id: String) {
        /* 先断连接再取消协程：read 卡在 socket 上时，只有 disconnect 能立刻打断它；
           协程 cancel 负责把检查点之后的步骤（校验 / 安装）也一并停掉。 */
        tokens.remove(id)?.cancel()
        tasks.remove(id)?.cancel()
        dropSession(id)
        put(id, null)
        synchronized(pendingConfirm) { pendingConfirm.remove(id) }
        dirtyQueue(id)
    }

    /** 系统安装器回报「用户取消」时走这里；没有在途下载可掐，只清状态 */
    fun cancelled(id: String) {
        tokens.remove(id)?.cancel()
        tasks.remove(id)?.cancel()
        dropSession(id)
        put(id, null)
        synchronized(pendingConfirm) { pendingConfirm.remove(id) }
        dirtyQueue(id)
    }

    /** 预检说装不上：直接把原因作为失败弹层显示，不下载、不问安装权限 */
    fun reportIncompatible(app: App, choice: ApkChoice) {
        put(app.id, Job.Failed(compatMessage(choice)))
    }

    /** 用户看过「签名不同」的说明并关掉，把 Held 清掉，按钮回到正常文案 */
    fun clear(id: String) = put(id, null)

    /**
     * 唯一能真正装上的路径：先在系统卸载界面卸掉电视上那份别人签名的安装，卸完自动接着装。
     * 用 ACTION_DELETE 而不是 PackageInstaller.uninstall：后者在部分 TV ROM 上直接回失败且不给原因，
     * 前者是系统自带的卸载流程，兼容性最好。卸载完成靠 ACTION_PACKAGE_REMOVED 监听，不靠返回值。
     *
     * @param pkg 要卸的包名。默认是目录里的包名（签名不同的旧安装）；换过包名时传**旧包名**。
     */
    fun uninstallThenInstall(
        ctx: Context, app: App, pkg: String = app.pkg,
        /** 卸完之后做什么；默认装最新版。安装历史版本时传「装指定版本」 */
        after: ((Context) -> Unit)? = null,
    ) {
        val appCtx = ctx.applicationContext
        pendingRemoval?.let { runCatching { appCtx.unregisterReceiver(it) } }
        val watcher = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                if (intent.data?.schemeSpecificPart != pkg) return
                runCatching { appCtx.unregisterReceiver(this) }
                if (pendingRemoval === this) pendingRemoval = null
                /* 快照按 tick 缓存：不先打失效，[Device.staleAs] 还会看到刚卸掉的旧包，
                   于是又弹一次「先卸载旧版」——死循环。 */
                Device.tick++
                if (after != null) after(appCtx) else start(appCtx, app)
            }
        }
        pendingRemoval = watcher
        runCatching {
            appCtx.registerReceiver(watcher, IntentFilter(Intent.ACTION_PACKAGE_REMOVED).apply { addDataScheme("package") })
            appCtx.startActivity(
                Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            runCatching { appCtx.unregisterReceiver(watcher) }
            pendingRemoval = null
            failed(app.id, it.message ?: str(R.string.err_generic))
        }
        clear(app.id)
    }

    /**
     * 安装指定的历史版本 [tag]：先按 tag 现取这个 Release 的 APK（目录只记了版本号和日期），
     * 再以 pinned 方式走正常的下载 → 校验签名 → 安装链路。
     * 取包期间显示 Checking（按钮转圈、不可重复点）。降级覆盖会被系统拒绝，
     * 已装更新版本时由调用方先走 [uninstallThenInstall]，在 after 里调这里。
     */
    fun startVersion(ctx: Context, app: App, tag: String, date: String) {
        val appCtx = ctx.applicationContext
        if (busy(app.id)) return
        put(app.id, Job.Checking)
        scope.launch {
            val apks = apkCandidates(DirectCheck.apksOf(app.repo, tag, app), app)
            if (apks.isEmpty()) {
                put(app.id, Job.Failed(str(R.string.err_no_apk)))
                return@launch
            }
            val pinnedApp = app.copy(version = tag, versionName = tag, date = date, apks = apks)
            put(app.id, null)
            start(appCtx, pinnedApp, pinned = true)
        }
    }

    /** 等卸载结果的那只一次性接收器，避免重复注册泄漏 */
    private var pendingRemoval: BroadcastReceiver? = null
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra("appId") ?: return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                val apk = intent.getStringExtra("apk")?.let(::File)
                if (confirm != null) {
                    Installer.showConfirm(id, confirm, apk)
                } else {
                    val handed = apk != null && Installer.handOff(ctx, id, apk, keepState = true)
                    if (!handed) Installer.failed(id, str(R.string.err_blocked))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Installer.finished(id)
            PackageInstaller.STATUS_FAILURE_ABORTED -> Installer.cancelled(id)
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                Installer.failed(id, str(R.string.err_conflict))
            PackageInstaller.STATUS_FAILURE_STORAGE -> Installer.failed(id, str(R.string.err_storage))
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Installer.failed(id, str(R.string.err_incompatible))
            else -> {
                val raw = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                /* 「specified package app.xxx」= 安装会话是按 A 包名开的、APK 里是 B 包名。
                   换过包名之后必然这样，回显原文（INSTALL_FAILED_INVALID_APK: /data/app/…）
                   对用户没有任何意义。先给一句人话；顺手把 APK 交给系统安装器，按新应用装。 */
                if (raw != null && raw.contains("specified package", ignoreCase = true)) {
                    val apk = intent.getStringExtra("apk")?.let(::File)
                    Installer.failed(id, str(R.string.err_pkg_changed))
                    if (apk != null) Installer.handOff(ctx, id, apk, keepState = true)
                } else {
                    Installer.failed(id, raw ?: str(R.string.err_generic))
                }
            }
        }
    }
}
