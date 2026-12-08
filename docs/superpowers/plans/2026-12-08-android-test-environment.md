# 安卓本地测试环境 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 用两条命令提供安卓本地测试环境：`dev` 一键启动专用模拟器、构建安装并直达演示模式；`ui-test` 在模拟器上跑 Compose UI 冒烟测试。

**Architecture:** 新建专用 AVD `BiliMuse_API_36`（固定端口 5556），由 `scripts/android-test-env.sh` 统一管理模拟器生命周期、构建、安装与启动；PowerShell 包装器负责 Windows 入口。App 侧只加一个 debug 生效的 `demo` intent extra；`androidTest` 用 ActivityScenario + Compose UI Test 覆盖主链路。

**Tech Stack:** Bash / PowerShell、Android SDK（emulator / avdmanager / adb）、Gradle 8.11、AGP 8.7.3、Kotlin 2.0.21、Jetpack Compose、androidx.test、Compose UI Test JUnit4。

## Global Constraints

- 不提交（commit）任何改动，除非用户在当次对话中明确要求。
- 不修改 release 行为：`demo` extra 仅在 `BuildConfig.DEBUG` 下生效。
- 不杀其它项目 / 其它端口上的模拟器进程；端口冲突时只报错退出。
- 所有 adb 调用必须带 `-s emulator-5556`（或 `ANDROID_SERIAL`），禁止裸 `adb`。
- 现有 114 个 JVM 单测必须保持通过：`cd android && ./gradlew :app:testDebugUnitTest`。
- 默认端口 5556、AVD 名 `BiliMuse_API_36`、系统镜像 `system-images;android-36;google_apis;x86_64`、设备档 `pixel_8`。
- 应用包名 `com.bilimuse.app`，主 Activity `com.bilimuse.app.MainActivity`。
- 命令输出用中文，与仓库现有脚本一致。

---

### Task 1: 专用 AVD 与脚本骨架（doctor / dev / ui-test / stop）

**Files:**
- Create: `scripts/android-test-env.sh`
- Create: `scripts/android-test-env.ps1`

**Interfaces:**
- Consumes: 无。
- Produces: 可执行脚本 `scripts/android-test-env.sh`，子命令 `doctor`、`dev`、`ui-test`、`stop`；环境变量 `ANDROID_HOME`、`BILIMUSE_AVD`、`BILIMUSE_EMULATOR_PORT`。

- [ ] **Step 1: 写主脚本**

创建 `scripts/android-test-env.sh`，完整内容：

