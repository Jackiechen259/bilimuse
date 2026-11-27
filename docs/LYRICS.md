# 歌词

播放详情页的整页同步歌词。三端（网页 / 桌面 / 安卓）共用同一套来源阶梯、清洗规则与
数据结构，只是各自的实现语言不同。

原则只有两条：

1. **不伪造歌词。** 每一行歌词都必须能说清来源（本地文件 / B 站字幕 / LRCLIB /
   网易云音乐 / QQ 音乐 / 演示），界面上始终标注。宁可显示「没有找到歌词」，也不猜测、不编造。
2. **歌词永远不能影响播放。** 没打开歌词视图就不发歌词请求；断网、超时、接口变动都只
   退化成空状态，播放链路（BTR、音轨选择、队列）一行不改。

## 来源阶梯

按顺序取第一个可用的来源：

```
本地 LRC（文件存在即最高优先）
  → 用户锁定的来源（pin）
  → B 站人工字幕（lan 不以 ai- 开头）
  → 在线并行择优（LRCLIB / 网易云音乐 / QQ 音乐）
  → B 站 AI 字幕（过滤占位内容后至少 4 行有效文本）
  → none
```

演示曲目（`DEMO0001..3`）默认给演示歌词，并且不发起任何网络请求；但用户自己导入的本地
LRC 仍然排在演示歌词前面。

为什么是这个顺序：

- 本地文件是用户自己的选择，必须最优先。
- 人工字幕是 UP 主/观众逐句录入的，时间轴与本视频音频完全一致，词也准确。
- 在线三个来源（LRCLIB / 网易云 / QQ）并行搜索、按统一分数择优：LRCLIB 词最准，
  网易云与 QQ 的中文曲库覆盖更全。B 站视频常带前奏、口白、Live 垫场，整首会整体偏移几秒——
  所以在线来源命中后会用同视频的 B 站字幕自动校准整首偏移，并保留手动微调。它们排在人工字幕之后、AI 字幕之前。
- AI 字幕是本视频音频的语音识别，时间轴准，但歌词经常转错，只能兜底。

人工字幕可用时直接返回，**不会发出任何在线搜索请求**；人工字幕下载失败时仍会继续降级到
在线来源。`lyrics_online` 是三个在线来源的总开关，`lyrics_netease` / `lyrics_qq` 再分别
门控网易云与 QQ。

## LRC 解析

输入是文本，输出按时间升序、去重后的 `[{t: 秒(float), text: 字符串}]`。

- 支持 `[mm:ss]`、`[mm:ss.x]`、`[mm:ss.xx]`、`[mm:ss.xxx]`，也支持 `[m:ss]`。
- 一行可带多个时间标签（`[00:12.00][01:30.00]歌词`），展开成多行。
- `[offset:±毫秒]` 在解析时叠加到所有时间上；多个 `[offset:]` 以最后一个为准。
- 忽略 `[ti:]` `[ar:]` `[al:]` `[by:]` `[length:]` 等元信息标签和注释行。
- 空歌词行保留为空白行参与滚动，但首尾各裁掉，最多保留连续 2 个空行。
- 时间必须非负；同一时间戳的重复文本只保留一条。
- 编码：先 `utf-8-sig`，失败退 `gbk`，再失败 `utf-8` 且 `errors="replace"`。
- 文件大小上限 256 KB，解析行数上限 2000（超出部分截断）。
- 没有任何时间标签的文本视为**静态歌词**：`synced=false`，按行原样展示，不跟随、不显示偏移控件。
## 标题清洗与在线匹配

B 站标题是给人看的，不是给曲库搜的（实测 `【纯享版】孤勇者 陈奕迅` 直接搜索返回空数组），
所以先清洗再匹配：

1. 全角转半角，统一大小写（英文），压缩空白。
2. 去掉 `【】 [] （） ()` 包裹的片段（版本 / 画质标签），以及其中的噪声词：
   `4K 1080P 60帧 高音质 无损 官方 MV PV 纯享 完整版 现场 Live 中文字幕 动态歌词
   HD HQ 首播 臻享 花絮 翻唱 伴奏 纯音乐 合集 完整版 无损音质`。
   `《》「」『』` 是歌名引号：只去符号、**保留内容**（日文 / 引号歌名不会整段丢失）。
   `feat.` / `ft.` / `featuring` 子句整段移除，不算曲名。
3. 生成候选 `(track, artist)`，最多三个、去重：
   - 先用 ` - ` / ` — ` / ` – ` / `－` 分隔：左歌名、右歌手；
   - 同一分隔的**反向** `(右, 左)` 也作为候选（兼容「歌手 - 歌名」写法）；
   - 再取 `《》/「」/『』` 里的内容当歌名，括号外其余文字当歌手；
   - 都没有时整串当歌名，UP 主名当歌手提示。
4. 查询计划：
   - LRCLIB（去重后最多 4 条，全部并行）：
     - 候选 1 `track_name=<track>&artist_name=<artist>`（artist 为空则省略）；
     - 候选 2 同上；
     - `q=<清洗后的完整标题>`；
     - 候选 1 单独 `track_name`。
   - 网易云 / QQ（每个来源独立执行，去重后最多 3 条）：
     - 候选 1 `<track> <artist>`（artist 为空则只用 track）；
     - 候选 2 `<track>`（与候选 1 不同才加）；
     - 候选 3 `clean_title(title)`。
