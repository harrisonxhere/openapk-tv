# 决策记录

> 只记「为什么是现在这样」以及「什么被否定了」。当日过程细节不进仓库。
> 阅读建议：想知道视觉为什么长这样，看 §3；想知道技术选型，看 §2。

---

## 1. 身份与合规（2026-11-14）

**上游** `wingedpanther/openshelf`，GPL-3.0-**only**，单人项目 8 个 commit。
本项目是汉化 + 国内源 + 换品牌的衍生版。

GPL 原文核实后的结论（决定了后面所有命名行为）：

| 条款 | 要求 | 落地 |
|---|---|---|
| §5(a) | 显著声明修改 + 日期 | `README.md` 顶部声明块 + `NOTICE.md` |
| §5(b) | 显著声明按本许可证发布 | 同上 |
| §5(c) | 整体仍 GPL-3.0，不能换证 | `LICENSE` 原样 |
| §5(d) | 交互界面显示 Appropriate Legal Notices | 设置页「关于」→ `about_help` 中英文都写了「非官方衍生版 + 日期 + GPL-3.0」 |
| §6(d) | 分发 APK 须同渠道提供源码 | Releases 必须带源码 |
| §7(e) | 商标权不随 GPL 授予 | **必须改名换标**，不能继续叫 Open Shelf |

**定名**：用户 2026-11-14 16:07 定为 **OpenAPK TV**（英文），此前给过的中文候选（「开架」等）未采用。
定名后一次性完成技术标识脱钩：`namespace` / `applicationId` / 6 个 kt 的 package / 源码目录 /
`rootProject.name` / User-Agent / Manifest label / 22 处界面自称。

**保留不变的 11 处 "Open Shelf"**：全是来源说明性质（NOTICE 来源段、README 衍生声明、`about_help`）。
这不是遗漏，删了反而违反 §5(a)。

**图标**：用户提供 Gemini 生成的猫耳电视图（黑底白壳 + 四色象限）。
`art/generate_icons.py` 用 floodfill 从四角抠掉连通黑底（保住屏幕内深色边框，主体 bbox 不裁切），
生成 12 张：5 档 launcher + 5 档 banner（16:9 黑底 + 图标 + Geist「OpenAPK TV」，满足 TV-BN 要求横幅含应用名）+ 2 张 mark。

> TV 规范要点：launcher 基准 80dp（不是手机的 48dp），xxxhdpi 要 320×320；
> 1080p 主屏上 banner 实际只渲染 192×108，所以横幅里的字必须够大。

---

## 2. 技术选型

| 决策 | 理由 | 被否定的方案 |
|---|---|---|
| 不引入 Navigation / ViewModel / Room / Retrofit / Coil / Hilt | 8 个视图、8 个偏好键、2 类网络请求，全局 `object` 就是依赖图；加库会拉高 APK 体积与镜像可达性风险 | 标准分层架构（对这个体量是过度设计） |
| 用 `LocalDensity` 缩放实现设计坐标 | 1280×720 设计稿的像素值可直接写成 dp，比例在任意电视上一致 | `BoxWithConstraints` 里手动换算比例（每个视图都要乘系数，必错） |
| 焦点环自己画（`Modifier.ring`） | TV Material 的 Border+Glow 在浅色白卡上糊成一片；自制可显式留 `gap` 间隔，深浅两主题都清晰 | 用 `Surface` 的 focused 状态 |
| 语言切换不重建 Activity | `createConfigurationContext` 换 `Resources` + `rev++` 触发重绘，不闪屏、不丢状态 | `AppCompatDelegate.setApplicationLocales`（要引 appcompat）、`recreate()`（会白屏） |
| 镜像三级回退，原链兜底 | 实测 `gh-proxy.com` 174KB/s、`ghproxy.net` 96KB/s、`cdn.jsdelivr.net` 与 `raw.gitmirror.com` 已不可用；公共代理随时会挂 | 单一镜像硬编码、改数据源为 Gitee（等于重做上游未开源的抓取管线） |
| 默认「自动」按系统语言选源，而不是默认全走镜像 | 中文电视盒子大多在国内网络；英文系统多半在墙外，绕公共代理只会更慢。语言是「这台机器在哪」最省事的代理指标，用户又能随时在设置里钉死 | 默认全走镜像（海外用户白白变慢）、按 IP 探测（要联网、首启即超时、隐私上也不好解释） |
| 图片不用 Coil | 需要「候选 URL 逐个尝试 + 解码失败也算失败 + 首帧不闪」，自写 70 行即可 | Coil 自定义 Fetcher（依赖重、调试成本高） |
| 应用描述保持英文 | catalog 是上游生成管线产物，改了无法同步 | 机翻写回 catalog.json（污染数据源，不可逆） |

