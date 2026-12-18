"""前端 ES Modules 导入一致性的静态回归测试。

不依赖浏览器：
1. 解析 `bilimuse/web/app.js` 与 `bilimuse/web/js/*.js` 中的所有 import/export，
   验证每个导入的符号都在目标模块中被 export；
2. 扫描所有跨模块导出符号，确认不存在“未导入且未本地定义却直接引用”的标识符
   （可直接拦截 `coverSizeUrl`、`DEFAULT_PREFERENCES` 这类遗漏导入回归）；
3. 当环境存在 `node` 时，对全部前端 JS 执行 `node --check` 语法校验。
"""

from __future__ import annotations

import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
WEB = ROOT / "bilimuse" / "web"
JS_DIR = WEB / "js"

IMPORT_RE = re.compile(
    r"import\s*\{([^}]*)\}\s*from\s*['\"]([^'\"]+)['\"]",
    re.S,
)
EXPORT_DECL_RE = re.compile(
    r"\bexport\s+(?:async\s+)?(?:function|const|let|var|class)\s+([A-Za-z_$][\w$]*)"
)
DECL_RE = re.compile(
    r"\b(?:function|const|let|var|class)\s+([A-Za-z_$][\w$]*)"
)

REGEX_PRECEDING_KEYWORDS = {
    "return", "typeof", "instanceof", "in", "of", "new", "delete", "void",
    "throw", "case", "yield", "await", "else", "do",
}


def _strip_comments(text: str) -> str:
    """仅去掉注释，保留字符串字面量（用于解析 import 路径）。"""
    out: list[str] = []
    i, n = 0, len(text)
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            j = text.find("\n", i)
            i = n if j == -1 else j
        elif ch == "/" and nxt == "*":
            j = text.find("*/", i + 2)
            j = n if j == -1 else j + 2
            out.append(" " * (j - i))
            i = j
        elif ch in ("'", '"', "`"):
            quote = ch
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == quote:
                    j += 1
                    break
                j += 1
            out.append(text[i:j])
            i = j
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def _strip_js(text: str) -> str:
    """去掉注释、字符串、模板文本与正则字面量，只保留代码标识符。

    模板字面量里的 `${...}` 表达式会递归按代码保留，避免漏掉插值中的引用。
    """
    out: list[str] = []
    n = len(text)

    def scan(start: int, until_brace: bool = False) -> int:
        i = start
        depth = 0
        can_start_regex = True
        while i < n:
            ch = text[i]
            nxt = text[i + 1] if i + 1 < n else ""
            if until_brace and ch == "}" and depth == 0:
                return i + 1
            if ch == "/" and nxt == "/":
                j = text.find("\n", i)
                if j == -1:
                    return n
                out.append("\n")
                i = j + 1
                continue
            if ch == "/" and nxt == "*":
                j = text.find("*/", i + 2)
                j = n if j == -1 else j + 2
                out.append(" " * (j - i))
                i = j
                continue
            if ch in ("'", '"'):
                quote = ch
                j = i + 1
                while j < n:
                    if text[j] == "\\":
                        j += 2
                        continue
                    if text[j] == quote:
                        j += 1
                        break
                    j += 1
                out.append(" " * (j - i))
                i = j
                can_start_regex = False
                continue
            if ch == "`":
                out.append(" ")
                j = i + 1
                while j < n:
                    c = text[j]
                    if c == "\\":
                        j += 2
                        continue
                    if c == "`":
                        j += 1
                        break
                    if c == "$" and j + 1 < n and text[j + 1] == "{":
                        out.append(" ")
                        j = scan(j + 2, until_brace=True)
                        out.append(" ")
                        continue
                    if c == "\n":
                        out.append("\n")
                    j += 1
                i = j
                can_start_regex = False
                continue
            if ch == "/" and can_start_regex:
                j = i + 1
                in_class = False
                while j < n:
                    c = text[j]
                    if c == "\\":
                        j += 2
                        continue
                    if c == "[":
                        in_class = True
                    elif c == "]":
                        in_class = False
                    elif c == "/" and not in_class:
                        j += 1
                        break
                    elif c == "\n":
                        break
                    j += 1
                while j < n and text[j].isalpha():
                    j += 1
                out.append(" " * (j - i))
                i = j
                can_start_regex = False
                continue
            if ch.isalpha() or ch in "_$":
                j = i + 1
                while j < n and (text[j].isalnum() or text[j] in "_$"):
                    j += 1
                word = text[i:j]
                out.append(word)
                can_start_regex = word in REGEX_PRECEDING_KEYWORDS
                i = j
                continue
            if ch.isdigit():
                j = i + 1
                while j < n and (text[j].isalnum() or text[j] in "._"):
                    j += 1
                out.append(text[i:j])
                i = j
                can_start_regex = False
                continue
            if ch == "}":
                out.append(ch)
                depth -= 1
                i += 1
                if until_brace and depth < 0:
                    return i
                can_start_regex = False
                continue
            if ch == "{":
                depth += 1
                out.append(ch)
                i += 1
                can_start_regex = True
                continue
            if until_brace and ch == "}" and depth == 0:
                return i + 1
            out.append(ch)
            if not ch.isspace():
                can_start_regex = ch not in ")]"
            i += 1
        return i

    scan(0)
    return "".join(out)


