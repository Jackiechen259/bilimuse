# 安卓版（Kotlin + Compose + Media3）

![安卓版播放界面](../assets/android.png)

收藏夹与迷你播放器：

![安卓版收藏夹](../assets/android-library.png)

安卓版不是一个"套壳网页"，而是把播放链路原生化：

- UI 用 **Jetpack Compose** 重写，适配手机、支持锁屏/通知栏/蓝牙控制；
- 播放器用 **Media3 ExoPlayer**，通过自定义 `DataSource` 直接吃 BTR 引擎的输出；
- BTR 引擎、WBI 签名、扫码登录、收藏夹、playurl 全部 **用 Kotlin 重写**，不依赖 Python；
- 账号密码 / 手机验证码登录通过 App 内嵌的 B 站官方 H5 登录页完成（极验人机验证在官方页里），成功后只导入 cookie；
- 不需要在手机上跑本地 HTTP 服务，也不需要浏览器。

## 整体结构

```
┌──────────────────────────── Android App ─────────────────────────────┐
│  Compose UI                                                          │
│    LibraryScreen / NowPlayingScreen / LoginDialog / SettingsSheet    │
│    FavoritesScreen（独立的收藏夹管理页）                             │
│         │                                                            │
│  MainViewModel  ──→  BiliClient（OkHttp + WBI 签名 + Cookie）          │
│         │                 └──→ B 站 Web API                          │
│         │                                                            │
│  PlayerController（MediaController）                                  │
│         │                                                            │
│  PlaybackService（MediaLibraryService，前台服务）                      │
│         │                                                            │
│  ExoPlayer ──→ BtrDataSource ──→ StreamRegistry ──→ BTR 引擎          │
│                                                   │                  │
│                                                   └──→ 多个 CDN 节点   │
└──────────────────────────────────────────────────────────────────────┘
```

和网页版"本地 HTTP 服务 + `<audio>`"最大的区别：

| | 网页版 / 桌面版 | 安卓版 |
| --- | --- | --- |
| 播放器 | 浏览器 `<audio>` 请求本地 `/api/stream` | ExoPlayer 通过 `BtrDataSource` 直接读取 |
| 多线程 | 服务端按 Range 并发拉流 | 引擎按块并发拉流，DataSource 顺序吐字节 |
| 拖动进度条 | HTTP Range 重开连接 | ExoPlayer `seek` → 关闭旧 reader、按新 position 新建 reader |
| 后台播放 | 浏览器标签页 | 前台 Service + MediaSession，通知栏/锁屏可控 |
| 鉴权存储 | `~/.config/bilimuse/session.json`（0600） | 应用私有 SharedPreferences（`allowBackup=false`） |

## 为什么不塞一个 Python 边车

桌面版可以带 Python 边车，但安卓上要么用 Chaquopy（APK 多 ~50 MB、启动慢、
pydantic-core 等原生依赖适配麻烦），要么为了一个本地 HTTP 端口再起一套服务。
BTR 的核心是 OkHttp + 协程就能表达的 HTTP 分块与调度，重写的可控性更高；
而且直接做 Media3 的 `DataSource` 还能省掉一次本地 HTTP 转发。

## 目录

```
android/
├── settings.gradle.kts / build.gradle.kts
├── gradle/                    # Gradle wrapper
├── gradlew / gradlew.bat
├── keystore/
│   └── bilimuse-debug.jks     # 只用于 debug APK，可直接 sideload
├── app/src/main/kotlin/com/bilimuse/app/
│   ├── btr/                   # BTR 引擎（bilimuse/btr.py 的 Kotlin 移植）
│   │   ├── BtrModels.kt       # Source / CdnPool / Stats / Snapshot
│   │   └── BtrEngine.kt       # probe / buildStream / hedging / reader
│   ├── data/
│   │   ├── Wbi.kt             # WBI 签名（与 Python 实现逐字节一致）
│   │   ├── BiliClient.kt      # 扫码登录 / 收藏夹 / playurl / 音轨选择
│   │   ├── SessionStore.kt    # 登录态持久化
│   │   ├── SettingsStore.kt   # BTR / 收藏夹显示设置持久化
│   │   ├── LyricsModels.kt    # 歌词行 / 结果 / 候选 / UI 状态
│   │   ├── LyricsLrc.kt       # LRC 解析与编码回退（纯 JVM，可单测）
│   │   ├── LyricsMatch.kt     # 标题清洗、在线候选与打分（纯 JVM，可单测）
│   │   ├── LyricsProviders.kt # 网易云 / QQ 非官方客户端与关键词
│   │   ├── LyricsRepository.kt# 来源阶梯、本地文件、缓存、B 站字幕、在线择优
│   │   ├── DemoCdn.kt         # 演示模式：合成 WAV + 限速 Interceptor
│   │   ├── StreamRegistry.kt  # 30 分钟 / 48 条音轨缓存，懒解析
│   │   └── update/            # GitHub Releases 自动更新（检查/下载/校验/安装）
│   ├── player/
│   │   ├── PlaybackService.kt # MediaLibraryService + ExoPlayer
│   │   ├── AutoLibrary.kt     # Android Auto 收藏夹媒体库树 + 分页
│   │   ├── PlayerController.kt# UI ↔ MediaController 桥（含实际播放队列）
│   │   ├── PlayQueueUiState.kt# 队列面板的纯展示状态与文案
│   │   └── BtrDataSource.kt   # Media3 DataSource
│   ├── ui/                    # Compose 界面、主题、登录/收藏夹/设置/更新/播放队列/歌词
│   │   ├── Theme.kt           # 四套主题调色板、Material3 映射与主题令牌
│   │   ├── LyricsPanel.kt     # 整页同步歌词
│   │   └── Motion.kt          # 动效令牌 / 减弱动效 / 按压 / 骨架屏
│   ├── MainViewModel.kt
│   └── MainActivity.kt
└── app/src/test/kotlin/...    # JVM 测试（不需要模拟器）
```

