package app.openapk

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

enum class Tab(val label: Int) {
    Discover(R.string.tab_discover),
    Categories(R.string.tab_categories),
    Search(R.string.tab_search),
    Mine(R.string.tab_mine),
    Settings(R.string.tab_settings),
}

class FocusHandoff {
    val target = FocusRequester()
    var pending by mutableStateOf(true)
}

/**
 * 分类页的浏览状态：网格滚动位置 + 当前货架 + 当前标签。
 *
 * 进详情页时这一整枝（`when` 里的分类分支）会从组合里移除，分类内的 `remember`
 * 全部作废 —— 返回后网格回到第一行、货架和标签也回到「全部」，用户点开第 5 行
 * 的第 3 张，回来却落回顶部。状态因此按分类各存一份放在 [MainScreen]（它始终
 * 在组合里），用分类名（group key）取，返回时原地不动。
 *
 * 分类是固定 13 个，每条只有一两个 LazyGridState 的引用，不做淘汰。
 */
class RoomMemo {
    val grid = LazyGridState()
    /** 上一次的筛选组合；变了才把网格滚回顶部（从详情返回时组合不变，位置保留） */
    var filterKey: String? = null
    val pick = mutableStateOf<String?>(null)
    val pickTag = mutableStateOf<String?>(null)
}

/**
 * 专题页的浏览状态：滚动位置 + 最后聚焦的那一款。
 *
 * 理由同 [RoomMemo]：点进详情时专题页整枝离开组合，返回要靠这份状态落回原处。
 * 专题数量很少（一期一个，将来也就十几个），不做淘汰。
 */
class TopicMemo {
    val list = LazyListState()
    val grid = LazyGridState()
    val last = mutableStateOf<String?>(null)
}

/** 分类色点：与原型 CHIPS 配色一致（详情页标签、分类页共用） */
private fun chipColor(k: String) = when (k) {
    "Streaming" -> Color(0xFFC86BA0)
    "Video" -> Color(0xFFE0795C)
    "Video players" -> Color(0xFF4FA3A0)
    "Live TV" -> Color(0xFFE0795C)
    "Media servers" -> Color(0xFF5C9C79)
    "Unclassified" -> Color(0xFF8A8F99)
    "Launchers" -> Color(0xFF5B8FC9)
    "Tools" -> Color(0xFFA9906B)
    "VPN & network" -> Color(0xFF6D8BC7)
    "Games" -> Color(0xFF8772C4)
    else -> Color(0xFF8A8F99)
}

/** 一级分类磁贴的小图标：键是 group（12 个 ASCII key），不是上游 room */
private fun groupIcon(k: String) = when (k) {
    "video" -> Icons.Play
    "photos" -> Icons.Tv
    "music" -> Icons.Music
    "games" -> Icons.Pad
    "reading" -> Icons.Book
    "social" -> Icons.Chip
    "browser" -> Icons.Search
    "home" -> Icons.Home
    "desktop" -> Icons.Grid
    "stores" -> Icons.Down
    "ai" -> Icons.Star
    "system" -> Icons.Tool
    "other" -> Icons.Dots
    else -> Icons.Grid
}

private fun appsOfGroup(k: String): List<App> {
    Catalog.indexVisible()
    return Catalog.byGroup[k].orEmpty()
}

private fun groupTotal(k: String): Int = Catalog.groupAll[k] ?: 0

/** 上游原始标签维度的取数：详情页「同分类」用它，粒度比一级分类细 */
private fun appsOfRoom(k: String): List<App> {
    Catalog.indexVisible()
    return Catalog.byRoom[k].orEmpty()
}

private fun roomTotal(k: String): Int = Catalog.roomAll[k] ?: 0

/* ============================================================
   根
   ============================================================ */
@Composable
fun OpenApkApp() {
    val activity = LocalContext.current as Activity
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        Catalog.load(ctx)
        /* 目录一读完就开始在后台把首屏的图拉到磁盘上；已装应用的图标排最前（「我的应用」每次都是这一批） */
        Warm.installedPkgs = withContext(Dispatchers.IO) { runCatching { Device.all(ctx).keys }.getOrDefault(emptySet()) }
        Warm.start()
    }

    var tab by remember { mutableStateOf(Tab.Discover) }
    var detail by remember { mutableStateOf<String?>(null) }
    var room by remember { mutableStateOf<String?>(null) }
    /* 专题是叠在首页上的二级页：只从首页专题卡进入，返回回首页 */
    var topic by remember { mutableStateOf<String?>(null) }
    /* 关于页是叠在设置之上的二级页：只从设置进入，返回时回到设置
       （tab 不动，所以不需要像 room 那样记来源） */
    var about by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    var homeMemo by remember { mutableStateOf<String?>(null) }
    /* 上次在首页聚焦的元素：memo 是应用 id（null = 主推位），row 是它在货架里的行号。
       返回首页时先滚回这一行再抢焦点，否则主推卡已被 LazyColumn 回收，会落到无焦点状态 */
    var homeRow by remember { mutableIntStateOf(0) }
    var roomMemoId by remember { mutableStateOf<String?>(null) }
    var lastInstalled by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var settingsFrom by remember { mutableStateOf(Tab.Discover) }
    /* 首页回到顶部的双击退出：仅记录首页根页上最近一次 BACK，1 秒内再按直接退出 */
    var lastHomeBack by remember { mutableStateOf(0L) }
    val handoff = remember { FocusHandoff() }
    val heroReq = remember { FocusRequester() }
    val navReq = remember { Tab.entries.associateWith { FocusRequester() } }
    /* 首页货架是可滚动的：状态提到这里，进详情再返回时滚动位置不丢 */
    val homeList = rememberLazyListState()
    /* 「我的应用」的列表同理 */
    val mineList = rememberLazyListState()
    /* 分类页的滚动位置与筛选状态，按分类名各存一份。分类页在进详情时会被整枝移除
       （见上面的 `when`），返回要能落回原处，状态就不能放在分类页自己身上。
       数量固定（13 个一级分类），跨会话不做持久化。 */
    val roomMemo = remember { HashMap<String, RoomMemo>() }
    fun memoOf(k: String) = roomMemo.getOrPut(k) { RoomMemo() }
    /* 专题页同理，按专题 id 各存一份 */
    val topicMemo = remember { HashMap<String, TopicMemo>() }
    fun memoOfTopic(k: String) = topicMemo.getOrPut(k) { TopicMemo() }

    /* 调试直达：`adb shell am start -n app.openapk/.MainActivity -e app <id>`
       直接落到某款应用的详情页，方便按 id 截图核对（只在 debug 包里生效）。
       key 用目录大小：目录是流式异步解析的，Unit 时机还没读完，byId 必然为空。 */
    var deepLinked by remember { mutableStateOf(false) }
    LaunchedEffect(Catalog.apps.size) {
        if (deepLinked || !BuildConfig.DEBUG || Catalog.apps.isEmpty()) return@LaunchedEffect
        val id = (activity.intent ?: return@LaunchedEffect).getStringExtra("app")
        if (id != null && Catalog.byId(id) != null) {
            deepLinked = true
            detail = id
            handoff.pending = true
        }
    }

    /* 专题也有调试直达：`-e topic new-tv`。首页专题卡要按方向键才够得着，
       截图核对时直接落到专题页更省事（同样只在 debug 包生效）。 */
    var topicLinked by remember { mutableStateOf(false) }
    LaunchedEffect(Catalog.topics) {
        if (topicLinked || !BuildConfig.DEBUG || Catalog.topics.isEmpty()) return@LaunchedEffect
        val id = activity.intent?.getStringExtra("topic") ?: return@LaunchedEffect
        if (Catalog.topics.any { it.id == id }) {
            topicLinked = true
            topic = id
            handoff.pending = true
        }
    }

    if (Catalog.apps.isEmpty()) {
        DesignCanvas { Splash(Modifier.align(Alignment.Center)) }
        return
    }

    /* 系统语言刚切成简体中文（见 Prefs.noteSystemLanguage）：问一次要不要把下载源换成国内镜像。
       必须等目录就绪之后再弹 —— 启动页阶段主窗口还没有焦点，上面再盖一个 Dialog 窗口会让
       输入事件无处可去（实测直接 ANR：Input dispatching timed out, no focused window）。 */
    if (Prefs.askMirror) MirrorAskDialog(
        onSwitch = {
            Prefs.useSource(Prefs.SOURCE_MIRROR)
            toast = str(R.string.toast_source, str(R.string.source_mirror))
        },
        onKeep = { Prefs.askMirror = false },
    )

    // 必须等目录加载完再算：否则 remember 会把「空列表」缓存下来，首屏永远是空的
    // Images.epoch 也进 key：某张横幅被判定取不到时要能把这一项从主推位换掉
    val hero = remember(Catalog.apps.size, Prefs.filterKey, Images.epoch) { Hero.playlist() }
    // 只跟数量绑定：坏图被替换时列表内容会变，但游标不该跟着跳回起点
    var heroIdx by remember(hero.size) { mutableIntStateOf(Hero.start(hero.size)) }
    var heroFocus by remember { mutableStateOf(false) }
    val heroTints = wallTints(hero)

    val notFound = detail?.let { Catalog.byId(it) }

    // 详情页背景跟着这个应用走：拿应用图标的主色，撑起同样三团色雾
    val detailWall = art(notFound?.art?.icon ?: notFound?.art?.wall, 24)
    val appTints = remember(detailWall) {
        detailWall?.let { b -> val c = vivid(meanColor(b), 6f); listOf(c, c, c) } ?: emptyList()
    }
    val tints = if (appTints.isNotEmpty()) appTints else heroTints

    /* 顶栏角标：① 「我的应用」= 已装应用里有几款可更新，判据和「我的应用」页是同一个函数；
       ② 齿轮 = OpenAPK TV 自己有新版。原来这两件事分别只写在「我的应用」的副标和
       「设置 › 检查更新」那一行里，不专门走过去就不知道有更新。
       包列表的读取放 Default 线程：getInstalledPackages 是一次 binder 调用，别占首帧。 */
    var updateCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(Device.tick, Device.ready, UpdateIndex.epoch, Catalog.apps.size) {
        updateCount = withContext(Dispatchers.Default) {
            installedApps(ctx).count { (a, i) -> UpdateIndex.needsInstall(a, i) }
        }
    }
    /* debug 包与正式包包名不同，装不了正式版自更新：设置页的「检查更新」已按 !DEBUG 隐藏提示，
       齿轮绿点也必须同一个口径，否则调试包会出现「有点但设置里没有更新」的矛盾。 */
    val selfNew = !BuildConfig.DEBUG && UpdateIndex.selfNewer() && Installer.jobs[Installer.SELF_ID] == null

    fun openDetail(id: String) { detail = id; handoff.pending = true }
    fun closeDetail() { detail = null; handoff.pending = true }
    fun openRoom(k: String) { room = k; handoff.pending = true }
    fun closeRoom() { room = null; handoff.pending = true }
    fun openTopic(id: String) { topic = id; handoff.pending = true }
    fun closeTopic() { topic = null; handoff.pending = true }
    fun closeAbout() { about = false; handoff.pending = true }
    /* 子页没有导航栏，返回一律回首页 */
    fun goHome() { tab = Tab.Discover; typing = false; handoff.pending = true }

    /* 一级页（首页 / 分类 / 我的应用）按遥控器设置键直接进设置页。 */
    fun openSettings() { settingsFrom = tab; tab = Tab.Settings; handoff.pending = true }

    BackHandler {
        val atHome = tab == Tab.Discover && detail == null && room == null && topic == null && !about
        if (!atHome) lastHomeBack = 0L
        when {
            about -> closeAbout()
            detail != null -> closeDetail()
            room != null -> closeRoom()
            topic != null -> closeTopic()
            tab == Tab.Search && query.isNotEmpty() -> { query = ""; handoff.pending = true }
            tab != Tab.Discover -> { tab = Tab.Discover; handoff.pending = true }
            else -> {
                val now = System.currentTimeMillis()
                /* 双击返回：无论滚到哪，连按两下直接退出 */
                if (now - lastHomeBack in 0..1000L) {
                    lastHomeBack = 0L
                    activity.finish()
                    return@BackHandler
                }
                val atTop = homeList.firstVisibleItemIndex == 0 && homeList.firstVisibleItemScrollOffset == 0
                if (atTop) {
                    lastHomeBack = 0L
                    activity.finish()
                } else {
                    /* First BACK returns to the top and parks focus on the nav pill, not the
                       hero card: focusing the hero pauses the carousel by design (so OK cannot
                       open a slide that has already changed), which would leave the home screen
                       frozen after returning. The nav pill is a safe target and keeps the
                       carousel running; a second BACK within 1s still exits. */
                    lastHomeBack = now
                    scope.launch {
                        homeList.scrollToItem(0)
                        runCatching { navReq[Tab.Discover]?.requestFocus() }
                    }
                }
            }
        }
    }

    LaunchedEffect(toast) { if (toast != null) { delay(2600); toast = null } }

    /* 下载换源时弹一条应用内提示。Installer 跑在后台协程里，不能直接改这里的 toast 状态，
       所以用 Installer.mirrorNotice 当中转：读到就显示并立刻清空，避免下次进界面重复弹。
       为什么不用系统 Toast —— 见 Installer.mirrorNotice 的注释（TV 上会被系统杀掉）。 */
    LaunchedEffect(Installer.mirrorNotice) {
        val n = Installer.mirrorNotice ?: return@LaunchedEffect
        toast = n
        Installer.mirrorNotice = null
    }

    /* 主推位轮播：只在首页、无子页、焦点不在大卡上时才走表。
       焦点在大卡上必须暂停，否则用户盯着 A 按 OK 会打开已经切过去的 B */
    LaunchedEffect(tab, detail, room, heroIdx, heroFocus, hero.size) {
        if (tab != Tab.Discover || detail != null || room != null || heroFocus || hero.size < 2) {
            return@LaunchedEffect
        }
        delay(HERO_INTERVAL_MS)
        val next = (heroIdx + 1) % hero.size
        heroIdx = next
        Prefs.useHero(next)
    }

    /* 提前把下一张解好，切换那一帧不要空白。maxWidth 必须和 HeroBig 里的一致，否则不命中缓存 */
    LaunchedEffect(hero, heroIdx) {
        if (hero.size < 2) return@LaunchedEffect
        hero[Math.floorMod(heroIdx + 1, hero.size)].art.banner?.let { Images.load(it, HERO_WIDTH) }
    }

    DesignCanvas(tints) {
        Box(
            Modifier.fillMaxSize().onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                /* 遥控器「设置」键各家键值不一：标准 Settings 与老遥控器的 Menu 都接 */
                val isSettingsKey = e.key == Key.Settings || e.key == Key.Menu
                val topPage = tab == Tab.Discover || tab == Tab.Categories || tab == Tab.Mine
                if (isSettingsKey && topPage && detail == null && room == null && topic == null && !about) {
                    openSettings()
                    true
                } else false
            },
        ) {
            Box(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 30.dp)) {
                Panel(
                    Modifier.fillMaxSize().onPreviewKeyEvent { e ->
                        if (tab != Tab.Search || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val ch = e.utf16CodePoint
                        when {
                            e.key == Key.Backspace -> { query = query.dropLast(1); typing = true; true }
                            ch in 32..126 -> { query += ch.toChar(); typing = true; true }
                            else -> false
                        }
                    },
                ) {
                    /* 一级页（发现 / 分类 / 我的应用）都有顶部导航；
                       二级页（分类 / 详情 / 搜索 / 设置 / 关于）无导航、左上返回 */
                    val subPage = detail != null || room != null || topic != null || about ||
                        tab == Tab.Search || tab == Tab.Settings
                    if (!subPage) TopBar(
                        tab = tab,
                        deep = room != null,
                        onTab = { t ->
                            if (t == Tab.Search) { typing = false }
                            tab = t
                            /* 2026-12-18 用户要求：按 OK 切换导航项后焦点留在导航栏，
                               不要像进详情页/分类页那样自动把焦点交接去内容区第一项。
                               不再设 handoff.pending，改成直接把焦点请求回这一项自己 */
                            runCatching { navReq[t]?.requestFocus() }
                            if (t != Tab.Mine) lastInstalled = lastInstalled
                        },
                        requesters = navReq,
                        onSearch = { tab = Tab.Search; typing = false; handoff.pending = true },
                        onGear = { settingsFrom = tab; tab = Tab.Settings; handoff.pending = true },
                        updates = updateCount,
                        selfNew = selfNew,
                        handoff = handoff,
                    )
                    val app = notFound
                    val r = room
                    /* 专题对象从目录里找：远程目录换过之后旧 id 可能已经没了，那就静默退回首页 */
                    val tp = topic?.let { id -> Catalog.topics.firstOrNull { it.id == id } }
                    when {
                        /* 关于页盖住设置页（tab 仍是 Settings），所以排在最前 */
                        about -> AboutScreen(
                            toast = { toast = it },
                            onBack = { closeAbout() },
                            handoff = handoff,
                        )
                        app != null -> DetailScreen(
                            app = app,
                            onBack = { closeDetail() },
                            onOpen = { openDetail(it) },
                            handoff = handoff,
                        )
                        r != null -> RoomScreen(
                            room = r,
                            memo = memoOf(r),
                            last = roomMemoId,
                            onFocusApp = { roomMemoId = it },
                            onBack = { closeRoom() },
                            openDetail = { openDetail(it) },
                            handoff = handoff,
                        )
                        tp != null -> TopicScreen(
                            topic = tp,
                            memo = memoOfTopic(tp.id),
                            onBack = { closeTopic() },
                            openDetail = { openDetail(it) },
                            handoff = handoff,
                        )
                        else -> when (tab) {
                            Tab.Discover -> HomeScreen(
                                hero = hero,
                                heroIdx = heroIdx,
                                heroRequester = heroReq,
                                onHeroFocus = { f ->
                                    heroFocus = f
                                    /* 主推位获得焦点 = 用户回到了最上面，返回时该落到这里 */
                                    if (f) { homeMemo = null; homeRow = 0 }
                                },
                                lastId = homeMemo,
                                onCardFocus = { id, row -> homeMemo = id; homeRow = row },
                                openDetail = { openDetail(it) },
                                openRoom = { openRoom(it) },
                                openTopic = { openTopic(it) },
                                listState = homeList,
                                handoff = handoff,
                            )
                            Tab.Categories -> CatsScreen(
                                openRoom = { openRoom(it) },
                                handoff = handoff,
                            )
                            Tab.Mine -> MineScreen(
                                last = lastInstalled,
                                onFocusApp = { lastInstalled = it },
                                openDetail = { openDetail(it) },
                                openSettings = { settingsFrom = Tab.Mine; tab = Tab.Settings; handoff.pending = true },
                                onDiscover = { tab = Tab.Discover; handoff.pending = true },
                                toast = { toast = it },
                                handoff = handoff,
                                listState = mineList,
                            )
                            Tab.Search -> SearchScreen(
                                query = query,
                                onQuery = { query = it },
                                typing = typing,
                                onTyping = { typing = it },
                                openDetail = { openDetail(it); typing = false },
                                onBack = { goHome() },
                                handoff = handoff,
                            )
                            Tab.Settings -> SettingsScreen(
                                toast = { toast = it },
                                onAbout = { about = true; handoff.pending = true },
                                onBack = { tab = settingsFrom; handoff.pending = true },
                                handoff = handoff,
                            )
                        }
                    }
                    ToastHost(toast)
                }
            }
        }
    }

    // 新视图的目标控件可能还没组合出来：等两拍再抢焦点（首帧的自动聚焦会先落在左上）
    LaunchedEffect(handoff.pending, tab, room, detail, topic, about) {
        if (!handoff.pending) return@LaunchedEffect
        /* 回首页先把货架滚回上次那一行：主推卡可能早已被 LazyColumn 回收，
           直接对 hero 抢焦点会失败，最后整页没有焦点 */
        val home = tab == Tab.Discover && detail == null && room == null && topic == null && !about
        if (home) runCatching { homeList.scrollToItem(homeRow) }
        delay(120)
        /* Landing on the hero card pauses the carousel by design; a fresh start (no memo)
           would otherwise freeze the home screen immediately. Park on the nav pill instead. */
        val req = if (home && homeMemo == null) (navReq[Tab.Discover] ?: heroReq) else handoff.target
        runCatching { req.requestFocus() }
        delay(80)
        runCatching { req.requestFocus() }
        handoff.pending = false
    }
}

@Composable
private fun Splash(modifier: Modifier = Modifier) {
    /* 启动页只有一两秒，品牌块要够重才看得见：96dp 徽标 + 38sp 名字
       （顶栏是 30dp / 17sp，两处本来就不是一套尺寸，别拉到一起） */
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand(96.dp)
            Spacer(Modifier.width(18.dp))
            T(str(R.string.app_name), 38.sp, weight = FontWeight.Bold, tight = true)
        }
        Spacer(Modifier.height(28.dp))
        /* 进度条：按已读字节估算，低端电视冷启动时让用户知道没卡死 */
        Box(Modifier.width(340.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(C.Fg.copy(alpha = 0.12f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(Catalog.progress).background(C.Fg.copy(alpha = 0.7f)))
        }
    }
}

/* ============================================================
   顶栏：品牌 / 胶囊导航 / 时钟 + 设置
   ============================================================ */
@Composable
private fun BoxScope.TopBar(
    tab: Tab,
    deep: Boolean,
    onTab: (Tab) -> Unit,
    requesters: Map<Tab, FocusRequester>,
    onSearch: () -> Unit,
    onGear: () -> Unit,
    /** 「我的应用」可更新的款数，标在该标签右上角；0 = 不标 */
    updates: Int = 0,
    /** OpenAPK TV 自己有新版：标成齿轮右上角的一个点 */
    selfNew: Boolean = false,
    handoff: FocusHandoff,
) {
    /* 2026-12-17 改版：三段式 —— 左品牌、中导航、右工具。
       以前是「品牌 + 分隔线 + 一整条带描边的胶囊」全挤在左边，右边只剩两个图标，重心偏左；
       胶囊里选中 / 未选中只差一层灰，选中和聚焦又都用整块底色，容易混。
       现在导航去掉外框，三个选项只是文字，选中 = 字加粗 + 下面一条短横线，聚焦 = 反色胶囊 ——
       「我在哪」和「焦点在哪」是两种不同的视觉语言。 */
    Box(Modifier.at(0, 4).width(1152.dp).height(64.dp)) {
        /* 左：品牌 */
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Brand(40.dp)
            Spacer(Modifier.width(11.dp))
            T(str(R.string.app_name), 19.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
        }

        /* 中：导航。三项等宽（先量出最宽的标签，再各加左右 22dp），整组在整条顶栏上居中。
           等宽不靠 weight：Row 是 wrap-content，weight 会把剩余宽度全分给它，导致没法居中 */
        val entries = listOf(Tab.Discover, Tab.Categories, Tab.Mine)
        val labels = entries.map { t -> if (t == Tab.Mine) str(R.string.mine_title) else str(t.label) }
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val itemW = remember(labels.joinToString("\u0001"), density) {
            val widest = labels.maxOf { l ->
                measurer.measure(
                    AnnotatedString(l),
                    TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                ).size.width
            }
            /* 左右各 22dp；「我的应用」右上角的更新角标压在这块余量里，不顶到字 */
            with(density) { widest.toDp() } + 44.dp
        }
        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            entries.forEachIndexed { i, t ->
                NavItem(
                    text = labels[i],
                    width = itemW,
                    selected = tab == t && !deep,
                    enabled = !deep,
                    onClick = { onTab(t) },
                    requester = requesters[t],
                    /* 正停在「我的应用」上时不标：页头副标已经写了「M 项可更新」 */
                    badge = if (t == Tab.Mine && tab != Tab.Mine) updates else 0,
                )
            }
        }

        /* 右：工具（搜索 + 设置）。搜索页里搜索钮是选中态；进了分类（deep）设置钮不显示 */
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            val onSearchTab = tab == Tab.Search && !deep
            TopIconBtn(
                icon = Icons.Search,
                onClick = onSearch,
                enabled = !deep,
                selected = onSearchTab,
            )
            Spacer(Modifier.width(8.dp))
            if (!deep) TopIconBtn(Icons.Gear, onGear, enabled = true, dot = selfNew)
        }
    }
}

/** 顶栏方形图标按钮（40×40、12dp 圆角，对标原型 .ico-btn） */
@Composable
private fun TopIconBtn(
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean = false,
    /** 右上角的小圆点（齿轮：有新版本可装） */
    dot: Boolean = false,
) {
    Focusable(onClick, Modifier.focusProperties { canFocus = enabled }) { f ->
        Box(
            Modifier.size(46.dp).ring(f, 14.dp, 1.06f)
                .background(
                    when {
                        f -> C.HiBg
                        selected -> C.Fg.copy(alpha = 0.14f)
                        else -> Color.Transparent
                    },
                    RoundedCornerShape(14.dp),
                )
                .border(1.dp, if (f) Color.Transparent else Color.Transparent, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Ico(icon, 20.dp, if (f) C.HiFg else if (selected) C.Fg else C.Fg2)
            if (dot) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp)
                        .size(8.dp).background(C.Green, CircleShape),
                )
            }
        }
    }
}

@Composable
private fun NavItem(
    text: String,
    width: Dp,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    requester: FocusRequester? = null,
    /** 右上角的数字角标（可更新款数）；0 = 不画 */
    badge: Int = 0,
) {
    Focusable(onClick, Modifier.focusProperties { canFocus = enabled }, requester) { f ->
        /* 不走外扩焦点环：ring() 会向外画 2+2+7dp 的环，导航项又紧挨着，环会盖到邻项上。
           聚焦 = 整个胶囊反色（C.HiBg + 深色字），边缘完整留在自己 46dp 的高度内。
           选中 = 字加粗 + 底部一条短横线（不加底色），所以「选中」和「聚焦」一眼分得开：
           焦点停在别的选项上时，选中那项仍然留着横线，用户知道自己还在哪个页。 */
        val bg by animateColorAsState(if (f) C.HiBg else Color.Transparent, tween(140), label = "nav-item-bg")
        val bar by animateFloatAsState(if (selected && !f) 1f else 0f, tween(160), label = "nav-bar")
        Box(
            Modifier.width(width).height(46.dp).background(bg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            T(
                text, 17.sp,
                color = if (f) C.HiFg else if (selected) C.Fg else C.Fg3,
                /* 顶栏是 3 米外最先要找的「方向标」：静息 SemiBold，选中 / 聚焦 Bold */
                weight = if (f || selected) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
            )
            /* 选中横线：22×3，圆头，落在胶囊下沿内 5dp */
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                    .width(22.dp).height(3.dp).graphicsLayer { alpha = bar }
                    .background(C.Fg, CircleShape),
            )
            /* 更新角标：和「我的应用」行里的「更新」胶囊同一个琥珀色。聚焦时整颗反色，
               琥珀压在反色底上仍然看得见，所以不用跟着换色 */
            if (badge > 0) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 4.dp)
                        .height(17.dp).clip(CircleShape)
                        .background(C.Green)
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        if (badge > 99) "99+" else badge.toString(), 11.sp,
                        color = C.OnGreen, weight = FontWeight.Bold, tight = true, maxLines = 1,
                    )
                }
            }
        }
    }
}

/* ============================================================
   首页：主推卡 + 本周热门 + 人工专题 + 最近更新 + 12 个一级分类货架
   ============================================================ */
/* ---------------- 首页：可纵向滚动的分栏货架 ----------------
   顶部导航固定，滚动视口 72..660（588 高）。视口内节奏：
     主推 344 ─24→ 专题货架（标题 24 + 10 + 行 168，卡面 148）
              ─24→ 最近更新（标题 24 + 16 + 卡行 148：图 123.75 + 8 + 名 16.25）
              ─→ 24→ 每个分类一栏（行 148：16:9 图 + 名）
   每栏 5 张卡：首位一张窄的「全部」卡（宽 128，卡面写这一栏的总数），
   后面 4 个应用等宽，横向间距 20 —— 应用卡宽 = (1152-128-80)/4 = 236。
   分栏集合与顺序 = 分类页的一级分类（GROUP_KEYS，后接 OTHER），
   名字走 groupName()、数量走 tile_count，和磁贴是同一套口径。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BoxScope.HomeScreen(
    hero: List<App>,
    heroIdx: Int,
    heroRequester: FocusRequester,
    onHeroFocus: (Boolean) -> Unit,
    lastId: String?,
    onCardFocus: (String, Int) -> Unit,
    openDetail: (String) -> Unit,
    openRoom: (String) -> Unit,
    openTopic: (String) -> Unit,
    listState: LazyListState,
    handoff: FocusHandoff,
) {
    if (hero.isEmpty()) return

    val pool = remember(Prefs.filterKey) { Catalog.homeFeed }
    val recent = remember(Prefs.filterKey, UpdateIndex.epoch) {
        /* 索引到了（epoch 变）要重算：这一行读的是「比内置目录新的 Release」，见 Catalog.recentUpdates */
        Catalog.recentUpdates(12)
    }
    /* 分类分栏：和「分类」页同一套一级分类 —— 分组键是 group 而不是上游 room，
       顺序也照抄 GROUP_KEYS（「其它」压最后），不按数量重排。
       这样首页看到的 12 栏、名字、先后，与分类页的 12 个磁贴一一对应。
       每栏星标前 4，附带该分类的可见总数（副标用）。 */
    val shelves = remember(Prefs.filterKey) {
        val byGroup = pool.groupBy { it.group }
        (GROUP_KEYS + GROUP_OTHER).mapNotNull { g ->
            val all = byGroup[g] ?: return@mapNotNull null
            /* 每天从星标前 20 里轮换 4 款（见 Catalog.shelfPicks），常来的人每天看到不同的一批 */
            Triple(g, Catalog.shelfPicks(all), all.size)
        }
    }
    /* 右栏「每日发现」：每天换一批 4 款，各来自不同分类。
       以前这里是「按星标取前 4」，而那 4 款恰好都是各自分类栏的首卡 ——
       同一屏上同样四个应用出现两次；换成「更新最勤」又和下面「最近更新」撞语义
       （都在说新鲜）。所以这一栏干脆换个目的：让目录里 98% 见不到的应用有机会露面。
       同一天内顺序固定（按 日期+id 的哈希），跨天整批换人。 */
    val picks = remember(hero, recent, shelves, Prefs.filterKey) {
        val seen = hero.mapTo(HashSet()) { it.id }
        recent.mapTo(seen) { it.id }
        shelves.mapTo(seen) { it.second.first().id }
        Catalog.dailyPicks(4, seen)
    }

    /* 人工专题（catalog 根级 topics）：只取目录里真解得出来的，并且第一位应用要有横幅 ——
       卡片是拿它的横幅打底的，没有横幅就退成一整块纯色，不如不出现。
       专题随期数增长，首页排成一条横向货架；一期时它正好占满一行，多期左右走。 */
    val topics = remember(Catalog.topics, Prefs.filterKey) {
        Catalog.topics.mapNotNull { t ->
            val apps = t.resolved().filter { it.art.banner != null || it.art.icon != null }
            if (apps.isEmpty()) null else t to apps
        }
    }
    /* 行号：0 主推、1 专题（有专题时）、2 最近更新、之后每个分类一栏。
       专题可能没有（离线旧目录），所以 recentRow / shelfBase 都按有没有它算，别写死。 */
    val topicRow = 1
    val recentRow = if (topics.isNotEmpty()) 2 else 1
    val shelfBase = if (topics.isNotEmpty()) 3 else 2

    /* 焦点换行时把整行对齐到视口顶部。LazyColumn 自带的 bringIntoView 只保证
       被聚焦的那张卡可见，行标题会被切掉；这里显式对齐，保证「标题 + 卡行」一起出现。
       行序号见 [recentRow] / [shelfBase]。 */
    val scope = rememberCoroutineScope()
    fun alignRow(index: Int) {
        /* 已经对齐时不再发滚动：同一行内左右移动，每一格都会调到这里 */
        if (listState.firstVisibleItemIndex == index && listState.firstVisibleItemScrollOffset == 0) return
        scope.launch { runCatching { listState.animateScrollToItem(index) } }
    }

    /* Canvas column is 1152dp; the viewport extends 16dp past each edge because the focus
       ring is drawn outside the card bounds (gap 2 + ring 2 + halo 7) and LazyColumn clips
       at its own bounds, which would flatten the outer ring of edge cards.
       Center an oversized LazyRow/LazyColumn inside a Box and use requiredWidth: width()
       would be clamped to 1152dp, while offset(-16) on top of the overflow gets applied a
       second time by the parent Box (the whole column shifts 16dp left, misaligning with
       the top bar and escaping the bottom fade overlay - the bright strip bug). */
    BoxWithConstraints(
        Modifier.at(0, 72).width(1152.dp).height(588.dp),
        contentAlignment = Alignment.Center,
    ) {
      /* 纵向滚动只认 alignRow 一种：LazyColumn 自带的 bringIntoView 会先把聚焦卡「最少挪动」地
         拉进视口（常常往下推一截），alignRow 紧接着又把整行对齐到顶部 —— 两次方向相反的滚动
         叠在一起，就是用户看到的「一下上一下下」。这里把纵向的默认挪动关掉；
         行内的 LazyRow 重新拿回默认规则（rowSpec），左右滚动照常 */
      val rowSpec = LocalBringIntoViewSpec.current
      CompositionLocalProvider(LocalBringIntoViewSpec provides NoVerticalNudge) {
      LazyColumn(
        state = listState,
        modifier = Modifier.requiredWidth(maxWidth + 32.dp).height(588.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 40.dp),
        /* 第一屏要露出「最近更新」的标题，提示下面还有内容：
           主推 344→304、行距 24→20、专题行 180→172，合计省出约 56dp */
        verticalArrangement = Arrangement.spacedBy(20.dp),
      ) {
        /* 主推卡 648×304 + 右侧每日发现 484，顶部对齐。
           每日发现内容 38 起，4 行 × 62 高、步长 68，末行 242..304 与主推卡底边齐平。 */
        item(key = "hero") {
            Box(Modifier.fillMaxWidth().height(304.dp)) {
                HeroCarousel(
                    hero = hero,
                    idx = heroIdx,
                    modifier = Modifier.width(648.dp).height(304.dp),
                    requester = heroRequester,
                    /* 纵向默认挪动已关，回到最上面要自己滚 */
                    onFocusChange = { f -> onHeroFocus(f); if (f) alignRow(0) },
                ) { openDetail(it) }
                Box(Modifier.offset(x = 668.dp).width(484.dp).height(304.dp)) {
                    /* 右栏标题单独排：22sp 的 SectionHead 是给整行用的，放在 484 宽的窄栏里、
                       紧贴主推卡顶边，比左边主推卡的名字还显眼，喧宾夺主。
                       这里降到 15sp、和副标同一条基线，高 26，列表从 34 起 */
                    Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(str(R.string.sec_daily), 15.sp, weight = FontWeight.Bold, maxLines = 1)
                        Spacer(Modifier.width(8.dp))
                        T(str(R.string.sec_daily_sub), 11.5.sp, color = C.Fg3, maxLines = 1)
                    }
                    picks.forEachIndexed { i, p ->
                        HotRow(
                            a = p.app,
                            onFocus = { alignRow(0) },
                            /* 4 行 × 61、步长 69：末行 241..302，与主推卡底边 304 基本齐平 */
                            modifier = Modifier.offset(x = 0.dp, y = (34 + i * 69).dp)
                                .fillMaxWidth().height(61.dp),
                        ) { openDetail(p.app.id) }
                    }
                }
            }
        }

        /* 专题行：人工挑的一批应用，编辑判断 + 每款一句理由。
           放在主推之后、最近更新之前（2026-12-14 用户定：两次互换后回到这一序）——
           「编辑在替你挑」比按日期排的更新更像推荐，先给推荐再给新版本。
           卡片 **566×148 = 两张最近更新卡（273）夹一个 20 间距**（2026-12-14 用户定的口径）。
           行内容宽 1152，4 卡时每张 (1152-3×20)/4 = 273，2×273+20 = 566；两期并排
           566×2+20 = 1152 正好铺满整行，右沿与最近更新/分类行同一条线。 */
        if (topics.isNotEmpty()) {
            item(key = "topics") {
            CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                Column {
                    /* 副标只留「精选合集」（2026-12-14 用户最终定的口径）：
                       先删过一版「编辑挑的，每款一句理由」，理由是跟卡面导语重复；
                       改回短语是给这一行一个「这是什么」的定位，不再复述理由。 */
                    SectionHead(str(R.string.row_topics), str(R.string.row_topics_sub))
                    Spacer(Modifier.height(8.dp))
                    /* 聚焦环画在卡片 bounds 之外（gap 2 + 环 2 + halo 7），LazyRow 会在自己的
                       bounds 处裁掉越界内容：首张卡贴在行首时左半边环整段被切掉，只剩上下
                       两个角（用户截图现场）。左右各放出 room 再用 contentPadding 收回来，
                       卡片视觉位置不变（-room + room = 0），环有地方画；末张卡同理。 */
                    BoxWithConstraints(contentAlignment = Alignment.Center) {
                        /* 14 而不是 10：halo 最外沿在卡边外 (gap 2 + halo 7) × 放大 1.012
                           + 缩放外扩（宽 566 / 高 148 各半）≈ 横向 12.5、纵向 10.0 ——
                           横向 12 时最外 0.7px 仍会被切 */
                        val room = 14.dp
                        LazyRow(
                            /* 必须 requiredWidth：width() 会被父级 maxWidth 夹回 1128（见上），
                               行变成可滚 52dp，选中任一卡就把另一张推出视口裁掉。
                               不用 offset：行比内容宽 2×room，交给 Box 居中就正好左右各探出
                               room（offset 在这里实测会被叠加成 2×room，整行左移 14dp）。 */
                            /* 亮色主题卡片有投影，LazyRow 在自己 bounds 处会把投影切成一条硬边灰带
                               （用户截图：卡片下方一道灰条）。纵向多留 6dp，配合 TopicCard 投影减半，
                               投影在行内完整淡出 */
                            /* 12dp 是下限：投影 10dp + 聚焦环外沿约 10dp，再小灰带会回来 */
                            Modifier.requiredWidth(maxWidth + room * 2).height(172.dp),
                            contentPadding = PaddingValues(horizontal = room, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            itemsIndexed(topics, key = { _, it -> "topic:" + it.first.id }) { index, (t, apps) ->
                                val token = "topic:" + t.id
                                TopicCard(
                                    topic = t,
                                    apps = apps,
                                    index = index,
                                    modifier = Modifier.width(566.dp).height(148.dp),
                                    requester = if (lastId == token) handoff.target else null,
                                    onFocus = {
                                        onCardFocus(token, topicRow)
                                        alignRow(topicRow)
                                    },
                                ) { openTopic(t.id) }
                            }
                        }
                    }
                }
            }
        }
        }

        /* 最近更新：紧跟专题之后 —— 专题是「编辑替你挑的」，更新是「有什么新的」，
           先给推荐再给新版本；再往下才是按分类摊开的全量。
           行高回到 148（2026-12-14 用户要求「恢复最近更新的原来高度」；172 那版是为了让
           图和专题卡 148 卡面齐平）。代价照旧记着：WideCard 是「图 + 8dp + 名（16.25dp）」，
           148 行只给图 123.75，卡面比专题卡矮 24.25dp —— 这是用户要的那口气，
           别再单方面改回去；要齐平是改专题卡，不是抬这行。 */
        item(key = "recent") {
            CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
            Column {
                SectionHead(str(R.string.row_recent), str(R.string.row_recent_sub))
                /* 4 + 行内上留白 12 = 16，与分类栏标题到卡片的距离一致 */
                Spacer(Modifier.height(4.dp))
                /* 可横向滚动：放 12 款。卡宽 273 不变（4 张正好一屏），
                   左右各探出 room 给聚焦环和投影留位，做法与专题行相同 */
                BoxWithConstraints(contentAlignment = Alignment.Center) {
                    val room = 14.dp
                    /* 与影视、图片等大横幅栏同宽同高：那几栏是 4 张卡 + 行尾 128 宽的「查看全部」，
                       间距 20，所以卡宽 = (行宽 − 128 − 4×20) / 4 ≈ 236，行高 148 */
                    val cardW = (maxWidth - 128.dp - 20.dp * 4) / 4
                    val recentRowState = rememberLazyListState()
                    PrefetchRow(recentRowState, recent) { cardArt(it) }
                    LazyRow(
                        modifier = Modifier.requiredWidth(maxWidth + room * 2).height(148.dp + 24.dp),
                        state = recentRowState,
                        contentPadding = PaddingValues(horizontal = room, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        items(recent, key = { "recent:" + it.id }) { a ->
                            WideCard(
                                a = a,
                                modifier = Modifier.width(cardW).fillMaxHeight(),
                                requester = if (a.id == lastId) handoff.target else null,
                                onFocus = { onCardFocus(a.id, recentRow); alignRow(recentRow) },
                                meta = (a.version.takeIf { it.isNotBlank() }?.let { "v" + it.removePrefix("v") + " · " } ?: "") + Fmt.ago(a.date),
                            ) { openDetail(a.id) }
                        }
                    }
                }
            }
        }
        }

        itemsIndexed(shelves, key = { _, s -> "shelf:" + s.first }) { i, shelf ->
            ShelfRow(
                group = shelf.first,
                apps = shelf.second,
                total = shelf.third,
                /* 前 3 栏大横幅卡，后面改紧凑图标卡：12 栏长得一样，往下翻很单调 */
                compact = i >= 3,
                pool = pool,
                lastId = lastId,
                target = handoff.target,
                alignSelf = { alignRow(shelfBase + i) },
                onCardFocus = { id -> onCardFocus(id, shelfBase + i) },
                openDetail = openDetail,
                openRoom = openRoom,
            )
        }
      }
      }
    }

    /* Bottom viewport fade: content is hard-clipped at 660dp, so a 24dp Wall-colour gradient
       closes it and hints at more content below. Must cover the same oversized width as the
       viewport (including the 16dp ring bleed on both sides), otherwise the bleed escapes the
       fade and stays bright above the clip edge. */
    BoxWithConstraints(
        Modifier.at(0, 636).width(1152.dp).height(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.requiredWidth(maxWidth + 32.dp).height(24.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, C.Wall),
                    ),
                ),
        )
    }
}

