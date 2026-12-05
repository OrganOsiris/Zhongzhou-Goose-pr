#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Import Foxy Rime references byte-for-byte, or check the checked-in copy.

No network, Android SDK, third-party modules, or machine-specific defaults.
Import: python tools/sync-rime-assistant-assets.py --source-root PATH --smali-root PATH
Check:  python tools/sync-rime-assistant-assets.py --check [--source-root PATH --smali-root PATH]
The source directory is resources/assets/rime-ai; smali-root contains qs1.smali/kz1.smali.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
DEST = REPO / "app/src/main/assets/assistants/rime"
DEFAULT_PAGE = 4096
MAX_PAGE = 16384
METHODS = {
    "qs1.smali": ("n(Ljava/lang/Object;)Ljava/lang/Object;",),
    "kz1.smali": (
        "g(Ljava/lang/String;Ljava/lang/String;Lps1;Lp;Lmw;)Ljava/lang/Object;",
        "l(Lox0;Ljava/lang/String;Ljava/lang/String;Lfg0;Lc32;Ljava/lang/String;Lmw;)Ljava/lang/Object;",
    ),
}
TOPICS = {
    "rime-workflow": "工作流、目录、部署、日志、同步与证据",
    "rime-schema": "方案结构、custom 补丁、开关、词典与编译依赖",
    "rime-gears": "processors、segmentors、translators、filters、tag 与反查链",
    "rime-spelling-algebra": "拼写代数、格式规则、Boost.Regex 与编译期拼写集合",
    "rime-lua": "Lua 生命周期、组件签名、类型、内存及通知器",
    "rime-schema-edit": "Foxy 编辑契约、保留真实值与最小修改",
    "rime-schema-test": "Foxy 测试证据、基线、回归与不支持的区别",
    "schema-tester-config": "Foxy schema-test v1 数据模型与断言语义",
}


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def json_bytes(value: object) -> bytes:
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def utf16_length(text: str) -> int:
    return len(text.encode("utf-16-le")) // 2


def page_count(text: str, limit: int) -> int:
    # Match Kotlin UTF-16 offsets without splitting a non-BMP code point.
    pages, used = 1, 0
    for char in text:
        width = 2 if ord(char) > 0xFFFF else 1
        if used + width > limit:
            pages, used = pages + 1, 0
        used += width
    return pages


def safe_name(name: str) -> bool:
    return bool(re.fullmatch(r"[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)+", name)) and all(
        part not in (".", "..") and not part.startswith(".") for part in name.split("/")
    )


def inventory(root: Path) -> dict[str, bytes]:
    result = {}
    for path in sorted(root.rglob("*")):
        if path.is_symlink():
            raise ValueError(f"Symbolic link in asset tree: {path}")
        if path.is_file():
            name = path.relative_to(root).as_posix()
            if not safe_name("foxy/" + name):
                raise ValueError(f"Invalid asset path: {name}")
            data = path.read_bytes()
            data.decode("utf-8", errors="strict")
            result[name] = data
    if not result:
        raise ValueError(f"Empty asset tree: {root}")
    return result


def decode_smali_string(literal: str) -> str:
    # Smali uses Java escapes, including \' (which JSON does not accept).
    text, index, output = literal[1:-1], 0, []
    escapes = {"n": "\n", "r": "\r", "t": "\t", "b": "\b", "f": "\f", '"': '"', "'": "'", "\\": "\\"}
    while index < len(text):
        char = text[index]
        index += 1
        if char != "\\":
            output.append(char)
            continue
        code = text[index]
        index += 1
        if code == "u":
            output.append(chr(int(text[index:index + 4], 16)))
            index += 4
        elif code in escapes:
            output.append(escapes[code])
        else:
            raise ValueError(f"Unsupported smali escape: {code!r}")
    # Combine explicitly escaped UTF-16 pairs while rejecting lone surrogates.
    return "".join(output).encode("utf-16-le", errors="surrogatepass").decode("utf-16-le", errors="strict")