5. 打分（0–1）：`track*0.6 + artist*0.2 + duration*0.2`
   - track：归一化后完全相等 1.0；一方包含另一方 0.8；字符二元组重合率；否则 0。
   - artist：与候选歌手或 UP 主归一化后相等 0.9、包含 0.5，否则 0。
     歌手串按 `, & / 、 ; feat. ft. featuring` 拆分后交叉比较（`A feat. B` 能匹配 `A`）。
     网易云 / QQ 的多个歌手先用 `/` 拼接，再交给同一套拆分逻辑。
   - duration：三家统一成秒再算。`diff = |候选时长 - 视频时长|` 秒；`diff ≤ 2` 得 1.0，
     否则 `max(0, 1 - (diff - 2) / 60)`。请求未带时长时用 B 站 `page_info.duration` 兜底。
     网易云的毫秒值在 provider 层除以 1000；QQ 的 `interval` 本身是秒。
6. 硬过滤（打分前）：
   - 直接丢弃 `instrumental=true` 或曲名含 `伴奏 / 纯音乐 / off vocal / inst / karaoke` 的条目；
   - LRCLIB 直接丢弃 `syncedLyrics` 与 `plainLyrics` 都为空的条目；网易云 / QQ 的搜索
     结果先参与打分，前 5 条再统一拉取歌词，没有歌词的候选自然被跳过；
   - 标题解析出的歌手与记录歌手都已知且 `artist_score == 0`（UP 主也对不上）时拒绝；
   - 两侧时长都已知且差 > 45s 时拒绝。
7. 接受条件：总分 ≥ **0.62** 且 track 分 ≥ **0.7**。三家结果归一化（统一 `source`、
   字符串 `id`、秒制时长）后合并，按同一套分数排序：总分降序 → 有可解析同步歌词优先 →
   时长更近 → **来源优先级（LRCLIB > 网易云 > QQ）** → id（数字 id 按数值比较，其余按字符串）。
   来源优先级只在完全同分时用于 tie-break，不改变原有正确匹配。
8. 取排序后的前 5 条；其中网易云 / QQ 还没有歌词正文的，并行拉取歌词（最多 5 个请求，
   预算 3 秒），再按排名顺序取第一条有可用歌词的记录。某条拉取失败时自动看次选。
9. `q=` 与各候选查询的结果合并、按 `(source, id)` 去重后**全局择优**，不再「先到先得」。
10. 结果里必须带上 `matched`（`source`、字符串 `id`、歌名、歌手、时长），界面要显示——
    选错歌时用户能看出来并自己改。

### 在线查询与缓存

- LRCLIB 每首歌最多 4 条查询并行；网易云 / QQ 各自最多 3 条关键词搜索。单请求 6s 超时，
  在线搜索阶段整轮总预算 7s，歌词拉取阶段预算 3s；超时未完成的任务取消，已完成的结果
  照常参与择优。LRCLIB 全局并发上限 4；网易云 / QQ 每个来源同时最多 2 个请求（搜索与
  歌词拉取共用这一上限），不重试。
- 429 / 5xx / 加密响应 / 非预期结构一律视为该来源本轮不可用，不影响其他来源。
- 查询结果只驻内存（不落盘）：正结果缓存 1 小时、空结果 10 分钟，最多 128 条，三家共享
  同一个 LRU；缓存键是 `(source, 查询参数)`，同一组查询的在途请求会合并。
- 换源面板只复用最近 5 分钟的 B 站字幕探测快照；三家在线来源的可用性逐来源现算（镜像
  安卓 `bestMatchPerSource`），搜索结果命中缓存，resolve 后紧接着打开换源通常不会重复
  请求网络。在线 / B 站 / 网易云 / QQ 任一开关或登录态变化都会让快照失效。

## 网易云音乐

非官方网页接口，只作为 best-effort 来源；结构变化或限流时该来源本轮不可用，不影响
LRCLIB 与 QQ。

搜索：

```
GET https://music.163.com/api/search/get
    ?s=<关键词>&type=1&limit=10&offset=0
Referer: https://music.163.com/
Cookie: os=pc
```

响应 `result.songs[]` 的字段映射：

- `id`：数字，对外统一转字符串（如 `"1910486894"`）；
- `name`：曲名；
- `artists[].name`：歌手，按 `/` 拼接；
- `album.name`：专辑；
- `duration`：毫秒，归一化成秒（除以 1000）。

歌词：

```
GET https://music.163.com/api/song/lyric?id=<id>&lv=-1&kv=-1&tv=-1
Referer: https://music.163.com/
Cookie: os=pc
```

取 `lrc.lyric`（标准 LRC），交给现有解析器。`nolyric == true`、`uncollected == true`
或歌词为空都视为没有歌词；`tlyric`（翻译）与 `klyric` 不读取。

缺少 `Cookie: os=pc` 时响应会变成 `{"result": "<十六进制密文>"}`；这种结构一律视为
未命中，不尝试解密。

## QQ 音乐

非官方网页接口，同样只作为 best-effort 来源。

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
      "grp": 1, "num_per_page": 10, "page_num": 1,
      "query": "<关键词>", "search_type": 0
    }
  }
}
```

响应 `req.data.body.song.list[]` 的字段映射：

- `mid`：字符串 id（如 `"001HGu5r2X2t6f"`）；
- `title`：曲名；
- `singer[].name`：歌手，按 `/` 拼接；
- `album.name`：专辑；
- `interval`：时长，单位本来就是秒，不再换算。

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

`req.data.lyric` 是 **base64 编码的 UTF-8 LRC**，先 base64 解码再交给现有解析器。
缺少 `req.data.lyric` 或歌词为空返回 `None`；base64 解码失败（严格 `validate=True`，
非法字符 / 填充错误）按该来源本轮不可用降级。
当前**不判断** `req.retcode`；`req.data.trans`（翻译）不读取。

`songID` 不需要：2026-11-27 对 `u.y.qq.com` 实测，只有 `songMid` + `format` 的
payload 返回了 1440 字符的 LRC。

实测 QQ 偶尔对单关键词返回空列表，因此每个来源会尝试最多 3 个查询关键词。

## B 站字幕

- `GET https://api.bilibili.com/x/player/v2?bvid=<bvid>&cid=<cid>`，从
  `data.subtitle.subtitles[]` 里挑：先挑 `lan` 不以 `ai-` 开头的（人工），再挑 `ai-zh`。
