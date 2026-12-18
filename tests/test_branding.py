"""跨端品牌 Logo 一致性回归测试。

验证 Web、桌面壳与 Android 端共用同一套「#FB7299 粉底 + #FFFFFF 白色小电视音符」
108×108 几何图形与衍生图标产物，防止各端再度漂移或退回旧版渐变黑胶图标。
"""

from __future__ import annotations

import re
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BRAND = ROOT / "assets" / "branding"
DESKTOP_ICONS = ROOT / "desktop" / "src-tauri" / "icons"
DESKTOP_SPLASH = ROOT / "desktop" / "web" / "index.html"
WEB_DIR = ROOT / "bilimuse" / "web"
ANDROID_DRAWABLES = ROOT / "android" / "app" / "src" / "main" / "res" / "drawable"
ANDROID_COLORS = ROOT / "android" / "app" / "src" / "main" / "res" / "values" / "colors.xml"
ANDROID_THEMES = ROOT / "android" / "app" / "src" / "main" / "res" / "values" / "themes.xml"
ANDROID_COMPONENTS = (
    ROOT / "android" / "app" / "src" / "main" / "kotlin" / "com" / "bilimuse" / "app" / "ui" / "Components.kt"
)

TV_BEZEL_PATH = "M32,35 H76 A13,13 0 0 1 89,48 V72 A13,13 0 0 1 76,85 H32 A13,13 0 0 1 19,72 V48 A13,13 0 0 1 32,35 Z"
ANTENNA_LEFT = "M35.5,20.5 L46,33.5"
ANTENNA_RIGHT = "M72.5,20.5 L62,33.5"
NOTE_BEAM = "M45.8,50.4 Q45.8,48.4 47.8,48.1 L67.1,45.1 Q69.1,44.8 69.1,46.8 V50.6 L45.8,54.2 Z"

LEGACY_PATTERNS = ("#A55EEA", "#00AEEC", "linearGradient", "aapt")


def _assert_no_legacy(text: str, label: str) -> None:
    lowered = text.lower()
    for pat in LEGACY_PATTERNS:
        assert pat.lower() not in lowered, f"{label} 仍残留旧版图标标记: {pat}"


def _assert_tv_mark_geometry(text: str, label: str) -> None:
    assert TV_BEZEL_PATH in text, f"{label} 缺少统一小电视外框路径"
    assert ANTENNA_LEFT in text and ANTENNA_RIGHT in text, f"{label} 缺少统一小电视天线路径"
    assert NOTE_BEAM in text, f"{label} 缺少统一音符连杠路径"


def _png_dimensions(data: bytes) -> tuple[int, int]:
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    assert data[12:16] == b"IHDR"
    return struct.unpack(">II", data[16:24])


def _ico_sizes(data: bytes) -> list[int]:
    reserved, img_type, count = struct.unpack("<HHH", data[:6])
    assert (reserved, img_type) == (0, 1)
    sizes: list[int] = []
    for idx in range(count):
        entry = data[6 + idx * 16 : 6 + (idx + 1) * 16]
        w, h, _, _, _, _, size_bytes, offset = struct.unpack("<BBBBHHII", entry)
        assert w == h
        sizes.append(256 if w == 0 else w)
        png_slice = data[offset : offset + size_bytes]
        assert _png_dimensions(png_slice) == (256 if w == 0 else w, 256 if h == 0 else h)
    return sizes


def test_master_brand_svgs_are_unified_pink_tv_note() -> None:
    for name in (
        "bilimuse-icon.svg",
        "bilimuse-mark.svg",
        "bilimuse-favicon.svg",
        "bilimuse-monochrome.svg",
    ):
        svg_path = BRAND / name
        assert svg_path.is_file(), f"缺少母版文件: {svg_path}"
        content = svg_path.read_text(encoding="utf-8")
        assert 'viewBox="0 0 108 108"' in content, name
        assert "#FFFFFF" in content.upper(), name
        _assert_tv_mark_geometry(content, name)
        _assert_no_legacy(content, name)

    for tile_name in ("bilimuse-icon.svg", "bilimuse-favicon.svg"):
        tile_content = (BRAND / tile_name).read_text(encoding="utf-8")
        assert 'fill="#FB7299"' in tile_content, tile_name

    for preview_name in ("icon-preview.png", "icon-sizes.png"):
        preview = BRAND / preview_name
        assert preview.is_file()
        w, h = _png_dimensions(preview.read_bytes())
        assert w > 0 and h > 0