def extract_prompts(root: Path) -> bytes:
    sources, literals = [], []
    pattern = re.compile(r'^\s*const-string(?:/jumbo)?\s+[^,]+,\s*("(?:[^"\\]|\\.)*")\s*$')
    for name, selected in METHODS.items():
        data = (root / name).read_bytes()
        sources.append({"path": name, "sha256": digest(data), "bytes": len(data)})
        method, found = None, set()
        for number, line in enumerate(data.decode("utf-8").splitlines(), 1):
            if line.startswith(".method "):
                signature = line.rsplit(" ", 1)[-1]
                method = signature if signature in selected else None
                if method:
                    found.add(method)
            elif line == ".end method":
                method = None
            elif method and (match := pattern.fullmatch(line)):
                raw = match.group(1)
                literals.append({"source": name, "method": method, "line": number,
                                 "literal": raw, "text": decode_smali_string(raw)})
        if found != set(selected):
            raise ValueError(f"Prompt extraction methods missing in {name}: {set(selected) - found}")
    return json_bytes({
        "formatVersion": 1,
        "description": "Verbatim static string literals from Foxy's actual Rime prompt assembly methods. Includes supporting protocol/error literals; this is not a complete runtime system prompt. Dynamic workspace facts, selected references, hashes, request, suite/report and revision are supplied at runtime.",
        "extraction": "Read UTF-8 smali; select exact method signatures; retain every const-string/const-string-jumbo in source order with original quoted literal, Java-escape-decoded text and 1-based source line. No trimming, translation, omission or execution.",
        "sources": sources,
        "callChain": ["RimeAiWorkspaceFragment.g0", "ts1", "ss1", "qs1.n", "kz1.g", "kz1.l"],
        "composition": [
            {"stage": "load", "method": "qs1.n", "description": "nz1.a = schema-tester-config SKILL + authoritative complete schema-test v1 JSON schema; nz1.b = rime-schema-edit SKILL; nz1.c = rime-schema-test SKILL; nz1.d = selected generic knowledge excerpts. Exact wrapper literals are preserved below."},
            {"stage": "initial", "method": "kz1.g", "system": "nz1.a + optional knowledge (nz1.d)", "user": "request + authoritative workspace facts + exact file hashes/content + decide-intent template"},
            {"stage": "repair", "method": "kz1.g", "system": "nz1.b + separator + nz1.c + optional knowledge (nz1.d)", "user": "request + workspace facts/content + preserved-value constraints + unchanged suite summary + report + authoritative workspace revision + patch template"},
            {"stage": "context/retry", "method": "kz1.l", "description": "Bounded read/search results and a single-complete-JSON retry reminder; stage and dynamic values are not reconstructed here."},
        ],
        "literals": literals,
    })


def topic(name: str) -> str:
    if name == "foxy/foxy-prompts.json":
        return "原提示词实际调用链、静态模板与提取来源（参考，非本宿主协议）"
    if name.endswith("SOURCES.md"):
        return "知识来源、原提交与原授权陈述（不外推授权）"
    for key, label in TOPICS.items():
        if f"/{key}/" in name:
            return label + ("；完整参考" if "/references/" in name else "；类型资源" if "/assets/" in name else "；示例" if "/examples/" in name else "；完整 SKILL")
    if "/fixtures/" in name:
        return "原 tester 固定输入资料（只读，不代表当前方案或测试已运行）"
    return "原 schema-test v1 完整 JSON Schema（资料，无执行能力）"


def make_index(files: dict[str, bytes]) -> bytes:
    lines = [
        "# 完整 Foxy Rime 资料索引", "",
        "本索引常驻；以下 24 份原资源逐字节保留，另附实际提示词装配方法的静态字符串档案。正文按需读取，不用摘要代替原知识。所有链接、出处、示例、fixtures 和 Lua 类型资源均保留在原文。", "",
        '读取示例：{"type":"read_knowledge","path":"foxy/knowledge/rime-gears/references/full-reference.md","offset":0,"limit":16384}。', "",
        "offset/limit/totalCharacters 为 UTF-16 code units，offset 从 0 起。使用返回的 nextOffset 连续读取，complete=true 才是文末；sha256 标识原字节。跨页不得漏读或声称已读全文。未指定 limit 时为 4096，上限 16384；单轮 read 总项 ≤8、其中资料项 ≤4、与用户文件共享 65536 字符。最多 4 轮。预算不足时保留已知/未知界线，缩小问题，不能简写或截掉剩余知识后声称完整。", "",
        "下表给出每份正文的原字节、UTF-16 长度与默认/最大 limit 下的全文页数。每份资料可在最多 4×4 页内读完；先依据主题读 SKILL，再按章节 offset 定位完整参考。章节 offset 只是入口，可从任意合法边界继续到末尾。", "",
        "## 宿主差异与出处", "",
        "原文中的 Foxy search/read/context、suite/tester、workspaceRevision/files、删除与桌面命令描述为原平台资料，不授予本宿主工具。这里使用外层 system 的 read_file/read_knowledge/operations；真实用户文件的全文读取、原 hash、确认后 owner 事务仍是写入前提。通用 Lua、拼写、引擎、方案、工作流与测试语义均可完整解释；没有工具执行能力时给出人工验证点，不删知识或编造通过。", "",
        "原文指向 rime-plum、rime-weasel、agents/ 等未随此 24 文件源包提供的相对资源时，链接原样保留；这些不是可读取的本地资料，也不应猜造内容。外部网址全部保留，本工具不联网抓取。原 SOURCES 中面向 Foxy 的许可陈述按原文保留，不代表对本项目的再授权。", "",
        "## 主题与全文成本", "",
        "| 主题 | read_knowledge 精确 path | 字节 | UTF-16 | 页数 4096 / 16384 |", "| --- | --- | ---: | ---: | ---: |",
    ]
    sections = []
    for name, data in sorted(files.items()):
        text = data.decode("utf-8")
        maximum = page_count(text, MAX_PAGE)
        if maximum > 16:
            raise ValueError(f"Asset exceeds four rounds of four maximum pages: {name}")
        lines.append(f"| {topic(name)} | {chr(96)}{name}{chr(96)} | {len(data)} | {utf16_length(text)} | {page_count(text, DEFAULT_PAGE)} / {maximum} |")
        if name.endswith(".md"):
            entries = []
            offset = 0
            for line in text.splitlines(keepends=True):
                if re.match(r"^#{1,2} ", line):
                    entries.append(f"{line.strip().lstrip('#').strip().replace('|', '/')} → {offset}")
                offset += utf16_length(line)
            if entries:
                sections.extend([f"### {name}", "", "; ".join(entries), ""])
        elif name.endswith("/librime.lua"):
            entries, offset = [], 0
            for line in text.splitlines(keepends=True):
                if line.startswith("---@class "):
                    entries.append(f"{line.strip().removeprefix('---@class ')} → {offset}")
                offset += utf16_length(line)
            sections.extend([f"### {name}", "", "; ".join(entries), ""])
    lines.extend(["", "## 章节定位（offset）", "", *sections])
    return ("\n".join(lines).rstrip("\n") + "\n").encode("utf-8")