---

## 3. 界面演进（v1 → v9）

用户否定了六版才定稿，每次否定都指向同一个问题：**这不是电视**。

| 版本 | 做法 | 结果 |
|---|---|---|
| v1 | 左侧固定 rail + 全局状态条 + 双栏表单 | **否决**：「根本不像电视的设计」「还不如原版」——做成了网页控制台 |
| v2 | 回到原版 TV 骨架：顶栏胶囊 tab + 左大封面 hero + 横向卡带 + Leanback 设置 | 通过，被认为「骨架对了」 |
| v3 | 换 M3 for TV 视觉语言：tonal palette、8dp 网格、Roboto 字阶、Material Symbols、Border+Glow 焦点 | 通过 |
| v4 | hero 改「三卡并排轮播，中间大」 | 用户要求 |
| v5 | 去掉轮播右侧文字栏，只留关键信息；三卡铺满 1152 | 用户要求 |
| v6 | 左竖导航 + 动态背景 | 用户要求 |
| v7 | 用户评「毫无设计感」→ 视觉语言重做：海报进「暗房」 | 否决 v6 |
| v8 | 玻璃浮层（参考 Flix）：大卡 + 右侧两小卡 + Chip 行 + 横排 5 卡 | **当前 Android 界面的基准** |
| v9 | 详情页：去顶栏、左上返回、右栏「也可以看看」 | 已出稿，**尚未落 Kotlin** |

### v8 之后用户逐条修正（都已落地）

1. **「不要有最外面的圆角边框，直接就是背景」** —— 悬浮玻璃面板的圆角 / 描边 / 投影全部删除，`Panel` 退化成空 `Box`，内容直接坐在 `Wall` 色雾上。
2. **「增加两边的距离」** —— 根 padding 从 `horizontal 30dp` 加到 **64dp**，内容宽 1220 → **1152**，所有视图内部 x 坐标同步重算（883 / 728 / 748 等）。
3. **「不要点击就安装，点击之后到详情页」** —— 卡片 `onClick` 从 `Installer.start` 改为 `openDetail(id)`；安装只在详情页右栏按钮触发。
4. **「详情页的横幅放到下面」** —— 详情页由「横幅在上」改为「信息在上、横幅在下」，并让横幅 `weight(1f)` 吃掉剩余高度（固定 250dp 时底部留 155dp 死白）。
5. **「设置中加入修改语言」** —— 新增「界面语言」行（跟随系统 / 简体中文 / English），即 §2 那套不重建 Activity 的方案。
6. **「不用显示导航，左上角显示返回，不显示 logo」** —— 详情页 v9 原型：整条顶栏移除，只留返回胶囊 + 面包屑 + ESC 提示。

---

## 4. 视觉细节决策（被追问过的那些）

| 现象 | 决策 | 代价 |
|---|---|---|
| 首页大卡留白，图片四周要干净 | 用 `Fit` + 左右羽化 + 边缘色渐变，**不裁图** | 宽高比差异大时仍能看出居中，靠羽化掩盖 |
| 白底 banner 导致背景炭黑 | `vivid()` 提纯：饱和度 0.48–0.78、明度 0.34–0.58，灰色强制换成红/青/蓝 | 部分应用的主色不再"真实" |
| 分类磁贴背景字标太清楚 | 取 32px 缩略图放大（降采样糊） | 真模糊做不到，只能近似 |
| 浅色主题白卡贴白底 | `cardShadow()` **只在浅色**加投影；深色靠描边 + 色雾 | 两套视觉逻辑，改卡片要记得两边看 |
| 详情页横幅占比过大 | 已从固定 250dp 改为 `weight(1f)` 撑满 | `590 = 720-30-70` 改边距要同步 |
| 语言名要不要翻译 | 「简体中文」「English」两端一致，不翻译；只有「跟随系统」跟着翻 | 无 |
| 遥控器怎么选分段控件 | 只有一个确定键，所以 `Seg` 是「点一次跳一档」循环 | 想直接选第三档要点三次 |

---

## 5. 明确不做的事

- **不做实时爬取 / 在线目录**：目录是 11-11 快照，产品定位是策展入口。要做等于重写上游未开源的管线。
- **不做账号 / 收藏云同步**：「收藏」目前是 0 和 toast 演示，没打算接后端。
- ~~不做应用截图预览区~~（2026-11-30 撤销）：当初的判断是「`shots` 大部分为空」，但实际有 83 款带截图、
  35 款带 4 张，详情页那 180dp 高的区域放别的东西更没信息量。改为三层取图 + 点开看大图，见 §7。
