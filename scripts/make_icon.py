#!/usr/bin/env python3
"""从 assets/branding 的 SVG 母版生成桌面版和网页图标。

SVG 是唯一母版；Android 的 VectorDrawable 使用同一套 108×108 坐标，
所以两端的唱片、音符比例完全一致（详见 assets/branding/README.md）。

依赖 cairosvg：

    pip install cairosvg
    python scripts/make_icon.py

生成：
    desktop/src-tauri/icons/*.png, icon.ico, icon.icns
    bilimuse/web/favicon.svg, favicon.ico
"""

from __future__ import annotations

import struct
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
BRAND = ROOT / "assets" / "branding"
DESKTOP = ROOT / "desktop" / "src-tauri" / "icons"
WEB = ROOT / "bilimuse" / "web"

ICON_SVG = BRAND / "bilimuse-icon.svg"
FAVICON_SVG = BRAND / "bilimuse-favicon.svg"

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


def _require_cairosvg() -> Any:
    try:
        import cairosvg
    except ImportError as exc:  # pragma: no cover - 只在缺少可选依赖时触发
        raise SystemExit("缺少 cairosvg，先运行：pip install cairosvg") from exc
    return cairosvg


def render(svg: Path, size: int) -> bytes:
    """把 SVG 渲染成指定边长的 8-bit PNG。"""
    cairosvg = _require_cairosvg()
    return cairosvg.svg2png(url=str(svg), output_width=size, output_height=size)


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
    _require_cairosvg()
    for svg in (ICON_SVG, FAVICON_SVG):
        if not svg.exists():
            raise SystemExit(f"缺少 SVG 母版：{svg}")

    DESKTOP.mkdir(parents=True, exist_ok=True)

    # 桌面版：1024 母版 + Tauri 打包需要的各档 PNG
    png_by_size: dict[int, bytes] = {
        1024: render(ICON_SVG, 1024),
    }
    (DESKTOP / "icon.png").write_bytes(png_by_size[1024])
    for name, px in {
        "32x32.png": 32,
        "128x128.png": 128,
        "128x128@2x.png": 256,
        "256x256.png": 256,
        "512x512.png": 512,
    }.items():
        data = png_by_size.setdefault(px, render(ICON_SVG, px))
        (DESKTOP / name).write_bytes(data)

    # Windows 图标：16/24 用去掉唱片的简化版，32 以上用完整版
    ico_entries: list[tuple[int, bytes]] = []
    for px in (16, 24):
        ico_entries.append((px, render(FAVICON_SVG, px)))
    for px in (32, 48, 64, 128, 256):
        ico_entries.append((px, png_by_size.setdefault(px, render(ICON_SVG, px))))
    write_ico(DESKTOP / "icon.ico", ico_entries)

    # macOS 图标：16/32 用简化版，64 以上用完整版
    icns_entries: list[tuple[bytes, bytes]] = []
    for icon_type, px in ICNS_SIZES:
        src_svg = FAVICON_SVG if px <= 32 else ICON_SVG
        data = png_by_size.get(px) if src_svg is ICON_SVG else None
        if data is None:
            data = render(src_svg, px)
        icns_entries.append((icon_type, data))
    write_icns(DESKTOP / "icon.icns", icns_entries)

    # 网页 favicon：小尺寸同样用简化版
    WEB.mkdir(parents=True, exist_ok=True)
    (WEB / "favicon.svg").write_bytes(FAVICON_SVG.read_bytes())
    write_ico(
        WEB / "favicon.ico",
        [(px, render(FAVICON_SVG, px)) for px in (16, 32, 48)],
    )

    print(f"桌面图标：{DESKTOP}")
    print(f"网页 favicon：{WEB / 'favicon.ico'}")


if __name__ == "__main__":
    main()
