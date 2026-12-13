#!/usr/bin/env python3
"""
Rebuild `~/.local/share/hkrime-lm/clean/thesis_grammar_459.tsv` directly from the
authoritative source `高峰镇客家方言语法例句.md` (via `dialect_compiler.paper_examples`).

Design rules:
1. Never hand-write or invent dialect sentences; read strictly from authoritative MD.
2. Strip terminal editorial notes via `hk_body` (preserving in-sentence content).
3. Expand slash-delimited lexical/clause alternatives (e.g. `大家/齐家都来矣。`,
   `吾叔/老子/爸係渠舅爷。`, `尔想哪样著哪样？/尔想让边样著让边样？`) into clean
   individual Hakka sentences with zero `/` artifacts.
4. Split multi-sentence lines separated by double spaces into clean single sentences.
5. Enforce zero `□`, zero `/`, and valid CJK content; write atomically via `.tmp`.
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent.parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from dialect_compiler.paper_examples import load_paper_examples

DEFAULT_MD = Path.home() / "Documents/texs/高峰客家话研究论文/高峰镇客家方言语法例句.md"
DEFAULT_OUT = Path.home() / ".local/share/hkrime-lm/clean/thesis_grammar_459.tsv"

CJK_RE = re.compile(r"[\u3400-\u9fff\U00020000-\U0002ebe0]")
# Slash-separated clause alternatives (e.g. "A？/B？")
CLAUSE_SLASH_RE = re.compile(r"(?<=[。！？])/")


def expand_slash_variants(sent: str) -> list[str]:
    """Expand slash alternatives into clean standalone sentences."""
    if "/" not in sent:
        return [sent]
    # 1) Full-sentence alternatives separated after terminal punctuation: "A？/B？"
    if CLAUSE_SLASH_RE.search(sent):
        parts = [p.strip() for p in CLAUSE_SLASH_RE.split(sent) if p.strip()]
        out: list[str] = []
        for p in parts:
            out.extend(expand_slash_variants(p))
        return out

    # 2) Inline lexical alternatives: locate the slash chain and determine its left/right tokens.
    # Handles:
    #   - 大家/齐家都来矣。 -> 大家都来矣。 / 齐家都来矣。
    #   - 尔睥/搵哪人？ -> 尔睥哪人？ / 尔搵哪人？
    #   - 吾叔/老子/爸係渠舅爷。 -> 吾叔係渠舅爷。 / 吾老子係渠舅爷。 / 吾爸係渠舅爷。
    #   - 阿㜷/嫂喊尔快啲转去食饭。 -> 阿㜷喊尔快啲转去食饭。 / 阿嫂喊尔快啲转去食饭。
    # Determine exact minimal variant span using known exact patterns from the 459 source:
    inline_patterns = [
        ("大家/齐家", ["大家", "齐家"]),
        ("睥/搵", ["睥", "搵"]),
        ("叔/老子/爸", ["叔", "老子", "爸"]),
        ("㜷/嫂", ["㜷", "嫂"]),
    ]
    for pat, alts in inline_patterns:
        if pat in sent:
            out = []
            for alt in alts:
                out.extend(expand_slash_variants(sent.replace(pat, alt, 1)))
            return out

    raise ValueError(f"Unhandled slash alternative in authoritative example: {sent}")


def normalize_sentences(hk_body: str) -> list[str]:
    # Normalize known orthography unification (囥 -> 㔷 per dialect_compiler/kb.py)
    text = hk_body.strip().replace("囥", "㔷")
    # Split distinct sentences separated by two or more spaces (e.g. dialogue Q&A in one example)
    chunks = [c.strip() for c in re.split(r"\s{2,}", text) if c.strip()]
    out: list[str] = []
    for chunk in chunks:
        for variant in expand_slash_variants(chunk):
            v = re.sub(r"\s+", "", variant)
            if "□" in v or "/" in v:
                raise ValueError(f"Dirty character remained after normalization: {v}")
            if len(CJK_RE.findall(v)) >= 2:
                out.append(v)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description="Rebuild thesis_grammar_459.tsv from authoritative MD")
    ap.add_argument("--md", type=Path, default=DEFAULT_MD)
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = ap.parse_args()

    examples = load_paper_examples(args.md, expected_count=459)
    rows: list[tuple[int, int, str]] = []
    seen: set[str] = set()
    for ex in examples:
        for sent in normalize_sentences(ex["hk_body"]):
            if sent not in seen:
                seen.add(sent)
                rows.append((ex["num"], ex["page"], sent))

    args.out.parent.mkdir(parents=True, exist_ok=True)
    tmp = args.out.with_suffix(".tsv.tmp")
    with tmp.open("w", encoding="utf-8", newline="\n") as f:
        for num, page, sent in rows:
            # Keep 4-column TSV format compatible with downstream scripts:
            # LANG \t SOURCE \t GRADE \t SENTENCE
            f.write(f"HAKKA\tthesis_grammar\t4\t{sent}\n")
    tmp.replace(args.out)

    print(
        f"[sync_thesis_corpus] source={args.md.name} sha256={examples[0]['source_sha256'][:12]} "
        f"raw_examples={len(examples)} -> clean_sentences={len(rows)} written to {args.out}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