- **不改 `applicationId`**：已与上游区分，再改会让已装用户变成孤儿。
- **不为了"能装上"放宽签名校验**：`certSha256` + 同包异签检测是安全边界。

---

## 6. 多语言简介同步（2026-11-29）

**问题**：简介（一句话介绍）的真源在网站 D1 的 `app_summary`（`human > project > ai`），
电视端只读 APK 里打包的 `catalog.json`，`note`/`desc` 多数是英文，中文用户看不到中文。

**决策**：两条独立通道，不合并、不互连。

| 通道 | 文件 | 谁写 | 变更多快 | 客户端 |
|---|---|---|---|---|
| 版本 | `updates.json.gz` | `tools/fetch_updates.py` | 每天 | 冷启动 + 每 6 小时，ETag |
| 简介 | `summaries.json.gz` | `tools/fetch_summaries.py` ← 网站 `/api/summaries-export` | 几个月 | 同样 ETag，内容不变 304 |

同一个 `updates` release 下两个资产，客户端两套缓存互不干扰。整文件替换（不做增量合并），
`revision` = 内容 sha256，写盘走 `.tmp` + rename。

**被否定的方案**：

- **把 `summary` 塞进 `updates.json` 的每条记录**：`UpdateIndex.Latest` 的语义是「版本和内置不同」，
  `effective()` 遇到同版本直接返回，简介根本到不了 UI；而且「只改简介」的条目会被
  「沿用上一份索引」的 `tag > catalog.version` 判据丢掉。更根本的是频率错配——改一句措辞
  让全量设备的版本索引重下。
- **电视端直连 D1**：D1 没有对外 SQL 端口，也不想把 Cloudflare 账号级 Token 放进电视端仓库。
- **给导出接口加密钥**：内容本来就在网站上公开渲染，加密钥只多一个「Cloudflare 没配 →
  CI 静默拿不到 → 简介永远不更新」的失败面（`RELEASE_HOOK_SECRET` 已经踩过）。
- **发版时把全量简介打进 `catalog.json`（M2）**：4.2 MB 的资产已经是冷启动最慢的一环，
  再加 300+ KB 只买到「首装且未联网」这一个窄场景。客户端有本地快照后收益趋近于零，暂不做。

**契约**（`/api/summaries-export` 与 `summaries.json` 同一形状）：

```json
{ "schema": 1, "revision": "<内容 sha256 前 12 位>", "generated": "<ISO>",
  "apps": { "<app id>": { "zh": "…", "en": "…" } } }
```

只出 `zh` / `en` 两种语言，不出 `source` / `src_hash` / `model` 等库内字段。
`since` 参数按 `datetime(?)` 比较——`updated_at` 存的是 `2026-11-29 10:00:00`（空格、无 Z），
直接和 ISO 的 `…T00:00:00Z` 比字符串会把当天的更新全漏掉（实测：0 条 vs 2639 条）。

**客户端展示**：`Summaries.text(app)` → `desc` → `note`。取不到快照（离线首装 / 没配地址）
就退回原来的英文原文，不会空、不会崩。语言跟界面语言走（`Locale.getDefault()`，`L.init()` 之后
它就是 App 内选定的语言），zh 一律用 `zh` 那份（繁体用户也读简体，只有两种语言）。

**内置兜底层（M2，2026-11-29 追加）**：`tools/bundle_summaries.py` 把当前 D1 的中文简介
落成 `app/src/main/assets/summaries-zh.json`（1317 条 / 99.5 KB，**入库**），随 APK 发布。
客户端只在「磁盘上没有网络快照」时读它（首装 / 从没联网成功），之后一律以网络快照为准。

- 不塞进 `catalog.json`：那要动 3,583 条的解析路径、`BinCache.FORMAT` 得 +1，且每次发版
  往 git 里多一个 4.3 MB blob；独立文件只有 99 KB，坏了删掉不影响主流程。
- 入库而非 CI 现场生成：APK 里有什么，源码树里就有什么，能 blame 到每句话的来源，
  网站挂了也能发版。代价是数据滞后，但联网一次就被快照覆盖，滞后无害。
- 覆盖率就是 D1 当时的覆盖率（1317/3583 ≈ 37%），剩下的仍显示 catalog 里的英文 `note`。
- 发版前跑一次脚本才会有新数据；忘了跑只是内容旧，不影响功能。