```bash
#!/usr/bin/env bash
# BiliMuse 安卓本地测试环境。
# 用法：
#   bash scripts/android-test-env.sh doctor
#   bash scripts/android-test-env.sh dev [--headless] [--no-build] [--no-launch] [--port N]
#   bash scripts/android-test-env.sh ui-test [--port N]
#   bash scripts/android-test-env.sh stop [--port N]
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$REPO_ROOT/android"
AVD_NAME="${BILIMUSE_AVD:-BiliMuse_API_36}"
SYS_IMAGE="system-images;android-36;google_apis;x86_64"
DEVICE_PROFILE="pixel_8"
APP_ID="com.bilimuse.app"
APK="$ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"

usage() {
  cat <<'EOF'
用法：
  bash scripts/android-test-env.sh doctor
  bash scripts/android-test-env.sh dev [--headless] [--no-build] [--no-launch] [--port N]
  bash scripts/android-test-env.sh ui-test [--port N]
  bash scripts/android-test-env.sh stop [--port N]
EOF
}

die() { echo "错误：$*" >&2; exit 1; }

sdk_root() {
  if [[ -n "${ANDROID_HOME:-}" ]]; then echo "$ANDROID_HOME"; return 0; fi
  if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then echo "$ANDROID_SDK_ROOT"; return 0; fi
  if [[ -d "$HOME/AppData/Local/Android/Sdk" ]]; then echo "$HOME/AppData/Local/Android/Sdk"; return 0; fi
  if [[ -d "$HOME/Android/Sdk" ]]; then echo "$HOME/Android/Sdk"; return 0; fi
  return 1
}

find_tool() {
  local name="$1"; shift
  if command -v "$name" >/dev/null 2>&1; then command -v "$name"; return 0; fi
  local dir
  for dir in "$@"; do
    [[ -x "$dir/$name" ]] && { echo "$dir/$name"; return 0; }
    [[ -x "$dir/$name.exe" ]] && { echo "$dir/$name.exe"; return 0; }
  done
  return 1
}

SDK="$(sdk_root)" || die "找不到 Android SDK，请设置 ANDROID_HOME（例如 C:\\Users\\you\\AppData\\Local\\Android\\Sdk）"
ADB="$(find_tool adb "$SDK/platform-tools")" || die "找不到 adb，请安装 Android SDK Platform-Tools"
EMULATOR="$(find_tool emulator "$SDK/emulator")" || die "找不到 emulator，请用 sdkmanager 安装 emulator"
AVDMANAGER="$(find_tool avdmanager "$SDK/cmdline-tools/latest/bin" "$SDK/cmdline-tools/bin")" \
  || die "找不到 avdmanager，请安装 Android SDK Command-line Tools"
SDKMANAGER="$(find_tool sdkmanager "$SDK/cmdline-tools/latest/bin" "$SDK/cmdline-tools/bin")" || true

PORT="${BILIMUSE_EMULATOR_PORT:-5556}"
recompute_paths() {
  SERIAL="emulator-$PORT"
  EMULATOR_LOG="$ANDROID_DIR/build/emulator-$PORT.log"
  MODE_FILE="$ANDROID_DIR/build/emulator-$PORT.mode"
}
recompute_paths

avd_exists() { "$EMULATOR" -list-avds 2>/dev/null | tr -d '\r' | grep -qx "$AVD_NAME"; }

ensure_avd() {
  if avd_exists; then return 0; fi
  if [[ ! -d "$SDK/system-images/android-36/google_apis/x86_64" ]]; then
    die "缺少系统镜像 $SYS_IMAGE${SDKMANAGER:+；请运行：$SDKMANAGER \"$SYS_IMAGE\"}"
  fi
  echo "首次运行：创建专用 AVD $AVD_NAME"
  echo no | "$AVDMANAGER" create avd -n "$AVD_NAME" -k "$SYS_IMAGE" -d "$DEVICE_PROFILE" --force
}

device_state() { "$ADB" -s "$SERIAL" get-state 2>/dev/null | tr -d '\r' || true; }

running_avd() { "$ADB" -s "$SERIAL" emu avd name 2>/dev/null | tr -d '\r' | head -1; }

wait_for_boot() {
  local deadline=$((SECONDS + 240))
  while (( SECONDS < deadline )); do
    if [[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then
      return 0
    fi
    sleep 2
  done
  echo "模拟器 240 秒内未完成启动。最近日志（$EMULATOR_LOG）：" >&2
  tail -n 40 "$EMULATOR_LOG" >&2 2>/dev/null || true
  return 1
}

start_emulator() {
  local mode="$1"
  mkdir -p "$ANDROID_DIR/build"
  local args=(-avd "$AVD_NAME" -port "$PORT" -no-boot-anim -no-snapshot-save)
  if [[ "$mode" == "headless" ]]; then
    args+=(-no-window -gpu swiftshader_indirect)
  fi
  echo "启动模拟器 $AVD_NAME（$mode，端口 $PORT）"
  nohup "$EMULATOR" "${args[@]}" >"$EMULATOR_LOG" 2>&1 &
  echo "$mode" > "$MODE_FILE"
  wait_for_boot || exit 1
}

ensure_emulator() {
  local mode="$1"
  ensure_avd
  if [[ "$(device_state)" == "device" ]]; then
    local name
    name="$(running_avd)"
    if [[ "$name" != "$AVD_NAME" ]]; then
      die "端口 $PORT 被另一个模拟器（$name）占用；请换 --port 或先关闭它（本脚本不会杀别的进程）"
    fi
    local current_mode=""
    if [[ -f "$MODE_FILE" ]]; then current_mode="$(cat "$MODE_FILE")"; fi
    if [[ -n "$current_mode" && "$current_mode" != "$mode" ]]; then
      echo "模拟器当前以 $current_mode 模式运行，重启为 $mode"
      "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || true
      local deadline=$((SECONDS + 30))
      while [[ -n "$(device_state)" ]] && (( SECONDS < deadline )); do sleep 1; done
      start_emulator "$mode"
    fi
    return 0
  fi
  start_emulator "$mode"
}

cmd_doctor() {
  echo "SDK:        $SDK"
  echo "adb:        $ADB"
  echo "emulator:   $EMULATOR"
  echo "avdmanager: $AVDMANAGER"
  if avd_exists; then
    echo "AVD:        $AVD_NAME（已存在）"
  else
    echo "AVD:        $AVD_NAME（首次 dev 时创建）"
  fi
  echo "端口:       $PORT"
  echo "设备状态:   $(device_state)"
  "$EMULATOR" -accel-check 2>&1 | tail -n 2 || true
}

build_debug() {
  echo "构建 debug APK"
  (cd "$ANDROID_DIR" && ./gradlew :app:assembleDebug --console=plain)
}

install_apk() {
  [[ -f "$APK" ]] || die "找不到 $APK，请先构建"
  echo "安装 APK"
  "$ADB" -s "$SERIAL" install -r "$APK" >/dev/null
}

launch_app() {
  echo "启动 BiliMuse（演示模式）"
  "$ADB" -s "$SERIAL" shell am force-stop "$APP_ID"
  "$ADB" -s "$SERIAL" shell am start -n "$APP_ID/.MainActivity" --ez demo true >/dev/null
}

cmd_dev() {
  local headless=0 build=1 launch=1
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --headless) headless=1 ;;
      --no-build) build=0 ;;
      --no-launch) launch=0 ;;
      --port) PORT="$2"; recompute_paths; shift ;;
      *) die "未知参数：$1" ;;
    esac
    shift
  done
  local mode="windowed"
  if [[ $headless -eq 1 ]]; then mode="headless"; fi
  ensure_emulator "$mode"
  if [[ $build -eq 1 ]]; then build_debug; fi
  install_apk
  if [[ $launch -eq 1 ]]; then launch_app; fi
  echo
  echo "模拟器日志：$EMULATOR_LOG"
  echo "查看日志：  \"$ADB\" -s $SERIAL logcat"
}

cmd_ui_test() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --port) PORT="$2"; recompute_paths; shift ;;
      --headless) ;;
      *) die "未知参数：$1" ;;
    esac
    shift
  done
  ensure_emulator headless
  "$ADB" -s "$SERIAL" shell pm clear "$APP_ID" >/dev/null 2>&1 || true
  echo "运行 Compose UI 冒烟测试"
  (cd "$ANDROID_DIR" && ANDROID_SERIAL="$SERIAL" ./gradlew :app:connectedDebugAndroidTest --console=plain)
  echo
  echo "报告：$ANDROID_DIR/app/build/reports/androidTests/connected/index.html"
}

cmd_stop() {
  if [[ "$(device_state)" == "device" ]]; then
    "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || true
    echo "已停止 $SERIAL"
  else
    echo "$SERIAL 未在运行"
  fi
  rm -f "$MODE_FILE"
}

COMMAND="${1:-}"
if [[ $# -gt 0 ]]; then shift; fi
case "$COMMAND" in
  doctor) cmd_doctor ;;
  dev) cmd_dev "$@" ;;
  ui-test) cmd_ui_test "$@" ;;
  stop) cmd_stop ;;
  ""|-h|--help|help) usage ;;
  *) echo "未知命令：$COMMAND" >&2; usage; exit 2 ;;
esac
```

