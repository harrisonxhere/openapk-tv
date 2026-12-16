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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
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
 * 房间页的浏览状态：网格滚动位置 + 当前货架 + 当前标签。
 *
 * 进详情页时这一整枝（`when` 里的房间分支）会从组合里移除，房间内的 `remember`
 * 全部作废 —— 返回后网格回到第一行、货架和标签也回到「全部」，用户点开第 5 行
 * 的第 3 张，回来却落回顶部。状态因此按房间各存一份放在 [MainScreen]（它始终
 * 在组合里），用房间名（group key）取，返回时原地不动。
 *
 * 房间是固定 13 个，每条只有一两个 LazyGridState 的引用，不做淘汰。
 */
class RoomMemo {
    val grid = LazyGridState()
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

private fun appsOfGroup(k: String): List<App> =
    Catalog.visible.filter { it.group == k }.sortedByDescending { it.stars }

private fun groupTotal(k: String): Int = Catalog.apps.count { it.group == k }

/** 上游原始标签维度的取数：详情页「同房间」用它，粒度比一级分类细 */
private fun appsOfRoom(k: String): List<App> =
    Catalog.visible.filter { it.room == k }.sortedByDescending { it.stars }

private fun roomTotal(k: String): Int = Catalog.apps.count { it.room == k }

/* ============================================================
   根
   ============================================================ */
@Composable
fun OpenApkApp() {
    val activity = LocalContext.current as Activity
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        Catalog.load(ctx)
        /* 目录一读完就开始在后台把首屏的图拉到磁盘上 */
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
    /* 房间页的滚动位置与筛选状态，按房间名各存一份。房间页在进详情时会被整枝移除
       （见上面的 `when`），返回要能落回原处，状态就不能放在房间页自己身上。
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
    LaunchedEffect(Device.tick, UpdateIndex.epoch, Catalog.apps.size) {
        updateCount = withContext(Dispatchers.Default) {
            installedApps(ctx).count { (a, i) -> UpdateIndex.needsInstall(a, i) }
        }
    }
    val selfNew = UpdateIndex.selfNewer() && Installer.jobs[Installer.SELF_ID] == null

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
                       二级页（房间 / 详情 / 搜索 / 设置 / 关于）无导航、左上返回 */
                    val subPage = detail != null || room != null || topic != null || about ||
                        tab == Tab.Search || tab == Tab.Settings
                    if (!subPage) TopBar(
                        tab = tab,
                        deep = room != null,
                        onTab = { t ->
                            if (t == Tab.Search) { typing = false }
                            tab = t
                            handoff.pending = true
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
    Box(Modifier.at(0, 4).width(1152.dp).height(64.dp)) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            /* 品牌：线条描边电视图标 + 名称 */
            Brand(42.dp)
            Spacer(Modifier.width(12.dp))
            T(str(R.string.app_name), 20.sp, weight = FontWeight.Bold, tight = true)

            Spacer(Modifier.width(16.dp))
            Box(Modifier.width(1.dp).height(28.dp).background(C.Line))
            Spacer(Modifier.width(28.dp))

            /* 导航胶囊：发现 / 分类 / 我的应用 —— 三项等分。
               等分宽度不能靠 weight：胶囊本身是 wrap-content，weight 会把剩下的大半条顶栏分给它。
               所以先量出三个标签里最宽的一个（按最粗的 Bold 量：聚焦/选中就是这一档，
               量细了字会被裁），再给三项同一个 width，胶囊才会在胶囊里居中、左右对称。
               量出来的宽度跟着语言走，换到长标签的语言（My Apps / Meine Apps）也不会被裁。 */
            val entries = listOf(Tab.Discover, Tab.Categories, Tab.Mine)
            val labels = entries.map { t -> if (t == Tab.Mine) str(R.string.mine_title) else str(t.label) }
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val itemW = remember(labels.joinToString("\u0001"), density) {
                val widest = labels.maxOf { s ->
                    measurer.measure(
                        AnnotatedString(s),
                        TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    ).size.width
                }
                with(density) { widest.toDp() } + 56.dp   // 左右各 28dp：给「我的应用」右上角的更新角标留位，不压到字上
            }
            Row(
                Modifier.height(56.dp).clip(CircleShape)
                    .background(C.NavPill)
                    .border(1.dp, C.Line, CircleShape)
                    .padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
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

            Spacer(Modifier.width(16.dp))

            /* 搜索：胶囊外的独立方形按钮 */
            val onSearchTab = tab == Tab.Search && !deep
            TopIconBtn(
                icon = Icons.Search,
                onClick = onSearch,
                enabled = !deep,
                selected = onSearchTab,
            )

            Spacer(Modifier.weight(1f))

            Box(Modifier.width(1.dp).height(28.dp).background(C.Line))
            Spacer(Modifier.width(20.dp))

            /* 设置：最右。有新版本时右上角带一个点 */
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
                        .size(8.dp).background(Color(0xFFE9A03C), CircleShape),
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
        /* 分段控件的外框只有 44dp 高、内边距 4dp：ring() 会向外扩 2(gap)+2(线)+7(光晕)dp，
           加上 1.06 放大，必然被父级 clip(CircleShape) 削平，还会盖到相邻胶囊上——
           截图里那道被切掉的白弧和「分类」左缘的月牙就是这么来的。
           所以导航项不走外扩焦点环：聚焦 = 反色实心白胶囊 + 深色字，边缘完整留在 gutter 内。 */
        val bg by animateColorAsState(
            when {
                f -> C.HiBg
                /* 选中态：Fg 半透明实心，不带描边。
                   对比度按「比静息高一个台阶、又明显低于聚焦反色」来定，
                   原来 18% 在深色主题里几乎看不出来，抬到 30%。 */
                selected -> C.Fg.copy(alpha = if (C.dark) 0.30f else 0.22f)
                else -> Color.Transparent
            },
            tween(140),
            label = "nav-item-bg",
        )
        Box(
            Modifier.width(width).height(46.dp)
                .background(bg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            T(
                text, 15.sp,
                color = if (f) C.HiFg else if (selected) C.Fg else C.Fg3,
                /* 比正文重一档：顶栏是 3 米外最先要找的「方向标」，
                   Medium 在胶囊里发虚，静息态也压到 SemiBold，选中/聚焦再上一档 Bold。 */
                weight = if (f || selected) FontWeight.Bold else FontWeight.SemiBold,
            )
            /* 更新角标：和「我的应用」行里的「更新」胶囊同一个琥珀色。聚焦时整颗反色，
               琥珀压在反色底上仍然看得见，所以不用跟着换色 */
            if (badge > 0) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 8.dp)
                        .height(17.dp).clip(CircleShape)
                        .background(Color(0xFFE9A03C))
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        if (badge > 99) "99+" else badge.toString(), 11.sp,
                        color = Color(0xFF1C1200), weight = FontWeight.Bold, tight = true, maxLines = 1,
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
        Catalog.recentUpdates(4)
    }
    /* 分类分栏：和「分类」页同一套一级分类 —— 分组键是 group 而不是上游 room，
       顺序也照抄 GROUP_KEYS（「其它」压最后），不按数量重排。
       这样首页看到的 12 栏、名字、先后，与分类页的 12 个磁贴一一对应。
       每栏星标前 4，附带该分类的可见总数（副标用）。 */
    val shelves = remember(Prefs.filterKey) {
        val byGroup = pool.groupBy { it.group }
        (GROUP_KEYS + GROUP_OTHER).mapNotNull { g ->
            val all = byGroup[g] ?: return@mapNotNull null
            Triple(g, all.sortedByDescending { it.stars }.take(4), all.size)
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
      LazyColumn(
        state = listState,
        modifier = Modifier.requiredWidth(maxWidth + 32.dp).height(588.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
      ) {
        /* 主推卡 648 + 右侧本周热门 484，顶部对齐。
           热门标题 24 高、内容 38 起（比左侧少 2 是因为热门行之间有 6dp 行距，
           末行 272..344 才能与主推卡底边齐平）。 */
        item(key = "hero") {
            Box(Modifier.fillMaxWidth().height(344.dp)) {
                HeroCarousel(
                    hero = hero,
                    idx = heroIdx,
                    modifier = Modifier.width(648.dp).height(344.dp),
                    requester = heroRequester,
                    onFocusChange = onHeroFocus,
                ) { openDetail(it) }
                Box(Modifier.offset(x = 668.dp).width(484.dp).height(344.dp)) {
                    /* 与专题/分类行共用 SectionHead，标题口径全首页一致（高 28，内容仍从 38 起） */
                    SectionHead(str(R.string.sec_daily), str(R.string.sec_daily_sub))
                    picks.forEachIndexed { i, p ->
                        HotRow(
                            a = p.app,
                            modifier = Modifier.offset(x = 0.dp, y = (38 + i * 78).dp)
                                .fillMaxWidth().height(72.dp),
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
                Column {
                    /* 副标只留「精选合集」（2026-12-14 用户最终定的口径）：
                       先删过一版「编辑挑的，每款一句理由」，理由是跟卡面导语重复；
                       改回短语是给这一行一个「这是什么」的定位，不再复述理由。 */
                    SectionHead(str(R.string.row_topics), str(R.string.row_topics_sub))
                    Spacer(Modifier.height(10.dp))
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
                            Modifier.requiredWidth(maxWidth + room * 2).height(180.dp),
                            contentPadding = PaddingValues(horizontal = room, vertical = 16.dp),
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

        /* 最近更新：紧跟专题之后 —— 专题是「编辑替你挑的」，更新是「有什么新的」，
           先给推荐再给新版本；再往下才是按分类摊开的全量。
           行高回到 148（2026-12-14 用户要求「恢复最近更新的原来高度」；172 那版是为了让
           图和专题卡 148 卡面齐平）。代价照旧记着：WideCard 是「图 + 8dp + 名（16.25dp）」，
           148 行只给图 123.75，卡面比专题卡矮 24.25dp —— 这是用户要的那口气，
           别再单方面改回去；要齐平是改专题卡，不是抬这行。 */
        item(key = "recent") {
            Column {
                SectionHead(str(R.string.row_recent), str(R.string.row_recent_sub))
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().height(148.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    recent.forEach { a ->
                        WideCard(
                            a = a,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            requester = if (a.id == lastId) handoff.target else null,
                            onFocus = { onCardFocus(a.id, recentRow); alignRow(recentRow) },
                        ) { openDetail(a.id) }
                    }
                }
            }
        }

        itemsIndexed(shelves, key = { _, s -> "shelf:" + s.first }) { i, shelf ->
            ShelfRow(
                group = shelf.first,
                apps = shelf.second,
                total = shelf.third,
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
) {
    Column {
        /* 标题副标只留「精选了几款」——总数已经写在首位卡的卡面上，这里再报一遍是重复 */
        SectionHead(groupName(group), str(R.string.shelf_sub, apps.size))
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().height(148.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ViewAllCard(
                accent = groupAccent(group),
                total = total,
                modifier = Modifier.width(128.dp).fillMaxHeight(),
                requester = if (lastId == "all:$group") target else null,
                onFocus = { onCardFocus("all:$group"); alignSelf() },
            ) { openRoom(group) }
            apps.forEach { a ->
                WideCard(
                    a = a,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    requester = if (a.id == lastId) target else null,
                    onFocus = { onCardFocus(a.id); alignSelf() },
                ) { openDetail(a.id) }
            }
            /* 应用不足 4 个时先占空位，保证应用卡宽度不随数量变化 */
            repeat((4 - apps.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** 分栏首位的「全部」卡：小字标签 + 大号总数，点进去就是这一分类的房间页。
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
                    .cardShadow(shape, 16.dp)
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
            Spacer(Modifier.height(24.dp))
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
    val deep = lerp(tint, Color.Black, 0.55f)
    val mid = lerp(tint, Color.Black, 0.18f)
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

            /* 右：图标扇。中心对齐扇区，间距和旋转随焦点插值：
               未聚焦 42dp 间距、±9° 倾斜（叠得紧，像一叠卡片）；
               聚焦 58dp 间距、几乎摆正（展开给你看）。 */
            Box(
                Modifier.align(Alignment.CenterEnd).width(FAN_W).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                val n = fan.size
                fan.forEachIndexed { i, a ->
                    val k = i - (n - 1) / 2f
                    val gap = 42f + 16f * spread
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

/** 扇子最多几张：4 张 × 62dp 在 250 宽的扇区里展开到 58dp 间距刚好不出界 */
private const val TOPIC_FAN = 4
private val FAN_W = 250.dp
/** Fallback hues by row position when a banner has no usable colour: blue,
 *  orange, purple, teal, rose. First two sit far apart so side-by-side cards differ;
 *  "新机必备" uses blue and "电视当游戏机" uses orange (2026-12-16 用户要求互换). */
private val TOPIC_HUES = listOf(214f, 28f, 262f, 178f, 336f)

/** 扇子里的一张：白底圆角方块 + 应用图标。图标多为透明底，白底保证在任何主题色上都清楚；
 *  缺图时显示应用名首字母。 */
@Composable
private fun FanIcon(a: App, modifier: Modifier = Modifier) {
    val raw = art(a.art.icon ?: a.art.banner, 160)
    val bmp = remember(raw) { raw?.let { trimIcon(it) } }
    val size = 62.dp
    val shape = RoundedCornerShape(size * 0.26f)
    Box(
        modifier.size(size)
            .shadow(10.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.35f))
            .clip(shape).background(Color(0xFFF7F8FB)),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bmp, null, Modifier.fillMaxSize(0.76f),
                contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium,
            )
        } else {
            T(a.name.take(1).uppercase(), 24.sp, color = Color(0xFF2F3B66), weight = FontWeight.Bold, maxLines = 1)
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

    val target = memo.last.value?.takeIf { id -> apps.any { it.id == id } } ?: apps.first().id

    LazyColumn(
        state = memo.list,
        /* 页头 0..44；列表从 52 起，底部留 18 —— 6 行 × 84 + 5×10 = 554，
           加上导语与内边距约 610，超出的部分靠滚动（专题超过 6 款时会变长）。 */
        modifier = Modifier.at(0, 52).width(1152.dp).height(596.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "lead") {
            val lead = topic.lead()
            if (lead.isNotBlank()) {
                T(
                    lead, 13.sp, Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    color = C.Fg2, maxLines = 2, line = 1.5f,
                )
            }
        }
        items(apps, key = { it.id }) { a ->
            TopicAppRow(
                a = a,
                why = topic.whyOf(a.id) ?: Summaries.text(a),
                requester = if (a.id == target) handoff.target else null,
                onFocus = { memo.last.value = a.id },
                onOpen = { openDetail(a.id) },
            )
        }
    }
}

/** 专题页一行：横幅缩略 + 名称 + 一句话理由 + 星标。
 *
 *  理由（`why`）是专题区别于普通列表的唯一东西，所以给它两行、字号只比名称小 3.5sp；
 *  数据里缺这条（或切到没有译文的语言）时退回应用自己的多语言简介，绝不空着。 */
@Composable
private fun TopicAppRow(
    a: App,
    why: String?,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    onOpen: () -> Unit,
) {
    val raw = art(a.art.banner ?: a.art.icon, 480)
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    /* 121×68 的缩略图只有横幅的 1/8 宽，不裁掉自带留白的话，文字标类的横幅（Next Player、
       Metrolist）缩到里面只剩一小块。与「每日发现」行共用同一个裁白边 + Fit 铺法。 */
    val thumb = remember(bmp) { bmp?.let { trimIcon(it) } }
    val edges = remember(bmp) { bmp?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }
    val shape = RoundedCornerShape(12.dp)
    Focusable(onOpen, Modifier.fillMaxWidth().height(84.dp), requester = requester, onFocus = onFocus) { f ->
        Row(
            Modifier.fillMaxSize().ring(f, 12.dp, 1.006f)
                .clip(shape).background(C.Card)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(121.dp).fillMaxHeight().clip(RoundedCornerShape(9.dp))
                    .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
                contentAlignment = Alignment.Center,
            ) {
                if (bmp != null) {
                    Image(
                        thumb ?: bmp, null, Modifier.fillMaxSize().padding(6.dp),
                        contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                    )
                } else NameCard(a)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                T(
                    a.name, 16.sp, color = C.Fg,
                    weight = FontWeight.SemiBold, maxLines = 1,
                )
                if (!why.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    T(
                        why, 12.5.sp, color = C.Fg2,
                        maxLines = 2, line = 1.35f,
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            StarChip(a.stars)
        }
    }
}

/** 星标胶囊：金色星形 + 深色圆角底 + 白色数字。
    右栏行尾与最近更新卡片右上角共用这一份 —— 之前行尾是裸数字，同一屏里
    两个「星标」一个带星形一个不带，看着像两种东西。深色底是刻意的：
    它要能压在任意封面图上（最近更新），行尾也照抄同一块，才叫同一个组件。 */
@Composable
private fun StarChip(stars: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.height(21.dp).clip(CircleShape).background(Color(0x990A0D13))
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ico(Icons.Star, 10.dp, Color(0xFFF5B942))
        Spacer(Modifier.width(3.dp))
        T(Fmt.stars(stars), 11.sp, color = Color.White, weight = FontWeight.SemiBold)
    }
}

/** 「每日发现」单行：横幅缩略 + 名称/副标 + 星标胶囊 */
@Composable
private fun HotRow(a: App, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val raw = art(a.art.banner, 480)
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    /* 缩略图只有 104×58：先把横幅自带的留白裁掉，否则内置 logo 小得看不清 */
    val thumb = remember(bmp) { bmp?.let { trimIcon(it) } }
    val edges = remember(bmp) { bmp?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }
    Focusable(onOpen, modifier) { f ->
        val shape = tileShape(72.dp)
        Row(
            Modifier.fillMaxSize().ring(f, tileRadius(72.dp), 1.01f)
                .background(if (f) C.HiBg else C.RowBg, shape)
                .padding(horizontal = 7.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(104.dp, 58.dp).clip(tileShape(58.dp))
                    .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
                contentAlignment = Alignment.Center,
            ) {
                if (bmp != null) {
                    Image(
                        thumb ?: bmp, null, Modifier.fillMaxSize().padding(4.dp),
                        contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                    )
                } else if (artLoading(a.art.banner, raw)) {
                    SkeletonTile(Modifier.fillMaxSize())
                } else NameCard(a)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                T(
                    a.name, 17.sp, color = if (f) C.HiFg else C.Fg,
                    weight = FontWeight.SemiBold, maxLines = 1,
                )
                Spacer(Modifier.height(5.dp))
                T(
                    roomName(a.room) + " · " + a.version, 12.sp,
                    color = if (f) C.HiFg.copy(alpha = 0.7f) else C.Fg3, maxLines = 1,
                )
            }
            Spacer(Modifier.width(12.dp))
            StarChip(a.stars)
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
    onOpen: () -> Unit,
) {
    val raw = art(a.art.banner, 480)
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    val edges = remember(bmp) { bmp?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }
    Focusable(onOpen, modifier, requester = requester, onFocus = onFocus) { f ->
        Column(Modifier.fillMaxSize()) {
            /* 焦点态与专题卡同一套 ring（聚焦环 + 轻放大），圆角走 tileRadius 体系 */
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .ring(f, tileRadius(122.dp), 1.02f)
                    .cardShadow(tileShape(122.dp), 20.dp)
                    .clip(tileShape(122.dp))
                    .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
            ) {
                if (bmp != null) {
                    BannerArt(bmp, Modifier.fillMaxSize())
                } else if (artLoading(a.art.banner, raw)) {
                    SkeletonTile(Modifier.fillMaxSize())
                } else NameCard(a)
                /* 热度胶囊：与「每日发现」行尾同一份 StarChip */
                StarChip(a.stars, Modifier.align(Alignment.TopEnd).padding(9.dp))
            }
            Spacer(Modifier.height(8.dp))
            T(
                a.name, 12.5.sp,
                color = if (f) C.Fg else C.Fg2,
                weight = FontWeight.SemiBold, maxLines = 1,
            )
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
                    .ring(f, r, 1.007f)
                    .cardShadow(tileShape(344.dp), 24.dp)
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
            hero.getOrNull(active)?.let { HeroText(it, f) }
            HeroDots(hero.size, active)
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
    val edges = remember(bmp) { bmp?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }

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
        } else if (!artLoading(a.art.banner, bmp)) NameCard(a)
        /* 加载中：上面 bleed/edges 的中性底已经铺好，不再盖一张彩色兜底卡 */
    }
}

/** 名称 + 中文卖点：画在 card 之上，不受压暗影响 */
@Composable
private fun BoxScope.HeroText(a: App, focused: Boolean = false) {
    Column(
        Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .padding(start = 26.dp, end = 142.dp, bottom = 26.dp),
    ) {
        /* 元信息行：分类 + 热度胶囊，与「每日发现」/卡片共用 StarChip，聚焦时提亮 */
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(
                roomName(a.room), 12.sp, weight = FontWeight.SemiBold, maxLines = 1,
                color = Color.White.copy(alpha = if (focused) 0.86f else 0.62f),
            )
            Spacer(Modifier.width(10.dp))
            StarChip(a.stars)
        }
        Spacer(Modifier.height(10.dp))
        T(a.name, 36.sp, weight = FontWeight.Bold, color = Color.White, tight = true, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        T(heroNote(a), 14.sp, color = Color.White.copy(alpha = if (focused) 0.88f else 0.72f), maxLines = 2)
    }
}

/** 轮播指示点：当前一张拉成 20×4 的胶囊，其余 5×4 圆点 */
@Composable
private fun BoxScope.HeroDots(count: Int, active: Int) {
    if (count < 2) return
    Row(
        Modifier.align(Alignment.BottomEnd).padding(end = 26.dp, bottom = 27.dp).height(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val on = i == active
            val w by animateDpAsState(if (on) 20.dp else 5.dp, tween(280), label = "dot")
            Box(
                Modifier.width(w).height(4.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = if (on) 0.92f else 0.36f)),
            )
        }
    }
}

/** 主推卡卖点：先取人工写的短句（只覆盖少数几款，见 values/hero_note_*）；
 *  没有人工稿的，用简介快照里当前语言的那一句（网站 D1 导出的，中文 ≤ 30 字，正好放进这两行）；
 *  连简介也没有才退回「房间名 · 开源免费应用」—— 整个商店都是开源免费应用，这句其实没有信息量，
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

/* ---------------- 房间页/搜索结果用的横排卡（带安装态） ---------------- */
@Composable
private fun PosterCard(
    a: App,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onFocus: (() -> Unit)? = null,
    requester: FocusRequester? = null,
) {
    val ctx = LocalContext.current
    val tick = Device.tick
    val raw = art(a.art.banner, 480)
    /* 纯色占位横幅等于没有横幅 */
    val bmp = remember(raw) { if (blankArt(raw)) null else raw }
    val job = Installer.jobs[a.id]
    val installed = remember(a.id, tick) { Device.installedAs(ctx, a) }
    val apk = remember(a.id) { pickApk(a) }

    Focusable(onClick = onOpen, modifier = modifier, requester = requester, onFocus = { onFocus?.invoke() }) { f ->
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).ring(f, tileRadius(96.dp), 1.015f)
                    .cardShadow(tileShape(96.dp), 16.dp)
                    .clip(tileShape(96.dp)).background(C.Card),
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
                    SkeletonTile(Modifier.fillMaxSize())
                } else NameCard(a)
                JobBar(job)
                /* 已安装 / 可更新：原来只是左上角一个 6dp 的绿点，10-foot 下基本看不见，也分不出
                   「装了」和「有更新」。换成和「我的应用」同一套字样的胶囊，压在图上也读得清 */
                if (installed != null) {
                    val upd = UpdateIndex.needsInstall(a, installed)
                    Box(
                        Modifier.align(Alignment.TopStart).padding(7.dp).height(22.dp)
                            .clip(CircleShape)
                            .background(if (upd) Color(0xC21A1206) else Color(0x990A0D13))
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            str(if (upd) R.string.badge_update else R.string.status_installed), 12.sp,
                            color = if (upd) Color(0xFFFFC85C) else Color.White,
                            weight = FontWeight.SemiBold, maxLines = 1,
                        )
                    }
                }
            }
            /* 名称常显（同首页 WideCard：12.5sp / SemiBold，未聚焦 C.Fg2，聚焦 C.Fg）；
               「· 房间 · 体积」只在聚焦时补出来，静息态保持和首页一样的简洁 */
            Row(
                Modifier.padding(top = 7.dp, start = 1.dp, end = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T(
                    a.name, 12.5.sp,
                    color = if (f) C.Fg else C.Fg2,
                    weight = FontWeight.SemiBold, maxLines = 1,
                )
                if (f) {
                    Spacer(Modifier.width(5.dp))
                    T(
                        "· " + roomName(a.room) + " · " + Fmt.mb(apk.size), 13.sp,
                        color = C.Fg3, maxLines = 1,
                    )
                }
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
    val firstTile = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(140); runCatching { firstTile.requestFocus() } }

    /* 一级页固定 12 个磁贴，顺序写死在 GROUP_KEYS 里：不按应用数排序，
       否则数据一变磁贴位置就跳，用户刚记住的位置全废。
       4 列 × 3 行、行高 132（3×132 + 2×16 = 428，从 130 起铺到 558）。
       「其它」是第 13 个入口，塞进 4 列会单独占一行、右边空三格，
       所以压成一张通栏矮卡（92 高，574..666）：卡片语言与上面 12 格完全一致，
       只是宽高比不同 —— 图标胶囊、标题、数量、取色渐变、圆角、聚焦环全部同一套。 */
    val groups = remember(Prefs.filterKey) { GROUP_KEYS.map { it to appsOfGroup(it).size } }
    val otherCount = remember(Prefs.filterKey) { appsOfGroup(GROUP_OTHER).size }
    val gap = 18.dp
    /* 一级页：顶栏在 4..52，页头 72..114，正文 130 起（与首页同一套纵向节奏） */
    Column(Modifier.at(0, 130).width(1152.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        groups.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { (key, _) ->
                    RoomTile(
                        key = key,
                        openRoom = openRoom,
                        modifier = Modifier.weight(1f).height(132.dp),
                        requester = if (key == GROUP_KEYS.first()) firstTile else null,
                    )
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (otherCount > 0) {
            RoomTile(
                key = GROUP_OTHER,
                openRoom = openRoom,
                modifier = Modifier.fillMaxWidth().height(92.dp),
                wide = true,
            )
        }
    }

    PageHead(
        title = str(R.string.tab_categories),
        sub = str(R.string.cats_sub, Fmt.count(Catalog.apps.size)),
        hintKey = "OK",
        hint = str(R.string.hint_enter_room),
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
 * 一级分类磁贴。12 格是 4 列标准卡（274×132），「其它」是同一张卡的通栏版本（1152×92）：
 * 结构、配色、圆角、聚焦环都不变，只是横向排版并整体矮一截。
 */
@Composable
private fun RoomTile(
    key: String,
    openRoom: (String) -> Unit,
    modifier: Modifier,
    requester: FocusRequester? = null,
    wide: Boolean = false,
) {
    val fan = remember(key, Prefs.filterKey) { appsOfGroup(key).filter { it.art.icon != null }.take(3) }
    /* 配色迭代过三版：横幅取色（灰褐发脏）→ 12 套高饱和双色（太花刺眼）→ 深底混色（色偏发闷）。
       最终走 tvOS 式「无彩玻璃卡」：12 格完全同一套中性底，不再给分类上色；
       画面上唯一的彩色来自右下真实的应用图标扇，颜色是内容自带的，不是人为涂的。
       聚焦时整卡提亮一档（玻璃被照亮），配合聚焦环，焦点一眼可见 */
    val shortSide = if (wide) 92.dp else 132.dp
    val radius = tileRadius(shortSide)
    val shape = tileShape(shortSide)

    Focusable({ openRoom(key) }, modifier, requester) { f ->
        val spread by animateFloatAsState(if (f) 1f else 0f, tween(220), label = "room-fan")
        val lit by animateFloatAsState(if (f) 1f else 0f, tween(180), label = "room-lit")
        /* 亮色主题：白底 0.085 透明度在浅灰背景上几乎隐形，卡片边界只剩一圈发灰的轮廓。
           亮色改为实心白卡 + 浅描边，靠阴影立体；深色主题仍是无彩玻璃 */
        val light = !C.dark
        Box(
            Modifier.fillMaxSize().ring(f, radius, 1.02f)
                .cardShadow(shape, 20.dp)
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
            /* 顶沿一道极淡的高光：玻璃质感的关键（仅深色主题；亮色下会变成一道灰带） */
            if (!light) Box(
                Modifier.fillMaxWidth().fillMaxHeight(0.5f)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.05f + 0.03f * lit), Color.Transparent),
                        ),
                    ),
            )
            /* 右下：本分类前 3 款应用的图标扇，聚焦时展开（与专题卡的扇形同一个动作） */
            RoomFan(
                fan, spread,
                Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomEnd)
                    .padding(end = if (wide) 40.dp else 14.dp, bottom = if (wide) 0.dp else 14.dp),
            )
            if (wide) {
                Box(Modifier.fillMaxSize().padding(start = 20.dp, end = 16.dp)) {
                    Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                        GroupChip(key)
                        Spacer(Modifier.width(14.dp))
                        GroupTitle(key)
                    }
                    Ico(
                        Icons.ChevRight, 14.dp, if (f) C.Fg2 else C.Fg3,
                        Modifier.align(Alignment.CenterEnd),
                    )
                }
            } else {
                Column(
                    Modifier.fillMaxSize().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    GroupChip(key)
                    GroupTitle(key)
                }
            }
        }
    }
}

/** 分类磁贴右下的小图标扇：最多 3 枚，常态叠在一起，聚焦时向左散开。
 *  倒序绘制，第 0 枚（头号应用）最后画、压在最上层、位于最右 */
@Composable
private fun RoomFan(apps: List<App>, spread: Float, modifier: Modifier = Modifier) {
    if (apps.isEmpty()) return
    val size = 40.dp
    val step = 18.dp + 12.dp * spread
    Box(modifier.width(size + step * (apps.size - 1)).height(size)) {
        apps.indices.reversed().forEach { i ->
            val icon = art(apps[i].art.icon, 96)
            Box(
                Modifier.align(Alignment.CenterEnd).offset(x = -(step * i))
                    .graphicsLayer { rotationZ = (i * 6f) * (1f - spread) }
                    .size(size).clip(RoundedCornerShape(10.dp))
                    /* 亮色下白底 + 浅灰描边，叠放的几枚之间才分得开；深色仍是半透明玻璃 */
                    .background(if (C.dark) Color(0x33FFFFFF) else Color.White)
                    .border(1.dp, if (C.dark) Color(0x40FFFFFF) else Color(0x1F101620), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    Image(
                        icon, null, Modifier.fillMaxSize().padding(3.dp).clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                    )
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

/** 磁贴左下角：小号数量在上、大号分类名在下 —— 与专题卡「副标 11sp + 主标题粗体」同一口径 */
@Composable
private fun GroupTitle(key: String) {
    Column {
        /* 文字跟随主题色：写死白色在亮色主题下数量行几乎看不见 */
        T(
            str(R.string.tile_count, groupTotal(key), appsOfGroup(key).size), 11.sp,
            color = C.Fg2, weight = FontWeight.SemiBold, maxLines = 1,
        )
        Spacer(Modifier.height(3.dp))
        T(groupName(key), 20.sp, color = C.Fg, weight = FontWeight.Bold, tight = true, maxLines = 1)
    }
}

/* ---------------- 房间（一级分类的详情页） ---------------- */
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
    val tick = Device.tick
    val apps = remember(room, Prefs.filterKey) { appsOfGroup(room) }

    /* 二级分类（数据层的 `sub`，默认等于上游 room）：影视 = 点播内容 / 直播 / 本地播放器 /
       媒体库客户端 / 待分类……只有一个 sub 的组没有细分价值，不挂 chips。
       数量按可见集合算，和网格、页头副标是同一个口径。 */
    val subs = remember(apps) {
        apps.groupBy { it.sub }
            .map { (sub, list) -> sub to list.size }
            .sortedByDescending { it.second }
    }
    /* 选中项跟着房间走：换一个分类进来回到「全部」，不要延续上一个分类的子分类 key。
       状态存在 [RoomMemo] 里（不是 remember），这样点进详情再返回，货架还停在原处 —— 
       否则货架一回到「全部」，列表内容变了，滚动位置也对不上。 */
    var pick by memo.pick
    val active = pick?.takeIf { p -> subs.any { it.first == p } }
    /* 货架里能看到的那批：先按 sub 收窄，标签在它之上再收一层 */
    val scope = if (active == null) apps else apps.filter { it.sub == active }

    /* 标签（catalog.json 的 `tags`）回答「它里面有什么」，与 sub（应用类型）正交 ——
       Streaming 的 410 条里同时住着 YouTube 前端、B 站客户端和短剧聚合，光凭货架分不出来。
       清单按当前货架算：切到「直播」时，只在点播里出现的 youtube 不该继续留在面板里。
       小房间（可见数 < 100）里筛出 3 款已是不小的子集，阈值统一放宽到 2；
       大房间维持 3，免得长尾标签把弹层撑满。与网站 room.tsx 同一套口径。 */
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
    val shown = if (tag == null) scope else scope.filter { tag in it.tags }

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


    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        /* 滚动位置存在 [RoomMemo] 里：进详情时整枝移除、返回重建，不传 state 就回第一行。
           注意这一枝离开组合时 LazyGridState 本身仍活着（它由 MainScreen 持有），
           所以 firstVisibleItemIndex / offset 原样保留。 */
        /* 页头 0..44，网格顶边提到 56、内部 top padding 12，卡片视觉上仍在 68 起
           （原来 96，上方空了 52dp）。卡片是 16:9，高度被宽度钉死；每格还有 7dp 间距 +
           12.5sp 名称（≈23dp），所以「一格」实际高 ≈ 宽×9/16 + 23。
           4 列 × 3 行：卡宽 (1152-3×18)/4 = 274.5、高 154.4，一格 177.7，
           三行 533 + 2×22 = 577，刚好铺满 592。之前 6 列（177 宽）一屏塞 24 张，
           缩略图小到看不清；也不能取 5 列 —— 5 列 216 宽时一格 145，
           四行 580+ 装不进 592，三行又会在底部空出 100dp 的带状留白。
           顶边多出的 12 是给聚焦环留的：ring 的 halo（gap 2 + halo 7）画在卡片 bounds 之外，
           而 LazyVerticalGrid 会沿滚动方向裁掉越界内容，不留缝第一行的白环就会被削平 */
        modifier = Modifier.at(0, 56).width(1152.dp).height(592.dp),
        state = memo.grid,
        contentPadding = PaddingValues(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        if (shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                T(str(R.string.room_empty), 12.sp, Modifier.padding(top = 10.dp), color = C.Fg3)
            }
        }
        items(shown, key = { it.id }) { a ->
            PosterCard(
                a,
                Modifier.fillMaxWidth(),
                onOpen = { openDetail(a.id) },
                /* 记下当前聚焦的卡：返回时 target 才不会退回列表第一张。
                   第一张一旦被滚出视口就已被 LazyGrid 回收，requester 挂不上，
                   requestFocus 失败 —— 表现就是「回来了但焦点跑到返回键」。 */
                onFocus = { onFocusApp(a.id) },
                requester = if (a.id == target) handoff.target else null,
            )
        }
    }

    /* 页头右端：货架胶囊 + 标签入口。标签不另起一行 —— 网格已经贴着 648 的底边，
       多一行 chips 就要吃掉一整排卡片（4 张），所以标签走弹层。
       标签入口钉在最右、永不参与滚动，始终可见。

       **必须用普通 Row，不能用横向滚动容器**（2026-12-16 修复）：原实现是
       `Row + horizontalScroll`，改成 `LazyRow`（item 保持 wrap-content 宽）也一样——
       这两种容器里 wrap-content 宽度的 SubChip 都不进 DPAD 焦点搜索图，遥控器从「返回」
       按右键直接跳到行外的「标签」（按 OK 弹出标签弹层可证），中间的「全部 / 点播内容 /
       IPTV 与直播 / 待分类 / …」一个都选不中。换成普通 Row 后逐个聚焦恢复正常
       （实测 R1..R6 依次高亮全部→点播内容→IPTV→待分类→媒体库→本地播放器→R7 标签）。
       各分类最多 5 个 sub（video）+ 全部 + 标签 = 7 个 chip，1152 宽放得下，不需要滚动；
       若将来 sub 变多溢出，要改成像专题卡那样给 item 明确 width 的 LazyRow，而不是
       wrap-content 的滚动行。 */
    val chips: (@Composable () -> Unit)? = if (subs.size > 1 || tagCounts.isNotEmpty()) {
        {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SubChip(
                        label = str(R.string.sub_all),
                        count = apps.size,
                        selected = active == null,
                    ) { pick = null }
                    subs.forEach { (sub, n) ->
                        SubChip(
                            label = roomName(sub),
                            count = n,
                            selected = active == sub,
                        ) { pick = sub }
                    }
                }
                /* 未筛选时是入口（「标签 · 28」= 可选标签数），筛选后变成当前条件（「#短剧 · 11」） */
                if (tagCounts.isNotEmpty()) {
                    Spacer(Modifier.width(10.dp))
                    SubChip(
                        label = tag?.let { "#" + tagName(it) } ?: str(R.string.tag_filter),
                        count = if (tag == null) tagCounts.size else shown.size,
                        selected = tag != null,
                    ) { tagSheet = true }
                }
            }
        }
    } else null

    SubHead(
        title = groupName(room),
        sub = str(R.string.group_sub, shown.size, groupTotal(room)),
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

/** 标签筛选弹层（房间页页头「标签」入口）。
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

/** 二级分类胶囊（房间页页头右端）：30 高、全圆角，文字 + 数量。
 *  三态：静息 `C.RowBg` + `C.Line` 描边；选中（当前筛选）`C.Fg` 半透明实心、不描边；
 *  聚焦整颗反色 `C.HiBg` / `C.HiFg`。和顶部导航的「选中 / 聚焦」是同一套语言。 */
@Composable
private fun SubChip(
    label: String,
    count: Int,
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
            Spacer(Modifier.width(6.dp))
            T(
                Fmt.count(count), 12.sp,
                color = if (f) C.HiFg.copy(alpha = 0.60f) else C.Fg3,
                maxLines = 1,
            )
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
    val ctx = LocalContext.current
    val tick = Device.tick
    /* 索引到达（或换了一轮）后要重算「可更新」：epoch 不进 key 的话，
       启动时先渲染一遍「都是最新」，索引到了界面也不动 */
    val updateEpoch = UpdateIndex.epoch
    val mine = remember(tick, updateEpoch) { installedApps(ctx) }
    val updatable = mine.filter { (a, i) -> UpdateIndex.needsInstall(a, i) }
    var others by remember { mutableStateOf<List<LocalApp>?>(null) }
    LaunchedEffect(tick) { others = withContext(Dispatchers.IO) { otherApps(ctx, mine.map { it.first.pkg }.toSet()) } }
    val free = remember(tick) { Device.freeBytes(ctx) }
    val total = remember(tick) { Device.totalBytes(ctx) }
    val cache = remember(tick) { Device.cacheBytes(ctx) }
    val used = (total - free).coerceAtLeast(0L)
    val appsPart = (used - cache).coerceAtLeast(0L)

    /* 回到这一页先把上次聚焦的那一款滚进视口：可更新的排在前面，上次看的那款可能在很下面，
       LazyColumn 没把它组合出来就抢不到焦点，最后焦点会落到顶栏上 */
    val lastIdx = mine.indexOfFirst { it.first.id == last }
    LaunchedEffect(Unit) {
        if (lastIdx > 0) runCatching { listState.scrollToItem((lastIdx - 2).coerceAtLeast(0)) }
    }

    /* 左栏：已装的目录应用 + 这台电视上的其他应用，整栏可滚动。
       以前只取前 5 款（其余的应用只显示 2 个），装得多的电视从第 6 款起在这一页就找不到了；
       有更新的那款若排在后面，更是只能从标题知道「有几项」、不知道是哪一项。 */
    LazyColumn(
        state = listState,
        /* 108 + contentPadding 12：第一行仍在 120 起。多出的 12 是给聚焦环的 halo 留的
           （环画在行 bounds 之外，LazyColumn 沿滚动方向裁掉越界内容） */
        modifier = Modifier.at(0, 108).width(592.dp).height(552.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (mine.isEmpty()) {
            /* 空状态给一个能按的入口：新装机的用户第一次点进来，别只看到一句说明 */
            item(key = "empty") {
                Column {
                    T(str(R.string.mine_empty), 13.sp, Modifier.padding(vertical = 6.dp), color = C.Fg3, line = 1.5f)
                    Spacer(Modifier.height(14.dp))
                    DarkBtn(str(R.string.mine_go_discover), requester = handoff.target, onClick = onDiscover)
                }
            }
        }
        itemsIndexed(mine, key = { _, p -> p.first.id }) { _, (a, inst) ->
            InstRow(
                a = a,
                ver = inst.versionName ?: "",
                updatable = UpdateIndex.needsInstall(a, inst),
                progress = (Installer.jobs[a.id] as? Job.Downloading)?.fraction,
                onClick = { openDetail(a.id) },
                onFocus = { onFocusApp(a.id) },
                requester = if (a.id == (last ?: mine.first().first.id)) handoff.target else null,
            )
        }
        /* 先拷进普通局部变量：委托属性（by remember）每次读都过一遍 getter，不能智能转换 */
        val othersNow = others
        if (!othersNow.isNullOrEmpty()) {
            item(key = "other-head") {
                T(
                    str(R.string.section_other), 12.sp,
                    Modifier.padding(start = 2.dp, top = 8.dp), color = C.Fg3, weight = FontWeight.SemiBold,
                )
            }
            items(othersNow, key = { "other:" + it.pkg }) { o ->
                OtherRow(o) { launch(ctx, o.pkg) }
            }
        }
    }

    /* 右栏只留真正有用的三样。原来的「下载队列」「收藏」按 OK 只弹一句「演示」：
       进度已经在左栏每一行上（下载中显示百分比），收藏则一直没有打算做 */
    Column(Modifier.at(728, 120).width(424.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StoreCard(used = used, apps = appsPart, cache = cache, free = free, total = total)
        DarkBtn(
            text = str(R.string.update_all_n, updatable.size),
            enabled = updatable.isNotEmpty(),
            onClick = {
                updatable.forEach { (a, _) -> Installer.start(ctx, a) }
                toast(str(R.string.toast_updated_all, updatable.size))
            },
        )
        SmallRow(
            title = str(R.string.settings_title),
            sub = str(R.string.settings_sub),
            value = "›",
            onClick = openSettings,
        )
    }

    PageHead(
        title = str(R.string.mine_title),
        sub = str(R.string.mine_sub, mine.size, updatable.size),
    )
}

@Composable
private fun InstRow(
    a: App,
    ver: String,
    updatable: Boolean,
    progress: Float?,
    onClick: () -> Unit,
    onFocus: () -> Unit,
    requester: FocusRequester? = null,
) {
    Focusable(onClick, requester = requester, onFocus = onFocus) { f ->
        Row(
            Modifier.fillMaxWidth().height(60.dp).ring(f, 15.dp, 1.01f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(15.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(a, 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                T(a.name, 13.5.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                T(
                    ver + " · " + roomName(a.room) + " · " + Fmt.mb(pickApk(a).size), 12.sp,
                    color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.6f), maxLines = 1,
                )
            }
            if (progress != null) {
                T("${(progress * 100).toInt()}%", 12.sp, color = if (f) C.HiFg else C.Fg2, weight = FontWeight.Medium)
            } else if (updatable) {
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .background(if (f) Color(0x3DFFFFFF) else Color(0x42E9A03C))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    T(
                        str(R.string.badge_update), 12.sp,
                        color = if (f) C.HiFg else (if (C.dark) Color(0xFFFFD8A0) else Color(0xFF8A5A12)),
                        weight = FontWeight.Bold,
                    )
                }
            } else {
                T(str(R.string.badge_latest), 12.sp, color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.62f))
            }
        }
    }
}

@Composable
private fun OtherRow(o: LocalApp, onClick: () -> Unit) {
    Focusable(onClick) { f ->
        Row(
            Modifier.fillMaxWidth().height(52.dp).ring(f, 14.dp, 1.01f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(30.dp).clip(tileShape(30.dp)).background(C.Fg.copy(alpha = 0.07f)),
                contentAlignment = Alignment.Center,
            ) {
                if (o.icon != null) FitIcon(o.icon, 30.dp, fill = 0.84f)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                T(o.label, 13.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                T(
                    listOfNotNull(o.version, str(R.string.not_in_list)).joinToString(" · "), 12.sp,
                    color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.6f), maxLines = 1,
                )
            }
            T(str(R.string.action_open), 12.sp, color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.62f))
        }
    }
}

@Composable
private fun StoreCard(used: Long, apps: Long, cache: Long, free: Long, total: Long) {
    val denom = used + free
    fun frac(v: Long) = if (denom > 0) (v.toFloat() / denom).coerceIn(0f, 1f) else 0f
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.RowBg)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            T(str(R.string.storage_local), 12.sp, color = C.Fg3, weight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.Bottom) {
                T(Fmt.gbNum(used), 22.sp, weight = FontWeight.Bold, tight = true)
                T(" / " + Fmt.gb(denom), 12.sp, Modifier.padding(start = 3.dp, bottom = 3.dp), color = C.Fg3)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(9.dp).clip(RoundedCornerShape(6.dp)).background(Color(0x33808080))) {
            Box(Modifier.fillMaxHeight().weight(frac(apps).coerceAtLeast(0.01f)).background(C.MeterApp))
            Spacer(Modifier.width(2.dp))
            Box(Modifier.fillMaxHeight().weight(frac(cache).coerceAtLeast(0.01f)).background(C.MeterCache))
            Spacer(Modifier.width(2.dp))
            Box(Modifier.fillMaxHeight().weight(frac(free).coerceAtLeast(0.01f)).background(C.MeterFree))
        }
        Spacer(Modifier.height(9.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Leg(C.MeterApp, str(R.string.storage_apps, Fmt.gb(apps)))
            Leg(C.MeterCache, str(R.string.storage_cache, Fmt.gb(cache)))
            Leg(C.MeterFree, str(R.string.storage_free, Fmt.gb(free)))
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

@Composable
private fun SmallRow(title: String, sub: String, value: String, onClick: () -> Unit) {
    Focusable(onClick) { f ->
        Row(
            Modifier.fillMaxWidth().height(54.dp).ring(f, 15.dp, 1.01f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(15.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T(title, 13.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                T(sub, 12.sp, color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.58f), maxLines = 1)
            }
            T(value, 12.sp, color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.62f))
        }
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
    val q = query.trim()
    /* L.rev 进 key：分类名和简介都跟着界面语言走，换了语言要重算 */
    val rev = L.rev
    val hits = remember(q, Prefs.filterKey, Summaries.epoch, rev) {
        if (q.isEmpty()) emptyList()
        else Catalog.visible.filter { matches(it, q) }.sortedByDescending { it.stars }
    }

    Focusable(
        onClick = { onTyping(true) },
        modifier = Modifier.at(0, 72).width(596.dp).height(46.dp),
        requester = handoff.target,
    ) { f ->
        Row(
            Modifier.fillMaxSize().ring(f || typing, 13.dp, 1.006f)
                .background(C.RowBg, RoundedCornerShape(13.dp))
                .border(1.dp, if (f || typing) C.Line2 else C.Line, RoundedCornerShape(13.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ico(Icons.Search, 17.dp, C.Fg.copy(alpha = 0.55f))
            Spacer(Modifier.width(10.dp))
            T(
                if (q.isEmpty()) str(R.string.search_ph) else query, 14.sp,
                color = if (q.isEmpty()) C.Fg3 else C.Fg,
                weight = if (q.isEmpty()) FontWeight.Normal else FontWeight.SemiBold,
                maxLines = 1,
            )
            if (typing) {
                Spacer(Modifier.width(3.dp))
                BlinkCaret()
            }
        }
    }

    /* 结果列表的滚动状态。换词要回到顶部，否则上一次滚到第 30 条的偏移会留在原地，
       新词只剩 3 条结果时看到的是空白，像「没搜到」 */
    val list = rememberLazyListState()
    LaunchedEffect(q) { runCatching { list.scrollToItem(0) } }

    if (q.isNotEmpty()) {
        /* 132 起、486 高（6 顶部呼吸位 + 7 行 × 60 + 6 × 10 行距）到底 618。原来写死 330，
           只露 4 行半，下面空着 200 多像素，还让人以为结果就这么多。高度必须把顶部那 6
           一起算进容器，否则第 7 行会被容器裁掉一条边，看着像渲染坏了。 */
        LazyColumn(
            state = list,
            modifier = Modifier.at(0, 132).width(596.dp).height(486.dp),
            /* 顶部留 6：聚焦环的 halo 画在行 bounds 之外，LazyColumn 会裁掉越界内容 */
            contentPadding = PaddingValues(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (hits.isEmpty()) {
                /* 没搜到的时候顺手给一条退路：search_tip 这条文案 1.0.x 就翻译好了，
                   一直没人用，空结果页原来只有一行「没有匹配」 */
                item {
                    Column(Modifier.padding(top = 8.dp)) {
                        T(str(R.string.search_none, q), 12.sp, color = C.Fg3, maxLines = 1)
                        Spacer(Modifier.height(6.dp))
                        T(str(R.string.search_tip), 12.sp, Modifier.width(520.dp), color = C.Fg3, maxLines = 2)
                    }
                }
            }
            /* 不截断：这个容器本来就能滚。以前 take(5)，按星标排在第 6 名之后的应用永远点不到 */
            items(hits, key = { it.id }) { a ->
                SearchRow(a) { Prefs.pushRecent(q); openDetail(a.id) }
            }
        }
        /* 底部「下面还有 N 个」：列表固定露 7 行，没有这行提示，用户看不出下面还有内容。
           滚到底就不显示——那时这句话已经没用了。 */
        val lastVisible by remember(list) {
            derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
        }
        val rest = hits.size - lastVisible - 1
        /* lastVisible < 0 是首帧还没布局完，这时算出来会多 1；宁可不显示也不显示错数 */
        if (lastVisible >= 0 && rest > 0) {
            Row(
                Modifier.at(0, 626).width(596.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ico(Icons.Down, 13.dp, C.Fg3)
                Spacer(Modifier.width(6.dp))
                T(str(R.string.search_more, rest), 12.sp, color = C.Fg3, maxLines = 1)
            }
        }
    } else {
        /* 空输入时左边这一列：有真实的历史就列历史（最后一行清除），没有就列热词。
           以前这里是固定的 5 个热词配一组写死的「2 分钟前 / 昨天…」，看着像历史、其实不是。
           改成 LazyColumn 是因为「5 条历史 + 清除」一共 6 行（374），原来那个不设高度的
           Column 会一路顶到下面的提示文案上，两行字压在最后一行记录上。 */
        LazyColumn(
            Modifier.at(0, 132).width(596.dp).height(382.dp),
            contentPadding = PaddingValues(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val recents = Prefs.recents
            if (recents.isEmpty()) {
                items(hotWords().take(5)) { w ->
                    KeywordRow(w, str(R.string.search_hot)) { Prefs.pushRecent(w); onQuery(w) }
                }
            } else {
                items(recents) { w ->
                    KeywordRow(w, str(R.string.recent_search)) { Prefs.pushRecent(w); onQuery(w) }
                }
                item {
                    KeywordRow(str(R.string.search_clear_history), null, icon = Icons.Trash) { Prefs.clearRecents() }
                }
            }
        }
        T(
            str(R.string.search_kb_tip), 12.sp,
            Modifier.at(0, 520).width(500.dp), color = C.Fg3,
        )
    }

    // 软键盘
    val rows = listOf("ABCDE", "FGHIJ", "KLMNO", "PQRST", "UVWXY")
    Column(Modifier.at(748, 120).width(404.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                line.forEach { ch -> Key(ch.toString(), Modifier.weight(1f)) { onQuery(query + ch) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("Z", Modifier.weight(1f)) { onQuery(query + "Z") }
            Key(str(R.string.key_space), Modifier.weight(2f), small = true) { onQuery("$query ") }
            Key(str(R.string.key_del), Modifier.weight(2f), small = true) {
                onQuery(query.dropLast(1))
            }
        }
    }
    Column(Modifier.at(748, 466).width(404.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        hotWords().take(4).chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { w -> HotChip(w, Modifier.weight(1f)) { Prefs.pushRecent(w); onQuery(w) } }
            }
        }
    }

    SubBack(onBack)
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
    val hay = listOf(a.name, a.repo, a.maker, roomName(a.room), Summaries.text(a).orEmpty(), a.note, a.desc)
        .joinToString(" ").lowercase()
    return words.all { it in hay }
}

@Composable
private fun BlinkCaret() {
    Box(Modifier.size(2.dp, 18.dp).background(C.Fg))
}

@Composable
private fun SearchRow(a: App, onClick: () -> Unit) {
    Focusable(onClick) { f ->
        Row(
            Modifier.fillMaxWidth().height(60.dp).ring(f, 15.dp, 1.01f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(15.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(a, 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                T(a.name, 13.5.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                T(
                    roomName(a.room) + " · " + Fmt.mb(pickApk(a).size) + " · " + a.version, 12.sp,
                    color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.6f), maxLines = 1,
                )
            }
            T(Fmt.stars(a.stars) + " ★", 12.sp, color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.62f))
        }
    }
}

/** 空输入时左侧列表的一行：热词或搜索历史。`sub` 是它下面那行小字（「热门搜索」/「最近搜索」），
 *  清除历史那一行不传副标、换垃圾桶图标 */
@Composable
private fun KeywordRow(word: String, sub: String?, icon: ImageVector = Icons.Search, onClick: () -> Unit) {
    Focusable(onClick) { f ->
        Row(
            Modifier.fillMaxWidth().height(54.dp).ring(f, 14.dp, 1.01f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T(word, 13.5.sp, color = if (f) C.HiFg else C.Fg, weight = FontWeight.SemiBold, maxLines = 1)
                if (sub != null) {
                    T(
                        sub, 12.sp,
                        color = (if (f) C.HiFg else C.Fg).copy(alpha = 0.6f), maxLines = 1,
                    )
                }
            }
            Ico(icon, 14.dp, (if (f) C.HiFg else C.Fg).copy(alpha = 0.5f))
        }
    }
}

@Composable
private fun Key(label: String, modifier: Modifier = Modifier, small: Boolean = false, onClick: () -> Unit) {
    Focusable(onClick, modifier) { f ->
        Box(
            Modifier.fillMaxWidth().height(46.dp).ring(f, 11.dp, 1.04f)
                .background(if (f) C.HiBg else C.RowBg, RoundedCornerShape(11.dp))
                .border(1.dp, if (f) C.HiBg else C.Line, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            T(
                label, if (small) 13.sp else 14.sp,
                color = if (f) C.HiFg else C.Fg2, weight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HotChip(word: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Focusable(onClick, modifier) { f ->
        Box(
            Modifier.fillMaxWidth().height(38.dp).ring(f, 19.dp, 1.03f)
                .background(if (f) C.HiBg else C.RowBg, CircleShape)
                .border(1.dp, if (f) C.HiBg else C.Line, CircleShape),
            contentAlignment = Alignment.Center,
        ) { T(word, 13.sp, color = if (f) C.HiFg else C.Fg2, weight = FontWeight.Medium, maxLines = 1) }
    }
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
 * 都锁在这个高度里，后面的「横幅预览」和「同房间」就从同一条 y 起，视觉上顶部齐平。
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
    val tick = Device.tick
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

    /* ---------- 顶栏：返回胶囊 + 面包屑 ---------- */
    Row(Modifier.at(0, 0).width(1152.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        /* 左栏除了截图没有可聚焦的东西，几何搜索会从「返回」直接跳到右栏的安装键，
           截图条就成了一片没人进得去的死角。这里显式把「下」指到第一张截图 */
        Box(Modifier.focusProperties { if (shotReq != null) down = shotReq }) { BackPill(onBack) }
        Spacer(Modifier.width(20.dp))
        T(roomName(app.room), 12.5.sp, color = C.Fg2, weight = FontWeight.Medium, maxLines = 1)
        Box(Modifier.padding(horizontal = 10.dp).size(3.dp).background(C.Fg3, CircleShape))
        T(app.name, 12.5.sp, color = C.Fg3, maxLines = 1)
    }

    Row(Modifier.at(0, 70).width(1152.dp).height(584.dp)) {
        /* ===== 左栏：身份 → 标签 → 简介 → 更新脉络 → 横幅预览 ===== */
        Column(Modifier.width(712.dp).fillMaxHeight()) {
            /* 前段固定高度：右栏「同房间」要从同一条 y 开始，才能和下面横幅预览的顶部齐平 */
            Column(Modifier.height(DETAIL_HEAD)) {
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
                    } else NameCard(app)
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    T(app.name, 36.sp, weight = FontWeight.Bold, tight = true, maxLines = 1)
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
                            if (app.archived) str(R.string.detail_archived) else str(R.string.detail_maintained),
                            12.5.sp, color = C.Fg3, maxLines = 1,
                        )
                    }
                }
            }

            /* 标签：房间 / 许可证 / 架构，星标与签名不再重复出现 */
            Row(
                Modifier.padding(top = 17.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DetailTag(roomName(app.room), key = true, dot = chipColor(app.room))
                DetailTag(app.licence ?: str(R.string.licence_unknown))
                DetailTag(if (apk.abi in listOf("any", "universal")) str(R.string.tag_universal) else abiLabel(apk.abi))
            }

            /* 简介优先级：快照里的当前语言 → 内置 desc → 内置 note。
               快照由网站 D1 导出（人工稿 > 项目原文 > AI），比 APK 里那串英文原文新；
               拿不到就退回原来的两段，绝不会空着。 */
            T(
                Summaries.text(app) ?: app.desc.ifBlank { app.note }, 13.5.sp,
                Modifier.padding(top = 17.dp).width(676.dp), color = C.Fg2, maxLines = 2,
            )

            /* 更新脉络：版本号 + 日期 + 间隔，体现维护健康度 */
            Column(Modifier.padding(top = 22.dp).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T(str(R.string.detail_history), 12.sp, color = C.Fg3, weight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    T(cadence(live.releases), 12.sp, color = C.Fg3)
                }
                Spacer(Modifier.height(11.dp))
                rel.forEachIndexed { i, r ->
                    TimelineRow(r, now = i == 0, last = i == rel.lastIndex, total = app.releases.size)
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
                    else -> NameCard(app)
                }
            }
        }

        Spacer(Modifier.width(40.dp))

        /* ===== 右栏：动作 → 事实 → 信任 → 推荐 ===== */
        Column(Modifier.width(400.dp).fillMaxHeight()) {
            /* 与左栏共用 DETAIL_HEAD：推免区块的顶部因此和横幅预览顶部齐平 */
            Column(Modifier.height(DETAIL_HEAD)) {
            DetailCta(
                /* 文案用 catalog 里的原始 app 判「有没有更新」：live 的 version 已经是新版，
                   拿它去比永远相等，会把「更新」误判成「打开」 */
                text = installLabel(app, installed, job, choice.compat),
                version = live.version,
                icon = if (installed != null && !updatable) Icons.Play else Icons.Down,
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

            if (installed != null) {
                Spacer(Modifier.height(8.dp))
                /* 换过包名时电视上那份的包名不是 app.pkg：卸错包名等于什么都没做 */
                GhostBtn(str(R.string.uninstall), Icons.Trash) { uninstall(ctx, Device.installedPkg(ctx, app) ?: app.pkg) }
            }

            /* 事实：去掉卡片壳，只留分隔线 + 标签/值。
               水平内边距 10dp 与下方「同房间」标题、推荐行的内容区对齐（卡片类容器仍满宽） */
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
                    Fact(str(R.string.fact_version), live.version, Modifier.weight(1f))
                    Spacer(Modifier.width(24.dp))
                    Fact(str(R.string.fact_licence), app.licence ?: str(R.string.licence_unknown), Modifier.weight(1f))
                }
            }

            /* 信任：右栏唯一的强调卡 */
            val signed = app.certSha256 != null
            Row(
                Modifier.padding(top = 18.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(C.RowBg)
                    .border(1.dp, if (signed) ok.copy(alpha = 0.26f) else Color.Transparent, RoundedCornerShape(14.dp))
                    .padding(horizontal = 15.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(28.dp).background(ok.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Ico(if (signed) Icons.Check else Icons.Shield, 14.dp, ok) }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    T(
                        if (signed) str(R.string.detail_signed_ok) else str(R.string.detail_signed_no),
                        12.5.sp, weight = FontWeight.SemiBold, maxLines = 1,
                    )
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ico(Icons.Git, 12.dp, C.Fg3)
                        Spacer(Modifier.width(5.dp))
                        /* 12sp + 两行：英文这句比中文长一倍，单行会被省略号吃掉后半句 */
                        T(str(R.string.detail_source), 12.sp, color = C.Fg3, maxLines = 2)
                    }
                }
            }
            }

            /* 推荐：细线列表，聚焦时才浮出胶囊。
               区块撑满基线以下的高度（与左栏横幅等长）：标题贴顶、列表贴底，
               多出来的空间自动落在标题与第一行之间，上下两端都跟横幅对齐 */
            /* 与 [moreOf] 同一口径（visible）：隐藏网络工具后，从这里点进来的 VPN 应用
               不该显示「同房间 232 款」而下面一条都没有 */
            val sameCnt = Catalog.visible.count { it.room == app.room && it.id != app.id }
            val more = moreOf(app)
            Column(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                /* 与 MoreRow 的 10dp 行内边距对齐：标题和右侧数量都跟列表内容同一竖线 */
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
                        str(
                            R.string.detail_count,
                            Fmt.count(if (sameCnt >= 3) roomTotal(app.room) else more.size),
                        ),
                        12.sp, color = C.Fg3, maxLines = 1,
                    )
                }
                Column(Modifier.fillMaxWidth()) {
                    more.forEach { m -> MoreRow(m) { onOpen(m.id) } }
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
        /* 右端插槽：房间页把货架胶囊和标签入口放这里，与标题同一行，不额外占纵向空间。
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
private fun TimelineRow(r: Release, now: Boolean, last: Boolean, total: Int) {
    val ok = okColor()
    Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(11.dp).fillMaxHeight()) {
            if (!last) {
                Box(
                    Modifier.align(Alignment.TopCenter).offset(y = 21.dp)
                        .width(1.dp).height(27.dp).background(C.Fg3.copy(alpha = 0.32f)),
                )
            }
            if (now) {
                Box(Modifier.align(Alignment.Center).size(15.dp).background(ok.copy(alpha = 0.16f), CircleShape))
            }
            Box(
                Modifier.align(Alignment.Center).size(11.dp)
                    .background(if (now) ok else C.Wall, CircleShape)
                    .border(if (now) 0.dp else 2.dp, if (now) Color.Transparent else C.Fg3, CircleShape),
            )
        }
        Spacer(Modifier.width(12.dp))
        T(
            r.tag, 12.5.sp, Modifier.width(74.dp),
            color = if (now) C.Fg else C.Fg2, weight = FontWeight.SemiBold, maxLines = 1,
        )
        T(Fmt.shortDate(r.date), 13.sp, color = C.Fg3, maxLines = 1)
        if (now) {
            Spacer(Modifier.width(9.dp))
            Box(
                Modifier.height(18.dp).clip(RoundedCornerShape(5.dp))
                    .background(ok.copy(alpha = 0.14f)).padding(horizontal = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                T(
                    str(R.string.detail_now, daysSince(r.date)), 12.sp,
                    color = ok, weight = FontWeight.SemiBold, maxLines = 1,
                )
            }
        }
        if (last) {
            Spacer(Modifier.weight(1f))
            T(str(R.string.detail_total, total), 12.sp, color = C.Fg3, maxLines = 1)
        }
    }
}

/** 右栏主按钮：66 高、圆角 16、白底黑字，右侧带版本号 */
@Composable
private fun DetailCta(
    text: String,
    version: String,
    icon: ImageVector,
    progress: Float?,
    installing: Boolean = false,
    requester: FocusRequester?,
    onClick: () -> Unit,
) {
    Focusable(onClick, requester = requester) { f ->
        Row(
            Modifier.fillMaxWidth().height(66.dp).ring(f, 16.dp, 1.008f)
                .background(C.BtnBg, RoundedCornerShape(16.dp))
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(22.dp).background(C.BtnFg, CircleShape), contentAlignment = Alignment.Center) {
                when {
                    /* 安装中没有百分比（PackageInstaller 不回传），转圈才看得出在动 */
                    installing -> Spinner(C.BtnBg, 15.dp, 2.2.dp)
                    progress != null -> Ring(progress, C.BtnBg, C.BtnFg.copy(alpha = 0.3f), 14.dp)
                    else -> Ico(icon, 12.dp, C.BtnBg)
                }
            }
            Spacer(Modifier.width(12.dp))
            T(text, 15.5.sp, color = C.BtnFg, weight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.weight(1f))
            T(version, 12.sp, color = C.BtnFg.copy(alpha = 0.6f), maxLines = 1)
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
    val thumb = remember(b) { b?.let { trimIcon(it) } }
    val edges = remember(b) { b?.let { edgeColors(it) } ?: (C.BlurBase to C.BlurBase) }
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
                            thumb ?: b, null, Modifier.fillMaxSize().padding(2.dp),
                            contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                        )
                    } else if (artLoading(a.art.banner, b)) {
                        SkeletonTile(Modifier.fillMaxSize())
                    } else NameCard(a)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    T(
                        a.name, 13.sp, color = if (f) C.HiFg else C.Fg,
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

/** 同房间优先，凑满 3 个推荐 */
private fun moreOf(a: App): List<App> {
    val same = Catalog.visible.filter { it.room == a.room && it.id != a.id }.sortedByDescending { it.stars }
    val rest = Catalog.visible.filter { it.room != a.room && it.id != a.id }.sortedByDescending { it.stars }
    return (same + rest).take(3)
}

private fun daysApart(from: String, to: String): Long? = runCatching {
    java.time.temporal.ChronoUnit.DAYS.between(
        java.time.LocalDate.parse(from.take(10)),
        java.time.LocalDate.parse(to.take(10)),
    )
}.getOrNull()

private fun daysSince(date: String): Int = runCatching {
    java.time.temporal.ChronoUnit.DAYS.between(
        java.time.LocalDate.parse(date.take(10)),
        java.time.LocalDate.now(),
    ).toInt().coerceAtLeast(0)
}.getOrDefault(0)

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
@Composable
private fun BoxScope.SettingsScreen(
    toast: (String) -> Unit,
    onAbout: () -> Unit,
    onBack: () -> Unit,
    handoff: FocusHandoff,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick = Device.tick
    var cacheTick by remember { mutableIntStateOf(0) }
    val cache = remember(cacheTick, tick) { Device.cacheBytes(ctx) }
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
    /* 「恢复默认」要先确认：它连界面语言一起还原，遥控器上一下误按就得重新找语言设置 */
    var confirmReset by remember { mutableStateOf(false) }
    if (confirmReset) JobDialog(
        title = str(R.string.reset_title),
        body = str(R.string.reset_body),
        note = null,
        primary = str(R.string.reset_yes),
        onPrimary = {
            Prefs.useTheme(0); Prefs.useLang(0); Prefs.useSource(Prefs.SOURCE_AUTO)
            confirmReset = false
            toast(str(R.string.toast_reset))
        },
        secondary = str(R.string.held_close),
        onSecondary = { confirmReset = false },
        onDismiss = { confirmReset = false },
    )

    /* 语言选择走弹层：语言表见 Langs，加语言只需往表里追加一行。
       langBack 只负责「关闭后把焦点还回这一行」，首次组合时不该抢焦点。 */
    var pickLang by remember { mutableStateOf(false) }
    var langBack by remember { mutableStateOf(false) }
    val langReq = remember { FocusRequester() }
    LaunchedEffect(pickLang) {
        if (!pickLang && langBack) { delay(80); runCatching { langReq.requestFocus() } }
    }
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
    /* 行高比原来抬了一档（整行 64 / 半行 68）：原来 10 个条目挤到 660，摘掉两个摆设开关以后
       多出的纵向空间分给行高，遥控器上焦点更好落，副标也放得下 12sp */
    Column(Modifier.at(0, 96).width(1152.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SetRow(
            title = str(R.string.set_theme),
            sub = str(R.string.set_theme_sub),
            height = 64.dp,
            requester = handoff.target,
            control = {
                /* 三档按「深 → 暖 → 浅」的明度顺序排，点一下循环到下一档。
                   暖夜放在深色右边，是因为它俩是同一个明度体系的两个色温版本，挨着好对比。
                   「跟随电视」不进分段：电视设置里几乎没人切日夜，露出来只会让三档变四档挤不下。 */
                Seg(
                    labels = listOf(
                        str(R.string.seg_dark), str(R.string.seg_warm), str(R.string.seg_light),
                    ),
                    active = when (C.mode) {
                        C.Mode.Dark -> 0
                        C.Mode.Warm -> 1
                        C.Mode.Light -> 2
                    },
                    fg = if (it) C.HiFg else C.Fg,
                )
            },
            onClick = {
                Prefs.useTheme(
                    when (C.mode) {
                        C.Mode.Dark -> 3
                        C.Mode.Warm -> 1
                        C.Mode.Light -> 2
                    }
                )
            },
        )
        SetRow(
            title = str(R.string.set_language),
            sub = str(R.string.set_language_sub),
            height = 64.dp,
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
        SetRow(
            title = str(R.string.set_mirror),
            /* 从整行往下按，落到下一行。几何焦点在「整行 → 两格」这一步会选右边那格，
               遥控器用户的预期是先左后右，所以显式指过去 */
            modifier = Modifier.focusProperties { down = aboutReq },
            sub = when (Prefs.source) {
                Prefs.SOURCE_GITHUB -> str(R.string.set_source_github_sub)
                Prefs.SOURCE_MIRROR -> str(R.string.set_source_mirror_sub)
                else -> str(
                    R.string.set_source_auto_sub,
                    str(if (Mirror.usingMirror()) R.string.src_mirror else R.string.src_direct),
                )
            },
            height = 64.dp,
            control = {
                Seg(labels = srcLabels, active = Prefs.source, fg = if (it) C.HiFg else C.Fg)
            },
            onClick = {
                val next = (Prefs.source + 1) % srcLabels.size
                Prefs.useSource(next)
                toast(str(R.string.toast_source, srcLabels[next]))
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
                height = 68.dp,
                requester = aboutReq,
                control = { Chev() },
                onClick = onAbout,
            )
            /* 自更新：索引里的 self 段就是 OpenAPK TV 自己的最新 Release。
               进度直接读 Installer.jobs（SnapshotStateMap，写入即触发重组），不需要另立状态。
               没有新版时点这一行 = 立刻强制联网检查一次（绕过 ETag），再根据结果决定提示。 */
            val selfRel = UpdateIndex.self
            val selfHasNew = selfRel != null && UpdateIndex.selfNewer()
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
                height = 68.dp,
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
                                        UpdateIndex.selfNewer() && tag != null ->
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
            height = 68.dp,
            control = {
                if (catState == CatalogIndex.State.CHECKING || DirectCheck.checking) Spinner(C.Fg2, 16.dp)
                else Chev()
            },
            onClick = {
                if (catState != CatalogIndex.State.CHECKING && !DirectCheck.checking) scope.launch {
                    CatalogIndex.refresh(0)
                    toast(
                        when (CatalogIndex.state) {
                            CatalogIndex.State.UPDATED -> str(R.string.toast_catalog_updated)
                            CatalogIndex.State.UP_TO_DATE -> str(R.string.toast_catalog_done)
                            else -> str(R.string.toast_catalog_fail)
                        }
                    )
                    val r = DirectCheck.run(ctx, installedApps(ctx).map { it.first }, force = true)
                    if (r.asked == 0) toast(str(R.string.set_check_apps_sub))
                    else toast(str(R.string.set_check_apps_result, r.asked, r.found))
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
                height = 68.dp,
                requester = cacheReq,
                control = { Chev() },
                onClick = { Device.clearCache(ctx); cacheTick++; toast(str(R.string.toast_cleared, Fmt.mb(cache))) },
            )
            SetRow(
                title = str(R.string.set_reset),
                sub = null,
                modifier = Modifier.weight(1f),
                height = 68.dp,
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
    control: @Composable (focused: Boolean) -> Unit,
    onClick: () -> Unit,
) {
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
                                Modifier.size(34.dp).background(Color(0x24E7B24C), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { Ico(Icons.Shield, 17.dp, Color(0xFFE7B24C)) }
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
 * 图片加载中的骨架底：中性低饱和渐变，三套主题各有令牌，明暗接近不会显色时跳一下。
 * 特意不用呼吸动画——一屏几十张卡跑 infiniteRepeatable 会持续重组，软渲染电视上代价太高。
 */
@Composable
private fun SkeletonTile(modifier: Modifier = Modifier) {
    Box(modifier.background(Brush.linearGradient(listOf(C.TileBase, C.BlurBase))))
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
private fun NameCard(app: App) {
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
    val top = lerp(C.TileBase, colorTop, tint)
    val bottom = lerp(C.BlurBase, colorBottom, tint)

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

@Composable
fun AppIcon(app: App, size: Dp, modifier: Modifier = Modifier) {
    /* 列表里统一用横幅（16:9）：方形图标在 60dp 行高里只有 34dp 见方，
       信息量比横幅差一截。没有横幅时才退回图标。 */
    val url = app.art.banner ?: app.art.icon
    val bmp = art(url, 480)
    val absent = remember(url, Images.epoch) { url == null || Images.knownBad(url) }
    val w = size * 16f / 9f
    if (absent) {
        Box(modifier.size(w, size))
        return
    }
    /* 只有横版图能 Crop 铺满：方图（没横幅走图标兜底，或上游把方形封面当 banner 填，
       如 JellyBox Player 的 cover_sample.png）按 16:9 居中裁切只剩中间一条，底部字标
       直接被切掉 —— 极简TV 就是这样。这类改用 Fit 完整显示，两侧留底色，与详情页一致。
       判据与铺法统一走 BannerArt / artScale，阈值按行高另调（ICON_CROP_AT） */
    val wide = bmp != null && artScale(bmp, ICON_CROP_AT) == ContentScale.Crop
    /* 衬底跟详情页同一套：取横幅左右边缘色做横向渐变（edgeColors，见详情页大图）。
       之前这里铺 7% 前景灰，深色主题下就是两道黑边，方图像被夹在窄缝里 —— 同样是「居中
       完整显示」，看着却和详情页不是一回事。换成边缘色后两侧自然融进图里，整块缩略图
       就是详情页那张卡按比例缩小。 */
    val edges = remember(bmp, wide) {
        /* 以行底色为主、边缘色只掺三成：缩略图左右各留十几 dp 的衬底，边缘色直接铺会是一块
           比图还亮的色斑（极简TV 的边缘是浅粉，整块衬底就成了粉盒子）；掺进行底色之后是
           「深色卡片带一点同色光」，和详情页那张深色卡托着图标的关系一致 */
        if (bmp != null && !wide) {
            val e = edgeColors(bmp)
            lerp(C.RowBg, e.first, 0.28f) to lerp(C.RowBg, e.second, 0.28f)
        } else C.BlurBase to C.BlurBase
    }
    val appear by animateFloatAsState(if (bmp != null) 1f else 0f, tween(180), label = "appIconIn")
    Box(
        modifier.size(w, size).clip(tileShape(size))
            .background(Brush.horizontalGradient(listOf(edges.first, edges.second))),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            BannerArt(
                bmp,
                /* 方图再缩进来 9%：四周都留出衬底，图不顶到卡片边，与详情页的留白比例对齐 */
                Modifier.fillMaxSize().padding(if (wide) 0.dp else size * 0.09f)
                    .graphicsLayer { alpha = appear },
                cropAt = ICON_CROP_AT,
            )
        }
    }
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

/** 左右各取 1/22 宽的平均色，给 contain 之后的空白铺底 */
private fun edgeColors(b: ImageBitmap): Pair<Color, Color> = runCatching {
    val bm = b.asAndroidBitmap()
    val w = bm.width
    val h = bm.height
    if (w < 8 || h < 8) return@runCatching C.BlurBase to C.BlurBase
    val band = (w / 22).coerceAtLeast(1)
    fun avg(x0: Int, x1: Int): Color {
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        var y = 0
        while (y < h) {
            var x = x0
            while (x < x1) {
                val p = bm.getPixel(x, y)
                r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; bl += p and 0xFF; n++
                x += 3
            }
            y += 3
        }
        return if (n == 0) C.BlurBase else Color((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }
    avg(0, band) to avg(w - band, w)
}.getOrDefault(C.BlurBase to C.BlurBase)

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
    job is Job.Downloading -> "${(job.fraction * 100).toInt()}%"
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
