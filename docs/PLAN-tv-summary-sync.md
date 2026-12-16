# 计划：让电视端同步 D1 的多语言简介（summary）

## 背景

- 应用的多语言简介（中/英文一句话介绍）目前只存在 Cloudflare D1 的 `app_summary` 表里（`locale` 分 `zh`/`en`，`source` 分 `human` > `project` > `ai` 优先级），由 `openapk-web/scripts/gen-summary.mjs`（AI 翻译/改写）和 `openapk-web/scripts/sync-d1.mjs`（项目原文）两条路径写入。
- 网站（`openapk-web`）直接读 D1，所以网站上能看到双语简介。
- 电视端 App（`openapk-tv`）完全不连 D1，只读打包进 APK 的 `app/src/main/assets/catalog.json` 里的 `note`/`desc` 原文字段（通常只有一种语言，多数是英文），所以电视端看到的简介经常没有中文。
- 版本更新检测（"是否有新版本"）已经有一条现成的、经过验证的增量同步链路：`openapk-tv/tools/fetch_updates.py` 定期生成 `data/updates/updates.json(.gz)` → 电视端 `UpdateIndex.kt` 联网后增量拉取（带 ETag）、离线退回本地缓存。本计划让"多语言简介"复用同一条链路，而不是另起一套机制。

## 目标

1. **发版时同步**：`catalog.json` 打包快照时就带上当前 D1 里最新的 `summary: {zh, en}`，保证离线/刚安装的用户也能看到发版那一刻最新的翻译。
2. **联网增量同步**：`updates.json` 的每条应用记录里也带上 `summary` 字段（当 D1 里的翻译比上次快照更新时），电视端联网后不必等下次 App 发版就能拿到最新翻译。
3. **不破坏现有版本检测的及时性和可靠性**：这是在现有机制上"追加字段"，不改动 `fetch_updates.py` 的分层检查节奏、不改动 `UpdateIndex` 的 ETag/缓存机制。
4. **不让电视端直连 D1**：D1 没有对外暴露的 SQL 查询端口，也不希望把 Cloudflare 账号级别的 API Token 下放到 `openapk-tv` 仓库的 GitHub Actions 里。改为让 `openapk-web` 暴露一个只读 HTTP 接口，`fetch_updates.py` 像请求其他 HTTP 资源一样请求它。

## 架构决策：新增一个只读接口 `GET /api/summaries-export`

- 位置：`openapk-web`（Cloudflare Workers 项目），和现有的 `/api/release-hook` 是同一类"站外脚本调用网站 API"的先例。
- 返回内容：全量或增量的 `{ appId: { zh?: string, en?: string, updated_at: string } }`。
- **访问控制：待确认**——倾向于参考 `release-hook` 的 `RELEASE_HOOK_SECRET` 模式，加一个共享密钥（新环境变量，例如 `SUMMARIES_EXPORT_SECRET`），请求时通过 header 或查询参数带上；因为内容本身已经是网站公开展示的文本，安全风险不高，但加密钥成本很低、能避免接口被公开探测到后被第三方抓取/高频调用。如果执行时决定不加认证，跳过所有 `SECRET` 相关的步骤即可，不影响其他部分。
- 增量参数：接受一个可选的时间戳查询参数（例如 `?since=2026-11-20T00:00:00Z`），只返回 `app_summary.updated_at` 比它新的记录；不传则返回全量（供 `catalog.json` 发版打包时用全量，`fetch_updates.py` 日常轮询时用增量，减少传输量）。

## 分任务清单

### 任务 1 —— `openapk-web`：新增 `/api/summaries-export` 只读接口

文件：新增 `app/routes/api/summaries-export.tsx`（或项目现有的 API 路由目录下，参照 `release-hook` 路由的写法和位置）。