- [ ] **Step 2: 写 PowerShell 包装器**

创建 `scripts/android-test-env.ps1`，完整内容：

```powershell
# BiliMuse 安卓本地测试环境（Windows 入口）。
# 用法：.\scripts\android-test-env.ps1 dev
# 参数原样转发给 scripts/android-test-env.sh。
$ErrorActionPreference = "Stop"

$bash = $null
$command = Get-Command bash -ErrorAction SilentlyContinue
if ($command) {
    $bash = $command.Source
} else {
    foreach ($candidate in @(
        "$env:ProgramFiles\Git\bin\bash.exe",
        "$env:LOCALAPPDATA\Programs\Git\bin\bash.exe",
        "C:\Program Files\Git\bin\bash.exe"
    )) {
        if (Test-Path $candidate) { $bash = $candidate; break }
    }
}
if (-not $bash) {
    Write-Error "找不到 bash，请安装 Git for Windows"
    exit 1
}

& $bash (Join-Path $PSScriptRoot "android-test-env.sh") @args
exit $LASTEXITCODE
```

- [ ] **Step 3: 语法检查**

Run:

```bash
bash -n scripts/android-test-env.sh
```

Expected: 无输出、退出码 0。

- [ ] **Step 4: 运行 doctor**

Run:

```bash
bash scripts/android-test-env.sh doctor
```

Expected: 打印 SDK、adb、emulator、avdmanager 路径；AVD 显示「首次 dev 时创建」或「已存在」；端口 5556；`WHPX ... is installed and usable`。