- `cid` 来自已有的 `GET /x/player/pagelist?bvid=`。
- 下载字幕前必须校验 URL：协议 `https`，host 的后缀属于
  `.hdslb.com` / `.bilibili.com` / `.bilivideo.com`；相对地址按 `https://www.bilibili.com` 补全。
- 字幕 JSON 的 `body[{from,to,content}]` 转成歌词行：
  - 丢掉空文本；
  - 丢掉占位内容：匹配 `^[♪♫\s]*音乐?[♪♫\s]*$`（例如 `♪ 音乐 ♪`）；
  - AI 字幕用 `♪ ♫ ♬ ♩` 标出「一整句唱词」的边界：显示前去掉这些标记；
    带标记的整句独立成行，不再和相邻碎片合并；只有不带标记的碎片才参与下面的合并；
  - AI 字幕是句子级碎片，按顺序合并：相邻两段间隔 ≤ 0.3s、合并后长度 ≤ 24 字、
    总跨度 ≤ 8s 时合并成一行，时间取第一段的 `from`；
  - 合并后有效行少于 4 行，视为没有歌词，继续降级。
- 未登录或接口报错都只是「这个源不可用」，不抛给用户。

## 存储

| 内容 | 路径 | 说明 |
| --- | --- | --- |
| 用户导入的 LRC | `CONFIG_DIR/lyrics/<bvid>.lrc` | 永久；统一按 UTF-8 写入 |
| 用户偏好 | `CONFIG_DIR/lyrics/<bvid>.json` | `{offset, offset_mode, pin: {source, id, track?, artist?, duration?}}`，`offset_mode ∈ auto/manual`，`source ∈ local/bili/lrclib/netease/qq/demo`；`id` 统一为字符串 |
| 抓取缓存 | `CACHE_DIR/lyrics/<bvid>.json` | 命中缓存 30 天、未命中缓存 6 小时 |
| 演示歌词 | 代码常量 | 不落盘、不联网 |

- `bvid` 必须匹配 `^[A-Za-z0-9]{1,24}$`，否则接口返回 400，任何情况下都不拼路径。
- 安卓偏好结构版本为 **2**（`PREFS_VERSION = 2`）：`pinId` 统一按字符串写入；读取 v1 文件里的
  数字 `pinId` 时自动转成字符串（`FlexibleStringSerializer`），缺少 `offsetMode` 的旧文件按
  非零偏移 → `manual`、零偏移 → `auto` 迁移。
- 缓存键是 `bvid`；缓存内容带 `v`（结构版本，当前为 **3**），版本不符直接丢弃
  （v2 及更早的缓存会在下次解析时被覆盖）。
- 缓存来源白名单为 `lrclib` / `bili` / `netease` / `qq`；读取时若 `lyrics_online` 已关闭，
  `lrclib` / `netease` / `qq` 的缓存一律丢弃；其余按对应来源开关丢弃，避免关闭开关后
  仍展示旧来源歌词。
- `disabled` / `not_logged_in` 的空结果不写缓存（开关 / 登录态会变，缓存会遮蔽新结果）。
- 有 `pin` 时跳过缓存读取，每次都真正尝试 pin；非 pin 来源的降级结果也不写缓存。
- 同一 `bvid` 的解析用锁合并并发请求，避免切歌/重试时重复打在线来源；锁表过大时清理已释放的锁。
- `refresh=1` 绕过缓存与在线查询缓存，重新匹配并重新校准；只清缓存，不动用户本地文件与偏好。
- 解析快照按 `bvid` 记录 B 站字幕类型 / 轨道 id，供 `/sources` 在 5 分钟内复用；在线来源
  可用性不在快照里，由 `/sources` 逐来源现算；任一相关开关或登录态变化即失效。

## 偏移与自动校准

- 单位秒，范围 `[-30, +30]`，步进 `0.5`。
- 显示与跳转都用 `t + offset`；服务端返回原始 `lines` 与 `offset` 两个字段，由客户端相加。
- 按 `bvid` 持久化在用户偏好里，切歌回来仍然生效。
- 只有 `synced=true` 时界面才显示偏移控件。

### 自动校准

当最终来源是任一家在线来源（LRCLIB / 网易云 / QQ）、`synced=true`，且本视频有 B 站字幕
（人工或 AI）时，用两侧歌词行对齐估计一个整首固定偏移：

1. 行文本归一化：NFKC、小写，只保留字母 / 数字 / CJK；长度 < 3 的行跳过；两侧等距抽样
   （参考最多 120 行、候选最多 400 行）。
2. 在 `-30 … +30s` 内按 `0.5s` 步长遍历：每条候选歌词行按 `t + offset` 在字幕时间表中
   查找 `±1.5s` 窗口，取窗口内文本二元组相似度最高且 ≥ 0.55 的字幕行。
3. 只保留匹配行数 ≥ `max(8, ceil(0.35 × 参考行数))` 且平均相似度 ≥ 0.60 的偏移；
   同分取平均时间误差更小者。