def checked_outputs(files: dict[str, bytes], source: dict | None = None) -> dict[str, bytes]:
    manifest = {"version": 1, "source": source or {}, "files": {name: digest(data) for name, data in sorted(files.items())}}
    return {**files, "source-manifest.json": json_bytes(manifest), "index.md": make_index(files)}


def write_changed(name: str, data: bytes) -> None:
    path = DEST / name
    if path.exists() and path.read_bytes() == data:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Read only; fail on drift, omissions or unexpected files")
    parser.add_argument("--source-root", type=Path)
    parser.add_argument("--smali-root", type=Path)
    args = parser.parse_args()
    if bool(args.source_root) != bool(args.smali_root):
        parser.error("--source-root and --smali-root must be supplied together")
    if not args.check and args.source_root is None:
        parser.error("Import requires explicit --source-root and --smali-root; no private path defaults")
    if args.source_root:
        original = inventory(args.source_root.resolve())
        if len(original) != 24:
            raise ValueError(f"Expected the reviewed 24-file Foxy source bundle; got {len(original)}")
        files = {"foxy/" + name: data for name, data in original.items()}
        files["foxy/foxy-prompts.json"] = extract_prompts(args.smali_root.resolve())
        outputs = checked_outputs(files, {"kind": "Foxy rime-ai asset bundle and smali static prompt extraction", "originalFileCount": 24, "promptArchive": "foxy/foxy-prompts.json", "licenseNotice": "Preserve knowledge/SOURCES.md verbatim; its Foxy-specific authorization statement is not a grant to this project."})
    else:
        manifest = json.loads((DEST / "source-manifest.json").read_bytes())
        if manifest.get("version") != 1 or not isinstance(manifest.get("files"), dict):
            raise ValueError("Invalid source-manifest.json version/files")
        files = {"foxy/" + name: data for name, data in inventory(DEST / "foxy").items()}
        if set(files) != set(manifest["files"]):
            raise ValueError("Imported file inventory differs from manifest")
        for name, data in files.items():
            if digest(data) != manifest["files"][name]:
                raise ValueError(f"Imported file hash mismatch: {name}")
        outputs = checked_outputs(files, manifest.get("source"))
    existing = {"foxy/" + name for name in inventory(DEST / "foxy")} if (DEST / "foxy").exists() else set()
    expected = {name for name in outputs if name.startswith("foxy/")}
    if existing - expected:
        raise ValueError(f"Unexpected imported assets; inspect rather than delete: {sorted(existing - expected)}")
    if args.check:
        for name, data in outputs.items():
            if not (DEST / name).is_file() or (DEST / name).read_bytes() != data:
                raise ValueError(f"Missing or changed generated asset: {name}")
    else:
        for name, data in outputs.items():
            write_changed(name, data)
    print(f"{'Checked' if args.check else 'Imported'} {len(files)} files; {sum(map(len, files.values()))} original/archive bytes; manifest and full-text paging index match.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError) as error:
        print(f"Rime assistant asset check failed: {error}", file=sys.stderr)
        raise SystemExit(1)
