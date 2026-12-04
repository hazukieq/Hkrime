#!/usr/bin/env python3
"""
Build a large-scale (~300M+ CJK chars) cleaned modern Chinese sentence corpus
from LCCC (spoken dialogue), Fineweb-Edu-Chinese-V2.1 (lifestyle/web/Q&A),
and zhwiki (encyclopedia), plus a unified 9,000-char bilingual vocabulary
covering both modern Chinese and Gaofeng Hakka.

Outputs (outside git, in ~/.local/share/hkrime-lm/massive/):
  - modern_corpus.txt         (one cleaned sentence per line, shared by CharGRU & KenLM)
  - vocab_medium.json         (9,000-char vocab guaranteeing Hakka + modern coverage)
  - pretrain_tokens.u16       (uint16 flat token stream for fast GPU pretraining)
  - stats.json                (exact line/char counts per source)
"""
from __future__ import annotations

import argparse
import gzip
import json
import random
import re
import time
from collections import Counter
from pathlib import Path

import numpy as np
import pyarrow.parquet as pq

PAD_ID = 0
UNK_ID = 1
ZH_ID = 2
HAKKA_ID = 3
EOS_ID = 4
SPECIAL_TOKENS = ["<PAD>", "<UNK>", "<ZH>", "<HAKKA>", "<EOS>"]

SPLIT_RE = re.compile(r"[。！？!?；;\r\n]+")
CJK_RE = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
CLEAN_RE = re.compile(r"[^\u4e00-\u9fff\u3400-\u4dbf，,、：:]")


def extract_sentences(text: str, min_cjk: int = 4, max_len: int = 96):
    for seg in SPLIT_RE.split(text):
        seg = seg.strip()
        if len(seg) < min_cjk:
            continue
        # Remove URLs, spaces, control chars; keep CJK + basic intra-clause punctuation
        cleaned = CLEAN_RE.sub("", seg).strip("，,、：:")
        if len(cleaned) < min_cjk or len(cleaned) > max_len:
            continue
        cjk_n = len(CJK_RE.findall(cleaned))
        if cjk_n < min_cjk or cjk_n < len(cleaned) * 0.75:
            continue
        yield cleaned


def iter_lccc(path: Path, max_chars: int):
    chars = 0
    if not path.exists():
        return
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rt", encoding="utf-8", errors="ignore") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except Exception:
                continue
            utts = obj if isinstance(obj, list) else obj.get("dialog", obj.get("utterances", []))
            if not isinstance(utts, list):
                continue
            for u in utts:
                if not isinstance(u, str):
                    continue
                u = u.replace(" ", "")
                for s in extract_sentences(u, min_cjk=3, max_len=64):
                    yield s
                    chars += len(s)
                    if chars >= max_chars:
                        return


def iter_parquet(paths: list[Path], max_chars: int):
    chars = 0
    for p in paths:
        if not p.exists():
            continue
        pf = pq.ParquetFile(p)
        for rg in range(pf.num_row_groups):
            tbl = pf.read_row_group(rg, columns=["text"])
            for txt in tbl["text"].to_pylist():
                if not txt:
                    continue
                for s in extract_sentences(txt, min_cjk=5, max_len=80):
                    yield s
                    chars += len(s)
                    if chars >= max_chars:
                        return


def iter_wiki(path: Path, max_chars: int):
    chars = 0
    if not path.exists():
        return
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        # Handle JSON array or JSONL
        head = f.read(16).lstrip()
        f.seek(0)
        if head.startswith("["):
            data = json.load(f)
            for item in data:
                txt = item.get("completion", "") if isinstance(item, dict) else str(item)
                for s in extract_sentences(txt, min_cjk=6, max_len=80):
                    yield s
                    chars += len(s)
                    if chars >= max_chars:
                        return
        else:
            for line in f:
                try:
                    item = json.loads(line)
                    txt = item.get("completion", item.get("text", ""))
                except Exception:
                    continue
                for s in extract_sentences(txt, min_cjk=6, max_len=80):
                    yield s
                    chars += len(s)
                    if chars >= max_chars:
                        return


