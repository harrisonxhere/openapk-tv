package app.openapk

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException

/**
 * 特权安装通道（issue #3：Root / Dhizuku / Shizuku）。
 *
 * 与普通安装共用同一份已下载的 APK 和同一套签名 / 兼容性预检，只在「把 APK 交给系统」
 * 这一步分流。设计上和上游 openshelf 不共用代码：
 * - 桥接用 [IRemotePm] 返回包含 exit / stdout / stderr 的 Bundle，而不是靠字符串猜 Success；
 * - Root 走 `su 0 pm install <path>`，Shizuku / Dhizuku 共用同一只 AIDL 服务以 fd 流式喂给 pm，
 *   不落临时文件，也不依赖特权进程能读进本应用的私有目录；
 * - 区分「pm 明确拒绝」与「特权通道传输失败」，只有后者在自动档下回退系统安装器。
 */
internal enum class ElevatedLink { ROOT, SHIZUKU, DHIZUKU }

internal enum class LinkState { READY, DENIED, ABSENT }

internal sealed interface PmReply {
    data object Ok : PmReply
    /** [code] 为 `INSTALL_FAILED_*` 或传输层标识；[transport] 为真表示通道本身没跑通 */
    data class Error(val code: String, val detail: String, val transport: Boolean) : PmReply
}

internal data class InstallGate(val ok: Boolean, val message: String? = null, val ask: (() -> Unit)? = null)

internal object ElevatedInstall {
    private const val SHIZUKU_REQ = 9137
    private const val BIND_TIMEOUT_MS = 12_000L

    /** Shizuku binder / 授权状态变化通知设置页重组 */
    private var changes by mutableIntStateOf(0)

    private var rootReady = false