4. 峰值显著性：距最优 3s 以外的最高分必须比最优低 ≥ 0.08（防止副歌重复导致双峰误判）；
   0 偏移分数距最优 < 0.03 时取 0，避免 0.5–1.5s 抖动。
5. 置信度 = `0.5 × 平均相似度 + 0.5 × 匹配比例`；不满足门槛就不校准，保持原偏移。

触发与共存：

- 人工字幕存在时阶梯不会走到在线来源，因此校准主要使用 AI 字幕，也覆盖用户 pin 在线来源的情况。
- AI 字幕与在线搜索并行预取；在线来源未命中时这份字幕直接作为 AI 兜底，不重复下载。
- 校准只在 `offset_mode=auto` 时覆盖偏移并持久化；`manual` 模式只把候选值写进
  `meta.auto_offset` / `meta.auto_offset_confidence`，绝不覆盖用户手动设置。
- 用户手动调偏（`POST /prefs` 带非零 `offset`、界面 ±0.5s）写入 `offset_mode=manual`；
  `offset=0` 例外，视为 `auto`，下次解析可重新校准。`POST /prefs {offset_mode:"auto"}`
  偏移归零并恢复自动校准。
- 旧偏好文件没有 `offset_mode`：非零偏移按 `manual` 迁移，零偏移按 `auto`。
- 结果 `meta.offset_source` 为 `auto` / `manual` / `""`，界面据此显示「自动校准」或「手动」徽标。

## 服务端接口

所有接口在 `bilimuse/server.py` 里注册，业务逻辑在 `bilimuse/lyrics.py`。

统一结果体：

```json
{
  "status": "ok",
  "source": "lrclib",
  "source_label": "LRCLIB",
  "synced": true,
  "offset": 3.5,
  "lines": [{"t": 12.34, "text": "执念的鱼"}],
  "meta": {
    "matched": {"source": "lrclib", "id": "31664182", "track": "夜航星", "artist": "不才", "duration": 304},
    "available": {"local": false, "bili": "ai", "lrclib": true, "netease": false, "qq": false},
    "cached": false,
    "pin": null,
    "offset_source": "auto",
    "auto_offset": 3.5,
    "auto_offset_confidence": 0.87
  },
  "reason": ""
}
```

`status` 只有 `ok` / `none`。`none` 时 `lines` 为空、`reason` 取
`not_found` / `disabled` / `not_logged_in` / `timeout` / `error` 之一。
`not_logged_in` 表示 B 站字幕开着但未登录且最终没有歌词（即使在线源开着但没匹配到）。
`meta.pin` 是当前锁定的来源（`{source, id, track?, artist?, duration?}` 或 `null`），
`id` 统一为字符串；`ok` / `none` 与缓存命中都会带，前端据此显示已锁定的来源。
`meta.available` 一般包含 `local` / `bili` / `lrclib` / `netease` / `qq`（本地导入等路径
可能只返回与当前解析相关的键）；`bili` 的值为 `false` / `"manual"` / `"ai"`，其余为布尔值。
`meta.offset_source` 为 `auto` / `manual` / `""`；`auto_offset` 与
`auto_offset_confidence` 是本次校准结果（手动模式下也返回，便于排查）。

`source` 与 `source_label`：

| source | source_label |
| --- | --- |
| `local` | 本地歌词 |
| `bili` | B 站字幕（人工） / B 站字幕（AI 转写） |
| `lrclib` | LRCLIB |
| `netease` | 网易云音乐 |
| `qq` | QQ 音乐 |
| `demo` | 演示歌词 |

所有来源的候选 id 对外都是字符串：`/search` 的 `items[].id`、`meta.matched.id`、
`meta.pin.id` / `pin_id` 一致。接口接受数字或字符串 id，内部统一转字符串，数字字符串
仍兼容旧网页。