## 环境要求

- JDK 17（AGP 8.7 / Gradle 8.11 的要求）
- Android SDK Platform 35、Build-Tools 35
- 构建机器能访问 Google Maven / Maven Central

`android/local.properties` 里写 SDK 路径（该文件不入库）：

```properties
sdk.dir=/home/you/Android/Sdk
```

也可以只设 `ANDROID_HOME`。没有 `local.properties` 时 Gradle 会读 `ANDROID_HOME`。

## 构建与安装

```bash
cd android

# 调试包（用仓库内自带的 debug 签名，可直接安装）
./gradlew :app:assembleDebug

# 产物
# android/app/build/outputs/apk/debug/app-debug.apk

adb install -r app/build/outputs/apk/debug/app-debug.apk

# R8 release 包（约 2.5 MB；未配置正式签名时回退到仓库内 debug key，产物可直接安装）
./gradlew :app:assembleRelease

# 本地模拟 CI 的发布版本号（自动更新比较的就是 versionName）
./gradlew :app:assembleRelease -PbilimuseVersionName=0.2.10 -PbilimuseVersionCode=210
```

第一次构建会下载 Compose、Media3、OkHttp、Coil、ZXing 等依赖，约 1–3 分钟。

跑 JVM 测试（不需要手机或模拟器）：

```bash
./gradlew :app:testDebugUnitTest
```

CI 或没有 `~/.android/debug.keystore` 的环境也能直接构建：`app/build.gradle.kts`
里的 debug 签名指向 `android/keystore/bilimuse-debug.jks`。release 构建在没有
`BILIMUSE_ANDROID_*` 签名环境变量时也会回退到这个公开密钥，这样 sideload 和自动更新
链路开箱可用；但公开密钥意味着任何人都能伪造同包名 APK，**正式分发请配置自己的
签名**（见下面「自动更新」里的签名说明）。

## 本地测试环境（模拟器）

本机开发用两条命令，模拟器与其它项目隔离（专用 AVD `BiliMuse_API_36`，固定端口
`5556`，不会占用默认的 `emulator-5554`）：

```bash
# 启动可见模拟器 → 增量构建 → 安装 → 直接进入演示模式
bash scripts/android-test-env.sh dev

# 无窗口启动模拟器，跑 Compose UI 冒烟测试
bash scripts/android-test-env.sh ui-test

# 其它
bash scripts/android-test-env.sh doctor   # 检查 SDK / AVD / 加速
bash scripts/android-test-env.sh stop     # 关闭专用模拟器
```

Windows PowerShell 用同名包装器：`.\scripts\android-test-env.ps1 dev`。

`dev` 选项：`--headless`（无窗口）、`--no-build`（跳过构建）、`--no-launch`（只装不启动）。
每次改完代码重跑同一条命令即可；覆盖安装会保留登录态和设置。

首次运行会自动创建 AVD，需要本机已有系统镜像
`system-images;android-36;google_apis;x86_64` 与 `pixel_8` 设备档。启动日志在
`android/build/emulator-5556.log`。模拟器默认用 ANGLE（D3D11）渲染；如果窗口创建后
立即退出，可改用纯软件渲染：`BILIMUSE_GPU=swiftshader_indirect bash scripts/android-test-env.sh dev`。

`ui-test` 先 `pm clear` 应用数据，再以 `ANDROID_SERIAL=emulator-5556` 运行
`:app:connectedDebugAndroidTest`，只操作专用模拟器。冒烟覆盖：演示书库 → 播放第一首 →
播放页 → 播放队列 → 点第二首切歌 → 歌词页 → 设置里切换四套主题。报告在
`android/app/build/reports/androidTests/connected/index.html`。

`dev` 的演示直达依赖 debug 构建的 `demo` intent extra，release 构建会忽略该参数。

## Android Auto（车机）

安卓版通过 Media3 的 `MediaLibraryService` 向 Android Auto 暴露一个媒体库树：