    fun init(ctx: Context) {
        if (Build.VERSION.SDK_INT < 24) return
        runCatching {
            Shizuku.addBinderReceivedListenerSticky { changes++ }
            Shizuku.addBinderDeadListener { changes++ }
            Shizuku.addRequestPermissionResultListener { _, _ -> changes++ }
        }
        /* Root 探测要起 su 进程，绝不能在 Compose 组合期间同步跑；后台探一次，结果回写 changes */
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            hasRoot(force = true)
        }
    }

    /** 只读 changes 让 Compose 订阅到 binder / 授权回调 */
    val revision: Int get() = changes

    fun label(link: ElevatedLink): String = str(
        when (link) {
            ElevatedLink.ROOT -> R.string.install_root
            ElevatedLink.SHIZUKU -> R.string.install_shizuku
            ElevatedLink.DHIZUKU -> R.string.install_dhizuku
        }
    )

    fun state(ctx: Context, link: ElevatedLink, force: Boolean = false): LinkState = when (link) {
        ElevatedLink.ROOT -> if (hasRoot(force)) LinkState.READY else LinkState.ABSENT
        ElevatedLink.SHIZUKU -> shizukuState()
        ElevatedLink.DHIZUKU -> if (Build.VERSION.SDK_INT < 26) LinkState.ABSENT else DhizukuBridge.state(ctx)
    }

    fun hasRoot(force: Boolean = false): Boolean {
        if (!force) return rootReady
        val before = rootReady
        /* 老版 Android su 不认 `-c`（会报 invalid uid/gid '-c'），Magisk 则支持两种；
           先试 `su 0 id`，再退回 `su -c id`，两种都探测不到才算没有 Root。 */
        rootReady = listOf(arrayOf("su", "0", "id"), arrayOf("su", "-c", "id")).any { cmd ->
            runCatching {
                val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                val done = awaitProcess(proc, 3_000L)
                if (!done) proc.destroyForcibly()
                done && proc.exitValue() == 0 && out.contains("uid=0")
            }.getOrDefault(false)
        }
        if (before != rootReady) changes++
        return rootReady
    }

    private fun shizukuState(): LinkState = runCatching {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> LinkState.ABSENT
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> LinkState.READY
            else -> LinkState.DENIED
        }
    }.getOrDefault(LinkState.ABSENT)

    fun ask(ctx: Context, link: ElevatedLink) {
        when (link) {
            ElevatedLink.ROOT -> hasRoot(force = true)
            ElevatedLink.SHIZUKU -> runCatching {
                if (shizukuState() == LinkState.DENIED) Shizuku.requestPermission(SHIZUKU_REQ)
            }
            ElevatedLink.DHIZUKU -> if (Build.VERSION.SDK_INT >= 26) DhizukuBridge.ask()
        }
    }

    /** 显式选择的通道；AUTO 按 Root → Dhizuku → Shizuku 选第一个就绪的 */
    fun explicit(ctx: Context): ElevatedLink? = when (Prefs.installMode) {
        Prefs.INSTALL_ROOT -> ElevatedLink.ROOT
        Prefs.INSTALL_SHIZUKU -> ElevatedLink.SHIZUKU
        Prefs.INSTALL_DHIZUKU -> ElevatedLink.DHIZUKU
        else -> null
    }

    fun active(ctx: Context): ElevatedLink? {
        val chosen = explicit(ctx)
        if (chosen != null) return chosen.takeIf { state(ctx, it) == LinkState.READY }
        if (Prefs.installMode != Prefs.INSTALL_AUTO) return null
        return listOf(ElevatedLink.ROOT, ElevatedLink.DHIZUKU, ElevatedLink.SHIZUKU)
            .firstOrNull { state(ctx, it) == LinkState.READY }
    }

    /** 开始下载前的权限门：特权通道就绪时跳过「安装未知应用」开关 */
    fun gate(ctx: Context): InstallGate {
        val chosen = explicit(ctx)
        if (chosen != null) {
            return when (state(ctx, chosen)) {
                LinkState.READY -> InstallGate(true)
                LinkState.DENIED -> InstallGate(false, str(R.string.err_priv_denied, label(chosen))) { ask(ctx, chosen) }
                LinkState.ABSENT -> InstallGate(false, str(R.string.err_priv_absent, label(chosen)))
            }
        }
        if (active(ctx) != null) return InstallGate(true)
        return if (Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()) {
            InstallGate(true)
        } else {
            InstallGate(false, str(R.string.err_allow_install)) { Installer.openInstallPermission(ctx) }
        }
    }

    /** 设置页那一行的副标：说清「当前实际走哪条」，而不是只写「自动」 */
    fun summary(ctx: Context): String {
        /* 读一次状态版本号：Shizuku binder / 授权回调后设置页会重组，副标跟着更新 */
        changes.let { /* 订阅状态版本号 */ }
        val chosen = explicit(ctx)
        if (chosen != null) {
            val name = label(chosen)
            return when (state(ctx, chosen)) {
                LinkState.READY -> str(R.string.install_state_ready, name)
                LinkState.DENIED -> str(R.string.install_state_denied, name)
                LinkState.ABSENT -> str(R.string.install_state_absent, name)
            }
        }
        val auto = active(ctx)
        return if (auto != null) {
            str(R.string.install_state_auto, label(auto))
        } else {
            str(R.string.install_state_auto, str(R.string.install_native))
        }
    }

    /** 把 pm 的输出分类成「冲突 / 空间 / 不兼容 / 通道故障 / 原文」 */
    fun messageOf(err: PmReply.Error): String {
        val c = err.code
        if (c == "INSTALL_FAILED_UPDATE_INCOMPATIBLE" || c == "INSTALL_FAILED_CONFLICTING_PROVIDER" ||
            c == "INSTALL_FAILED_DUPLICATE_PERMISSION" || c == "INSTALL_FAILED_SHARED_USER_INCOMPATIBLE" ||
            c == "INSTALL_FAILED_ALREADY_EXISTS"
        ) return str(R.string.err_conflict)
        if (c == "INSTALL_FAILED_INSUFFICIENT_STORAGE") return str(R.string.err_storage)
        if (c.startsWith("INSTALL_FAILED_OLDER_SDK") || c.startsWith("INSTALL_FAILED_NEWER_SDK") ||
            c == "INSTALL_FAILED_NO_MATCHING_ABIS" || c == "INSTALL_FAILED_CPU_ABI_INCOMPATIBLE" ||
            c == "INSTALL_FAILED_MISSING_FEATURE" || c.startsWith("INSTALL_PARSE_FAILED")
        ) return str(R.string.err_incompatible)
        if (err.transport) return str(R.string.err_priv_transport, err.detail.take(120))
        return err.detail.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.take(180)
            ?: str(R.string.err_generic)
    }

    suspend fun perform(ctx: Context, file: File): PmReply {
        val link = active(ctx) ?: return PmReply.Error("NO_LINK", "no elevated link", transport = true)
        return withContext(Dispatchers.IO) {
            when (link) {
                ElevatedLink.ROOT -> viaSu(ctx, file)
                ElevatedLink.SHIZUKU -> viaService(ctx, file, BridgeKind.SHIZUKU)
                ElevatedLink.DHIZUKU -> viaService(ctx, file, BridgeKind.DHIZUKU)
            }
        }
    }

    /** Root 不需要 fd 流式：su 与 pm 都能直接读本应用私有缓存里的文件 */
    private fun viaSu(ctx: Context, file: File): PmReply = runCatching {
        val cmd = arrayOf("su", "0", "pm", "install", "-r", "-i", ctx.packageName, file.absolutePath)
        val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        val done = awaitProcess(proc, 120_000L)
        if (!done) {
            proc.destroyForcibly()
            return@runCatching PmReply.Error("TIMEOUT", "su timed out", transport = true)
        }
        readPm(proc.exitValue(), out, "")
    }.getOrElse { e ->
        if (e is CancellationException) throw e
        PmReply.Error("SU_TRANSPORT", e.message.orEmpty(), transport = true)
    }

    private enum class BridgeKind { SHIZUKU, DHIZUKU }

    private suspend fun viaService(ctx: Context, file: File, kind: BridgeKind): PmReply {
        val component = ComponentName(ctx.packageName, RemotePmService::class.java.name)
        var conn: ServiceConnection? = null
        val args = when (kind) {
            BridgeKind.SHIZUKU -> Shizuku.UserServiceArgs(component)
                .daemon(false)
                .processNameSuffix("elevated-pm")
                .debuggable(BuildConfig.DEBUG)
                .version(versionCode(ctx))
            BridgeKind.DHIZUKU -> null
        }
        val binder = try {
            withContext(Dispatchers.Main) {
                val ready = CompletableDeferred<IBinder>()
                conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, b: IBinder?) {
                        if (b != null && b.pingBinder()) ready.complete(b)
                        else ready.completeExceptionally(IOException("Elevated binder died"))
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        ready.completeExceptionally(IOException("Elevated service disconnected"))
                    }
                }
                val bound = try {
                    when (kind) {
                        BridgeKind.SHIZUKU -> {
                            Shizuku.bindUserService(args!!, conn)
                            true
                        }
                        BridgeKind.DHIZUKU -> DhizukuBridge.bind(component, conn)
                    }
                } catch (e: Exception) {
                    ready.completeExceptionally(e)
                    false
                }
                if (!bound) throw IOException("Cannot bind elevated service")
                try {
                    withTimeout(BIND_TIMEOUT_MS) { ready.await() }
                } catch (e: TimeoutCancellationException) {
                    throw IOException("Elevated service timeout")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return PmReply.Error("BIND", e.message.orEmpty(), transport = true)
        } finally {
            val boundConn = conn
            if (boundConn != null) withContext(Dispatchers.Main) {
                runCatching {
                    if (kind == BridgeKind.SHIZUKU) Shizuku.unbindUserService(args!!, boundConn, true)
                    else DhizukuBridge.unbind(boundConn)
                }
            }
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    val reply = IRemotePm.Stub.asInterface(binder)
                        .installFromDescriptor(fd, file.length(), ctx.packageName)
                    readPm(
                        reply.getInt("exit"),
                        reply.getString("out").orEmpty(),
                        reply.getString("err").orEmpty(),
                    )
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                PmReply.Error("BRIDGE", e.message.orEmpty(), transport = true)
            }
        }
    }

    private fun versionCode(ctx: Context): Int = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
    }.getOrDefault(1)

    private val pmFailure = Regex("""Failure\s*\[([A-Z0-9_]+)""", RegexOption.IGNORE_CASE)

    private fun readPm(exit: Int, out: String, err: String): PmReply {
        val text = (out + "\n" + err).trim()
        val code = pmFailure.find(text)?.groupValues?.get(1)?.uppercase()
        if (code != null) return PmReply.Error(code, text, transport = false)
        if (exit == 0) return PmReply.Ok
        return PmReply.Error("EXIT_$exit", text, transport = text.isEmpty())
    }

    /** Dhizuku 的 minSdk 是 26，单独搁一个对象里，避免 API24 加载它的类 */
    private object DhizukuBridge {
        fun state(ctx: Context): LinkState = runCatching {
            when {
                !com.rosan.dhizuku.api.Dhizuku.init(ctx) -> LinkState.ABSENT
                com.rosan.dhizuku.api.Dhizuku.isPermissionGranted() -> LinkState.READY
                else -> LinkState.DENIED
            }
        }.getOrDefault(LinkState.ABSENT)

        fun ask() {
            runCatching {
                com.rosan.dhizuku.api.Dhizuku.requestPermission(
                    object : com.rosan.dhizuku.api.DhizukuRequestPermissionListener() {
                        override fun onRequestPermission(grantResult: Int) { ElevatedInstall.changes++ }
                    },
                )
            }
        }

        fun bind(component: ComponentName, conn: ServiceConnection): Boolean =
            com.rosan.dhizuku.api.Dhizuku.bindUserService(
                com.rosan.dhizuku.api.DhizukuUserServiceArgs(component), conn,
            )

        fun unbind(conn: ServiceConnection) {
            runCatching { com.rosan.dhizuku.api.Dhizuku.unbindUserService(conn) }
        }
    }
}

