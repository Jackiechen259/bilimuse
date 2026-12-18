#!/usr/bin/env python3
"""从 assets/branding 的 SVG 母版生成桌面版和网页图标。

SVG 是唯一母版；Android 的 VectorDrawable 使用同一套 108×108 坐标，
所以各端的小电视、音符比例完全一致（详见 assets/branding/README.md）。

渲染后端按以下顺序自动选择（无需硬绑定单一库）：
1. cairosvg (`pip install cairosvg`)
2. resvg_py (`pip install resvg-py`)
3. 本地 Tauri CLI (`desktop/node_modules/@tauri-apps/cli` 或 PATH 中的 `tauri`)
4. rsvg-convert / inkscape

生成：
    desktop/src-tauri/icons/*.png, icon.ico, icon.icns
    bilimuse/web/favicon.svg, favicon.ico
"""

from __future__ import annotations

import os
import shutil
import struct
import subprocess
import tempfile
from pathlib import Path
from typing import Callable

ROOT = Path(__file__).resolve().parent.parent
BRAND = ROOT / "assets" / "branding"
DESKTOP = ROOT / "desktop" / "src-tauri" / "icons"
WEB = ROOT / "bilimuse" / "web"

ICON_SVG = BRAND / "bilimuse-icon.svg"
FAVICON_SVG = BRAND / "bilimuse-favicon.svg"

_PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"

# macOS ICNS PNG-embedded icon types paired with pixel edge lengths.
ICNS_SIZES: tuple[tuple[bytes, int], ...] = (
    (b"icp4", 16),
    (b"icp5", 32),
    (b"icp6", 64),
    (b"ic07", 128),
    (b"ic08", 256),
    (b"ic09", 512),
    (b"ic10", 1024),
)


def _verify_png(data: bytes, expected_size: int, source: str) -> bytes:
    """校验生成的 PNG 魔数和 IHDR 尺寸，防止静默坏图写入图标包。"""
    if len(data) < 24 or data[:8] != _PNG_SIGNATURE:
        raise RuntimeError(f"{source} 未返回有效 PNG 数据")
    if data[12:16] != b"IHDR":
        raise RuntimeError(f"{source} 返回的 PNG 缺少 IHDR 头")
    width, height = struct.unpack(">II", data[16:24])
    if (width, height) != (expected_size, expected_size):
        raise RuntimeError(
            f"{source} 输出尺寸不符：期望 {expected_size}x{expected_size}，实际 {width}x{height}"
        )
    return data


def _find_tauri_runner() -> list[str] | None:
    node = shutil.which("node")
    cli_js = ROOT / "desktop" / "node_modules" / "@tauri-apps" / "cli" / "tauri.js"
    if node and cli_js.is_file():
        return [node, str(cli_js)]

    bin_dir = ROOT / "desktop" / "node_modules" / ".bin"
    local_bin = bin_dir / ("tauri.CMD" if os.name == "nt" else "tauri")
    if local_bin.is_file():
        if os.name == "nt":
            return ["cmd", "/c", str(local_bin)]
        return [str(local_bin)]

    system_tauri = shutil.which("tauri")
    if system_tauri:
        if os.name == "nt" and system_tauri.lower().endswith((".cmd", ".bat")):
            return ["cmd", "/c", system_tauri]
        return [system_tauri]
    return None


def _select_renderer() -> Callable[[Path, int], bytes]:
    try:
        import cairosvg  # type: ignore[import-not-found]

        def _render_cairosvg(svg: Path, size: int) -> bytes:
            data = cairosvg.svg2png(url=str(svg), output_width=size, output_height=size)
            return _verify_png(data, size, "cairosvg")

        return _render_cairosvg
    except (ImportError, OSError):
        pass

    try:
        import resvg_py  # type: ignore[import-not-found]

        def _render_resvg_py(svg: Path, size: int) -> bytes:
            data = resvg_py.svg_to_bytes(
                svg_string=svg.read_text(encoding="utf-8"),
                width=size,
                height=size,
            )
            return _verify_png(data, size, "resvg_py")

        return _render_resvg_py
    except (ImportError, OSError):
        pass

    tauri_cmd = _find_tauri_runner()
    if tauri_cmd is not None:

        def _render_tauri(svg: Path, size: int) -> bytes:
            with tempfile.TemporaryDirectory(prefix="bilimuse_icon_") as tmp:
                out_dir = Path(tmp)
                subprocess.run(
                    [*tauri_cmd, "icon", "-o", str(out_dir), "-p", str(size), str(svg)],
                    check=True,
                    capture_output=True,
                    text=True,
                )
                candidates = list(out_dir.rglob(f"{size}x{size}.png"))
                if not candidates:
                    candidates = [p for p in out_dir.rglob("*.png") if p.is_file()]
                if len(candidates) != 1:
                    raise RuntimeError(
                        f"tauri icon 输出文件异常（{size}px）：{[p.name for p in candidates]}"
                    )
                return _verify_png(candidates[0].read_bytes(), size, "tauri icon")

        return _render_tauri

    rsvg_convert = shutil.which("rsvg-convert")
    if rsvg_convert:

        def _render_rsvg(svg: Path, size: int) -> bytes:
            proc = subprocess.run(
                [rsvg_convert, "-w", str(size), "-h", str(size), str(svg)],
                check=True,
                capture_output=True,
            )
            return _verify_png(proc.stdout, size, "rsvg-convert")

        return _render_rsvg

    inkscape = shutil.which("inkscape")
    if inkscape:

        def _render_inkscape(svg: Path, size: int) -> bytes:
            with tempfile.TemporaryDirectory(prefix="bilimuse_icon_") as tmp:
                out_png = Path(tmp) / f"{size}.png"
                subprocess.run(
                    [
                        inkscape,
                        str(svg),
                        "--export-type=png",
                        f"--export-width={size}",
                        f"--export-height={size}",
                        f"--export-filename={out_png}",
                    ],
                    check=True,
                    capture_output=True,
                )
                return _verify_png(out_png.read_bytes(), size, "inkscape")

        return _render_inkscape

    raise SystemExit(
        "缺少 SVG 渲染工具：请安装 cairosvg / resvg-py，或在 desktop/ 下安装 @tauri-apps/cli"
    )