| 方法 | 路径 | 请求 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/lyrics/{bvid}` | `?title=&upper=&duration=&refresh=0` | 解析并返回；永远 200（bvid 非法才 400） |
| POST | `/api/lyrics/{bvid}` | `{"lrc": "..."}` | 导入本地 LRC，返回 local 结果；超过 256 KB 返回 400 |
| DELETE | `/api/lyrics/{bvid}` | — | 删除本地 LRC 与缓存 |
| POST | `/api/lyrics/{bvid}/prefs` | `{"offset": 0.5, "offset_mode": "manual", "pin_source": "netease", "pin_id": "1910486894"}` | 四字段都可省略；传 `null` 表示清除。带非零 `offset` 即写 `manual`（`offset=0` 例外，视为恢复 `auto`）；`offset_mode:"auto"` 会把偏移归零并恢复自动校准。`lrclib` / `netease` / `qq` 必须带 `pin_id`；`bili` 可以只锁来源（内部人工优先、AI 兜底） |
| GET | `/api/lyrics/{bvid}/sources` | `?title=&upper=&duration=` | 换源菜单：各来源可用性与标签；B 站字幕条目复用 5 分钟快照，在线可用性逐来源现算（搜索缓存加速） |
| GET | `/api/lyrics/search` | `?q=关键词` | 并行搜索 LRCLIB / 网易云 / QQ，每个来源最多 5 条、总计最多 15 条；按来源分组返回 |
| POST | `/api/lyrics/{bvid}/use` | `{"source": "netease", "id": "1910486894", "track": "", "artist": "", "duration": 0}` | 采用某条候选并锁定；`source` 省略时默认 `lrclib`，兼容旧客户端。`track` / `artist` / `duration` 可选，用于补充 pin 元数据 |

`/sources` 返回（顺序固定为 local → bili → lrclib → netease → qq → demo）：

```json
{"items": [
  {"source": "local",   "available": true,  "label": "本地歌词"},
  {"source": "bili",    "available": true,  "label": "B 站字幕（AI 转写）", "kind": "ai"},
  {"source": "lrclib",  "available": true,  "label": "LRCLIB",
   "matched": {"source": "lrclib", "id": "31664182", "track": "夜航星", "artist": "不才", "duration": 304}},
  {"source": "netease", "available": true,  "label": "网易云音乐",
   "matched": {"source": "netease", "id": "1910486894", "track": "夜航星", "artist": "不才", "duration": 304}},
  {"source": "qq",      "available": false, "label": "QQ 音乐"},
  {"source": "demo",    "available": false, "label": "演示歌词"}
]}
```

`matched.id` 就是锁定该来源时可以用的候选 id；pin 在线来源时传的 `pin_id` /
`/use` 的 `id` 来自 `sources.matched.id` 或 `/search` 返回的 `id`。可用性来自同一套
搜索缓存，不额外拉取歌词正文。

`/search` 返回：

```json
{"items": [
  {"source": "lrclib", "id": "31664182", "track": "夜航星", "artist": "不才",
   "album": "", "duration": 304, "instrumental": false, "synced": true},
  {"source": "netease", "id": "1910486894", "track": "夜航星", "artist": "不才",
   "album": "", "duration": 304, "instrumental": false, "synced": false}
]}
```

每个来源最多 5 条，总计最多 15 条；按来源分组（先 LRCLIB、再网易云、再 QQ），组内保持
来源返回顺序。任一来源失败只少一组，不影响其他组。`source` 省略时 `/use` 默认
`lrclib`；服务端会校验来源与 id 格式，拉取歌词后写入 pin 并返回统一结果体。

### 设置

`settings.json` 中与歌词相关的项：

| 键 | 默认 | 含义 |
| --- | --- | --- |
| `lyrics_online` | `true` | 在线歌词总开关（LRCLIB / 网易云 / QQ） |
| `lyrics_bili` | `true` | 允许读取 B 站字幕 |
| `lyrics_netease` | `true` | 允许查询网易云音乐 |
| `lyrics_qq` | `true` | 允许查询 QQ 音乐 |

关闭后对应来源直接跳过；关闭 `lyrics_online` 时三家在线来源全部跳过，**已缓存的在线
歌词结果也不再返回**；本地 LRC 与演示歌词不受影响。

## 演示模式

`DEMO0001` / `DEMO0002` / `DEMO0003` 返回固定的「演示歌词」：约 8 行、带时间戳、
内容描述演示模式与 BTR 引擎，来源标为 `demo`，**不发起任何网络请求**。三端内容一致。

## 网页 / 桌面界面

入口：

- 走带里的 `#np-lyrics-btn`（「词」字图标，`aria-pressed`）。
- 键盘 `L` 切换；`[` / `]` 偏移 ±0.5s。
- 点击封面**不改变**原有行为（播放 / 暂停）；歌词只从按钮或 `L` 进入。

布局：

- 歌词视图占据封面与曲目信息的位置（`#np-lyrics` 插在 `.np-art` 之后），开启时隐藏
  `.np-art` 与 `.np-trackline`；进度条、走带、底部状态、右侧播放队列都保持原样。
- 宽屏歌词区最大宽度 720px；≤820px 单列；窗口高度 ≤620px 且宽度 ≥821px 时切回单列，
  歌词区最小高度 150px，保证 880×560 仍可操作。
- 详情页打开时始终以封面视图进入；关闭详情页回到封面视图。

渲染：

- 每首歌只构建一次歌词行 DOM；`timeupdate` 经 `requestAnimationFrame` 合并后只切换
  `.is-active` 类，不重建列表。
- 自动滚动把当前行居中；`prefers-reduced-motion` 时用 `behavior: 'auto'`。
- 用户手动滚动时暂停跟随并显示「回到当前」；点它或切歌后恢复。
- 当前行字号 `clamp(20px, 2.4vw, 26px)`、700 字重、`--accent-text` 颜色，并带 2px 粉色
  下划线；非当前行用 `--muted` 全不透明。上下用 1px 细线收边，不再用渐隐遮罩。
- 点击某行把播放位置跳到 `t + offset`。
- 空状态按 `reason` 给不同文案与按钮：导入 LRC / 在线搜索 / 重试 / 去登录。
- 工具栏：来源标签、匹配信息（歌名 · 歌手）、偏移控件、换源、搜索、导入。
- 搜索面板：预填清洗后的「歌名 歌手」，输入框提示「搜索歌名或歌手（LRCLIB / 网易云 / QQ 音乐）…」，
  按来源分组列出候选并带来源徽标；点「用这条」时发送 `source + id` 并锁定。
- 换源菜单列出「网易云音乐」「QQ 音乐」；有 `matched.id` 的项点击后走 `/use` 锁定，没有匹配的项置灰。
- 切换封面/歌词只做 180ms 淡入淡出；系统要求减少动态效果时直接切换。
- `Esc` 顺序：传输详情 → 覆盖式队列 → 歌词搜索面板 → 歌词视图 → 详情页。

新增状态（`app.js` 的 `state`）：`lyrics`、`lyricsOpen`、`lyricsLoading`、`lyricsError`、
`lyricsToken`、`lyricsUserScrolled`。所有异步回包按 `bvid + token` 比对，迟到的丢弃。

## 安卓界面