/** 首页 LazyColumn 用：不做任何纵向挪动，纵向位置完全交给 alignRow */
@OptIn(ExperimentalFoundationApi::class)
private val NoVerticalNudge = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/** 区块标题：与专题栏一致的标题样式 - 24sp粗体主标 + 11.5sp副标，统一间距 */
@Composable
private fun SectionHead(title: String, sub: String? = null) {
    /* 行高要给足字形：24sp + tight 放进 28dp 会把汉字顶部裁掉（实测「每日发现」「专题」）。
       22sp 配 32dp，比原来的 18sp 醒目，又留出上下余量；「每日发现」内容从 38 起，仍不重叠 */
    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.Bottom) {
        T(title, 22.sp, weight = FontWeight.Bold)
        if (!sub.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            T(sub, 11.5.sp, Modifier.padding(bottom = 3.dp), color = C.Fg3, weight = FontWeight.SemiBold)
        }
    }
}

/** 一个一级分类的货架：首位「全部」卡（带总数）+ 4 个应用。
 *  分组键是 group（和分类页磁贴同一个 key），不是上游 room。
 *  「全部」放最前面而不是末位：遥控器从左往右走，先经过入口再到精选，
 *  焦点一进这一行就能看到「这一栏一共有多少款」。 */
@Composable
private fun ShelfRow(
    group: String,
    apps: List<App>,
    total: Int,
    lastId: String?,
    target: FocusRequester,
    alignSelf: () -> Unit,
    onCardFocus: (String) -> Unit,
    openDetail: (String) -> Unit,
    openRoom: (String) -> Unit,
    /** 紧凑栏：小横幅卡、一行 6 款，用于第 4 栏以后 */
    compact: Boolean = false,
    /** 首页可见池，用来数这一栏本周有几款更新（副标题） */
    pool: List<App> = emptyList(),
) {
    /* 副标题给真信息：总数 + 本周更新数。「精选 4 款」每栏都一样，等于没写 */
    val weekNew = remember(group, pool, UpdateIndex.epoch) {
        val cut = Dates.minusDays(Dates.today(), 7)
        pool.count { it.group == group && UpdateIndex.effective(it).date >= cut }
    }
    val sub = if (weekNew > 0) str(R.string.shelf_meta, Fmt.count(total), weekNew)
    else str(R.string.shelf_meta_plain, Fmt.count(total))
    /* 紧凑栏 6 款：卡宽约 159、卡面约 90 高，宽高比 ≈ 1.75，接近横幅的 16:9 */
    val shown = remember(group, apps, pool) {
        if (!compact) apps
        else Catalog.shelfPicks(pool.filter { it.group == group }, n = 6, poolSize = 24)
    }
    Column {
        SectionHead(groupName(group), sub)
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().height(if (compact) 112.dp else 148.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 20.dp),
        ) {
            /* 「查看全部」挪到行尾：遥控器进这一行先落在内容上，看完再决定要不要进分类；
               以前它排第一，焦点一进来先停在一张只有数字的卡上 */
            val slots = if (compact) 6 else 4
            shown.forEach { a ->
                if (compact) IconCard(
                    a = a,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    requester = if (a.id == lastId) target else null,
                    onFocus = { onCardFocus(a.id); alignSelf() },
                ) { openDetail(a.id) }
                else WideCard(
                    a = a,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    requester = if (a.id == lastId) target else null,
                    onFocus = { onCardFocus(a.id); alignSelf() },
                ) { openDetail(a.id) }
            }
            /* 应用不足时先占空位，保证卡宽不随数量变化 */
            repeat((slots - shown.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
            ViewAllCard(
                accent = groupAccent(group),
                total = total,
                modifier = Modifier.width(if (compact) 104.dp else 128.dp).fillMaxHeight(),
                requester = if (lastId == "all:$group") target else null,
                onFocus = { onCardFocus("all:$group"); alignSelf() },
                footer = if (compact) 22.dp else 24.dp,
            ) { openRoom(group) }
        }
    }
}

/** 紧凑栏的应用卡：缩小版横幅卡（约 159×90 卡面 + 名称），宽高比接近横幅。
 *  比大横幅卡密度高，后面 9 栏用它，整页有大卡 / 小卡两种节奏 */
@Composable
private fun IconCard(
    a: App,
    modifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    onOpen: () -> Unit,
) {
    val ctx = LocalContext.current
    val state = remember(a.id, Device.tick, Device.ready, UpdateIndex.epoch) {
        Device.installedAs(ctx, a)?.let { i -> if (UpdateIndex.needsInstall(a, i)) 2 else 1 } ?: 0
    }
    val shape = tileShape(84.dp)
    Focusable(onOpen, modifier, requester = requester, onFocus = onFocus) { f ->
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .ring(f, tileRadius(84.dp), 1.03f)
                    .listShadow(f, shape, 12.dp)
                    .clip(shape),
            ) {
                /* 取图 / 衬底 / 内容全部交给 Cover（2026-12-18 统一封面组件）：
                   这里只负责外框形状、聚焦环、投影 —— 不再各自判断「有没有横幅、衬底用什么算」 */
                Cover(a, Modifier.fillMaxSize())
                if (state != 0) InstallBadge(state == 2, Modifier.align(Alignment.TopStart).padding(6.dp))
            }
            Spacer(Modifier.height(6.dp))
            AppTitle(
                a, 12.sp,
                color = if (f) C.Fg else C.Fg2,
                weight = FontWeight.SemiBold, maxLines = 1,
            )
        }
    }
}

/** 分栏首位的「全部」卡：小字标签 + 大号总数，点进去就是这一分类的分类页。
 *  比应用卡窄一截（128 vs 236）是刻意的：它在节奏上属于「入口」而不是「内容」，
 *  宽度差一眼就能把两者分开，又仍然站在同一行里、跟着本栏主色走。
 *  不铺图，只用本栏主色的低饱和渐变打底；焦点态整张反色，与 WideCard 一致。 */
@Composable
private fun ViewAllCard(
    accent: Color,
    total: Int,
    modifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    /** 卡面下方与邻卡名称行对齐的留白 */
    footer: androidx.compose.ui.unit.Dp = 24.dp,
    onClick: () -> Unit,
) {
    val shape = tileShape(122.dp)
    /* 底在深色主题用深灰蓝、浅色主题用近白：渐变从「本栏主色」过渡到同一主色的低混比，
       卡片边缘始终有实体、不会在右下角化进背景。前景色跟着底走，两种主题都保住对比度。 */
    val base = C.TileBase
    val ink = if (C.dark) Color.White else C.Fg
    Focusable(onClick, modifier, requester = requester, onFocus = onFocus) { f ->
        Column(Modifier.fillMaxSize()) {
            /* 不画外包边：边界交给「本栏主色渐变 + 投影」。1dp 的 C.Line 在一整排卡上会连成一条发灰的框 */
            Box(
                Modifier.fillMaxWidth().weight(1f).ring(f, tileRadius(122.dp), 1.015f)
                    .listShadow(f, shape, 16.dp)
                    .clip(shape)
                    .background(
                        if (f) Brush.linearGradient(listOf(C.HiBg, C.HiBg))
                        else Brush.linearGradient(
                            listOf(
                                lerp(base, accent, if (C.dark) 0.62f else 0.34f),
                                lerp(base, accent, if (C.dark) 0.26f else 0.14f),
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    T(
                        str(R.string.shelf_all), 12.sp,
                        color = if (f) C.HiFg.copy(alpha = 0.72f) else ink.copy(alpha = 0.55f),
                        weight = FontWeight.SemiBold, maxLines = 1,
                    )
                    T(
                        Fmt.count(total), 34.sp,
                        color = if (f) C.HiFg else C.Fg,
                        weight = FontWeight.Bold, tight = true, maxLines = 1,
                    )
                }
            }
            /* 卡面不放底部标题（「全部」已经在卡里），但正文高度要和应用卡对齐：
               8dp 间距 + 12.5sp 标题行 = 24dp */
            Spacer(Modifier.height(footer))
        }
    }
}

/** 首页专题卡（2026-12-14 第三版「海报 + 图标扇」，尺寸不变 566×148 = 两张最近更新卡）。
 *
 *  第二版是「左裁一条横幅 + 右实心面板 + 底部 20dp 小图标」：封面只露出横幅的一小截，
 *  常常裁到字标中间看不出是什么；20dp 的小图标在三米外几乎是一排色点；
 *  焦点态整块反白，和最近更新、分类卡长得一样，专题没有自己的样子。
 *
 *  第三版：
 *   - **整卡一种主题色**：取首位应用横幅的平均色、按色相提纯（与背景墙同一个 [vivid]），
 *     左深右浅的渐变。每期专题自带颜色，一排专题并排时一眼能分开；文字永远压在深色上，
 *     不再赌横幅亮不亮。
 *   - **左文右图**：左边眉标 / 标题 / 两行导语；右边把专题里前 4 款应用的图标做成
 *     62dp 白底圆角方块，轻微旋转、互相叠压成一把扇子 —— 「编辑挑了什么」在远处也看得清。
 *   - **焦点态不反色**：保留主题色，加焦点环、整卡微放大，同时扇子展开、摆正。
 *     动作本身就是反馈，且和其他卡的「反白」区分开。
 *  超过 4 款时扇子右下角挂一枚「+N」。
 */
@Composable
private fun TopicCard(
    topic: Topic,
    apps: List<App>,
    index: Int,
    modifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    onOpen: () -> Unit,
) {
    val first = apps.first()
    val raw = art(first.art.banner ?: first.art.icon, 240)
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    /* Fallback hue is picked by row position, not by id hash: "new-tv" and
       "play-games" both hash to 3 mod 5, so both cards got the same orange
       whenever their banners were too grey to supply a hue. */
    val tint = remember(bmp, topic.id, index) {
        val hue = TOPIC_HUES[Math.floorMod(index, TOPIC_HUES.size)]
        vivid(bmp?.let(::meanColor) ?: Color(0xFF7C8391), hue)
    }
    /* 亮色主题：深色渐变大卡压在浅色页面上很沉。亮色改为「主色 → 更饱和的主色」的中明度渐变，
       仍保留白字可读（主色明度上限约 0.55），整行比深色版轻一档；深色主题维持原样 */
    val deep = if (C.dark) lerp(tint, Color.Black, 0.55f) else lerp(tint, Color.Black, 0.30f)
    val mid = if (C.dark) lerp(tint, Color.Black, 0.18f) else lerp(tint, Color.Black, 0.08f)
    val shape = RoundedCornerShape(tileRadius(148.dp))
    val fan = apps.take(TOPIC_FAN)
    val more = apps.size - fan.size

    Focusable(onOpen, modifier, requester = requester, onFocus = onFocus) { f ->
        val spread by animateFloatAsState(if (f) 1f else 0f, tween(220), label = "topic-fan")
        Box(
            Modifier.fillMaxSize().ring(f, tileRadius(148.dp), 1.02f)
                .cardShadow(shape, 10.dp)
                .clip(shape)
                .background(Brush.horizontalGradient(0f to deep, 0.55f to mid, 1f to tint)),
        ) {
            /* 右上一团柔光，让纯色渐变有一点「灯打在海报上」的层次，不抢文字 */
            Box(
                Modifier.align(Alignment.TopEnd).offset(80.dp, (-90).dp).size(320.dp)
                    .background(
                        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent)),
                        CircleShape,
                    ),
            )

            /* 左：文字。宽度 = 566 − 扇区 250，导语两行约中文 36 字 */
            Column(
                Modifier.fillMaxHeight().width(566.dp - FAN_W)
                    .padding(start = 24.dp, end = 10.dp, top = 18.dp, bottom = 16.dp),
            ) {
                T(
                    str(R.string.topic_sub, apps.size), 11.sp,
                    color = Color.White.copy(alpha = 0.68f),
                    weight = FontWeight.SemiBold, maxLines = 1,
                )
                Spacer(Modifier.height(6.dp))
                T(
                    topic.title(), 24.sp,
                    color = Color.White,
                    weight = FontWeight.Bold, tight = true, maxLines = 1,
                )
                Spacer(Modifier.height(5.dp))
                T(
                    topic.lead(), 12.sp,
                    color = Color.White.copy(alpha = 0.80f),
                    maxLines = 2, line = 1.35f,
                )
            }

            /* 右：横幅扇（3 张 96×54，16:9）。中心对齐扇区，间距和旋转随焦点插值：
               未聚焦 50dp 间距、轻微倾斜（叠得紧，像一叠海报）；
               聚焦 70dp 间距、几乎摆正。展开总宽 2×70 + 96 = 236，在 250 的扇区内 */
            Box(
                Modifier.align(Alignment.CenterEnd).width(FAN_W).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                val n = fan.size
                fan.forEachIndexed { i, a ->
                    val k = i - (n - 1) / 2f
                    val gap = 50f + 20f * spread
                    val rot = k * (6f * (1f - 0.8f * spread))
                    val lift = kotlin.math.abs(k) * 5f * (1f - spread)
                    FanIcon(
                        a,
                        Modifier.offset((k * gap).dp, lift.dp)
                            .graphicsLayer { rotationZ = rot },
                    )
                }
                if (more > 0) {
                    Box(
                        Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp)
                            .clip(CircleShape).background(Color.Black.copy(alpha = 0.35f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        T("+$more", 10.5.sp, color = Color.White, weight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** 扇子最多几张：横幅比方图标宽，3 张 96dp 宽在 250 的扇区里展开到 70dp 间距刚好不出界 */
private const val TOPIC_FAN = 3
private val FAN_W = 250.dp
/** Fallback hues by row position when a banner has no usable colour: blue,
 *  orange, purple, teal, rose. First two sit far apart so side-by-side cards differ;
 *  "新机必备" uses blue and "电视当游戏机" uses orange (2026-12-16 用户要求互换). */
private val TOPIC_HUES = listOf(214f, 28f, 262f, 178f, 336f)

/** 扇子里的一张：16:9 小横幅（96×54）。
 *  先用横幅铺满；没有横幅才用图标 —— 图标居中、底色取图标边缘色，看起来仍是一张横幅，
 *  与首页小横幅卡、分类磁贴同一套规则。两种都没有时显示应用名首字母。
 *  白色细描边 + 投影，压在任何主题色渐变上都分得清边界 */
@Composable
private fun FanIcon(a: App, modifier: Modifier = Modifier, width: Dp = 96.dp) {
    val banner = art(a.art.banner, 240)
    val bannerBmp = remember(banner) { if (blankArt(banner)) null else banner }
    val iconRaw = if (bannerBmp == null) art(a.art.icon, 120) else null
    val icon = remember(iconRaw) { iconRaw?.let { trimIcon(it) } }
    val src = bannerBmp ?: iconRaw
    val edges = remember(src) { src?.let { edgeColors(it) } ?: (Color(0xFFF7F8FB) to Color(0xFFE9ECF2)) }
    val shape = RoundedCornerShape(width * 0.115f)
    Box(
        modifier.size(width, width * 9f / 16f)
            .shadow(10.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.35f))
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(edges.first, edges.second)))
            .border(1.dp, Color.White.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            bannerBmp != null -> BannerArt(bannerBmp, Modifier.fillMaxSize(), filterQuality = FilterQuality.Medium)
            icon != null -> Image(
                icon, null, Modifier.fillMaxHeight(0.72f).aspectRatio(1f),
                contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium,
            )
            else -> T(a.name.take(1).uppercase(), 22.sp, color = Color(0xFF2F3B66), weight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/* ---------------- 专题页 ---------------- */
@Composable
private fun BoxScope.TopicScreen(
    topic: Topic,
    memo: TopicMemo,
    onBack: () -> Unit,
    openDetail: (String) -> Unit,
    handoff: FocusHandoff,
) {
    val ctx = LocalContext.current
    val apps = remember(topic, Prefs.filterKey) { topic.resolved() }
    SubHead(
        title = topic.title(),
        sub = str(R.string.topic_sub, apps.size),
        onBack = onBack,
    )
    if (apps.isEmpty()) {
        T(
            str(R.string.room_empty), 12.sp, Modifier.at(0, 56).width(1152.dp), color = C.Fg3,
        )
        return
    }

    /* 专题色：与首页专题卡同一个取色（首位横幅均值 → 按行位色相提纯），
       从卡片点进来，页头还是那一种颜色，不会「一进来就变成白色清单」 */
    val index = remember(topic.id) { Catalog.topics.indexOfFirst { it.id == topic.id }.coerceAtLeast(0) }
    val first = apps.first()
    val raw = art(first.art.banner ?: first.art.icon, 240)
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    val tint = remember(bmp, index) {
        vivid(bmp?.let(::meanColor) ?: Color(0xFF7C8391), TOPIC_HUES[Math.floorMod(index, TOPIC_HUES.size)])
    }

    /* 本机状态：已装几款、还差哪几款没装、有没有正在下载的 */
    val tick = Device.tick + Device.ready * 100_000
    val missing = remember(apps, tick) { apps.filter { Device.installedAs(ctx, it) == null } }
    val running = apps.count { Installer.busy(it.id) }

    TopicBanner(
        topic = topic,
        apps = apps,
        tint = tint,
        installed = apps.size - missing.size,
        missing = missing.size,
        running = running,
        onInstallAll = { missing.forEach { Installer.start(ctx, it) } },
    )

    val target = memo.last.value?.takeIf { id -> apps.any { it.id == id } } ?: apps.first().id
    /* 2 列卡片网格，卡高 92：8 款 4 行一屏（4×92 + 3×12 = 404）。
       页头 0..44、专题横幅 64..184（与返回钮之间留 20）、网格 192 起。
       对齐：外层 Box 定在 0..1152，网格 requiredWidth 多出 2×12 给聚焦环留位，
       由 Box 居中自动各探出 12。不能再叠 at(-12)：requiredWidth 超宽时本身就会居中，
       再左移一次整块就偏了 12dp（上一版左边比横幅多出、右边比横幅短，就是这个原因） */
    Box(Modifier.at(0, 192).width(1152.dp).height(464.dp), contentAlignment = Alignment.TopCenter) {
    PrefetchGrid(memo.grid, apps, ahead = 8) { cardArt(it) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = memo.grid,
        modifier = Modifier.requiredWidth(1176.dp).fillMaxHeight(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(apps, key = { _, it -> it.id }) { i, a ->
            TopicAppCard(
                a = a,
                no = i + 1,
                tint = tint,
                why = topic.whyOf(a.id) ?: Summaries.text(a),
                requester = if (a.id == target) handoff.target else null,
                onFocus = { memo.last.value = a.id },
                onOpen = { openDetail(a.id) },
            )
        }
    }
    }
}

/** 专题页顶部横幅：专题色渐变 + 导语 + 横幅扇 + 「安装全部」。
 *  这是专题页唯一的大色块，下面的卡片保持中性，颜色只在这里和卡片编号上出现。 */
@Composable
private fun BoxScope.TopicBanner(
    topic: Topic,
    apps: List<App>,
    tint: Color,
    installed: Int,
    missing: Int,
    running: Int,
    onInstallAll: () -> Unit,
) {
    val deep = if (C.dark) lerp(tint, Color.Black, 0.55f) else lerp(tint, Color.Black, 0.30f)
    val mid = if (C.dark) lerp(tint, Color.Black, 0.18f) else lerp(tint, Color.Black, 0.08f)
    val shape = RoundedCornerShape(tileRadius(120.dp))
    val fan = apps.take(TOPIC_FAN)
    Box(
        Modifier.at(0, 64).width(1152.dp).height(120.dp)
            .cardShadow(shape, 12.dp)
            .clip(shape)
            .background(Brush.horizontalGradient(0f to deep, 0.6f to mid, 1f to tint)),
    ) {
        Box(
            Modifier.align(Alignment.TopEnd).offset(80.dp, (-120).dp).size(380.dp)
                .background(
                    Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent)),
                    CircleShape,
                ),
        )
        /* 左：导语（专题的核心观点，以前是页头下一行 13sp 的灰字，几乎没人看） + 安装状态 + 按钮 */
        Column(
            Modifier.align(Alignment.CenterStart).width(700.dp)
                .padding(start = 28.dp, end = 16.dp),
        ) {
            T(
                topic.lead(), 15.sp, color = Color.White.copy(alpha = 0.92f),
                maxLines = 2, line = 1.4f, weight = FontWeight.Medium,
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                InstallAllBtn(missing = missing, running = running, onClick = onInstallAll)
                Spacer(Modifier.width(14.dp))
                T(
                    str(R.string.topic_installed, installed, apps.size), 12.sp,
                    color = Color.White.copy(alpha = 0.7f), weight = FontWeight.SemiBold, maxLines = 1,
                )
            }
        }
        /* 右：与首页专题卡同一组横幅扇，常态展开（这里不需要靠焦点触发）。
           横幅高 120，扇子用 112×63（首页卡片上是 96×54，128×72 太满）：上下各留约 28，
           间距 86，展开总宽 2×86 + 112 = 284，放在 320 宽的扇区里 */
        Box(
            Modifier.align(Alignment.CenterEnd).width(320.dp).fillMaxHeight().padding(end = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            val n = fan.size
            fan.forEachIndexed { i, a ->
                val k = i - (n - 1) / 2f
                FanIcon(
                    a,
                    Modifier.offset((k * 86f).dp, (kotlin.math.abs(k) * 4f).dp)
                        .graphicsLayer { rotationZ = k * 3f },
                    width = 112.dp,
                )
            }
        }
    }
}

/** 「安装全部」：白底胶囊压在专题色上。没有可装的（全装过了）就变成一枚不可聚焦的「已全部安装」 */
@Composable
private fun InstallAllBtn(missing: Int, running: Int, onClick: () -> Unit) {
    val enabled = missing > 0 && running == 0
    val label = when {
        running > 0 -> str(R.string.topic_installing, running)
        missing > 0 -> str(R.string.topic_install_all, missing)
        else -> str(R.string.topic_all_installed)
    }
    Focusable({ if (enabled) onClick() }, Modifier.focusProperties { canFocus = enabled }) { f ->
        Row(
            Modifier.height(38.dp).ring(f, 19.dp, 1.04f).clip(CircleShape)
                .background(
                    when {
                        f -> Color.White
                        enabled -> Color.White.copy(alpha = 0.9f)
                        else -> Color.White.copy(alpha = 0.18f)
                    },
                )
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(
                if (missing > 0 || running > 0) Icons.Down else Icons.Check, 15.dp,
                if (enabled) Color(0xFF101620) else Color.White,
            )
            Spacer(Modifier.width(8.dp))
            T(
                label, 13.sp,
                color = if (enabled) Color(0xFF101620) else Color.White,
                weight = FontWeight.Bold, maxLines = 1,
            )
        }
    }
}

/** 专题页一张卡（约 566×92）：左 128×72 横幅 + 右「编号 / 名称 / 一句理由」。
 *
 *  理由（`why`）是专题区别于普通列表的唯一东西，给它两行；缺了退回应用简介，绝不空着。
 *  编号用专题色：一期专题是一份有顺序的清单（编辑认为先装哪个），编号把这个顺序说出来，
 *  也是卡片上唯一的一点专题色。 */
@Composable
private fun TopicAppCard(
    a: App,
    no: Int,
    tint: Color,
    why: String?,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    onOpen: () -> Unit,
) {
    val ctx = LocalContext.current
    val tick = Device.tick + Device.ready * 100_000
    val installed = remember(a.id, tick) { Device.installedAs(ctx, a) }
    val job = Installer.jobs[a.id]
    val shape = tileShape(92.dp)
    val artShape = tileShape(72.dp)
    /* 编号色：亮色主题下专题色可能偏浅，压深一点保证在白卡上可读 */
    val noColor = if (C.dark) lerp(tint, Color.White, 0.35f) else lerp(tint, Color.Black, 0.25f)
    Focusable(onOpen, Modifier.fillMaxWidth().height(92.dp), requester = requester, onFocus = onFocus) { f ->
        Row(
            Modifier.fillMaxSize().ring(f, tileRadius(92.dp), 1.015f)
                .listShadow(f, shape, 10.dp)
                .clip(shape)
                .background(if (C.dark) C.Card else Color.White)
                .border(1.dp, if (C.dark || f) Color.Transparent else C.Line, shape)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(128.dp).fillMaxHeight().clip(artShape)) {
                /* 取图 / 衬底 / 内容交给 Cover；聚焦缩放只加在横幅上，用 contentModifier */
                Cover(
                    a, Modifier.fillMaxSize(), width = 480,
                    contentModifier = Modifier.graphicsLayer { scaleX = if (f) 1.04f else 1f; scaleY = scaleX },
                )
                if (installed != null) InstallBadge(
                    UpdateIndex.needsInstall(a, installed),
                    Modifier.align(Alignment.TopStart).padding(6.dp),
                )
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) { JobBar(job) }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        "%02d".format(no), 12.sp, color = noColor,
                        weight = FontWeight.Bold, maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    AppTitle(
                        a, 15.sp, Modifier.weight(1f, fill = false), color = C.Fg,
                        weight = FontWeight.SemiBold, maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    StarChip(a.stars, onImage = false)
                }
                if (!why.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    T(
                        why, 12.sp, color = C.Fg2,
                        maxLines = 2, line = 1.35f,
                    )
                }
            }
        }
    }
}

/** 星标胶囊：金色星形 + 深色圆角底 + 白色数字。
    右栏行尾与最近更新卡片右上角共用这一份 —— 之前行尾是裸数字，同一屏里
    两个「星标」一个带星形一个不带，看着像两种东西。深色底是刻意的：
    它要能压在任意封面图上（最近更新），行尾也照抄同一块，才叫同一个组件。 */
@Composable
private fun StarChip(stars: Int, modifier: Modifier = Modifier, onImage: Boolean = true) {
    Row(
        /* onImage = true：压在封面图上（最近更新卡角、主推卡），保持深色半透明底才压得住任意画面。
           onImage = false：放在页面底色上（每日发现行尾），跟随主题 —— 亮色主题下用浅琥珀底 + 深字，
           否则四个深灰胶囊排成一列，是整块区域里最抢眼的东西 */
        modifier.height(21.dp).clip(CircleShape)
            .background(
                if (onImage || C.dark) Color(0x990A0D13) else Color(0x1FF5B942),
            )
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(Icons.Star, 10.dp, if (onImage || C.dark) Color(0xFFF5B942) else Color(0xFFD48A0C))
        Spacer(Modifier.width(3.dp))
        T(
            Fmt.stars(stars), 11.sp,
            color = if (onImage || C.dark) Color.White else C.Fg2,
            weight = FontWeight.SemiBold,
        )
    }
}

/** 「每日发现」单行：横幅缩略 + 名称/副标 + 星标胶囊 */
@Composable
private fun HotRow(a: App, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onOpen: () -> Unit) {
    val raw = art(a.art.banner, 480)
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    /* 2026-12-25 用户要求与详情页头部统一：整张横幅 Fit 铺满缩略图，不做 trimIcon + 内边距。
       以前先裁到 logo 条再 Fit 进 90×50，横幅被裁成 3:1 后上下各露出约 11dp 的衬底渐变；
       而取色按 24×8 缩略图的左右两列算，logo 铺到近边缘的横幅（Luncher 90% 宽）会把左色
       拉暗，于是上下两条暗带和中间图像形成明显接缝。详情页 168×94 是 16:9 整图铺满，
       衬底根本露不出来，所以看起来「融合得更好」——这里改成同一条画法 */
    val detail = detailEdges(a)
    val edges = remember(bmp, detail) { bmp?.let(::edgeColors) ?: detail ?: (C.BlurBase to C.BlurBase) }
    Focusable(onOpen, modifier, onFocus = onFocus) { f ->
        val shape = tileShape(62.dp)
        Row(
            /* 亮色主题：RowBg 是 72% 白，放在浅灰底上几乎看不出行的边界。
               亮色改为实心白 + 浅描边 + 轻投影，与分类页白卡同一口径；深色不变 */
            Modifier.fillMaxSize().ring(f, tileRadius(62.dp), 1.01f)
                .then(if (C.dark) Modifier else Modifier.cardShadow(shape, 6.dp))
                .background(if (f) C.HiBg else if (C.dark) C.RowBg else Color.White, shape)
                .border(1.dp, if (f || C.dark) Color.Transparent else C.Line, shape)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(90.dp, 50.dp).clip(tileShape(50.dp))
                    .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
                contentAlignment = Alignment.Center,
            ) {
                if (bmp != null) {
                    Image(
                        bmp, null, Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                    )
                } else if (artLoading(a.art.banner, raw)) {
                    SkeletonTile(Modifier.fillMaxSize(), edges)
                } else NameCard(a, detail)
            }
            Spacer(Modifier.width(14.dp))
            /* 名字 15sp（原 17sp 比左侧主推卡的卖点还大一号，四行叠起来很重）；
               副标只放分类，版本号不要 —— 「5.5.4」「v0.7」长短不一，排在一起参差，
               而且「每日发现」是让人认识新应用，不是看版本。上游没分类（待分类）时只留空 */
            Column(Modifier.weight(1f)) {
                AppTitle(
                    a, 15.sp, color = if (f) C.HiFg else C.Fg,
                    weight = FontWeight.SemiBold, maxLines = 1,
                )
                val cat = roomName(a.room).takeUnless { it == str(R.string.room_unclassified) }
                if (cat != null) {
                    Spacer(Modifier.height(3.dp))
                    T(
                        cat, 11.5.sp,
                        color = if (f) C.HiFg.copy(alpha = 0.7f) else C.Fg3, maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            StarChip(a.stars, onImage = false)
        }
    }
}

/** 横幅 / 图标在矩形框里的统一铺法：宽高比达到 [cropAt] 就 Crop（撑满、裁掉溢出的两边），
    否则 Fit（完整显示，空出来的边由调用方的底色 / 边缘色衬底负责）。
    判据一律用载入后的真实宽高比，不做目录侧识别 —— 上游换成方图也不用改数据。 */
internal fun artScale(bmp: ImageBitmap, cropAt: Float = 16f / 9f): ContentScale =
    if (bmp.width >= bmp.height * cropAt) ContentScale.Crop else ContentScale.Fit

/** 全 App 共用的横幅绘制：卡片、缩略图、行内图标都走这里，别再各写一份 Image。
 *
 *  - **16:9 卡位**（默认 [cropAt] = 16/9）：比卡位宽的图撑满高度、裁左右溢出，
 *    不留上下两条底色 —— 1024×500 的商店头图（NewPipe）以前 Fit 成 236×115，
 *    上下各 9dp 空带，看着像没铺满。
 *  - **60dp 行内缩略图**传 [cropAt] = 1.3f：行高太小，宁可多裁一点也不留边
 *    （方图仍 Fit —— Crop 会把方图只剩中间一条，字标直接被切掉）。
 *  - 详情页顶部那张身份大图**刻意不用这里**，它要整张完整可见（Fit），见 DetailScreen。 */
@Composable
internal fun BannerArt(
    bmp: ImageBitmap,
    modifier: Modifier = Modifier,
    cropAt: Float = 16f / 9f,
    filterQuality: FilterQuality = FilterQuality.High,
) {
    Image(bmp, null, modifier, contentScale = artScale(bmp, cropAt), filterQuality = filterQuality)
}

/**
 * 统一的「应用封面」组件：有横幅就铺横幅（衬底取横幅自身边缘色），没有横幅整块交给 [NameCard]
 * （图标主色相渐变 + 居中图标，或纯文字首字母，三态都在 NameCard 内部处理）。
 *
 * 2026-12-18 之前这套判断在 [IconCard]、[AppIcon]、更新说明弹窗等十几处各写了一份，
 * 衬底算法和「有没有横幅」的边界条件每处都不完全一样——这正是 Hotline Navigator 那次
 * bug 的根源：某处衬底用 edgeColors、内容却走另一套判断，两者对不上就会出现
 * 「列表黑、详情有色」这类视觉错位。这个组件把「取图 → 判断有没有横幅 → 选衬底 → 选内容」
 * 收进同一个地方，调用方只负责外框的形状/尺寸/聚焦环，不再各自决定内容怎么画。
 *
 * 目前只接管「方形/横幅卡位」这一类调用点（衬底用横幅边缘色），图标主色相衬底的
 * 「横幅位」（详情页顶部大图、更新说明弹窗头部）尚未迁移到这里，先验证这一类没问题
 * 再扩大范围——范围变大时如果同时踩坑，不好判断是哪一类改动引入的。
 *
 * 三态而不是两态：有地址但图还没下载完（[artLoading]）时显示中性骨架，不直接判「没有」
 * 去提前显示 NameCard —— 不然横幅一下载完就要从「图标/文字」跳成「横幅」，
 * 慢网络下会很明显地闪一下（WideCard 原来的写法就是这样处理的，这里原样保留）。
 *
 * [source] / [cropAt] 两个参数是为了收编 [AppIcon] 加的（2026-12-18）：AppIcon 允许
 * 「没有横幅、但图标本身是宽幅图」也走横幅铺法（取图地址是 `banner ?: icon`），
 * 且用的裁剪阈值 [ICON_CROP_AT] 和默认 16:9 不一样。不默认改成同一套，而是让调用方
 * 显式传入，这样 AppIcon 的边界行为被完整保留，不会在迁移时悄悄丢掉。
 *
 * [contentModifier] 只加在「横幅铺满」这条分支上（给 BannerArt 追加修饰符，比如聚焦时的
 * graphicsLayer 缩放），不影响 NameCard / 骨架分支——兜底内容本身没有这类强调动画，
 * 混进去也不自然。
 */
@Composable
fun Cover(
    app: App,
    modifier: Modifier = Modifier,
    width: Int = 320,
    filterQuality: FilterQuality = FilterQuality.High,
    source: String? = app.art.banner,
    cropAt: Float = 16f / 9f,
    contentModifier: Modifier = Modifier,
) {
    val raw = art(source, width)
    val bannerBmp = remember(raw) { if (blankArt(raw)) null else raw }
    val detail = detailEdges(app)
    val edges = remember(bannerBmp, detail) { bannerBmp?.let(::edgeColors) ?: detail ?: (C.BlurBase to C.BlurBase) }
    Box(
        modifier.background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
        contentAlignment = Alignment.Center,
    ) {
        when {
            bannerBmp != null -> BannerArt(bannerBmp, Modifier.fillMaxSize().then(contentModifier), cropAt = cropAt, filterQuality = filterQuality)
            artLoading(source, raw) -> SkeletonTile(Modifier.fillMaxSize(), edges)
            else -> NameCard(app, detail)
        }
    }
}

/** 卡片左上角的本机状态：已安装 = 绿底小勾；可更新 = 琥珀底「更新」。
 *  压在封面图上，所以和 StarChip 一样用不透明实底，任何画面上都看得清 */
@Composable
private fun InstallBadge(update: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.height(21.dp).clip(CircleShape)
            .background(if (update) C.Green else Color(0xE61FA463))
            .padding(horizontal = if (update) 8.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (update) T(str(R.string.badge_update), 11.sp, color = C.OnGreen, weight = FontWeight.Bold, maxLines = 1)
        else Ico(Icons.Check, 12.dp, Color.White)
    }
}

/** 最近更新横幅卡：上图下文（名称在图标下方），无分类/版本。
 *  图高不写死，吃满父行剩余高度 —— 首页那行 148dp，故图 = 148 − 8 − 16.25 = 123.75，
 *  比专题卡 148 的卡面矮 24.25dp（用户 2026-12-14 选择恢复这个原高度）。
 *  单独复用这张卡时自己定行高。 */
@Composable
private fun WideCard(
    a: App,
    modifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    /** 名称下的一行小字（最近更新：「v1.2.3 · 3 天前」）；null = 不显示 */
    meta: String? = null,
    onOpen: () -> Unit,
) {
    val ctx = LocalContext.current
    /* 本机状态：已装 / 可更新。Device.tick 变（装完、卸载）时重算 */
    val state = remember(a.id, Device.tick, Device.ready, UpdateIndex.epoch) {
        Device.installedAs(ctx, a)?.let { i -> if (UpdateIndex.needsInstall(a, i)) 2 else 1 } ?: 0
    }
    Focusable(onOpen, modifier, requester = requester, onFocus = onFocus) { f ->
        Column(Modifier.fillMaxSize()) {
            /* 焦点态与专题卡同一套 ring（聚焦环 + 轻放大），圆角走 tileRadius 体系 */
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .ring(f, tileRadius(122.dp), 1.02f)
                    .listShadow(f, tileShape(122.dp), 20.dp)
                    .clip(tileShape(122.dp)),
            ) {
                Cover(a, Modifier.fillMaxSize(), width = 480)
                /* 热度胶囊：与「每日发现」行尾同一份 StarChip */
                StarChip(a.stars, Modifier.align(Alignment.TopEnd).padding(9.dp))
                if (state != 0) InstallBadge(state == 2, Modifier.align(Alignment.TopStart).padding(9.dp))
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppTitle(
                    a, 12.5.sp, Modifier.weight(1f, fill = false),
                    color = if (f) C.Fg else C.Fg2,
                    weight = FontWeight.SemiBold, maxLines = 1,
                )
                if (!meta.isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    T(meta, 11.sp, color = C.Fg3, maxLines = 1)
                }
            }
        }
    }
}

/* ---------------- 主推位：轮播壳 + 交叉淡换内容 ----------------
   焦点节点只挂在壳上，Crossfade 只换内容：过渡的那半秒里两张内容同时存在，
   如果各自带 Focusable，会共用同一个 FocusRequester 互相抢焦点。 */
private const val HERO_INTERVAL_MS = 7_000L
private const val HERO_FADE_MS = 550
private const val HERO_WIDTH = 960

@Composable
private fun HeroCarousel(
    hero: List<App>,
    idx: Int,
    modifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    onFocusChange: (Boolean) -> Unit = {},
    onOpen: (String) -> Unit,
) {
    if (hero.isEmpty()) return
    val active = Math.floorMod(idx, hero.size)

    Focusable(
        onClick = { onOpen(hero[Math.floorMod(idx, hero.size)].id) },
        modifier = modifier,
        requester = requester,
        onFocusChanged = onFocusChange,
    ) { f ->
        /* 主推卡 648×344，短边 344 走同一套 tileRadius（25% → 86，钳到上限 28），
           和下面 148/122 高的卡片落在同一个 28dp 上，整屏圆角只有一种语言。

           层级是防止「圆角亮边」的关键：裁切和压暗挂在同一层 card 上 ——
           `clip(shape)` 与 `drawWithContent` 里那道压暗矩形共用一个 canvas，
           矩形四周还各多铺 3px，圆角抗锯齿带里也一定有压暗，边缘不可能透出更亮的画面。
           文字、指示点画在 card 之上（也就是压暗之上），所以压暗可以把卡底压到近黑而不伤文字。
           之前压暗是 card 的兄弟节点、边界差 1px，那道亮弧就是从这条缝里漏出来的 */
        val r = tileRadius(344.dp)
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    /* 细环 + 小光晕：默认 2px 环 + 7px 光晕在 648 宽的大卡上像一圈相框，
                       亮色主题下尤其抢眼。改成 1.5px 环、3px 光晕，和专题卡同一种轻量焦点 */
                    .ring(f, r, 1.012f, ringWidth = 1.5.dp, halo = 3.dp)
                    .cardShadow(tileShape(344.dp), 16.dp)
                    .clip(tileShape(344.dp))
                    .background(C.BlurBase)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color(0x1A05070B), 0.26f to Color.Transparent,
                                0.52f to Color.Transparent, 0.80f to Color(0x8805070B),
                                1f to Color(0xDD05070B),
                            ),
                            topLeft = androidx.compose.ui.geometry.Offset(-3f, -3f),
                            size = androidx.compose.ui.geometry.Size(size.width + 6f, size.height + 6f),
                        )
                        /* 左下再叠一道横向压暗：标题/卖点都在左侧，亮横幅（白底 logo）时文字也稳得住；
                           右侧 45% 完全透明，不压画面主体 */
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color(0x7305070B), 0.55f to Color.Transparent,
                            ),
                            topLeft = androidx.compose.ui.geometry.Offset(-3f, -3f),
                            size = androidx.compose.ui.geometry.Size(size.width + 6f, size.height + 6f),
                        )
                        /* 卡底最后 1–2px 兜一层近乎不透明的底色：卡底本来就压到近黑，
                           这一层肉眼看不出，但能保证圆角抗锯齿带里不会残留 1 行满亮的画面
                           （实测最后一行会等于 banner 原色，就是用户看到的「亮边」） */
                        drawRect(
                            color = Color(0xF205070B),
                            topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - 2f),
                            size = androidx.compose.ui.geometry.Size(size.width, 2f),
                        )
                        /* 底段再沿圆角收一圈 1px 的同色边：圆角的抗锯齿带里，
                           画面的覆盖率会比压暗略高，最底下几像素会浮出一道浅弧。
                           这条只有底部 12% 才上色的内描边把它压平，上半段完全透明，
                           所以不会变成「一圈深色描边」 */
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.88f to Color.Transparent,
                                1f to Color(0x5905070B),
                            ),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r.toPx()),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f),
                        )
                    },
            ) {
                Crossfade(targetState = active, animationSpec = tween(HERO_FADE_MS), label = "hero") { i ->
                    hero.getOrNull(i)?.let { HeroArt(it) }
                }
            }
            /* 指示器独立放在卡片右上角（与左上 HeroMeta 对称），文字区只留名字 + 卖点 */
            hero.getOrNull(active)?.let { HeroText(it, f) }
            hero.getOrNull(active)?.let { HeroMeta(it) }
            if (hero.size > 1) HeroDotsBadge(hero.size, active)
        }
    }
}

