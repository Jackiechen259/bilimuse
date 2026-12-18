"""Flat Press 2.0 (Tactile Flat) 设计令牌与跨端同步的回归测试。

不依赖浏览器：
1. 解析 style.css 的四套主题令牌，检查表面分层、圆角、投影与 WCAG 对比度；
2. 禁止毛玻璃（backdrop-filter / blur）与渐变（linear-gradient / radial-gradient）；
3. 验证桌面启动页、Web 状态常量、Web 首帧 meta、Android Theme.kt / colors.xml 零漂移。
"""

from __future__ import annotations

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STYLE = ROOT / "bilimuse" / "web" / "style.css"
WEB_INDEX = ROOT / "bilimuse" / "web" / "index.html"
WEB_STATE = ROOT / "bilimuse" / "web" / "js" / "state.js"
DESKTOP = ROOT / "desktop" / "web" / "index.html"
ANDROID_THEME = ROOT / "android" / "app" / "src" / "main" / "kotlin" / "com" / "bilimuse" / "app" / "ui" / "Theme.kt"
ANDROID_COLORS = ROOT / "android" / "app" / "src" / "main" / "res" / "values" / "colors.xml"

REQUIRED_COLORS = {
    "bg", "bg-elev", "bg-elev-2", "sidebar-bg", "surface-recessed",
    "text", "text-2", "muted", "faint", "line", "line-soft", "line-strong",
    "track", "accent", "accent-hover", "accent-strong", "accent-text",
    "on-accent", "danger", "selected",
}
REQUIRED_SHADOWS = {
    "shadow-xs", "shadow-sm", "shadow-md", "shadow-lg", "shadow-accent", "highlight",
}
FORBIDDEN = (
    "backdrop-filter",
    "filter: blur",
    "drop-shadow",
    "linear-gradient",
    "radial-gradient",
)


def _hex(value: str) -> tuple[float, float, float]:
    value = value.lstrip("#")
    return tuple(int(value[i:i + 2], 16) / 255 for i in (0, 2, 4))  # type: ignore[return-value]