- `NowPlayingScreen` 顶部工具区加「词」按钮；开启后用 `LyricsPanel` 替换
  `CoverHero` 与 `TrackTitles`，`SeekSection` / `Controls` 保持可见。
- `LyricsPanel`：`LazyColumn`，当前行居中放大并带 2dp 粉色下划线，其余行 `BiliMuted`
  全不透明；`animateScrollToItem(index, -视口高/2)`；
  用户拖动时暂停跟随并显示「回到当前」；点行 seek；加载 / 空 / 错误三态；
  工具行含来源标签、匹配信息、偏移、导入、换源、搜索、重试、收起（换源用
  `ModalBottomSheet` 列 `sources`，搜索用对话框调 `search` 再 `useCandidate`）。
- 数据层：
  - `data/LyricsModels.kt`：`LyricsLine(timeMs, text)`、`LyricsResult`、`LyricsMeta`、
    `LyricsMatched`、`LyricsAvailable`、`LyricsCandidate`、`LyricsSourceOption`、`LyricsPrefs`；
    `LyricsCandidate.id` / `LyricsMatched.id` / `LyricsPrefs.pinId` 全部是字符串；
  - `data/LyricsLrc.kt`：解析与编码回退（纯 JVM，可单测）；
  - `data/LyricsMatch.kt`：清洗、候选、查询计划、打分与硬过滤（纯 JVM，可单测）；
  - `data/LyricsOffset.kt`：自动偏移校准纯函数（与 Python 同一套常量）；
  - `data/LyricsProviders.kt`：网易云 / QQ 非官方客户端（`NeteaseProvider` / `QQMusicProvider`）
    与 `ProviderTrack` / `LyricsProvider` / `providerKeywords`；响应体上限 4 MB、超时 6 秒、
    QQ 歌词先 base64 解码；每家 provider 各自持有一个独立的 `defaultProviderClient()`
    （LRCLIB 另有自己的客户端，在线来源共三个客户端），与 B 站客户端完全隔离；
  - `data/LyricsRepository.kt`：来源阶梯、本地文件、缓存、并行 LRCLIB、B 站字幕、跨来源择优、
    per-source pin 与校准；
  - `data/BiliClient.kt`：`subtitleTracks(bvid, cid)`、`subtitleBody(url)`，带 URL 白名单。
- 在线搜索与换源：
  - `search(query)` 并行查询 LRCLIB / 网易云 / QQ，按来源分组，每来源最多 5 条、总计 15 条；
    单个来源 6 秒预算，慢来源超时只丢自己的结果；
  - 在线搜索阶段整轮预算 7 秒，前 5 条候选各自最多 3 秒拉取歌词；
  - 换源菜单固定六项（local → bili → lrclib → netease → qq → demo），三家在线来源各自带
    `matched`（字符串 id）；`useCandidate` / `setPin` 写入带展示信息的 per-source pin
    （`pinSource` / `pinId` / `pinTrack` / `pinArtist` / `pinDuration`）。
- 偏好与缓存版本：`LyricsPrefs.v = 2`（`pinId` 字符串化，兼容并迁移 v1 的数字 id），
  缓存结构版本 `CACHE_VERSION = 3`，版本不符的缓存直接丢弃。
- `MainViewModel`：`LyricsUiState`（定义在 ViewModel 层）与 `lyrics: StateFlow<LyricsUiState>`、
  `toggleLyrics / openLyrics / closeLyrics / reloadLyrics / setLyricsOffset / importLyrics /
  searchLyrics / useLyricsCandidate / selectLyricsSource`；
  只在歌词视图打开时发起解析，切歌时若打开则重载。
- 导入：`ActivityResultContracts.OpenDocument` 取 `text/plain`，读文本后交给 ViewModel。
- 设置：`EngineSettings.lyricsOnline`（三家在线来源总开关）/ `lyricsBili` / `lyricsNetease` /
  `lyricsQq`，`SettingsStore` 持久化，`SettingsSheet` 的「歌词」分区提供四个开关；任一开关
  改动后若歌词视图正打开会按新设置重新解析。
- 演示模式（`DEMO0001..3`）显示与网页一致的演示歌词。

## 隐私与安全

- 三家在线来源都只收到清洗后的歌名、歌手文本；**不发 bvid、不发用户 id / 账号信息、
  不发 B 站 Cookie**。
- 在线来源使用独立的 HTTP 客户端（安卓端 LRCLIB、网易云、QQ 各持一个，共三个），绝不与
  B 站客户端共用；网易云 / QQ 的 id 校验同样在客户端侧完成（`LyricsProviderIds`）。
- LRCLIB：不发 Cookie、不发 Referer；User-Agent 为
  `BiliMuse/<VERSION> (https://github.com/Jackiechen259/bilimuse)`。
- 网易云音乐：固定 `Referer: https://music.163.com/` 与 `Cookie: os=pc`（缺少后者会
  返回密文），请求域名固定为 `music.163.com`，id 必须匹配 `^\d{1,20}$`。
- QQ 音乐：固定 `Referer: https://y.qq.com/` 与 `Content-Type: application/json`，
  请求域名固定为 `u.y.qq.com`，mid 必须匹配 `^[A-Za-z0-9]{5,32}$`；歌词 base64 解码。
- 三家超时均为 6 秒；429/5xx 直接降级、不做重试轰炸，也不会写入搜索缓存；只有真正返回
  空结果的查询才按 10 分钟 TTL 缓存。响应体上限 4 MB。搜索元数据只驻内存（1 小时 /
  空结果 10 分钟，最多 128 条），进程重启即失效。
