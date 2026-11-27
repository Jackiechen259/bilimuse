# 新增网易云音乐与 QQ 音乐歌词源 — 设计

- 日期：2026-11-26
- 状态：设计已确认，待实现
- 涉及端：Python 服务端（网页 / 桌面）、安卓

## 背景

当前歌词来源只有本地 LRC、B 站字幕与 LRCLIB。LRCLIB 对华语流行、冷门中文歌与
翻唱版本的覆盖不足，用户经常落入「没有找到歌词」或只能依赖 B 站 AI 转写。
网易云音乐与 QQ 音乐都有较全的中文曲库和可用的 LRC 同步歌词。

2026-11-26 已在当前网络实测两家接口：搜索、歌词下载、时长与歌手字段均可正常获取，
QQ 歌词需要 base64 解码。两家都是非官方网页接口，可能限流或改版，因此只作为
best-effort 来源，任何失败都退化成该来源不可用。

## 目标

1. 新增 `netease`（网易云音乐）与 `qq`（QQ 音乐）两个歌词来源。
2. 没有 B 站人工字幕时，LRCLIB、网易云、QQ 三个在线来源并行搜索，按统一分数择优。
3. 搜索面板聚合三个来源，候选标注来源，可任选一条并锁定。
4. 三端保持一致：Python 服务端与安卓各自实现同一套阶梯、打分与接口语义。
5. 保持现有原则：不伪造歌词、歌词永远不影响播放、失败只降级。

## 非目标

- 酷我、Musixmatch、Genius 等其他来源。
- 翻译、罗马音、逐字卡拉 OK。
- 需要登录态或 OAuth 的歌词接口。
- 改动 BTR、音轨选择、播放链路。

## 决策记录

| 决策 | 结论 |
| --- | --- |
| 接入来源 | 网易云音乐 + QQ 音乐 |
| 覆盖端 | Python 服务端 + 网页/桌面 + 安卓，三端同步 |
| 匹配方式 | 每次解析都让 LRCLIB、网易云、QQ 并行参与，按统一分数择优 |
| 人工字幕 | 仍然最高优先；存在 B 站人工字幕时不发在线请求 |
| 来源开关 | 新增 `lyrics_netease` / `lyrics_qq`，默认开启；`lyrics_online` 仍是在线总开关 |

## 实测接口（2026-11-26）

### 网易云音乐

搜索：

```
GET https://music.163.com/api/search/get
    ?s=<关键词>&type=1&limit=10&offset=0
Referer: https://music.163.com/
Cookie: os=pc
```

响应 `result.songs[]`：

- `id`：数字，作为来源内 id（对外统一转字符串）
- `name`：曲名
- `artists[].name`：歌手，按 `/` 拼接
- `album.name`：专辑
- `duration`：毫秒，归一化成秒

注意：缺少 `Cookie: os=pc` 时，响应会变成 `{"result":"<十六进制密文>"}`；
这种响应一律视为未命中，不尝试解密。

歌词：

```
GET https://music.163.com/api/song/lyric?id=<id>&lv=-1&kv=-1&tv=-1
Referer: https://music.163.com/
Cookie: os=pc
```

取 `lrc.lyric`（标准 LRC）。`nolyric == true`、`uncollected == true` 或歌词为空
都视为没有歌词。`tlyric`（翻译）与 `klyric` 不读取。

### QQ 音乐

搜索：

```
POST https://u.y.qq.com/cgi-bin/musicu.fcg
Referer: https://y.qq.com/
Content-Type: application/json

{
  "comm": {"ct": "19", "cv": "1859", "uin": "0"},
  "req": {
    "method": "DoSearchForQQMusicDesktop",
    "module": "music.search.SearchCgiService",
    "param": {
      "grp": 1,
      "num_per_page": 10,
      "page_num": 1,
      "query": "<关键词>",
      "search_type": 0
    }
  }
}
```

响应 `req.data.body.song.list[]`：

- `mid`：字符串 id（如 `001HGu5r2X2t6f`）
- `title`：曲名
- `singer[].name`：歌手，按 `/` 拼接
- `album.name`：专辑
- `interval`：秒

歌词：

```
POST https://u.y.qq.com/cgi-bin/musicu.fcg
{
  "comm": {"ct": "19", "cv": "1859", "uin": "0"},
  "req": {
    "method": "GetPlayLyricInfo",
    "module": "music.musichallSong.PlayLyricInfo",
    "param": {"songMid": "<mid>", "format": 1}
  }
}
```

`req.data.lyric` 是 base64 编码的 UTF-8 LRC，解码后再交给现有解析器。
`req.data.trans`（翻译）不读取。歌词为空视为没有歌词；当前**不判断** `req.retcode`。