def render(svg: Path, size: int) -> bytes:
    """把 SVG 渲染成指定边长的 8-bit PNG。"""
    return _select_renderer()(svg, size)


def write_ico(path: Path, entries: list[tuple[int, bytes]]) -> None:
    """写 PNG 压缩的 ICO（Vista+ 格式），避免引入 Pillow。"""
    header = struct.pack("<HHH", 0, 1, len(entries))
    offset = 6 + 16 * len(entries)
    directory = bytearray()
    for size, png in entries:
        directory += struct.pack(
            "<BBBBHHII",
            size & 0xFF,
            size & 0xFF,
            0,  # 调色板颜色数
            0,  # 保留
            1,  # 颜色平面
            32,  # 每像素位数
            len(png),
            offset,
        )
        offset += len(png)
    path.write_bytes(header + bytes(directory) + b"".join(png for _, png in entries))


def write_icns(path: Path, entries: list[tuple[bytes, bytes]]) -> None:
    """写 PNG 内嵌格式的 macOS ICNS 文件（免外部 iconutil 依赖）。"""
    chunks = bytearray()
    for icon_type, png in entries:
        if len(icon_type) != 4:
            raise ValueError(f"ICNS icon_type 必须是 4 字节：{icon_type!r}")
        chunks += struct.pack(">4sI", icon_type, 8 + len(png))
        chunks += png
    total_size = 8 + len(chunks)
    path.write_bytes(struct.pack(">4sI", b"icns", total_size) + bytes(chunks))


def main() -> None:
    renderer = _select_renderer()
    for svg in (ICON_SVG, FAVICON_SVG):
        if not svg.exists():
            raise SystemExit(f"缺少 SVG 母版：{svg}")

    DESKTOP.mkdir(parents=True, exist_ok=True)

    # 桌面版：1024 母版 + Tauri 打包需要的各档 PNG
    png_by_size: dict[int, bytes] = {
        1024: renderer(ICON_SVG, 1024),
    }
    (DESKTOP / "icon.png").write_bytes(png_by_size[1024])
    for name, px in {
        "32x32.png": 32,
        "128x128.png": 128,
        "128x128@2x.png": 256,
        "256x256.png": 256,
        "512x512.png": 512,
    }.items():
        data = png_by_size.setdefault(px, renderer(ICON_SVG, px))
        (DESKTOP / name).write_bytes(data)

    # Windows 图标：16/24 用光学加粗的小尺寸版，32 以上用完整版
    ico_entries: list[tuple[int, bytes]] = []
    for px in (16, 24):
        ico_entries.append((px, renderer(FAVICON_SVG, px)))
    for px in (32, 48, 64, 128, 256):
        ico_entries.append((px, png_by_size.setdefault(px, renderer(ICON_SVG, px))))
    write_ico(DESKTOP / "icon.ico", ico_entries)

    # macOS 图标：16/32 用光学加粗的小尺寸版，64 以上用完整版
    icns_entries: list[tuple[bytes, bytes]] = []
    for icon_type, px in ICNS_SIZES:
        src_svg = FAVICON_SVG if px <= 32 else ICON_SVG
        data = png_by_size.get(px) if src_svg is ICON_SVG else None
        if data is None:
            data = renderer(src_svg, px)
        icns_entries.append((icon_type, data))
    write_icns(DESKTOP / "icon.icns", icns_entries)

    # 网页 favicon：小尺寸同样用光学加粗版
    WEB.mkdir(parents=True, exist_ok=True)
    (WEB / "favicon.svg").write_bytes(FAVICON_SVG.read_bytes())
    write_ico(
        WEB / "favicon.ico",
        [(px, renderer(FAVICON_SVG, px)) for px in (16, 32, 48)],
    )

    print(f"桌面图标：{DESKTOP}")
    print(f"网页 favicon：{WEB / 'favicon.ico'}")


if __name__ == "__main__":
    main()