**回滚**：删掉 `tools/fetch_summaries.py` 的 workflow 步骤即可停止更新；客户端把
`tvhub.summaryIndexUrl` 留空就整体关闭，不发任何请求。

---

## 7. 详情页截图条：滚动 + 看大图（2026-11-30）

**问题**：截图原来只取前 3 张，第 4 张直接被丢掉；而且缩略图只有 180dp 高，
手机截图里的字一个都看不清——「它长什么样」这件事只做了半截。

**决策**：

| 情况 | 排法 | 理由 |
|---|---|---|
| 1–3 张 | 等高、按原比例、整组居中铺满 | 3 张 16:9 约 127dp 高，正好填满这条带子，不留白也不挤 |
| 4 张以上 | 满高（约 163dp）+ 横向滚动 | 4 张铺满宽度只剩 95dp，图上文字全糊；满高后每张约 327dp 宽，看得清 |

判据写成 `fitH < availH * 0.62`：4 张 16:9 是 0.52、3 张是 0.69，0.62 取在两者之间，
以后目录里多几张截图不用再改阈值。

- **每格都是焦点目标**：OK 键打开全屏看图（左右键换图、返回关闭）。电视上缩略图再大也只是缩略图，
  真正的细节只能靠放大。
- **全屏看图走 `Dialog` 独立窗口**：画布是 1280×720 的等比缩放框，叠在里面的「全屏」在手机上
  仍被安全区裁着；Dialog 满到物理屏幕，竖图能顶到上下边。大图单独解码 1280 宽。
- **焦点要在根节点上吃掉左右键**：看图页根节点可聚焦，`onPreviewKeyEvent` 里处理方向键；
  否则 D-pad 会先把焦点挪到别的元素上，图不跟着换。
- **焦点提示要跟图走**：`C.Ring` 在有主题里是近黑、无主题里是白，压在截图上常常看不见，
  所以再画「3dp 白带 + 内侧 1dp 深线」两条内描边，深色/浅色截图总有一条兜住。
  **不要**按图片平均亮度二选一：深色卡片风的截图平均亮度偏高，会被判成「亮」而画出近黑边，
  等于没画（实测踩过，`uiautomator dump` 看到焦点在格子上、像素扫描却找不到任何描边）。
- **返回键的 DOWN 指到第一张**：左栏除了截图没有可聚焦元素，几何搜索会从「返回」直接跳到
  右栏的安装键，截图条就成了没人进得去的死角。

**没做**：不做双指/长按缩放，不做图片内部平移。TV 上方向键没有「捏合」语义，
全屏 Fit 已经是这块屏幕能给的最大像素；真要再放大，得引入缩放状态机，收益不抵复杂度。

---

## 8. 下载走 Range 分片并行（2026-11-30）

**问题**：用户反馈「换成国内镜像，下载速度也一般」。

**先量再改**（同一条线路，拉同一个 30 MB Release）：

| 场景 | 实测 |
|---|---|
| 本机带宽基线（国内 CDN 单流） | 15.5 MB/s |
| `gh-proxy.com` 单连接 | 124 KB/s |
| `ghproxy.net` 单连接 | 0.7 KB/s |
| 直连 GitHub | 20 s 0 字节 |
| `gh-proxy.com` 4 / 8 / 16 路 | 568 KB/s / 1.27 MB/s / 1.87 MB/s |

结论：**瓶颈是「一个 TCP 连接能跑多快」，不是用户带宽，也不是镜像总出口**
（并发上去速度就线性涨）。原来 `Installer` 只开一条连接，所以永远卡在 120 KB/s 那一档，
34 MB 的包要 4 分半。

**做法**：≥4 MB 的包切成 `size/96`（clamp 1–8 MB）的片，8 条（≥24 MB）或 4 条连接从一个队列里抢片，
各自 `RandomAccessFile.seek()` 写自己的偏移；`.part.meta` 记录每片进度，2 s 落一次盘。

- **切片而不是均分**：先按「均分给 6 条连接」实现并实测，34 MB 的进度是 9 s 28% → 26 s 59% →
  42 s 80% → 58 s 89%，**越到后面越慢**：各条连接速度差 3–5 倍，快的下完闲着，最后只剩一条在爬。
  换成抢占式切片 + 1 MB 片后，31 s 71% → 43 s 98%，收尾不再塌。
- **连接复用**：读完不 `disconnect()`，把 socket 还回池子，下一片只付一个 RTT（否则每片 1–2 s TTFB，
  96 片光握手就吃掉半分多钟）。