/** 画面层：糊底铺满 + 整图 contain + 四边羽化。压暗统一在 card 层画，这里不碰 */
@Composable
private fun HeroArt(a: App) {
    val bmp = art(a.art.banner, HERO_WIDTH)
    /* 补底：同一张横幅的 32px 缩略图。整图必须 contain（不裁切），宽高比一不一致就会留白边，
       白边和图片之间是一条硬缝。用这张 32px 图 Crop 铺满当底，缝两侧都是同一张画的内容；
       32px 放大到 648 天然是糊的，不用 blur（blur 在 Android 9 真机上是空实现） */
    val bleed = art(a.art.banner, 32)
    val detail = detailEdges(a)
    val edges = remember(bmp, detail) { bmp?.let(::edgeColors) ?: detail ?: (C.BlurBase to C.BlurBase) }

    /* clipToBounds：ContentScale.Crop 的 Image 会画出自己的 bounds，不裁会盖到压暗层上 */
    Box(Modifier.fillMaxSize().clipToBounds()) {
        if (bleed != null) {
            Image(
                bleed, null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop, filterQuality = FilterQuality.High,
            )
            /* 糊底上再压一层同色渐变，保留原来「左主色 → 右主色」的色氛，不让糊图抢主体 */
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(
                        listOf(edges.first.copy(alpha = 0.58f), edges.second.copy(alpha = 0.58f)),
                    ),
                ),
            )
        } else {
            /* 横幅完全没有时的兜底：满亮渐变。只在没图时出现，所以不会在卡边漏出亮弧 */
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(listOf(edges.first, edges.second)),
                ),
            )
        }
        if (bmp != null) {
            /* 按位图比例算出 Fit 之后图片**真正的矩形**（等价 contain），羽化贴在图片自己的四边上。
               贴在内框上不行：图片的边会落在羽化斜坡 76% 处，还留一条浅缝；
               只羽化有留白那条轴也不行：图片另一条轴贴着 12dp 内距，那里是「清晰图 → 糊底」的硬边。
               所以纵横各做一次 DstIn，alpha 相乘 —— 图片四条边都归零，任何一条边都不会成线 */
            BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp)) {
                val cw = maxWidth.value
                val ch = maxHeight.value
                val ir = bmp.width.toFloat() / bmp.height.toFloat()
                val cr = cw / ch
                val iw = if (ir > cr) cw else ch * ir
                val ih = if (ir > cr) cw / ir else ch
                Box(
                    Modifier.align(Alignment.Center).size(iw.dp, ih.dp)
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            val f = 0.08f
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to Color.Transparent, f to Color.Black,
                                    1f - f to Color.Black, 1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Transparent, (f * 0.8f) to Color.Black,
                                    1f - f * 0.8f to Color.Black, 1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    Image(
                        bmp, null, Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High,
                    )
                }
            }
        } else if (!artLoading(a.art.banner, bmp)) NameCard(a, detail)
        /* 加载中：上面 bleed/edges 的取色底已经铺好，不再盖一张彩色兜底卡 */
    }
}

/** 名称 + 中文卖点：画在 card 之上，不受压暗影响。
 *  轮播指示器不再塞在文字列里：2026-12-25 起放卡片右上角（见 [HeroDotsBadge]），
 *  文字区只剩名字 + 卖点两行。 */
@Composable
private fun BoxScope.HeroText(a: App, focused: Boolean = false) {
    Column(
        Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .padding(start = 26.dp, end = 40.dp, bottom = 26.dp),
    ) {
        /* 横幅多数自带字标（Lemuroid / Aerial），下面再写一遍 36sp 的名字是重复。
           名字降到 26sp 作为确认信息，把视觉重心还给横幅本身 */
        AppTitle(a, 26.sp, weight = FontWeight.Bold, color = Color.White, tight = true, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        T(heroNote(a), 14.sp, color = Color.White.copy(alpha = if (focused) 0.9f else 0.74f), maxLines = 2)
    }
}

/** 主推卡左上角：分类 + 热度两枚玻璃胶囊。
 *  以前压在标题正上方，和名字、卖点叠成三层文字挤在左下角；
 *  挪到左上角后左下只剩「名字 + 一句卖点」，左上原本空着的暗区也用上了 */
@Composable
private fun BoxScope.HeroMeta(a: App) {
    Row(
        Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.height(21.dp).clip(CircleShape).background(Color(0x990A0D13))
                .padding(horizontal = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            T(roomName(a.room), 11.sp, color = Color.White.copy(alpha = 0.9f), weight = FontWeight.SemiBold, maxLines = 1)
        }
        Spacer(Modifier.width(6.dp))
        StarChip(a.stars)
    }
}

/** 轮播指示器（右上角胶囊版，2026-12-25 按用户设计稿）：
 *  深色半透明圆角胶囊里一排点，当前项拉成白色长条，其余是白色半透明小圆点。
 *  位置与左上角 [HeroMeta] 对称（end 22dp / top 20dp）；整体比内嵌细线更醒目但仍是浮层，
 *  不挤占标题/卖点的排版空间，也不随 banner 亮度漂移。 */
@Composable
private fun BoxScope.HeroDotsBadge(count: Int, active: Int) {
    Box(
        Modifier.align(Alignment.TopEnd).padding(end = 22.dp, top = 20.dp)
            .height(20.dp).clip(CircleShape)
            .background(Color(0x66070A11))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(count) { i ->
                val on = i == active
                val w by animateDpAsState(if (on) 18.dp else 5.dp, tween(280), label = "dot")
                Box(
                    Modifier.width(w).height(5.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = if (on) 1f else 0.42f)),
                )
            }
        }
    }
}


/** 主推卡卖点：先取人工写的短句（只覆盖少数几款，见 values/hero_note_*）；
 *  没有人工稿的，用简介快照里当前语言的那一句（网站 D1 导出的，中文 ≤ 30 字，正好放进这两行）；
 *  连简介也没有才退回「分类名 · 开源免费应用」—— 整个商店都是开源免费应用，这句其实没有信息量，
 *  以前却是 3,500 多款应用的唯一卖点。 */
private fun heroNote(a: App): String = when (a.id) {
    "localsend-localsend" -> str(R.string.hero_note_localsend)
    "2dust-v2rayng" -> str(R.string.hero_note_v2rayng)
    "teamnewpipe-newpipe" -> str(R.string.hero_note_newpipe)
    "yuliskov-smarttube" -> str(R.string.hero_note_smarttube)
    "imranr98-obtainium" -> str(R.string.hero_note_obtainium)
    "yairm210-unciv" -> str(R.string.hero_note_unciv)
    "chen08209-flclash" -> str(R.string.hero_note_flclash)
    "shadowsocks-shadowsocks-android" -> str(R.string.hero_note_shadowsocks)
    "hiddify-hiddify-app" -> str(R.string.hero_note_hiddify)
    "lizongying-my-tv" -> str(R.string.hero_note_mytv)
    else -> Summaries.text(a) ?: roomName(a.room) + " · " + str(R.string.hero_note_free)
}

@Composable
private fun RowScope.FootDot() {
    Spacer(Modifier.width(8.dp))
    Box(Modifier.size(2.dp).background(Color.White.copy(alpha = 0.38f), CircleShape))
    Spacer(Modifier.width(8.dp))
}

/* ---------------- 分类页/搜索结果用的横排卡（带安装态） ---------------- */
@Composable
private fun PosterCard(
    a: App,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onFocus: (() -> Unit)? = null,
    requester: FocusRequester? = null,
) {
    val ctx = LocalContext.current
    val tick = Device.tick + Device.ready * 100_000
    val raw = art(a.art.banner, 480)
    /* 纯色占位横幅等于没有横幅 */
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    val detail = detailEdges(a)
    val job = Installer.jobs[a.id]
    val installed = remember(a.id, tick) { Device.installedAs(ctx, a) }
    val apk = remember(a.id) { pickApk(a) }

    Focusable(onClick = onOpen, modifier = modifier, requester = requester, onFocus = { onFocus?.invoke() }) { f ->
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).ring(f, tileRadius(80.dp), 1.03f)
                    .listShadow(f, tileShape(80.dp), 12.dp)
                    .clip(tileShape(80.dp)).background(C.Card),
            ) {
                if (bmp != null) {
                    /* 铺法走公共组件（见 BannerArt）：比 16:9 宽的横幅撑满高度、裁左右，
                       不留上下底色；方图 / 主体居中的窄横幅仍 Fit 完整显示 ——
                       Crop 会把「纯粹直播」那种方图放大到只剩图标一块。
                       16:9 的正经横幅两种铺法等价，不受影响。 */
                    BannerArt(
                        bmp,
                        Modifier.fillMaxSize().graphicsLayer { scaleX = if (f) 1.03f else 1f; scaleY = scaleX },
                    )
                } else if (artLoading(a.art.banner, raw)) {
                    SkeletonTile(Modifier.fillMaxSize(), detail)
                } else NameCard(a, detail)
                JobBar(job)
                /* 已安装 / 可更新：原来只是左上角一个 6dp 的绿点，10-foot 下基本看不见，也分不出
                   「装了」和「有更新」。换成和「我的应用」同一套字样的胶囊，压在图上也读得清 */
                /* 已安装 / 可更新：与首页卡片同一枚角标（绿底小勾 / 琥珀「更新」） */
                if (installed != null) InstallBadge(
                    UpdateIndex.needsInstall(a, installed),
                    Modifier.align(Alignment.TopStart).padding(6.dp),
                )
                /* 热度：与首页卡片同一枚 StarChip，排序选「热门」时这是排序依据，得看得见 */
                StarChip(a.stars, Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
            /* 名称常显（同首页 WideCard：12.5sp / SemiBold，未聚焦 C.Fg2，聚焦 C.Fg）；
               「· 分类 · 体积」只在聚焦时补出来，静息态保持和首页一样的简洁 */
            /* 卡宽 218，名称 + 聚焦时的「· 分类 · 体积」放一行会被截断：名称一行，
               聚焦时附加信息另起一行淡入，静息态卡片仍只有名字 */
            AppTitle(
                a, 12.sp, Modifier.padding(top = 6.dp, start = 1.dp, end = 1.dp),
                color = if (f) C.Fg else C.Fg2,
                weight = FontWeight.SemiBold, maxLines = 1,
            )
            Box(Modifier.height(15.dp).padding(start = 1.dp).graphicsLayer { alpha = if (f) 1f else 0f }) {
                T(
                    roomName(a.room) + " · " + Fmt.mb(apk.size), 11.sp,
                    color = C.Fg3, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun JobBar(job: Job?) {
    /* Held 不是进行中的任务，画成 8% 的细线会让人以为卡住了 */
    if (job == null || job is Job.Held) return
    if (job == Job.Installing) {
        /* 安装阶段没有百分比（PackageInstaller 不回传），原来画一条固定 90% 的静止细线，
           看起来和卡死一样。改成一段光条从左往右跑：只在这一个卡片上跑动画，
           不是每张卡都跑，代价可以接受。 */
        val t = rememberInfiniteTransition(label = "install-bar")
        val x by t.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart),
            label = "install-bar-x",
        )
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(3.dp)
                .background(Color(0x29FFFFFF)).clipToBounds(),
        ) {
            Box(
                Modifier.offset(x = maxWidth * (x * 1.4f - 0.4f))
                    .width(maxWidth * 0.4f).fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.92f)),
            )
        }
        return
    }
    val frac = (job as? Job.Downloading)?.fraction ?: 0.08f
    Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0x29FFFFFF))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(Color.White))
    }
}

/* ---------------- 分类 ---------------- */
@Composable
private fun BoxScope.CatsScreen(openRoom: (String) -> Unit, handoff: FocusHandoff) {
    /* 2026-12-18 修复：这里以前自己拿 firstTile 单独起一个 LaunchedEffect(Unit) 抢焦点，
       完全绕开了 handoff 机制——handoff 参数传进来却没用上。后果是不管 handoff.pending
       是不是 true，只要 CatsScreen 被组合出来就无条件聚焦第一格，导致「导航栏切到分类
       后焦点应该留在导航栏」这条需求在这个页面上完全失效（其它页面都遵守 handoff 统一调度，
       只有这里自成一套）。改成跟其它页面一样，把第一格的 requester 换成 handoff.target，
       交给外层那个唯一的 LaunchedEffect(handoff.pending, ...) 统一决定要不要聚焦过来。 */

    /* 顺序写死在 GROUP_KEYS 里（+「其它」压最后）：不按应用数排序，
       否则数据一变磁贴位置就跳，用户刚记住的位置全废。
       「其它」以前是一张 1152×92 的通栏矮卡，像一条横幅广告，和上面 12 格不是一种东西。
       现在 13 格同尺寸的 5 列网格（5 + 5 + 3），末行左对齐、右侧留白，
       卡宽 (1152 − 4×16) / 5 = 217.6、高 148，三行 3×148 + 2×16 = 476，从 124 起铺到 600 */
    val keys = remember(Prefs.filterKey) {
        GROUP_KEYS + if (appsOfGroup(GROUP_OTHER).isNotEmpty()) listOf(GROUP_OTHER) else emptyList()
    }
    /* 本周更新数：按更新索引的 effective 日期算，和首页分类栏副标同一口径 */
    val week = remember(Prefs.filterKey, UpdateIndex.epoch) {
        val cut = Dates.minusDays(Dates.today(), 7)
        Catalog.visible.filter { UpdateIndex.effective(it).date >= cut }.groupingBy { it.group }.eachCount()
    }
    val gap = 16.dp
    Column(Modifier.at(0, 124).width(1152.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
        keys.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { key ->
                    RoomTile(
                        key = key,
                        openRoom = openRoom,
                        weekNew = week[key] ?: 0,
                        modifier = Modifier.weight(1f).height(148.dp),
                        requester = if (key == keys.first()) handoff.target else null,
                    )
                }
                repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }

    /* 页头右侧不再挂「OK 进入分类」：电视用户都知道按确定进入，这句只占位置。
       副标给真信息：总数 + 本周更新数 */
    val weekAll = week.values.sum()
    PageHead(
        title = str(R.string.tab_categories),
        sub = if (weekAll > 0) str(R.string.cats_meta, Fmt.count(Catalog.visible.size), weekAll)
        else str(R.string.cats_sub, Fmt.count(Catalog.visible.size)),
    )
}

/** 12 个一级分类的主色：磁贴底图过暗时拿它兜底，否则整格发黑看不出是分类 */
private fun groupAccent(k: String) = when (k) {
    "video" -> Color(0xFF8C4A6B)
    "photos" -> Color(0xFF3F6B8C)
    "music" -> Color(0xFF6A4A8C)
    "games" -> Color(0xFF5B4A9C)
    "reading" -> Color(0xFF7A5B3F)
    "social" -> Color(0xFF3F7A6B)
    "browser" -> Color(0xFF4A6B8C)
    "home" -> Color(0xFF2F6B7A)
    "desktop" -> Color(0xFF4A5A7A)
    "stores" -> Color(0xFF5A7A4A)
    "ai" -> Color(0xFF7A4A5B)
    "system" -> Color(0xFF5A5A5A)
    "other" -> Color(0xFF6E727C)
    else -> Color(0xFF7C8391)
}

/** 分类卡双色：主色 + 相邻色相，饱和适中、亮度统一（≈ 同一明度带），
 *  12 格按 GROUP_KEYS 顺序在色相环上错开，相邻两格不撞色 */
private fun groupPalette(k: String): Pair<Color, Color> = when (k) {
    "video" -> Color(0xFFE5486B) to Color(0xFFFF8A5C)    // 玫红 → 珊瑚
    "photos" -> Color(0xFF2F9BEA) to Color(0xFF5CE1E6)   // 天蓝 → 青
    "music" -> Color(0xFF9B5CF6) to Color(0xFFF062C0)    // 紫 → 品红
    "games" -> Color(0xFF5B5CF0) to Color(0xFF3FB6FF)    // 靛 → 蓝
    "reading" -> Color(0xFFE08A2E) to Color(0xFFF5C451)  // 琥珀 → 金
    "social" -> Color(0xFF1FB58F) to Color(0xFF7BE0A0)   // 翠绿 → 薄荷
    "browser" -> Color(0xFF3D7BF0) to Color(0xFF38BDF8)  // 钴蓝 → 晴空蓝（避开正上方「音乐」的紫）
    "home" -> Color(0xFF14A3B8) to Color(0xFF4FD1C5)     // 孔雀蓝 → 蓝绿
    "desktop" -> Color(0xFF5468D9) to Color(0xFF7FA8F5)  // 群青 → 雾蓝
    "stores" -> Color(0xFFF2664A) to Color(0xFFFFB04A)   // 橘红 → 杏黄（避开正上方「社交」的绿）
    "ai" -> Color(0xFFD2459A) to Color(0xFF8C5CF6)       // 洋红 → 紫
    "system" -> Color(0xFF64748B) to Color(0xFF94A3B8)   // 石板灰
    "other" -> Color(0xFF6B7280) to Color(0xFF9CA3AF)    // 中性灰
    else -> groupAccent(k) to groupAccent(k)
}

/**
 * 一级分类磁贴（13 格同尺寸，约 218×148）。
 *  - 左上：分类色图标；右上：本周有更新时一枚「本周 +N」小标。
 *  - 左下：大号分类名 + 一个数字（款数）。以前是「目录 1136 款 · 精选 434」两个数，
 *    用户分不清该看哪个，「精选」也说不清是什么。
 *  - 中间：聚焦时淡入前 3 个二级分类（「点播 · 直播 · 本地播放」），进去之前就知道里面有什么。
 *  - 右下：3 张叠放的小横幅（先用横幅，没有才用图标并按横幅样式画），聚焦时散开。
 */
@Composable
private fun RoomTile(
    key: String,
    openRoom: (String) -> Unit,
    modifier: Modifier,
    weekNew: Int = 0,
    requester: FocusRequester? = null,
) {
    val apps = remember(key, Prefs.filterKey) { appsOfGroup(key) }
    val fan = remember(apps) {
        (apps.filter { it.art.banner != null } + apps.filter { it.art.banner == null && it.art.icon != null })
            .take(3)
    }
    val subs = remember(apps) {
        apps.groupBy { it.sub }.entries
            .filter { it.key != "Unclassified" && roomName(it.key) != str(R.string.room_unclassified) }
            .sortedByDescending { it.value.size }
            .take(3).map { roomName(it.key) }
    }
    val shape = tileShape(148.dp)
    val radius = tileRadius(148.dp)

    Focusable({ openRoom(key) }, modifier, requester) { f ->
        val spread by animateFloatAsState(if (f) 1f else 0f, tween(220), label = "room-fan")
        val lit by animateFloatAsState(if (f) 1f else 0f, tween(180), label = "room-lit")
        /* 亮色主题：实心白卡 + 浅描边 + 阴影；深色主题：无彩玻璃 */
        val light = !C.dark
        Box(
            Modifier.fillMaxSize().ring(f, radius, 1.02f)
                .cardShadow(shape, 16.dp)
                .clip(shape)
                .background(
                    if (light) Brush.verticalGradient(
                        0f to Color.White,
                        1f to lerp(Color(0xFFF3F5F9), Color.White, lit),
                    ) else Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.085f + 0.06f * lit),
                        1f to Color.White.copy(alpha = 0.045f + 0.04f * lit),
                    ),
                )
                .border(
                    1.dp,
                    if (light) Color(0xFF101620).copy(alpha = 0.06f + 0.04f * lit)
                    else Color.White.copy(alpha = 0.07f + 0.05f * lit),
                    shape,
                ),
        ) {
            if (!light) Box(
                Modifier.fillMaxWidth().fillMaxHeight(0.5f)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.05f + 0.03f * lit), Color.Transparent),
                        ),
                    ),
            )
            RoomFan(
                fan, spread,
                Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 14.dp),
            )
            Column(
                Modifier.fillMaxSize().padding(start = 14.dp, end = 12.dp, top = 13.dp, bottom = 13.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    GroupChip(key)
                    Spacer(Modifier.weight(1f))
                    if (weekNew > 0) WeekChip(weekNew)
                }
                /* 聚焦时淡入二级分类：静息态卡面保持干净，只有选中的那张多给一层信息 */
                Box(Modifier.fillMaxWidth().weight(1f).graphicsLayer { alpha = lit }, contentAlignment = Alignment.CenterStart) {
                    if (subs.isNotEmpty()) T(
                        subs.joinToString(" · "), 11.sp,
                        color = C.Fg2, maxLines = 1,
                    )
                }
                GroupTitle(key, apps.size)
            }
        }
    }
}

/** 磁贴右上：本周有更新的款数。小面积琥珀色，和卡片上的「更新」角标同一种颜色语义 */
@Composable
private fun WeekChip(n: Int) {
    Box(
        Modifier.height(20.dp).clip(CircleShape)
            .background(C.Green.copy(alpha = if (C.dark) 0.20f else 0.16f))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        T(
            str(R.string.tile_week, n), 10.5.sp,
            color = C.GreenText,
            weight = FontWeight.SemiBold, maxLines = 1,
        )
    }
}

/** 分类磁贴右下的小横幅扇：最多 3 张 48×27（16:9），常态叠在一起，聚焦时向左散开。
 *  先用横幅；没有横幅的用图标，图标居中、底色取图标边缘色，看起来仍是一张横幅。
 *  倒序绘制，第 0 张（头号应用）最后画、压在最上层、位于最右 */
@Composable
private fun RoomFan(apps: List<App>, spread: Float, modifier: Modifier = Modifier) {
    if (apps.isEmpty()) return
    val w = 48.dp
    val h = 27.dp
    val step = 16.dp + 18.dp * spread
    Box(modifier.width(w + step * (apps.size - 1)).height(h + 6.dp)) {
        apps.indices.reversed().forEach { i ->
            val a = apps[i]
            val banner = art(a.art.banner, 160)
            val bannerBmp = remember(banner) { if (blankArt(banner)) null else banner }
            val icon = if (bannerBmp == null) art(a.art.icon, 96) else null
            val src = bannerBmp ?: icon
            val edges = remember(src) { src?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }
            val sh = RoundedCornerShape(7.dp)
            Box(
                Modifier.align(Alignment.BottomEnd).offset(x = -(step * i), y = -(3.dp * i * (1f - spread)))
                    .graphicsLayer { rotationZ = (i * 5f) * (1f - spread) }
                    .size(w, h)
                    .shadow(if (C.dark) 0.dp else 3.dp, sh, clip = false)
                    .clip(sh)
                    .background(Brush.horizontalGradient(listOf(edges.first, edges.second)))
                    .border(1.dp, if (C.dark) Color(0x33FFFFFF) else Color(0x1F101620), sh),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    bannerBmp != null -> BannerArt(bannerBmp, Modifier.fillMaxSize(), filterQuality = FilterQuality.Medium)
                    icon != null -> FitIcon(icon, 20.dp)
                }
            }
        }
    }
}

/** 磁贴左上角的图标胶囊：半透明玻璃底 + 1dp 描边，12 格与「其它」共用 */
@Composable
private fun GroupChip(key: String) {
    /* 卡面保持无彩玻璃，颜色只落在这枚 32dp 的小图标上：
       分类双色做斜向渐变的实心底 + 白色图标，像一枚 App 图标，小面积高饱和不刺眼 */
    val (ca, cb) = groupPalette(key)
    Box(
        Modifier.size(32.dp).clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(ca, cb)))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) { Ico(groupIcon(key), 17.dp, Color.White) }
}

/** 磁贴左下角：大号分类名 + 一个数字（款数）。数字压低、名字压重，一眼先读到「是什么」 */
@Composable
private fun GroupTitle(key: String, count: Int) {
    Column {
        T(groupName(key), 19.sp, color = C.Fg, weight = FontWeight.Bold, tight = true, maxLines = 1)
        Spacer(Modifier.height(3.dp))
        T(str(R.string.tile_total, Fmt.count(count)), 11.sp, color = C.Fg3, weight = FontWeight.SemiBold, maxLines = 1)
    }
}