def _web_module_files() -> dict[str, Path]:
    files = {"app.js": WEB / "app.js"}
    for path in sorted(JS_DIR.glob("*.js")):
        files[path.name] = path
    return files


def _resolve_import(importer: Path, specifier: str) -> Path:
    assert specifier.startswith("."), f"{importer.name} 使用了非相对导入: {specifier}"
    return (importer.parent / specifier).resolve()


def _parse_imports(path: Path) -> list[tuple[Path, list[tuple[str, str]]]]:
    """返回 [(目标模块路径, [(导出名, 本地名), ...]), ...]。"""
    raw = path.read_text(encoding="utf-8")
    code = _strip_comments(raw)
    result = []
    for match in IMPORT_RE.finditer(code):
        names = []
        for part in match.group(1).split(","):
            part = part.strip()
            if not part:
                continue
            if " as " in part:
                exported, local = (s.strip() for s in part.split(" as ", 1))
            else:
                exported = local = part
            names.append((exported, local))
        result.append((_resolve_import(path, match.group(2)), names))
    return result


def _exports(path: Path) -> set[str]:
    return set(EXPORT_DECL_RE.findall(_strip_js(path.read_text(encoding="utf-8"))))


def test_imports_resolve_to_exports() -> None:
    """每个 import 的符号都必须在目标模块中确实被 export。"""
    files = _web_module_files()
    problems: list[str] = []
    for name, path in files.items():
        for target, names in _parse_imports(path):
            if not target.exists():
                problems.append(f"{name}: 导入目标不存在 {target}")
                continue
            available = _exports(target)
            for exported, local in names:
                if exported not in available:
                    problems.append(
                        f"{name}: 从 {target.name} 导入了未导出的符号 `{exported}`（本地名 `{local}`）"
                    )
    assert not problems, "\n".join(problems)


def test_no_missing_cross_module_imports() -> None:
    """跨模块导出的符号被直接引用时必须已导入或本地定义。"""
    files = _web_module_files()
    raw_by_name = {name: path.read_text(encoding="utf-8") for name, path in files.items()}
    code_by_name = {name: _strip_js(text) for name, text in raw_by_name.items()}

    exports_by_name: dict[str, set[str]] = {}
    for name, path in files.items():
        exports_by_name[path.resolve().name] = _exports(path)

    problems: list[str] = []
    for name, path in files.items():
        code = code_by_name[name]
        imported_locals: set[str] = set()
        for _target, names in _parse_imports(path):
            imported_locals.update(local for _exported, local in names)
        local_defs = set(DECL_RE.findall(code))
        # 解构导入/声明形态 `const { foo } = ...` 也当作本地定义
        for group in re.findall(r"\b(?:const|let|var)\s*\{([^}]*)\}\s*=", code):
            for part in group.split(","):
                bound = part.split(":")[-1].split("=")[0].strip()
                if bound:
                    local_defs.add(bound)

        other_exports: set[str] = set()
        for mod_name, names in exports_by_name.items():
            if mod_name != path.resolve().name:
                other_exports |= names

        # 去掉 import 语句本身，避免把导入列表误当作引用
        body = re.sub(
            r"\bimport\s*\{[^}]*\}\s*from\s*;?", "", code, flags=re.S
        )

        for symbol in sorted(other_exports):
            if symbol in imported_locals or symbol in local_defs:
                continue
            uses = []
            for m in re.finditer(r"(?<![\w$.])" + re.escape(symbol) + r"(?![\w$])", body):
                tail = body[m.end():]
                # 对象字面量的键（`foo:`）不算引用
                if re.match(r"\s*:", tail):
                    continue
                uses.append(m)
            if uses:
                problems.append(
                    f"{name}: 引用了其他模块导出的 `{symbol}` 但未导入且未本地定义 "
                    f"({len(uses)} 处)"
                )
    assert not problems, "\n".join(problems)


def test_js_syntax_with_node() -> None:
    """环境存在 node 时，对全部前端 JS 做语法校验。"""
    node = shutil.which("node")
    if not node:
        pytest.skip("未找到 node，跳过语法校验")
    failures: list[str] = []
    for name, path in _web_module_files().items():
        proc = subprocess.run(
            [node, "--check", str(path)],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if proc.returncode != 0:
            failures.append(f"{name}: {proc.stderr.strip() or proc.stdout.strip()}")
    assert not failures, "\n".join(failures)