要求：
1. 路由注册：在 `routes.ts` 里新增一条，和 `/api/release-hook` 同级别注册（只注册一次，不需要中英文/多语言前缀，这是纯 API 端点）。
2. 查询参数：`since`（可选，ISO 时间字符串）。
3. 鉴权（如采用密钥方案）：从环境变量 `SUMMARIES_EXPORT_SECRET` 读取密钥，请求需在 header 带 `Authorization: Bearer <secret>`（和 `release-hook` 现有校验方式保持一致，复用同一段校验代码/工具函数，不要重复发明）。
4. 查询逻辑：
   ```sql
   SELECT app_id, locale, text, updated_at FROM app_summary
   -- 如果有 since 参数：
   WHERE updated_at > ?
   ```
   按 `app_id` 分组，拼成 `{ [app_id]: { zh?, en?, updated_at } }`（取每个 app_id 下 zh/en 各一条，`updated_at` 取两者中较新的一个，或分别保留——实现时两种都可以，倾向分别保留 `zh_updated_at`/`en_updated_at` 更精确，但简单起见也可以只取较新的一个统一值，视实现复杂度取舍）。
5. 返回 `Content-Type: application/json`，可以直接返回（数据量级別：全量约 2900 条以内，不需要分页/流式）。
6. 不需要写操作，只读 D1，不影响现有的 `loadD1()`/`loadApps()` 逻辑，新增代码应与现有 `catalog.server.ts` 解耦（可以直接在路由里新写一次 `DB.prepare(...)` 查询，不必强行复用 `loadD1()` 的大查询）。

验收：本地 `npm run dev` 后能 `curl http://localhost:5173/api/summaries-export` 拿到 JSON；部署后能 `curl https://openapktv.com/api/summaries-export` 拿到同样结构的数据（带密钥时需要带对的 header）。

### 任务 2 —— `openapk-tv`：`tools/fetch_updates.py` 新增"拉取简介"步�骤

现状：脚本按分层节奏（`--tier due/hot/all`）检查各仓库的 GitHub Release，产出 `data/updates/updates.json(.gz)`，每条记录目前结构大致是：
```json
{ "apps": { "<id>": { "tag": "...", "date": "...", "apks": [...] } } }
```

改动：
1. 新增一个函数，请求任务 1 的接口（例如 `fetch_summaries(since=None)`），用 Python 标准库 `urllib.request`（脚本现有写法一致，不引入新依赖），带上密钥 header（从环境变量读取，例如 `SUMMARIES_EXPORT_SECRET`，在 GitHub Actions Secrets 里配置，和 `GITHUB_TOKEN`/其他密钥同样方式传入）。
2. 调用时机：每轮运行（不论 `--tier` 是哪个档位）都调用一次这个接口获取增量简介（增量依据：读取上次运行记录的时间戳，可以复用现有 `data/updates-state.json` 调度状态文件，新增一个字段记录"上次简介同步时间"）。
3. 合并逻辑：把拉取到的 `summary` 数据，合并进输出的 `updates.json` 里每个应用的记录：
   ```json
   { "apps": { "<id>": { "tag": "...", "date": "...", "apks": [...], "summary": { "zh": "...", "en": "..." } } } }
   ```
   注意：**即使这款应用本身没有新版本**（不满足"比 catalog 快照新"的条件），如果它的简介有更新，也要出现在 `updates.json` 里（现在的逻辑是"只收录版本有变化的应用"，这里要扩展成"版本有变化 **或** 简介有更新"都要收录，否则简介更新永远不会被写进索引）。
4. 复用现有的"沿用上一份索引"bug 修复逻辑（写新索引前先读上一份 `updates.json`，本轮没拿到新结果的应用沿用上一轮）——这个逻辑要同样覆盖到 `summary` 字段，确保简介数据不会被某一轮"没查到"而冲掉已经同步到的翻译。
5. 失败处理：接口请求失败（网络问题、密钥错误等）时静默跳过本轮简介同步，不影响版本检测本身的产出（遵循脚本现有的"失败不阻断主流程"风格）。

验收：本地跑 `python tools/fetch_updates.py --tier due --dry-run`，确认日志里能看到"同步到 N 条简介更新"，且 `--dry-run` 不实际写文件；去掉 `--dry-run` 后检查 `data/updates/updates.json` 里确实出现了 `summary` 字段。

### 任务 3 —— `openapk-tv`：发版打包时，`catalog.json` 带上全量 `summary`

需要先确认：`catalog.json` 是哪个脚本生成的（根据之前的记录，可能是 `scripts/sync-data.mjs` 或类似的脚本，在 `openapk-tv` 仓库里，而不是 `fetch_updates.py`——`fetch_updates.py` 只产出增量 `updates.json`，不触碰 `catalog.json` 本身）。执行前先确认这个脚本的位置和现有逻辑。