- [ ] **Step 5: 首次启动专用模拟器并安装**

Run:

```bash
bash scripts/android-test-env.sh dev --headless
```

Expected:

- 首次运行打印「创建专用 AVD BiliMuse_API_36」；
- 模拟器在 240 秒内启动；
- `:app:assembleDebug` 成功，安装成功；
- 最后打印模拟器日志路径和 logcat 命令。

若失败，按输出提示处理；不要杀掉端口 5554 上其它项目的模拟器。

- [ ] **Step 6: 确认安装与设备隔离**

Run:

```bash
adb -s emulator-5556 shell pm path com.bilimuse.app
adb -s emulator-5556 shell getprop sys.boot_completed
adb -s emulator-5556 emu avd name
```

Expected:

- 输出一行 `package:/data/app/.../com.bilimuse.app-.../base.apk`；
- `1`；
- `BiliMuse_API_36`。

此任务不提交。

---

### Task 2: debug 构建的演示模式直达入口

**Files:**
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/MainActivity.kt`

**Interfaces:**
- Consumes: `MainViewModel.enterDemo()`（已有）；Task 1 的 `--ez demo true` 启动参数。
- Produces: `MainActivity.EXTRA_DEMO = "demo"`；activity 级 `MainViewModel`；`BiliMuseRoot(viewModel)` 复用同一实例。

- [ ] **Step 1: 修改 MainActivity**

把 `MainActivity.kt` 改成以下完整内容（保留原有通知权限与主题逻辑）：

```kotlin
package com.bilimuse.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bilimuse.app.ui.AppTheme
import com.bilimuse.app.ui.BiliMuseRoot
import com.bilimuse.app.ui.BiliMuseTheme
import com.bilimuse.app.ui.MotionProvider

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 拒绝也不影响播放，只是通知栏不显示 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        requestNotificationPermission()
        // 仅调试包：adb / UI 测试可以用 `--ez demo true` 直接进入演示模式。
        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEMO, false)) {
            viewModel.enterDemo()
        }
        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val theme = AppTheme.fromKey(settings.theme)
            LaunchedEffect(theme) {
                val style = if (theme.isLight) {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                } else {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            // 用户设置与系统「移除动画」在这里合成；主题配色过渡和页面动效共用同一个 LocalMotion。
            MotionProvider(userEnabled = settings.motionEnabled) {
                BiliMuseTheme(theme) {
                    BiliMuseRoot(viewModel)
                }
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        /** debug 构建专用：启动时直接进入演示模式。 */
        const val EXTRA_DEMO = "demo"
    }
}
```

（`BuildConfig` 与 `MainActivity` 同包，无需 import。）

- [ ] **Step 2: 编译**

Run:

```bash
cd android && ./gradlew :app:assembleDebug --console=plain
```

Expected: `BUILD SUCCESSFUL`。

- [ ] **Step 3: 在专用模拟器上验证直达演示**

Run:

```bash
bash scripts/android-test-env.sh dev
```

Expected: 模拟器可见窗口启动/复用，安装后直接显示演示书库「演示 · 合成器浪潮」与三首 Demo 曲目，不出现登录页。

截图确认：

```bash
adb -s emulator-5556 exec-out screencap -p > android/build/demo-direct.png
```

打开 `android/build/demo-direct.png`，应看到演示书库。

- [ ] **Step 4: 确认 release 仍可构建**

Run:

```bash
cd android && ./gradlew :app:assembleRelease --console=plain
```

Expected: `BUILD SUCCESSFUL`（R8 + resource shrinking 通过）。

此任务不提交。

---

### Task 3: Compose UI 冒烟测试与 `ui-test` 子命令

**Files:**
- Modify: `android/app/build.gradle.kts`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/Components.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/NowPlayingScreen.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/PlayQueueSheet.kt`
- Modify: `android/app/src/main/kotlin/com/bilimuse/app/ui/SettingsSheet.kt`
- Create: `android/app/src/androidTest/kotlin/com/bilimuse/app/DemoSmokeTest.kt`

**Interfaces:**
- Consumes: `MainActivity.EXTRA_DEMO`（Task 2）；脚本 `ui-test`（Task 1）。
- Produces: 测试标签 `mini-player`、`now-playing`、`queue-sheet`、`settings-sheet`、`theme-ink`、`theme-paper`、`theme-cream`；测试类 `com.bilimuse.app.DemoSmokeTest`。

- [ ] **Step 1: 先写测试（会编译失败）**

创建 `android/app/src/androidTest/kotlin/com/bilimuse/app/DemoSmokeTest.kt`：

```kotlin
package com.bilimuse.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DemoSmokeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val notifications: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun launchDemo() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_DEMO, true)
        }
        scenario = ActivityScenario.launch(intent)
        waitForText("演示 · 合成器浪潮")
        waitForText("夜航星 (Demo)")
    }

    @After
    fun close() {
        scenario.close()
    }

    @Test
    fun demoPlaybackQueueLyricsAndThemes() {
        compose.onNode(hasText("夜航星 (Demo)") and hasClickAction()).performClick()
        compose.waitUntil(120_000) { exists(hasTestTag("mini-player")) }

        compose.onNodeWithTag("mini-player").performClick()
        waitForText("正在播放")

        compose.onNodeWithContentDescription("播放队列", substring = true).performClick()
        waitForText("播放队列")
        compose.onNode(
            hasText("城市霓虹 (Demo)") and
                hasAnyAncestor(hasTestTag("queue-sheet")) and
                hasClickAction(),
        ).performClick()
        waitForText("02 / 03")
        compose.onNodeWithContentDescription("关闭播放队列").performClick()

        compose.onNodeWithContentDescription("歌词").performClick()
        waitForText("这是 45 秒的合成器演示音轨")

        Espresso.pressBack()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitUntil(10_000) { exists(hasText("演示 · 合成器浪潮")) }

        compose.onNodeWithContentDescription("设置").performClick()
        waitForText("界面风格")
        compose.onNodeWithText("界面风格").performScrollTo()
        for (tag in listOf("theme-paper", "theme-cream", "theme-ink")) {
            compose.onNodeWithTag(tag).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag(tag).assertIsSelected()
        }

        Espresso.pressBack()
        compose.waitUntil(10_000) { !exists(hasText("界面风格")) }
    }

    private fun exists(matcher: SemanticsMatcher): Boolean =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String, timeout: Long = 120_000) {
        compose.waitUntil(timeout) { exists(hasText(text)) }
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run:

```bash
bash scripts/android-test-env.sh ui-test
```

Expected: 编译失败，提示找不到 `androidx.test.*` / Compose 测试依赖，或 `androidTest` 源集未配置。这正是下一步要补的。

- [ ] **Step 3: 配置 Gradle 测试依赖与源集**

修改 `android/app/build.gradle.kts`：

1. 在 `defaultConfig` 的 `buildConfigField(...)` 之后加入：

```kotlin
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
```

2. 在 `sourceSets` 块中加入 androidTest 的 Kotlin 目录：

```kotlin
    sourceSets {
        getByName("main").java.srcDirs("src/main/kotlin")
        getByName("test").java.srcDirs("src/test/kotlin")
        getByName("androidTest").java.srcDirs("src/androidTest/kotlin")
    }
```

3. 在 `testOptions` 块中加入：

```kotlin
    testOptions {
        unitTests.isReturnDefaultValues = true
        animationsDisabled = true
    }
```

4. 在 `dependencies` 末尾加入：

```kotlin
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
```

- [ ] **Step 4: 给关键界面加测试标签**

4a. `Components.kt` 的 `MiniPlayer` 根 `Column` 加 `.testTag("mini-player")`：

```kotlin
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("mini-player")
            .background(BiliPanel)
            .navigationBarsPadding(),
    ) {
```

并在 import 区加入：

```kotlin
import androidx.compose.ui.platform.testTag
```

4b. `NowPlayingScreen.kt` 的根 `Box` 加 `.testTag("now-playing")`：

```kotlin
    Box(
        Modifier
            .fillMaxSize()
            .testTag("now-playing")
            .graphicsLayer { translationY = pullOffsetY.value.coerceAtLeast(0f) }
```

并在 import 区加入：

```kotlin
import androidx.compose.ui.platform.testTag
```

4c. `PlayQueueSheet.kt` 的 `ModalBottomSheet` 内容 `Column` 加 `.testTag("queue-sheet")`：

```kotlin
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .testTag("queue-sheet")
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
        ) {
```

并在 import 区加入：

```kotlin
import androidx.compose.ui.platform.testTag
```

4d. `SettingsSheet.kt` 的 `ModalBottomSheet` 内容 `Column` 加 `.testTag("settings-sheet")`：

```kotlin
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("settings-sheet")
                .verticalScroll(rememberScrollState())
```

并在 import 区加入：

```kotlin
import androidx.compose.ui.platform.testTag
```

4e. `SettingsSheet.kt` 的主题 `FilterChip` 的 `modifier` 改为：

```kotlin
                        modifier = Modifier
                            .pressScale(chipInteraction, pressedScale = 0.96f)
                            .testTag("theme-${option.key}"),
```

- [ ] **Step 5: 运行 UI 冒烟**

Run:

```bash
bash scripts/android-test-env.sh ui-test
```

Expected:

- `:app:compileDebugAndroidTestKotlin` 成功；
- `DemoSmokeTest` 通过（`OK (1 test)` 或 Gradle `BUILD SUCCESSFUL`）；
- 打印报告路径 `android/app/build/reports/androidTests/connected/index.html`。

若失败，按报告中的节点树调整定位；演示音频首次生成较慢，保持 120 秒超时。

- [ ] **Step 6: 回归 JVM 单测**

Run:

```bash
cd android && ./gradlew :app:testDebugUnitTest --console=plain
```

Expected: `BUILD SUCCESSFUL`，现有 114 个测试全部通过。

此任务不提交。

---

### Task 4: 更新文档并做最终验证

**Files:**
- Modify: `docs/ANDROID.md`
- Modify: `README.md`

**Interfaces:**
- Consumes: Task 1–3 的脚本和测试。
- Produces: 文档中的「本地测试环境」说明。

- [ ] **Step 1: 在 docs/ANDROID.md 增加一节**

在「## 构建与安装」结束、`## Android Auto（车机）` 之前插入：

````markdown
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
`android/build/emulator-5556.log`。

`ui-test` 先 `pm clear` 应用数据，再以 `ANDROID_SERIAL=emulator-5556` 运行
`:app:connectedDebugAndroidTest`，只操作专用模拟器。冒烟覆盖：演示书库 → 播放第一首 →
播放页 → 播放队列 → 点第二首切歌 → 歌词页 → 设置里切换三套主题。报告在
`android/app/build/reports/androidTests/connected/index.html`。

`dev` 的演示直达依赖 debug 构建的 `demo` intent extra，release 构建会忽略该参数。
````

- [ ] **Step 2: 在 README 安卓版一节加命令**

在 README「产物在 `android/app/build/outputs/apk/debug/app-debug.apk`…」段落后加入：

````markdown
本机测试可以一条命令起专用模拟器并直达演示模式（不占用默认的 `emulator-5554`）：

```bash
bash scripts/android-test-env.sh dev
```

自动化 UI 冒烟：`bash scripts/android-test-env.sh ui-test`。说明见
[docs/ANDROID.md](docs/ANDROID.md#本地测试环境模拟器)。
````

- [ ] **Step 3: 最终验证**

Run:

```bash
bash scripts/android-test-env.sh doctor
bash scripts/android-test-env.sh dev --headless --no-launch
bash scripts/android-test-env.sh ui-test
cd android && ./gradlew :app:testDebugUnitTest --console=plain
```

Expected:

- `doctor`：工具路径齐全、WHPX 可用；
- `dev --headless --no-launch`：模拟器启动、APK 构建并安装成功；
- `ui-test`：冒烟测试通过；
- JVM 单测：全部通过。

- [ ] **Step 4: 查看改动**

Run:

```bash
cd D:/Projects/bilimuse && git status --short && git diff --stat
```

Expected: 只出现本计划涉及的文件。不要提交。

---

## Self-Review

**Spec coverage:**

- 专用 AVD + 固定端口 → Task 1。
- `dev` 一键手动链路 → Task 1 + Task 2。
- `ui-test` 自动化冒烟 → Task 1 + Task 3。
- debug demo extra（release 不受影响）→ Task 2。
- UI 测试覆盖书库 / 播放 / 播放页 / 队列 / 切歌 / 歌词 / 三套主题 → Task 3。
- 错误处理（SDK / 镜像 / 端口 / 超时 / 测试失败）→ Task 1 脚本。
- 文档 → Task 4。
- 验证（JVM 单测、dev、ui-test、release 构建）→ Task 2 Step 4、Task 3 Step 6、Task 4 Step 3。

**Placeholder scan:** 无 TBD / TODO；所有代码块为完整内容。

**Type consistency:** `MainActivity.EXTRA_DEMO` 在 Task 2 定义、Task 3 测试引用；测试标签在 Task 3 Step 4 定义、测试在 Step 1 引用；脚本子命令在 Task 1 定义、文档在 Task 4 引用。一致。
