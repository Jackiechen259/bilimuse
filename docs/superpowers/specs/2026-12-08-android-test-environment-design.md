# 安卓本地测试环境 — 设计

- 日期：2026-12-08
- 状态：设计已确认，待实现
- 涉及端：安卓（`android/`）与仓库脚本、文档

## 背景

安卓版目前只有 114 个纯 JVM 单测（`./gradlew :app:testDebugUnitTest`），不需要模拟器，
但覆盖不到真实 UI、Media3 播放器、后台服务与系统弹窗。`docs/ANDROID.md` 多次记录
「开发机没有可用设备 / 模拟器」，扫码 → 播放、自动更新、Android Auto 等链路长期未做
真机回归，界面截图也来自 Robolectric 渲染而不是模拟器。

本机已经具备条件：

- Android SDK（platform 35 / 36、build-tools、platform-tools、emulator）齐全；
- WHPX 可用，模拟器可以用硬件加速；
- 已有一个 `Pixel_8_API_36` AVD，系统镜像 `system-images;android-36;google_apis;x86_64`
  已安装；
- 实测 debug APK 能构建、安装、启动，登录页有「先玩演示模式」，演示模式可离线播放。

但默认模拟器 `emulator-5554` 会与其它项目的会话争用（本机另一个项目 QuotaDroid 的会话
正在使用它）。直接共用会互相切前台、互相装包，无法稳定测试。

## 目标

1. 一条命令启动专供 BiliMuse 的模拟器，构建、安装并直接进入演示模式，供手动回归。
2. 一条命令在模拟器上跑 Compose UI 冒烟测试，覆盖主链路：启动 → 演示书库 → 播放 →
   播放页 → 队列 → 切歌 → 歌词 → 三套主题。
3. 测试环境与其它项目隔离：专用 AVD、固定端口、所有 adb 调用带 `-s`。
4. 不影响现有构建、release 行为和 114 个 JVM 单测。
5. 本机 Windows 上开箱可用，命令同时照顾 Git Bash 与 PowerShell。

## 非目标

- 不接 GitHub Actions / CI。
- 不做像素基线截图对比（冒烟只做交互与文案断言）。
- 不引入 Robolectric UI 测试，不替换现有 JVM 单测。
- 不做真机（USB 连接）适配；`connectedDebugAndroidTest` 本身仍可用于真机，但脚本默认
  只管理专用模拟器。
- 不做 Android Auto / DHU 自动化。

## 决策记录

| 决策 | 结论 |
| --- | --- |
| 模拟器 | 新建专用 AVD `BiliMuse_API_36`，Pixel 8 / API 36 / x86_64 / google_apis |
| GPU | 默认 ANGLE（D3D11）；本机实测 host 模式窗口创建后会立即退出，可用 `BILIMUSE_GPU` 覆盖 |
| 端口 | 固定 `5556`，避开默认 `5554` |
| 手动入口 | `scripts/android-test-env.sh dev`（PowerShell 用 `.ps1` 包装） |
| 自动入口 | `scripts/android-test-env.sh ui-test` |
| 演示直达 | debug 构建识别 `demo=true` intent extra；release 忽略 |
| UI 测试 | `androidTest` + Compose UI Test JUnit4，ActivityScenario 启动 |
| 清数据 | `dev` 保留应用数据；`ui-test` 先 `pm clear` |
| CU 集成 | 不做 |

## 总体结构

```
scripts/
├── android-test-env.sh      # bash 主脚本：doctor / dev / ui-test / stop
└── android-test-env.ps1     # Windows 包装器，转发到 Git Bash

android/app/src/androidTest/kotlin/com/bilimuse/app/
└── DemoSmokeTest.kt         # Compose UI 冒烟

android/app/src/main/kotlin/com/bilimuse/app/
└── MainActivity.kt          # 提升 ViewModel + debug demo intent

android/app/build.gradle.kts # testInstrumentationRunner + androidTest 依赖

docs/ANDROID.md              # 新增「本地测试环境」一节
README.md                    # 安卓版一节加两条命令
```

## 手动链路（dev）

`scripts/android-test-env.sh dev` 依次执行：

1. **预检**：定位 `adb`、`emulator`、`avdmanager`（优先 `ANDROID_HOME` / `ANDROID_SDK_ROOT`），
   找不到时打印安装提示并以非零退出。
2. **确保 AVD**：`avdmanager list avd` 里没有 `BiliMuse_API_36` 时，用
   `avdmanager create avd -n BiliMuse_API_36 -k "system-images;android-36;google_apis;x86_64" -d pixel_8`
   创建（自动回答 no 自定义硬件配置）。系统镜像缺失时提示用 `sdkmanager` 安装并退出。
3. **确保模拟器**：`adb -s emulator-5556 get-state` 不是 `device` 时，启动
   `emulator -avd BiliMuse_API_36 -port 5556 -no-boot-anim -gpu angle_indirect`，日志写到
   `android/build/emulator-5556.log`，等待 `sys.boot_completed=1`（默认 300 秒超时），
   再静置 10 秒，避开冷启动后 SystemUI / GMS 抢占 CPU 造成的「无响应」。