**`songID` 不需要**：2026-11-27 对 `u.y.qq.com` 实测，仅凭 `songMid` + `format`
的 payload 返回了 1440 字符的 LRC，因此不查询 / 不携带 `songID`。

实测 QQ 偶尔对单关键词返回空列表，因此每个来源会尝试 2–3 个查询关键词。

## 数据模型

### 内部归一化记录

三家来源统一成同一种记录，便于复用现有打分与排序：

```python
{
    "source": "lrclib" | "netease" | "qq",
    "id": "<字符串>",
    "trackName": "...",
    "artistName": "...",
    "albumName": "...",
    "duration": 303.0,          # 秒，float
    "syncedLyrics": "...",      # 可空
    "plainLyrics": "...",       # 可空
    "instrumental": False,
}
```

LRCLIB 记录直接补齐 `source` 与字符串 `id`；网易云 / QQ 由 provider 层转换。

### 对外 API 变化

- `source` 新增 `netease` / `qq`，`source_label` 分别为「网易云音乐」「QQ 音乐」。
- 所有来源的候选 id 统一为字符串：
  - 搜索结果 `items[].id`
  - `meta.matched.id`
  - `pin.id` / `pin_id`
- 服务端接受数字或字符串 id，内部统一转字符串；数字字符串仍兼容旧网页。
- 搜索结果每项新增 `source` 字段；换源菜单新增两项。
- `meta.available` 增加 `netease` / `qq`（布尔）。
- `meta.matched` 增加 `source` 字段，便于前端显示。

### 偏好与缓存迁移

- `PIN_SOURCES = ("local", "bili", "lrclib", "netease", "qq", "demo")`。
- `lrclib` / `netease` / `qq` 的 pin 必须带具体 id；`bili` 可以只锁来源。
- 旧偏好里的数字 `pin.id` 读取时转字符串，写回时统一字符串。
- 解析缓存 `CACHE_VERSION` 升到 3；v2 缓存直接丢弃并重新解析。
  Python 与安卓各有一份 `CACHE_VERSION`，两端都要升到 3。
- 安卓偏好文件 `PREFS_VERSION` 升到 2；`pinId` 从 `Long?` 改为 `String?`，
  用宽松反序列化同时接受数字与字符串。读取 `v == 1` 的旧文件时保留
  `offsetMs` / `offsetMode` / `pin`，只把数字 id 迁移成字符串；其他版本才重置。
  Python 偏好没有版本字段，读取时同样把数字 `pin.id` 转成字符串。

## 解析阶梯

```
本地 LRC
  → 用户 pin
  → B 站人工字幕
  → 在线并行择优（LRCLIB / 网易云 / QQ 音乐）
  → B 站 AI 字幕
  → none
```

规则：

1. 本地 LRC、pin、B 站人工字幕逻辑保持不变。
2. 存在 B 站人工字幕时直接返回，不发任何在线搜索请求。
3. 没有人工字幕时，在线阶段并行执行：
   - LRCLIB：现有 4 条查询计划；
   - 网易云：最多 3 条关键词搜索；
   - QQ：最多 3 条关键词搜索。
4. 在线阶段总预算 10 秒：搜索阶段最多 7 秒，歌词拉取阶段最多 3 秒；
   晚到的结果取消，已完成的结果照常参与。
5. 三家结果归一化后合并，用统一打分排序；取前 5 条。
6. 前 5 条中还没有歌词正文的（网易云 / QQ），并行拉取歌词，最多 5 个请求；
   按排名顺序取第一条有可用歌词的记录。
7. 命中的结果若 `synced=true`，继续用本视频的 B 站 AI 字幕做自动偏移校准，
   逻辑与现在 LRCLIB 完全一致。
8. 在线阶段全部未命中 → B 站 AI 字幕兜底 → `none`。

查询关键词（网易云 / QQ 各自独立执行）：

- 候选 1：`<track> <artist>`（artist 为空则只用 track）
- 候选 2：`<track>`（与候选 1 不同才加）
- 候选 3：`clean_title(title)`
- 归一化后去重，最多 3 条。

并发与超时：

- LRCLIB 并发 4、单轮预算 7 秒（沿用）。
- 网易云并发 2、QQ 并发 2，单请求 6 秒，不重试。
- 429 / 5xx / 加密响应 / 非预期结构一律视为该来源本轮不可用，不影响其他来源。
- 响应体上限 4 MB，与现有远端请求一致。

## 打分与排序

沿用现有公式与阈值：

```
score = track * 0.6 + artist * 0.2 + duration * 0.2
```

- 接受条件：总分 ≥ 0.62 且 track 分 ≥ 0.7。
- 硬过滤：器乐 / 伴奏、没有可用歌词、歌手明确冲突、时长差 > 45 秒。
- 排序：总分降序 → 有可解析同步歌词优先 → 时长更近 → 来源优先级
  （LRCLIB > 网易云 > QQ）→ id 字典序。
