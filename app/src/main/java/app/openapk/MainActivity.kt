package app.openapk

import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        /* 沉浸式全屏：让内容延伸到状态栏/导航栏底下，否则系统栏区域会透出桌面壁纸，
           在非16:9设备（尤其手机）上看起来像是背景没铺满。必须在 setContent 之前调用。 */
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Prefs 先起来，L 才知道该用哪种语言
        Prefs.init(this)
        /* 系统语言改过的话，Activity 会重建后走到这里：刚切成简体中文就问一次要不要换国内源。
           必须在 L.init 之前 —— 它会把进程默认 Locale 改成 App 内语言，之后就分不清系统语言了。 */
        Prefs.noteSystemLanguage()
        L.init(this)
        Images.init(this)
        UpdateIndex.init(this)
        DirectCheck.init(this)
        Summaries.init(this)
        CatalogIndex.init(this)
        Hero.init(this)
        Mirror.init(this)
        /* 包安装广播：PackageInstaller 的终态在部分 TV ROM 上不会回传，
           靠它把「正在安装」收掉（见 Installer.installingPkg 的注释） */
        Installer.init(applicationContext)
        ElevatedInstall.init(this)
        Prefs.systemDark = isNight(resources.configuration)
        setContent {
            /* 更新索引：先读缓存（立刻能显示「可更新」），首帧后 2.5s 再联网刷新。
               没有配置索引地址时这两个调用都是空操作，不会发任何请求。 */
            LaunchedEffect(Unit) { UpdateIndex.refresh(applicationContext) }
            /* 镜像候选配置：同样先用本地缓存（Mirror.init 里已读），首帧后联网刷新一次。
               没配置地址时是空操作。 */
            LaunchedEffect(Unit) { Mirror.refreshConfig() }
            /* 多语言简介：同样是「先读缓存，首帧后联网」。两条链路互不依赖，
               简介拉不到不影响版本检测，也不会让详情页空着。 */
            LaunchedEffect(Unit) { Summaries.refresh() }
            /* 远程目录：首帧读的是 OpenApkApp() 里 Catalog.load() 的内置快照，这里只负责追新。
               验签不过 / 拉不到就继续用内置那份，不报错、不空屏。 */
            LaunchedEffect(Unit) { CatalogIndex.refresh() }
            KeepScreenOnWhileInstalling()
            /* 系统栏（状态栏/导航栏）图标颜色跟主题走：亮色背景用深色图标，暗色背景用浅色图标。
               C.dark 是 Compose state，这里用 SideEffect 在每次重组后同步，覆盖手动切换主题的场景。 */
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !C.dark
                controller.isAppearanceLightNavigationBars = !C.dark
            }
            OpenApkApp()
        }
    }

    /** 安装期间保持亮屏：只要还有下载 / 校验 / 安装任务在跑，就给窗口挂 KEEP_SCREEN_ON。
     *
     *  电视的「自动锁屏」其实是两条独立的计时：屏幕超时休眠 + 屏保（Daydream）。
     *  FLAG_KEEP_SCREEN_ON 会让系统在窗口可见期间持有一把屏幕唤醒锁，两条计时都被按住，
     *  所以进度条不会跑到一半电视黑屏、把下载和安装会话掐掉。
     *  任务结束（成功 / 失败 / 取消）自动撤掉 flag，不改系统设置、不需要额外权限，
     *  也不影响用户离开本应用之后电视的正常休眠行为。 */
    @Composable
    private fun KeepScreenOnWhileInstalling() {
        val active = Installer.active
        DisposableEffect(active) {
            if (active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Prefs.systemDark = isNight(newConfig)
    }

    private fun isNight(c: Configuration) = c.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    override fun onResume() {
        super.onResume()
        /* 先让包列表快照失效，再对账：用户可能刚在系统安装界面点完「安装」切回来，
           包安装广播在我们恢复之前就发过了，这里按实际版本把「正在安装」收掉 */
        Device.tick++
        Installer.reconcile(this)
        /* 电视按电源键只是待机，进程往往还活着：切回来走的是 onResume 而不是 onCreate，
           所以「只在启动时拉一次目录」在长待机的机器上等于永不更新。
           这里补一次「距上次成功超过 6 小时才真的联网」，304 命中时几乎零成本。 */
        lifecycleScope.launch { CatalogIndex.refreshIfStale(6 * 60 * 60 * 1000L) }
        /* 服务端更新索引对沉寂应用最多退避 7 天，这里对**已装的**那几十个直接问 GitHub，
           每仓库 6 小时内只查一次、一轮最多 20 个。冷启动也会走到 onResume，所以不用
           再在 onCreate 里重复排一次。 */
        lifecycleScope.launch {
            DirectCheck.run(applicationContext, installedApps(applicationContext).map { it.first })
        }
    }
}
