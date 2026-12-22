//! BiliMuse 桌面壳。
//!
//! 结构很简单：Tauri 只负责「一个窗口 + 管住 Python 进程」，
//! 真正的登录、收藏夹、BTR 取流仍然跑在打包好的 Python 边车（sidecar）里。
//!
//! 启动流程：
//!   1. 立刻显示本地启动页（`web/index.html`），避免白屏；
//!   2. 拉起 `bilimuse-server --desktop --port 0`，端口交给内核分配；
//!   3. 边车在 uvicorn 真正 accept 之后往 stdout 打 `BILIMUSE_PORT=<port>`；
//!   4. 拿到端口再把窗口导航到 `http://127.0.0.1:<port>/`；
//!   5. 窗口关闭 / 应用退出时 kill 边车；边车那边还有 stdin EOF 兜底，
//!      就算桌面壳崩了也不会留下孤儿进程。

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod login;
mod update;

use std::io::{BufRead, BufReader, Write};
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::sync::{Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

use tauri::{
    window::Color, Manager, RunEvent, Url, WebviewUrl, WebviewWindow, WebviewWindowBuilder,
};

const READY_PREFIX: &str = "BILIMUSE_PORT=";
const STARTUP_TIMEOUT: Duration = Duration::from_secs(40);
const LOG_MAX_BYTES: u64 = 2 * 1024 * 1024;

/// 窗口底色跟默认淡蓝（sky）主题的网页 `--bg`（#e6f1fb）保持一致，避免首帧前闪黑底。
const WINDOW_BG: Color = Color(230, 241, 251, 255);

fn main() {
    let builder_result = tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .setup(|app| {
            // 窗口自己建，这样能先给用户一个启动页，而不是等 Python 起来才见窗口。
            // Windows 上用无边框窗口：标题栏交给页面顶栏兼任（拖动区域 + 右侧窗口按钮）；
            // macOS / Linux 保留系统标题栏，避免丢掉 traffic light 和桌面环境的窗口手势。
            #[allow(unused_mut)]
            let mut builder =
                WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
                    .title("BiliMuse")
                    .inner_size(1180.0, 760.0)
                    .min_inner_size(880.0, 560.0)
                    .background_color(WINDOW_BG)
                    .center();
            #[cfg(windows)]
            {
                builder = builder.decorations(false).shadow(true);
            }
            let window = builder.build()?;

            polish_window(&window);

            let demo = std::env::args().any(|arg| arg == "--demo")
                || std::env::var("BILIMUSE_DEMO").as_deref() == Ok("1");

            thread::spawn(move || start_backend(&window, demo));

            // 独立线程里静默检查 GitHub Release；不阻塞启动，也不影响本地引擎。
            update::start(app.handle().clone());
            Ok(())
        })
        .build(tauri::generate_context!());

    let app = match builder_result {
        Ok(app) => app,
        Err(err) => {
            append_log(&format!("BiliMuse 启动失败：{err}"));
            panic!("BiliMuse 启动失败：{err}");
        }
    };

    app.run(|_handle, event| {
        if let RunEvent::Exit = event {
            shutdown_sidecar();
        }
    });
}

/// 无边框窗口在 Windows 上的收尾：用 DWMWA_COLOR_NONE 关闭系统默认的 1px 描边
/// （避免在浅色/多主题下出现细黑边或白边），并显式要求 Windows 11 的圆角
/// （旧系统会忽略这两个属性）。
#[cfg(windows)]
fn polish_window(window: &WebviewWindow) {
    use std::ffi::c_void;

    #[link(name = "dwmapi")]
    extern "system" {
        fn DwmSetWindowAttribute(
            hwnd: isize,
            attribute: u32,
            value: *const c_void,
            size: u32,
        ) -> i32;
    }

    const DWMWA_WINDOW_CORNER_PREFERENCE: u32 = 33;
    const DWMWA_BORDER_COLOR: u32 = 34;
    const DWMWCP_ROUND: u32 = 2;
    // DWMWA_COLOR_NONE：让 Windows 11 不绘制窗口 1px 外描边，仅保留阴影与圆角
    const DWMWA_COLOR_NONE: u32 = 0xFFFF_FFFE;

    let Ok(hwnd) = window.hwnd() else { return };
    let hwnd = hwnd.0 as isize;
    unsafe {
        let corner = DWMWCP_ROUND;
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_WINDOW_CORNER_PREFERENCE,
            &corner as *const u32 as *const c_void,
            std::mem::size_of::<u32>() as u32,
        );
        let border = DWMWA_COLOR_NONE;
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_BORDER_COLOR,
            &border as *const u32 as *const c_void,
            std::mem::size_of::<u32>() as u32,
        );
    }
}