def _luminance(color: str) -> float:
    def channel(c: float) -> float:
        return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4

    r, g, b = (channel(c) for c in _hex(color))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def _contrast(a: str, b: str) -> float:
    la, lb = _luminance(a), _luminance(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def _block(css: str, selector: str) -> str:
    start = css.index(selector)
    end = css.index("}", start)
    return css[start:end]


def _hex_tokens(block: str) -> dict[str, str]:
    return {k: v.lower() for k, v in re.findall(r"--([\w-]+):\s*(#[0-9a-fA-F]{6})\s*;", block)}


def _all_tokens(block: str) -> dict[str, str]:
    return dict(re.findall(r"--([\w-]+):\s*([^;]+);", block))


def test_three_theme_tokens_and_contrast() -> None:
    css = STYLE.read_text(encoding="utf-8")
    raw_blocks = {
        "sky": _block(css, 'html[data-theme="sky"] {'),
        "ink": _block(css, ":root {"),
        "paper": _block(css, 'html[data-theme="paper"] {'),
        "cream": _block(css, 'html[data-theme="cream"] {'),
    }

    for name, block in raw_blocks.items():
        tokens = _hex_tokens(block)
        all_vars = _all_tokens(block)

        missing_colors = REQUIRED_COLORS - tokens.keys()
        assert not missing_colors, f"{name} 缺少颜色令牌: {sorted(missing_colors)}"
        missing_shadows = REQUIRED_SHADOWS - all_vars.keys()
        assert not missing_shadows, f"{name} 缺少阴影/高光令牌: {sorted(missing_shadows)}"

        assert tokens["accent"] == "#fb7299"
        assert tokens["bg"] != tokens["bg-elev"], f"{name} 缺少画布与抬起表面明度差"
        assert _contrast(tokens["accent-text"], tokens["bg"]) >= 4.5, name
        assert _contrast(tokens["accent-text"], tokens["bg-elev"]) >= 4.5, name
        assert _contrast(tokens["on-accent"], tokens["accent"]) >= 4.5, name
        assert _contrast(tokens["accent-strong"], tokens["track"]) >= 3.0, name
        assert _contrast(tokens["text"], tokens["bg"]) >= 7.0, name
        assert _contrast(tokens["muted"], tokens["bg"]) >= 4.5, name


def test_layered_radii_tokens() -> None:
    css = STYLE.read_text(encoding="utf-8")
    root_vars = _all_tokens(_block(css, ":root {"))
    radii = [int(root_vars[k].removesuffix("px")) for k in ("radius-xs", "radius-sm", "radius-md", "radius-lg")]
    assert radii == [6, 8, 10, 14]
    assert root_vars["radius-round"] == "999px"


def test_no_blur_or_gradient_styles() -> None:
    css = STYLE.read_text(encoding="utf-8")
    for pattern in FORBIDDEN:
        assert pattern not in css, f"style.css 仍包含 {pattern}"


def test_reduced_motion_can_be_overridden() -> None:
    """设置里的「始终播放动效」要能让系统的 reduced-motion 降级整体失效。"""
    css = STYLE.read_text(encoding="utf-8")
    start = css.index("@media (prefers-reduced-motion: reduce)")
    end = css.index("\n}\n", start) + 3
    block = css[start:end]
    assert 'html:not([data-motion="force"])' in block
    # 全局降级必须挂在 data-motion 判断下，否则开关无法恢复动效
    assert "  *, *::before, *::after {" not in block


def test_desktop_splash_and_web_js_match_tokens() -> None:
    css = STYLE.read_text(encoding="utf-8")
    sky = _hex_tokens(_block(css, 'html[data-theme="sky"] {'))
    ink = _hex_tokens(_block(css, ":root {"))
    paper = _hex_tokens(_block(css, 'html[data-theme="paper"] {'))
    cream = _hex_tokens(_block(css, 'html[data-theme="cream"] {'))

    splash = DESKTOP.read_text(encoding="utf-8")
    splash_tokens = _hex_tokens(splash)
    # 启动页跟随默认主题 sky（淡蓝）
    assert splash_tokens["bg"] == sky["bg"]
    assert splash_tokens["surface"] == sky["bg-elev"]
    assert splash_tokens["line"] == sky["line"]
    assert splash_tokens["text"] == sky["text"]
    assert splash_tokens["muted"] == sky["muted"]
    assert splash_tokens["accent"] == sky["accent"]
    for pattern in FORBIDDEN:
        assert pattern not in splash, f"启动页仍包含 {pattern}"

    state_js = WEB_STATE.read_text(encoding="utf-8")
    m = re.search(r"THEME_COLORS\s*=\s*\{([^}]+)\}", state_js)
    assert m, "state.js 缺少 THEME_COLORS"
    js_colors = {k: v.lower() for k, v in re.findall(r"(\w+):\s*'(#[0-9a-fA-F]{6})'", m.group(1))}
    assert js_colors == {
        "sky": sky["bg"],
        "ink": ink["bg"],
        "paper": paper["bg"],
        "cream": cream["bg"],
    }

    index_html = WEB_INDEX.read_text(encoding="utf-8")
    # 首帧 theme-color 与内联脚本的默认主题都指向 sky
    assert f'content="{sky["bg"]}" id="theme-color"' in index_html.lower()
    assert "var theme = 'sky';" in index_html


def test_android_theme_matches_web_tokens() -> None:
    css = STYLE.read_text(encoding="utf-8")
    web_themes = {
        "SkyPalette": _hex_tokens(_block(css, 'html[data-theme="sky"] {')),
        "InkPalette": _hex_tokens(_block(css, ":root {")),
        "PaperPalette": _hex_tokens(_block(css, 'html[data-theme="paper"] {')),
        "CreamPalette": _hex_tokens(_block(css, 'html[data-theme="cream"] {')),
    }
    kt = ANDROID_THEME.read_text(encoding="utf-8")

    field_map = {
        "bg": "bg",
        "panel": "bg-elev",
        "panel2": "bg-elev-2",
        "surfaceRecessed": "surface-recessed",
        "line": "line",
        "lineSoft": "line-soft",
        "lineStrong": "line-strong",
        "text": "text",
        "text2": "text-2",
        "muted": "muted",
        "faint": "faint",
        "pink": "accent",
        "pinkStrong": "accent-strong",
        "pinkText": "accent-text",
        "onPink": "on-accent",
        "danger": "danger",
        "track": "track",
        "selected": "selected",
    }

    for kt_name, web_tokens in web_themes.items():
        start = kt.index(f"private val {kt_name} = BiliPalette(")
        end = kt.index("\n)", start)
        kt_block = kt[start:end]
        kt_colors = {
            k: f"#{v.lower()}"
            for k, v in re.findall(r"(\w+)\s*=\s*Color\(0xFF([0-9A-Fa-f]{6})\)", kt_block)
        }
        for kt_field, css_key in field_map.items():
            assert kt_colors.get(kt_field) == web_tokens[css_key], (
                f"{kt_name}.{kt_field} ({kt_colors.get(kt_field)}) != {css_key} ({web_tokens[css_key]})"
            )

    colors_xml = ANDROID_COLORS.read_text(encoding="utf-8").lower()
    assert f">{web_themes['SkyPalette']['bg']}</color>" in colors_xml
