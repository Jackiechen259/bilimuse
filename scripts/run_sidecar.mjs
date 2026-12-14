#!/usr/bin/env node
/**
 * Cross-platform launcher for scripts/build_sidecar.py.
 *
 * Avoids `bash` resolving to WSL on Windows and `python` vs `python3`
 * differences across macOS / Linux / Windows.
 */
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "..");
const buildScript = path.join(repoRoot, "scripts", "build_sidecar.py");

function resolvePython() {
  if (process.env.PYTHON && process.env.PYTHON.trim()) {
    return process.env.PYTHON.trim();
  }

  const venvCandidates = process.platform === "win32"
    ? [
        path.join(repoRoot, ".venv", "Scripts", "python.exe"),
        path.join(repoRoot, ".venv", "bin", "python"),
      ]
    : [
        path.join(repoRoot, ".venv", "bin", "python"),
        path.join(repoRoot, ".venv", "Scripts", "python.exe"),
      ];

  for (const candidate of venvCandidates) {
    if (fs.existsSync(candidate)) {
      return candidate;
    }
  }

  for (const cmd of ["python3", "python"]) {
    const probe = spawnSync(cmd, ["--version"], { stdio: "ignore" });
    if (probe.status === 0) {
      return cmd;
    }
  }

  console.error("[sidecar] 未找到可用的 Python（请安装 Python 3.10+ 或设置 PYTHON）");
  process.exit(1);
}

const python = resolvePython();
const args = [buildScript, ...process.argv.slice(2)];
const result = spawnSync(python, args, {
  cwd: repoRoot,
  stdio: "inherit",
});

if (result.error) {
  console.error(`[sidecar] 启动 ${python} 失败：${result.error.message}`);
  process.exit(1);
}
process.exit(result.status ?? 1);
