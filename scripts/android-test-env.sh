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
  local dir ext
  for dir in "$@"; do
    for ext in "" ".exe" ".bat" ".cmd"; do
      if [[ -f "$dir/$name$ext" ]]; then echo "$dir/$name$ext"; return 0; fi
    done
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
# host GPU 在本机窗口创建后会立即退出；ANGLE（D3D11）稳定且比纯软件渲染流畅。
GPU="${BILIMUSE_GPU:-angle_indirect}"
recompute_paths() {
  SERIAL="emulator-$PORT"
  EMULATOR_LOG="$ANDROID_DIR/build/emulator-$PORT.log"
  MODE_FILE="$ANDROID_DIR/build/emulator-$PORT.mode"
}
recompute_paths

avd_exists() { "$EMULATOR" -list-avds 2>/dev/null | tr -d '\r' | grep -qx "$AVD_NAME"; }

ensure_avd() {
  if ! avd_exists; then
    if [[ ! -d "$SDK/system-images/android-36/google_apis/x86_64" ]]; then
      die "缺少系统镜像 $SYS_IMAGE${SDKMANAGER:+；请运行：$SDKMANAGER \"$SYS_IMAGE\"}"
    fi
    echo "首次运行：创建专用 AVD $AVD_NAME"
    echo no | "$AVDMANAGER" create avd -n "$AVD_NAME" -k "$SYS_IMAGE" -d "$DEVICE_PROFILE" --force
  fi
  tune_avd
}

# avdmanager 在部分 SDK 包里读不到 devices.xml，创建出的 AVD 会禁用 GPU。
# 这里统一补齐对 Compose / ExoPlayer 更友好的配置。
tune_avd() {
  local cfg="$HOME/.android/avd/$AVD_NAME.avd/config.ini"
  [[ -f "$cfg" ]] || return 0
  local pair key val
  for pair in "hw.gpu.enabled=yes" "hw.gpu.mode=$GPU" "hw.ramSize=4096" "hw.keyboard=yes" "vm.heapSize=512"; do
    key="${pair%%=*}"
    val="${pair#*=}"
    if grep -q "^$key=" "$cfg"; then
      sed -i "s|^$key=.*|$key=$val|" "$cfg"
    else
      printf '%s=%s\n' "$key" "$val" >> "$cfg"
    fi
  done
}

device_state() { "$ADB" -s "$SERIAL" get-state 2>/dev/null | tr -d '\r' || true; }

running_avd() { "$ADB" -s "$SERIAL" emu avd name 2>/dev/null | tr -d '\r' | head -1; }

wait_for_boot() {
  local deadline=$((SECONDS + 300))
  while (( SECONDS < deadline )); do
    if ! kill -0 "$EMU_PID" 2>/dev/null; then
      echo "模拟器进程已提前退出。最近日志（$EMULATOR_LOG）：" >&2
      tail -n 40 "$EMULATOR_LOG" >&2 2>/dev/null || true
      return 1
    fi
    if [[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then
      return 0
    fi
    sleep 2
  done
  echo "模拟器 300 秒内未完成启动。最近日志（$EMULATOR_LOG）：" >&2
  tail -n 40 "$EMULATOR_LOG" >&2 2>/dev/null || true
  return 1
}

start_emulator() {
  local mode="$1"
  mkdir -p "$ANDROID_DIR/build"
  local args=(-avd "$AVD_NAME" -port "$PORT" -no-boot-anim -no-snapshot-save -gpu "$GPU")
  if [[ "$mode" == "headless" ]]; then
    args+=(-no-window)
  fi
  echo "启动模拟器 $AVD_NAME（$mode，端口 $PORT，GPU $GPU）"
  nohup "$EMULATOR" "${args[@]}" >"$EMULATOR_LOG" 2>&1 &
  EMU_PID=$!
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

settle_after_boot() {
  # 冷启动后 SystemUI / GMS 还在抢 CPU，直接装包启动容易弹出「System UI 无响应」。
  sleep 10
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
  # 省去首次启动的通知权限弹窗；旧系统没有该权限，失败忽略。
  "$ADB" -s "$SERIAL" shell pm grant "$APP_ID" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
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
  settle_after_boot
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
  settle_after_boot
  # 冷启动后 SystemUI 偶发 ANR 弹窗会抢焦点，测试期间直接隐藏系统错误弹窗。
  "$ADB" -s "$SERIAL" shell settings put global hide_error_dialogs 1 >/dev/null 2>&1 || true
  "$ADB" -s "$SERIAL" shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true
  "$ADB" -s "$SERIAL" shell settings put global transition_animation_scale 0 >/dev/null 2>&1 || true
  "$ADB" -s "$SERIAL" shell settings put global animator_duration_scale 0 >/dev/null 2>&1 || true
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