#[cfg(not(windows))]
fn polish_window(_window: &WebviewWindow) {}

// ---------------------------------------------------------------- 边车进程

#[derive(Default)]
struct SidecarState {
    child: Option<Child>,
    shutting_down: bool,
}

static SHUTTING_DOWN: AtomicBool = AtomicBool::new(false);

pub(crate) fn is_shutting_down() -> bool {
    SHUTTING_DOWN.load(Ordering::Relaxed)
}

fn sidecar_slot() -> &'static Mutex<SidecarState> {
    static SLOT: OnceLock<Mutex<SidecarState>> = OnceLock::new();
    SLOT.get_or_init(|| Mutex::new(SidecarState::default()))
}

pub(crate) fn shutdown_sidecar() {
    SHUTTING_DOWN.store(true, Ordering::Relaxed);
    let mut taken = None;
    if let Ok(mut slot) = sidecar_slot().lock() {
        slot.shutting_down = true;
        taken = slot.child.take();
    }
    if let Some(mut child) = taken {
        append_log(&format!("应用退出，停止本地引擎（pid={}）", child.id()));
        terminate(&mut child);
    }
}

fn generate_desktop_token() -> Result<String, String> {
    let mut bytes = [0u8; 32];
    #[cfg(windows)]
    {
        #[link(name = "bcrypt")]
        extern "system" {
            fn BCryptGenRandom(
                h_algorithm: isize,
                pb_buffer: *mut u8,
                cb_buffer: u32,
                dw_flags: u32,
            ) -> i32;
        }
        const BCRYPT_USE_SYSTEM_PREFERRED_RNG: u32 = 0x0000_0002;
        let status = unsafe {
            BCryptGenRandom(
                0,
                bytes.as_mut_ptr(),
                bytes.len() as u32,
                BCRYPT_USE_SYSTEM_PREFERRED_RNG,
            )
        };
        if status != 0 {
            return Err(format!("生成安全令牌失败：NTSTATUS {status:#x}"));
        }
    }
    #[cfg(not(windows))]
    {
        use std::io::Read;
        let mut f = std::fs::File::open("/dev/urandom")
            .map_err(|err| format!("打开 /dev/urandom 失败：{err}"))?;
        f.read_exact(&mut bytes)
            .map_err(|err| format!("生成安全令牌失败：{err}"))?;
    }
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        out.push_str(&format!("{b:02x}"));
    }
    Ok(out)
}

#[cfg(windows)]
fn attach_job_object(child: &Child) {
    use std::ffi::c_void;
    use std::os::windows::io::AsRawHandle;

    #[repr(C)]
    struct BasicLimitInfo {
        per_process_user_time_limit: i64,
        per_job_user_time_limit: i64,
        limit_flags: u32,
        minimum_working_set_size: usize,
        maximum_working_set_size: usize,
        active_process_limit: u32,
        affinity: usize,
        priority_class: u32,
        scheduling_class: u32,
    }
    #[repr(C)]
    struct IoCounters {
        read_operation_count: u64,
        write_operation_count: u64,
        other_operation_count: u64,
        read_transfer_count: u64,
        write_transfer_count: u64,
        other_transfer_count: u64,
    }
    #[repr(C)]
    struct ExtendedLimitInfo {
        basic_limit_information: BasicLimitInfo,
        io_info: IoCounters,
        process_memory_limit: usize,
        job_memory_limit: usize,
        peak_process_memory_used: usize,
        peak_job_memory_used: usize,
    }

    #[link(name = "kernel32")]
    extern "system" {
        fn CreateJobObjectW(lp_job_attributes: *const c_void, lp_name: *const u16) -> isize;
        fn SetInformationJobObject(
            h_job: isize,
            job_object_information_class: u32,
            lp_job_object_information: *const c_void,
            cb_job_object_information_length: u32,
        ) -> i32;
        fn AssignProcessToJobObject(h_job: isize, h_process: isize) -> i32;
        fn CloseHandle(h_object: isize) -> i32;
    }

    const JOB_OBJECT_EXTENDED_LIMIT_INFORMATION: u32 = 9;
    const JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE: u32 = 0x2000;

    static JOB_HANDLE: OnceLock<isize> = OnceLock::new();
    let job = *JOB_HANDLE.get_or_init(|| unsafe {
        let h = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if h == 0 {
            return 0;
        }
        let mut info: ExtendedLimitInfo = std::mem::zeroed();
        info.basic_limit_information.limit_flags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        let ok = SetInformationJobObject(
            h,
            JOB_OBJECT_EXTENDED_LIMIT_INFORMATION,
            &info as *const ExtendedLimitInfo as *const c_void,
            std::mem::size_of::<ExtendedLimitInfo>() as u32,
        );
        if ok == 0 {
            let _ = CloseHandle(h);
            return 0;
        }
        h
    });
    if job != 0 {
        unsafe {
            let _ = AssignProcessToJobObject(job, child.as_raw_handle() as isize);
        }
    }
}