- B 站字幕 URL 必须过白名单，防止接口被篡改后把服务端当代理；校验后按解析出的
  scheme/host/path 重建 URL，拒绝 userinfo 与非 ASCII / 带反斜杠的 host。
- 字幕下载不跟随重定向（任何 3xx 直接拒绝），响应体上限 4 MB；在线来源响应同样限 4 MB。
- 日志里不打印 Cookie、不打印歌词全文。

## 非目标

逐字卡拉 OK、翻译/罗马音、歌词上传与分享、云端同步、歌词导出、富文本歌词编辑、
TV 布局、改动 BTR 与音轨选择。

## 测试矩阵

服务端与安卓各实现一份，用例对齐：

- LRC：BOM + CRLF、多时间戳、多个 `[offset:]`（取最后一个）、毫秒精度、乱序、空行、无时间标签、GBK。
- 清洗：`【4K】夜航星 - 不才`、`《起风了》买辣椒也用券`、`孤勇者（Live版）`、
  `「残酷な天使のテーゼ」高橋洋子`、`孤勇者 feat. 陈奕迅`、`歌手 - 歌名` 反向候选。
- 打分：完全匹配、包含匹配、instrumental / 伴奏标题排除、无歌词记录跳过、歌手冲突门控、
  45s 时长硬过滤边界、同步歌词 tie-break、时长差惩罚、阈值边界、`A feat. B` 歌手拆分。
- 网易云：搜索结果解析、毫秒转秒、多歌手 `/` 拼接、专辑与时长；密文响应 / `nolyric` /
  `uncollected` / 空歌词 → 未命中；歌词 LRC 交给现有解析器；请求 host / UA 校验、超 4 MB
  响应体拒绝、非法 JSON → `ProviderError`。
- QQ：musicu 搜索解析、`interval` 秒、多歌手拼接；base64 歌词解码；空歌词 → 未命中；
  非法 base64 / 非法 mid → `ProviderError`；请求 host / UA / Content-Type 校验；单关键词
  空结果后其他关键词仍能命中（不判断 `retcode`）。
- 跨来源：三家合并后按总分排序、同分时 LRCLIB > 网易云 > QQ；前 5 条歌词拉取与次选回退；
  人工字幕存在时零在线请求；单个来源超时只降级该来源；全部超时 → `reason=timeout`。
- 查询：LRCLIB 计划顺序 / 去重 / 上限、网易云 / QQ 关键词去重与最多 3 条、每个来源并发
  上限 2、并行聚合与部分失败、预算取消、全局择优、无歌词次选、搜索缓存按 `(source, 参数)`
  分键、TTL 与在途合并、换源探测命中缓存时零额外请求。
- id：`/search`、`meta.matched`、`pin` 全部为字符串；数字 id 输入兼容；非法来源 id
  （网易云非数字 / QQ 非法 mid / B 站 pin 非数字）拒绝；`/use` 缺省 source 默认 `lrclib`。
- 校准：合成数据 +3.5s / −7.0s / +29.5s / 0s、噪声行、双峰拒绝、少于 8 行拒绝、
  自动应用与手动优先、`offset_mode` 迁移、缓存命中保持偏移、`refresh` 重新校准。
- 阶梯：本地优先、pin 生效（含在线来源 pin）、关闭 `lyrics_online` 后不请求任何在线来源、
  关闭 `lyrics_bili` 后不请求字幕、关闭 `lyrics_netease` / `lyrics_qq` 分别跳过对应来源；
  未登录且没有歌词时 `reason=not_logged_in`。
- 缓存：v3 写入、v2（及更早）直接丢弃、命中不请求、`refresh` 强制刷新、未命中缓存 6 小时、
  `disabled` / `not_logged_in` 不缓存、任一来源开关或 `lyrics_online` 关闭时旧缓存不生效、
  pin 存在时不被缓存短路。
- 快照 / 换源：`/sources` 只复用 B 站字幕探测快照，在线可用性逐来源现算；人工字幕解析
  提前结束后仍报告网易云 / QQ 命中；命中缓存缩小胜出集后仍报告全部匹配；任一开关或
  登录态变化后快照失效。
- 演示模式：零网络。
- 安全：LRCLIB 请求头里没有 `Cookie`；网易云 / QQ 请求头里没有 B 站 Cookie，且只出现
  清洗后的关键词；非法 bvid 400；字幕 URL 白名单拒绝外域 / userinfo / 反斜杠与非 ASCII
  host、拒绝 3xx，响应体超 4 MB 拒绝（三家在线来源同样 4 MB）。
- 接口：7 个端点的正常与错误路径、`/search` 按来源分组与每来源 5 条上限、部分来源失败、
  `/use` 错误 source、`/sources` 六个来源项与 matched、导入超限、删除、偏移 clamp、
  `offset_mode` 往返、`lyrics_netease` / `lyrics_qq` 设置往返。

安卓端另有（纯 JVM，见 `LyricsProvidersTest` / `LyricsModelsTest` / `LyricsRepositoryTest`）：

- provider 解析：网易云搜索结果（毫秒转秒、多歌手 `/` 拼接）、密文 / `nolyric` / `uncollected` /
  空歌词 → 未命中；QQ musicu 搜索（`mid`、`interval` 秒、多歌手）、base64 歌词解码、非法
  base64 / 空歌词 → 降级；非法 id 拒绝、超 4 MB 响应体拒绝、请求头 / Referer 校验。