- **分片要能跨候选续**：同一个 Release 的字节一致，所以 `.meta` 只认 `size` 和切片规则，
  不认 URL；镜像 A 失败换镜像 B 时接着下，不用从头来。
- **不认 Range 就退回单流**：镜像回 200 时 `.part` 已经被预分配到完整大小，单流不能按长度续传，
  必须删掉重来（`RangeUnsupported` 内部信号）。

**实测**（模拟器，34.1 MB / 6 路）：**~48 s**，约 0.71 MB/s，是单流（274 s）的 5.7 倍；
中途 `force-stop` 后重启从 21% 续上，产物字节数与 catalog 一致，签名校验通过、系统安装框正常弹出。

**没做**：不做动态拆片（队列见底时把最大的一片再劈开）。收益只体现在最后 1–2 片，
要引入在途片登记和取消逻辑；现在的片大小已经把尾巴压到可接受。

### 8.1 真机上把 8 路坐实（2026-11-30 晚）

模拟器只有 2 条 vCPU 且网络栈是 NAT 直通，看不出「开多少路才划算」。真机（小米电视
MiTV-NSOP0，4 核 A55，2.4G Wi-Fi）用同一个 30.3 MB 的包交替各跑 3–4 次：

| 路数 | 耗时中位数 | 平均速率 | 平均 CPU |
|---|---|---|---|
| 4 | 27.2 s | 1.09 MB/s | 0.77 核 |
| 6 | 19.2 s | 1.55 MB/s | 0.82 核 |
| 8 | 13.4 s | 2.17 MB/s | 1.14 核 |

三条结论，都改到了代码里：

- **分档线下移到 24 MB**（原来 96 MB 才给 8 路）。目录里绝大多数包在 24 MB 以上，
  按旧阈值等于把收益全让掉；8 路连续 5 次都没有触发镜像 429。
- **CPU 不是瓶颈**：每 MB 的 CPU 时间在 4/6/8 路下都是 ~0.5 CPU 秒，开销在 TLS 解密和落盘。
  8 路多出的那部分只是「单位时间搬得更多」，不是额外浪费。
- **首访瓶颈在镜像回源**：镜像还没缓存这个 Release 时，单次 28–32 s，与路数无关；
  缓存之后同样的包掉到 10–17 s。客户端加连接解决不了镜像到 GitHub 那一段。

**验证字节正确性**：把设备上下载的文件 `exec-out` 拉回来（**不能用 `adb shell`，PTY 会把
`\n` 转成 `\r\n` 把文件撑大 0.75%**），`apksigner verify` 的 v2/v3 通过；6 路与 8 路的产物
sha256 完全相同（`bc9bd090ed71…`），说明分片拼装与连接数无关、字节级一致。

**没做**：没做「按实测带宽自动升降路数」。8 路在 2.4G Wi-Fi 上已经稳定跑赢，再自适应要引入
探测下载和状态机，收益不抵复杂度；真遇到镜像限流，`.meta` 续传已经能把损失兜住。

**镜像本身也在漂**：同一天晚些时候在 PC 上重测同一条 `gh-proxy.com`，单流从 124 KB/s 掉到
45 KB/s，4 路里有一条只有 570 B/s（其余 ~190 KB/s）。这解释了为什么真机上同配置有时 13 s、
有时 50 s —— 连接之间的速度差能差 300 倍，快慢由镜像当下的边缘节点决定，跟路数、跟电视都无关。
这也是「抢占式切片」而不是「均分」的根本理由：任何一条连接都可能恰好摊上那个 570 B/s 的节点。

---

## 9. 安装态收尾与「有没有新版」的判据（2026-11-30 晚）

用户真机反馈两条：**装完了按钮还停在「正在安装」**；**有的应用装完仍提示有新版本，再装一遍还是提示**。
两条都是状态机问题，互不相关。

### 9.1 「正在安装」为什么不消失

`Job.Installing` 原来只靠 `InstallResultReceiver` 收尾。但 `STATUS_PENDING_USER_ACTION` 之后
安装是系统安装器在跑，**部分 TV ROM 不再回传终态**（小米这台就是）。于是 job 永久留在 `jobs` 里：
界面一直写「正在安装」，`busy()` 恒为真，这个应用再也点不动，除非杀进程。

三层兜底，缺一不可：

| 机制 | 覆盖的场景 |
|---|---|
| 包安装广播 `PACKAGE_ADDED / REPLACED / CHANGED` | 正常路径（终态广播丢了也能收尾） |
| `onResume` → `Installer.reconcile()` | 用户在系统安装界面装完就切回来，广播在进程被挂起时已经发过 |
| 3 min watchdog | 包根本没落地（用户中途取消/安装器异常），把按钮放回可点 |