/* ---------------- 分类（一级分类的详情页） ---------------- */
@Composable
private fun BoxScope.RoomScreen(
    room: String,
    memo: RoomMemo,
    last: String?,
    onFocusApp: (String) -> Unit,
    onBack: () -> Unit,
    openDetail: (String) -> Unit,
    handoff: FocusHandoff,
) {
    val ctx = LocalContext.current
    val tick = Device.tick + Device.ready * 100_000
    val apps = remember(room, Prefs.filterKey) { appsOfGroup(room) }

    /* 二级分类（数据层的 `sub`，默认等于上游 room）：影视 = 点播内容 / 直播 / 本地播放器 /
       媒体库客户端 / 待分类……只有一个 sub 的组没有细分价值，不挂 chips。
       数量按可见集合算，和网格、页头副标是同一个口径。 */
    val subs = remember(apps) {
        /* 「待分类」不是一种类型，只是没整理到：不管多少款都排最后，别夹在正经分类中间 */
        apps.groupBy { it.sub }
            .map { (sub, list) -> sub to list.size }
            .sortedWith(compareBy({ it.first == "Unclassified" }, { -it.second }))
    }
    /* 选中项跟着分类走：换一个分类进来回到「全部」，不要延续上一个分类的子分类 key。
       状态存在 [RoomMemo] 里（不是 remember），这样点进详情再返回，货架还停在原处 —— 
       否则货架一回到「全部」，列表内容变了，滚动位置也对不上。 */
    var pick by memo.pick
    val active = pick?.takeIf { p -> subs.any { it.first == p } }
    /* 货架里能看到的那批：先按 sub 收窄，标签在它之上再收一层 */
    val scope = if (active == null) apps else apps.filter { it.sub == active }

    /* 标签（catalog.json 的 `tags`）回答「它里面有什么」，与 sub（应用类型）正交 ——
       Streaming 的 410 条里同时住着 YouTube 前端、B 站客户端和短剧聚合，光凭货架分不出来。
       清单按当前货架算：切到「直播」时，只在点播里出现的 youtube 不该继续留在面板里。
       小分类（可见数 < 100）里筛出 3 款已是不小的子集，阈值统一放宽到 2；
       大分类维持 3，免得长尾标签把弹层撑满。与网站 room.tsx 同一套口径。 */
    val tagMin = if (scope.size >= 100) 3 else 2
    val tagCounts = remember(scope, tagMin) {
        val m = HashMap<String, Int>()
        scope.forEach { a -> a.tags.forEach { t -> m[t] = (m[t] ?: 0) + 1 } }
        m.entries.filter { it.value >= tagMin }
            .sortedWith(compareBy({ tagRank(it.key) }, { -it.value }, { it.key }))
            .map { it.key to it.value }
    }
    var pickTag by memo.pickTag
    var tagSheet by remember(room) { mutableStateOf(false) }
    val tag = pickTag?.takeIf { t -> tagCounts.any { it.first == t } }
    val tagged = if (tag == null) scope else scope.filter { tag in it.tags }
    /* 排序 + 隐藏已安装：所有分类共用一份偏好，记住上次的选择（Prefs.roomSort / hideInstalled）。
       排在标签之后：先决定「看哪一批」，再决定「怎么排」 */
    val sort = Prefs.roomSort
    val hide = Prefs.hideInstalled
    val shown = remember(tagged, sort, hide, tick, UpdateIndex.epoch) {
        val base = if (hide) tagged.filter { Device.installedAs(ctx, it) == null } else tagged
        when (sort) {
            Prefs.SORT_RECENT -> base.sortedByDescending { UpdateIndex.effective(it).date }
            Prefs.SORT_NAME -> base.sortedBy { it.name.lowercase() }
            else -> base.sortedByDescending { it.stars }
        }
    }
    /* 当前聚焦的是第几款：页头右侧显示「37 / 476」，几百款里翻到哪了一眼可知 */
    var posIdx by remember(room) { mutableIntStateOf(0) }

    /* 筛选状态下按返回先清筛选、停在原地；再按一次才退出分类（根部的 BackHandler 接第二下）。
       标签是更里面的一层，先清它再清货架。 */
    BackHandler(enabled = active != null || tag != null) {
        when {
            tag != null -> pickTag = null
            else -> pick = null
        }
    }

    val target = last?.takeIf { l -> shown.any { it.id == l } } ?: shown.firstOrNull()?.id
    @Suppress("UNUSED_VARIABLE") val watch = tick


    /* 筛选一变就把网格滚回顶部、位置计数清零；从详情返回时组合没变，原地不动 */
    val fKey = "$active|$tag|$sort|$hide"
    LaunchedEffect(fKey) {
        if (memo.filterKey != null && memo.filterKey != fKey) {
            posIdx = 0
            runCatching { memo.grid.scrollToItem(0) }
        }
        memo.filterKey = fKey
    }

    /* 类型和标签分开放（2026-12-17 第二版）：上一版两组竖排在同一条左栏里，
       「类型」停留即切换、「标签」要按 OK，同一列里两种操作方式，上下走着走着就把类型切掉了；
       两组挤在一起，标签也只放得下 6 个，还要往下翻。现在按层级拆开：
       - 类型 = 一级切换，数量少（≤ 6）、常换 → 网格上方一排横向标签页，按 OK 切换；
       - 标签 = 二级筛选，数量多（可达 28 个）→ 左栏独占整列，能放下更多，按 OK 选中 / 再按取消。
       遥控器：网格按上 = 换类型，按左 = 选标签，两个方向各管一件事。 */
    /* 类型按 OK 才切换（2026-12-17 用户要求）：停留即切换会在左右移动时一路刷新网格 */
    val hasTabs = subs.size > 1
    val hasRail = tagCounts.isNotEmpty()
    val gridTop = if (hasTabs) 104 else 56
    val gx = if (hasRail) RAIL_W + 24 else 0
    val gw = 1152 - gx
    if (hasTabs) TypeTabs(
        x = gx,
        subs = subs,
        allCount = apps.size,
        active = active,
        onPick = { k -> pick = k },
    )
    if (hasRail) TagRail(
        tags = tagCounts,
        scopeCount = scope.size,
        tag = tag,
        onTag = { t -> pickTag = if (t == null || pickTag == t) null else t },
    )

    /* 网格：有左栏时 4 列（卡宽 (940 − 3×24) / 4 = 217），没有标签的分类铺满 5 列；间距 24。
       外层 Box 定位，网格 requiredWidth 多出 2×12 给聚焦环留位（居中后各探出 12） */
    Box(Modifier.at(gx, gridTop).width(gw.dp).height((648 - gridTop).dp), contentAlignment = Alignment.TopCenter) {
    PrefetchGrid(memo.grid, shown, ahead = 16) { cardArt(it) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (hasRail) 4 else 5),
        /* 滚动位置存在 [RoomMemo] 里：进详情时整枝移除、返回重建，不传 state 就回第一行。 */
        modifier = Modifier.requiredWidth((gw + 24).dp).fillMaxHeight(),
        state = memo.grid,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        if (shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                T(str(R.string.room_empty), 12.sp, Modifier.padding(top = 10.dp), color = C.Fg3)
            }
        }
        itemsIndexed(shown, key = { _, a -> a.id }) { idx, a ->
            PosterCard(
                a,
                Modifier.fillMaxWidth(),
                onOpen = { openDetail(a.id) },
                /* 记下当前聚焦的卡：返回时 target 才不会退回列表第一张 */
                onFocus = { onFocusApp(a.id); posIdx = idx + 1 },
                requester = if (a.id == target) handoff.target else null,
            )
        }
    }
    }

    /* 页头右端常驻三个排序胶囊 + 隐藏开关（2026-12-18 从「点一下弹窗选」改成「直接摆出来点」）：
       以前只留一枚摘要胶囊、点开才看到三个选项，用户反馈这些选项可以直接放出来显示，
       省一次点击。宽度经过估算：标题+副标题约 250-300dp，trailing 的 weight(1f) 还剩
       800+dp，三枚排序胶囊 + 一枚开关胶囊总宽约 380dp，远没到会把左边标题挤裁的量级
       （SubHead 注释提到的「标签28裁成标签2」教训，这里留了足够余量）。 */
    val chips: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(Prefs.SORT_POPULAR, Prefs.SORT_RECENT, Prefs.SORT_NAME).forEach { k ->
                SubChip(
                    label = str(sortLabel(k)),
                    count = null,
                    selected = k == sort,
                ) { Prefs.useRoomSort(k) }
            }
            Box(Modifier.width(1.dp).height(16.dp).background(C.Line))
            SubChip(
                label = str(R.string.hide_installed),
                count = null,
                selected = hide,
            ) { Prefs.useHideInstalled(!hide) }
        }
    }
    /* 页头副标：当前筛选 + 位置，例如「点播内容 · #短剧 · 12 / 37」 */
    val filterLabel = listOfNotNull(active?.let { roomName(it) }, tag?.let { "#" + tagName(it) }).joinToString(" · ")
    val posLabel = if (posIdx in 1..shown.size) str(R.string.grid_pos, posIdx, shown.size)
    else str(R.string.tile_total, Fmt.count(shown.size))

    SubHead(
        title = groupName(room),
        /* 聚焦到卡片后副标变成位置「37 / 476」；还没聚焦（刚进来）时显示款数 */
        sub = if (filterLabel.isEmpty()) posLabel else "$filterLabel · $posLabel",
        onBack = onBack,
        trailing = chips,
    )

    if (tagSheet) TagSheet(
        tags = tagCounts,
        selected = tag,
        onPick = { t -> pickTag = t; tagSheet = false },
        onDismiss = { tagSheet = false },
    )
}

private const val RAIL_W = 188
/** 类型标签页：网格正上方一排，「全部」+ 各二级分类。按 OK 切换（移动焦点不会切），
 *  选中项下方一道短横线；聚焦整块反色。普通 Row + 不定宽子项（不是滚动容器），焦点链正常 */
@Composable
private fun BoxScope.TypeTabs(
    x: Int,
    subs: List<Pair<String, Int>>,
    allCount: Int,
    active: String?,
    onPick: (String?) -> Unit,
) {
    Row(
        Modifier.at(x, 56).width((1152 - x).dp).height(40.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TypeTab(str(R.string.sub_all), allCount, active == null) { onPick(null) }
        subs.forEach { (k, n) -> TypeTab(roomName(k), n, active == k) { onPick(k) } }
    }
}

@Composable
private fun TypeTab(label: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    Focusable(onClick, Modifier.height(40.dp)) { f ->
        Column(
            Modifier.fillMaxHeight().clip(RoundedCornerShape(12.dp))
                .background(if (f) C.HiBg else Color.Transparent)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(
                    label, 14.sp,
                    color = if (f) C.HiFg else if (selected) C.Fg else C.Fg2,
                    weight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                T(
                    Fmt.count(count), 11.5.sp,
                    color = if (f) C.HiFg.copy(alpha = 0.6f) else C.Fg3, maxLines = 1,
                )
            }
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.width(18.dp).height(3.dp).clip(CircleShape)
                    .background(if (selected && !f) C.Fg else Color.Transparent),
            )
        }
    }
}

/** 左栏：只放标签。「全部」清除标签，下面列出当前类型里的全部标签（可滚动，不再截成 8 个 + 弹层）。
 *  标签清单跟着类型走：切到「直播」后，只在点播里出现的标签自动消失 */