- 跨来源：三家合并后按统一分数排序，完全同分时先按来源优先级（LRCLIB > 网易云 > QQ）
  再按 id；搜索面板每来源 5 条 / 总计 15 条、慢来源只丢自己。在线搜索整轮 7 秒与前 5 条
  候选各自 3 秒拉词预算是实现约定，其中搜索预算超时降级有覆盖，单条拉词预算暂无独立用例。
- id / pin：候选、matched、pin 全为字符串；`lrclib` 数字 id 转字符串后仍能按 pin 解析；
  在线来源 pin 必须带候选且来源一致；关闭对应设置后 pin 与缓存都被跳过。
- 偏好迁移与版本：v1 数字 `pinId` 迁移成字符串并可解析；`PREFS_VERSION = 2`、
  `CACHE_VERSION = 3`，版本不符的数据直接丢弃。
- 阶梯 / 换源：本地优先、人工字幕、在线并行、AI 兜底；换源菜单六个来源项与 per-source
  `matched`；在线可用性逐来源现算（命中搜索缓存时零额外请求），B 站条目复用 5 分钟快照。

## 已实现文件索引

服务端：

- `bilimuse/lyrics.py`：`LyricsService`（`resolve` / `sources` / `search` / `use_source` /
  `import_lrc` / `delete` / `update_prefs`）、`parse_lrc_text` / `parse_lrc_bytes` /
  `parse_lrc_file`、`clean_title`、`title_candidates`、`query_plan`、`score_record` /
  `rank_matches` / `pick_match`、`subtitle_lines`、`demo_lines`、`is_valid_bvid` / `clamp_offset`；
- `bilimuse/lyrics_providers.py`：`ProviderTrack`、`NeteaseProvider` / `QQMusicProvider`
  （`search` / `lyric`）、`search_keywords`、`valid_source_id`、id 校验与响应体上限；
- `bilimuse/lyrics_offset.py`：`estimate_offset`（自动偏移校准纯函数）；
- `bilimuse/api.py`：`BiliClient.subtitle_tracks` / `subtitle_body`，以及模块级
  `subtitle_url`（字幕 URL 白名单）；
- `bilimuse/server.py`：7 个 `/api/lyrics` 路由（`GET` / `POST` / `DELETE /api/lyrics/{bvid}`、
  `GET /sources`、`POST /prefs`、`GET /search`、`POST /use`）与 `SettingsPatch` 的
  `lyrics_online` / `lyrics_bili` / `lyrics_netease` / `lyrics_qq` 四项。

网页 / 桌面：

- `bilimuse/web/index.html`：`#np-lyrics` 整页歌词、走带入口 `#np-lyrics-btn`、设置里的
  `lyrics-online` / `lyrics-bili` / `lyrics-netease` / `lyrics-qq` 开关；
- `bilimuse/web/app.js`：`lyrics*` 函数（`lyricsToggle` / `lyricsLoadCurrent` /
  `lyricsApplyResult` / `lyricsBuildLines` / `lyricsUpdateActive` / `lyricsCenterActive` /
  `lyricsSeekTo` / `lyricsNudgeOffset` / `lyricsReadFile` / `lyricsOpenSearch` /
  `lyricsToggleSources` 等）、来源徽标表与 `state.lyrics*` 字段；
- `bilimuse/web/style.css`：歌词区布局、活动行（粉色下划线）、来源徽标、上下细线、空态与响应式规则（`np-lyrics*`）。

安卓：

> 网易云 / QQ 两个来源已在安卓端实现，行为、常量与文案与网页 / 桌面一致。

- `data/LyricsModels.kt`：`LyricsLine` / `LyricsResult` / `LyricsMeta` / `LyricsMatched` /
  `LyricsAvailable` / `LyricsCandidate` / `LyricsSourceOption` / `LyricsPrefs`；
- `data/LyricsLrc.kt`：LRC 解析与编码回退；
- `data/LyricsMatch.kt`：标题清洗、候选、查询计划、打分与硬过滤；
- `data/LyricsOffset.kt`：自动偏移校准纯函数（与 Python 同一套常量）；
- `data/LyricsProviders.kt`：`ProviderTrack` / `LyricsProvider` / `NeteaseProvider` /
  `QQMusicProvider` / `providerKeywords` / `LyricsProviderIds`（id 校验）；网易云 / QQ 独立
  客户端，4 MB 响应体上限、6 秒超时、QQ 歌词 base64 解码；
- `data/LyricsRepository.kt`：来源阶梯、本地文件、缓存、并行 LRCLIB、B 站字幕、跨来源择优、
  per-source pin、校准与偏好；
- `ui/LyricsPanel.kt`：`LyricsPanel` 及工具行 / 列表 / 空态 / 回到当前 / 换源与搜索对话框；
- `MainViewModel.kt`：`LyricsUiState`、`lyrics: StateFlow<LyricsUiState>`，以及
  `toggleLyrics` / `openLyrics` / `closeLyrics` / `reloadLyrics` / `setLyricsOffset` /
  `importLyrics` / `searchLyrics` / `useLyricsCandidate` / `selectLyricsSource` /
  `setLyricsOnline` / `setLyricsBili` / `setLyricsNetease` / `setLyricsQq`。

测试：

- `tests/test_lyrics.py`、`tests/test_lyrics_api.py`、`tests/test_lyrics_offset.py`、
  `tests/test_lyrics_providers.py`（网易云 / QQ 客户端与跨来源编排）；
- `android/app/src/test/kotlin/com/bilimuse/app/data/LyricsLrcTest.kt`、
  `LyricsMatchTest.kt`、`LyricsOffsetTest.kt`、`LyricsModelsTest.kt`、
  `LyricsProvidersTest.kt`、`LyricsRepositoryTest.kt`。