```
Android Auto                         PlaybackService
    │                                      │
    ├─ 浏览根节点 ────────────────────────→ 收藏夹列表
    ├─ 打开收藏夹 ────────────────────────→ 收藏夹内稿件（固定 B站分页缓存按窗口切片）
    └─ 选择稿件 ──────────────────────────→ MediaItem(mediaId=bvid, bilimuse://track/{bvid})
                                                │
                                                ▼
                                     ExoPlayer + BtrDataSource + BTR
```

车机端当前支持：

- 根菜单 → 账号下显示中的收藏夹（按本机隐藏设置过滤）→ 收藏夹内的稿件；
- 点击稿件播放，交给现有 `MediaSession` 队列，手机端播放状态会同步；
- 车机/方向盘上的播放、暂停、上一首、下一首、拖动进度继续沿用 MediaSession；
- 媒体项包含标题、UP 主、封面和时长；`AutoLibraryDataSource` 用固定大小 B站分页缓存，
  再按 `onGetChildren(page, pageSize)` 的窗口切片，避免两端 pageSize 不一致导致跳条目。

实现入口：

- `PlaybackService` 从 `MediaSessionService` 改为 `MediaLibraryService`，实现
  `onGetLibraryRoot` / `onGetItem` / `onGetChildren`，并用 `SettableFuture` 把挂起函数桥接给 Media3；
- `AutoLibrary.kt` 负责媒体 ID、根节点/收藏夹/播放项映射和短期缓存；
- `AndroidManifest.xml` 增加 `com.google.android.gms.car.application` 元数据和
  `android.media.browse.MediaBrowserService` intent-filter；
- `res/xml/automotive_app_desc.xml` 声明 `<uses name="media" />`。

使用前注意：

- **必须先在手机上的 BiliMuse 登录**；车机端不提供登录界面。未登录时根节点会提示先在手机上登录，且列表为空。
- 当前只做媒体浏览和播放，不提供车机端搜索、收藏管理或登录；语音搜索尚未接入。
- 这是 Android Auto 媒体应用接入，不是 Android Automotive OS 的原生车机 App。
- 车机是否展示应用还受手机 Android Auto 版本、车辆主机和应用分发渠道影响。

本地用 Desktop Head Unit（DHU）验证：

```bash
# 手机 Android Auto 设置中开启开发者模式并启动 Start head unit server
adb forward tcp:5277 tcp:5277

# DHU 位于 Android SDK extras 中；实际目录可能因 SDK 版本略有不同
cd "$ANDROID_HOME/extras/google/auto/desktop-head-unit"
./desktop-head-unit
```

DHU 启动后在媒体应用里应能看到 BiliMuse，选择收藏夹和稿件即可验证浏览与播放。
当前开发环境没有可用的 Android Auto/DHU，因此该链路已通过编译和 JVM 单测验证，
但尚未在真实车机上回归。

## 自动更新（GitHub Releases）

安卓版内置了基于 GitHub Releases 的更新链路：启动时静默检查，设置页里可以手动检查，
发现新版本后下载 APK、校验，再交给系统安装器。更新源与桌面版共用同一个仓库，
但安卓不依赖 `latest.json`，直接查询 GitHub 的「最新 Release」接口。

```
启动 2.5 秒后 / 手动点「检查更新」
        │
        ▼
GET https://api.github.com/repos/Jackiechen259/bilimuse/releases/latest
        │
        ├── 404（还没有发布版）→ 静默忽略
        ├── 版本 ≤ 当前 versionName → 已是最新
        └── 版本更新 → 从 assets 里挑 *.apk
                 │
                 ▼
下载到 getExternalFilesDir()/updates（没有外部目录则 filesDir/updates）
        │
        ▼
校验：资产大小 + GitHub 的 sha256 digest（接口提供时）
      APK 包名 / versionCode / versionName
      APK 签名与当前安装应用一致
        │
        ▼
FileProvider → 系统 Package Installer（用户确认安装）
```

- 入口：**设置 → 关于 →「检查更新」**。发现更新后可以查看 Release 说明、下载进度和安装按钮。
- 自动检查默认开启：冷启动 2.5 秒后执行一次，成功后 6 小时内不重复；可在设置里关闭。
  手动检查不受 6 小时限制。
- `/releases/latest` 只返回**已发布**的版本，所以草稿（draft）和 Pre-release 不会推送给用户。
- Android 不允许普通应用静默安装：下载完成后仍需用户在系统安装器里点确认。第一次安装还要
  允许「安装未知应用」，App 会自动跳到对应系统设置页。
- 下载没有常驻后台服务：App 进程被杀会中断，重新打开后重新下载即可。
- APK 放在应用专属目录，下一次下载会清理旧文件；安装时通过 `androidx.core.content.FileProvider`
  以 `content://` URI 授权给系统安装器。
