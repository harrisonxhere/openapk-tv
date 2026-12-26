# AGENTS.md — OpenAPK TV 项目说明书

> 给任何代码助手（Claude Code / Cursor / Codex / Copilot …）的第一份文件。
> 读完这一页就能动手改代码，不必翻历史聊天记录。
> 最后更新：2026-12-01 · 对应版本 1.0.6 (versionCode 17) + 未发版的界面清理（见 `docs/DECISIONS.md` §11）

---

## 1. 这是什么

**OpenAPK TV** 是一个 Android TV 应用商店客户端：从 GitHub 抓好的目录里列出 3,587 款开源 TV 应用
（星标 ≥ 10 的约 1,230 款进浏览，其余只能按完整名字搜到），
从各项目 Releases 下载 APK 并调用系统 `PackageInstaller` 安装。

- `applicationId`：`app.openapk`（1.1.0 起）；`namespace` / Kotlin 包：`app.openapk`；显示名：`OpenAPK TV`
- adb 启动组件：`-n app.openapk/app.openapk.MainActivity`（简写 `-n app.openapk/.MainActivity` 也可）
- 上游：[wingedpanther/openshelf](https://github.com/wingedpanther/openshelf) commit `1e18709`，**GPL-3.0-only**
- 本项目是**非官方衍生版**，首次修改 2026-11-14。相对上游的实质改动：
  1. 全量简体中文化（`values-zh-rCN`）
  2. 三档下载源（`Mirror.kt`）：自动 / 直连 GitHub / 国内镜像，简中系统默认走镜像
  3. 品牌更名换标（猫耳电视图标，`art/`）
  4. **界面按 v8 设计稿整体重做**（8 个视图，Kotlin 里手写排版，不是 Leanback 模板）

一句话定位：**不是通用应用市场，是「GitHub 开源 TV 应用」的策展式入口**，目录是静态快照，不做实时爬取。

---

## 2. 硬性约束（改之前必须知道）

1. **许可证** GPL-3.0-only，不能换成 or-later / MIT / Apache。
   `NOTICE.md`、`README.md` / `README.zh-CN.md` 顶部衍生声明里的**来源声明必须保留**（GPL 要求随分发给出完整声明与源码）；
   **应用界面内不点名上游**（用户 2026-11-25 要求），关于页只写「独立修改版 + 首次修改日期 + GPL-3.0 + 仓库地址」，
   这条底线也不能删 —— GPL-3.0 §5(a) 要求修改版携带「已修改」与日期的提示。
   **更新日志 / GitHub Release 说明也不写「衍生自 XXX」**（用户 2026-11-26 要求）：上游来源只在两份 README 顶部声明和
   `NOTICE.md` 各写一次，够了；发布说明的许可段只留「GPL-3.0-only + 源码/改动见 NOTICE.md」。
   更名只允许改「自称」，发 APK 必须同渠道给源码。
1b. **README 多语言**（用户 2026-11-26 要求）`README.md` 是**英文原文 / 默认**（GitHub 首屏就展示它），
   中文版在 `README.zh-CN.md`。两份顶部都有一行语言列表（当前语言加粗，其余是链接），改动任一份都要**同步另一份**
   的结构与版本号。新增语言：复制 `README.zh-CN.md` 为 `README.<code>.md`（如 `README.ja.md`），翻译，
   再到**所有** README 的语言行里挂上链接。日后的德语等语言都按这个约定加，不要再塞回同一个文件。
2. **多语言** 任何用户可见文案必须走 `str(R.string.xxx)`。
   新增键要**同时**加两份：`app/src/main/res/values/strings.xml`（英文基准）+ `values-zh-rCN/strings.xml`（中文）。
   代码里出现中文字面量就是 bug。数据（应用描述）来自上游 catalog，是英文，属已知数据层缺口，不要假装已解决。
3. **设计坐标** 界面按 **1280×720 设计稿**写死 dp，`DesignCanvas` 会用 `LocalDensity` 整体缩放
   （1080p 电视 960×540dp → 缩放 0.75）。位置一律用 `Modifier.at(x, y)`（= `offset(x.dp, y.dp)`），
   **不要**在视图内部再引入自适应布局；滚动容器只允许出现在四处：首页 `HomeScreen` 的 `LazyColumn`、
   `RoomScreen` 的 `LazyVerticalGrid`、`MineScreen` 的 `LazyColumn`、搜索页的两处 `LazyColumn`
   （结果列表 + 空输入时的热词 / 历史），别处加滚动会破坏设计稿的整屏构图。
   滚动容器顶部要留 `contentPadding` 给聚焦环的 halo：首页 12dp（主推卡的环更大），搜索页 6dp
   （行 60 高、halo 含 gap 只有 5.5dp）。**这 6dp 要算进容器高度**，否则最后一行会被裁掉一条边。
   画布只吃**安全区**（`WindowInsets.systemBars ∪ displayCutout`），墙纸 `Wall` 仍铺满整块物理屏幕：
   TV 的 insets 恒为 0（不受影响），手机贴高时顶栏/齿轮不再落进状态栏的触摸带。IME 不算进安全区，
   否则软键盘一弹整屏构图会跳。
4. **遥控器优先** 大屏 10-foot UI：只有焦点，没有鼠标、没有 hover、没有滚动条。
   所有可点元素必须包在 `Focusable {}` 里，焦点态用 `Modifier.ring(...)`。
5. **整图不裁切** 用户明确要求 banner / 封面「整张原图显示」。
   用 `ContentScale.Fit` + 左右羽化（`MaskedArt`），**不要**改成 `Crop` 或裁边。
6. **安装不可绕过签名校验** `Installer.kt` 里 `certSha256` 与上游 APK 字节校验逻辑不要动。
   校验不通过时状态是 `Job.Held`，**必须**由 UI 解释清楚（`JobDialog`）并给出可执行的下一步——
   只写状态不渲染，用户看到的就是「点了更新没反应」，1.0.3 之前就踩过这个坑。
   `Job.Failed` 同理，用同一个弹层回显系统原文。
7. **发布签名不能换** 1.0.1 及更早的包是 CI 用 runner 临时 debug 密钥签的（证书 `CN=Android Debug`，
   私钥随 runner 销毁，找不回来）；1.0.2 起改用固定密钥 `D:/Harrison/keystores/openapk-tv/openapk-tv.jks`
   （`CN=OpenAPK TV`，SHA-256 `b1c54698…`），CI 从 secrets `KEYSTORE_B64` 还原并用 apksigner 核对指纹。由此：
   ① 从 1.0.1 升级必须**先卸载**（直接装报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`），1.0.2 及之后互相覆盖正常；
   ② 这把 key 丢了就再也发不出能覆盖安装的包，等于让所有用户重装一次，所以本地要留备份、别删；
   ③ 不要用 debug key 发版，也不要为了省事换 key（换 key = 断更一次）。
8. **下载必须分片** 公共镜像对单连接限速（`gh-proxy.com` 实测单流 45–124 KB/s，16 路能到 1.87 MB/s），
   所以 ≥4 MB 的包由 `Installer` 按 Range 切片、多连接抢占下载。**不要退回去用单连接**：
   单流下 34 MB 要 4 分半，分片 48 秒。改这块时守住三条：不认 Range（回 200）要退回单流；
   `.part.meta` 要能在换镜像后继续续传；切片进度要能在进程被杀后接上。
   **路数不要按「多开一定更快」去调**：真机（MiTV-NSOP0，4 核）实测 8 路 > 6 路 > 4 路是成立的，
   但那是小样本、且镜像在漂（同 IP 反复拉会被降速）。动阈值前用
   `-Popenapk.lanes=N` 交替跑同一文件 3 次以上再下结论。
9. **「有没有新版」只能比「已装 vs 目标」** 判据是 `UpdateIndex.needsInstall(app, installed)`，
   比的是机器上那一份与 `target() = latestTag ?: a.versionName ?: a.version`（2026-12-16 改：
   无索引条目时用 catalog 的 **APK versionName**，不是 Release tag；MeowTV 的 tag `20240331-1227`
   和 versionName `1.0.20240403_2354` 数字段跨体系，拿 tag 比会装完仍提示更新，见 DECISIONS §103）。**不要**再写成
   `installed.versionCode < app.versionCode || UpdateIndex.isNewer(app)` —— 右半个条件比的是
   「catalog 打包那天的版本 vs 索引 tag」，跟装了什么无关，装完索引版之后它依然为真，
   界面就会永久显示「更新」、点一次装一次。版本号只比**公共前缀**（`versionName` 常带 build 号）。
   同理，安装态必须有兜底收尾：`Job.Installing` 只靠 `InstallResultReceiver` 会卡死
   （部分 TV ROM 不回传终态），包安装广播 + `onResume` 对账 + watchdog 三层都要在。
10. **界面上不放摆设控件**（2026-12-01 清理，见 `docs/DECISIONS.md` §11）任何能聚焦、能按 OK 的元素都必须真的做事。
    1.0.6 之前设置页有 5 个开关只是页面内的临时 `remember`（不写偏好、不接逻辑、离开就复位），
    「我的应用」有两行只弹「演示」，搜索页的「最近搜索」配的是写死的时间数组 —— 全部已清掉。
    新增设置项必须读写 `Prefs`（持久化）并接到逻辑上；做不到的就不上界面。

---

## 3. 技术栈

| 项 | 版本 / 值 |
|---|---|
| 语言 | Kotlin 2.4.21（无 kapt / 无 ksp） |
| UI | Jetpack Compose + `androidx.tv:tv-material:1.1.0`（实际几乎全手写，只借用 Compose 基础件） |
| Compose BOM | `2026.09.00` |
| AGP / Gradle | 9.4.1 / 9.8.2（腾讯云镜像发行版） |
| SDK | compileSdk 37 · targetSdk 36 · **minSdk 24**（v1.1.20 起支持 Android 7 / API 24；真机边界：小米电视 Android 9） |
| Java | 17 |
| 依赖仓库 | 阿里云镜像优先，`google()` / `mavenCentral()` 兜底（**不能只写国内源**，AGP 在部分镜像 404） |
| 第三方库 | 只有 `activity-compose`、`kotlinx-coroutines-android`。**刻意不引入 Retrofit / Coil / Room / Hilt**，网络用 `HttpURLConnection`，图片自己 decode 缓存 |

---

## 4. 目录结构

```
openapk-tv/
├── AGENTS.md                  ← 本文件（AI 入口）
├── CLAUDE.md                  ← 指针，内容同 AGENTS.md
├── README.md                  ← 项目介绍（**英文，默认**，GitHub 首屏；含衍生版声明，勿删）
├── README.zh-CN.md            ← 同一份介绍的中文版（顶部语言行互链）
├── NOTICE.md                  ← GPL 合规声明：来源 commit、修改日期、第三方资产
├── LICENSE                    ← GPL-3.0 原文，不动
├── FONT-LICENSE-OFL.txt       ← Geist 字体许可
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/catalog.json        ← 4.3MB 目录快照，3587 款应用 / 19 分类（快照 2026-11-22，末条是自身条目）
│       ├── java/app/openapk/            ← 全部源码，8 个文件约 7,100 行
│       └── res/values{,-zh-rCN}/strings.xml
├── art/                       ← 品牌标识（设计真源）
│   ├── logo.svg               ← 启动器图标的真源：猫耳电视 + 屏幕内机器人头（1024 画布）
│   ├── logo-mark.svg          ← 顶栏/启动页/横幅真源：白色电视轮廓 + 绿色渐变笑脸（620×542，无圆底）
│   ├── logo-badge.svg         ← 旧徽标（绿渐变圆底 + 白电视），已不在应用内使用，留档
│   ├── generate_icons.py      ← 5 档启动器图标（logo-1024.png）+ 5 档 TV 横幅与 16:9 封面（logo-mark-1024.png + 字标）
│   └── source/                ← logo-1024.png / logo-mark-1024.png（svg 的 Chrome 渲染产物）+ banner-16x9-lockup.png + 原始 svg 备份
├── .github/workflows/updates.yml  ← 每日抓取应用更新 → data/updates/ + updates release
├── .github/workflows/release.yml  ← 推 v* tag 即构建并发版（附件 + sha256，正文取 docs/releases/）
├── data/catalog-source-2026-11-22.json  ← 上游目录原始快照（含 downloads/perms 等全字段，重新生成 catalog.json 用）
├── docs/
│   ├── ARCHITECTURE.md        ← 数据流、状态管理、安装链路
│   ├── DESIGN-SYSTEM.md       ← 设计坐标系、颜色令牌、焦点环、图片渲染
│   ├── SCREENS.md             ← 8 个视图逐个的坐标与结构
│   ├── BUILD-AND-TEST.md      ← 构建、模拟器、adb、截图、切语言、发版
│   ├── DECISIONS.md           ← 为什么长这样（v1→v9 决策与否定记录）
│   ├── INTRO.md               ← 对外介绍（可直接当项目页正文）
│   ├── releases/              ← 每个版本的发布说明，`<tag>.md` 由 CI 直接当 Release 正文
│   └── screenshots/current/   ← 当前界面实拍（3 张，浅/深主题 + 设置）
└── tools/
    ├── fetch_updates.py       ← 更新索引采集（REST + 分层调度）
    ├── fetch_summaries.py     ← 多语言简介快照（拉网站 /api/summaries-export → summaries.json.gz）
    ├── bundle_summaries.py    ← 同一接口的中文摘要落成 assets/summaries-zh.json（随 APK 发布，发版前跑）
    ├── fetch_art.py           ← 从项目源码（docs/、screenshots/、res/drawable）和 README 补横幅与截图，写回 catalog
    ├── vector_banner.py       ← 把 res/drawable*/tv_banner.xml（vector / layer-list）栅格化成 PNG
    └── reclassify.py          ← 给 catalog 补 group / sub
```

---

## 5. 代码地图

| 文件 | 行数 | 职责 |
|---|---|---|
| `MainActivity.kt` | 73 | 唯一 Activity。初始化顺序固定：`Prefs.init` → `L.init` → `Images.init`（顺序错了语言/主题会失效） |
| `Data.kt` | 1075 | `Catalog`（读 assets/catalog.json，`visible` / `homeFeed` / `recentUpdates()`）、`App`/`Apk` 模型、`chooseApk()` 安装前兼容性预检（`pickApk()` 是其 `.apk` 包装）、`L`+`str()` 本地化、`Fmt` 格式化、`Images` 内存+磁盘图片缓存、`Warm` 图片预热、`Device` 已安装列表、`Prefs` 偏好（主题 深/暖/浅 / 语言 / 下载源 / 显示网络工具 / 搜索历史） |
| `Ui.kt` | 571 | 设计系统层：`DesignCanvas` 坐标系、`C` 颜色令牌、`Wall` 背景、`T` 字体、`Icons` 24×24 自绘图标、`Focusable`、`Modifier.ring`、`cardShadow`、`RoundBtn`、`GlassPill`、`Ring` |
| `Screens.kt` | 4142 | 根组合 `OpenApkApp()` + `TopBar`（含更新角标）+ 8 个视图 + 全部子部件 + 图片渲染工具（`art` / `MaskedArt` / `edgeColors` / `vivid` / `wallTints`）；`installedApps()` 是「我的应用」页和顶栏角标共用的取数 |
| `Installer.kt` | 706 | 下载 → `PackageInstaller` 会话写入 → 结果 `BroadcastReceiver` → 状态机（`Job`）；`checkSignature()` 的两道预检把结果写成 `Job.Held`，详情页再用 `JobDialog` 解释原因并给「先卸载再装 / 仍然尝试」；`uninstallThenInstall()` 走系统卸载界面（`ACTION_DELETE`）+ 监听 `ACTION_PACKAGE_REMOVED` 续装；`startSelfUpdate()` 是自更新入口，跳过签名比对 |
| `Mirror.kt` | 73 | 下载源三档（自动 / 直连 / 镜像）+ 系统语言判定：把 `github.com` / `raw.githubusercontent.com` 重写成镜像候选（`gh-proxy.com` → `ghproxy.net` → 原链），自动档只在简中系统走镜像 |
| `UpdateIndex.kt` | 286 | 更新索引：拉 `updates.json.gz`（ETag/304、缓存 `filesDir/updates`）、按 tag 数字段判定「有新版本」、`effective(app)` 把最新版本与 APK 叠加到 catalog 条目上；`self` 段用于 OpenAPK TV 自更新 |
| `Summaries.kt` | 180 | 多语言简介快照：内置 `assets/summaries-zh.json` 兜底 + 拉网站导出的 `summaries.json.gz`；`Summaries.text(app)` 给详情页、主推位卖点、搜索匹配用 |

**视图清单**（都在 `Screens.kt`，全部 `private`，由 `OpenApkApp()` 分发）

| 视图 | 组合函数 | 入口 |
|---|---|---|
| 发现（首页） | `HomeScreen` | `Tab.Discover` |
| 分类 | `CatsScreen` | `Tab.Categories`，点磁贴 → `RoomScreen` |
| 房间（单分类列表） | `RoomScreen` | `room != null` 时覆盖在分类之上 |
| 我的应用 | `MineScreen` | `Tab.Mine` |
| 搜索 | `SearchScreen` | 顶栏放大镜 / `Tab.Search` |
| 详情 | `DetailScreen` | `detail != null`（任何卡片按 OK） |
| 设置 | `SettingsScreen` | 顶栏齿轮 / `Tab.Settings` |
| 关于 | `AboutScreen` | 设置页「关于」→ `about != null`，覆盖在设置之上 |

状态全在 `OpenApkApp()` 里用 `remember { mutableStateOf(...) }` 管：`tab`、`detail`、`room`、`about`、`chip`、`byDate`、`heroIdx`、`query`、`typing`、`toast`。**没有 ViewModel，没有导航库**——刻意保持单文件可读。

---

## 6. 构建 / 运行 / 验证

```bash
# 编译（约 1–2 分钟）
cd D:/Harrison/Code/openapk/openapk-tv
./gradlew :app:assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk

# 装到设备（debug 包带 testOnly，必须 -t）
adb install -r -t app/build/outputs/apk/debug/app-debug.apk

# 重启应用（改完必做，首次冷启动读 catalog.json 要 ~20s）
adb shell am force-stop app.openapk && adb shell am start -n app.openapk/app.openapk.MainActivity
```

`local.properties` 里的 `sdk.dir` 是本机绝对路径，**不纳入版本库**（已在 `.gitignore`）；
换机器要重新指向 SDK。详细流程（模拟器 AVD、切语言、截图、常见 adb 坑）见 `docs/BUILD-AND-TEST.md`。

**改版本号**（发版才改，日常提交不动它）

```kotlin
// app/build.gradle.kts
versionCode = 11        // 每次发版 +1，与 versionName 无关
versionName = "1.0.1"   // semver，给人看的
```

`versionCode` **只增不减**：真机装过上游版本 0.6.0（vc10），比它小的包直接
`INSTALL_FAILED_VERSION_DOWNGRADE`。所以起点是 11，之后逐次加一。

不采用 `major*10000+minor*100+patch` 这类公式：起点已被上游的 10 占住，公式要么跳到一个大数
（1.0.0 → 10000）、要么在 0.x 阶段算出比 10 还小的值；单线发版「+1」最不容易算错。

`User-Agent` 取的是 `BuildConfig.VERSION_NAME`，不要再写死字符串到网络代码里。

**发版**

改版本号 → 写 `docs/releases/v<ver>.md` → 提交推 main → 打 `v<ver>` tag 推上去。
`.github/workflows/release.yml` 会校验 tag 与 `versionName` 一致、构建 release 包、发 Release
（附件 `openapk-tv-<ver>.apk` + `.sha256`，标题 `OpenAPK TV <ver>`，正文取那份 md）。

更新日志**一份文件双语**：英文在上、`---` 分隔、中文在下，各写一句概括 + 最多 5 条，安装说明只留最后一段。
骨架与规则见 `docs/releases/TEMPLATE.md`（用户要求：简短，别写成 changelog 论文）。

```bash
git tag -a v1.0.5 -m "v1.0.5"
git push origin main && git push origin v1.0.5   # 先 main 后 tag，别再 --follow-tags
```

**不要**再去网页手工建 Release：标题、正文、附件三样都容易漏（v1.0.1 就漏成了草稿）。
细节与签名注意事项见 `docs/BUILD-AND-TEST.md` §8。

---

## 7. 改代码的固定套路

**加一条界面文案**
1. `values/strings.xml` 加英文键
2. `values-zh-rCN/strings.xml` 加同键中文
3. 代码里 `str(R.string.xxx)`，带参数用 `%1$s` / `%1$d`
4. 不要复用同一个键表达两种语义（中英文语序不同，复用必翻车）

**调一个视图的布局**
1. 对照 `docs/SCREENS.md` 的坐标表直接改 Kotlin，改完截图确认（1280×720）
2. 像素值直接用 dp（`863.dp` 就是 863 像素），不要换算
3. 只改 `at(x, y)` / `width` / `height` / `spacing`，不要新增 wrapper
4. 深浅两个主题各截一张图验收

**加一个卡片 / 可点元素**
```kotlin
Focusable(onClick = onOpen, modifier = Modifier.ring(false, 20.dp), requester = r) { f ->
    Box(Modifier.ring(f, 20.dp, 1.015f)) { /* content */ }
}
```
`ring` 要在外面再套一层传 `focused`，`Focusable` 本身不画环。

**跨视图换焦点**（进详情 / 进房间 / 切 tab 之后）
用 `handoff.pending = true`，让 `OpenApkApp()` 里的 `LaunchedEffect` 去重试 `requestFocus()`——
新视图控件此刻还没组合好，直接请求会抛 `IllegalStateException`。

---

## 8. 已知坑（都真实踩过，别再踩）

1. **`remember` 缓存空目录**：`hero`/`tints` 必须在 `if (Catalog.apps.isEmpty()) return` **之后**计算，且 key 带 `Catalog.apps.size`。否则首屏永远空白。
2. **`Prefs.init` 必须早于 `L.init`**。反了的话 `L` 不知道用哪种语言，重启后语言回落到系统语言。
3. **`str()` 里读 `L.rev` 是刻意的**——这是语言切换的重绘订阅机制，别当无用代码删掉。也**不能**在组合过程中 `rev++`，会无限循环。
4. **顶栏与内容区不能共用一个 `FocusRequester`**（`navReq` 与 `handoff.target` 是两套）。共用会导致进设置页后焦点卡在顶栏、按 OK 无反应。
5. **浅色主题白卡贴白底**：靠 `Modifier.cardShadow()` 分层，深色下它返回原 Modifier。删掉就一片糊。
6. **白底 banner 取色会得到炭黑**：`vivid()` 会按色相提纯 + 钳位饱和度/明度（`FALLBACK_HUES = 6f/174f/226f` 红/青/蓝）。不要直接用 `meanColor`。
   注意区分两种"没图"（2026-12-02，`DECISIONS.md` §25）：**确实没图**（`url == null` / `Images.knownBad`）走
   彩色兜底卡 `NameCard`（`iconHue()` 的兜底色相铺渐变 + 应用名），这是刻意保留的；**只有加载中**
   （有 URL、位图未到、非坏图）才走 `artLoading()` → `C.TileBase → C.BlurBase` 中性骨架。别把这两种
   混为一谈：把没图的应用刷成灰块会丢掉"每张卡自带一种颜色"，把加载中的刷成彩色则首屏几十张一起显色。
7. **分类磁贴背景字标必须模糊**：做法是取 `art(url, 32)` 的 32px 缩略图再 `Crop` 放大，天然糊。改成清晰图会和前景房间名打架。
8. **详情页横幅高度**：左列 `fillMaxHeight()`，横幅 `weight(1f)`，`590dp = 720 - 30(下边距) - 70(起始偏移)`。改这两处数字要同步，否则底部留死白或溢出。
9. **`Fmt.gbNum()` 返回纯数字**，单位在字符串资源里拼。之前用 `gb().substringBefore(" GB")` 依赖英文字面量，切中文就崩。
10. **热词是 `<string-array>`**（`hot_words`），不是 Kotlin 常量；搜索历史不是资源，是 `Prefs.recents`（见第 28 条）。
11. **品牌标识有两份，别搞混**：顶栏/启动页走 `Ui.kt` 的 `logoMark(shell, screen)`（真源 `art/logo-mark.svg`，白电视壳 + 绿渐变笑脸，620×542），是**彩色**向量，必须用 `Brand(dp)` 渲染 —— 用 `Ico()` 上 tint 会把壳和脸染成同一个颜色，直接看不见。另外**颜色随主题**，是两层：深色白壳、屏幕留空；浅色壳 `#363B45` + 屏幕填 `#0B1017`。浅色只换壳色不够 —— 屏幕透出墙色时绿脸浮在浅灰上，整枚像线框图标，压不住 17sp 粗体字标（实拍对比过）。屏幕矩形必须与壳的镂空同形（`LOGO_SCREEN`），差一单位就露白边。启动器图标走另一条链：`art/logo.svg` → Chrome 渲染 `art/source/logo-1024.png` → `python art/generate_icons.py`（带绿圆底的旧徽标）。
    **TV 横幅 / 目录封面跟顶栏走**：脚本里 `icon_banner()` 用的是 `art/logo-mark.svg` 的渲染图 `art/source/logo-mark-1024.png` + 「OpenAPK TV」字标，深蓝渐变底（#1E273A→#131924），排版照顶栏（标左字右、整组居中），产出 `drawable-*/banner.png` 与 `art/source/banner-16x9-lockup.png`。
    封面文件名带 `lockup` 后缀是有意的：App 图片缓存按 URL 做 key，换图必须换名，否则老设备一直用旧图。改封面只改这一个函数，别把 launcher 徽标拖进来。
    **手机/Android TV 启动器实际用的是自适应图标**（`mipmap-anydpi-v26/ic_launcher(.round).xml`，背景 `#FFFFFF`）：前景图由官网 `openapk-web/public/logo.svg` 经 Chrome 渲染成 `art/source/logo-web.png`，再跑 `python art/generate_adaptive_icon.py` 出 5 档前景 + 单色剪影。只想调图形大小就改脚本里的 `WIDTH_DP`（当前 48dp，可见区 72dp 的 67%）。
12. **应用首次冷启动要 ~20s** 读 4.1MB catalog（模拟器 x86 无加速更慢）。截图前 sleep 不够会拍到 Splash。
13. **`applicationId` 现在是 `app.openapk`（1.1.0 起），这一版之后永不再改**。2026-12-02 曾试过
    一次又回退（见 `docs/DECISIONS.md` §26/§27），12-03 定案换过来并接受代价：已装 `app.tvhub`
    的设备必须卸载重装一次，偏好/缓存/已装列表重置。1.0.8 / 1.0.9 自带跨包名兜底
    （`declaredPackage` → 交给系统安装器 → `err_pkg_changed`），所以从 1.0.8 升级会引导到
    系统安装器，不会只丢一句 `INSTALL_FAILED_INVALID_APK`；≤1.0.7 没有这段代码。
    **换包时必须同步两处**：`app/src/main/assets/catalog.json` 里自己那条的 `"package"`
    （否则 `isSelf` 失效，首页给自己打广告 —— 见第 17 条），以及所有文档里的 adb 命令。
    `versionCode` 不能从 1 起算：12-02 的 `app.openapk` 用过 19/20，比它小会被判成降级。
    `${applicationId}.apks`（FileProvider）自动跟随，`namespace` 不必跟着改。
14. **自更新看的是 `versionName`，不是 `versionCode`**：索引里的 `self.tag` 只带版本号，`selfNewer()` 比数字段。发版时**两个都要改** —— 只 bump `versionCode` 的话，用户永远看不到「发现新版本」。
15. **`self` 段不跟着应用调度走**：`fetch_updates.py` 在「无到期应用」时会单独走 `refresh_self()`。如果把它塞回主流程的 `if not picked: return` 后面，自更新就要等某个应用到期才生效（踩过）。
16. **改了 App/AppArt/Apk/Release 字段必须 BinCache.FORMAT +1**：二进制缓存格式升级时，必须把 `BinCache.FORMAT` 常量加 1，否则已缓存的旧格式文件会被误读，导致数据错乱或崩溃。
17. **自家条目只进「分类」，不进首页货架**：`Catalog.visible` 对本应用豁免 `MIN_STARS`（否则「全站 N 款」会少一条），首页取数一律走 `Catalog.homeFeed`（= `visible` 去掉 `BuildConfig.APPLICATION_ID`）—— 主推 `Hero.hot()`、最近更新、分类栏、图片预热都换成了它。商店不给自己打广告，但用户仍能在「分类›应用商店」翻到这条。新增首页货架时记得用 `homeFeed`，别用 `visible`。
17. **判断系统语言不能用 `Locale.getDefault()`**：`L.apply()` 会把它改成 App 内语言；而且系统语言变化时
    Activity 重建、进程通常还活着，读到的仍是上一次的值。要读 `Resources.getSystem().configuration.locales[0]`。
18. **`DesignCanvas` 的底色要跟主题**：它是启动页唯一的背景（启动分支没有 `Wall()`），原来写死 `#06080B`，浅色主题下会先黑一下再变亮，深灰壳的 logo 贴在近黑底上也等于没有轮廓。现在 `if (C.dark) #06080B else C.Wall`。
19. **Dialog 不要盖在启动页上**：主窗口还没拿到焦点时再叠一个 Dialog 窗口，输入事件无处可去，
    实测直接 ANR（`Input dispatching timed out, no focused window`）。`MirrorAskDialog` 必须等
    `Catalog.apps` 非空之后再弹；这也是它排在 `if (Catalog.apps.isEmpty()) return` 之后的原因。
20. **`updates.json` 是全量快照，不是增量**：`fetch_updates.py` 每轮只查「到期 / 热层」的一部分应用，
    如果只写本轮结果，没轮到的应用就会从索引里消失，客户端与网页一起退回 catalog 快照里的旧版本
    （实测 SmartTube 32.80s 被 32.71s 覆盖）。所以「3.5 沿用上一份索引」这一步不能删：
    本轮没查到、且上一份里的 tag 仍比 catalog 版本新的条目，原样带过来。`--sample` 抽样自检时跳过这步。
21. **简介和版本是两条通道，别合并**：`summaries.json.gz`（`fetch_summaries.py`，来源是网站
    `/api/summaries-export`）与 `updates.json.gz` 同 release、不同文件、各自 ETag。简介**不要**塞进
    `updates.json` 的条目里：`UpdateIndex.effective()` 遇到同版本直接 return，简介永远到不了 UI，
    而且「只改简介」的记录会被第 20 条那个沿用判据丢掉。客户端读的是 `Summaries`（独立对象），
    展示链 `Summaries.text()` → `desc` → `note`。详见 `docs/DECISIONS.md` §6。
22. **发版前跑一次 `python tools/bundle_summaries.py`**：它把 D1 当前的中文简介写进
    `app/src/main/assets/summaries-zh.json`（入库，约 100 KB），是「首装即断网」时唯一的中文来源。
    客户端的读取顺序是 磁盘快照 → 内置快照 → `desc` → `note`，内置那份只在没有磁盘快照时才解析。
    不跑只是内容旧（联网一次就被快照覆盖），不会出错；但别把它塞进 `catalog.json`——
    那要动解析路径并让 `BinCache.FORMAT` +1，且每次发版往 git 里加一个 4.3 MB 的 blob。
23. **debug 包可以按 id 直达详情页**：`adb shell am start -n app.openapk/app.openapk.MainActivity -e app <app id>`
    （`-e app anilbeesetti-nextplayer`）。只在 `BuildConfig.DEBUG` 下生效，靠 `Catalog.apps.size` 触发
    —— 目录是流式异步解析的，`LaunchedEffect(Unit)` 时 `Catalog.byId()` 还是空的。核对详情页的
    截图 / 配图时用它，别再一路 D-pad 从首页摸过去（搜索页、我的应用的焦点顺序都不稳定，
    很容易一路按回首页还以为是 bug）。
24. **截图条的焦点环要按图自身明暗补内描边**：`C.Ring` 在浅色主题是近黑、深色主题是白，
    压在深色截图上等于没画（实测完全看不见）。见 `docs/DECISIONS.md` §7。
25. **设置页只放会生效的开关**：每个开关都必须读写 `Prefs` 并接到逻辑上。做不到的不上界面 ——
    用户按了没反应只会以为是自己的问题（1.0.6 之前「自动更新 / 开机启动 / 语音搜索」三个摆设控件、
    以及 2026-12-01 删掉的「仅 Wi-Fi 下载」都是这类）。「仅 Wi-Fi」为什么删：`onUnmetered()` 按
    transport 判（Wi-Fi / 有线即通过），电视基本永远在这两种网络上，闸门几乎不触发；而连手机热点的
    Wi-Fi 同样算 Wi-Fi，正好放过唯一该拦的场景。详见 `docs/DECISIONS.md` §12。
    **反过来的坑**：接线实的开关也可能是废的 —— 「主推位自动轮播」关掉后没有任何别的换图手段
    （`heroCursor` 只由轮播推进），关闭态等于把功能砍掉而不是静音。判断标准：**关掉之后功能还成立吗？**
    不成立就别做成开关（§13）。
26. **首页「最近更新」读的是更新索引**（`Catalog.recentUpdates()`）。不要改回按目录的 `date` 排：
    那是打包 APK 那天的快照，排出来的永远是快照当天碰巧发版的那几款，下次发版前一直不变。
    `remember` 的 key 要带 `UpdateIndex.epoch`；`Warm.queue()` 把索引口径和目录口径两种都预热。
27. **顶栏角标和「我的应用」页共用 `installedApps()`**：「可更新」的判据只有 `needsInstall` 一份，
    别各写一套。包列表的读取放在 `Dispatchers.Default`（`getInstalledPackages` 是 binder 调用）。
    `MineScreen` 的列表是 `LazyColumn`，回到这一页要先 `scrollToItem` 把上次聚焦的那款滚进视口，
    否则它没被组合出来、抢不到焦点。
28. **搜索**：`matches()` 的范围 = 名称 + 仓库 + 作者 + 分类名 + **`Summaries.text()`** + note / desc，
    空格分开的词都要命中。简介快照是中文搜索的主要来源，去掉它「弹幕」「投屏」就都搜不到。
    `remember` 的 key 要带 `L.rev` 和 `Summaries.epoch`。结果列表**不截断**（以前 `take(5)`）。
    列表底边固定在 618（`132 + 486` = 6 顶部呼吸位 + 7 行），下面一行「↓ 下面还有 N 个结果」，
    N = `hits.size - 1 - lastVisibleIndex`，滚到底自动消失。7 行是这套行高能放满的整数行，
    别把高度改小——改回 330 就只剩 4 行半，也看不出还能往下滚（`DECISIONS.md` §80）。
    换关键词要 `scrollToItem(0)`，否则沿用上一次的滚动偏移，新词看着像「没搜到」。
    历史 `Prefs.recents` 只在「选了某个词」或「从结果点进详情」时记，逐字母输入的中间态不记。
29. **小字号下限 12sp**：`Screens.kt` 里 ≤ 11sp 的说明文字已全部抬到 12sp（1080p 画布缩放 0.75，
    实际约 9sp）。唯一例外是顶栏角标里的数字（11sp）。再加文字不要低于 12sp。
30. **「整行 → 两格」的焦点方向要显式指**：设置页从整行的「下载源」往下按，Compose 的几何焦点
    会落到下一行**右**边那格（实测两次都是），所以现在挂 `focusProperties { down = vpnReq }`，
    VPN 整行再挂 `down = cacheReq` 指到「下载缓存」左列。以后再出现「宽行下面紧跟两列」的布局，照样指一下。
31. **颜色只能从 `C` 取，且每加一个颜色要同时给三套值**：`C` 是三套配色的查表
    （深色 / 暖夜 / 浅色，`Mode` 枚举 + `c(d, l, w)`）。视图里写 `Color(0xFFxxxxxx)` 当语义色，
    换主题时那一处就是一块洗不掉的旧色 —— 这次加暖夜，光靠改 `C` 还不够，`Screens.kt` 里
    「页面级底色」那一批硬编码（分类磁贴底、图片兜底、顶栏底、导航胶囊底）全部得先收进令牌。
    例外：**压在封面图上的遮罩**（主推位羽化、热度胶囊、详情页底部渐隐）保持纯黑，它们叠的是图不是页面。

32. **目录里的 `art` 只有三个来源，缺了就补**：fastlane 元数据图（`openapk-web/scripts/fetch-fastlane.mjs`
    → D1 → 网站）、`res/drawable*/banner.png`、以及 `tools/fetch_art.py` 从 `docs/`、`screenshots/`
    扫出来的那批。720 款（20%）三样全无，商店里只剩名字卡、详情页没有截图条 —— 但绝大多数项目
    其实把截图放在 `docs/screenshots/` 里（抽样 10 个，9 个有）。**换 catalog 快照后要重跑
    `python tools/fetch_art.py`**（缓存按 repo 存，重跑只补新缺的）；判断「有没有配图」看
    `art.shots`，只有 `icon` 不算。

33. **横幅专项入口**：`python tools/fetch_art.py --detect-banner [--ids ...] [--top N]`
    列出每个仓库的位图横幅候选与 `res/drawable*/{tv_,}banner.xml` 矢量横幅；加 `--write`
    会把矢量 / layer-list 横幅用 `tools/vector_banner.py` 栅格化成 640×360 PNG，落到
    `data/art/<id>-banner.png` 自托管并写回 `art.banner`（catalog 的 `art` 只能填 URL）。
    **位图候选不会被它覆盖**，仍走正常 `--art` 流程。渲染依赖 `resvg-py` + Pillow；
    VectorDrawable 的 `pathData` 与 SVG 同源，layer-list 的 `@drawable` / `@color` 按横幅
    XML 所在模块的 `res/` 前缀解析（Animeko / Lantern 就是这么补的）。

34. **补图下载链：URL 前缀回退 + 内容校验**（2026-12-13，参考 `ziyuanhuishequ/release-downloader`）。
    `fetch_raw_bytes` / codeload 取树统一走 `fetch_bytes`：候选顺序 **原始 URL →
    自建 relay（`OPENAPK_RELAY`，默认 `https://openapktv.com/gh`）→ `gh-proxy.org` →
    `cors.isteed.cc`**，逐个按文件类型校验魔数；`_verify_magic` 会挡掉代理返回 200 但正文是
    HTML/JS 跳转页的假 OK（实测 `ghproxy.cfd` / `gitproxy.click` / `gh-proxy.net` 就这样，
    绝不能只看状态码）。设 `OPENAPK_RELAY=""` 显式禁用自建、走纯公共代理。
    自建 relay 源码在 **web 项目** `openapk-web/workers/relay.ts`，作为 `/gh/` 前缀接进
    `workers/app.ts`，跟网站同域名（`openapktv.com`）同一次 `npm run deploy` 上线；
    白名单含 raw/api/codeload/objects + CSP 摘除 + 跳转改写，与 `/img`（访客图片中转，
    只认图片域名、有缩放缓存）各管一条链路。限流耗尽仍由 `fetch_tree` 自动降级 codeload。

35. **人工专题只有一份源，落在 catalog 根级 `topics`**（2026-12-13）。源文件
    `data/topics.json`（标题 / 导语 / 每款一句话理由，13 语键用 **zh、pt**，与网站
    `locales.ts`、简介快照的 `LOCALES` 同一套），改完跑 `python tools/apply_topics.py`
    注入两份 `catalog.json`（TV assets + web data），不要手改 5MB 的 JSON。
    **应用内的 `topics` 是 GitHub 仓库标签，根级的才是专题**，同名字段不同层。
    客户端 `Topic` 只依赖 id：目录里没有的 id 静默跳过，所以专题可以引用还没入库的应用名
    之外的任何现有条目，但别引用不存在的。
    远程快照**缺 `topics` 键**时保留内置专题（旧快照/第三方裁字段不能把专题清空）；
    显式空数组才清空。`BinCache.FORMAT` 已因专题升到 7 —— 再改 `Topic` 字段要再 +1。

37. **`blankArt()` 取样必须是 32×32 最近邻，别退回 8×8 双线性**（2026-12-14 用户现场报）。
    判据是「横幅缩到网格后最小/最大亮度差 < 8 → 纯色占位」。8×8 双线性会把「大片纯黑 +
    一行细字标」这类真实横幅整片抹平（Zangetsu 的 `tv_banner` 只剩差 1），详情页与主推/
    专题/最近更新/分类全部退回 `NameCard`（图标色卡），而列表缩略图 `AppIcon` **不查**这条
    判据、照常显示横幅 —— 同一张图在两处长成两张，被当成 bug 报上来。改 32×32 +
    `filter = false` 后同图实测差 245；真占位（SkyTube `banner_default.png` #222）仍是 0。
    `AppIcon` 至今不查 blankArt：真·纯色横幅在列表里仍是一块平色（详情是图标卡），
    要对齐就在那里也回退图标。

38. **单个应用补「配图」走 overlay，别手改 catalog.json**（2026-12-14）。把图放
    `art/apps/<app-id>/shot-N.jpg|png`（N 从 1 起，**文件名自然序 = 详情页显示顺序**，
    用户给图的先后就按 1、2、3 排），再 `python tools/apply_overlay.py`：URL 写成
    `<repo>/main/art/apps/<id>/shot-N.ext` 并打 `artSrc: "overlay"`，`fetch_art.py` 见标记跳过。
    单张 **≤ 600 KB**（脚本会给警告）：统一转 1600×900 JPEG q86 足够，详情页只按 720 宽解码。
    上限 `take(5)`；3 张 16:9 铺得下不滚，再多就横向滚。**URL 没 push 就是 404**，
    模拟器又不通外网 —— 本地核验只能按 `cache/img/<sha1(url)>` 塞设备缓存
    （`adb shell` 的 pty 会把二进制 stdin 截断，用 base64 分块 + `base64 -d` 再 sha1sum 对）。
    改完跑一次 `openapk-web/scripts/sync-data.mjs`，网站那份 catalog 才跟上。

36. **专题期数会涨，首页是横向货架而不是单张通栏**（2026-12-13，第二期上线时改）。加一期
    只改 `data/topics.json` 再跑注入脚本（加一期不用动 `Screens.kt`）：首页专题区是
    `LazyRow`，卡 566×148。**滚动容器会在自己的 bounds 处裁掉越界内容**，而聚焦环画在
    卡片外面（gap 2 + 环 2 + halo 7，再乘 1.012 放大 ≈ 横向 12.5dp），所以行要比内容宽：
    `BoxWithConstraints(contentAlignment = Center)` + `requiredWidth(maxWidth + 28dp)` +
    `contentPadding horizontal 14dp`（居中各探 14，内容仍从 0 起）。首页 `LazyColumn`
    同理 `at(-16) + requiredWidth(1184) + padding 16`。
    **两个必须**：① 用 `requiredWidth`，`width()` 会被父级 maxWidth 夹回，内容缩水、行变可滚，
    选中一卡会把另一张推出视口（用户报过）；② 不要用 `offset` 挪行 —— 这里实测被叠加成
    2×room，整行左移 14dp，用居中摆放。改完用 `positionInRoot` 核一遍坐标。
    **最近更新行高 148（用户 2026-12-14 先抬 172 对齐专题卡、当天又要求「恢复原来高度」）**：
    `WideCard` 是「图 + 8 间距 + 名 16.25」，148 行只给图 123.75，卡面比专题卡 148 矮 24.25dp ——
    这是用户明确选的那口气，别单方面再抬。`WideCard` 的图 `weight(1f)` 吃父行剩余高，
    **改这行行高就等于改卡面高**，也别往行里加 padding。分类栏 148 行 + 16:9 图（121）。
    卡尺寸（2026-12-14 用户定）：**566×148 = 两张最近更新卡（273×2）夹 20 间距**。行内容宽
    1152（1184 − padding 32），4 卡时 (1152−60)/4 = 273，改最近更新卡数要重算。**别把
    padding 扣两遍**（算出 1120 → 550 会让右沿短 32dp，实测报过）。
    卡内布局（第二版，2026-12-14）：**左 236dp 封面 + 右实心信息面板**，不再整张横幅压字。
    面板内自下而上：眉标 11sp（`topic_sub`，别再放「专题」胶囊，行标题已经写了）、
    标题 24sp、导语 12sp 两行、底部 20dp 小图标一排（`MiniIcon`，最多 8 个 + `+N`）。
    **首页专题行头 = 标题 + 4 字副标「精选合集」**（2026-12-14 用户最终口径：先删副标、
    当天又要求加回来）。`SectionHead(str(row_topics), str(row_topics_sub))`，副标参数可空；
    别再写回「编辑挑的，每款一句理由」那种复述卡面导语的长句，中文 10 字以内。
    `row_topics_sub` 13 语都在，非中文只留「手挑/精选」的形容词（en `hand-picked`），
    不加 collection 之类的名词，免得和行标题重复。
    眉标文案是「N 款 · **精选**」（`topic_sub`），不是「编辑精选」—— 用户 2026-12-14 改的口径，
    专题页 `SubHead` 同一份键。
    面板是实心色，导语吃满可用宽即可，**不再需要 0.68f 那种让位比例**（那是老版为避开
    横幅亮区）。焦点态整块面板反色（HiBg/HiFg），封面不动。148 高只够这些，再加一行就溢出。
    导语两行预算：中文 ≤ 43 字、拉丁 ≤ 105 字符（日文 ≤ 54、韩文 ≤ 50 字），超了会被
    `maxLines = 2` 截成省略号。`featuredTopic` 已删。
    **首页行序：0 主推 → 1 专题（有专题时）→ 2 最近更新 → 3+i 分类**（2026-12-14 用户
    连换两次后定回这一序）。行号用 `topicRow = 1` / `recentRow = if (topics.isNotEmpty()) 2 else 1` /
    `shelfBase = if (topics.isNotEmpty()) 3 else 2`，别写死 —— 专题在离线旧目录下可以没有。

---

## 9. 当前状态

**已完成**
- 品牌更名 + 猫耳电视图标（5 档 launcher + 5 档 banner，符合 TV-BN 含应用名）
- 全量中文化（300+ 条，含日期格式 `yyyy年M月d日`）
- 下载源三档（自动 / 直连 GitHub / 国内镜像）+ 三级回退；简中系统默认走镜像，语言发生变化时弹窗询问一次
- v8 设计落地：7 个视图全部重写，深浅双主题
- 设置页「界面语言」切换（跟随系统 / 简体中文 / English），无需重启 Activity
- 详情页：卡片按 OK 进详情，横幅移至文字下方并自适应撑满剩余高度
- 正式发布密钥已生成（`D:/Harrison/keystores/openapk-tv/`，指纹 `b1c54698…b11d7183`），
  本地与 CI 共用；CI 用 Secrets `KEYSTORE_B64` / `STORE_PASSWORD` / `KEY_PASSWORD`
- 发版走 CI：推 `v*` tag 自动构建 + 发 Release，日志在 `docs/releases/<tag>.md`（双语）
- 2026-12-01 第三套配色「暖夜」：`C` 改三模式查表（深/暖/浅），新增 `TileBase`/`BlurBase`/`NavBg`/`NavPill`/`Glass`
  五个令牌把页面级硬编码收进去，设置页外观行三档循环（`DECISIONS.md` §14）
- 2026-12-01 索引调度补两层：`updates.yml` 每日轮避开整点并跑两趟（UTC 03:17 / 15:43），
  `fetch_updates.py` 的 hot 轮兼补「逾期超过一个完整周期」的应用；顺带清掉已下架应用的调度状态，
  `bundle_summaries.py` 不再把 304 当失败（`DECISIONS.md` §15）
- 2026-12-01 界面清理：设置页只剩会生效的开关（「显示 VPN 与网络工具」写 Prefs；「仅 Wi-Fi 下载」「主推位自动轮播」当天先后移除），
  2026-12-02 又按用户要求移除「隐藏 IPTV」开关，目录资源一律显示（`DECISIONS.md` §24），
  「我的应用」全量可滚、可更新优先，搜索不截断且匹配中文简介、有真实搜索历史，
  顶栏「我的应用」和齿轮带更新角标，首页「最近更新」读更新索引，说明文字下限 12sp
- 2026-12-01 详情页截图上限 8 → 5：`Screens.kt` 的 `take(5)`、`fetch_art.py` 的 `MAX_SHOTS=5`
  一起收口（16:9 从第 4 张起就要横滚，8 张要滚 3.3 屏；`DECISIONS.md` §17）

- 目录补收 BiliMusic（`licpp/BiliMusic-Desktop` 的大屏包，第 3,584 条）：仓库名是 Desktop，
  判据是拆开 APK 清单确认 `leanback-launchable-activity` + 遥控器焦点 UI，见 `DECISIONS.md` §18
- 更新索引改为**大屏变体优先**：同一 Release 里既有手机包又有 TV 包时只取 TV 包，
  否则 arm64 电视会按 ABI 拿到手机包（包名不同，等于装成另一个应用），见 `DECISIONS.md` §18.5
- 新增 `tools/fetch_art.py`：按仓库树补截图（横屏优先、最多 5 张），每仓库 1 次请求；
  匿名 60 次/小时，全量 3,500+ 要带 `--token`。口径见 `DECISIONS.md` §19
- 新增 `fetch_art.py --detect-banner` 横幅专项入口 + `tools/vector_banner.py`：
  自动识别并栅格化 XML 矢量 / layer-list 横幅，见上文 §33
- 二级标签 `room` 与一级分类 `group` 要一致：音乐组里曾有 47 条 `room=Streaming/Video players`，
  详情页与行尾把它们写成「在线视频」（`DECISIONS.md` §21.1）；改分类时两个字段都要看
- 首页右栏从「星标前 4」换成每日轮换的「每日发现」（`Catalog.dailyPicks`）：
  原来的 4 款恰好都是分类栏首卡，同一屏重复；换成「更新最勤」又和「最近更新」撞语义。
  现在按「日期 + id」稳定哈希每天换 4 款、各来自不同分类，见 `DECISIONS.md` §20
- 设置页新增「显示 VPN 与网络工具」，**默认关**：151 条 VPN / 代理类从首页、分类、搜索一并摘掉。
  判定是「房间 `VPN & network` ∪ 名字关键词」——只按房间会漏掉被上游标成 `Other` / `Launchers` 的
  SkiVPN、v2rayV；「我的应用」走全量目录，不受影响（自己装的仍能卸载 / 升级）。见 `DECISIONS.md` §22
- `GeorgeXie2333/usque-app`（Usque，WARP MASQUE 客户端，277★）本来就在目录里（4 个 ABI + tv_banner），
  补了 5 张截图；它只有手机竖屏素材，`ShotStrip` 按真实比例排版所以不裁不拉伸。它在 `VPN & network`，
  默认被上面那个开关藏住 —— **「搜不到」先看开关，别当成漏收**。见 `DECISIONS.md` §23

**未做 / 下一轮候选**
- 应用描述仍是英文；中文简介已有一层快照（`Summaries`，覆盖约三分之一），搜索也已匹配它。
  更高的覆盖率要靠网站侧的 D1（跑 `gen-summary.mjs`），**不要改上游 catalog.json**
- 下载一旦开始不能取消（要在分片循环里加协作式取消标志，得单独做并上真机测）
- `Hero.featured()` 仍是空的：首页完全由星标算法决定，「精选位」还没有策划表
- 「字号」设置项（标准 / 大）未做：`DesignCanvas` 把 fontScale 钉在 1，系统调大字体不生效
- v1.0.0 已下架（旧品牌名）；已装 v1.0.0 / v1.0.1（debug 签名）的机器要装新密钥签的包，
  **必须先卸载** —— 之后再不用卸载

---

## 10. 文档索引

| 想了解 | 看 |
|---|---|
| 数据怎么流、安装怎么走 | `docs/ARCHITECTURE.md` |
| 颜色 / 字号 / 焦点环 / 羽化算法 | `docs/DESIGN-SYSTEM.md` |
| 某个视图的坐标与结构 | `docs/SCREENS.md` |
| 怎么编译、怎么在电视上调试 | `docs/BUILD-AND-TEST.md` |
| 为什么是现在这个设计（含被否定的方案） | `docs/DECISIONS.md` |
| 对外介绍 / 项目页正文 | `docs/INTRO.md` |
| 项目页正文（多语言，英文为默认） | `README.md`（English，GitHub 首屏）· `README.zh-CN.md`（中文） |
| 视觉真源 | `app/src/main/java/app/openapk/Ui.kt` |