- 来源优先级只用于完全同分的 tie-break，避免改变现有正确匹配。

时长归一化：

- LRCLIB：秒
- 网易云：毫秒 / 1000
- QQ：秒

歌手归一化：多个歌手用 `/` 拼接，再交给现有 `artist_score`
（支持 `, & / 、 ; feat.` 拆分）。

## 搜索面板与换源

### `GET /api/lyrics/search?q=`

- 并行查询所有已启用来源，最多等待 6 秒。
- 每个来源最多 5 条，总计最多 15 条。
- 返回按来源分组后的扁平列表：先 LRCLIB，再网易云，再 QQ；组内保持来源返回顺序。
- 每项字段：`source`、`id`（字符串）、`track`、`artist`、`album`、`duration`、
  `instrumental`、`synced`。
- 任一来源失败只少一组，不影响其他组。

### `POST /api/lyrics/{bvid}/use`

请求体扩展为：

```json
{"source": "netease", "id": "1910486894"}
```

- `source` 省略时默认 `lrclib`，兼容旧客户端。
- 服务端校验来源与 id 格式，拉取歌词后写入 pin 并返回统一结果体。
- 同步歌词先写入，再尝试用 B 站字幕校准；校准失败不影响采用。

### `GET /api/lyrics/{bvid}/sources`

- 增加 `netease` / `qq` 两项，各带 `available` 与可选的 `matched`
  （`source`、`id`、`track`、`artist`、`duration`）。
- 可用性来自同一套搜索缓存，不额外拉歌词正文。
- 5 分钟内的解析快照继续复用，同时保存三家的 matched。

### 前端交互

- 搜索输入框提示改为「输入歌名或歌手后搜索（LRCLIB / 网易云 / QQ 音乐）」。
- 候选行显示来源徽标；点「用这条」发送 `source + id`。
- 换源菜单显示「网易云音乐」「QQ 音乐」；有 `matched.id` 的项点击后走 `/use`
  锁定，没有匹配的项置灰。
- 当前锁定来源的判断按 `pin.source` 匹配，逻辑不变。

## 设置与隐私

新增设置项：

| 键 | 默认 | 含义 |
| --- | --- | --- |
| `lyrics_netease` | `true` | 允许查询网易云音乐 |
| `lyrics_qq` | `true` | 允许查询 QQ 音乐 |

- `lyrics_online` 保留为在线歌词总开关；关闭时三家在线来源全部跳过。
- 本地 LRC 与演示歌词不受影响。
- 只发送清洗后的歌名、歌手文本，不发送 bvid、用户 id、账号信息或 B 站 Cookie。
- 使用独立的、不带 B 站 Cookie 的 HTTP 客户端。
- 请求头：
  - 网易云：`User-Agent`、`Referer: https://music.163.com/`、`Cookie: os=pc`
  - QQ：`User-Agent`、`Referer: https://y.qq.com/`、`Content-Type: application/json`
- 固定域名；id 必须匹配：
  - 网易云 `^\d{1,20}$`
  - QQ `^[A-Za-z0-9]{5,32}$`
  - LRCLIB `^\d{1,20}$`
- 日志不打印歌词全文、不打印 Cookie。

## 缓存与降级

- 搜索元数据内存缓存键改为 `(source, 查询参数)`：
  - 正结果 1 小时，空结果 10 分钟，最多 128 条（三家共享 LRU）。
  - 同一组查询的在途请求合并。
- 磁盘解析缓存沿用现有规则：命中 30 天、未命中 6 小时。
  - 来源白名单增加 `netease` / `qq`。
  - 有 pin 时仍跳过缓存读取；非 pin 来源的降级结果仍不写缓存。
- 空结果原因不变：`not_found` / `timeout` / `error` / `disabled` / `not_logged_in`。
  - 多家都超时 → `timeout`；至少一家报错 → `error`；其余 → `not_found`。
- 换源快照继续记录三家 matched，并在设置 / 登录态变化时失效。

## 三端实现清单

### Python 服务端

- 新增 `bilimuse/lyrics_providers.py`：
  - `ProviderTrack` 归一化记录
  - `NeteaseProvider.search()` / `.lyric()`
  - `QQMusicProvider.search()` / `.lyric()`
  - id 校验、响应体读取上限、异常归一化
- `bilimuse/lyrics.py`：
  - 阶梯改为「人工字幕 → 在线并行 → AI 字幕」
  - 跨来源合并、排序、前 5 条歌词拉取
  - `PIN_SOURCES`、`source_label`、`available`、`matched` 扩展
  - 缓存 v3、搜索缓存按来源分键、快照扩展
