"""Phase 4 构建、打包与版本一致性工具单测。"""

from __future__ import annotations

import importlib.util
import struct
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent


def _load_script(name: str):
    path = ROOT / "scripts" / f"{name}.py"
    spec = importlib.util.spec_from_file_location(f"bilimuse_script_{name}", path)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_check_versions_all_match():
    check_versions = _load_script("check_versions")
    ok, versions, expected = check_versions.verify_versions(ROOT)
    assert ok is True
    assert len(versions) == 6
    assert expected == versions["pyproject.toml"]

    ok_tag, _, _ = check_versions.verify_versions(ROOT, tag=f"v{expected}")
    assert ok_tag is True

    bad_tag, _, msg = check_versions.verify_versions(ROOT, tag="v999.0.0")
    assert bad_tag is False
    assert "v999.0.0" in msg


def test_make_icon_write_icns_and_repo_asset(tmp_path):
    make_icon = _load_script("make_icon")
    fake_png = b"\x89PNG\r\n\x1a\n" + b"\x00" * 16
    out = tmp_path / "test.icns"
    make_icon.write_icns(out, [(b"ic07", fake_png), (b"ic08", fake_png + b"xx")])

    data = out.read_bytes()
    magic, total_len = struct.unpack(">4sI", data[:8])
    assert magic == b"icns"
    assert total_len == len(data)

    repo_icns = ROOT / "desktop" / "src-tauri" / "icons" / "icon.icns"
    assert repo_icns.is_file()
    repo_data = repo_icns.read_bytes()
    r_magic, r_len = struct.unpack(">4sI", repo_data[:8])
    assert r_magic == b"icns"
    assert r_len == len(repo_data)


def test_build_sidecar_sources_and_cross_triple_guard(monkeypatch):
    build_sidecar = _load_script("build_sidecar")
    sources = {p.resolve() for p in build_sidecar.sidecar_sources()}
    assert (ROOT / "scripts" / "build_sidecar.py").resolve() in sources
    assert (ROOT / "bilimuse" / "web" / "js" / "state.js").resolve() in sources

    monkeypatch.setenv("TAURI_ENV_TARGET_TRIPLE", "aarch64-unknown-linux-gnu")
    monkeypatch.setattr(build_sidecar, "rustc_host_triple", lambda: "x86_64-pc-windows-msvc")
    with pytest.raises(SystemExit):
        build_sidecar.host_triple()


def test_release_workflow_caches_gradle_and_tolerates_registry_limits():
    workflow = (ROOT / ".github" / "workflows" / "release.yml").read_text(encoding="utf-8")
    # tag 触发时 setup-gradle 默认把缓存当成只读，必须显式允许写入，否则每次发布都冷启动下载依赖。
    assert "cache-read-only: false" in workflow
    # main 普通推送只跑校验与测试并预热缓存；只有 tag / workflow_dispatch 才进入发布流程。
    assert "branches:" in workflow and "tags:" in workflow
    assert "is_release" in workflow
    # Maven Central 429 限流与网络抖动：CI 走官方镜像 + 失败重试脚本。
    assert "BILIMUSE_MAVEN_MIRROR" in workflow
    assert "maven-central.storage-download.googleapis.com" in workflow
    assert "gradle-retry.sh" in workflow
    retry_script = (ROOT / ".github" / "scripts" / "gradle-retry.sh").read_text(encoding="utf-8")
    assert "Received status code 429" in retry_script
    settings = (ROOT / "android" / "settings.gradle.kts").read_text(encoding="utf-8")
    assert "BILIMUSE_MAVEN_MIRROR" in settings

    # 草稿 Release 只创建/复用一次，Android 与桌面端并行上传到同一个 releaseId。
    assert "gh release create" in workflow
    assert "releaseId: ${{ needs.prepare.outputs.release_id }}" in workflow
    assert "gh release upload" in workflow