广播到账后**故意等 350 ms 再 `tick++`**：PMS 刚写完包、`getInstalledPackages` 可能还是旧快照，
立刻重算会把新版本读成旧版本，界面闪一下「更新」又变「打开」。

### 9.2 为什么「装完还说有新版本」

判据原来写的是 **catalog 版本 vs 索引 tag**：

```kotlin
installed.versionCode < app.versionCode || UpdateIndex.isNewer(app)
```

右半个条件比的是「索引 tag 与 catalog 里打包那天的版本」，**跟机器上装了什么无关**。
装完索引那一版之后它依然为真 —— 于是详情页永远写「更新」，点一下又下一个同样的包，
装完再点还是「更新」。真机实证：Open Shelf 机器上是 0.12.1、catalog 记 0.9.0、索引 0.12.1，
旧版必显示「更新」。

改成比 **已装版本 vs 目标版本**（`UpdateIndex.needsInstall`）：

- `target() = latestTag(a) ?: a.version` —— 索引有更新的 Release 就用它，否则用 catalog 的；
- 版本号**只比公共前缀**：APK 的 `versionName` 常带 build 号（`1.2.3.456`）而 tag 只有 `v1.2.3`，
  多出来那段若参与比较，每次装完都会因为「比 tag 多一段」继续报更新；
- 两侧都解析不出数字（`nightly`、空）时退回 `versionCode` 比较，宁可漏报一次。

### 9.3 验证

真机 MiTV-NSOP0，1.0.6：

- Open Shelf（装 0.12.1 / catalog 0.9.0 / 索引 0.12.1）→ 按钮「打开」，点击**直接启动**，
  `adb logcat -s TVHubDl` 零日志（不再重复下载）；
- 「我的应用」页 11 款里标「更新全部 · 2 款」，与实际落后的两款逐一对应
  （`com.duanju.duanju_app` 0.2.64 < catalog 0.2.166、`com.github.tvbox.osc.tk`）；
- Obtainium 装 1.7.5（catalog 1.7.4、索引 1.7.5）显示「最新」—— 旧逻辑这里必报更新。

**没做**：索引里仍不带 `versionCode`（要下 APK 才拿得到），所以还是按 tag 的数字段比；
tag 完全不含数字时只能退回 `versionCode`，那种应用可能漏报一次。

---

## 10. 自更新为什么必须由发版主动去踢索引（2026-11-30 深夜）

v1.0.6 23:27 发出去，23:32 用户在另一台电视上点「检查更新」，回来的还是「1.0.5 已是最新」。

不是客户端缓存：`checkNow()` 本来就绕开 ETag 强制取全量，取到的确实是一份旧文件 ——
`updates.json` 的 `self` 段由 `update-index` 定时任务生成，最近一次在 12:53Z（发版前 2.5 小时），
`self.tag` 停在 `v1.0.5`。自更新只读这一个文件（当年为了不让每台电视都去打 `api.github.com`，
见 §4.7），所以索引不动，全世界都看不见新版。

**发的这一下不能靠 `release: published`**：Release 是 `softprops/action-gh-release` 用
`GITHUB_TOKEN` 造的，而 `GITHUB_TOKEN` 产生的事件不会再触发别的工作流。`workflow_dispatch`
是官方列明的两个例外之一，所以 `release.yml` 发完版直接 `gh workflow run updates.yml -f tier=hot`，
`permissions` 相应加 `actions: write`。

代价与边界：

- hot 轮只查「最近发过版」的仓库，但 `self` 段两条路径都会刷（`fetch_self` / `refresh_self`），
  所以一版 APK 的可见延迟从「最长 6 小时」降到「两三分钟」；
- 触发失败只写 `::warning::`，不让整个 release job 变红 —— 包和 Release 都已经发出去了，
  这时失败没有任何东西可以回滚，等下一轮定时即可；
- 校验过了：刷新后 `self.tag=v1.0.6`、`apk.size=3430315`（与 Release 附件一致），
  模拟器上那台装 1.0.5 的客户端设置页出现「发现新版本 v1.0.6 · 3.4 MB」，
  电视上装 1.0.6 的那台仍显示「当前 v1.0.6」。

---

## 11. 收录 BiliMusic：一个 Desktop 项目怎么进的 TV 目录（2026-12-01）

用户丢来 `licpp/BiliMusic-Desktop`，问库里有没有。没有 —— 目录是 2026-11-22 的快照，
而这个仓库 10-26 才建。补收为第 3,584 条（`app.bilimusic.large`）。