- `bilimuse/server.py`：
  - `/search`、`/use`、`/prefs` 支持字符串 id 与 `source`
  - `SettingsPatch` 增加 `lyrics_netease` / `lyrics_qq`
- `bilimuse/config.py`：两个设置项、`public()`、`load()`、`clamp()`

### 网页 / 桌面

- `bilimuse/web/app.js`：
  - 来源标签表增加网易云 / QQ
  - 搜索结果分组、来源徽标、`/use` 带 `source`
  - 换源菜单新来源与 matched 展示
- `bilimuse/web/index.html`：设置里两个开关
- `bilimuse/web/style.css`：来源徽标样式

### 安卓

- 新增 `data/LyricsProviders.kt`：
  - OkHttp + kotlinx.serialization 的网易云 / QQ 客户端
  - `java.util.Base64` 解 QQ 歌词
  - 与 Python 相同的归一化记录、id 校验与超时
- `data/LyricsModels.kt`：
  - `LyricsCandidate.id: String`、`source: String`
  - `LyricsMatched.id: String`、`source: String`
  - `LyricsPrefs.pinId: String?`、`v = 2`，宽松反序列化兼容旧数字
  - `LyricsAvailable` 增加 `netease` / `qq`
- `data/LyricsRepository.kt`：
  - 并行在线搜索、跨来源排序、前 5 条歌词拉取
  - `/use` 等价的 `useCandidate(candidate)`
  - pin、缓存、设置门控、快照扩展
- `MainViewModel.kt`：`searchLyrics` 返回带来源的候选；设置 setter
- `ui/LyricsPanel.kt`：搜索行来源徽标、换源文案
- `ui/SettingsSheet.kt`：两个开关
- `data/Models.kt`、`data/SettingsStore.kt`：持久化两个新设置

### 文档

- 更新 `docs/LYRICS.md`：阶梯、接口、数据模型、隐私、测试矩阵。
- README 功能行与「已知限制」同步。

## 测试计划

### Python

- 网易云：
  - 搜索结果解析、毫秒转秒、多歌手拼接、专辑与时长
  - 加密响应 / `nolyric` / 空歌词 → 未命中
  - 歌词 LRC 交给现有解析器
- QQ：
  - musicu 搜索解析、`interval` 秒、多歌手拼接
  - base64 歌词解码、空歌词 / `retcode != 0` → 未命中
  - 单关键词空结果后其他关键词仍能命中
- 跨来源：
  - 三家合并后按总分排序；同分时 LRCLIB 优先
  - 前 5 条歌词拉取与次选回退
  - 人工字幕存在时零在线请求
  - 设置开关分别门控网易云 / QQ；总开关关闭时全跳过
  - pin / use 字符串 id、数字输入兼容、非法 id 拒绝
  - 缓存 v3 写入与 v2 丢弃
  - 搜索缓存按来源分键与在途合并
- 隐私：
  - 网易云 / QQ 请求头中没有 B 站 Cookie
  - 只出现清洗后的关键词
- API：
  - `/search` 分组与上限、部分来源失败
  - `/use` 缺省 source、错误 source
  - `/prefs` pin 来源与 id 规则
  - `/sources` 新来源项与 matched
  - `/settings` 两个新键往返

### 安卓

- MockWebServer 模拟网易云搜索 / 歌词、QQ musicu 搜索 / base64 歌词
- 仓库层：并行搜索、排序、次选、pin / use、设置门控、超时降级
- 偏好迁移：数字 `pinId` → 字符串
- UI：候选来源徽标与换源标签（编译 + 关键文案断言）

## 风险与缓解

| 风险 | 缓解 |
| --- | --- |
| 非官方接口改版或限流 | 固定域名、无重试、超时与响应体上限；失败只让该来源不可用 |
| 网易云无 Cookie 时返回密文 | 固定带 `os=pc`；仍异常则视为未命中 |
| QQ 偶发空搜索 | 每个来源多关键词；空结果按 miss 缓存 10 分钟 |
| 请求量增加 | 人工字幕优先；搜索结果内存缓存；每来源最多 3 次搜索 |
| 版权 | 与现有 LRCLIB 缓存策略同级，仅本机播放展示，不做导出与分享 |
| 安卓与 Python 行为漂移 | 同一份测试矩阵、同一套常量与文案，文档作为契约 |

## 交付顺序

1. Python provider 层 + 阶梯 + API + 单元测试。
2. 网页搜索面板、换源菜单、设置与样式。
3. 安卓数据层 + UI + 测试。
4. 文档与回归（全量测试、隐私检查）。

每一步都应可独立运行与验证；1、2 完成后网页/桌面即可用，3 不阻塞前两步。