- GitHub 未认证 API 的限制是 60 次/小时/IP。自动检查有 6 小时节流，正常使用不会触发；
  手动连点会看到「请求次数已达上限」的提示。

### 签名与安装包一致性

自动更新能不能覆盖安装，取决于**签名是否一致**。`app/build.gradle.kts` 的 release 签名规则：

| 环境变量 | 用途 |
| --- | --- |
| `BILIMUSE_ANDROID_KEYSTORE` | keystore 文件路径 |
| `BILIMUSE_ANDROID_STORE_PASSWORD` | keystore 密码 |
| `BILIMUSE_ANDROID_KEY_ALIAS` | key alias |
| `BILIMUSE_ANDROID_KEY_PASSWORD` | key 密码 |

四个变量都设置时使用正式签名；缺任意一个就回退到仓库内的 `keystore/bilimuse-debug.jks`。
GitHub Actions 从 Secrets 读取以下配置（缺少密码/alias 时工作流会直接报错，不会静默回退）：

| Secret | 值 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | keystore 文件的 base64（`base64 -w0 bilimuse-release.jks`） |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密码 |
| `ANDROID_KEY_ALIAS` | key alias |
| `ANDROID_KEY_PASSWORD` | key 密码 |

在仓库的 **Settings → Secrets and variables → Actions → New repository secret** 里添加
（是 Secrets，不是 Variables；也可以用 `gh secret set`）。**建议在第一次发布 Release 前就配置好**：
一旦用调试密钥发过版，再换正式密钥，已安装用户必须先卸载才能升级。

生成一份正式签名（只需要做一次，**keystore 和密码务必另行备份**）：

```bash
keytool -genkeypair -v -keystore bilimuse-release.jks -alias bilimuse \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 bilimuse-release.jks   # macOS 用：base64 -i bilimuse-release.jks
```

注意：

- 从调试签名切到正式签名（或更换 key）后，已安装旧版的用户必须**先卸载**才能装新版；
  Android 会拒绝签名不一致的覆盖安装。应用内更新会提前检查并提示签名不一致。
- keystore 丢失后，无法再给已安装用户推送更新，只能让用户手动重装。
- 仓库里的调试密钥是公开的，任何人都能伪造同包名 APK；正式分发不要用它。

### 发布一个可自动更新的版本

