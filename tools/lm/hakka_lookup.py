#!/usr/bin/env python3
"""
Local zero-dependency Gaofeng Hakka linguistic lookup CLI for translation agents (e.g. dsh).

Subcommands:
  examples <mandarin_sentence>   Retrieve Top-K authentic thesis/human parallel (zh, hk) examples
  vocab <query>                  Search 3,477 thesis & dictionary entries (Mandarin gloss / Hakka / pinyin)
  pron <hakka_sentence>          Annotate every CJK char with real hakka.dict.yaml Gaofeng readings + OOV check
  homophones <syllable>          List all characters in hakka.dict.yaml matching a Gaofeng syllable (e.g. kuk, nong, nem)
"""
from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

CJK_RE = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
DEFAULT_DICT = Path("/home/hazukie/projects/common/trime-workspace/hkrime/app/src/main/assets/rime/hakka.dict.yaml")
DEFAULT_THESIS_DICT = Path("/home/hazukie/Documents/texs/高峰客家话研究论文/论文内的词典.txt")
DEFAULT_QLORA_DIR = Path.home() / ".local/share/hkrime-lm/qlora"
DEFAULT_BLIND = Path.home() / ".local/share/hkrime-lm/clean/hakka_pure_50.tsv"


def load_pron_tables(dict_path: Path):
    char_to_py: dict[str, list[str]] = {}
    py_to_chars: dict[str, list[str]] = {}
    if not dict_path.exists():
        return char_to_py, py_to_chars
    in_body = False
    for line in dict_path.read_text(encoding="utf-8", errors="ignore").splitlines():
        if not in_body:
            if line.strip() == "...":
                in_body = True
            continue
        if not line or line.startswith("#") or "\t" not in line:
            continue
        ps = line.split("\t")
        ch, py = ps[0].strip(), ps[1].strip()
        if len(ch) == 1 and py:
            lst = char_to_py.setdefault(ch, [])
            if py not in lst:
                lst.append(py)
            clst = py_to_chars.setdefault(py, [])
            if ch not in clst:
                clst.append(ch)
    return char_to_py, py_to_chars


def cmd_pron(text: str, dict_path: Path):
    c2p, _ = load_pron_tables(dict_path)
    parts = []
    oov = []
    for ch in text:
        if not CJK_RE.match(ch):
            continue
        pys = c2p.get(ch)
        if not pys:
            parts.append(f"{ch}(OOV)")
            oov.append(ch)
        else:
            parts.append(f"{ch}({'/'.join(pys[:4])})")
    print("读音标注:", " ".join(parts))
    print("OOV 字:", "".join(oov) if oov else "无（100% 在 hakka.dict.yaml 字表内）")


def cmd_homophones(syl: str, dict_path: Path, limit: int):
    _, p2c = load_pron_tables(dict_path)
    syl = syl.strip().lower()
    chars = p2c.get(syl, [])
    print(f"音节 '{syl}' 共 {len(chars)} 字:")
    print("".join(chars[:limit]))


def cmd_vocab(query: str, thesis_dict: Path, limit: int):
    q = query.strip().lower()
    hits = []
    if thesis_dict.exists():
        for line in thesis_dict.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line or line.startswith("#"):
                continue
            ps = line.split("\t")
            if len(ps) < 4:
                continue
            hk, py, ipa, gloss = ps[0].strip(), ps[1].strip(), ps[2].strip(), ps[3].strip()
            note = ps[4].strip() if len(ps) >= 5 else ""
            blob = f"{hk} {py} {gloss} {note}".lower()
            if q in blob:
                hits.append(f"{hk}\t{py}\t{gloss}" + (f" ({note})" if note else ""))
    print(f"词表命中 '{query}' ({len(hits)} 条，展示前 {min(limit, len(hits))} 条):")
    for h in hits[:limit]:
        print("  ", h)


def cmd_examples(sent: str, qlora_dir: Path, blind_path: Path, top_k: int):
    blind = set()
    if blind_path.exists():
        for line in blind_path.read_text(encoding="utf-8").splitlines():
            ps = line.split("\t")
            if len(ps) >= 2:
                blind.add(ps[1].strip())

    def grams(s: str) -> set[str]:
        c = "".join(CJK_RE.findall(s))
        g = set(c)
        for i in range(len(c) - 1):
            g.add(c[i : i + 2])
        return g

    qg = grams(sent)
    rows = []
    seen = set()
    p459 = qlora_dir / "grammar_459_parsed.jsonl"
    if p459.exists():
        for line in p459.read_text(encoding="utf-8").splitlines():
            obj = json.loads(line)
            zh, hk = obj.get("zh", "").strip(), obj.get("hk", "").strip()
            if zh and hk and "□" not in hk and hk not in blind and hk not in seen:
                seen.add(hk)
                eg = grams(zh)
                sc = len(qg & eg) / max(1.0, len(qg | eg))
                rows.append((sc, zh, hk))
    rows.sort(key=lambda x: -x[0])
    print(f"检索到最相关真实高峰客语例句 (Top {top_k}):")
    for sc, zh, hk in rows[:top_k]:
        print(f"  - 普通话：{zh}\n    高峰客语：{hk}")


def main():
    ap = argparse.ArgumentParser(description="Gaofeng Hakka local linguistic lookup CLI for agents")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p1 = sub.add_parser("pron", help="Annotate Hakka text with hakka.dict.yaml Gaofeng readings + OOV")
    p1.add_argument("text")

    p2 = sub.add_parser("homophones", help="List characters for a Gaofeng syllable (e.g. kuk, nong, nem)")
    p2.add_argument("syllable")
    p2.add_argument("--limit", type=int, default=80)

    p3 = sub.add_parser("vocab", help="Search thesis vocabulary (Mandarin gloss / Hakka / pinyin)")
    p3.add_argument("query")
    p3.add_argument("--limit", type=int, default=20)

    p4 = sub.add_parser("examples", help="Retrieve Top-K authentic thesis parallel examples")
    p4.add_argument("sentence")
    p4.add_argument("--top-k", type=int, default=6)

    args = ap.parse_args()
    if args.cmd == "pron":
        cmd_pron(args.text, DEFAULT_DICT)
    elif args.cmd == "homophones":
        cmd_homophones(args.syllable, DEFAULT_DICT, args.limit)
    elif args.cmd == "vocab":
        cmd_vocab(args.query, DEFAULT_THESIS_DICT, args.limit)
    elif args.cmd == "examples":
        cmd_examples(args.sentence, DEFAULT_QLORA_DIR, DEFAULT_BLIND, args.top_k)


if __name__ == "__main__":
    main()