### 11.1 判据不看仓库名，只看 APK

仓库名叫「Desktop」，README 首屏也是 macOS / Windows 截图，按名字很容易判掉。
但 Release 里有 `Android_LargeScreen_universal.apk`，拆开清单：

```
package: app.bilimusic.large   versionCode 50000   versionName 0.5.0   minSdk 26
launchable-activity:          app.bilimusic.large.MainActivity
leanback-launchable-activity: app.bilimusic.large.MainActivity   ← 有 TV 启动入口
uses-feature-not-required:    android.software.leanback / android.hardware.touchscreen
native-code: arm64-v8a armeabi-v7a
```

`leanback-launchable-activity` 存在、`touchscreen` / `leanback` 都是 not-required，说明它既能上
TV 桌面，也不排斥手机。源码侧还有 `src/large-screen/`（`focus.ts` 焦点导航、`keyboard.tsx` 遥控器键位），
是真的做过十尺界面，不是把手机布局拉伸。**结论：够格进 TV 商店。**

### 11.2 一个条目只能装一个包，收大屏那个

同一版 Release 的 Android 产物有两个**不同包名**：

| 产物 | 包名 | 体积 |
|---|---|---|
| `BiliMusic_0.5.0_build1_Android_LargeScreen_universal.apk` | `app.bilimusic.large` | 37,589,223 |
| `BiliMusic_0.5.0_build1_Android_arm64.apk` | `app.bilimusic.mobile` | 23,101,534 |

收大屏 universal（含 arm64 + armv7），`abi` 记 `universal`；手机包不入目录 —— 同一款应用出现两条会比
「只有一条」更让人困惑，而 TV 商店里该装的是前者。字段全部与下载文件对账过：
`versionCode 50000` / `certSha256 fda2fb92…8756bc2` / 字节数 37,589,223。

### 11.3 素材：横幅用 TV 规范图，截图宁可空着

- 横幅 `assets/android/tv_banner.png`（320×180，Android TV 横幅的规范尺寸，是项目自己给 TV 配的图）；
- 图标 `src-tauri/icons/icon.png`（512²，183 KB）；`public/app-icon.png` 是同一张的 1024² 版（795 KB），
  列表里只有几十 dp，不必多传 600 KB；
- 截图**留空**：仓库里唯一一张 `docs/screenshots/bilimusic-desktop.png` 是桌面版界面（侧栏 + 表格 + 底部播放条），
  放进 TV 详情页会让人以为电视上长这样。与其放一张错布局的图，不如让详情页退回横幅大图 ——
  目录里 3,584 款本来也只有 83 款带截图，缺图不是缺陷。

### 11.4 顺手修掉的索引缺陷：大屏变体优先

收录时发现 `tools/fetch_updates.py` 的 `pick_apks()` 只按 ABI 优先级排序：

```
ABI_ORDER = arm64-v8a → armeabi-v7a → x86_64 → x86 → any
```

BiliMusic 的手机包名字里带 `arm64`、大屏包是 `universal`（→ `any`），于是**arm64 电视一定先命中手机包**。
而客户端 `UpdateIndex.effective()` 是拿索引里的 `apks` **整体覆盖** catalog 的，

```kotlin
apks = if (l.apks.isEmpty()) a.apks else l.apks,
```

所以用户在详情页点「更新」，下到的是 `app.bilimusic.mobile` —— 装完等于多出一个手机版应用，
大屏那份还停在旧版。签名校验也拦不住：两个包同一套密钥。

修法：先筛再排。`is_tv_variant()` 认 `large` / `leanback` / `android-tv` / `-tv` / `TV-` / `BitChordTV`
这几种写法（拆成两条正则：词按小写匹配，驼峰粘连的 `TV` 单独一支），命中的话只保留这些包。
不是给 BiliMusic 打补丁 —— 实测这**已经坑了三款目录里已有的应用**：

| 应用 | 旧选择（会装错） | 新选择 |
|---|---|---|
| BiliMusic | `..._Android_arm64.apk`（mobile） | `..._Android_LargeScreen_universal.apk` |
| Mangayomi | `...-android-arm64-v8a.apk` | `...-android-tv-arm64-v8a.apk` |
| VeneraNext | `...-android-arm64-v8a.apk` | `...-android-tv-arm64-v8a.apk` |
| BitChord | `BitChord-v1.10.1_arm64-v8a.apk` | `BitChordTV-v1.10.1_arm64-v8a.apk` |
| LocalSend（对照） | 三个 ABI 包 | 不变 |

