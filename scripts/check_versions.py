#!/usr/bin/env python3
"""校验仓库内 6 处版本号声明与可选 Git tag 是否一致。"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def _read_toml_package_version(path: Path, section: str) -> str:
    text = path.read_text(encoding="utf-8")
    in_section = False
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("["):
            in_section = line == f"[{section}]"
            continue
        if in_section:
            match = re.match(r'^version\s*=\s*"([^"]+)"', line)
            if match:
                return match.group(1)
    raise ValueError(f"{path} 缺少 [{section}].version")


def _read_regex_version(path: Path, pattern: str, label: str) -> str:
    text = path.read_text(encoding="utf-8")
    match = re.search(pattern, text, re.MULTILINE)
    if not match:
        raise ValueError(f"{path} 未匹配到 {label}")
    return match.group(1)


def _read_json_version(path: Path) -> str:
    data = json.loads(path.read_text(encoding="utf-8"))
    version = data.get("version")
    if not isinstance(version, str) or not version:
        raise ValueError(f"{path} 缺少有效 version 字段")
    return version


def collect_versions(root: Path = ROOT) -> dict[str, str]:
    """读取全部 6 处版本号并返回 {相对路径: 版本字符串}。"""
    return {
        "pyproject.toml": _read_toml_package_version(root / "pyproject.toml", "project"),
        "bilimuse/config.py": _read_regex_version(
            root / "bilimuse" / "config.py",
            r'^VERSION\s*=\s*"([^"]+)"',
            "VERSION",
        ),
        "desktop/package.json": _read_json_version(root / "desktop" / "package.json"),
        "desktop/src-tauri/Cargo.toml": _read_toml_package_version(
            root / "desktop" / "src-tauri" / "Cargo.toml",
            "package",
        ),
        "desktop/src-tauri/tauri.conf.json": _read_json_version(
            root / "desktop" / "src-tauri" / "tauri.conf.json",
        ),
        "android/app/build.gradle.kts": _read_regex_version(
            root / "android" / "app" / "build.gradle.kts",
            r'providers\.gradleProperty\("bilimuseVersionName"\)\.getOrElse\("([^"]+)"\)',
            "bilimuseVersionName default",
        ),
    }


def verify_versions(root: Path = ROOT, tag: str | None = None) -> tuple[bool, dict[str, str], str]:
    """校验各文件版本号是否一致，并在提供 tag 时一并比对。"""
    versions = collect_versions(root)
    unique = set(versions.values())
    if len(unique) != 1:
        details = ", ".join(f"{name}={ver}" for name, ver in versions.items())
        return False, versions, f"版本号不一致：{details}"

    expected = next(iter(unique))
    if tag:
        normalized_tag = tag.strip()
        tag_version = normalized_tag[1:] if normalized_tag.startswith("v") else normalized_tag
        if tag_version != expected:
            return False, versions, f"Git tag ({normalized_tag}) 与仓库版本 ({expected}) 不一致"

    return True, versions, expected


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="检查 BiliMuse 全端版本号一致性")
    parser.add_argument("--tag", default="", help="可选 Git tag（如 v0.2.6）")
    args = parser.parse_args(argv)

    ok, versions, message = verify_versions(ROOT, tag=args.tag or None)
    for name, ver in versions.items():
        print(f"  {name:<36} {ver}")
    if not ok:
        print(f"[versions] FAIL: {message}", file=sys.stderr)
        return 1
    print(f"[versions] OK: all {len(versions)} declarations match {message}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
