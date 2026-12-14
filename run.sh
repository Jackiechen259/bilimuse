#!/usr/bin/env bash
# 一键启动：首次运行自动建 venv 并装依赖
set -euo pipefail

cd "$(dirname "$0")"
PY="${PYTHON:-python3.12}"
command -v "$PY" >/dev/null 2>&1 || PY=python3

if [ ! -d .venv ]; then
  echo "[bilimuse] 创建虚拟环境 .venv"
  "$PY" -m venv .venv
fi
# shellcheck disable=SC1091
source .venv/bin/activate
REQ_HASH="$(python -c "import hashlib, pathlib; print(hashlib.sha256(pathlib.Path('requirements.txt').read_bytes()).hexdigest())")"
INSTALLED_HASH=""
if [ -f .venv/.deps_sha256 ]; then
  INSTALLED_HASH="$(cat .venv/.deps_sha256)"
fi
if [ "$REQ_HASH" != "$INSTALLED_HASH" ]; then
  echo "[bilimuse] 安装或更新依赖"
  pip install -q --upgrade pip
  pip install -q -r requirements.txt
  printf '%s\n' "$REQ_HASH" > .venv/.deps_sha256
fi

exec python -m bilimuse "$@"