def collect_hakka_chars(assets_dir: Path, extra_files: list[Path]) -> set[str]:
    chars: set[str] = set()
    for fn in ["hakka_zon.dict.yaml"]:
        p = assets_dir / fn
        if p.exists():
            in_body = False
            for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
                if not in_body:
                    if line.strip() == "...":
                        in_body = True
                    continue
                if not line or line.startswith("#"):
                    continue
                w = line.split("\t")[0]
                for ch in w:
                    if CJK_RE.match(ch):
                        chars.add(ch)
    for ep in extra_files:
        if ep.exists():
            for ch in ep.read_text(encoding="utf-8", errors="ignore"):
                if CJK_RE.match(ch):
                    chars.add(ch)
    return chars


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm/public/massive")
    ap.add_argument("--fallback-lccc", type=Path, default=Path.home() / ".local/share/hkrime-lm/public/lccc_slice.jsonl.gz")
    ap.add_argument("--assets-dir", type=Path, default=Path("/home/hazukie/projects/common/trime-workspace/hkrime/app/src/main/assets/rime"))
    ap.add_argument("--out-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive")
    ap.add_argument("--lccc-chars", type=int, default=120_000_000)
    ap.add_argument("--fineweb23-chars", type=int, default=120_000_000)
    ap.add_argument("--fineweb34-chars", type=int, default=100_000_000)
    ap.add_argument("--wiki-chars", type=int, default=60_000_000)
    ap.add_argument("--vocab-size", type=int, default=9000)
    args = ap.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    corpus_txt = args.out_dir / "modern_corpus.txt"
    t0 = time.time()

    char_counts: Counter[str] = Counter()
    stats: dict[str, dict[str, int]] = {}

    lccc_path = args.raw_dir / "lccc_base_train.jsonl.gz"
    if not lccc_path.exists() or lccc_path.stat().st_size < 20_000_000:
        lccc_path = args.fallback_lccc

    fw23 = sorted(args.raw_dir.glob("fineweb_23_*.parquet"))
    fw34 = sorted(args.raw_dir.glob("fineweb_34_*.parquet"))
    wiki_path = args.raw_dir / "wikipedia-cn-20230720-filtered.json"

    sources = [
        ("lccc", iter_lccc(lccc_path, args.lccc_chars)),
        ("fineweb_23", iter_parquet(fw23, args.fineweb23_chars)),
        ("fineweb_34", iter_parquet(fw34, args.fineweb34_chars)),
        ("zhwiki", iter_wiki(wiki_path, args.wiki_chars)),
    ]

    total_lines = 0
    total_chars = 0
    with corpus_txt.open("w", encoding="utf-8") as fout:
        for name, it in sources:
            n_lines = 0
            n_chars = 0
            for s in it:
                fout.write(s + "\n")
                char_counts.update(s)
                n_lines += 1
                n_chars += len(s)
            stats[name] = {"lines": n_lines, "chars": n_chars}
            total_lines += n_lines
            total_chars += n_chars
            print(f"[{name:10s}] {n_lines:9,d} lines, {n_chars/1e6:6.1f}M chars ({time.time()-t0:.1f}s)", flush=True)

    # Build 9,000-char bilingual vocabulary:
    # 1) Special tokens
    # 2) Guaranteed Gaofeng Hakka chars (hakka_zon + thesis grammar + qzone)
    # 3) Top modern Chinese chars by frequency up to vocab_size
    lm_clean = Path.home() / ".local/share/hkrime-lm/clean"
    hakka_chars = collect_hakka_chars(
        args.assets_dir,
        [lm_clean / "thesis_grammar_459.tsv", lm_clean / "qzone_hakka.tsv", lm_clean / "train.tsv"],
    )
    vocab: dict[str, int] = {tok: i for i, tok in enumerate(SPECIAL_TOKENS)}
    # First add top 6500 modern chars, then ensure all Hakka chars (up to 9000), then fill remainder with modern chars
    for ch, _ in char_counts.most_common(6500):
        if ch not in vocab:
            vocab[ch] = len(vocab)
    for ch in sorted(hakka_chars, key=lambda c: -char_counts.get(c, 0)):
        if len(vocab) >= args.vocab_size:
            break
        if ch not in vocab:
            vocab[ch] = len(vocab)
    for ch, _ in char_counts.most_common(args.vocab_size * 2):
        if len(vocab) >= args.vocab_size:
            break
        if ch not in vocab:
            vocab[ch] = len(vocab)

    vocab_path = args.out_dir / "vocab_medium.json"
    vocab_path.write_text(json.dumps(vocab, ensure_ascii=False), encoding="utf-8")
    print(f"[vocab] {len(vocab)} tokens (hakka_set={len(hakka_chars)}) -> {vocab_path}", flush=True)

    # Encode modern_corpus.txt into flat uint16 stream (chunk-shuffled by blocks of 100k lines)
    tok_path = args.out_dir / "pretrain_tokens.u16"
    rng = random.Random(42)
    buf_lines: list[str] = []
    total_toks = 0
    with corpus_txt.open("r", encoding="utf-8") as fin, tok_path.open("wb") as fbin:
        for line in fin:
            buf_lines.append(line.rstrip("\n"))
            if len(buf_lines) >= 200_000:
                rng.shuffle(buf_lines)
                arr = []
                for s in buf_lines:
                    arr.append(ZH_ID)
                    for ch in s:
                        arr.append(vocab.get(ch, UNK_ID))
                    arr.append(EOS_ID)
                np.asarray(arr, dtype=np.uint16).tofile(fbin)
                total_toks += len(arr)
                buf_lines.clear()
        if buf_lines:
            rng.shuffle(buf_lines)
            arr = []
            for s in buf_lines:
                arr.append(ZH_ID)
                for ch in s:
                    arr.append(vocab.get(ch, UNK_ID))
                arr.append(EOS_ID)
            np.asarray(arr, dtype=np.uint16).tofile(fbin)
            total_toks += len(arr)

    stats["total"] = {"lines": total_lines, "chars": total_chars, "tokens": total_toks, "vocab": len(vocab)}
    (args.out_dir / "stats.json").write_text(json.dumps(stats, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"[done] total={total_lines:,} lines, {total_chars/1e6:.1f}M chars, {total_toks/1e6:.1f}M tokens ({time.time()-t0:.1f}s)")


if __name__ == "__main__":
    main()