边界：

- 判据是名字，不是清单。名字里带 `large` 却跟大屏无关的包会被误筛 —— 代价是那一版装不上，
  而不是装错，属于可接受的错法；
- 筛完不再回落到手机包：某些 TV 构建只覆盖部分 ABI（比如只有 arm64），x86 盒子上会装不上。
  这是刻意的 —— 回落必错，装不上至少会在 `Job.Failed` 里说清楚；
- 索引要等下一轮 `fetch_updates` 才换过来，已生成的 `updates.json` 不改。

---

## 12. 从仓库源码补截图，且横屏优先（2026-12-01 晚）

目录 3,584 款里只有 83 款带截图 —— 上游抓图只认 fastlane 和 `res/drawable*/banner.png`，
其余项目把图放在 `docs/`、`screenshots/`、`assets/` 里就抓不到。`tools/fetch_art.py` 补这一层。

### 12.1 成本：每个仓库 1 次请求

`GET /repos/{repo}/git/trees/HEAD?recursive=1` 一次带回全仓库路径 + 字节数，
不 clone、不逐目录列举，在本地打分挑图。匿名 60 次/小时 → 全量 3,500+ 得带 `--token`。

两处必须记住的坑：

- **响应要 gzip**：readest 的树 1.9 MB，国内链路 50 秒，还常在 60 秒超时处被掐断
  （报出来是 `[Errno 2] No such file or directory`，很像文件缺失，其实是读流断了）。
  加 `Accept-Encoding: gzip` 后 180 KB、20 秒；再加 3 次重试兜底。
- **分批落盘**：一开始跑完才写 catalog + 缓存，进程一断（或被额度打断）就白烧几十次请求。
  改成每 10 个仓库落一次盘。

### 12.2 打分：路径 > 文件名 > 序号

- 目录命中 `screenshot|screens|shots|preview|gallery|demo` +4；fastlane 的
  `phone/tenInch/sevenInch/tvScreenshots` +3；文件名命中 `shot|screen|preview|demo` +2；
  `docs/` +1；带数字 +1；`res/` 里的 −1；层级过深 −1。低于 3 分不要。
- 排除：图标 / logo / 角标 / 壁纸 / 屏保 / 缩略图 / 商店截图模板 / 贡献指南配图 /
  赞助二维码（`zfb`、`alipay`、`wechat`）/ 遥控器示意图（`control`、`remote`）/ `aerial`。
  这套词表是被实数据打出来的：`lizongying/my-tv` 的 `screenshots/` 里只有支付宝码、
  遥控器图和「感谢」图，全被这套规则挡掉，宁可不放图。
- 体积窗口 15 KB–4 MB，同类按自然序号排（`Screenshot_10` 不会跑到 `9` 前面）。

### 12.3 横屏优先（用户 2026-12-01 明确）

树接口**不给宽高**，所以挑完候选后对前 10 张各取 16 KB 头（`Range: bytes=0-16383`），
只解析文件头不下载整图：

| 格式 | 位置 |
|---|---|
| PNG | `IHDR` 的 16..24 字节 |
| JPEG | 扫到 `SOF0-3/5-7/9-11/13-15` 段的 height/width |
| WebP | `VP8X` / `VP8` / `VP8L` 三种头 |

按横屏（宽 ≥ 高 × 1.15）→ 近方形 → 竖屏分三档排序；**横屏不足 3 张时才拿竖屏补**。
竖图在 16:9 的截图条里两侧全是留白，正是用户说的「尽量要横屏」要避免的。

实测：

- LocalSend 原来挑 5 张 9:16 手机商店图，改成 3 张 2560×1440；
- hiddify 从手机竖图改成 `desktop-en/fa.webp` + `demo-en/fa.webp`（1288×803 / 1600×1000）；
- dumbtv 5 张全是 1280×720；
- readest 仓库里本来就只有 1242×2208，挑不出横屏 → 保留竖图，并在缓存里记
  `portrait_final`，以后不再重挑（否则每小时白跑一遍）。

### 12.4 边界

- 是路径+文件头的启发式，不是看图。名字像截图、内容是示意图的仍可能漏网，
  所以词表里才堆了 `control/remote/aerial` 这些具体词；
- 每款新图最多 5 张（用户定的上限），全站补满后 `catalog.json` 会从 4.3 MB 长到 ~5.5 MB，
  首启解析慢一点，之后走 `BinCache` 不受影响；
- URL 统一用 `/HEAD/` 引用，仓库改默认分支名不会失效。