/// 依次尝试几个可能的位置：打包目录 → 开发目录。
fn sidecar_candidates() -> Vec<PathBuf> {
    let triple = env!("BILIMUSE_TARGET");
    let exe_name = if cfg!(windows) {
        "bilimuse-server.exe"
    } else {
        "bilimuse-server"
    };
    let suffixed = format!(
        "bilimuse-server-{triple}{}",
        if cfg!(windows) { ".exe" } else { "" }
    );

    let mut out = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            out.push(dir.join(exe_name));
            out.push(dir.join(&suffixed));
            // macOS .app：Contents/MacOS 同级再往上一层是 Resources
            out.push(dir.join("..").join("Resources").join(exe_name));
        }
    }
    // cargo tauri dev / 手动 cargo run 时，二进制还在 binaries/ 下面
    #[cfg(debug_assertions)]
    {
        out.push(
            PathBuf::from(env!("CARGO_MANIFEST_DIR"))
                .join("binaries")
                .join(suffixed),
        );
    }
    out
}

fn log_path() -> PathBuf {
    static PATH: OnceLock<PathBuf> = OnceLock::new();
    PATH.get_or_init(|| {
        let base = if cfg!(windows) {
            std::env::var_os("LOCALAPPDATA").map(PathBuf::from)
        } else {
            std::env::var_os("XDG_CACHE_HOME").map(PathBuf::from)
        }
        .or_else(|| std::env::var_os("HOME").map(|home| PathBuf::from(home).join(".cache")))
        .unwrap_or_else(std::env::temp_dir);

        let dir = base.join("bilimuse");
        let _ = std::fs::create_dir_all(&dir);
        let path = dir.join("desktop.log");
        if std::fs::metadata(&path)
            .map(|meta| meta.len() > LOG_MAX_BYTES)
            .unwrap_or(false)
        {
            let _ = std::fs::remove_file(&path);
        }
        path
    })
    .clone()
}

fn log_mutex() -> &'static Mutex<()> {
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(()))
}

fn write_log_line(line: &str) {
    let Ok(_guard) = log_mutex().lock() else {
        return;
    };
    if let Ok(mut file) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(log_path())
    {
        let _ = writeln!(file, "{line}");
    }
}

pub(crate) fn append_log(message: &str) {
    write_log_line(&format!("[desktop] {message}"));
}

fn read_log_tail(max_lines: usize) -> String {
    let Ok(_guard) = log_mutex().lock() else {
        return String::new();
    };
    let Ok(text) = std::fs::read_to_string(log_path()) else {
        return String::new();
    };
    let lines: Vec<&str> = text.lines().rev().take(max_lines).collect();
    lines.into_iter().rev().collect::<Vec<_>>().join("\n")
}