4. **构建**：`cd android && ./gradlew :app:assembleDebug`（增量）。
5. **安装**：`adb -s emulator-5556 install -r app/build/outputs/apk/debug/app-debug.apk`。
6. **启动**：`am force-stop` 后 `am start -n com.bilimuse.app/.MainActivity --ez demo true`。
7. **提示**：打印模拟器串口日志路径与 `adb -s emulator-5556 logcat` 查看方式。

选项：

- `--headless`：无窗口 + `-gpu swiftshader_indirect` 启动，适合远程/无人值守；
- `--no-build`：跳过 Gradle 构建，直接安装现有 APK；
- `--no-launch`：只准备并安装，不启动 Activity；
- `--port <n>`：覆盖默认端口（默认 5556）。

每次改完代码重跑同一条命令即可：Gradle 增量构建，`install -r` 覆盖安装，应用被重启并
直达演示。登录态与设置保存在应用私有目录，覆盖安装不会丢。

## 自动化 UI 冒烟（ui-test）

`scripts/android-test-env.sh ui-test` 依次执行：

1. 同上的预检、AVD 与模拟器检查；默认以 headless 方式启动（不传 `-no-audio`，避免
   AudioTrack 初始化失败影响 ExoPlayer）；
2. 等待启动完成后静置 10 秒，并关闭系统错误弹窗与动画（`hide_error_dialogs=1`、
   动画缩放置 0），避免系统弹窗抢焦点；
3. `adb -s emulator-5556 shell pm clear com.bilimuse.app || true`；
4. `ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest`；
5. 结束打印 HTML 报告路径 `android/app/build/reports/androidTests/connected/index.html`；
   失败时同时打印失败用例列表，并以非零退出。

`ANDROID_SERIAL` 确保 Gradle / adb 只操作专用模拟器，不会把测试跑到其它项目的设备上。

### 测试用例

`DemoSmokeTest` 用 `createEmptyComposeRule()` + `ActivityScenario.launch(intent)` 启动
带 `demo=true` 的 MainActivity，并挂 `GrantPermissionRule` 授予通知权限，避免系统弹窗
遮挡界面。测试对演示数据做以下断言：

1. 书库出现 `演示 · 合成器浪潮` 与至少一条曲目；
2. 点第一首 → 迷你播放器出现；点迷你播放器 → 播放页出现曲目标题与「词」按钮；
3. 打开队列面板 → 出现队列标题与曲目总数；点队列第二行 → 当前曲目变化；
4. 点「词」→ 歌词面板出现演示歌词（`demo` 来源）；
5. 打开设置 → 依次点「墨 / 纸 / 米」，断言对应选项选中状态；
6. 返回后应用仍存活、无崩溃。

等待策略：

- Compose 测试规则自动等待组合空闲；
- 播放器与演示音频属于异步状态，用 `waitUntil(timeoutMillis = 120_000)` 等待首播就绪
  （首次会生成约 12 MB 合成 WAV）；
- 不断言具体动画时长或像素位置，避免本机「减弱动效」设置造成差异。

### demo 直达 intent

`MainActivity` 改为 activity 级 ViewModel（`by viewModels()`），并在 `onCreate` 中：

```kotlin
if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEMO, false)) {
    viewModel.enterDemo()
}
setContent { ... BiliMuseRoot(viewModel) ... }
```

常量 `EXTRA_DEMO = "demo"`。`viewModel.enterDemo()` 已经在 UI 上验证可用；启动前调用
意味着组合首帧就是演示书库，不闪登录页。release 构建不读该 extra。

## 错误处理

| 场景 | 行为 |
| --- | --- |
| 找不到 SDK / adb / emulator | 打印 `ANDROID_HOME` 设置示例，退出码 1 |
| 系统镜像缺失 | 打印 `sdkmanager "system-images;android-36;google_apis;x86_64"`，退出码 1 |
| 端口 5556 被占用 | 检测到其它模拟器时直接报错，不杀进程 |
| AVD 启动超时 | 打印模拟器日志尾部与 `emulator -avd ...` 手动命令，退出码 1 |
| Gradle 构建失败 | 保留原始输出，退出码非零 |
| UI 测试失败 | 打印失败用例与报告路径，退出码非零 |
| `pm clear` 时应用未安装 | `|| true` 忽略，由 Gradle 安装 |

## 验证

1. `cd android && ./gradlew :app:testDebugUnitTest` 保持 114 个测试全绿；
2. `dev --headless` 后截图确认首屏直接是演示书库；
3. `ui-test` 全绿并生成 HTML 报告；
4. 再执行一次 `dev` 确认可重复、应用数据保留；
5. `./gradlew :app:assembleRelease` 仍可构建（确认 debug extra 不影响 release）。

## 文档

- `docs/ANDROID.md` 新增「本地测试环境」：前置条件、两条命令、端口/AVD 说明、测试覆盖、
  报告位置与故障排查；
- README 安卓版一节加入两条命令的快捷块；
- 设计文档：本文件。