改动：
1. 这个生成 `catalog.json` 的脚本里，新增一步：调用任务 1 的接口（不带 `since`，取全量），把每款应用的 `summary: {zh, en}` 写进 `catalog.json` 对应的 app 对象里（新增字段，不覆盖/删除现有的 `note`/`desc` 字段）。
2. 这一步只在"打包发版快照"时跑一次（不是每天的 `fetch_updates.py` 轮询），所以性能和调用频率不是问题，直接全量拉取即可。

验收：新生成的 `catalog.json` 抽样检查几款应用，确认有 `summary.zh`/`summary.en` 字段且内容和网站上看到的一致。

### 任务 4 —— `openapk-tv`：Kotlin 代码读取并展示 `summary`

文件：
- `app/src/main/java/app/openapk/Data.kt`（或者 `App` 数据类定义所在文件）：给 `App` 数据类新增可选字段 `summary: Map<String, String>? = null`（或者拆成 `summaryZh`/`summaryEn` 两个可空字段，依现有代码风格是用 `Map` 还是独立字段，参照同文件里其他类似结构决定），解析 `catalog.json` 时读取这个新字段。
- `app/src/main/java/app/openapk/UpdateIndex.kt`：
  1. `Latest` 数据类新增字段 `val summary: Map<String, String>? = null`。
  2. `parse()` 函数解析 `updates.json` 时，读取每条记录里的 `summary` 对象（结构同 `catalog.json` 里的一致）。
  3. `effective(a: App): App` 函数：现在只覆盖 `version/versionName/date/apks/releases`，新增逻辑——如果 `latest[a.id]?.summary` 非空，覆盖/合并到返回的 `App.summary` 字段上（原则：联网拿到的更新优先于内置快照，但不要在没有联网数据时清空内置的 `summary`）。
- 展示逻辑：找到现在 UI 里显示应用简介文字的地方（详情页、卡片等，根据当前语言 `L`/`Prefs` 判断是中文还是英文环境），改成优先取 `summary[当前语言]`，没有时按现有逻辑退回 `note`/`desc` 原文。需要找到现有"读取当前语言"的工具函数（类似网站的 `summaryOf`），确认电视端有没有对应的语言判断逻辑可以复用。

验收：真机或模拟器上，中文语言环境下查看一款"目前简介只有英文 note"的应用详情页，确认显示的是中文翻译（而不是英文 note）；无网络状态下冷启动，确认显示的是上次缓存/内置快照的简介，不报错、不空白。

## 待确认事项（执行前请决策，不要自行假设）

1. **`/api/summaries-export` 要不要加密钥认证**（`SUMMARIES_EXPORT_SECRET`）。本计划默认采用"加密钥"，如果决定不加，任务 1 里跳过鉴权相关步骤，任务 2 里也不需要传 header。
2. **`catalog.json` 具体由哪个脚本/在哪个 workflow 节点生成**，执行任务 3 前需要先定位这个脚本（可能叫 `sync-data.mjs`、`build-catalog.mjs` 或类似名字），不要假设文件名，先搜索确认。
3. **`App` 数据类里 `summary` 字段用 `Map<String,String>?` 还是拆成两个独立字段**，取决于 `Data.kt` 里其他多语言字段现有的写法风格，执行时参照就近代码保持一致，不要引入新的风格。
4. 现有 UI 展示简介文字的具体位置（详情页组件名、卡片组件名）需要先在 `Screens.kt` 或相关文件里搜索确认，不要假设组件名称。

## 明确不在本计划范围内的事

- 不改动 `UpdateIndex` 现有的版本号比较、ETag、缓存读写逻辑本身。
- 不改动 `sync-d1.mjs` / `gen-summary.mjs` 的现有翻译生成流程。
- 不在电视端引入对 Cloudflare D1 或 Cloudflare API 的直接访问。
- 不处理"全站翻译覆盖率不足"（D1 里 zh 记录少于 en）这个独立问题——那是另一项待办（跑 `gen-summary.mjs --all`），不属于本次同步链路搭建的范围。
</content>