/** API 24 没有 Process.waitFor(long, TimeUnit)（API 26 才有），轮询 exitValue 兼容 */
private fun awaitProcess(proc: Process, timeoutMs: Long): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        try {
            proc.exitValue()
            return true
        } catch (_: IllegalThreadStateException) {
            Thread.sleep(20)
        }
    }
    return false
}

/**
 * 在 Shizuku / Dhizuku 的 shell 进程里实例化。
 * 读 fd → 写 `pm` stdin，同时另起线程收 stdout/stderr，避免管道写满互相卡死。
 */
class RemotePmService : IRemotePm.Stub() {
    override fun installFromDescriptor(apk: ParcelFileDescriptor, apkSize: Long, sourcePackage: String): Bundle {
        val result = Bundle()
        return try {
            val cmd = arrayOf("pm", "install", "-r", "-i", sourcePackage, "--user", "current", "-S", "$apkSize")
            val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { output.append(it).append('\n') }
                    }
                }
            }
            reader.start()
            ParcelFileDescriptor.AutoCloseInputStream(apk).use { input ->
                proc.outputStream.use { input.copyTo(it, 64 * 1024) }
            }
            val done = awaitProcess(proc, 120_000L)
            if (!done) proc.destroyForcibly()
            reader.join(5_000L)
            result.putInt("exit", if (done) proc.exitValue() else -1)
            result.putString("out", output.toString())
            result.putString("err", if (done) "" else "pm install timed out")
            result
        } catch (e: Throwable) {
            result.putInt("exit", -1)
            result.putString("out", "")
            result.putString("err", e.message.orEmpty())
            result
        }
    }
}