def test_generated_web_and_desktop_icons() -> None:
    favicon_svg = WEB_DIR / "favicon.svg"
    assert favicon_svg.read_bytes() == (BRAND / "bilimuse-favicon.svg").read_bytes()

    favicon_ico = WEB_DIR / "favicon.ico"
    assert _ico_sizes(favicon_ico.read_bytes()) == [16, 32, 48]

    expected_pngs = {
        "icon.png": 1024,
        "32x32.png": 32,
        "128x128.png": 128,
        "128x128@2x.png": 256,
        "256x256.png": 256,
        "512x512.png": 512,
    }
    for filename, edge in expected_pngs.items():
        path = DESKTOP_ICONS / filename
        assert path.is_file(), f"缺少桌面图标: {path}"
        assert _png_dimensions(path.read_bytes()) == (edge, edge)

    desktop_ico = DESKTOP_ICONS / "icon.ico"
    assert _ico_sizes(desktop_ico.read_bytes()) == [16, 24, 32, 48, 64, 128, 256]

    desktop_icns = DESKTOP_ICONS / "icon.icns"
    icns_bytes = desktop_icns.read_bytes()
    magic, total_len = struct.unpack(">4sI", icns_bytes[:8])
    assert magic == b"icns" and total_len == len(icns_bytes)


def test_web_ui_uses_unified_tv_note_logo() -> None:
    html = (WEB_DIR / "index.html").read_text(encoding="utf-8")
    assert html.count(TV_BEZEL_PATH) >= 4, "Web UI 品牌位应全部使用统一小电视外框"
    assert html.count(ANTENNA_LEFT) >= 4
    assert html.count(ANTENNA_RIGHT) >= 4
    assert html.count(NOTE_BEAM) >= 4

    css = (WEB_DIR / "style.css").read_text(encoding="utf-8")
    for selector in (".brand .logo {", ".settings-brand-mark {", ".about-mark {"):
        start = css.index(selector)
        end = css.index("}", start)
        block = css[start:end]
        assert "color: #ffffff;" in block.lower(), f"{selector} 应使用纯白前景色"
        assert "var(--on-accent)" not in block, f"{selector} 不应继续使用深色 --on-accent"


def test_desktop_splash_uses_unified_pink_white_tv_note() -> None:
    splash = DESKTOP_SPLASH.read_text(encoding="utf-8")
    assert splash.count('fill="#FB7299"') == 2
    assert splash.count(TV_BEZEL_PATH) == 2
    assert splash.count(ANTENNA_LEFT) == 2
    assert splash.count(ANTENNA_RIGHT) == 2
    assert splash.count(NOTE_BEAM) == 2

    svgs = re.findall(r"<svg\b.*?</svg>", splash, flags=re.S)
    assert len(svgs) >= 2
    for svg in svgs:
        if TV_BEZEL_PATH in svg:
            assert "#1A0A10" not in svg.upper()
            assert "#FFFFFF" in svg.upper()


def test_android_drawables_and_compose_brand_logo_are_unified() -> None:
    bg = (ANDROID_DRAWABLES / "ic_launcher_background.xml").read_text(encoding="utf-8")
    assert "#FB7299" in bg.upper()
    _assert_no_legacy(bg, "ic_launcher_background.xml")

    for name in (
        "ic_launcher_foreground.xml",
        "ic_launcher_monochrome.xml",
        "ic_brand_mark.xml",
        "ic_stat_music.xml",
    ):
        xml = (ANDROID_DRAWABLES / name).read_text(encoding="utf-8")
        assert "#FFFFFF" in xml.upper(), name
        _assert_tv_mark_geometry(xml, name)
        _assert_no_legacy(xml, name)

    splash = (ANDROID_DRAWABLES / "ic_splash.xml").read_text(encoding="utf-8")
    # 启动页前景只保留白色小电视音符；粉色背景由主题 splash_background 铺满。
    assert 'fillColor="#FB7299"' not in splash
    assert "#FFFFFF" in splash.upper()
    _assert_tv_mark_geometry(splash, "ic_splash.xml")
    _assert_no_legacy(splash, "ic_splash.xml")

    colors_xml = ANDROID_COLORS.read_text(encoding="utf-8").lower()
    assert '<color name="ic_launcher_background">#fb7299</color>' in colors_xml
    assert '<color name="splash_background">#fb7299</color>' in colors_xml

    themes_xml = ANDROID_THEMES.read_text(encoding="utf-8")
    assert "windowSplashScreenBackground\">@color/splash_background<" in themes_xml
    assert "windowSplashScreenAnimatedIcon\">@drawable/ic_splash<" in themes_xml

    components = ANDROID_COMPONENTS.read_text(encoding="utf-8")
    start = components.index("fun BrandLogo(")
    end = components.index("\n/** ", start)
    brand_logo_fn = components[start:end]
    assert "R.drawable.ic_brand_mark" in brand_logo_fn
    assert "Color.White" in brand_logo_fn
    assert "♪" not in brand_logo_fn