@Composable
private fun BoxScope.TagRail(
    tags: List<Pair<String, Int>>,
    scopeCount: Int,
    tag: String?,
    onTag: (String?) -> Unit,
) {
    LazyColumn(
        Modifier.at(0, 56).width(RAIL_W.dp).height(592.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        /* 标题行与右侧类型标签页同高（40），两边顶部对齐 */
        item(key = "h") {
            Box(Modifier.height(40.dp), contentAlignment = Alignment.CenterStart) { RailHead(str(R.string.tag_filter)) }
        }
        item(key = "tag:*") {
            RailItem(str(R.string.sub_all), scopeCount, selected = tag == null) { onTag(null) }
        }
        items(tags, key = { "tag:" + it.first }) { (t, n) ->
            RailItem("#" + tagName(t), n, selected = tag == t, check = true) { onTag(t) }
        }
    }
}

@Composable
private fun RailHead(text: String, top: androidx.compose.ui.unit.Dp = 0.dp) {
    T(
        text, 11.sp, Modifier.padding(start = 12.dp, top = top, bottom = 4.dp),
        color = C.Fg3, weight = FontWeight.SemiBold, maxLines = 1,
    )
}

/** 筛选栏一行：38 高、整宽。三态与 SubChip 一致：静息透明、选中浅底 + 左侧色条、聚焦整条反色。
 *  标签行（check = true）选中时名字前多一个勾，表明「再按一次取消」 */
@Composable
private fun RailItem(
    label: String,
    count: Int?,
    selected: Boolean,
    check: Boolean = false,
    muted: Boolean = false,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(11.dp)
    Focusable(onClick, Modifier.fillMaxWidth().height(38.dp), onFocus = onFocus) { f ->
        Row(
            Modifier.fillMaxSize().clip(shape)
                .background(
                    when {
                        f -> C.HiBg
                        selected -> C.Fg.copy(alpha = if (C.dark) 0.14f else 0.08f)
                        else -> Color.Transparent
                    },
                )
                .padding(start = 12.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected && !f) {
                Box(Modifier.width(3.dp).height(16.dp).clip(CircleShape).background(C.Fg))
                Spacer(Modifier.width(8.dp))
            }
            if (check && selected) {
                Ico(Icons.Check, 13.dp, if (f) C.HiFg else C.Fg)
                Spacer(Modifier.width(5.dp))
            }
            T(
                label, 13.5.sp, Modifier.weight(1f),
                color = when {
                    f -> C.HiFg
                    selected -> C.Fg
                    muted -> C.Fg3
                    else -> C.Fg2
                },
                weight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (count != null) T(
                Fmt.count(count), 11.5.sp,
                color = if (f) C.HiFg.copy(alpha = 0.6f) else C.Fg3, maxLines = 1,
            )
        }
    }
}

private fun sortLabel(sort: Int): Int = when (sort) {
    Prefs.SORT_RECENT -> R.string.sort_recent
    Prefs.SORT_NAME -> R.string.sort_name
    else -> R.string.sort_popular
}


/** 标签筛选弹层（分类页页头「标签」入口）。
 *
 *  为什么是弹层而不是页面上的一行：网格高 592，页头 44，中间只剩 12 —— 再插一行 chips
 *  必须从网格里让出 ~44dp，正好挤掉一整排卡片（4 张）。弹层对网格零占位，遥控器上也只剩
 *  一次「打开 → 选 → 关闭」的直线操作。
 *
 *  结构照 [MirrorAskDialog]：整屏半透明压暗 + 居中卡片，按 720p 基准等比缩放，
 *  首焦点落在「全部」上，返回键走 [onDismiss]（Dialog 默认行为）。 */
@Composable
private fun TagSheet(
    tags: List<Pair<String, Int>>,
    selected: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val s = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * s, 1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().background(Color(0xA6000000)))

                    Column(
                        Modifier.width(760.dp)
                            .heightIn(max = 560.dp)
                            .cardShadow(RoundedCornerShape(22.dp), 34.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(C.Card)
                            .padding(horizontal = 26.dp, vertical = 24.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(str(R.string.tag_filter), 20.sp, weight = FontWeight.Bold, tight = true)
                            Spacer(Modifier.weight(1f))
                            T("${tags.size}", 13.sp, color = C.Fg3, maxLines = 1)
                        }
                        Spacer(Modifier.height(8.dp))
                        T(str(R.string.tag_filter_body), 12.5.sp, color = C.Fg2, line = 1.5f)
                        Spacer(Modifier.height(18.dp))

                        /* 「全部」排在最前，后面才是标签：清筛选和选筛选是同一件事，不该分两处。
                           每行 4 个 —— 弹层 708 的内宽刚好放得下 4 个最长的标签（「媒体库客户端」级的
                           slug 显示名都在 7 个字以内）。行数超了就上下滚，焦点会自动跟随。 */
                        val first = remember { FocusRequester() }
                        LaunchedEffect(Unit) { delay(120); runCatching { first.requestFocus() } }
                        val cells: List<String?> = listOf(null) + tags.map { it.first }
                        Column(
                            Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            cells.chunked(4).forEach { row ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    row.forEach { t ->
                                        TagPill(
                                            label = t?.let { tagName(it) } ?: str(R.string.sub_all),
                                            count = t?.let { key -> tags.firstOrNull { it.first == key }?.second },
                                            selected = t == selected,
                                            requester = if (t == null) first else null,
                                            /* 等宽列：每行 4 个，行与行的右边缘才对齐。
                                               按内容宽排会出现「4 个短标签一行、右边缘参差」的锯齿。 */
                                            modifier = Modifier.weight(1f),
                                        ) { onPick(t) }
                                    }
                                    /* 最后一行不满 4 个时补空位，免得前面积压的格子被拉宽 */
                                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 弹层里的标签胶囊：和 [SubChip] 同一套三态（静息 / 选中 / 聚焦反色），但没有固定宽度 ——
 *  长标签（「M3U 播放列表」）要能自己撑开，所以内边距横向量给得比页头 chips 宽一点。 */
@Composable
private fun TagPill(
    label: String,
    count: Int?,
    selected: Boolean,
    requester: FocusRequester?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Focusable(onClick, modifier.height(40.dp), requester = requester) { f ->
        Row(
            Modifier.fillMaxWidth().fillMaxHeight().clip(CircleShape)
                .background(
                    when {
                        f -> C.HiBg
                        selected -> C.Fg.copy(alpha = if (C.dark) 0.30f else 0.22f)
                        else -> C.RowBg
                    },
                    CircleShape,
                )
                .border(1.dp, if (f || selected) Color.Transparent else C.Line, CircleShape)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(
                label, 14.sp,
                color = if (f) C.HiFg else if (selected) C.Fg else C.Fg2,
                weight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (count != null) {
                Spacer(Modifier.width(7.dp))
                T(
                    Fmt.count(count), 12.5.sp,
                    color = if (f) C.HiFg.copy(alpha = 0.60f) else C.Fg3,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 二级分类胶囊（分类页页头右端）：30 高、全圆角，文字 + 数量。
 *  三态：静息 `C.RowBg` + `C.Line` 描边；选中（当前筛选）`C.Fg` 半透明实心、不描边；
 *  聚焦整颗反色 `C.HiBg` / `C.HiFg`。和顶部导航的「选中 / 聚焦」是同一套语言。 */
@Composable
private fun SubChip(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Focusable(onClick, Modifier.height(30.dp)) { f ->
        Row(
            Modifier.fillMaxHeight().clip(CircleShape)
                .background(
                    when {
                        f -> C.HiBg
                        selected -> C.Fg.copy(alpha = if (C.dark) 0.30f else 0.22f)
                        else -> C.RowBg
                    },
                    CircleShape,
                )
                .border(
                    1.dp,
                    if (f || selected) Color.Transparent else C.Line,
                    CircleShape,
                )
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(
                label, 13.sp,
                color = if (f) C.HiFg else if (selected) C.Fg else C.Fg2,
                weight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (count != null) {
                Spacer(Modifier.width(6.dp))
                T(
                    Fmt.count(count), 12.sp,
                    color = if (f) C.HiFg.copy(alpha = 0.60f) else C.Fg3,
                    maxLines = 1,
                )
            }
        }
    }
}

/* ---------------- 我的 ---------------- */
/* 这台电视上装的、目录里有的应用：可更新的排前面（稳定排序，组内保持目录顺序），其余照目录顺序。
   顶栏角标和「我的应用」页共用这一个函数，两边的「可更新」才是同一个口径。
   同一个包名在目录里有多条（原项目 + 维护分支）时，优先认签名对得上的那条。 */
internal fun installedApps(ctx: Context): List<Pair<App, Installed>> {
    /* 包名 → 目录条目，**把旧包名也算进来**：换过包名的应用（Aerial lite → standard）
       电视上那份挂的是旧包名，不这样索引的话「我的」里根本看不到它，
       用户只能进详情页撞运气。LinkedHashMap 保目录顺序，distinctBy 兜同一条目命中两次。 */
    val byPkg = LinkedHashMap<String, MutableList<App>>()
    Catalog.apps.forEach { a ->
        byPkg.getOrPut(a.pkg) { ArrayList(2) } += a
        a.pkgAliases.forEach { byPkg.getOrPut(it) { ArrayList(2) } += a }
    }
    val mine = byPkg.mapNotNull { (pkg, list) ->
        Device.installed(ctx, pkg)?.let { i ->
            /* 同包名在目录里可能有多条，且签名各不相同：
               com.fongmi.android.tv = WebHTV(dafec…) + FongMi TV(7223…)，
               dev.aaa1115910.bv = 原版 + 两个 fork。
               必须按签名认领，签名对不上就一条都不认 —— 绝不能退化成 forkOf 为空的那条：
               装了 WebHTV 会被认成 FongMi TV，再拿 FongMi 的 5.9.3 去比本机 5.6.0，
               「我的」页就冒出一条点了根本装不上的更新。
               只有这个包名在目录里仅一条时才放行，兼容早期没记录 certSha256 的旧条目。 */
            val signed = list.firstOrNull { a -> a.certSha256 != null && a.certSha256 in i.certs }
            when {
                signed != null -> signed to i
                list.size > 1 -> null
                else -> list.first() to i
            }
        }
    }.distinctBy { it.first.id }
    return mine.sortedByDescending { (a, i) -> UpdateIndex.needsInstall(a, i) }
}

@Composable
private fun BoxScope.MineScreen(
    last: String?,
    onFocusApp: (String) -> Unit,
    openDetail: (String) -> Unit,
    openSettings: () -> Unit,
    onDiscover: () -> Unit,
    toast: (String) -> Unit,
    handoff: FocusHandoff,
    listState: LazyListState,
) {
    /* 「我的应用」第九版（2026-12-18，整体重做）：
       ┌ 概览：三张等宽数据卡  [已安装 20]  [可更新 3 · 共 67.8 MB · 全部更新]  [存储 3.1/6.2 GB · 清理缓存]
       └ 应用：整宽 4 列卡片网格，可更新的排最前（右上角绿点 + 新版本），目录外的应用排最后一组
       以前「左窄列表 + 右栏」：列表只有 592 宽、一屏 8 行；右栏的存储 / 更新 / 缓存和列表隔着半屏，
       看到更新的人要横跨过去按。现在数据都在顶部一眼看完，应用一屏 12 张，操作都在离手最近的地方。
       单个应用的操作：页头右侧的操作栏（更新 / 打开 / 详情 / 卸载），跟着选中的卡走，见 MineActions。 */
    val ctx = LocalContext.current
    val tick = Device.tick + Device.ready * 100_000
    /* 索引到达（或换了一轮）后要重算「可更新」：epoch 不进 key 的话，
       启动时先渲染一遍「都是最新」，索引到了界面也不动 */
    val updateEpoch = UpdateIndex.epoch
    val mine = remember(tick, updateEpoch) { installedApps(ctx) }
    val updatable = mine.filter { (a, i) -> UpdateIndex.needsInstall(a, i) }
    var others by remember { mutableStateOf<List<LocalApp>?>(null) }
    LaunchedEffect(tick) { others = withContext(Dispatchers.IO) { otherApps(ctx, mine.map { it.first.pkg }.toSet()) } }
    val free = remember(tick) { Device.freeBytes(ctx) }
    val total = remember(tick) { Device.totalBytes(ctx) }
    /* cacheTick：清完缓存只重算体积，不动 Device.tick（那会让整页重查已装包） */
    var cacheTick by remember { mutableIntStateOf(0) }
    val cache = remember(tick, cacheTick) { Device.cacheBytes(ctx) }
    val used = (total - free).coerceAtLeast(0L)
    val appBytes = remember(mine) { mine.sumOf { (a, _) -> pickApk(a).size }.coerceAtMost((used - cache).coerceAtLeast(0L)) }
    val updateBytes = remember(updatable) { updatable.sumOf { (a, _) -> pickApk(UpdateIndex.effective(a)).size } }
    val running = updatable.count { Installer.busy(it.first.id) }

    /* 网格顺序：可更新 → 已最新（installedApps 已把可更新排在前面），目录外的放最后 */
    val grid = remember { LazyGridState() }
    val lastIdx = mine.indexOfFirst { it.first.id == last }
    LaunchedEffect(Unit) { if (lastIdx > 3) runCatching { grid.scrollToItem(lastIdx) } }

    /* 卡片上按 OK = 在这张卡的位置弹出操作卡（2026-12-18 按原型精细化）：
       弹窗从卡片原位「放大」出来，盖住这张卡，里面是放大版的卡片信息 + 一排大按钮。
       画在页面画布里（不是系统 Dialog），坐标就是卡片的设计坐标；不加整屏遮罩。
       打开期间其它卡 / 按钮不可聚焦，方向键只在弹窗里的按钮间走；返回键关闭并回到这张卡。 */
    var popFor by remember { mutableStateOf<Pair<App, Installed>?>(null) }
    var popAnchor by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    val cardReqs = remember { HashMap<String, FocusRequester>() }
    fun cardReq(id: String) = cardReqs.getOrPut(id) { FocusRequester() }
    val cardBounds = remember { HashMap<String, androidx.compose.ui.geometry.Rect>() }
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val popOpen = popFor != null
    fun closePop() {
        val id = popFor?.first?.id
        popFor = null
        if (id != null) runCatching { cardReq(id).requestFocus() }
    }
    BackHandler(enabled = popOpen) { closePop() }
    /* 画布原点（窗口坐标）：卡片上报的是窗口坐标，减掉它才是画布里的设计坐标 */
    Box(Modifier.matchParentSize().onGloballyPositioned { origin = it.positionInWindow() })

    /* ---------------- 概览：三张等宽数据卡（y 128..228）。页头占 72..114，这里留出 14 的间距，
       以前从 108 起，和页头重叠了 6dp，页头右边的操作栏就像压在卡片上 ---------------- */
    Row(Modifier.at(0, 128).width(1152.dp).height(100.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        StorageStatCard(
            Modifier.weight(1.25f),
            used = used, total = used + free, apps = appBytes, cache = cache,
            locked = popOpen,
            onClear = {
                if (cache > 0) {
                    val freed = cache
                    Device.clearCache(ctx)
                    cacheTick++
                    toast(str(R.string.toast_cleared, Fmt.mb(freed)))
                }
            },
        )
        StatCard(
            Modifier.weight(1f),
            label = str(R.string.mine_stat_installed),
            value = mine.size.toString(),
            sub = str(R.string.mine_stat_installed_sub, others?.size ?: 0),
        )
        UpdateStatCard(
            Modifier.weight(1.25f),
            count = updatable.size, bytes = updateBytes, running = running,
            requester = if (last == null && updatable.isNotEmpty()) handoff.target else null,
            locked = popOpen,
            onUpdateAll = {
                updatable.forEach { (a, _) -> Installer.start(ctx, a) }
                toast(str(R.string.toast_updated_all, updatable.size))
            },
        )
    }

    /* ---------------- 应用网格（y 232..660）：4 列，卡宽 (1152 − 3×20) / 4 = 273 ---------------- */
    if (mine.isEmpty() && others.isNullOrEmpty()) {
        Column(Modifier.at(0, 260).width(1152.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            T(str(R.string.mine_empty), 14.sp, color = C.Fg3, line = 1.5f)
            Spacer(Modifier.height(16.dp))
            DarkBtn(str(R.string.mine_go_discover), Modifier.width(220.dp), requester = handoff.target, onClick = onDiscover)
        }
    } else Box(Modifier.at(0, 236).width(1152.dp).height(424.dp), contentAlignment = Alignment.TopCenter) {
        /* 和 MineCard 里 AppIcon(52dp) 用同一档宽度，预取的就是会显示的那一份 */
        val mineW = with(LocalDensity.current) { (52.dp * 16f / 9f).toPx() }.toInt()
        val mineBucket = when { mineW <= 160 -> 160; mineW <= 240 -> 240; mineW <= 320 -> 320; else -> 480 }
        PrefetchGrid(grid, mine, ahead = 12) { (it.first.art.banner ?: it.first.art.icon)?.let { u -> u to mineBucket } }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            state = grid,
            /* 左右各探出 12 给聚焦环留位（居中后各探出 12），上 12 同理 */
            modifier = Modifier.requiredWidth(1176.dp).fillMaxHeight(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(mine, key = { _, p -> "app:" + p.first.id }) { _, (a, inst) ->
                val up = UpdateIndex.needsInstall(a, inst)
                MineCard(
                    a = a, ver = inst.versionName ?: "",
                    newVer = if (up) UpdateIndex.target(a) else null,
                    job = Installer.jobs[a.id],
                    selected = popFor?.first?.id == a.id,
                    locked = popOpen,
                    onClick = {
                        popAnchor = cardBounds[a.id]?.translate(-origin.x, -origin.y) ?: androidx.compose.ui.geometry.Rect.Zero
                        popFor = a to inst
                    },
                    onFocus = { onFocusApp(a.id) },
                    onBounds = { cardBounds[a.id] = it },
                    requester = if (a.id == last || (last == null && updatable.isEmpty() && a.id == mine.first().first.id)) handoff.target else null,
                    own = cardReq(a.id),
                )
            }
            val othersNow = others
            if (!othersNow.isNullOrEmpty()) {
                item(key = "other-head", span = { GridItemSpan(maxLineSpan) }) {
                    T(
                        str(R.string.section_other) + "  " + othersNow.size, 12.5.sp,
                        Modifier.padding(start = 4.dp, top = 6.dp), color = C.Fg3, weight = FontWeight.SemiBold,
                    )
                }
                items(othersNow, key = { "other:" + it.pkg }) { o -> OtherCard(o, locked = popOpen) { launch(ctx, o.pkg) } }
            }
        }
    }

    PageHead(
        title = str(R.string.mine_title),
        sub = str(R.string.mine_sub, mine.size, updatable.size),
    )
    popFor?.let { (a, inst) ->
        AppPop(
            app = a, installed = inst,
            anchor = popAnchor,
            updatable = UpdateIndex.needsInstall(a, inst),
            job = Installer.jobs[a.id],
            onUpdate = { Installer.start(ctx, a); closePop() },
            onOpen = { popFor = null; launch(ctx, Device.installedPkg(ctx, a) ?: a.pkg) },
            onDetail = { popFor = null; openDetail(a.id) },
            onRemove = { popFor = null; uninstall(ctx, Device.installedPkg(ctx, a) ?: a.pkg) },
        )
    }
}

/**
 * 应用操作卡（2026-12-18 第三版：居中、无边框、边缘融进背景）。
 *
 * 版式（竖排、居中对齐，留白比上一版多一倍）：
 *              [ 图标 96 ]
 *              Meetube tv            名称 24sp
 *          2.0.3 · 29.8 MB           13sp 灰
 *          ● 有新版本 2.0.6           14sp 绿（可更新时）
 *
 *   [↓ 更新]   [▶ 打开]   [› 详情]   [🗑 卸载]   等宽大按钮 56 高 / 16sp，间距 14
 *
 * 外观：不画边线、不画卡片外框；底是一块从中心向外渐隐的径向光斑（中心为 C.Card、
 * 半径外完全透明），叠在半透明背景上，看起来是背景里「亮起来的一块」，没有硬边。
 * 焦点：打开时落在第一个按钮；左右在按钮间走，到头停住；上下键吞掉；返回键关闭。
 */
@Composable
private fun BoxScope.AppPop(
    app: App,
    installed: Installed,
    @Suppress("UNUSED_PARAMETER") anchor: androidx.compose.ui.geometry.Rect,
    updatable: Boolean,
    job: Job?,
    onUpdate: () -> Unit,
    onOpen: () -> Unit,
    onDetail: () -> Unit,
    onRemove: () -> Unit,
) {
    val ver = shortVer(installed.versionName.orEmpty())
    val target = shortVer(UpdateIndex.target(app))
    val busy = job != null
    val showUpdate = updatable && !busy
    val n = if (showUpdate) 4 else 3
    val reqs = remember(n) { List(n) { FocusRequester() } }
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { delay(60); runCatching { reqs[0].requestFocus() } }

    /* 弹出动画：0.94 → 1、0 → 1 透明度，200ms */
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(200)) }

    /* 半透明背景：盖住整个画布（含左右留白），随弹窗一起淡入 */
    Box(
        Modifier.matchParentSize().requiredSize(1600.dp, 1000.dp)
            .graphicsLayer { alpha = appear.value }
            .background(Color(if (C.dark) 0xA6000000 else 0x73000000)),
    )
    /* 融进背景的光斑：比内容大一圈的椭圆径向渐变，中心实、边缘全透明 —— 没有任何硬边 */
    val glow = if (C.dark) lerp(C.Card, Color.White, 0.04f) else C.Card
    Box(
        Modifier.align(Alignment.Center).size(980.dp, 560.dp)
            .graphicsLayer { alpha = appear.value }
            .drawBehind {
                /* 横向椭圆：先把画布纵向压扁成正方形比例画圆形渐变，再拉回去 */
                val k = size.height / size.width
                scale(scaleX = 1f, scaleY = k, pivot = center) {
                    drawCircle(
                        Brush.radialGradient(
                            0f to glow.copy(alpha = 0.98f),
                            0.55f to glow.copy(alpha = 0.92f),
                            0.82f to glow.copy(alpha = 0.40f),
                            1f to Color.Transparent,
                            center = center,
                            radius = size.width / 2f,
                        ),
                        radius = size.width / 2f,
                        center = center,
                    )
                }
            },
    )
    Column(
        Modifier.align(Alignment.Center).width(640.dp)
            .graphicsLayer {
                val sc = 0.94f + 0.06f * appear.value
                scaleX = sc; scaleY = sc; alpha = appear.value
            }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> { if (idx > 0) { idx--; runCatching { reqs[idx].requestFocus() } }; true }
                    Key.DirectionRight -> { if (idx < n - 1) { idx++; runCatching { reqs[idx].requestFocus() } }; true }
                    Key.DirectionUp, Key.DirectionDown -> true
                    else -> false
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppIcon(app, 96.dp)
        Spacer(Modifier.height(18.dp))
        AppTitle(app, 24.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        T(ver + " · " + Fmt.mb(pickApk(app).size) + " · " + roomName(app.room), 13.sp, color = C.Fg3, maxLines = 1)
        /* 状态行：下载中 = 进度；安装中 = 文字；可更新 = 绿点 + 新版本；都不是就不占这一行 */
        val frac = (job as? Job.Downloading)?.fraction
        when {
            frac != null -> {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(200.dp).height(4.dp).clip(CircleShape).background(C.Fg.copy(alpha = 0.12f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(C.Green))
                    }
                    Spacer(Modifier.width(10.dp))
                    T("${(frac * 100).toInt()}%", 13.sp, color = C.GreenText, weight = FontWeight.SemiBold)
                }
            }
            job == Job.Installing -> {
                Spacer(Modifier.height(10.dp))
                T(str(R.string.job_installing), 14.sp, color = C.GreenText, weight = FontWeight.SemiBold, maxLines = 1)
            }
            updatable -> {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(C.Green, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    T(
                        if (target == ver) str(R.string.mine_new_build) else "$ver  →  $target", 14.sp,
                        color = C.GreenText, weight = FontWeight.Bold, maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(30.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            var k = 0
            if (showUpdate) { val i = k++; PopBtn(Icons.Down, str(R.string.badge_update), Modifier.weight(1f), primary = true, requester = reqs[i], onFocus = { idx = i }, onClick = onUpdate) }
            run { val i = k++; PopBtn(Icons.Play, str(R.string.action_open), Modifier.weight(1f), requester = reqs[i], onFocus = { idx = i }, onClick = onOpen) }
            run { val i = k++; PopBtn(Icons.ChevRight, str(R.string.mine_act_detail_short), Modifier.weight(1f), requester = reqs[i], onFocus = { idx = i }, onClick = onDetail) }
            run { val i = k++; PopBtn(Icons.Trash, str(R.string.uninstall), Modifier.weight(1f), danger = true, requester = reqs[i], onFocus = { idx = i }, onClick = onRemove) }
        }
    }
}

/** 操作卡里的按钮：56 高、图标 + 16sp，等宽；primary 绿色实心、danger 红字，其余为淡底，示焦时反色 + 轻放大 */
@Composable
private fun PopBtn(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    requester: FocusRequester,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val red = if (C.dark) Color(0xFFFF8A80) else Color(0xFFC62828)
    val shape = RoundedCornerShape(16.dp)
    Focusable(onClick, modifier, requester = requester, onFocus = onFocus) { f ->
        Row(
            Modifier.fillMaxWidth().height(56.dp).ring(f, 16.dp, 1.05f).clip(shape)
                .background(
                    when {
                        primary -> if (f) C.Green else C.Green.copy(alpha = 0.86f)
                        f -> C.HiBg
                        else -> C.Fg.copy(alpha = if (C.dark) 0.08f else 0.06f)
                    },
                ),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val fg = when { primary -> C.OnGreen; f -> C.HiFg; danger -> red; else -> C.Fg }
            Ico(icon, 18.dp, fg)
            Spacer(Modifier.width(8.dp))
            T(label, 16.sp, color = fg, weight = if (primary) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** 概览数据卡的外壳：108 高、圆角 18、RowBg 底；label 小灰字在上，内容在下 */
@Composable
private fun StatShell(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxHeight().clip(RoundedCornerShape(18.dp)).background(C.RowBg)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        content = content,
    )
}

/** 已安装：大数字 + 一行说明 */
@Composable
private fun StatCard(modifier: Modifier, label: String, value: String, sub: String) {
    StatShell(modifier) {
        T(label, 12.5.sp, color = C.Fg3, weight = FontWeight.SemiBold, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            T(value, 34.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
            Spacer(Modifier.width(10.dp))
            T(sub, 12.sp, Modifier.padding(bottom = 5.dp), color = C.Fg3, maxLines = 1)
        }
    }
}

/** 可更新：大数字 + 下载量，右侧「全部更新」按钮（绿色）；没有可更新时显示「都是最新」且按钮不可点 */
@Composable
private fun UpdateStatCard(
    modifier: Modifier,
    count: Int,
    bytes: Long,
    running: Int,
    requester: FocusRequester?,
    locked: Boolean = false,
    onUpdateAll: () -> Unit,
) {
    StatShell(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (count > 0) {
                Box(Modifier.size(7.dp).background(C.Green, CircleShape))
                Spacer(Modifier.width(7.dp))
            }
            T(str(R.string.mine_stat_update), 12.5.sp, color = if (count > 0) C.GreenText else C.Fg3, weight = FontWeight.SemiBold, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            /* 数字和说明并排（底对齐），和「已安装」卡同一个版式。
               以前上下叠放：34sp 数字 + 12sp 一行塞进 100 高的卡，说明被卡底裁掉一半 */
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                T(count.toString(), 34.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
                Spacer(Modifier.width(10.dp))
                T(
                    if (count > 0) str(R.string.mine_will_download, Fmt.mb(bytes)) else str(R.string.mine_all_latest),
                    12.sp, Modifier.padding(bottom = 5.dp), color = C.Fg3, maxLines = 1,
                )
            }
            val busy = running > 0
            val enabled = count > 0 && !busy
            /* 全部更新后 running>0 / 更新完 count=0 都会让 enabled 变 false；若据此把 canFocus 关掉，
               当前焦点的按钮被移出焦点树，焦点会掉回左上导航「发现」。这里只在弹窗打开时禁焦，
               按钮常驻焦点；不可点时靠 onClick 的 enabled 拦截。 */
            Focusable({ if (enabled) onUpdateAll() }, Modifier.focusProperties { canFocus = !locked }, requester = requester) { f ->
                Row(
                    Modifier.height(44.dp).ring(f, 14.dp, 1.05f).clip(RoundedCornerShape(14.dp))
                        .background(
                            when {
                                !enabled -> C.Fg.copy(alpha = 0.08f)
                                f -> C.Green
                                else -> C.Green.copy(alpha = 0.88f)
                            },
                        )
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when {
                        busy -> Spinner(C.Fg2, 14.dp, 2.dp)
                        enabled -> Ico(Icons.Down, 15.dp, C.OnGreen)
                        else -> Ico(Icons.Check, 15.dp, C.Fg3)
                    }
                    Spacer(Modifier.width(8.dp))
                    T(
                        when {
                            busy -> str(R.string.mine_updating, count - running, count)
                            else -> str(R.string.mine_update_all)
                        },
                        14.sp, color = if (enabled) C.OnGreen else C.Fg3, weight = FontWeight.Bold, maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 存储：已用 / 总量 + 三段细条（应用 / 缓存 / 其他）+ 右上「清理缓存」小按钮 */
@Composable
private fun StorageStatCard(
    modifier: Modifier,
    used: Long,
    total: Long,
    apps: Long,
    cache: Long,
    locked: Boolean = false,
    onClear: () -> Unit,
) {
    fun frac(v: Long) = if (total > 0) (v.toFloat() / total).coerceIn(0f, 1f) else 0f
    val other = (used - apps - cache).coerceAtLeast(0L)
    StatShell(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            T(str(R.string.storage_local), 12.5.sp, color = C.Fg3, weight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.Bottom) {
                T(Fmt.gbNum(used), 20.sp, weight = FontWeight.Bold, tight = true)
                T(" / " + Fmt.gb(total), 12.sp, Modifier.padding(start = 2.dp, bottom = 2.dp), color = C.Fg3)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().height(7.dp).clip(CircleShape).background(C.Fg.copy(alpha = 0.10f))) {
                Box(Modifier.fillMaxHeight().weight(frac(apps).coerceAtLeast(0.005f)).background(C.MeterApp))
                Box(Modifier.fillMaxHeight().weight(frac(cache).coerceAtLeast(0.005f)).background(C.MeterCache))
                Box(Modifier.fillMaxHeight().weight(frac(other).coerceAtLeast(0.005f)).background(C.Fg3.copy(alpha = 0.6f)))
                Box(Modifier.fillMaxHeight().weight((1f - frac(used)).coerceAtLeast(0.005f)))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Leg(C.MeterApp, str(R.string.storage_apps2, Fmt.gb(apps)))
                Spacer(Modifier.width(12.dp))
                Leg(C.MeterCache, str(R.string.storage_cache, Fmt.gb(cache)))
                Spacer(Modifier.weight(1f))
                /* 清理缓存：有缓存才可点 */
                val enabled = cache > 0
                Focusable({ if (enabled) onClear() }, Modifier.focusProperties { canFocus = enabled && !locked }) { f ->
                    Box(
                        Modifier.height(26.dp).ring(f, 13.dp, 1.05f).clip(CircleShape)
                            .background(if (f) C.HiBg else C.Fg.copy(alpha = if (enabled) 0.10f else 0.04f))
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            str(R.string.mine_clear_cache), 11.5.sp,
                            color = if (f) C.HiFg else if (enabled) C.Fg2 else C.Fg3.copy(alpha = 0.6f),
                            weight = FontWeight.SemiBold, maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 应用卡（273 × 96）：左图标、右「名称 / 版本 · 体积」；可更新时右上角绿点 + 下方「→ 新版本」；
 *  下载 / 安装中卡底一条进度。按 OK = 焦点跳到页头操作栏（MineActions） */
@Composable
private fun MineCard(
    a: App,
    ver: String,
    newVer: String?,
    job: Job?,
    /** 当前操作栏对应的就是这一张（焦点在操作栏时，用一圈细边标出是哪一张） */
    selected: Boolean,
    /** 操作卡打开期间：不可聚焦 */
    locked: Boolean,
    onClick: () -> Unit,
    onFocus: () -> Unit,
    /** 上报自己在窗口里的位置，给操作卡定位 */
    onBounds: (androidx.compose.ui.geometry.Rect) -> Unit,
    requester: FocusRequester?,
    own: FocusRequester,
) {
    val shape = RoundedCornerShape(16.dp)
    val up = newVer != null
    Focusable(
        onClick,
        Modifier.fillMaxWidth().focusRequester(own).focusProperties { canFocus = !locked }
            .onGloballyPositioned { onBounds(it.boundsInWindow()) },
        requester = requester, onFocus = onFocus,
    ) { f ->
        Box(
            Modifier.fillMaxWidth().height(96.dp).ring(f, 16.dp, 1.03f).clip(shape)
                .background(if (f) C.HiBg else C.RowBg)
                .border(1.5.dp, if (selected && !f) C.Fg.copy(alpha = 0.45f) else Color.Transparent, shape),
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(a, 52.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    AppTitle(a, 14.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                    Spacer(Modifier.height(3.dp))
                    T(
                        shortVer(ver) + " · " + Fmt.mb(pickApk(a).size), 11.5.sp,
                        color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.58f), maxLines = 1,
                    )
                    if (up) {
                        Spacer(Modifier.height(4.dp))
                        /* up = newVer != null，编译器已经能从这个数据流推断出 newVer 非空，!! 是多余的 */
                        val same = shortVer(newVer) == shortVer(ver)
                        T(
                            if (same) str(R.string.mine_new_build) else "→ " + shortVer(newVer), 12.sp,
                            color = if (f) C.HiFg else C.GreenText, weight = FontWeight.Bold, maxLines = 1,
                        )
                    }
                }
            }
            if (up) Box(
                Modifier.align(Alignment.TopEnd).padding(10.dp).size(8.dp)
                    .background(if (f) C.HiFg else C.Green, CircleShape),
            )
            val frac = (job as? Job.Downloading)?.fraction
            if (frac != null || job == Job.Installing) Box(
                Modifier.align(Alignment.BottomStart).fillMaxWidth(frac ?: 1f).height(3.dp)
                    .background(C.Green.copy(alpha = if (job == Job.Installing) 0.6f else 1f)),
            )
        }
    }
}

/** 目录外的应用卡：同尺寸，图标 + 名称 + 「不在目录中」，按 OK 直接打开 */
@Composable
private fun OtherCard(o: LocalApp, locked: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Focusable(onClick, Modifier.fillMaxWidth().focusProperties { canFocus = !locked }) { f ->
        Row(
            Modifier.fillMaxWidth().height(96.dp).ring(f, 16.dp, 1.03f).clip(shape)
                .background(if (f) C.HiBg else C.RowBg.copy(alpha = C.RowBg.alpha * 0.6f))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(52.dp).clip(tileShape(52.dp)).background(C.Fg.copy(alpha = 0.07f)),
                contentAlignment = Alignment.Center,
            ) { if (o.icon != null) FitIcon(o.icon, 52.dp, fill = 0.84f) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                T(o.label, 14.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                Spacer(Modifier.height(3.dp))
                T(
                    listOfNotNull(o.version?.let { shortVer(it) }, str(R.string.not_in_list)).joinToString(" · "), 11.5.sp,
                    color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.55f), maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun Leg(c: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).background(c, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(5.dp))
        T(text, 12.sp, color = C.Fg3, maxLines = 1)
    }
}

/* ---------------- 搜索 ---------------- */
@Composable
private fun BoxScope.SearchScreen(
    query: String,
    onQuery: (String) -> Unit,
    typing: Boolean,
    onTyping: (Boolean) -> Unit,
    openDetail: (String) -> Unit,
    onBack: () -> Unit,
    handoff: FocusHandoff,
) {
    /* 2026-12-17 改版：
       - 键盘挪到左边、结果放右边（YouTube / Netflix TV 的习惯）：遥控器在键盘上打字，按右直接进结果；
       - 键盘 6 列：a–z + 0–9 一屏放下，不用切换「ABC / 123」；小写显示（搜索不分大小写），
         底部一排功能键「空格 / 删除 / 清空」；
       - 结果从一列文字行改成 3 列横幅卡（和分类页同一种卡），一屏 6 张、能看清是什么；
       - 空搜索时右边是「最近搜索 / 热门搜索」两排胶囊 + 「热门应用」6 张卡，打开就有东西可点。 */
    val q = query.trim()
    val rev = L.rev
    val hits = remember(q, Prefs.filterKey, Summaries.epoch, rev) {
        if (q.isEmpty()) emptyList() else searchRank(Catalog.visible.filter { matches(it, q) }, q)
    }

    /* ---------------- 左：输入框 + 键盘 ---------------- */
    val kbW = 404
    /* 点顶栏搜索进来时焦点落在输入框（handoff.target 挂这里），不再落到键盘第一个键 'a' */
    Focusable(
        onClick = { onTyping(true) },
        modifier = Modifier.at(0, 60).width(kbW.dp).height(50.dp),
        requester = handoff.target,
    ) { f ->
        Row(
            Modifier.fillMaxSize().ring(f || typing, 14.dp, 1.006f)
                .background(C.RowBg, RoundedCornerShape(14.dp))
                .border(1.5.dp, if (f || typing) C.Fg.copy(alpha = 0.55f) else C.Line, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(Icons.Search, 17.dp, C.Fg.copy(alpha = 0.55f))
            Spacer(Modifier.width(10.dp))
            T(
                if (q.isEmpty()) str(R.string.search_ph) else query, 15.sp, Modifier.weight(1f, fill = false),
                color = if (q.isEmpty()) C.Fg3 else C.Fg,
                weight = if (q.isEmpty()) FontWeight.Normal else FontWeight.SemiBold,
                maxLines = 1,
            )
            /* 光标常显：用遥控器键盘打字时也看得出「字会加在这里」 */
            Spacer(Modifier.width(3.dp))
            BlinkCaret()
        }
    }

    val rows = listOf("abcdef", "ghijkl", "mnopqr", "stuvwx", "yz1234", "567890")
    Column(Modifier.at(0, 126).width(kbW.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                line.forEach { ch ->
                    KbKey(ch.toString(), Modifier.weight(1f)) { onQuery(query + ch) }
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KbKey(str(R.string.key_space), Modifier.weight(2f), func = true) { if (query.isNotEmpty() && !query.endsWith(" ")) onQuery("$query ") }
            KbKey(str(R.string.key_del), Modifier.weight(2f), func = true, icon = Icons.ChevLeft, enabled = query.isNotEmpty()) { onQuery(query.dropLast(1)) }
            KbKey(str(R.string.key_clear), Modifier.weight(2f), func = true, enabled = query.isNotEmpty()) { onQuery("") }
        }
    }
    T(
        str(R.string.search_kb_tip), 11.5.sp,
        Modifier.at(0, 560).width(kbW.dp), color = C.Fg3, line = 1.5f, maxLines = 3,
    )

    /* ---------------- 右：结果 / 推荐 ---------------- */
    val rx = kbW + 48
    val rw = 1152 - rx
    if (q.isNotEmpty()) {
        Row(Modifier.at(rx, 60).width(rw.dp).height(28.dp), verticalAlignment = Alignment.CenterVertically) {
            T(
                if (hits.isEmpty()) str(R.string.search_none, q) else str(R.string.search_found, hits.size),
                15.sp, weight = FontWeight.Bold, maxLines = 1,
            )
        }
        if (hits.isEmpty()) {
            T(str(R.string.search_tip), 12.5.sp, Modifier.at(rx, 96).width(rw.dp), color = C.Fg3, line = 1.5f, maxLines = 3)
            HotChips(rx, 150, rw, onPick = { w -> Prefs.pushRecent(w); onQuery(w) })
        } else {
            val grid = rememberLazyGridState()
            LaunchedEffect(q) { runCatching { grid.scrollToItem(0) } }
            PrefetchGrid(grid, hits, ahead = 12) { cardArt(it) }
            Box(Modifier.at(rx, 92).width(rw.dp).height(556.dp), contentAlignment = Alignment.TopCenter) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = grid,
                    modifier = Modifier.requiredWidth((rw + 24).dp).fillMaxHeight(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(hits, key = { it.id }) { a ->
                        PosterCard(a, Modifier.fillMaxWidth(), onOpen = { Prefs.pushRecent(q); openDetail(a.id) })
                    }
                }
            }
        }
    } else {
        /* 最近搜索（有才显示）→ 热门搜索 → 热门应用 */
        var y = 60
        val recents = Prefs.recents
        if (recents.isNotEmpty()) {
            Row(Modifier.at(rx, y).width(rw.dp).height(24.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(str(R.string.recent_search))
                Spacer(Modifier.weight(1f))
                SearchChip(str(R.string.search_clear_history), icon = Icons.Trash, small = true) { Prefs.clearRecents() }
            }
            Row(Modifier.at(rx, y + 34).width(rw.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                recents.take(5).forEach { w -> SearchChip(w, icon = Icons.Calendar) { Prefs.pushRecent(w); onQuery(w) } }
            }
            y += 92
        }
        Box(Modifier.at(rx, y).height(24.dp), contentAlignment = Alignment.CenterStart) { SectionLabel(str(R.string.search_hot)) }
        HotChips(rx, y + 34, rw, onPick = { w -> Prefs.pushRecent(w); onQuery(w) })
        y += 92
        Box(Modifier.at(rx, y).height(24.dp), contentAlignment = Alignment.CenterStart) { SectionLabel(str(R.string.search_hot_apps)) }
        val hot = remember(Prefs.filterKey) { Catalog.homeFeed.sortedByDescending { it.stars }.take(6) }
        Box(Modifier.at(rx, y + 24).width(rw.dp).height((648 - y - 24).dp), contentAlignment = Alignment.TopCenter) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.requiredWidth((rw + 24).dp).fillMaxHeight(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                items(hot, key = { "hot:" + it.id }) { a -> PosterCard(a, Modifier.fillMaxWidth(), onOpen = { openDetail(a.id) }) }
            }
        }
    }

    SubBack(onBack)
}

/** 右侧小节标题：12sp 灰色半粗 */
@Composable
private fun SectionLabel(text: String) {
    T(text, 12.5.sp, color = C.Fg3, weight = FontWeight.SemiBold, maxLines = 1)
}

/** 热门搜索词一排胶囊（最多 6 个，放不下的不显示） */
@Composable
private fun BoxScope.HotChips(x: Int, y: Int, w: Int, onPick: (String) -> Unit) {
    Row(Modifier.at(x, y).width(w.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        hotWords().take(6).forEach { word -> SearchChip(word, icon = Icons.Search) { onPick(word) } }
    }
}

/** 搜索页的胶囊：图标 + 文字，宽度随内容（最宽 180，超出省略）。普通 Row 里的不定宽子项，焦点链正常 */
@Composable
private fun SearchChip(
    text: String,
    icon: ImageVector? = null,
    small: Boolean = false,
    onClick: () -> Unit,
) {
    Focusable(onClick, Modifier.height(if (small) 26.dp else 38.dp)) { f ->
        Row(
            Modifier.fillMaxHeight().widthIn(max = 180.dp).ring(f, 19.dp, 1.04f).clip(CircleShape)
                .background(if (f) C.HiBg else if (small) Color.Transparent else C.RowBg)
                .border(1.dp, if (f) C.HiBg else C.Line, CircleShape)
                .padding(horizontal = if (small) 10.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Ico(icon, if (small) 11.dp else 13.dp, (if (f) C.HiFg else C.Fg).copy(alpha = 0.55f))
                Spacer(Modifier.width(6.dp))
            }
            T(
                text, if (small) 11.5.sp else 13.sp,
                color = if (f) C.HiFg else C.Fg2, weight = FontWeight.Medium, maxLines = 1,
            )
        }
    }
}

/** 键盘键：字母 / 数字键 48 高、方形感；功能键（空格 / 删除 / 清空）浅一档底色、小字，
 *  不可用（输入框为空时的删除 / 清空）时变淡且不进焦点链 */
@Composable
private fun KbKey(
    label: String,
    modifier: Modifier = Modifier,
    func: Boolean = false,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    requester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Focusable({ if (enabled) onClick() }, modifier.focusProperties { canFocus = enabled }, requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(48.dp).ring(f, 12.dp, 1.06f).clip(shape)
                .background(
                    when {
                        f -> C.HiBg
                        func -> C.Fg.copy(alpha = if (C.dark) 0.05f else 0.04f)
                        else -> C.RowBg
                    },
                )
                .border(1.dp, if (f) C.HiBg else C.Line, shape),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color = when {
                f -> C.HiFg
                !enabled -> C.Fg3.copy(alpha = 0.5f)
                func -> C.Fg2
                else -> C.Fg
            }
            if (icon != null) {
                Ico(icon, 13.dp, color)
                Spacer(Modifier.width(4.dp))
            }
            T(
                label, if (func) 12.5.sp else 17.sp,
                color = color, weight = if (func) FontWeight.Medium else FontWeight.SemiBold, maxLines = 1,
            )
        }
    }
}

/** 结果排序：名称以查询开头 > 名称包含 > 只在作者 / 分类 / 简介里命中；同档按星标 */
private fun searchRank(list: List<App>, q: String): List<App> {
    val first = q.lowercase().split(' ').firstOrNull { it.isNotEmpty() } ?: return list
    return list.sortedWith(compareBy<App>({
        val n = it.name.lowercase()
        val alt = it.altName.lowercase()
        when {
            n.startsWith(first) || (alt.isNotEmpty() && alt.startsWith(first)) -> 0
            first in n || (alt.isNotEmpty() && first in alt) -> 1
            else -> 2
        }
    }, { -it.stars }))
}

private fun hotWords() = strArray(R.array.hot_words)

/**
 * 搜索匹配：空格分开的每个词都要命中（「you tube」也能搜到 YouTube），不分大小写。
 *
 * 范围 = 应用名 + 仓库 + 作者 + 分类名 + **简介快照（当前语言）** + 目录原文（note / desc）。
 * 简介快照是中文搜索的主要来源：目录原文几乎全是英文，没有它「弹幕」「投屏」「去广告」一个都搜不到
 * （1.0.5 起详情页已经在用同一份简介，搜索却还只看英文原文）。
 */
private fun matches(a: App, q: String): Boolean {
    val words = q.lowercase().split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return false
    /* 标签也参与匹配：搜「B 站」「短剧」能直接搜到打了这个标签的应用 */
    val hay = (listOf(a.name, a.appName, a.repo, a.maker, roomName(a.room), Summaries.text(a).orEmpty(), a.note, a.desc) +
        a.tags.map { tagName(it) } + a.tags)
        .joinToString(" ").lowercase()
    return words.all { it in hay }
}

@Composable
private fun BlinkCaret() {
    Box(Modifier.size(2.dp, 18.dp).background(C.Fg))
}

/* ---------------- 详情 ---------------- */
/* ============================================================
   详情页 v10 —— 内容重组版
   ① 去顶栏，返回在左上  ② 更新脉络时间线  ③ 横幅垫底整图不裁
   ④ 签名校验从标签升为右栏主角
   坐标：Panel 已内缩 64/30，所以这里 (0,0) 即原型的 (64,30)
   ============================================================ */
/**
 * 详情页两栏的共用基线：header 区（左：图标/名字/标签/简介/时间线；右：安装/事实/签名）
 * 都锁在这个高度里，后面的「横幅预览」和「同分类」就从同一条 y 起，视觉上顶部齐平。
 * 取 384 是给简介两行 + 四条时间线留足余量；两栏自然高度都小于它，多出来的是底部留白。
 */
private val DETAIL_HEAD = 384.dp

@Composable
private fun BoxScope.DetailScreen(
    app: App,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    handoff: FocusHandoff,
) {
    val ctx = LocalContext.current
    val tick = Device.tick + Device.ready * 100_000
    val rawArt = art(app.art.banner, 960)
    /* 纯色占位横幅（SkyTube 的 banner_default 就是纯 #222）当没有横幅 */
    val bmp = remember(rawArt) { if (blankArt(rawArt)) null else rawArt }
    /* 详情页大图的三层优先级：官方截图 > featureGraphic（宣传图）> 横幅。
       目录里 3,583 款只有约 250 款带「配图」（83 截图 / 172 宣传图），
       其余只有横幅——不少是把图标拉宽的图，铺满一块大区域几乎没有信息量。
       最多 5 张（2026-12-01 定）：截图条可用宽约 692dp、高约 160dp，9:16 竖图 6 张
       刚好铺满，5 张留一点余量；16:9 从第 4 张起就要横向滚动，5 张已是要滚 2.4 张的距离，
       再多就是让用户按一串右键去看设置页和关于页。放不下时横向滚动，OK 点开可看全屏大图。 */
    val shots = remember(app.id) { app.art.shots.take(5) }
    /* 第一张截图的焦点请求器：给顶栏「返回」的 DOWN 键当目标用（见下面那行注释） */
    val shotReq = remember { FocusRequester() }
    /* 纯色 featureGraphic 同样当没有（和横幅那条判断保持一致） */
    val promo = if (shots.isEmpty()) art(app.art.feature, 960)?.takeIf { !blankArt(it) } else null
    val bigArt = promo ?: bmp
    val edges = remember(bigArt) { bigArt?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }
    /* 兜底卡取色单独一份（可为空）：没有 bigArt 时不能拿 BlurBase 渐变去顶掉 NameCard 的图标色 */
    val detail = if (bigArt == null) detailEdges(app) else null
    val installed = remember(app.id, tick) { Device.installedAs(ctx, app) }
    /* 索引里有新版时，详情页整页都用「最新那一版」的数据：版本号、下载体积、
       版本脉络、安装按钮都跟着变，但签名仍按 catalog 记录的 certSha256 校验 */
    val live = UpdateIndex.effective(app)
    val choice = remember(live.id, live.version) { chooseApk(live) }
    val apk = choice.apk
    val job = Installer.jobs[app.id]
    val rel = live.releases.take(4)
    /* 判「有没有更新」必须拿已装版本比目标版本（见 UpdateIndex.needsInstall）：
       拿 catalog 的 app.versionCode 比，装完索引版之后依然是「旧」，会一直显示「更新」 */
    val updatable = installed != null && UpdateIndex.needsInstall(app, installed)
    val ok = okColor()
    /* 选中的历史版本：非空时弹确认 */
    var pickRel by remember(app.id) { mutableStateOf<Release?>(null) }
    /* 最新版的更新说明：进详情页就取一次（进程内缓存），右栏显示第一行预览，OK 看全文 */
    var showNotes by remember(app.id) { mutableStateOf(false) }
    var latestNotes by remember(app.id) { mutableStateOf<String?>(null) }
    val latestTag = UpdateIndex.effective(app).releases.firstOrNull()?.tag
    LaunchedEffect(app.id, latestTag) {
        if (latestTag == null) return@LaunchedEffect
        latestNotes = DirectCheck.notesOf(app.repo, latestTag)
    }

    /* ---------- 顶栏：返回胶囊 + 面包屑 ---------- */
    Row(Modifier.at(0, 0).width(1152.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        /* 左栏除了截图没有可聚焦的东西，几何搜索会从「返回」直接跳到右栏的安装键，
           截图条就成了一片没人进得去的死角。这里显式把「下」指到第一张截图。
           shotReq 是 remember { FocusRequester() } 恒非空，不用再判空 */
        Box(Modifier.focusProperties { down = shotReq }) { BackPill(onBack) }
        Spacer(Modifier.width(20.dp))
        T(roomName(app.room), 12.5.sp, color = C.Fg2, weight = FontWeight.Medium, maxLines = 1)
        Box(Modifier.padding(horizontal = 10.dp).size(3.dp).background(C.Fg3, CircleShape))
        AppTitle(app, 12.5.sp, color = C.Fg3, maxLines = 1)
    }

    Row(Modifier.at(0, 70).width(1152.dp).height(584.dp)) {
        /* ===== 左栏：身份 → 标签 → 简介 → 更新脉络 → 横幅预览 ===== */
        Column(Modifier.width(712.dp).fillMaxHeight()) {
            /* 前段固定高度：右栏「同分类」要从同一条 y 开始，才能和下面横幅预览的顶部齐平 */
            /* 左栏头部按内容高度排，最多 DETAIL_HEAD：只有一个版本的应用（大多数）版本脉络只有一行，
               固定 384 高会在脉络和截图之间空出约 100dp，截图条反而被压矮。现在截图条吃掉剩余高度 */
            Column(Modifier.heightIn(max = DETAIL_HEAD).padding(bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(168.dp, 94.dp).cardShadow(tileShape(94.dp), 17.dp)
                        .clip(tileShape(94.dp))
                        .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bmp != null) {
                        Image(
                            bmp, null, Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                        )
                    } else NameCard(app, detail)
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    AppTitle(app, 36.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
                    Row(Modifier.padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(
                            app.maker + " / " + app.repo.substringAfter('/'), 12.5.sp,
                            color = C.Fg3, maxLines = 1,
                        )
                        DetailDot()
                        Ico(Icons.Star, 13.dp, Color(0xFFE7B24C))
                        Spacer(Modifier.width(5.dp))
                        T(
                            Fmt.stars(app.stars), 12.5.sp,
                            color = Color(0xFFE7B24C), weight = FontWeight.SemiBold, maxLines = 1,
                        )
                        DetailDot()
                        T(
                            if (app.dead) str(R.string.detail_dead)
                            else if (app.archived) str(R.string.detail_archived) else str(R.string.detail_maintained),
                            12.5.sp, color = C.Fg3, maxLines = 1,
                        )
                    }
                }
            }

            /* 标签：分类 / 许可证 / 架构，星标与签名不再重复出现 */
            Row(
                Modifier.padding(top = 17.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                /* 许可证已在右栏「许可证」里，这里不再重复；空出的位置给内容标签（#B 站 / #直播），
                   它回答「这个应用里有什么」，比许可证更有用 */
                DetailTag(roomName(app.room), key = true, dot = chipColor(app.room))
                DetailTag(if (apk.abi in listOf("any", "universal")) str(R.string.tag_universal) else abiLabel(apk.abi))
                app.tags.sortedBy { tagRank(it) }.take(3).forEach { DetailTag("#" + tagName(it)) }
            }

            /* 简介优先级：快照里的当前语言 → 内置 desc → 内置 note。
               快照由网站 D1 导出（人工稿 > 项目原文 > AI），比 APK 里那串英文原文新；
               拿不到就退回原来的两段，绝不会空着。 */
            T(
                Summaries.text(app) ?: app.desc.ifBlank { app.note }, 13.5.sp,
                Modifier.padding(top = 17.dp).width(676.dp), color = C.Fg2, maxLines = 3, line = 1.45f,
            )

            /* dead 横幅：一眼看清「装不了」——只改标题下一行小字不够明显（2026-12-31 TinyDroid 实机反馈）。
               与 web 端 detail 页同一条文案；archived 保持原样（还能装，只是停更）。
               底色用中性低透明而不是 Warn 叠加：黄 + 黑 = 橄榄色，深浅两侧都发脏；黄只留给文字和图标 */
            if (app.dead) {
                Row(
                    Modifier.padding(top = 13.dp).width(676.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (C.dark) Color(0x12FFFBF0) else C.Fg.copy(alpha = 0.06f))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Ico(Icons.Alert, 15.dp, C.Warn)
                    Spacer(Modifier.width(10.dp))
                    T(str(R.string.dead_banner), 12.5.sp, color = C.Warn, weight = FontWeight.Medium, line = 1.4f)
                }
            }

            /* 更新脉络：版本号 + 日期 + 间隔，体现维护健康度 */
            Column(Modifier.padding(top = 22.dp).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T(str(R.string.detail_history), 12.sp, color = C.Fg3, weight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    T(
                        if (live.releases.size > 1) str(R.string.detail_total, live.releases.size) + " · " + cadence(live.releases)
                        else cadence(live.releases),
                        12.sp, color = C.Fg3, maxLines = 1,
                    )
                }
                Spacer(Modifier.height(6.dp))
                /* 历史版本可点：OK 弹「安装此版本」确认（不带说明，2026-12-17 用户要求说明和安装分开）。
                   最新一行不可点：装最新版走右侧主按钮，说明在右栏「更新说明」 */
                val installedVer = installed?.versionName.orEmpty()
                rel.forEachIndexed { i, r ->
                    TimelineRow(
                        r, now = i == 0, last = i == rel.lastIndex, total = live.releases.size,
                        short = shortVer(r.tag),
                        mine = installedVer.isNotEmpty() && shortVer(installedVer).trimStart('v', 'V') == shortVer(r.tag).trimStart('v', 'V'),
                        latest = i == 0,
                        onPick = if (i == 0 || app.dead || Installer.busy(app.id)) null else ({ pickRel = r }),
                    )
                }
            }
            }

            /* 预览区：有官方截图就摆截图——商店里最有用的一屏就是「它长什么样」；
               没有截图再看 featureGraphic；都没有才退回横幅。三者皆缺仍用 NameCard 兜底。 */
            Box(
                Modifier.fillMaxWidth().weight(1f).heightIn(min = 184.dp)
                    .cardShadow(tileShape(184.dp), 24.dp)
                    .clip(tileShape(184.dp))
                    .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
            ) {
                when {
                    shots.isNotEmpty() -> ShotStrip(shots, shotReq)
                    bigArt != null -> MaskedArt(bigArt, maskStart = 0.10f, maskEnd = 0.90f)
                    else -> NameCard(app, detail)
                }
            }
        }

        Spacer(Modifier.width(40.dp))

        /* ===== 右栏：动作 → 事实 → 信任 → 推荐 ===== */
        Column(Modifier.width(400.dp).fillMaxHeight()) {
            /* 与左栏共用 DETAIL_HEAD：推免区块的顶部因此和横幅预览顶部齐平。
               用 heightIn(min) 而不是固定高：内容万一多出一行（不兼容提示 + 更新说明 + 签名），
               宁可把下面的推荐往下推，也不能把签名行裁掉 */
            Column(Modifier.heightIn(min = DETAIL_HEAD)) {
            DetailCta(
                /* dead：灰化禁用态，图标用禁止符（2026-12-31 用户定稿） */
                text = if (app.dead) str(R.string.dead_btn) else installLabel(app, installed, job, choice.compat),
                /* 短版本号；可更新时写「旧 → 新」，按下去之前就知道会升到哪一版 */
                version = if (app.dead) ""
                else if (updatable)
                    shortVer(installed.versionName.orEmpty()) + "  →  " + shortVer(live.version)
                else shortVer(live.version),
                icon = if (app.dead) Icons.Block
                else if (installed != null && !updatable) Icons.Play else Icons.Down,
                enabled = !app.dead,
                progress = (job as? Job.Downloading)?.fraction,
                installing = job == Job.Installing,
                /* 有任务在跑时把焦点交给下面的取消键：此时点主按钮是无效的
                   （start() 里 busy 会挡掉），焦点停在它上面等于把用户按在那儿 */
                requester = if (Installer.busy(app.id)) null else handoff.target,
            ) { installOrOpen(ctx, app, choice) }

            /* 没装过且预检就判定装不上：把原因直接写在按钮下面，不用点进去才知道。
               已装旧版时仍可打开，不在这里显示，避免让用户以为旧版也不能用。 */
            if (choice.compat != ApkCompat.OK && installed == null) {
                Spacer(Modifier.height(10.dp))
                T(compatMessage(choice), 12.sp, color = C.Fg3, maxLines = 2)
            }

            /* 下载/校验/安装中给一个明确的中断出口。没有它，用户点主按钮没反应、
               也不知道怎么停，只能退出详情页 —— 而下载还在后台继续。 */
            if (Installer.busy(app.id)) {
                Spacer(Modifier.height(8.dp))
                GhostBtn(
                    str(R.string.action_cancel), Icons.Close,
                    height = 40.dp, requester = handoff.target,
                ) { Installer.cancel(app.id) }
            }

            /* 预检拦下来的「签名不同」必须有出口：之前只有 Job.Held 状态、没有界面，
               用户看到的是点更新后一条卡住的细进度线，既没解释也装不上。 */
            val hasOld = installed != null
            when (job) {
                is Job.Held -> JobDialog(
                    title = str(R.string.held_title),
                    body = job.message,
                    note = if (hasOld) str(R.string.held_uninstall_note) else null,
                    primary = if (hasOld) str(R.string.held_uninstall) else str(R.string.held_try),
                    onPrimary = {
                        if (hasOld) Installer.uninstallThenInstall(ctx, app) else Installer.start(ctx, app, force = true)
                    },
                    secondary = if (hasOld) str(R.string.held_try) else str(R.string.held_close),
                    /* 已装旧版时第二键是「仍然尝试」：跳过预检交给系统，系统拒绝后走下面的 Failed 弹层 */
                    onSecondary = {
                        if (hasOld) Installer.start(ctx, app, force = true) else Installer.clear(app.id)
                    },
                    onDismiss = { Installer.clear(app.id) },
                )
                is Job.Migrate -> JobDialog(
                    title = str(if (job.conflict) R.string.conflict_title else R.string.migrate_title),
                    thumb = if (job.conflict) job.otherIcon else null,
                    thumbLabel = if (job.conflict) job.otherName else null,
                    focusSecondary = job.conflict,
                    body = job.message,
                    note = if (job.conflict) str(R.string.conflict_note) else str(R.string.migrate_note),
                    primary = str(if (job.conflict) R.string.conflict_go else R.string.migrate_go),
                    onPrimary = { Installer.uninstallThenInstall(ctx, app, job.oldPkg) },
                    secondary = str(if (job.conflict) R.string.action_cancel else R.string.held_close),
                    onSecondary = { Installer.clear(app.id) },
                    onDismiss = { Installer.clear(app.id) },
                )
                is Job.Failed -> JobDialog(
                    title = str(R.string.failed_title),
                    body = job.message,
                    note = null,
                    primary = str(R.string.held_close),
                    onPrimary = { Installer.clear(app.id) },
                    secondary = null,
                    onSecondary = null,
                    onDismiss = { Installer.clear(app.id) },
                )
                else -> Unit
            }

            pickRel?.let { r ->
                /* 已装时装历史版本 = 降级：系统不允许直接覆盖，只能先卸再装（会丢该应用的数据） */
                val downgrade = installed != null
                JobDialog(
                    title = str(R.string.old_title, shortVer(r.tag)),
                    body = str(R.string.old_body, app.displayName, shortVer(r.tag), Fmt.date(r.date)),
                    note = str(if (downgrade) R.string.old_note_downgrade else R.string.old_note),
                    primary = str(if (downgrade) R.string.old_go_reinstall else R.string.old_go),
                    onPrimary = {
                        val tag = r.tag; val date = r.date
                        pickRel = null
                        if (downgrade) Installer.uninstallThenInstall(
                            ctx, app, Device.installedPkg(ctx, app) ?: app.pkg,
                            after = { c -> Installer.startVersion(c, app, tag, date) },
                        ) else Installer.startVersion(ctx, app, tag, date)
                    },
                    secondary = str(R.string.action_cancel),
                    onSecondary = { pickRel = null },
                    onDismiss = { pickRel = null },
                    focusSecondary = downgrade,
                )
            }
            if (showNotes) rel.firstOrNull()?.let { r ->
                ReleaseNotesSheet(app = app, r = r, notes = latestNotes, failed = false, onDismiss = { showNotes = false })
            }

            /* 下载 / 安装中不显示「卸载」：这时它和「取消」同时出现，右栏头部多出一行 48dp，
               底下的签名行就被固定高度的头部裁掉了（2026-12-18 用户截图）。
               任务进行中本来也不该去卸载，等任务结束「卸载」会自动回来 */
            if (installed != null && !Installer.busy(app.id)) {
                Spacer(Modifier.height(8.dp))
                /* 换过包名时电视上那份的包名不是 app.pkg：卸错包名等于什么都没做 */
                GhostBtn(str(R.string.uninstall), Icons.Trash) { uninstall(ctx, Device.installedPkg(ctx, app) ?: app.pkg) }
            }

            /* 事实：去掉卡片壳，只留分隔线 + 标签/值。
               水平内边距 10dp 与下方「同分类」标题、推荐行的内容区对齐（卡片类容器仍满宽） */
            Column(Modifier.padding(top = 18.dp).fillMaxWidth()) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                        .height(1.dp).background(C.Line),
                )
                Row(Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp)) {
                    Fact(str(R.string.meta_size), Fmt.mb(apk.size), Modifier.weight(1f))
                    Spacer(Modifier.width(24.dp))
                    Fact(str(R.string.meta_updated), Fmt.date(live.date), Modifier.weight(1f))
                }
                Row(Modifier.padding(horizontal = 10.dp)) {
                    Fact(str(R.string.fact_version), shortVer(live.version), Modifier.weight(1f))
                    Spacer(Modifier.width(24.dp))
                    Fact(str(R.string.fact_licence), app.licence ?: str(R.string.licence_unknown), Modifier.weight(1f))
                }
            }

            /* 更新说明：放在右栏信息区（「版本」「更新」下方），只讲最新版。
               有内容才显示（2026-12-17 用户要求）：没写说明 / 读取失败 / 还在读取，整张卡都不出现，
               免得右栏摆着一张写着「没有更新说明」的空壳。一行预览 + 右箭头，OK 打开全文弹窗 */
            val notesText = latestNotes
            if (!notesText.isNullOrBlank()) rel.firstOrNull()?.let { r ->
                val preview = notesText.lineSequence().map { it.trim().removePrefix("• ") }
                    .firstOrNull { it.isNotBlank() }.orEmpty()
                Focusable({ showNotes = true }, Modifier.padding(top = 10.dp).fillMaxWidth()) { f ->
                    Row(
                        Modifier.fillMaxWidth().height(52.dp).ring(f, 13.dp, 1.01f)
                            .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(13.dp))
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                T(
                                    str(R.string.notes_title), 12.5.sp,
                                    color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1,
                                )
                                Spacer(Modifier.width(6.dp))
                                T(
                                    shortVer(r.tag), 11.5.sp,
                                    color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.5f), maxLines = 1,
                                )
                            }
                            T(
                                preview, 11.5.sp, Modifier.padding(top = 2.dp),
                                color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.6f), maxLines = 1,
                            )
                        }
                        Ico(Icons.ChevRight, 13.dp, (if (f) C.HiFg else C.Fg).copy(alpha = 0.6f))
                    }
                }
            }

            /* 签名：以前是一张 60 高的卡片（图标 + 两行字），信息就一句「装之前会核对签名」。
               缩成一行小字，腾出的高度给下面的「同类推荐」 */
            val signed = app.certSha256 != null
            Row(
                Modifier.padding(start = 10.dp, end = 10.dp, top = 12.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ico(if (signed) Icons.Check else Icons.Shield, 13.dp, if (signed) ok else C.Fg3)
                Spacer(Modifier.width(6.dp))
                T(
                    (if (signed) str(R.string.detail_signed_ok) else str(R.string.detail_signed_no)) +
                        " · " + str(R.string.detail_source),
                    11.5.sp, color = if (signed) ok else C.Fg3, maxLines = 1,
                )
            }
            }

            /* 推荐：细线列表，聚焦时才浮出胶囊。
               区块撑满基线以下的高度（与左栏横幅等长）：标题贴顶、列表贴底，
               多出来的空间自动落在标题与第一行之间，上下两端都跟横幅对齐 */
            /* 与 [moreOf] 同一口径（visible）：隐藏网络工具后，从这里点进来的 VPN 应用
               不该显示「同分类 232 款」而下面一条都没有 */
            val sameCnt = remember(app.id, Prefs.filterKey) { (appsOfRoom(app.room).size - 1).coerceAtLeast(0) }
            val more = remember(app.id, Prefs.filterKey) { moreOf(app, 8) }
            /* 推荐行进页面就预取：右下角 8 张小横幅，等用户按到那里时已经解码好 */
            LaunchedEffect(more) { Images.prefetch(more.mapNotNull { m -> (m.art.banner?.let { it to 320 } ?: m.art.icon?.let { it to 160 }) }) }
            Column(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.Bottom,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T(
                        if (sameCnt >= 3) str(R.string.detail_same_room, roomName(app.room))
                        else str(R.string.detail_more),
                        12.sp, color = C.Fg3, weight = FontWeight.Medium, maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    T(
                        str(R.string.detail_count, Fmt.count(if (sameCnt >= 3) roomTotal(app.room) else more.size)),
                        12.sp, color = C.Fg3, maxLines = 1,
                    )
                }
                Spacer(Modifier.height(10.dp))
                /* 同类推荐：以前是 3 行竖排列表，现在 8 张小横幅横向滚动（两张半一屏），
                   和首页 / 分类页同一种卡片。左右各探出 12 给聚焦环留位 */
                BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val room = 12.dp
                    LazyRow(
                        Modifier.requiredWidth(maxWidth + room * 2).height(128.dp),
                        contentPadding = PaddingValues(horizontal = room, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(more, key = { "more:" + it.id }) { m ->
                            IconCard(
                                a = m,
                                modifier = Modifier.width(156.dp).fillMaxHeight(),
                            ) { onOpen(m.id) }
                        }
                    }
                }
            }
        }
    }
}


/** 原型 .chrome 的返回胶囊：44 高、圆角 999。所有子页左上统一用它 */
@Composable
private fun BackPill(onBack: () -> Unit) {
    Focusable(onBack) { f ->
        Row(
            Modifier.height(44.dp).ring(f, 22.dp, 1.02f)
                /* 不描边：胶囊靠 RowBg 的填充差（深色）/ cardShadow（浅色）定边，
                   和全站卡片同一套语言，见 DESIGN-SYSTEM 6 */
                .cardShadow(CircleShape, 10.dp)
                .background(if (f) C.HiBg else C.RowBg, CircleShape)
                .padding(start = 14.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(Icons.ChevLeft, 16.dp, if (f) C.HiFg else C.Fg)
            Spacer(Modifier.width(9.dp))
            T(str(R.string.back), 13.5.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** 子页左上角的返回：统一贴在 (0,0)，44 高，与详情页 chrome 对齐。
 *  刚进页面时先不可聚焦，把首帧的自动焦点让给内容首项；160ms 后再允许聚焦（不会反抢） */
@Composable
private fun BoxScope.SubBack(onBack: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(160); armed = true }
    Box(
        Modifier.at(0, 0).height(44.dp)
            .focusProperties { canFocus = armed },
    ) { BackPill(onBack) }
}

/** 一级页（分类 / 我的应用）的页头：顶栏在 4..52，页头贴在 72，只有标题 + 副标，
 *  右侧可选按键提示。没有返回钮——这两个页面由顶栏导航直达。 */
@Composable
private fun BoxScope.PageHead(
    title: String,
    sub: String,
    hintKey: String? = null,
    hint: String? = null,
) {
    Box(Modifier.at(0, 72).width(1152.dp).height(42.dp)) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.Bottom) {
            T(title, 23.sp, weight = FontWeight.Bold, tight = true)
            Spacer(Modifier.width(12.dp))
            T(sub, 13.sp, Modifier.padding(bottom = 4.dp), color = C.Fg3, maxLines = 1)
        }
        if (hintKey != null && hint != null) {
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp)).background(C.RowBg)
                        .border(1.dp, C.Line, RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) { T(hintKey, 12.sp, color = C.Fg2, weight = FontWeight.SemiBold) }
                Spacer(Modifier.width(7.dp))
                T(hint, 12.sp, color = C.Fg3)
            }
        }
    }
}

/** 子页页头：左上「‹ 返回」+ 紧随其后的标题 / 副标。页头只占 0..44 一条。
 *  不在右上挂按键提示：返回靠左上胶囊，键盘 ESC 静默可用。
 *  焦点语义同 SubBack：进页面先不可聚焦，160ms 后才可聚焦，首帧焦点仍归内容首项。
 *  位置是绝对坐标，所以各页把它放在组合顺序最后调用即可（和 SubBack 一致）。 */
@Composable
private fun BoxScope.SubHead(
    title: String,
    sub: String,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(160); armed = true }
    Row(
        Modifier.at(0, 0).width(1152.dp).height(44.dp)
            .focusProperties { canFocus = armed },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackPill(onBack)
        Spacer(Modifier.width(16.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            T(title, 23.sp, weight = FontWeight.Bold, tight = true)
            Spacer(Modifier.width(12.dp))
            T(sub, 13.sp, Modifier.padding(bottom = 3.dp), color = C.Fg3, maxLines = 1)
        }
        Spacer(Modifier.width(16.dp))
        /* 右端插槽：分类页把货架胶囊和标签入口放这里，与标题同一行，不额外占纵向空间。
           **必须用 weight 给出「剩余宽度」的约束** —— 直接丢进 Row 的子项拿到的是整行
           1152，内容一超宽就会把左边标题挤掉、自己在右边缘被裁掉（上一版就是这样把
           「标签 28」裁成「标签 2」）。这里按剩余空间测量，内部再决定谁滚动。 */
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { trailing?.invoke() }
    }
}

/** 标题区的小圆点分隔符 */
@Composable
private fun DetailDot() {
    Box(Modifier.padding(horizontal = 9.dp).size(3.dp).background(C.Fg3.copy(alpha = 0.55f), CircleShape))
}

/** 标签：27 高、圆角 8、11px */
@Composable
private fun DetailTag(text: String, key: Boolean = false, dot: Color? = null) {
    Row(
        Modifier.height(27.dp).clip(RoundedCornerShape(8.dp))
            .background(if (key) C.Fg.copy(alpha = 0.07f) else C.RowBg)
            .border(1.dp, if (key) Color.Transparent else C.Line, RoundedCornerShape(8.dp))
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(6.dp).background(dot, CircleShape))
            Spacer(Modifier.width(7.dp))
        }
        T(text, 12.sp, color = if (key) C.Fg2 else C.Fg2, weight = FontWeight.Medium, maxLines = 1)
    }
}

/** 时间线一行：左侧圆点 + 连接线，最新一版带绿点与「N 天前」 */
@Composable
private fun TimelineRow(
    r: Release,
    now: Boolean,
    last: Boolean,
    total: Int,
    short: String = r.tag,
    /** 这一版就是电视上装着的那一版 */
    mine: Boolean = false,
    latest: Boolean = now,
    /** 非空 = 可点，OK 弹「更新说明」 */
    onPick: (() -> Unit)? = null,
) {
    val ok = okColor()
    /* 第二版（2026-12-17 用户：样式不好看）：
       - 上一版聚焦时整行刷成 HiBg 白条，在深色页面上像一块补丁，时间轴的点和竖线也被盖住断开；
       - 现在时间轴列在高亮之外、竖线逐行上下两段拼接，整条轴从头到尾连续不断；
       - 聚焦只给右侧内容加一层淡底 + 细描边，右端浮出一枚小胶囊「查看说明 ›」，
         轻量、和页面其它卡片的焦点语言一致；
       - 「共 N 个版本」挪到区块标题行，最后一行不再挂额外文字 */
    val line = C.Fg3.copy(alpha = 0.30f)
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(14.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            /* 上半段（第一行没有）+ 下半段（最后一行没有），每行各画一半，拼起来就是一整条 */
            Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.width(1.5.dp).weight(1f).background(if (now) Color.Transparent else line))
                Box(Modifier.width(1.5.dp).weight(1f).background(if (last) Color.Transparent else line))
            }
            if (now) Box(Modifier.size(18.dp).background(ok.copy(alpha = 0.18f), CircleShape))
            Box(
                Modifier.size(if (now) 10.dp else 8.dp)
                    .background(if (now) ok else C.Wall, CircleShape)
                    .border(if (now) 0.dp else 1.5.dp, if (now) Color.Transparent else C.Fg3, CircleShape),
            )
        }
        Spacer(Modifier.width(10.dp))
        val content: @Composable (Boolean) -> Unit = { f ->
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier.fillMaxSize().clip(shape)
                    .background(if (f) C.Fg.copy(alpha = if (C.dark) 0.09f else 0.05f) else Color.Transparent)
                    .border(1.dp, if (f) C.Fg.copy(alpha = 0.28f) else Color.Transparent, shape)
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T(
                    short, 13.5.sp, Modifier.width(78.dp),
                    color = if (now || f) C.Fg else C.Fg2,
                    weight = if (now) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1,
                )
                T(Fmt.shortDate(r.date), 12.5.sp, color = C.Fg3, maxLines = 1)
                if (now) {
                    Spacer(Modifier.width(10.dp))
                    VerBadge(str(R.string.detail_now, daysSince(r.date)), ok)
                }
                if (mine) {
                    Spacer(Modifier.width(6.dp))
                    VerBadge(str(R.string.ver_installed), C.Fg2, outline = true)
                }
                Spacer(Modifier.weight(1f))
                if (f && onPick != null) Row(
                    Modifier.height(24.dp).clip(CircleShape).background(C.HiBg).padding(start = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T(
                        str(R.string.old_install), 11.5.sp,
                        color = C.HiFg, weight = FontWeight.SemiBold, maxLines = 1,
                    )
                    Spacer(Modifier.width(2.dp))
                    Ico(Icons.ChevRight, 12.dp, C.HiFg)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 2.dp)) {
            if (onPick != null) Focusable(onPick, Modifier.fillMaxSize()) { f -> content(f) }
            else content(false)
        }
    }
}

/** 更新说明弹窗（只看说明，不带安装）：版本号 + 日期 + 正文（可滚动）+「关闭」。
 *  正文由详情页先取好传进来（DirectCheck.notesOf，进程内缓存） */
private sealed class NoteLine {
    data class Heading(val text: String) : NoteLine()
    data class Bullet(val text: String) : NoteLine()
    data class Para(val text: String) : NoteLine()
}

/** 把 DirectCheck.notesOf 拍平的纯文本还原出「标题 / 列表项 / 段落」三种行。
 *  \u0001 前缀是 htmlToText 给原 <h1-6> 打的标记；"• " 前缀是原 <li>。
 *  连续的普通行合并成一个段落，避免英文长句被原始换行拆成一堆孤零零的短行。 */
private fun parseNotes(raw: String): List<NoteLine> {
    val out = ArrayList<NoteLine>()
    val para = StringBuilder()
    fun flush() {
        if (para.isNotEmpty()) { out.add(NoteLine.Para(para.toString().trim())); para.clear() }
    }
    for (line in raw.lines()) {
        val t = line.trim()
        when {
            t.isEmpty() -> flush()
            t.startsWith("\u0001") -> { flush(); out.add(NoteLine.Heading(t.removePrefix("\u0001").trim())) }
            t.startsWith("• ") -> { flush(); out.add(NoteLine.Bullet(t.removePrefix("• ").trim())) }
            else -> { if (para.isNotEmpty()) para.append(' '); para.append(t) }
        }
    }
    flush()
    return out.filter { it !is NoteLine.Para || it.text.isNotBlank() }
}

@Composable
private fun ReleaseNotesSheet(
    app: App,
    r: Release,
    notes: String?,
    failed: Boolean,
    onDismiss: () -> Unit,
) {
    val url = app.art.icon
    val raw = art(url, 128)
    val icon = remember(raw) { raw?.let { trimIcon(it) } }
    /* 头部小图改横幅（2026-12-18 用户要求）：和列表/详情页同一个取图优先级——
       有横幅就显示横幅（16:9，更有辨识度，不再是和详情页顶部大图、列表卡片不一样的方图标）。
       没有横幅的应用（目录里约九成只有图标）保留原来的「方形图标 + 取色渐变底」兜底，
       不强行把图标塞进横幅框里变形拉伸。 */
    val bannerBmp = art(app.art.banner, 480)
    val hueOrNull = remember(icon) { iconHueOrNull(icon) }
    val hue = remember(hueOrNull, app.id) {
        hueOrNull ?: ICON_FALLBACK_HUES[Math.floorMod(app.id.hashCode(), ICON_FALLBACK_HUES.size)]
    }
    val dark = C.dark
    /* 头部小图标底色：和 NameCard/AppIcon 同一套取色相逻辑，弹窗配色跟着应用本身走，
       而不是整个弹窗统一用一个和内容无关的紫色卡片壳 */
    val headTop = hsv(hue, if (dark) 0.55f else 0.32f, if (dark) 0.42f else 1f)
    val headBottom = hsv(hue, if (dark) 0.46f else 0.18f, if (dark) 0.22f else 0.95f)
    val lines = remember(notes) { notes?.let { parseNotes(it) } ?: emptyList() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val sc = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * sc, 1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    /* 遮罩调淡+换成径向渐变：纯黑 65% 平铺太硬，边缘透一点底层页面出来，
                       视觉上和「我的应用」操作面板的柔化方向一致 */
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xCC000000), Color(0xB3000000)),
                                radius = 1600f,
                            ),
                        ),
                    )
                    Column(
                        Modifier.width(720.dp).heightIn(max = 600.dp)
                            .cardShadow(RoundedCornerShape(22.dp), 34.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(C.Card)
                            .padding(bottom = 24.dp),
                    ) {
                        /* 头部：应用自己的取色渐变 + 图标，标题从纯文字「更新说明」升级成
                           「图标 + 应用名 + 版本胶囊」，一眼看出这是谁的更新说明 */
                        Box(
                            Modifier.fillMaxWidth().height(92.dp)
                                .background(Brush.linearGradient(listOf(headTop, headBottom))),
                        ) {
                            Row(
                                Modifier.fillMaxSize().padding(horizontal = 28.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (bannerBmp != null) {
                                    /* 横幅按 16:9 铺在 68dp 高的圆角框里（约 121dp 宽），
                                       和列表卡片、详情页顶部大图同一套取图逻辑，不再单独画一套取色渐变底 */
                                    Box(
                                        Modifier.height(68.dp).aspectRatio(16f / 9f)
                                            .clip(RoundedCornerShape(12.dp)),
                                    ) { BannerArt(bannerBmp, Modifier.fillMaxSize()) }
                                } else {
                                    Box(
                                        Modifier.size(52.dp).clip(RoundedCornerShape(14.dp))
                                            .background(Color.White.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (icon != null) FitIcon(icon, 52.dp, fill = 0.92f)
                                    }
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    AppTitle(
                                        app, 17.sp, weight = FontWeight.Bold, tight = true, maxLines = 1,
                                        color = Color.White,
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        VerBadge(shortVer(r.tag), Color.White, outline = true)
                                        Spacer(Modifier.width(8.dp))
                                        T(Fmt.date(r.date), 12.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1)
                                    }
                                }
                                T(
                                    str(R.string.notes_title), 13.sp, maxLines = 1,
                                    color = Color.White.copy(alpha = 0.6f), weight = FontWeight.Medium,
                                )
                            }
                        }

                        /* 正文：整块可聚焦，焦点在它上面时上下键滚动；滚到头再按下才去「关闭」。
                           标题/列表项/段落分层渲染，不再是一截截同样字号堆在一起的纯文本 */
                        val scroll = rememberScrollState()
                        val scope = rememberCoroutineScope()
                        val bodyReq = remember { FocusRequester() }
                        LaunchedEffect(Unit) { delay(120); runCatching { bodyReq.requestFocus() } }
                        Box(
                            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp, max = 390.dp)
                                .padding(horizontal = 28.dp, vertical = 20.dp)
                                .focusRequester(bodyReq)
                                .onPreviewKeyEvent { e ->
                                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (e.key) {
                                        Key.DirectionDown -> if (scroll.value < scroll.maxValue) {
                                            scope.launch { scroll.animateScrollBy(160f) }; true
                                        } else false
                                        Key.DirectionUp -> if (scroll.value > 0) {
                                            scope.launch { scroll.animateScrollBy(-160f) }; true
                                        } else false
                                        else -> false
                                    }
                                }
                                .focusable()
                                .verticalScroll(scroll),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                when {
                                    failed -> T(str(R.string.notes_failed), 13.5.sp, color = C.Fg3, line = 1.5f)
                                    notes == null -> T(str(R.string.notes_loading), 13.5.sp, color = C.Fg3)
                                    notes.isBlank() -> T(str(R.string.notes_empty), 13.5.sp, color = C.Fg3, line = 1.5f)
                                    else -> lines.forEachIndexed { idx, ln ->
                                        if (idx > 0) Spacer(Modifier.height(if (ln is NoteLine.Heading) 14.dp else 7.dp))
                                        when (ln) {
                                            is NoteLine.Heading -> T(
                                                ln.text, 15.5.sp, weight = FontWeight.Bold, tight = true,
                                                color = C.Fg, line = 1.3f,
                                            )
                                            is NoteLine.Bullet -> Row(Modifier.fillMaxWidth()) {
                                                Box(
                                                    Modifier.padding(top = 7.dp).size(5.dp)
                                                        .clip(CircleShape).background(headTop),
                                                )
                                                Spacer(Modifier.width(10.dp))
                                                T(
                                                    ln.text, 13.5.sp, color = C.Fg2, line = 1.5f,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            is NoteLine.Para -> T(
                                                ln.text, 13.5.sp, color = C.Fg2, line = 1.55f,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Box(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
                            GhostBtn(str(R.string.held_close), Icons.Close, height = 44.dp) { onDismiss() }
                        }
                    }
                }
            }
        }
    }
}

/** 时间轴行内的小徽标：浅底 + 同色字 */
@Composable
private fun VerBadge(text: String, color: Color, outline: Boolean = false) {
    val sh = RoundedCornerShape(6.dp)
    Box(
        Modifier.height(19.dp).clip(sh)
            .background(if (outline) Color.Transparent else color.copy(alpha = 0.14f))
            .border(1.dp, if (outline) color.copy(alpha = 0.45f) else Color.Transparent, sh)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) { T(text, 11.sp, color = color, weight = FontWeight.SemiBold, maxLines = 1) }
}

/** 右栏主按钮：66 高、圆角 16、白底黑字，右侧带版本号 */
@Composable
private fun DetailCta(
    text: String,
    version: String,
    icon: ImageVector,
    progress: Float?,
    installing: Boolean = false,
    /** dead 等不可安装场景：整键灰化、点击无效（2026-12-31；图标用 Block 禁止符） */
    enabled: Boolean = true,
    requester: FocusRequester?,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.45f
    Focusable(onClick, requester = requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(66.dp).ring(f, 16.dp, 1.008f)
                .background(C.BtnBg.copy(alpha = if (enabled) 1f else 0.35f), RoundedCornerShape(16.dp))
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(22.dp).background(C.BtnFg.copy(alpha = alpha), CircleShape), contentAlignment = Alignment.Center) {
                when {
                    /* 安装中没有百分比（PackageInstaller 不回传），转圈才看得出在动 */
                    installing -> Spinner(C.BtnBg, 15.dp, 2.2.dp)
                    progress != null -> Ring(progress, C.BtnBg, C.BtnFg.copy(alpha = 0.3f), 14.dp)
                    else -> Ico(icon, 12.dp, C.BtnBg)
                }
            }
            Spacer(Modifier.width(12.dp))
            T(text, 15.5.sp, color = C.BtnFg.copy(alpha = alpha), weight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.weight(1f))
            if (version.isNotEmpty()) T(version, 12.sp, color = C.BtnFg.copy(alpha = alpha * 0.6f), maxLines = 1)
        }
    }
}

/** 事实项：无卡片壳，只有标签 + 值 */
@Composable
private fun Fact(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(vertical = 7.dp)) {
        T(label, 12.sp, color = C.Fg3, maxLines = 1)
        T(value, 14.sp, Modifier.padding(top = 5.dp), weight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 推荐行：64×36 横幅 + 名称/副标 + 箭头，聚焦变白底 */
@Composable
private fun MoreRow(a: App, onOpen: () -> Unit) {
    val b = art(a.art.banner, 320)
    val detail = detailEdges(a)
    val edges = remember(b, detail) { b?.let(::edgeColors) ?: detail ?: (C.BlurBase to C.BlurBase) }
    val apk = remember(a.id) { pickApk(a) }
    Focusable(onOpen) { f ->
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().height(54.dp).ring(f, 12.dp, 1.005f)
                    .background(if (f) C.HiBg else Color.Transparent, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(64.dp, 36.dp).clip(tileShape(36.dp))
                        .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
                    contentAlignment = Alignment.Center,
                ) {
                    if (b != null) {
                        Image(
                            b, null, Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                        )
                    } else if (artLoading(a.art.banner, b)) {
                        SkeletonTile(Modifier.fillMaxSize(), edges)
                    } else NameCard(a, detail)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    AppTitle(
                        a, 13.sp, color = if (f) C.HiFg else C.Fg,
                        weight = FontWeight.SemiBold, maxLines = 1,
                    )
                    T(
                        roomName(a.room) + " · " + Fmt.mb(apk.size) + " · " + Fmt.stars(a.stars) + " ★",
                        12.sp, color = if (f) C.HiFg.copy(alpha = 0.58f) else C.Fg3, maxLines = 1,
                    )
                }
                Ico(Icons.ChevRight, 15.dp, if (f) C.HiFg else C.Fg3)
            }
            /* 分隔线与行内容同宽（行有 10dp 内边距），否则线比内容两头各长出一截 */
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                    .height(1.dp).background(C.Line),
            )
        }
    }
}

private fun okColor() = if (C.dark) Color(0xFF6FCF9B) else Color(0xFF2E8B62)

/** 显示用的短版本号：取开头的「v1.2.3(.4)」，丢掉构建号 / 提交哈希 / 渠道后缀。
 *  `1.1.0.r1241.e916647f.release` → `1.1.0`；`v2.18.1-beta` → `v2.18.1`；没有数字时原样截到 14 字 */
private fun shortVer(v: String): String {
    val m = Regex("^[vV]?\\d+(\\.\\d+){0,3}").find(v.trim())?.value
    return m ?: v.trim().take(14)
}

/** 同分类优先，凑满 3 个推荐 */
private fun moreOf(a: App, n: Int = 3): List<App> {
    /* 用预先分好的分类列表：同分类直接取，不够再从全目录（按星标）补，补到 n 就停 */
    val same = appsOfRoom(a.room).filter { it.id != a.id }
    if (same.size >= n) return same.take(n)
    val out = ArrayList<App>(n).apply { addAll(same) }
    for (x in Catalog.visible.asSequence().sortedByDescending { it.stars }) {
        if (out.size >= n) break
        if (x.room != a.room && x.id != a.id) out += x
    }
    return out
}

private fun daysApart(from: String, to: String): Long? = Dates.daysBetween(from.take(10), to.take(10))

private fun daysSince(date: String): Int =
    Dates.daysBetween(date.take(10), Dates.today())?.toInt()?.coerceAtLeast(0) ?: 0

/** 发布节奏：近几个版本的平均间隔 */
private fun cadence(rels: List<Release>): String {
    if (rels.size < 2) return str(R.string.detail_single)
    val span = daysApart(rels.last().date, rels.first().date) ?: return str(R.string.detail_single)
    val avg = (span / (rels.size - 1)).toInt().coerceAtLeast(1)
    return if (avg < 45) str(R.string.detail_cadence_days, avg)
    else str(R.string.detail_cadence_months, (avg / 30).coerceAtLeast(1))
}

/** 「3 分钟前」这类相对时间：电视上比绝对时间戳更好判断数据新不新 */
private fun agoText(ms: Long): String {
    val d = System.currentTimeMillis() - ms
    return when {
        d < 60_000L -> str(R.string.ago_now)
        d < 3_600_000L -> str(R.string.ago_min, (d / 60_000L).toInt())
        d < 86_400_000L -> str(R.string.ago_hour, (d / 3_600_000L).toInt())
        else -> str(R.string.ago_day, (d / 86_400_000L).toInt())
    }
}

/* ---------------- 设置 ---------------- */
private fun installModeLabel(mode: Int) = when (mode) {
    Prefs.INSTALL_NATIVE -> R.string.install_native
    Prefs.INSTALL_ROOT -> R.string.install_root
    Prefs.INSTALL_SHIZUKU -> R.string.install_shizuku
    Prefs.INSTALL_DHIZUKU -> R.string.install_dhizuku
    else -> R.string.install_auto
}

private fun linkOfMode(mode: Int): ElevatedLink = when (mode) {
    Prefs.INSTALL_ROOT -> ElevatedLink.ROOT
    Prefs.INSTALL_SHIZUKU -> ElevatedLink.SHIZUKU
    else -> ElevatedLink.DHIZUKU
}

/** 循环到下一个可用安装方式；这台电视上没有的通道直接跳过（在 IO 线程调） */
private fun nextInstallMode(ctx: Context): Pair<Int, String?> {
    val order = intArrayOf(
        Prefs.INSTALL_AUTO, Prefs.INSTALL_NATIVE, Prefs.INSTALL_ROOT,
        Prefs.INSTALL_SHIZUKU, Prefs.INSTALL_DHIZUKU,
    )
    val start = order.indexOf(Prefs.installMode).coerceAtLeast(0)
    var lastAbsent: String? = null
    for (step in 1..order.size) {
        val candidate = order[(start + step) % order.size]
        if (candidate == Prefs.INSTALL_AUTO || candidate == Prefs.INSTALL_NATIVE) return candidate to null
        val link = linkOfMode(candidate)
        when (ElevatedInstall.state(ctx, link, force = true)) {
            LinkState.READY -> return candidate to null
            LinkState.DENIED -> {
                ElevatedInstall.ask(ctx, link)
                return candidate to null
            }
            LinkState.ABSENT -> lastAbsent = ElevatedInstall.label(link)
        }
    }
    return Prefs.INSTALL_AUTO to lastAbsent?.let { str(R.string.toast_install_absent, it) }
}

@Composable
private fun BoxScope.SettingsScreen(
    toast: (String) -> Unit,
    onAbout: () -> Unit,
    onBack: () -> Unit,
    handoff: FocusHandoff,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick = Device.tick + Device.ready * 100_000
    var cacheTick by remember { mutableIntStateOf(0) }
    val cache = remember(cacheTick, tick) { Device.cacheBytes(ctx) }
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
    /* 「恢复默认」要先确认：它连界面语言一起还原，遥控器上一下误按就得重新找语言设置 */
    var confirmReset by remember { mutableStateOf(false) }
    var pickTheme by remember { mutableStateOf(false) }
    /* 语言选择走弹层：语言表见 Langs，加语言只需往表里追加一行。
       langBack 只负责「关闭后把焦点还回这一行」，首次组合时不该抢焦点。
       */
    var pickLang by remember { mutableStateOf(false) }
    var langBack by remember { mutableStateOf(false) }
    val langReq = remember { FocusRequester() }
    LaunchedEffect(pickLang) {
        if (!pickLang && langBack) { delay(80); runCatching { langReq.requestFocus() } }
    }
    /* 主题弹窗关闭后，焦点回到「外观主题」那一行 */
    val themeReq = remember { FocusRequester() }
    var themeBack by remember { mutableStateOf(false) }
    LaunchedEffect(pickTheme) {
        if (!pickTheme && themeBack) { delay(120); runCatching { themeReq.requestFocus() } }
    }
    /* 首次进入设置页：初始焦点落在第一行（原来由这一行直接挂 handoff.target，现在它要接「从主题页回来」） */
    LaunchedEffect(Unit) { delay(160); runCatching { if (!themeBack) themeReq.requestFocus() } }
    /* 主题选择：弹窗，一列「图形 + 文字」的选项（2026-12-17 又改回弹窗；整页子页那版用户不要） */
    if (pickTheme) ThemeDialog(onDismiss = { pickTheme = false })
    if (confirmReset) JobDialog(
        title = str(R.string.reset_title),
        body = str(R.string.reset_body),
        note = null,
        primary = str(R.string.reset_yes),
        onPrimary = {
            Prefs.useTheme(0); Prefs.useLang(0); Prefs.useSource(Prefs.SOURCE_AUTO)
            Prefs.useSilentUpdate(true); Prefs.useInstallMode(Prefs.INSTALL_AUTO)
            confirmReset = false
            toast(str(R.string.toast_reset))
        },
        secondary = str(R.string.held_close),
        onSecondary = { confirmReset = false },
        onDismiss = { confirmReset = false },
    )

    if (pickLang) LangPickerDialog(
        current = Prefs.lang,
        onDismiss = { pickLang = false },
        onPick = { i ->
            Prefs.useLang(i)
            toast(str(R.string.toast_lang, Langs.label(i)))
            pickLang = false
        },
    )


    /* 下载源：三档。副标题必须写「当前实际走哪条」——自动档的结果取决于系统语言，
       只写「自动」的话用户不知道现在到底有没有走镜像。点整行循环切换（与外观主题同一套手势）。 */
    val srcLabels = listOf(
        str(R.string.source_auto), str(R.string.source_github), str(R.string.source_mirror),
    )
    /* 行高比原来抬了一档（整行 60 / 半行 64）：原来 10 个条目挤到 660，摘掉两个摆设开关以后
       多出的纵向空间分给行高，遥控器上焦点更好落，副标也放得下 12sp；
       8 个条目总高（含间距）乘 at() 的 0.75 缩放后要留在 540dp 屏内，底行不能被裁。 */
    Column(Modifier.at(0, 96).width(1152.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        /* 外观主题：按一下进入主题选择页（移动即预览、OK 应用），见 ThemePage */
        SetRow(
            title = str(R.string.set_theme),
            sub = str(R.string.set_theme_sub),
            height = 60.dp,
            requester = themeReq,
            control = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        str(themeName(Prefs.theme)),
                        13.sp, color = if (it) C.HiFg else C.Fg2, weight = FontWeight.Medium, maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    Chev()
                }
            },
            onClick = { themeBack = true; pickTheme = true },
        )
        SetRow(
            title = str(R.string.set_language),
            sub = str(R.string.set_language_sub),
            height = 60.dp,
            requester = langReq,
            control = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        Langs.label(Prefs.lang), 13.sp,
                        color = if (it) C.HiFg else C.Fg2, weight = FontWeight.Medium, maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    Chev()
                }
            },
            onClick = { langBack = true; pickLang = true },
        )
        /* 两列行有个坑：从满宽行按 DOWN 时，左右两列的中心到它等距，Compose 的焦点搜索
           一路走右列 —— 左列（「关于」「下载缓存」）等于按不到，用户遥控器上就是「这行打不开」。
           所以「下载源」「应用目录」两行都用 focusProperties 显式把 DOWN 指到左列；
           左列纵向是对齐的，进了左列就能一路走到底（想切右边按 RIGHT）。 */
        val cacheReq = remember { FocusRequester() }
        val aboutReq = remember { FocusRequester() }
        val installReq = remember { FocusRequester() }
        SetRow(
            title = str(R.string.set_mirror),
            /* 从整行往下按，落到下一行。几何焦点在「整行 → 两格」这一步会选右边那格，
               遥控器用户的预期是先左后右，所以显式指过去 */
            modifier = if (Prefs.silentSupported) Modifier else Modifier.focusProperties { down = aboutReq },
            sub = when (Prefs.source) {
                Prefs.SOURCE_GITHUB -> str(R.string.set_source_github_sub)
                Prefs.SOURCE_MIRROR -> str(R.string.set_source_mirror_sub)
                else -> str(
                    R.string.set_source_auto_sub,
                    str(if (Mirror.usingMirror()) R.string.src_mirror else R.string.src_direct),
                )
            },
            height = 60.dp,
            control = {
                Seg(labels = srcLabels, active = Prefs.source, fg = if (it) C.HiFg else C.Fg)
            },
            onClick = {
                val next = (Prefs.source + 1) % srcLabels.size
                Prefs.useSource(next)
                toast(str(R.string.toast_source, srcLabels[next]))
            },
        )
        /* 静默更新开关（Android 12+ 才有）：开 = 更新已装的应用时不弹系统确认框，关 = 每次都确认。
           低版本系统仍显示这一行，但开关恒关、整行禁用（不可聚焦、按下无反应），副标说明需要 Android 12+。
           这一行是整行宽，从上面「下载源」按 DOWN 会落到这里（禁用时落到「关于」），再往下走回两列的「关于」。 */
        SetRow(
            modifier = Modifier.focusProperties { down = installReq },
            title = str(R.string.set_silent),
            sub = str(
                when {
                    !Prefs.silentSupported -> R.string.set_silent_unsupported
                    Prefs.silentUpdate -> R.string.set_silent_on
                    else -> R.string.set_silent_off
                },
            ),
            height = 60.dp,
            enabled = Prefs.silentSupported,
            control = { Switch(Prefs.silentUpdate, it) },
            onClick = {
                val next = !Prefs.silentUpdate
                Prefs.useSilentUpdate(next)
                toast(str(if (next) R.string.toast_silent_on else R.string.toast_silent_off))
            },
        )
        /* 特权安装通道（issue #3）：点整行在可用通道间循环，跳过这台电视没有的通道。
           副标写「自动实际走哪条 / 显式通道是否就绪」，不让人猜。 */
        SetRow(
            modifier = Modifier.focusProperties { down = aboutReq },
            title = str(R.string.set_install_method),
            sub = ElevatedInstall.summary(ctx),
            height = 60.dp,
            requester = installReq,
            control = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        str(installModeLabel(Prefs.installMode)), 13.sp,
                        color = if (it) C.HiFg else C.Fg2, weight = FontWeight.Medium, maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    Chev()
                }
            },
            onClick = {
                /* Root 探测要起 su 进程，放 IO 线程，别卡住遥控器点击 */
                scope.launch {
                    val (next, warn) = withContext(Dispatchers.IO) { nextInstallMode(ctx) }
                    Prefs.useInstallMode(next)
                    toast(warn ?: str(R.string.toast_install_mode, str(installModeLabel(next))))
                }
            },
        )
        /* 2026-12-15：去掉「显示 VPN 与网络工具」开关，目录里的 VPN / 网络工具应用一律显示，
           不再提供内容偏好开关（此前「隐藏 IPTV 与串流应用」等已删，见 DECISIONS.md §24）。 */
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            /* 关于（原在底部左列）：和「检查更新」并排 */
            SetRow(
                title = str(R.string.set_about),
                sub = str(R.string.set_about_sub, version),
                modifier = Modifier.weight(1f),
                height = 64.dp,
                requester = aboutReq,
                control = { Chev() },
                onClick = onAbout,
            )
            /* 自更新：索引里的 self 段就是 OpenAPK TV 自己的最新 Release。
               进度直接读 Installer.jobs（SnapshotStateMap，写入即触发重组），不需要另立状态。
               没有新版时点这一行 = 立刻强制联网检查一次（绕过 ETag），再根据结果决定提示。 */
            val selfRel = UpdateIndex.self
            /* debug 包（app.openapk.debug）不能装正式版 APK 自更新：包名不同会被系统拒，
               这里直接不让它提示/触发；正式包行为不变。 */
            val selfHasNew = !BuildConfig.DEBUG && selfRel != null && UpdateIndex.selfNewer()
            val selfJob = Installer.jobs[Installer.SELF_ID]
            SetRow(
                title = when {
                    selfHasNew -> str(R.string.set_check_new, selfRel.tag)
                    else -> str(R.string.set_check)
                },
                sub = when {
                    UpdateIndex.checking -> str(R.string.set_check_checking)
                    selfJob is Job.Downloading ->
                        /* 索引缺 size 时 total=0，fraction 恒为 0：这时候别写「0%」，
                           那读起来像「没开始下载」，其实正在下。只报状态不报百分比。 */
                        if (selfJob.total > 0) str(R.string.set_check_dl, (selfJob.fraction * 100).toInt())
                        else str(R.string.set_check_dl_unknown)
                    selfJob == Job.Installing -> str(R.string.set_check_install)
                    selfJob is Job.Failed -> str(R.string.set_check_failed, selfJob.message)
                    selfHasNew -> str(R.string.set_check_new_sub, Fmt.mb(selfRel.apk?.size ?: 0L))
                    UpdateIndex.lastCheckOk == false -> str(R.string.set_check_retry)
                    /* checkedAt 只在「本进程真的同步成功过」时置位。为 0 说明这台机器
                       从没成功拉到过索引（首装 / 一直没网），别写成「今天已检查」。 */
                    UpdateIndex.checkedAt > 0L -> str(R.string.set_check_sub, version)
                    else -> str(R.string.set_check_version, version)
                },
                modifier = Modifier.weight(1f),
                height = 64.dp,
                /* 下载给环、安装给转圈：这一行原来只有一行文字，安装阶段看不出在动。
                   进行中改成 X：点这一行就是取消，和详情页的取消键同一语义。 */
                control = {
                    when {
                        selfJob != null && Installer.busy(Installer.SELF_ID) -> Ico(Icons.Close, 14.dp, C.Fg2)
                        selfJob == Job.Installing -> Spinner(C.Fg2, 16.dp)
                        selfJob is Job.Downloading ->
                            Ring(selfJob.fraction, C.Fg2, C.Fg2.copy(alpha = 0.2f), 16.dp)
                        else -> Chev()
                    }
                },
                onClick = {
                    /* 自更新在途时，这一行改作「取消」——否则点它没有反应（busy 会挡掉） */
                    if (selfJob != null && Installer.busy(Installer.SELF_ID)) {
                        Installer.cancel(Installer.SELF_ID)
                    } else {
                        val apk = selfRel?.apk
                        when {
                            UpdateIndex.checking -> Unit
                            selfHasNew && apk != null -> Installer.startSelfUpdate(ctx, apk)
                            selfHasNew -> toast(str(R.string.err_generic))
                            else -> scope.launch {
                                val ok = UpdateIndex.checkNow()
                                val tag = UpdateIndex.self?.tag
                                toast(
                                    when {
                                        !ok -> str(R.string.err_generic)
                                        !BuildConfig.DEBUG && UpdateIndex.selfNewer() && tag != null ->
                                            str(R.string.set_check_new, tag)
                                        else -> str(R.string.toast_uptodate, version)
                                    }
                                )
                            }
                        }
                    }
                },
            )
        }
        /* 目录同步：和「检查更新」是两条独立链路 —— 那个换的是 App 自身，
           这个换的是目录数据（新收录、补的图、版本号）。故意分开显示，
           否则用户看到「已是最新版」会以为目录也一起是最新的。
           点击时顺带直查已装应用更新（服务端索引对沉寂应用最多退避 7 天），
           补上服务端漏检的版本 —— 手动点一次目录，两件事一起做；
           行内文案仍只反映目录状态，直查结果另用 toast 提示。 */
        val catState = CatalogIndex.state
        val catAt = CatalogIndex.checkedAt
        SetRow(
            title = str(R.string.set_catalog),
            sub = when {
                !CatalogIndex.enabled -> str(R.string.set_catalog_off)
                catState == CatalogIndex.State.CHECKING -> str(R.string.set_catalog_checking)
                catAt > 0L -> str(R.string.set_catalog_ok, agoText(catAt))
                catState == CatalogIndex.State.FAILED -> str(R.string.set_catalog_failed)
                else -> str(R.string.set_catalog_never)
            },
            /* 整行 DOWN 显式落到下面两列的左格「下载缓存」（否则焦点搜索会走右列） */
            modifier = Modifier.focusProperties { down = cacheReq },
            height = 64.dp,
            control = {
                if (catState == CatalogIndex.State.CHECKING || DirectCheck.checking) Spinner(C.Fg2, 16.dp)
                else Chev()
            },
            onClick = {
                /* 目录同步只被目录自身在途挡住；直查在途时也允许点 —— DirectCheck.run 会取消
                   在途自动轮并立刻自己重查，不能像以前那样整行点击吞掉（自动轮一跑十几秒，
                   用户以为按钮坏了）。 */
                if (catState != CatalogIndex.State.CHECKING) scope.launch {
                    /* 目录同步和直查互相独立：并发跑，别让慢的目录同步把已装应用的检查
                       一直堵在后面（目录可能跑遍几个候选的 15s/30s 超时，直查早就能出结果） */
                    val cat = async { CatalogIndex.refresh(0) }
                    val apps = installedApps(ctx)
                    val r = DirectCheck.run(ctx, apps.map { it.first }, force = true)
                    cat.await()
                    toast(
                        when (CatalogIndex.state) {
                            CatalogIndex.State.UPDATED -> str(R.string.toast_catalog_updated)
                            CatalogIndex.State.UP_TO_DATE -> str(R.string.toast_catalog_done)
                            else -> str(R.string.toast_catalog_fail)
                        }
                    )
                    /* 第二项报「这台机器当前可更新的总数」，不是本次才新合并的条数：
                       服务端索引已经收录了的更新，直查不会再 merge 一遍，报新合并数会显示 0。 */
                    if (r.asked > 0 && r.failed == r.asked) {
                        toast(str(R.string.set_check_apps_failed, r.asked))
                    } else {
                        val updatable = apps.count { (a, i) -> UpdateIndex.needsInstall(a, i) }
                        toast(str(R.string.set_check_apps_result, r.asked, updatable))
                    }
                }
            },
        )
        /* 下载缓存 + 恢复默认设置并排两列。下载缓存原在第一组左列，和「关于」互换。
           从应用目录满宽行 DOWN 会走右列「恢复默认设置」，左列「下载缓存」按不到 ——
           已在应用目录行用 down = cacheReq 显式指到左列。 */
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            SetRow(
                title = str(R.string.set_cache),
                sub = str(R.string.set_cache_sub, Fmt.mb(cache)),
                modifier = Modifier.weight(1f),
                height = 64.dp,
                requester = cacheReq,
                control = { Chev() },
                onClick = { Device.clearCache(ctx); cacheTick++; toast(str(R.string.toast_cleared, Fmt.mb(cache))) },
            )
            SetRow(
                title = str(R.string.set_reset),
                sub = null,
                modifier = Modifier.weight(1f),
                height = 64.dp,
                control = { T(str(R.string.set_reset_sub), 12.sp, color = C.Fg3) },
                onClick = { confirmReset = true },
            )
        }
    }

    SubHead(
        title = str(R.string.settings_title),
        sub = str(R.string.settings_sub),
        onBack = onBack,
    )
}

/* ---------------- 关于 ---------------- */
/** AOSP TV 固件里的浏览器桩：响应 VIEW https，但打开后只会说「没有浏览器」。 */
private const val TV_BROWSER_STUB = "com.android.tv.frameworkpackagestubs"

/**
 * 独立的关于页（设置 → 关于）。二级页，页头与设置页同一套（左上返回胶囊 + 标题）。
 *
 * 三段纵向结构：品牌 masthead（96..192）→ 2×3 信息格（216..524）→ 许可与致谢小字（556..）。
 * 信息格只放「一句话能说完、且用户会想确认」的东西：目录规模、版本、许可、上游、
 * 仓库地址、设备 —— 太长的叙述交给底部小字，格子里塞满就变成一堵墙。
 *
 * 整页只有「项目仓库」可聚焦：电视上没有剪贴板，给一个入口直接调系统浏览器；
 * 没装浏览器时 Intent 会抛 ActivityNotFoundException，转成 toast，不要静默失败。
 */
@Composable
private fun BoxScope.AboutScreen(toast: (String) -> Unit, onBack: () -> Unit, handoff: FocusHandoff) {
    val ctx = LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    val total = remember { Fmt.count(Catalog.apps.size) }
    val cats = remember { Fmt.count(Catalog.apps.map { it.group }.distinct().size) }
    val device = "${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} " +
        "(API ${android.os.Build.VERSION.SDK_INT})"

    /* 品牌块：彩色标识必须走 Brand()，Ico() 的 tint 会把壳和笑脸染成同一个颜色 */
    Row(
        Modifier.at(0, 96).width(1152.dp).height(96.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Brand(84.dp)
        Spacer(Modifier.width(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            T(str(R.string.app_name), 32.sp, weight = FontWeight.Bold, tight = true)
            T(str(R.string.about_tagline), 12.5.sp, color = C.Fg3, maxLines = 1)
        }
    }

    Column(Modifier.at(0, 216).width(1152.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            InfoCell(
                str(R.string.about_cat), str(R.string.about_cat_value, total, cats),
                Modifier.weight(1f),
            )
            InfoCell(
                str(R.string.about_build), str(R.string.about_build_value, version),
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            InfoCell(
                str(R.string.about_license), str(R.string.about_license_value),
                Modifier.weight(1f),
            )
            InfoCell(
                str(R.string.about_source), str(R.string.about_source_value),
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            InfoCell(
                str(R.string.about_repo), str(R.string.about_repo_value),
                Modifier.weight(1f), requester = handoff.target, arrow = true,
            ) {
                /* 先问系统有没有浏览器再 startActivity：电视多半没装，
                   直接 start 的话系统会先弹一句「您没有可执行此操作的应用」，
                   语气生硬且不在我们的文案体系里。宁可自己先判断。
                   Android TV 固件里有个 frameworkpackagestubs.BrowserStub 也会响应
                   VIEW https（它就是个「我没有浏览器」的桩），要把它排除掉，
                   否则判断永远为真、还是落到系统提示。 */
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(str(R.string.about_repo_url)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val can = ctx.packageManager
                    .queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
                    .any { it.activityInfo.packageName != TV_BROWSER_STUB }
                if (!can || runCatching { ctx.startActivity(view) }.isFailure) {
                    toast(str(R.string.about_no_browser))
                }
            }
            InfoCell(str(R.string.about_device), device, Modifier.weight(1f))
        }
    }

    /* 许可与出处：这是 GPL 衍生版必须留在应用内的声明之一，别因为「小字不好看」删掉 */
    Column(Modifier.at(0, 556).width(1152.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T(str(R.string.about_help), 12.sp, color = C.Fg3, maxLines = 3)
        T(str(R.string.about_credits), 12.sp, color = C.Fg3.copy(alpha = 0.78f), maxLines = 3)
    }

    SubHead(
        title = str(R.string.set_about),
        sub = str(R.string.about_build_value, version),
        onBack = onBack,
    )
}

/**
 * 关于页的信息格：小标 + 值。不描边，与全站卡片同一套语言。
 * 只有传了 [onClick] 才包 Focusable —— 纯展示格子不进焦点链，
 * 否则用户按方向键会在几个死格子之间来回跳。
 */
@Composable
private fun InfoCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    arrow: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    val body: @Composable (Boolean) -> Unit = { f ->
        Row(
            Modifier.fillMaxWidth().height(92.dp).ring(f, 16.dp, 1.012f)
                .background(if (f) C.HiBg else C.RowBg, shape)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                T(
                    label, 12.sp,
                    color = (if (f) C.HiFg else C.Fg3), weight = FontWeight.Medium, maxLines = 1,
                )
                T(
                    value, 14.sp,
                    color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1,
                )
            }
            if (arrow) {
                Spacer(Modifier.width(10.dp))
                T("›", 15.sp, color = if (f) C.HiFg.copy(alpha = 0.6f) else C.Fg3)
            }
        }
    }
    if (onClick == null) Box(modifier) { body(false) }
    else Focusable(onClick, modifier, requester) { f -> body(f) }
}

/**
 * 语言选择弹层。用 Dialog 而不是页面内浮层：它的窗口天然把焦点关在里面，
 * 返回键也由系统转成 onDismissRequest，不用自己写焦点陷阱。
 * 列表是数据驱动的（[Langs]），语言再多也只是多几行，可滚动。
 */
@Composable
private fun LangPickerDialog(current: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        /* 弹层是独立窗口，设计坐标系不会自动继承，这里按 1280×720 重新算一遍比例 */
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val s = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * s, 1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().background(Color(0xA6000000)))

                    Column(
                        Modifier.width(560.dp)
                            .cardShadow(RoundedCornerShape(22.dp), 34.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(C.Card)
                            .padding(vertical = 18.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 22.dp)) {
                            T(str(R.string.set_language), 18.sp, weight = FontWeight.Bold, tight = true)
                            Spacer(Modifier.height(4.dp))
                            T(str(R.string.lang_picker_sub, Langs.all.size), 12.sp, color = C.Fg3)
                        }
                        Spacer(Modifier.height(12.dp))

                        /* 按 Langs.picker 显示（跟随系统 + 13 语，顺序 ≠ 存储下标），两处用同一个列表：
                           reqs 按显示位置建，比较和回写用的是真实下标 */
                        val reqs = remember { Langs.picker.map { FocusRequester() } }
                        LaunchedEffect(Unit) {
                            delay(90)
                            runCatching { reqs.getOrNull(Langs.picker.indexOf(current))?.requestFocus() }
                        }
                        LazyColumn(
                            /* 14 项（跟随系统 + 13 语）一屏放得下，不留滚动条。
                               行高 40dp×14 加 13 道 2dp 间距 = 586dp；上限必须把间距算进去，
                               否则 LazyColumn 会按行高总和截断、最后一项露出半截。加页头约 90dp 共约 676dp */
                            Modifier.fillMaxWidth().heightIn(max = (14 * 40 + 13 * 2).dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(Langs.picker) { pos, i ->
                                LangRow(
                                    label = Langs.label(i),
                                    checked = i == current,
                                    requester = reqs[pos],
                                ) { onPick(i) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 弹层里的一行语言。行内反色示焦（不挂外扩焦点环：LazyColumn 会裁边，环会被切平） */
@Composable
private fun LangRow(
    label: String,
    checked: Boolean,
    requester: FocusRequester,
    onClick: () -> Unit,
) {
    Focusable(onClick, Modifier.fillMaxWidth(), requester = requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(40.dp)
                .background(if (f) C.HiBg else Color.Transparent, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(
                label, 14.sp,
                color = if (f) C.HiFg else C.Fg,
                weight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            if (checked) Ico(Icons.Check, 15.dp, if (f) C.HiFg else C.Fg2)
        }
    }
}

@Composable
private fun SetRow(
    title: String,
    sub: String?,
    modifier: Modifier = Modifier,
    height: Dp = 62.dp,
    requester: FocusRequester? = null,
    enabled: Boolean = true,
    control: @Composable (focused: Boolean) -> Unit,
    onClick: () -> Unit,
) {
    /* 禁用态：保留占位但不可聚焦、不可点击，整行压暗（开关保持关闭），D-pad 直接跳过这一行 */
    if (!enabled) {
        Row(
            modifier.fillMaxWidth().height(height)
                .background(C.RowBg, RoundedCornerShape(15.dp))
                .padding(horizontal = 15.dp).alpha(0.42f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T(title, 14.sp, color = C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                if (sub != null) T(sub, 12.sp, color = C.Fg, maxLines = 1)
            }
            Spacer(Modifier.width(10.dp))
            control(false)
        }
        return
    }
    Focusable(onClick, modifier, requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(height).ring(f, 15.dp, 1.012f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(15.dp))
                .padding(horizontal = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T(title, 14.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                if (sub != null) {
                    T(sub, 12.sp, color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.58f), maxLines = 1)
                }
            }
            Spacer(Modifier.width(10.dp))
            control(f)
        }
    }
}

/** Android（Material 3）规格的开关：轨道 52×32，滑块关闭 16dp / 开启 24dp，
 *  关闭态 = 2dp 描边 + 灰滑块，开启态 = 实心绿轨道 + 白滑块，尺寸与位移都做 180ms 过渡。
 *  f 是所在行的聚焦态：聚焦时行底翻成 HiBg，关闭态的描边和灰滑块必须跟着翻色，否则会看不见。 */
@Composable
private fun Switch(on: Boolean, f: Boolean = false) {
    val thumb by animateDpAsState(if (on) 24.dp else 16.dp, tween(180), label = "thumb")
    val shift by animateDpAsState(if (on) 24.dp else 8.dp, tween(180), label = "shift")
    val track by animateColorAsState(if (on) C.SwitchOn else Color.Transparent, tween(180), label = "track")
    val edge = if (on) Color.Transparent else if (f) C.HiFg.copy(alpha = 0.45f) else C.Fg3
    val knob = if (on) Color.White else if (f) C.HiFg.copy(alpha = 0.72f) else C.Fg3
    Box(
        Modifier.size(52.dp, 32.dp).clip(CircleShape)
            .background(track).border(2.dp, edge, CircleShape),
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).offset(x = shift)
                .size(thumb).background(knob, CircleShape),
        )
    }
}

/**
 * 「改用国内镜像？」询问框。触发条件只有一处：[Prefs.noteSystemLanguage] 发现系统语言刚变成
 * 简体中文、而当前并没有在走镜像。
 *
 * 与语言弹层同一套做法：Dialog 自己的窗口把焦点关在里面，BACK 由系统转成 onDismissRequest，
 * 不用手写焦点陷阱；坐标系也是独立窗口，得按 1280×720 重算一遍比例。
 * 默认焦点落在「改为国内镜像」——简中系统 + 直连 GitHub 是唯一会走到这里的组合，推荐项就是它。
 */
@Composable
private fun MirrorAskDialog(onSwitch: () -> Unit, onKeep: () -> Unit) {
    Dialog(onDismissRequest = onKeep, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val s = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * s, 1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().background(Color(0xA6000000)))

                    Column(
                        Modifier.width(600.dp)
                            .cardShadow(RoundedCornerShape(22.dp), 34.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(C.Card)
                            .padding(horizontal = 26.dp, vertical = 26.dp),
                    ) {
                        T(str(R.string.ask_mirror_title), 20.sp, weight = FontWeight.Bold, tight = true)
                        Spacer(Modifier.height(10.dp))
                        T(str(R.string.ask_mirror_body), 12.5.sp, color = C.Fg2, line = 1.6f)
                        Spacer(Modifier.height(10.dp))
                        T(str(R.string.ask_mirror_note), 12.sp, color = C.Fg3, line = 1.5f)
                        Spacer(Modifier.height(24.dp))

                        val yes = remember { FocusRequester() }
                        val no = remember { FocusRequester() }
                        LaunchedEffect(Unit) { delay(120); runCatching { yes.requestFocus() } }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            DarkBtn(
                                str(R.string.ask_mirror_yes), Modifier.weight(1f),
                                requester = yes, dot = false, onClick = onSwitch,
                            )
                            GhostBtn(
                                str(R.string.ask_mirror_no), null,
                                modifier = Modifier.weight(1f), height = 46.dp,
                                requester = no, onClick = onKeep,
                            )
                        }
                    }
                }
            }
        }
    }
}

/* 任务被拦下或失败时的说明弹层：解释「为什么装不上」，并给出可执行的下一步。
   跟 MirrorAskDialog 同构：遥控器方向键可达，默认焦点落在主操作上。 */
@Composable
private fun JobDialog(
    title: String,
    body: String,
    note: String?,
    primary: String,
    onPrimary: () -> Unit,
    secondary: String?,
    onSecondary: (() -> Unit)?,
    onDismiss: () -> Unit,
    /* 冲突弹窗用：把「电视上现在装着的那一个」显示成缩略图 + 名字 */
    thumb: String? = null,
    thumbLabel: String? = null,
    /* 有破坏性主键时（卸载再装）默认落在「取消」上，别让用户顺手按了 OK 就把应用卸了 */
    focusSecondary: Boolean = false,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val s = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * s, 1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxSize().background(Color(0xA6000000)))

                    Column(
                        Modifier.width(720.dp)
                            .cardShadow(RoundedCornerShape(24.dp), 34.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(C.Card)
                            .padding(horizontal = 34.dp, vertical = 32.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(34.dp).background(C.Green.copy(alpha = 0.16f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { Ico(Icons.Shield, 17.dp, C.Green) }
                            Spacer(Modifier.width(13.dp))
                            T(title, 23.sp, weight = FontWeight.Bold, tight = true)
                        }
                        if (thumb != null) {
                            val bmp = art(thumb, 240)
                            Row(
                                Modifier.padding(top = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(104.dp, 59.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(C.Fg.copy(alpha = 0.07f)),
                                ) {
                                    if (bmp != null) {
                                        Image(
                                            bmp, null, Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop,
                                            filterQuality = FilterQuality.High,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(15.dp))
                                Column {
                                    T(str(R.string.conflict_installed), 12.5.sp, color = C.Fg3)
                                    Spacer(Modifier.height(4.dp))
                                    T(
                                        thumbLabel.orEmpty(), 18.sp, weight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                        T(body, 15.sp, color = C.Fg2, line = 1.8f)
                        if (note != null) {
                            Spacer(Modifier.height(14.dp))
                            T(note, 13.5.sp, color = C.Fg3, line = 1.7f)
                        }
                        Spacer(Modifier.height(30.dp))

                        val focus = remember { FocusRequester() }
                        val focusAlt = remember { FocusRequester() }
                        LaunchedEffect(Unit) {
                            delay(120)
                            runCatching { (if (focusSecondary) focusAlt else focus).requestFocus() }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            DarkBtn(
                                primary, Modifier.weight(1f),
                                requester = if (focusSecondary) null else focus, dot = false,
                                height = 52.dp, textSize = 14.5.sp, onClick = onPrimary,
                            )
                            if (secondary != null) GhostBtn(
                                secondary, null,
                                modifier = Modifier.weight(1f), height = 52.dp,
                                requester = if (focusSecondary) focusAlt else null,
                                onClick = { onSecondary?.invoke() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 主题下标 → 名称 / 一句用途。0（跟随电视）按系统日夜落到深 / 浅 */
private fun themeName(t: Int): Int = when (t) {
    1 -> R.string.tp_light
    3 -> R.string.tp_warm
    4 -> R.string.tp_midnight
    5 -> R.string.tp_forest
    6 -> R.string.tp_graphite
    7 -> R.string.tp_paper
    else -> R.string.tp_dark
}

private fun themeSub(t: Int): Int = when (t) {
    1 -> R.string.tp_light_sub
    3 -> R.string.tp_warm_sub
    4 -> R.string.tp_midnight_sub
    5 -> R.string.tp_forest_sub
    6 -> R.string.tp_graphite_sub
    7 -> R.string.tp_paper_sub
    else -> R.string.tp_dark_sub
}

/**
 * 主题选择弹窗（第三版）：宽面板 + 4 列网格，每张卡「大缩略图在上、名字在下」。
 *
 * 上一版是一列 7 行 + 两个分组小标题：面板又高又窄，缩略图只有 84×48，看不清；
 * 标题和空隙把它拉得很碎。现在：
 *   - 7 张卡排成 4 + 3 两行（末格留空），卡片是竖向的：缩略图 16:9 占满卡宽，名字 + 「当前」在下；
 *   - 不再分「深色系 / 浅色系」小标题：缩略图本身就看得出深浅，顺序仍是 深 → 浅；
 *   - 用途不挂在每张卡上，只在面板底部显示**当前聚焦那一套**的一句话，卡片更干净；
 *   - 上下左右都能走：遥控器在 2 行 4 列里横向、纵向移动。
 * 焦点移到哪张，整个界面立刻切成那套主题；OK 应用，返回键还原成打开前的主题。
 */
@Composable
private fun ThemeDialog(onDismiss: () -> Unit) {
    val before = remember { Prefs.theme }
    val now = before.let { if (it == 0) (if (Prefs.systemDark) 2 else 1) else it }
    val order = listOf(2, 3, 4, 5, 6, 1, 7)
    val reqs = remember { order.associateWith { FocusRequester() } }
    LaunchedEffect(Unit) { delay(100); runCatching { reqs[now]?.requestFocus() } }
    /* 当前聚焦的主题：卡片的 onFocus 会同步改 Prefs.theme，这里读它来显示底部说明 */
    val shown = Prefs.theme.let { if (it == 0) now else it }
    Dialog(
        onDismissRequest = { Prefs.useTheme(before); onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val sc = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * sc, 1f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    /* 压暗层比语言弹窗淡：背景要能看出主题在变 */
                    Box(Modifier.fillMaxSize().background(Color(0x66000000)))
                    Column(
                        Modifier.width(880.dp)
                            .cardShadow(RoundedCornerShape(24.dp), 34.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(C.Card)
                            .padding(horizontal = 28.dp, vertical = 24.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            T(str(R.string.theme_pick), 20.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
                            Spacer(Modifier.weight(1f))
                            T(str(R.string.theme_pick_sub), 12.sp, color = C.Fg3, maxLines = 1)
                        }
                        Spacer(Modifier.height(18.dp))
                        order.chunked(4).forEachIndexed { ri, row ->
                            if (ri > 0) Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                row.forEach { t ->
                                    ThemeCard(
                                        t, selected = Prefs.theme == t || (Prefs.theme == 0 && now == t),
                                        current = now == t, req = reqs.getValue(t), modifier = Modifier.weight(1f),
                                    ) { Prefs.useTheme(t); onDismiss() }
                                }
                                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Line))
                        Spacer(Modifier.height(14.dp))
                        /* 底部：聚焦那套的用途，一行 */
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(str(themeName(shown)), 14.sp, weight = FontWeight.Bold, maxLines = 1)
                            Spacer(Modifier.width(10.dp))
                            T(str(themeSub(shown)), 13.sp, color = C.Fg2, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** 一张主题卡：16:9 缩略图占满卡宽（用该主题自己的色值画，聚焦时外圈一道环），下面名字 + 「当前」。
 *  卡片本身不画底色：缩略图就是卡，名字直接落在面板上，整体更轻 */
@Composable
private fun ThemeCard(
    theme: Int,
    selected: Boolean,
    current: Boolean,
    req: FocusRequester,
    modifier: Modifier = Modifier,
    onPick: () -> Unit,
) {
    Focusable(onPick, modifier, requester = req, onFocus = { Prefs.useTheme(theme) }) { f ->
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).ring(f, 14.dp, 1.03f)) {
                ThemeThumb(theme, Modifier.fillMaxSize())
                if (selected) Box(
                    Modifier.align(Alignment.TopEnd).padding(7.dp).size(20.dp).clip(CircleShape).background(Color.White),
                    contentAlignment = Alignment.Center,
                ) { Ico(Icons.Check, 12.dp, Color(0xFF101620)) }
            }
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(
                    str(themeName(theme)), 13.5.sp,
                    color = if (f) C.Fg else C.Fg2,
                    weight = if (f || selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                )
                if (current) {
                    Spacer(Modifier.width(7.dp))
                    VerBadge(str(R.string.tp_current), C.Fg2, outline = true)
                }
            }
        }
    }
}

/** 首页缩略（16:9，尺寸由调用方定）：该主题的墙色 + 色雾 + 主推色块 + 右栏两条 + 底部一排卡片。
 *  只用 [C.pal] 的色值，不读当前主题，所以七行并排能看出区别 */
@Composable
private fun ThemeThumb(theme: Int, modifier: Modifier = Modifier.size(84.dp, 48.dp)) {
    val pal = C.pal(theme)
    val wall = Color(pal.wall); val card = Color(pal.card); val fg = Color(pal.fg); val tint = Color(pal.preview)
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.clip(shape).background(wall).border(1.dp, fg.copy(alpha = 0.16f), shape),
    ) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    listOf(tint.copy(alpha = (if (pal.dark) 0.45f else 0.30f) * pal.haze.coerceAtMost(1.1f)), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(0f, 0f), radius = 260f,
                ),
            ),
        )
        Column(Modifier.fillMaxSize().padding(9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    Modifier.weight(1.5f).fillMaxHeight().clip(RoundedCornerShape(7.dp))
                        .background(Brush.horizontalGradient(listOf(lerp(tint, Color.Black, 0.45f), tint))),
                )
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(3) { Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(4.dp)).background(card)) }
                }
            }
            Row(Modifier.fillMaxWidth().height(14.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(4) { Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(card)) }
            }
        }
    }
}

@Composable
private fun Seg(labels: List<String>, active: Int, fg: Color) {
    Row(
        Modifier.clip(RoundedCornerShape(11.dp)).background(Color(0x29808080)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val on = i == active
            Box(
                Modifier.height(24.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (on) Color(0x47808080) else Color.Transparent)
                    .padding(horizontal = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                T(
                    label, 12.sp, color = fg.copy(alpha = if (on) 1f else 0.6f),
                    weight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun Chev() {
    T("›", 13.sp, color = C.Fg3)
}

/* ---------------- 通用按钮 ---------------- */
@Composable
private fun DarkBtn(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    progress: Float? = null,
    requester: FocusRequester? = null,
    /** 左侧那个深色圆底座（放图标或进度环）。纯文字按钮（弹窗里的确认键）传 false，否则是个空点 */
    dot: Boolean = true,
    height: androidx.compose.ui.unit.Dp = 46.dp,
    textSize: androidx.compose.ui.unit.TextUnit = 13.sp,
    onClick: () -> Unit,
) {
    /* 禁用时不进焦点链、按了也不响应。以前只是把文字调淡，焦点照样能落上来、OK 照样跑 onClick ——
       「更新全部 · 0 款」点一下就提示「已加入 0 个更新任务」 */
    Focusable({ if (enabled) onClick() }, modifier.focusProperties { canFocus = enabled }, requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(height).ring(f, 13.dp, 1.01f)
                .background(
                    when {
                        f -> C.BtnBg.copy(alpha = 0.92f)
                        enabled -> C.BtnBg
                        else -> C.BtnBg.copy(alpha = 0.38f)
                    },
                    RoundedCornerShape(13.dp),
                )
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dot) {
                Box(
                    Modifier.size(17.dp).background(if (enabled) C.BtnFg else C.BtnFg.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        progress != null -> Ring(progress, C.BtnBg, C.BtnFg.copy(alpha = 0.3f), 12.dp)
                        icon != null -> Ico(icon, 9.dp, C.BtnBg)
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            T(text, textSize, color = C.BtnFg.copy(alpha = if (enabled) 1f else 0.5f), weight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun GhostBtn(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    modifier: Modifier = Modifier,
    height: Dp = 40.dp,
    requester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    Focusable(onClick, modifier, requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(height).ring(f, 12.dp, 1.01f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(12.dp))
                .border(1.dp, if (f) C.HiBg else C.Line, RoundedCornerShape(12.dp)),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Ico(icon, 14.dp, if (f) C.HiFg else C.Fg2)
                Spacer(Modifier.width(7.dp))
            }
            T(text, 12.sp, color = if (f) C.HiFg else C.Fg2, weight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/* ---------------- 页头 / 提示 / toast ---------------- */
@Composable
private fun BoxScope.ToastHost(text: String?) {
    AnimatedVisibility(
        visible = text != null,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 2 },
    ) {
        Box(
            Modifier.padding(bottom = 14.dp).clip(CircleShape)
                .background(C.NavBg)
                .border(1.dp, Color(0x24FFFFFF), CircleShape)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            T(text ?: "", 12.sp, color = Color.White, maxLines = 1)
        }
    }
}

/* ============================================================
   绝对定位助手：面板内坐标（34 / 72 这种原型像素直接写）
   ============================================================ */
private fun Modifier.at(x: Int, y: Int): Modifier =
    this.offset(x = x.dp, y = y.dp)

private fun Modifier.at(x: Int, y: Dp): Modifier =
    this.offset(x = x.dp, y = y)

/* ============================================================
   图片：加载 / 蒙版 / 取色
   ============================================================ */
/** 一张卡要用的图（和卡片里 art() 的调用保持一致）：有横幅就横幅 480，没有才图标 192 */
private fun cardArt(a: App): Pair<String, Int>? =
    a.art.banner?.let { it to 480 } ?: a.art.icon?.let { it to 192 }

/**
 * 网格提前加载：盯着当前可见的最后一项，把后面 [ahead] 项的图提前下载 + 解码进内存。
 * 用户按方向键滚到时，图已经在 [Images] 的内存缓存里，art() 第一帧就能拿到，不再「空几秒再出图」。
 * 只看可见区的尾巴（不是整表），所以几百款的分类也只多做一两屏的事。
 */
@Composable
private fun <T> PrefetchGrid(state: LazyGridState, items: List<T>, ahead: Int = 16, art: (T) -> Pair<String, Int>?) {
    val lastVisible by remember(state) {
        derivedStateOf { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    }
    LaunchedEffect(lastVisible, items) {
        if (items.isEmpty()) return@LaunchedEffect
        val from = (lastVisible + 1).coerceAtLeast(0)
        val to = (from + ahead).coerceAtMost(items.size)
        if (from < to) Images.prefetch(items.subList(from, to).mapNotNull(art))
    }
}

@Composable
private fun <T> PrefetchRow(state: LazyListState, items: List<T>, ahead: Int = 8, art: (T) -> Pair<String, Int>?) {
    val lastVisible by remember(state) {
        derivedStateOf { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    }
    LaunchedEffect(lastVisible, items) {
        if (items.isEmpty()) return@LaunchedEffect
        val from = (lastVisible + 1).coerceAtLeast(0)
        val to = (from + ahead).coerceAtMost(items.size)
        if (from < to) Images.prefetch(items.subList(from, to).mapNotNull(art))
    }
}

@Composable
private fun art(url: String?, maxWidth: Int): ImageBitmap? {
    var bmp by remember(url, maxWidth) { mutableStateOf(url?.let { Images.cached(it, maxWidth) }) }
    LaunchedEffect(url, maxWidth) {
        if (bmp == null && url != null) bmp = Images.load(url, maxWidth)
    }
    return bmp
}

/**
 * 位图是否仍在加载中：有 URL、尚未确认坏图、但还没取到位图。
 * 要和「确实没图」分开——后者（URL 为空 / 已知坏图）该走彩色兜底卡 [NameCard]，
 * 只有真正加载中才铺骨架，避免图还没到就先闪一张鲜艳的彩色卡。
 * 读 Images.epoch 订阅坏图集合：加载失败时要能从骨架切回彩色兜底。
 */
@Composable
private fun artLoading(url: String?, bmp: ImageBitmap?): Boolean {
    val epoch = Images.epoch
    return remember(url, bmp, epoch) { url != null && !Images.knownBad(url) && bmp == null }
}

/**
 * 详情页图框的取色口径（见 [DetailScreen] 的 bigArt）：
 * shots 非空时 bigArt = banner；否则优先 featureGraphic（纯色占位无效），再退回 banner。
 * 用 32px 探测图算 [edgeColors]（与详情页 960px 图缩到 24×8 取左右 2 列的比例一致），
 * 这样加载中 / 缺图兜底也能提前拿到与详情页同款的边缘色，不再闪中性灰或图标色相。
 */
@Composable
private fun detailEdges(app: App): Pair<Color, Color>? {
    val url = if (app.art.shots.isEmpty() && !app.art.feature.isNullOrBlank()) app.art.feature else app.art.banner
    val tiny = art(url, 32)
    val bmp = remember(tiny) { tiny?.let { if (blankArt(it)) null else it } }
    return remember(bmp) { bmp?.let(::edgeColors) }
}

/**
 * 图片加载中的骨架底：中性低饱和渐变，三套主题各有令牌，明暗接近不会显色时跳一下。
 * 传入 [edges] 时改用与详情页图框同款的水平取色渐变，图到位后不跳色。
 * 特意不用呼吸动画——一屏几十张卡跑 infiniteRepeatable 会持续重组，软渲染电视上代价太高。
 */
@Composable
private fun SkeletonTile(modifier: Modifier = Modifier, edges: Pair<Color, Color>? = null) {
    Box(
        modifier.background(
            if (edges != null) Brush.horizontalGradient(listOf(edges.first, edges.second))
            else Brush.linearGradient(listOf(C.TileBase, C.BlurBase)),
        ),
    )
}

@Composable
private fun MaskedArt(bmp: ImageBitmap, maskStart: Float, maskEnd: Float) {
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        colorStops = arrayOf(
                            0f to Color.Transparent,
                            maskStart to Color.Transparent,
                            (maskStart + 0.054f) to Color.Black,
                            (maskEnd - 0.054f) to Color.Black,
                            maskEnd to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.High)
    }
}

/**
 * 详情页大图区的截图条：等高、按原宽高比定宽。
 *
 * 为什么不做成缩略图网格：截图的价值全在像素，压到 100dp 高就只剩色块；
 * 也不能统一裁成 16:9 —— 多数 fastlane `phoneScreenshots` 是 9:16 竖图，硬裁会把内容切掉。
 *
 * 两种排法，按「铺满宽度后还剩多高」自动切换：
 *  - 1–3 张：整组居中铺满（现在 3 张 16:9 缩到约 127dp 高，正好填满这条带子）；
 *  - 4 张以上：铺满宽度只剩 95dp，图上的字全糊了，于是改成满高 + 横向滚动。
 * 两张竖图并排时也不会被压扁，宽度由原图比例决定。
 *
 * 每张都能聚焦（焦点环贴边画在格子上），OK 键打开全屏大图 —— 格子在电视上
 * 始终只有 180dp 高，真正的细节只能靠放大看。横向滚动时焦点走到屏幕外，
 * 由 BringIntoViewRequester 把这一格滚进来，不用用户自己找。
 *
 * 还没解码完的先按 16:9 占位，避免整组从 0 宽跳到最终宽度。占位块带呼吸动画，
 * 否则一张 2.4 MB 的截图下载十几秒，用户看到的就是几块「死」灰块，和白屏没区别。
 * 取不到的图（404 / 代理错误页）直接不占槽位，别留一块永久空盒。
 */
@Composable
private fun ShotStrip(urls: List<String>, firstRequester: FocusRequester? = null) {
    /* epoch：坏图集合变动时 +1，这里读一次就能在某个 URL 被判死时重新过滤 */
    val epoch = Images.epoch
    val live = remember(urls, epoch) { urls.filterNot { Images.knownBad(it) } }
    if (live.isEmpty()) return

    val bmps = live.map { art(it, 720) }
    val pending = bmps.any { it == null }
    /* 全部到齐后不再跑动画（否则整组 60fps 重组），只留一个静态的浅色底 */
    val pulse = if (pending) {
        val t = rememberInfiniteTransition(label = "shot-loading")
        t.animateFloat(
            0.06f, 0.20f,
            infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
            label = "shot-loading-alpha",
        ).value
    } else 0f

    /* 点开的序号挂在条带里：`live` 会因为坏图实时变短，放在详情页会把序号带歪 */
    var zoom by remember(live) { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val gap = 12.dp
        /* 留 10dp：焦点环外沿是「2dp 间隔 + 7dp 光晕」，正好能画在带子里不被圆角裁掉 */
        val pad = 10.dp
        val ratios = bmps.map { b -> b?.let { it.width.toFloat() / it.height } ?: (16f / 9f) }
        val availW = maxWidth - pad * 2 - gap * (live.size - 1)
        val availH = maxHeight - pad * 2
        val fitH = minOf(availH, availW / ratios.sum())
        /* 0.62 是实测的临界：4 张 16:9 铺满只有 0.52，3 张是 0.69 */
        val scrolls = fitH < availH * 0.62f
        val h = if (scrolls) availH else fitH

        if (scrolls) {
            val state = rememberScrollState()
            val bring = remember(live) { live.map { BringIntoViewRequester() } }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(state).padding(horizontal = pad),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                live.forEachIndexed { i, url ->
                    ShotCell(
                        bmp = bmps[i], w = h * ratios[i], h = h, pulse = pulse,
                        onClick = { zoom = i },
                        bring = bring[i],
                        requester = if (i == 0) firstRequester else null,
                        onScrollIntoView = {
                            scope.launch { runCatching { bring[i].bringIntoView() } }
                        },
                    )
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                live.forEachIndexed { i, url ->
                    ShotCell(
                        bmp = bmps[i], w = h * ratios[i], h = h, pulse = pulse,
                        onClick = { zoom = i },
                        requester = if (i == 0) firstRequester else null,
                    )
                }
            }
        }
    }

    zoom?.let { i ->
        ShotViewer(
            urls = live,
            start = i,
            onIndex = { zoom = it },
            onClose = { zoom = null },
        )
    }
}

/** 截图条里的一格：焦点时可被 OK 键点开，加载中给呼吸占位 */
@Composable
private fun ShotCell(
    bmp: ImageBitmap?,
    w: Dp,
    h: Dp,
    pulse: Float,
    onClick: () -> Unit,
    bring: BringIntoViewRequester? = null,
    requester: FocusRequester? = null,
    onScrollIntoView: () -> Unit = {},
) {
    Focusable(
        onClick,
        Modifier.width(w).height(h)
            .then(if (bring != null) Modifier.bringIntoViewRequester(bring) else Modifier),
        requester = requester,
        onFocus = onScrollIntoView,
    ) { f ->
        Box(
            Modifier.fillMaxSize()
                .ring(f, 10.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (bmp == null) Color.White.copy(alpha = 0.05f + pulse)
                    else Color(0x33808080)
                ),
        ) {
            /* 槽位是按原图比例算出来的，Fit 不会留边也不会裁；用 Crop 在图尺寸
               与 catalog 记录有微小偏差时会切掉一两个像素，违反「整图不裁切」（AGENTS 第 5 条） */
            if (bmp != null) Image(
                bmp, null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
            )
            /* 「按 OK 全屏」提示：只在聚焦的那张上出现，压在右下角，深色半透明底任何截图上都看得清 */
            if (f && bmp != null) Row(
                Modifier.align(Alignment.BottomEnd).padding(8.dp).height(24.dp)
                    .clip(CircleShape).background(Color(0xB30A0D13)).padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ico(Icons.Search, 11.dp, Color.White)
                Spacer(Modifier.width(5.dp))
                T(str(R.string.shot_zoom), 11.sp, color = Color.White, weight = FontWeight.SemiBold, maxLines = 1)
            }
            /* 焦点环遇上截图会失效：浅色主题下 C.Ring 是近黑，压在画面里等于没画。
               这里画「白带 + 内侧深线」两条：深色截图上白带看得见，浅色截图上紧挨着的
               深线看得见，两种底色总有一条兜住。
               不按图片平均亮度二选一：一张截图里明暗都有，取个均值再和阈值比，
               很容易把深色卡片风格的截图判成「亮」而画出深色边（真的踩过）。 */
            if (f) {
                Box(
                    Modifier.fillMaxSize().border(
                        3.dp, Color.White.copy(alpha = 0.96f), RoundedCornerShape(10.dp),
                    ),
                )
                Box(
                    Modifier.fillMaxSize().padding(3.dp).border(
                        1.dp, Color(0xB3060A10), RoundedCornerShape(7.dp),
                    ),
                )
            }
        }
    }
}

/**
 * 全屏看图：整块屏幕只剩这一张图，左右键换图，返回键关闭。
 *
 * 走 [Dialog] 独立窗口而不是在当前画布里叠一层：画布是 1280×720 的等比缩放框，
 * 叠在里面的「全屏」在手机上仍然被安全区裁着；Dialog 窗口满到物理屏幕，
 * 竖图（9:16）也能顶到上下边。
 *
 * 焦点挂在根节点上，左右键在预览阶段就被吃掉——否则 D-pad 会先把焦点
 * 挪到右上角关闭钮上，图就不跟着换了。
 */
@Composable
private fun ShotViewer(
    urls: List<String>,
    start: Int,
    onIndex: (Int) -> Unit,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val s = min(maxWidth.value / 1280f, maxHeight.value / 720f)
            CompositionLocalProvider(LocalDensity provides Density(d.density * s, 1f)) {
                val idx = start.coerceIn(0, urls.lastIndex)
                /* 大图单独解码一份 1280 宽的：缩略图是 720，放大到全屏就虚了 */
                val full = art(urls[idx], 1280)
                val bmp = full ?: art(urls[idx], 720)
                val req = remember { FocusRequester() }
                LaunchedEffect(Unit) { delay(90); runCatching { req.requestFocus() } }

                Box(
                    Modifier.fillMaxSize()
                        .background(Color(0xF2070A10))
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.DirectionLeft -> { if (idx > 0) onIndex(idx - 1); true }
                                Key.DirectionRight -> { if (idx < urls.lastIndex) onIndex(idx + 1); true }
                                else -> false
                            }
                        }
                        .focusRequester(req)
                        .focusable(),
                ) {
                    Box(
                        Modifier.fillMaxSize()
                            .padding(start = 84.dp, end = 84.dp, top = 30.dp, bottom = 62.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bmp != null) Image(
                            bmp, null, Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                        ) else Box(
                            Modifier.height(300.dp).width(533.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.06f)),
                        )
                    }

                    /* 两侧箭头：到头的那一边压暗，告诉用户没有下一张了。
                       只有一张时整组箭头都没意义，直接不画 */
                    if (urls.size > 1) {
                        Chevron(Alignment.CenterStart, Icons.ChevLeft, idx > 0)
                        Chevron(Alignment.CenterEnd, Icons.ChevRight, idx < urls.lastIndex)
                    }

                    Row(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        T(
                            str(R.string.shot_view_of, idx + 1, urls.size),
                            12.5.sp, color = Color.White, weight = FontWeight.SemiBold, maxLines = 1,
                        )
                        Box(Modifier.padding(horizontal = 10.dp).size(3.dp).background(C.Fg3, CircleShape))
                        T(
                            str(if (urls.size > 1) R.string.shot_view_hint else R.string.shot_view_close),
                            12.sp,
                            color = Color.White.copy(alpha = 0.55f), maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 看图页两侧的箭头：只是视觉提示，方向键本身由根节点接管 */
@Composable
private fun BoxScope.Chevron(align: Alignment, icon: ImageVector, on: Boolean) {
    val a by animateFloatAsState(if (on) 1f else 0.18f, tween(150), label = "chevron")
    Box(
        Modifier.align(align).padding(horizontal = 18.dp).size(40.dp)
            .background(Color.White.copy(alpha = 0.06f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Ico(icon, 17.dp, Color.White.copy(alpha = a)) }
}

/**
 * 无图标卡片里应用名的字号。
 *
 * 原来写的是 `宽 × 0.068`，在 177×100 的海报卡上只有 12sp，名字缩成一个小点。
 * 这里改成「从大到小试，直到确实放得下」：按卡片内宽估算单行能排几个字符，
 * 算出会折几行，再校验总行高没超过卡片。短名（Piik、Home）能撑满卡片，
 * 长名（Kodi HDR Edition）自动缩小折两行，两端都不溢出。
 *
 * 字符宽度用平均值估算：Geist 粗体约 0.60em，CJK 按 2 个拉丁字符宽计。
 * 另外单独校验「最长的那个单词」——它不能被折断，否则会吃省略号。
 */
private fun nameFontSize(name: String, w: Float, h: Float, maxLines: Int): Float {
    val n = name.length.coerceAtLeast(1)
    val cjk = name.count { it.code >= 0x2E80 }
    val em = n - cjk + cjk * 2f
    val longest = name.split(' ').maxOfOrNull { word ->
        val c = word.count { it.code >= 0x2E80 }
        (word.length - c + c * 2).toFloat()
    } ?: em
    val availW = w * 0.84f
    val availH = h * 0.78f
    var fs = minOf(w * 0.20f, h * 0.46f, 36f)
    while (fs > 8f) {
        val perLine = (availW / (fs * 0.60f)).coerceAtLeast(1f)
        val lines = kotlin.math.ceil(em / perLine).toInt().coerceAtLeast(1)
        if (lines <= maxLines && longest <= perLine && lines * fs * 1.26f <= availH) return fs
        fs -= 0.5f
    }
    return 8f
}

/**
 * 圆角半径按卡片短边取比例：参考图的圆角约等于短边的 25%，上限 28dp
 * 免得太大的横幅卡被圆成一粒胶囊。
 *
 * 聚焦环必须用同一份半径（`tileRadius`），否则环还是小圆角、卡是大圆角，两者对不上。
 */
private fun tileRadius(shortSide: Dp): Dp = (shortSide * 0.25f).coerceIn(8.dp, 28.dp)

private fun tileShape(shortSide: Dp): RoundedCornerShape = RoundedCornerShape(tileRadius(shortSide))

/**
 * 没有横幅时的兜底卡：从应用图标里取主色相，整块铺成同色系的柔和渐变底，
 * 让每张「只有图标」的卡片自带一种颜色，而不是统一的灰白块。
 *
 * 三态分开：[absent]（确实没图）保持彩色渐变 + 应用名；正在加载时先铺中性骨架，
 * 图到位再淡入彩色。只有"正在加载"这一态用骨架，不能把没图的也刷成灰块。
 */
@Composable
private fun NameCard(app: App, edges: Pair<Color, Color>? = null) {
    val url = app.art.icon
    val raw = art(url, 192)
    /* 三种状态必须分清：还在下 / 确实没有图 / 已就绪。
       只按 raw == null 判断会把「加载中」当成「没有图」，于是先闪一版文字再跳成图标 */
    val absent = remember(url, Images.epoch) { url == null || Images.knownBad(url) }
    val icon = remember(raw) { raw?.let { trimIcon(it) } }
    val hueOrNull = remember(icon) { iconHueOrNull(icon) }
    val neutral = icon != null && hueOrNull == null
    val hue = remember(hueOrNull, app.id) {
        hueOrNull ?: ICON_FALLBACK_HUES[Math.floorMod(app.id.hashCode(), ICON_FALLBACK_HUES.size)]
    }
    /* 单色图标（白线稿 / 深色方块）没有色相，用图标自己的均值做中性底，
       否则会出现「绿底黑方块」这种明显不搭的兜底卡 */
    val mean = remember(icon) { icon?.let { meanColor(it) } ?: C.TileBase }
    val dark = C.dark
    /* 图到位时淡入，避免硬切；这个 appear 同时驱动骨架色 → 彩色的过渡 */
    val appear by animateFloatAsState(if (icon != null) 1f else 0f, tween(180), label = "iconIn")

    /* 确实没图：彩色渐变 + 应用名。加载中：中性骨架底。到位：淡入彩色 */
    val colorTop = if (neutral) lerp(mean, if (dark) Color(0xFF16161A) else Color.White, if (dark) 0.42f else 0.82f)
    else hsv(hue, if (dark) 0.50f else 0.30f, if (dark) 0.38f else 1f)
    val colorBottom = if (neutral) lerp(mean, if (dark) Color.Black else Color.White, if (dark) 0.55f else 0.94f)
    else hsv(hue, if (dark) 0.40f else 0.15f, if (dark) 0.20f else 1f)
    /* 图标背后的柔光，避免大面积纯色看起来发平 */
    val glow = if (neutral) mean.copy(alpha = 0.22f)
    else hsv(hue, if (dark) 0.72f else 0.60f, if (dark) 0.62f else 1f).copy(alpha = 0.26f)
    /* 加载中停在骨架色；确实没图(absent)直接彩色；到位随 appear 淡入。
       absent 优先于 loading——坏图会被 knownBad 标掉，此时两个都是 true，要按彩色兜底算 */
    val tint = if (absent) 1f else appear
    val top = edges?.first ?: lerp(C.TileBase, colorTop, tint)
    val bottom = edges?.second ?: lerp(C.BlurBase, colorBottom, tint)

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.linearGradient(listOf(top, bottom))),
        contentAlignment = Alignment.Center,
    ) {
        /* 名字由外层布局负责（卡片下方、右侧或页面标题），这里只放图标 */
        val side = minOf(maxWidth * 0.40f, maxHeight * 0.58f).coerceIn(28.dp, 110.dp)

        when {
            icon != null -> Box(
                Modifier.size(side).drawBehind {
                    /* 柔光画出边界，但不占布局高度；跟着图标一起淡入 */
                    val r = size.minDimension * 0.92f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glow.copy(alpha = glow.alpha * appear), Color.Transparent),
                            center = center,
                            radius = r,
                        ),
                        radius = r,
                    )
                },
                contentAlignment = Alignment.Center,
            ) { FitIcon(icon, side, fill = 0.94f, modifier = Modifier.graphicsLayer { alpha = appear }) }

            absent -> {
                /* 确实没有图标：直接把应用名当主视觉排进去。
                   字号按可用宽高与名字长度算出来，小缩略图和大海报卡都不会缩小成一点 */
                val lines = if (maxHeight < 48.dp) 2 else 3
                /* 文字封面只写项目名：括号里的实际应用名是给标题/搜索用的辅助信息，
                   在封面里挤掉主名、把字号压小，且和右侧标题重复（2026-12-25 用户反馈） */
                T(
                    app.name,
                    nameFontSize(app.name, maxWidth.value, maxHeight.value, lines).sp,
                    modifier = Modifier.fillMaxWidth(0.86f),
                    color = if (dark) Color.White.copy(alpha = 0.94f) else C.Fg,
                    weight = FontWeight.Bold,
                    maxLines = lines,
                    tight = true,
                    align = TextAlign.Center,
                )
            }

            /* 还在下载：只留渐变底，什么都不画，等图来了淡入 */
        }
    }
}

/**
 * 图标主色相：按「饱和度 × 明度」加权做圆周平均，
 * 白底/透明边与近灰的描边因权重低会被自然忽略。
 * 没有图标、或图标本身就是灰阶时，用 id 散列从一组低饱和色相里挑一个，
 * 保证同一屏里不会出现一堆一模一样的蓝色块。
 */
private fun iconHue(b: ImageBitmap?, seed: String): Float =
    iconHueOrNull(b) ?: ICON_FALLBACK_HUES[Math.floorMod(seed.hashCode(), ICON_FALLBACK_HUES.size)]

/** 图标的主色相。**近灰/近黑的图标返回 null**——白线稿、深色单色图标没有色相可提，
 *  硬套一个随机色相会得到一张「绿底上摆着黑方块」的兜底卡，看起来像渲染错了。
 *  这类图标由调用方改用中性灰底（见 [NameCard]）。 */
private fun iconHueOrNull(b: ImageBitmap?): Float? {
    if (b == null) return null
    return runCatching {
        val n = 24
        val bm = Bitmap.createScaledBitmap(b.asAndroidBitmap(), n, n, true)
        val hsvArr = FloatArray(3)
        var hx = 0f
        var hy = 0f
        var w = 0f
        for (x in 0 until n) {
            for (y in 0 until n) {
                val p = bm.getPixel(x, y)
                if (((p ushr 24) and 0xFF) < 40) continue
                android.graphics.Color.colorToHSV(p, hsvArr)
                val s = hsvArr[1]
                val v = hsvArr[2]
                if (s < 0.20f || v < 0.14f) continue
                val k = s * v
                val rad = Math.toRadians(hsvArr[0].toDouble())
                hx += (Math.cos(rad) * k).toFloat()
                hy += (Math.sin(rad) * k).toFloat()
                w += k
            }
        }
        if (w < 0.6f) return@runCatching null
        var deg = Math.toDegrees(Math.atan2(hy.toDouble(), hx.toDouble())).toFloat()
        if (deg < 0f) deg += 360f
        deg
    }.getOrNull()
}

/** 图标取不到颜色时的候选色相：蓝、紫、青、绿、橙、玫红…避开荧光黄绿 */
private val ICON_FALLBACK_HUES = listOf(212f, 266f, 188f, 152f, 28f, 344f, 300f, 240f)

/** 行内缩略图的裁剪门槛：低于 16:9 的卡位门槛，行高只有 60dp，宽一点的图也宁可裁掉两边不留空 */
private const val ICON_CROP_AT = 1.3f

private fun hsv(h: Float, s: Float, v: Float): Color =
    Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f))))

/** 列表里统一用横幅（16:9）：方形图标在 60dp 行高里只有 34dp 见方，
 *  信息量比横幅差一截。没有横幅时才退回图标。
 *
 *  2026-12-18 改为委托给 [Cover]：取图、判断有没有横幅、衬底、内容全部交给它，
 *  这里只保留两个 AppIcon 独有的职责——按实际显示宽度动态选解码分辨率（Cover 不做这个，
 *  由调用方决定传多大的 width），以及外框的 16:9 尺寸和圆角。
 *  source 传 `banner ?: icon`、cropAt 传 [ICON_CROP_AT]：完整保留了「没有横幅、但图标本身
 *  是宽幅图也按横幅铺」这个边界行为，不是简单并入 Cover 默认值就了事。 */
@Composable
fun AppIcon(app: App, size: Dp, modifier: Modifier = Modifier) {
    val url = app.art.banner ?: app.art.icon
    val w = size * 16f / 9f
    /* 按实际显示宽度解码（2026-12-18）：以前不管多大都按 480 宽解，「我的应用」里 92dp 宽的缩略图
       也占 480 宽的位图。宽度取整到 160 / 240 / 320 / 480 四档，同一档的不同页面共用一份缓存 */
    val px = with(LocalDensity.current) { w.toPx() }.toInt()
    val bucket = when { px <= 160 -> 160; px <= 240 -> 240; px <= 320 -> 320; else -> 480 }
    Cover(
        app,
        modifier.size(w, size).clip(tileShape(size)),
        width = bucket,
        source = url,
        cropAt = ICON_CROP_AT,
    )
}

/**
 * 图标视觉归一化。
 *
 * 各个应用图标的源图留白差别极大：有的把图形画满 192×192，有的四周留了 20% 透明边
 * （自适应图标把前景缩在中间），有的干脆是白底中间一个小图形。
 * 直接 Fit 摆进同一个方框，就会「有的大有的小」。
 *
 * 这里先按外圈底色把多余的边裁掉（透明边 / 纯色底都认），再交给调用方 Fit 到统一方框，
 * 视觉重量就一致了。裁得太少（本来就是满幅）或裁得太狠（多半是误判）时保持原图。
 */
private val ICON_TRIM = android.util.LruCache<String, ImageBitmap>(120)

private fun trimIcon(b: ImageBitmap): ImageBitmap {
    val key = System.identityHashCode(b).toString() + "-" + b.width + "x" + b.height
    ICON_TRIM.get(key)?.let { return it }
    val out = runCatching { trimIconOnce(b) }.getOrDefault(b)
    ICON_TRIM.put(key, out)
    return out
}

private fun trimIconOnce(b: ImageBitmap): ImageBitmap {
    val bm = b.asAndroidBitmap()
    val w = bm.width
    val h = bm.height
    if (w < 8 || h < 8) return b
    val px = IntArray(w * h)
    bm.getPixels(px, 0, w, 0, 0, w, h)

    /* 外圈 5% 的底色：统计平均色，同时算透明的比例 */
    val band = (minOf(w, h) / 20).coerceAtLeast(1)
    var sr = 0L
    var sg = 0L
    var sb = 0L
    var opaque = 0
    var edgeCount = 0
    for (y in 0 until h) {
        val rowEdge = y < band || y >= h - band
        for (x in 0 until w) {
            if (!rowEdge && x >= band && x < w - band) continue
            edgeCount++
            val p = px[y * w + x]
            if (((p ushr 24) and 0xFF) < 24) continue
            sr += (p shr 16) and 0xFF
            sg += (p shr 8) and 0xFF
            sb += p and 0xFF
            opaque++
        }
    }
    if (edgeCount == 0) return b
    /* 外圈一半以上透明 → 按「透明边」处理，不比颜色。
       注意外圈可能一个不透明像素都没有（自适应图标把前景缩在中间），这时也要能裁 */
    val clearEdge = opaque * 2 < edgeCount
    val cr = if (opaque > 0) (sr / opaque).toInt() else 255
    val cg = if (opaque > 0) (sg / opaque).toInt() else 255
    val cb = if (opaque > 0) (sb / opaque).toInt() else 255

    var minX = w
    var minY = h
    var maxX = -1
    var maxY = -1
    /* 包围盒按 step 抽样就够：裁的是留白，±2px 的误差看不出来，
       但 480 宽的横幅从 13 万次判读降到 3 万次，主线程不用卡住 */
    val step = if (maxOf(w, h) > 160) 2 else 1
    for (y in 0 until h step step) {
        val row = y * w
        for (x in 0 until w step step) {
            val p = px[row + x]
            val a = (p ushr 24) and 0xFF
            val content = if (clearEdge) {
                a >= 40
            } else {
                val dr = ((p shr 16) and 0xFF) - cr
                val dg = ((p shr 8) and 0xFF) - cg
                val db = (p and 0xFF) - cb
                a < 200 || dr * dr + dg * dg + db * db > 900
            }
            if (!content) continue
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
    }
    if (maxX < minX || maxY < minY) return b
    /* 抽样会漏掉最外一圈，补回一个步长再夹进原图 */
    minX = (minX - step).coerceAtLeast(0)
    minY = (minY - step).coerceAtLeast(0)
    maxX = (maxX + step).coerceAtMost(w - 1)
    maxY = (maxY + step).coerceAtMost(h - 1)
    val bw = maxX - minX + 1
    val bh = maxY - minY + 1
    val saved = maxOf((w - bw).toFloat() / w, (h - bh).toFloat() / h)
    /* 削掉不到 6%：本来就画满了，别动 */
    if (saved < 0.06f) return b
    /* 只剩不到两成：多半把内圈内容当成留白裁掉了，保原图 */
    if (bw < w * 0.2f || bh < h * 0.2f) return b
    return Bitmap.createBitmap(bm, minX, minY, bw, bh).asImageBitmap()
}

/**
 * 纯色占位图（SkyTube 的 banner_default.png 就是一张 #222222 的纯色图）。
 * 这种图当横幅用只会得到一块死黑/死白的卡片，按「没有横幅」处理，退回图标卡。
 *
 * **取样必须用最近邻 32×32，不能用 8×8 双线性**（2026-12-14 用户现场报的问题）：
 * Zangetsu 的 tv_banner 是「大片纯黑 + 左侧圆环 + 一行 ZANGETSU 细字标」，8×8 双线性
 * 把这行字整片抹平，64 个采样点里只剩一个亮度 1，亮度差 = 1 < 8 → 被当成纯色占位，
 * 详情页/所有大卡退回图标色卡，而列表缩略图（[AppIcon]）不看这条判据、照常显示横幅 ——
 * 同一条横幅在列表和详情里长成了两张不同的图。取样点提到 32×32 且不插值后，
 * 这张横幅的亮度差实测 245，不再误判；真正纯色的占位图（亮度差 0）照旧被判掉。
 */
private val ART_BLANK = android.util.LruCache<String, Boolean>(120)

private fun blankArt(b: ImageBitmap?): Boolean {
    if (b == null) return true
    val key = System.identityHashCode(b).toString() + "-" + b.width + "x" + b.height
    ART_BLANK.get(key)?.let { return it }
    val blank = runCatching {
        val n = 32
        /* filter = false（最近邻）：插值会把细笔画和底色先混成一个色，等于又退回旧判据 */
        val bm = Bitmap.createScaledBitmap(b.asAndroidBitmap(), n, n, false)
        val px = IntArray(n * n)
        bm.getPixels(px, 0, n, 0, 0, n, n)
        var lo = 255
        var hi = 0
        for (p in px) {
            val l = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            if (l < lo) lo = l
            if (l > hi) hi = l
        }
        hi - lo < 8
    }.getOrDefault(false)
    ART_BLANK.put(key, blank)
    return blank
}

/**
 * 把图标按「视觉面积」摆进一个方框，而不是简单的 Fit。
 *
 * 单纯的 Fit 是「长边贴合」：方形图标占满 90% 方框，而 2:1 的横版图标高度只剩一半，
 * 一排看过去就像有的图标大、有的图标小。这里按面积等比换算，
 * 让宽扁的图标横向铺开补足面积（仍严格夹在方框内），视觉重量就一致了。
 */
@Composable
private fun FitIcon(bmp: ImageBitmap, box: Dp, fill: Float = 0.94f, modifier: Modifier = Modifier) {
    val t = remember(bmp) { trimIcon(bmp) }
    val a = t.width.toFloat() / t.height.coerceAtLeast(1)
    val lim = box * fill
    /* 面积 = lim² 的等面积矩形，再夹进方框 */
    var hh = lim * Math.sqrt(1.0 / a).toFloat()
    var ww = hh * a
    if (ww > lim) {
        ww = lim
        hh = ww / a
    }
    if (hh > lim) {
        hh = lim
        ww = hh * a
    }
    Image(
        t, null, modifier.size(ww, hh),
        contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
    )
}

private fun meanColor(b: ImageBitmap): Color = runCatching {
    val px = Bitmap.createScaledBitmap(b.asAndroidBitmap(), 1, 1, true).getPixel(0, 0)
    Color(px).copy(alpha = 1f)
}.getOrDefault(Color(0xFF7C8391))

/**
 * 取色缓存：同一张位图（同一个对象）只算一次。卡片滚出再滚回、主题切换重组都不会重算。
 * 左右各取 1/22 宽的平均色，给 contain 之后的空白铺底。
 */
private val EDGE_CACHE = android.util.LruCache<Int, Pair<Color, Color>>(400)

/**
 * 横幅左右边缘的平均色（给 Fit 显示的图做衬底）。
 * 2026-12-18 优化：以前在原图上 getPixel 逐点采样（一张 480 宽的横幅要读几千次），
 * 一屏十几张同时算会掉帧。现在先缩成 24×8 的小图（GPU 一次 createScaledBitmap），
 * 再在小图上取左右各 2 列，结果按位图身份缓存。
 */
private fun edgeColors(b: ImageBitmap): Pair<Color, Color> {
    val key = System.identityHashCode(b)
    EDGE_CACHE.get(key)?.let { return it }
    val out = runCatching {
        val src = b.asAndroidBitmap()
        if (src.width < 8 || src.height < 8) return@runCatching C.BlurBase to C.BlurBase
        /* 不能直接写 `bm.config == Bitmap.Config.HARDWARE`：HARDWARE 是 API 26 才加的枚举常量，
           minSdk 24 的设备上运行到这里会抛 NoSuchFieldError，又被 runCatching 吞成 BlurBase ——
           取色永远失败，卡片/详情衬底全变中性灰黑（API24 模拟器 2026-12-25 实测）。
           只认软件配置（ARGB_8888 / RGB_565），其余（硬件位图 / 其他配置）都 copy 成 ARGB_8888。 */
        val soft = src.config == android.graphics.Bitmap.Config.ARGB_8888 ||
            src.config == android.graphics.Bitmap.Config.RGB_565
        val bm = if (soft) src else src.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        /* 取原图最外圈 1/64 宽的竖条做平均，而不是先缩到 24×8 再取左右两列：
           旧法一列覆盖整幅图 4% 宽度，logo 撑到离边只剩几像素的横幅（Luncher / Moonlight XR
           都占 90% 宽）会把 logo 的深色描边平均进「边缘色」，衬底渐变发暗，露出的上下条带
           与中间图像之间出现明显接缝（2026-12-25 实测 Luncher 左色 55,106,184 vs 图像 61,123,217）。
           按行抽样、每侧最多几列，像素读取量仍只有几百次。 */
        val band = maxOf(1, minOf(bm.width, bm.height) / 64)
        val stepX = maxOf(1, band / 4)
        val stepY = maxOf(1, bm.height / 48)
        fun avg(columns: IntProgression): Color {
            var r = 0L; var g = 0L; var bl = 0L; var n = 0
            for (y in 0 until bm.height step stepY) {
                for (x in columns step stepX) {
                    val px = bm.getPixel(x, y)
                    /* 图标常见透明底（PNG alpha=0）：透明像素的 RGB 分量要么是 0 要么未定义，
                       混进平均值会把衬底拉成一片近黑 —— 这正是列表缩略图发黑、详情页却有颜色的原因
                       （详情页走 MaskedArt，不依赖边缘像素采样）。只统计不透明的像素 */
                    val alpha = (px ushr 24) and 0xFF
                    if (alpha < 32) continue
                    r += (px shr 16) and 0xFF; g += (px shr 8) and 0xFF; bl += px and 0xFF; n++
                }
            }
            /* 整条带都是透明（纯图标、四周留白）：退回中性底，而不是用 0 个不透明像素算出的黑 */
            return if (n == 0) C.BlurBase else Color((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
        }
        val res = avg(0 until band) to avg((bm.width - band) until bm.width)
        if (bm !== src) bm.recycle()
        res
    }.getOrDefault(C.BlurBase to C.BlurBase)
    EDGE_CACHE.put(key, out)
    return out
}

@Composable
private fun wallTints(hero: List<App>): List<Color> {
    val samples = hero.take(3).map { art(it.art.banner, 24) }
    return remember(samples) {
        samples.mapIndexedNotNull { i, bmp ->
            val base = bmp?.let(::meanColor) ?: return@mapIndexedNotNull null
            vivid(base, FALLBACK_HUES.getOrElse(i) { 210f })
        }
    }
}

private val FALLBACK_HUES = listOf(6f, 174f, 226f)

/** 白底 banner 取出来的平均色几乎是灰，按色相提纯，保证背景有颜色而不是一片炭黑 */
private fun vivid(base: Color, fallbackHue: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.rgb(
            (base.red * 255).toInt().coerceIn(0, 255),
            (base.green * 255).toInt().coerceIn(0, 255),
            (base.blue * 255).toInt().coerceIn(0, 255),
        ),
        hsv,
    )
    val hue = if (hsv[1] < 0.18f) fallbackHue else hsv[0]
    val sat = hsv[1].coerceIn(0.48f, 0.78f).coerceAtLeast(0.48f)
    val value = hsv[2].coerceIn(0.34f, 0.58f)
    return Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value)))
}

/* ============================================================
   安装状态
   ============================================================ */
@Composable
private fun installLabel(app: App, installed: Installed?, job: Job?, compat: ApkCompat): String = when {
    job is Job.Held -> str(R.string.action_held)
    /* 索引 / 直查缺 size 时 total=0，fraction 恒为 0：别显示「0%」（读起来像卡死），
       和设置页下载行同一口径，只报「正在下载…」 */
    job is Job.Downloading -> if (job.total > 0) "${(job.fraction * 100).toInt()}%" else str(R.string.set_check_dl_unknown)
    job == Job.Checking -> str(R.string.job_checking)
    job == Job.Installing -> str(R.string.job_installing)
    /* 已经装着且不需要更新：先给「打开」，即使索引里的新版装不上也不影响用旧版 */
    installed != null && !UpdateIndex.needsInstall(app, installed) -> str(R.string.action_open)
    /* 没装过、或要更新但目标包装不上：在按钮上直接说清楚，不等到下载完 */
    compat != ApkCompat.OK -> str(R.string.action_unsupported)
    /* 装了旧版、或者本机版本落后于索引里的最新 Release，都算「可更新」 */
    installed != null -> str(R.string.action_update)
    else -> str(R.string.hero_install)
}

private fun installOrOpen(ctx: Context, app: App, choice: ApkChoice) {
    /* dead：任何入口都不再发起下载/安装（UI 已禁用，这里是兜底） */
    if (app.dead) return
    val inst = Device.installedAs(ctx, app)
    /* 已经是最新（含等于索引那一版）就直接打开。以前这里用 `!isNewer(app) && versionCode >=`，
       装完索引版后两个条件一真一假，判断永远落不到 launch 上，于是点一次装一次、永远「有新版本」。 */
    if (inst != null && !UpdateIndex.needsInstall(app, inst)) {
        launch(ctx, Device.installedPkg(ctx, app) ?: app.pkg)
    } else if (choice.compat != ApkCompat.OK) {
        /* 预检结论直接弹出来：不下载、不问安装权限 */
        Installer.reportIncompatible(app, choice)
    } else {
        Installer.start(ctx, app)
    }
}

private data class LocalApp(val pkg: String, val label: String, val version: String?, val icon: ImageBitmap?)

private fun otherApps(ctx: Context, exclude: Set<String>): List<LocalApp> {
    val pm = ctx.packageManager
    return pm.getInstalledApplications(0)
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != ctx.packageName && it.packageName !in exclude }
        .filter { pm.getLeanbackLaunchIntentForPackage(it.packageName) != null || pm.getLaunchIntentForPackage(it.packageName) != null }
        .map { ai ->
            val icon = runCatching {
                val d = pm.getApplicationIcon(ai)
                val bm = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, 96, 96)
                d.draw(android.graphics.Canvas(bm))
                bm.asImageBitmap()
            }.getOrNull()
            LocalApp(
                ai.packageName, pm.getApplicationLabel(ai).toString(),
                runCatching { pm.getPackageInfo(ai.packageName, 0).versionName }.getOrNull(), icon,
            )
        }
        .sortedBy { it.label.lowercase() }
}