1. 同步版本号（`desktop/src-tauri/tauri.conf.json` 等，见 [DESKTOP.md](DESKTOP.md#发布一个可自动更新的版本)），提交。
2. 打 tag 并推送：

   ```bash
   git tag v0.2.10
   git push origin v0.2.10
   ```

3. `.github/workflows/release.yml` 在普通 push 到 `main` 时只跑校验、测试并预热 Gradle 缓存；
   推 tag 或手动触发时才创建/复用**草稿** Release，`android` job 会：
   - 从 tag 解析 `versionName=0.2.10`、`versionCode=210`
     （`major * 10000 + minor * 100 + patch`）；
   - 用 JDK 17 运行 `:app:testDebugUnitTest` 与 `:app:assembleRelease`（有 Secrets 就用正式签名）；
   - CI 通过 `BILIMUSE_MAVEN_MIRROR`（默认 Google 托管的 Maven Central 镜像）解析依赖，
     遇到 429 / 超时自动退避重试；
   - 把 APK 命名为 `BiliMuse-android-0.2.10.apk`，连同 `.sha256` 上传到同一个**草稿** Release。
4. 打开 GitHub 的草稿 Release，确认 APK 已上传，再点 **Publish release**。只有发布后，
   应用内检查才能看到它。
5. 已安装旧版本的设备在下次冷启动（或手动检查）时会看到更新。

APK 资产的选择规则：优先名字带 `universal` 的；其次没有 ABI 标记的（CI 产出的唯一 APK
属于这种）；再次才是匹配设备 ABI（`arm64-v8a` / `armeabi-v7a` / `x86_64` / `x86`）的分包；
明确标了其他 ABI 的分包会被忽略。一个 Release 里放多个 APK 时请按 ABI 命名。

如果 fork 到自己的仓库，记得把更新源改过去：构建时传
`-PbilimuseUpdateRepo=<owner>/<repo>`，或直接修改 `app/build.gradle.kts` 里的默认值。

### 更新相关代码

| 文件 | 职责 |
| --- | --- |
| `data/update/UpdateModels.kt` | 版本号解析/比较、Release JSON、APK 资产选择 |
| `data/update/GitHubReleaseApi.kt` | 请求 `/releases/latest`，映射 404 / 403 / 坏 JSON |
| `data/update/GitHubUpdater.kt` | 自动检查节流、下载、sha256 与 APK 校验 |
| `data/update/ApkInstaller.kt` | FileProvider、系统安装器、未知来源权限设置 |
| `data/update/UpdateUiState.kt` | 设置页与更新弹窗共享的状态 |
| `ui/UpdateDialog.kt` | 更新说明、下载进度、安装入口 |

## 功能

- 三种登录：原生扫码；账号密码 / 手机验证码（B 站官方登录页 + 极验人机验证）
- 登录态只写应用私有目录；密码和短信验证码只在官方登录页内处理，App 不保存
- 收藏夹列表、夹内搜索、分页加载（每页 30 条）
- 收藏夹显示管理：从书库的「管理收藏夹」进入独立页面逐项开关，隐藏项不会出现在手机列表和 Android Auto 中；
  只影响本机显示，不会取消 B 站收藏，新收藏夹默认显示
- 点击播放、队列、上一首/下一首、拖动进度、随机、单曲循环/列表循环
- 播放队列：正在播放页右上角的队列键打开底部面板，查看当前队列、顺序/随机范围与进度，
  点任意行直接切歌；长队列懒加载，顺序播放时可在队尾加载下一页
- 随机播放覆盖**整个收藏夹**：开启随机后会在后台把剩余分页全部拉下来，再补进播放队列，
  不再局限于列表已经加载过的内容；夹内搜索时同样覆盖全部搜索结果。播放页会显示
  「正在加载整个收藏夹 x/y」以及最终的随机范围
- 音质优先级：Hi-Res 无损 → 杜比全景声 → 最高码率
- BTR 开关、并发数（2–24）、分块大小（256 KB / 512 KB / 1 MB）、无损优先
- 实时引擎指标：节点、并发、块进度、瞬时速度、对冲/重试次数
- 播放页可隐藏 BTR 详情卡片（设置 → 播放页 →「显示 BTR 详情」）
- 整页同步歌词：播放页顶部「词」按钮切换，自动跟随、点行 seek、±0.5s 偏移、导入 `.lrc`；
  来源标注本地 / B 站字幕 / LRCLIB / 网易云音乐 / QQ 音乐，来源阶梯与网页 / 桌面一致
- 后台播放：锁屏、通知栏、耳机线控/蓝牙按键（MediaSession）
- 演示模式：不登录也能跑通整条播放链路，每条连接限速 320 KB/s，可直观看到 BTR 与单连接的差别
- GitHub Releases 自动更新：启动静默检查（可关）、设置页手动检查、下载进度、APK 完整性与签名校验后交给系统安装器
- 四套界面风格：淡蓝（默认）/ 深色 · 墨 / 浅色 · 纸 / 暖调 · 米，与网页 / 桌面同名同值；
  设置 → 界面 → 界面风格切换，本机持久化，系统栏图标随主题自动切换
- 触感扁平界面（Flat Press 2.0）：多层实色表面、层级圆角（6–18dp）、克制微阴影与 3dp 圆角粉色播放头；设置 → 界面可关闭动效

## 界面风格与动效

四套主题（`AppTheme.SKY / INK / PAPER / CREAM`，默认 `SKY` 淡蓝）在 `ui/Theme.kt` 中以 `BiliPalette` 定义，
值见 [DESIGN.md](DESIGN.md)。设置 → 界面 → 界面风格切换，`SettingsStore` 写入
SharedPreferences；`MainActivity` 同时切换浅色 / 深色系统栏图标。

动效统一收在 `ui/Motion.kt`，所有页面通过 `LocalMotion` 读取同一份 `MotionSpec`：

- 保留 120–380ms 的页面淡入上浮、首屏错峰与按压反馈（`pressScale` 0.92–0.99）。
- 首屏列表最多前 8 行按 16ms 步长轻量上浮；滚动复用的深列表项不再重复入场。
- 已移除封面重力视差、封面主色提取、环境光 / 极光、播放键呼吸光环、封面扫光、
  弹窗弹簧与页面缩放转场。
- 走带进度用 600ms 线性补间磨平 500ms 的进度 tick；播放 / 暂停图标 120ms 交叉淡入。
- 用户可以在 **设置 → 界面 → 界面动效** 关闭；系统「移除动画 / 减少动态效果」时自动停用
  （同时检查 `ValueAnimator.areAnimatorsEnabled()` 与 animator / transition 缩放）。
- 列表 / 队列当前项使用 3dp 圆角粉色播放头 + `10dp` 圆角选中底；小封面 `8dp`、详情封面 `14dp` 圆角配 `12dp` 投影；播放键保留全圆并配 `6dp` 投影。

## 播放队列

正在播放页右上角的队列键打开底部面板，和网页 / 桌面版播放详情页右侧的播放队列对应：

- 标题旁显示曲目总数，第二行是「顺序播放」或「随机播放 · 整个收藏夹 / 全部搜索结果」，
  右侧是当前 `03 / 128`；顺序播放还有未加载的页时提示「还有更多未加载」。
- 当前曲目有粉色指示条、高亮底色和跳动的均衡器；点任意行直接切歌，点当前行只在暂停时恢复播放，
  不会从头重播。
- 顺序播放时，队尾的「加载下一页」会同时把新一页追加到列表和正在播放的队列；只有列表仍停在
  同一个收藏夹 / 搜索视图时才提供，避免把另一个收藏夹的内容混进当前队列。
- 队列直接来自 MediaController 的实际时间线：通知栏、耳机线控和 Android Auto 切换曲目或改动队列，
  面板也会同步。队列可能上千首，面板用 `LazyColumn` 懒加载，打开时自动把当前曲目滚进视野。
- 随机播放的推进顺序由 ExoPlayer 内部的 ShuffleOrder 维护；面板直接从时间线展开这一轮的
  随机顺序（`Timeline.getFirstWindowIndex(true)` / `getNextWindowIndex(..., true)`），
  所以行顺序就是实际播放顺序，`03 / 128` 是当前曲目在随机队列里的位置，点行时再换算回
  时间线位置。队列补全、追加新曲目或切换随机模式后，面板会立即按新的随机顺序重排。

数据流：

```
MediaController ──(timeline / shuffle 变化)──> PlayerController.queue
                                                 │
列表分页 / 收藏夹快照 ──> MainViewModel.queueMeta ─┴──> PlayQueueUiState ──> PlayQueueSheet
```

`PlayerController` 只在时间线或随机模式变化时重建队列，进度 tick 不复制列表；
`PlayQueueUiState` 的文案与分页判断是纯数据逻辑，由 `PlayQueueUiStateTest` 覆盖。

## 歌词

正在播放页顶部工具区有「词」按钮（`LyricsToggleButton`，对应网页版 `#np-lyrics-btn`）。
打开后用 `LyricsPanel` 替换封面与曲目信息，进度条 / 走带 / 队列保持可见；再点「词」、
工具栏的收起按钮或系统返回键回到封面视图。

- 自动跟随：`LazyColumn` 按播放位置高亮当前行并居中；用户拖动列表后暂停跟随，底部出现
  「回到当前」，点它或切歌后恢复。
- 点行 seek：同步歌词点任意一行跳到 `timeMs + offsetMs`；静态歌词（`synced=false`）不跟随、
  不显示偏移控件。
- 偏移：步进 ±0.5s、范围 ±30s、可一键复位，按 bvid 持久化；在线来源（LRCLIB / 网易云 /
  QQ）命中且本视频有字幕时会自动校准整首偏移，工具行显示「自动校准」/「手动」徽标；
  复位并重新解析可恢复自动校准。工具行同时显示来源标签与匹配来源的歌名 / 歌手。
- 换源：工具行「换源」用 `ModalBottomSheet` 列出 `LyricsRepository.sources()` 的各来源可用性
  （含「自动匹配」）；选 `bili` / `local` / `demo` 调 `setPin()` 后重新解析，选在线候选
  （LRCLIB / 网易云 / QQ）走 `useCandidate()`，「自动匹配」清掉 pin。解析后 5 分钟内换源面板
  复用 B 站字幕探测快照，在线来源逐来源现算但命中搜索缓存，通常不再重复请求
  B 站 / LRCLIB / 网易云 / QQ。
- 搜索：工具行「搜索」弹对话框，预填 `LyricsMatch.searchQuery()` 清洗后的歌名 / 歌手，输入
  防抖 400ms 查 `LyricsRepository.search()`，点某条候选 `useCandidate()` 并立即刷新。
- 导入：`ActivityResultContracts.OpenDocument` 拉起系统文件选择器（`text/plain` 优先，兼容
  没有 MIME 的 `.lrc`），读成文本交给 ViewModel，按 UTF-8 写进应用私有目录。
- 设置：设置 → 歌词 →「在线匹配歌词」（`lyricsOnline`，LRCLIB / 网易云 / QQ 的总开关）、
  「网易云音乐」（`lyricsNetease`）、「QQ 音乐」（`lyricsQq`）与「读取 B 站字幕」（`lyricsBili`）
  四个开关；关闭后对应来源直接跳过，本地 LRC 与演示歌词不受影响。
- 演示模式（`DEMO0001..3`）显示与网页 / 桌面同一份演示歌词，不联网。
- 数据层 `LyricsRepository` 与网页 / 桌面共用同一套来源阶梯（本地 LRC → pin → B 站人工字幕
  → 在线并行择优（LRCLIB / 网易云 / QQ）→ B 站 AI 字幕 → 无）和清洗 / 打分规则，细节见
  [LYRICS.md](LYRICS.md)。

只在歌词视图打开时才解析（`MainViewModel.toggleLyrics` / `openLyrics`），切歌时若打开则重载，
迟到回包按 `bvid` 丢弃；加载、没有歌词或出错都只显示空状态，不影响播放。

## 登录方式

| 方式 | 实现 | 人机验证 | 说明 |
| --- | --- | --- | --- |
| 扫码 | 原生 `BiliClient` + ZXing | 不需要 | 最快，只把 SESSDATA 等 cookie 写入本机 |
| 账号密码 | WebView 加载 B 站官方 H5 登录页 | 极验，由官方页处理 | App 只读取 cookie，不读取密码输入框 |
| 手机验证码 | 同上 | 极验，由官方页处理 | 发送短信/校验都在官方页里完成 |

B 站的密码登录和短信登录都强制要求极验 `validate`/`seccode`（实测不带验证码直接 POST
返回 `-105 验证码错误`）。在 App 里自己实现极验 SDK 既脆弱又容易踩风控，所以这两种方式
使用官方 H5 页：

1. 打开登录页前清空 WebView 的 cookie / localStorage；
2. WebView 只允许在 `bilibili.com`、`biligame.com`、`hdslb.com`、`geetest.com` 域内导航；
3. 每 1 秒读一次 `CookieManager`，拿到 `SESSDATA` 后交给 `BiliClient.completeLoginFromCookies()`；
4. 临时替换原生 cookie，调 `/x/web-interface/nav` 校验，成功才持久化；失败恢复旧登录态；
5. 关闭 WebView 时销毁实例。App 代码不会读取密码或验证码字段。

“账号密码”入口会自动点一下官方页里的 `.login-type-toggle` 切到密码表单（带重试，
选择器失效也不影响手动点击页面内的“账号密码登录”）。

网页版 / 桌面版目前仍只有扫码登录；它们没有内嵌一个带 cookie 访问权限的官方登录窗口，
要支持密码/短信需要额外的浏览器窗口和 cookie 交换，后续可以再做。

## BTR 移植细节

`bilimuse/btr.py` 里的每个关键行为都保留了：

| Python | Kotlin |
| --- | --- |
| `expand_mirrors()` | `expandMirrors()` |
| `probe()` 64 KB 实测吞吐 | `probe()` + OkHttp `call.timeout(3s)` |
| 首个可用节点抢跑、后台补节点 | `buildStream(eager=true)` + `scope.launch { graft }` |
| `CdnPool.pick()` 速度平方加权 | `CdnPool.pick()`（线程安全，`@Volatile` + 锁） |
| 慢块对冲 | `hedged()` 用 `select` + `withTimeoutOrNull` |
| 断流续传 6 轮 | `download()` 返回已收字节，`chunk()` 从断点续 |
| 自适应并发（目标 4 MB/s） | `assemble()` 计算 `autoConcurrency`，`_rampUp()` |
| 按序输出 | `BtrReader`（有界 `LinkedBlockingQueue` + 协程生产者） |

一个 Kotlin 特有的点：Media3 的 `DataSource.read()` 是阻塞式调用，而引擎是协程。
`BtrReader` 在 IO 线程上跑生产者，按块写入容量 8 的队列，`read()` 从队列取字节；
关闭时取消 job 并唤醒阻塞的读，避免 seek 时残留下载任务。

## 测试

`./gradlew :app:testDebugUnitTest` 共 114 个 JVM 测试：

- **WbiTest**：mixin key、`w_rid`、中文/空格/特殊字符编码与 Python 实现一致
- **BtrEngineTest**：
  - 1 MB 文件、每条连接 400 KB/s：BTR 比单连接快 2 倍以上，字节完全一致
  - 非对齐 `start/end` 的 Range 读取字节精确
  - 一个 1.5 秒不回包的黑洞节点不会拖慢起播
- **DemoCdnTest**：合成 WAV 头正确、Range/Content-Range 正确、字节精确
- **PickAudioTest**：无损优先、关闭无损时选最高码率、无音轨时报错
- **SessionDataTest**：登录态 JSON 序列化/反序列化、cookie 头、未登录判定
- **CookieParsingTest**：WebView Cookie 头解析（值里带 `=`、空项、空白）
- **FolderPagerTest**：整夹翻页（逐页请求、bvid 去重、空页/重复页/页数上限停止、进度回调）
  与随机队列去重
- **AutoLibraryTest**：Android Auto 收藏夹 mediaId 的生成/解析，以及根节点等非收藏夹 ID 的拒绝
- **PlayQueueUiStateTest**：顺序 / 随机队列的总数、进度文案、未加载提示、加载更多与空队列状态
- **UpdateModelsTest**：版本号解析/排序、预发布版优先级、通用/ABI APK 选择、Release → AppUpdate、草稿/预发布过滤
- **GitHubReleaseApiTest**：MockWebServer 模拟 404、正常 Release、403 限流、坏 JSON，并检查请求路径与 `Accept` 头
- **MotionSpecTest**：关闭动效时错峰延迟归零、开启时按步长增长并在上限处封顶

测试里的假 CDN 是真正的 `MockWebServer`，按连接限速并支持 Range，不是 mock 引擎内部。

模拟器上的 Compose UI 冒烟（`DemoSmokeTest`）另走 `bash scripts/android-test-env.sh ui-test`，
覆盖演示书库、播放、播放页、队列切歌、歌词与四套主题，细节见「本地测试环境」。

## 已验证

- `:app:assembleDebug` 成功，产物 `app-debug.apk` 约 14 MB
- 114 个 JVM 测试全部通过
- Pixel 8 API 36 模拟器（软件渲染）上用演示模式验证：播放 → 打开正在播放 → 打开队列面板 →
  点选切歌 → 随机模式标签 → 返回关闭面板；并实机验证四套主题切换、浅色 / 深色系统栏图标、
  歌词页粉色下划线、搜索展开与收藏夹页转场
- Flat Press 改版后重新执行 `:app:compileDebugKotlin`、`:app:testDebugUnitTest`
  与 `:app:assembleDebug`，均通过；本次开发机没有连接安卓设备，`assets/android*.png`
  仍是改版前的截图，待有设备时补拍
- JVM 基准（1 MB 文件、每条连接 400 KB/s）：单连接 ~2.6 s，BTR 645 ms，**约 4.1x**
- 真实 B 站二维码接口冒烟通过：生成 `account.bilibili.com` 扫码 URL，轮询返回 `pending`
- Compose 界面在 Robolectric 中以 411×891 dp 真实渲染通过，截图见 `assets/android*.png`
- `:app:assembleRelease`（R8 + resource shrinking + lintVital）成功，v0.2.1 测试包 2.5 MB（versionCode 201，release 回退签名）
- APK manifest：`com.bilimuse.app`、minSdk 26、targetSdk 35、前台媒体服务、通知权限、
  `REQUEST_INSTALL_PACKAGES` 与 FileProvider 齐全
- debug 与 release 包均通过 apksigner v2 校验（未配置正式签名时使用项目内 debug key，可直接 `adb install`）
- 官方 H5 登录页在 411×891 手机尺寸下（Chromium 移动端模拟）实测：默认手机号验证码表单，`.login-type-toggle` 可切到账号密码表单

## 已知限制

- 专用模拟器已经能跑演示链路和 Compose UI 冒烟（见「本地测试环境」），但**真实账号的
  扫码 → 播放回归仍未做**（当前没有连接真机）。第一次装到手机上建议先用「演示模式」
  确认播放链路；`assets/android*.png` 仍是改版前的截图，待有设备时补拍
- 自动更新需要 Release 已发布且包含 APK 资产；草稿 / Pre-release 不会被应用看到
- Android 要求用户在系统安装器里确认，无法像桌面版那样静默安装；下载过程也不驻留后台服务
- 自动更新的系统安装器、未知来源授权流程尚未在真机上回归（开发机没有可用 KVM）
- 账号密码 / 手机验证码依赖 B 站官方 H5 登录页和 WebView；B 站改版时入口选择器可能变化（仍可手动点页面上的入口），必要时退回扫码登录
- 密码 / 短信登录页没有在真机上做完整回归（当前环境没有可用 KVM），WebView 登录页的移动端布局和密码入口已用 411×891 的 Chromium 验证
- 只播第一个分 P（和网页版一致）
- Hi-Res / 杜比需要大会员；杜比（E-AC3）是否可解取决于设备解码器
- 番剧、付费课程、部分版权内容拿不到 dash 音轨
- 暂无离线缓存 / 歌单持久化；换设备不会同步
- 演示音频首次生成约 12 MB，放在应用 cache 目录
- 冷启动时 MediaSession 连接、音轨解析和 CDN 探测叠加，首播会比切歌慢
- Android Auto 已接入媒体库协议，但当前环境没有 Android Auto/DHU/真车，车机端浏览和播放尚未实机回归；车机端也不支持登录和语音搜索
- 默认不向公网暴露任何端口（安卓版根本没有本地服务端口）

## 故障排查

| 现象 | 原因 / 处理 |
| --- | --- |
| 构建报 `Unsupported class file major version` | Gradle 跑在 JDK 21 但 AGP 需要 17？设置 `JAVA_HOME` 到 JDK 17 |
| `SDK location not found` | 建 `android/local.properties` 或设 `ANDROID_HOME` |
| 通知栏没有播放卡片 | Android 13+ 未授予通知权限；系统设置里打开 |
| 提示“登录已失效” | SESSDATA 过期；重新扫码登录 |
| 音轨解析失败 / 502 | 大会员音轨、番剧、版权内容或 CDN 风控；换一首或重新登录 |
| 演示模式没有声音 | 检查媒体音量；源码里限速只为演示，不会影响真实播放 |
| 检查更新提示 HTTP 403 / 请求次数已达上限 | GitHub 匿名 API 限制 60 次/小时/IP；等一小时后重试，或直接到 Releases 手动下载 |
| 安装更新提示“签名不一致” | 旧版与新版不是同一签名（换过 keystore）；先卸载旧版再装 |
| 点安装后跳到设置页 | 首次安装未知来源应用需要授权；打开「允许安装应用」后返回，App 会继续安装 |
| 自动更新看不到新版本 | 确认 Release 已 Publish（不是 Draft）、不是 Pre-release，且里面有 `BiliMuse-android-*.apk` |