/// 拉起边车并等它报端口；返回 (端口, token)，失败时返回给用户看的说明。
fn spawn_backend(demo: bool) -> Result<(u16, String), String> {
    let path = sidecar_candidates()
        .into_iter()
        .find(|candidate| candidate.is_file())
        .ok_or_else(|| {
            "找不到 Python 引擎（bilimuse-server）。\n\n先运行：bash scripts/build_sidecar.sh"
                .to_string()
        })?;

    let token = generate_desktop_token()?;

    let mut command = Command::new(&path);
    command
        .arg("--desktop")
        .arg("--port")
        .arg("0")
        .env("BILIMUSE_DESKTOP_TOKEN", &token);
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        // 自成进程组：PyInstaller onefile 会再 fork 一层，退出时好整组收掉
        command.process_group(0);
    }
    if demo {
        command.arg("--demo");
    }
    command
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = command
        .spawn()
        .map_err(|err| format!("无法启动引擎：{}\n{err}", path.display()))?;

    #[cfg(windows)]
    attach_job_object(&child);

    let stdout = child
        .stdout
        .take()
        .ok_or_else(|| "引擎没有 stdout".to_string())?;
    let stderr = child
        .stderr
        .take()
        .ok_or_else(|| "引擎没有 stderr".to_string())?;

    // 立即登记子进程，防止启动期间关闭窗口漏掉清理
    {
        let mut slot = sidecar_slot().lock().map_err(|_| "边车状态锁异常".to_string())?;
        if slot.shutting_down {
            drop(slot);
            terminate(&mut child);
            return Err("应用正在退出".to_string());
        }
        slot.child = Some(child);
    }

    // stderr 落到日志文件，出问题时启动页会提示路径
    thread::spawn(move || {
        for line in BufReader::new(stderr).lines().map_while(Result::ok) {
            if cfg!(debug_assertions) {
                eprintln!("[bilimuse] {line}");
            }
            write_log_line(&line);
        }
    });

    let (tx, rx) = mpsc::channel::<u16>();
    thread::spawn(move || {
        let mut sender = Some(tx);
        for line in BufReader::new(stdout).lines().map_while(Result::ok) {
            let trimmed = line.trim();
            if let Some(rest) = trimmed.strip_prefix(READY_PREFIX) {
                if let Ok(port) = rest.trim().parse::<u16>() {
                    if let Some(tx) = sender.take() {
                        let _ = tx.send(port);
                    }
                    continue;
                }
            }
            // 持续排空 stdout，避免关闭管道导致边车触发 BrokenPipeError
        }
    });

    match rx.recv_timeout(STARTUP_TIMEOUT) {
        Ok(port) => Ok((port, token)),
        Err(err) => {
            if let Ok(mut slot) = sidecar_slot().lock() {
                if let Some(mut c) = slot.child.take() {
                    drop(slot);
                    terminate(&mut c);
                }
            }
            // stderr 线程可能还在把最后几行刷进日志，稍等一下再取尾巴
            std::thread::sleep(Duration::from_millis(150));
            let tail = read_log_tail(12);
            let headline = match err {
                // 进程提前退出：通常是依赖缺失或端口无法绑定，日志里有真正原因
                RecvTimeoutError::Disconnected => "本地引擎启动失败（进程已退出）。",
                RecvTimeoutError::Timeout => "本地引擎启动超时。",
            };
            let mut message = format!("{headline}\n\n日志：{}", log_path().display());
            if !tail.is_empty() {
                message.push_str("\n\n");
                message.push_str(&tail);
            }
            Err(message)
        }
    }
}

/// 优雅结束边车，超时再强杀：避免 PyInstaller onefile 每次正常退出都泄漏 _MEI* 临时目录。
fn terminate(child: &mut Child) {
    // 1) 关闭 stdin 触发边车 watch_stdin() 的优雅退出
    drop(child.stdin.take());

    #[cfg(unix)]
    {
        let pid = child.id() as i32;
        if pid > 0 {
            unsafe {
                libc::kill(-pid, libc::SIGTERM);
            }
        }
    }

    let deadline = Instant::now() + Duration::from_millis(2500);
    while Instant::now() < deadline {
        match child.try_wait() {
            Ok(Some(_)) => return,
            Ok(None) => thread::sleep(Duration::from_millis(50)),
            Err(_) => break,
        }
    }

    #[cfg(unix)]
    {
        let pid = child.id() as i32;
        if pid > 0 {
            unsafe {
                libc::kill(-pid, libc::SIGKILL);
            }
        }
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;

        let pid = child.id().to_string();
        let system_root = std::env::var_os("SystemRoot").unwrap_or_else(|| "C:\\Windows".into());
        let taskkill = PathBuf::from(system_root)
            .join("System32")
            .join("taskkill.exe");
        let _ = Command::new(taskkill)
            .args(["/F", "/T", "/PID", &pid])
            .creation_flags(CREATE_NO_WINDOW)
            .output();
    }
    let _ = child.kill();
    let _ = child.wait();
}

// ---------------------------------------------------------------- 启动流程

fn start_backend(window: &WebviewWindow, demo: bool) {
    match spawn_backend(demo) {
        Ok((port, token)) => {
            // 账号密码 / 短信验证码登录：等本地引擎开始 accept 后再接桥
            login::run(window.app_handle().clone(), port, token);
            let url = format!("http://127.0.0.1:{port}/");
            match url.parse::<Url>() {
                Ok(url) => {
                    if let Err(err) = window.navigate(url) {
                        report_error(window, &format!("窗口加载失败：{err}"));
                    }
                }
                Err(err) => report_error(window, &format!("地址无效：{err}")),
            }
        }
        Err(message) => {
            append_log(&message);
            report_error(window, &message);
        }
    }
}

fn report_error(window: &WebviewWindow, message: &str) {
    // serde_json 负责转义换行/引号，避免 eval 里的字符串把脚本搞坏
    let literal = serde_json::to_string(message).unwrap_or_else(|_| "\"启动失败\"".to_string());
    let _ = window.eval(format!(
        "window.__bilimuseError && window.__bilimuseError({literal});"
    ));
    let _ = window.set_title("BiliMuse · 启动失败");
}
