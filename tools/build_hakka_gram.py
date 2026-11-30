#!/usr/bin/env python3
"""
Build a hybrid Chinese-grammar + Hakka-first librime-octagram language model
(`hakka-zh-hans.gram`) combining:
  1. 50% Spoken Chinese dialogue corpus (e.g. LCCC)
  2. 50% Written Chinese news/web/encyclopedia corpora (e.g. CLUECorpus, zhwiki)
  3. Hakka dictionaries (`hakka.dict.yaml`, `hakka_zon.dict.yaml`)
  4. Real user data (`hakka.userdb` exports + `hakka.bigram.tsv`)

Privacy note:
  - Raw userdb exports & corpora stay in /tmp and are NEVER committed.
  - Only pure-CJK 2..5-char statistical collocations (+ sentence-end `$` markers)
    are emitted into the compiled `.gram` binary.
"""

from __future__ import annotations

import argparse
import json
import math
import re
import subprocess
import sys
import zlib
from collections import Counter, defaultdict
from pathlib import Path

CJK_RE = re.compile(r"^[\u3400-\u9fff]+$")
SPLIT_RE = re.compile(r"[^\u3400-\u9fff]+")
WIKI_COMPLETION_RE = re.compile(r'"completion"\s*:\s*"((?:[^"\\]|\\.)*)"')


def is_pure_cjk(text: str) -> bool:
    return bool(text) and bool(CJK_RE.match(text))


def load_jieba_with_hakka_vocab(assets: Path):
    import jieba  # type: ignore

    jieba.initialize()
    added = 0
    for dict_name in ("hakka.dict.yaml", "hakka_zon.dict.yaml"):
        p = assets / dict_name
        if not p.is_file():
            continue
        in_body = False
        with p.open("r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                s = line.strip()
                if not in_body:
                    if s == "...":
                        in_body = True
                    continue
                if not s or s.startswith("#"):
                    continue
                word = line.split("\t", 1)[0].strip()
                if 2 <= len(word) <= 4 and is_pure_cjk(word):
                    jieba.add_word(word)
                    added += 1
    print(f"[jieba] loaded {added} Hakka vocab words")
    return jieba


def emit_sentence_tokens(tokens: list[str], counts: Counter[str], max_len: int = 5) -> int:
    """Emit cross-word 2-gram, 3-gram, boundary pairs, and rear `$` markers."""
    n = len(tokens)
    if n < 2:
        return 0
    emitted = 0
    for i in range(n - 1):
        w1 = tokens[i]
        w2 = tokens[i + 1]
        j2 = w1 + w2
        if 2 <= len(j2) <= max_len:
            counts[j2] += 1.0
            emitted += 1
        # Boundary suffix+prefix for Octagram multi-length lookup
        if len(w1) >= 2 and 2 <= 1 + len(w2) <= max_len:
            counts[w1[-1] + w2] += 0.35
        if i + 2 < n:
            w3 = tokens[i + 2]
            j3 = j2 + w3
            if 3 <= len(j3) <= max_len:
                counts[j3] += 1.25
                emitted += 1
    # Rear sentence-end markers ($)
    last = tokens[-1]
    if 1 <= len(last) <= 3:
        counts[last + "$"] += 0.55
    if n >= 2:
        tail2 = tokens[-2] + tokens[-1]
        if 2 <= len(tail2) <= 4:
            counts[tail2 + "$"] += 0.65
    return emitted


def process_lccc_gz(path: Path, counts: Counter[str], max_chars: int) -> tuple[int, int]:
    """Stream-decompress a (possibly partial) .jsonl.gz LCCC dialogue slice."""
    if not path.is_file():
        return 0, 0
    dec = zlib.decompressobj(16 + zlib.MAX_WBITS)
    buf = ""
    sentences = 0
    total_chars = 0
    with path.open("rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            try:
                text = dec.decompress(chunk).decode("utf-8", errors="ignore")
            except zlib.error:
                break
            buf += text
            lines = buf.split("\n")
            buf = lines.pop()
            for line in lines:
                line = line.strip()
                if not line.startswith("["):
                    continue
                try:
                    turns = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if not isinstance(turns, list):
                    continue
                for turn in turns:
                    if not isinstance(turn, str):
                        continue
                    # LCCC turns are already space-segmented; split clauses on punctuation
                    cur_tokens: list[str] = []
                    for raw_tok in turn.split():
                        if is_pure_cjk(raw_tok):
                            cur_tokens.append(raw_tok)
                        else:
                            if len(cur_tokens) >= 2:
                                emit_sentence_tokens(cur_tokens, counts)
                                sentences += 1
                                total_chars += sum(len(t) for t in cur_tokens)
                            cur_tokens = []
                    if len(cur_tokens) >= 2:
                        emit_sentence_tokens(cur_tokens, counts)
                        sentences += 1
                        total_chars += sum(len(t) for t in cur_tokens)
                    if max_chars > 0 and total_chars >= max_chars:
                        return sentences, total_chars
    return sentences, total_chars


def process_plain_text(path: Path, jieba, counts: Counter[str], max_chars: int) -> tuple[int, int]:
    """Process plain UTF-8 text (e.g. CLUECorpusSmall) into segmented clauses."""
    if not path.is_file():
        return 0, 0
    sentences = 0
    total_chars = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            for clause in SPLIT_RE.split(line):
                clen = len(clause)
                if clen < 3 or clen > 45:
                    continue
                tokens = [t for t in jieba.cut(clause, HMM=True) if is_pure_cjk(t)]
                if len(tokens) >= 2:
                    emit_sentence_tokens(tokens, counts)
                    sentences += 1
                    total_chars += clen
                    if max_chars > 0 and total_chars >= max_chars:
                        return sentences, total_chars
    return sentences, total_chars


def process_wiki_json(path: Path, jieba, counts: Counter[str], max_chars: int) -> tuple[int, int]:
    """Extract 'completion' strings from (possibly truncated) wikipedia JSON."""
    if not path.is_file():
        return 0, 0
    raw = path.read_text(encoding="utf-8", errors="ignore")
    sentences = 0
    total_chars = 0
    for m in WIKI_COMPLETION_RE.finditer(raw):
        try:
            text = json.loads('"' + m.group(1) + '"')
        except json.JSONDecodeError:
            continue
        for clause in SPLIT_RE.split(text):
            clen = len(clause)
            if clen < 3 or clen > 45:
                continue
            tokens = [t for t in jieba.cut(clause, HMM=True) if is_pure_cjk(t)]
            if len(tokens) >= 2:
                emit_sentence_tokens(tokens, counts)
                sentences += 1
                total_chars += clen
                if max_chars > 0 and total_chars >= max_chars:
                    return sentences, total_chars
    return sentences, total_chars


def add_phrase_ngrams(
    scores: dict[str, float],
    text: str,
    base_weight: float,
    include_rear: bool = True,
    max_len: int = 5,
) -> None:
    if not is_pure_cjk(text):
        return
    n = len(text)
    if n < 2 or n > 16:
        return
    if 2 <= n <= max_len:
        scores[text] += base_weight
    if n >= 3:
        for win in (4, 3, 2):
            if win >= n:
                continue
            scale = 0.65 if win >= 3 else 0.35
            for i in range(0, n - win + 1):
                scores[text[i : i + win]] += base_weight * scale
    if include_rear and n >= 2:
        scores[text[-2:] + "$"] += base_weight * 0.4


def load_userdb_export(path: Path, scores: dict[str, float], multiplier: float) -> int:
    if not path.is_file():
        return 0
    count = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            if not line or line.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            word = parts[0].strip()
            meta = parts[2].strip()
            if meta.isdigit():
                c = int(meta)
            else:
                m = re.search(r"c=(\d+)", meta)
                c = int(m.group(1)) if m else 0
            if c <= 0 or not is_pure_cjk(word) or len(word) < 2:
                continue
            w = multiplier * (1.0 + math.log1p(c) * 2.5)
            add_phrase_ngrams(scores, word, w, include_rear=True)
            count += 1
    return count


def load_personal_sentences_tsv(
    path: Path,
    jieba,
    scores: dict[str, float],
    multiplier: float,
) -> int:
    """Load `<timestamp>\\t<schema>\\t<sentence>` recorded by SentenceCorpusRecorder."""
    if not path.is_file():
        return 0
    counts: Counter[str] = Counter()
    sent_count = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            s = line.strip()
            if not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            sentence = parts[2].strip() if len(parts) >= 3 else parts[-1].strip()
            for clause in SPLIT_RE.split(sentence):
                if len(clause) < 2 or len(clause) > 60:
                    continue
                tokens = [t for t in jieba.cut(clause, HMM=True) if is_pure_cjk(t)]
                if len(tokens) >= 2:
                    emit_sentence_tokens(tokens, counts)
                    sent_count += 1
    for k, c in counts.items():
        scores[k] += multiplier * (1.0 + math.log1p(c) * 3.0)
    return sent_count


def load_bigram_tsv(path: Path, scores: dict[str, float], multiplier: float) -> int:
    if not path.is_file():
        return 0
    count = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            if not line or line.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            prev_w, next_w = parts[0].strip(), parts[1].strip()
            try:
                c = float(parts[2])
            except ValueError:
                continue
            if c <= 0 or prev_w == "^":
                continue
            joined = prev_w + next_w
            if is_pure_cjk(joined) and 2 <= len(joined) <= 8:
                w = multiplier * (1.0 + math.log1p(c) * 3.0)
                add_phrase_ngrams(scores, joined, w, include_rear=True)
                count += 1
    return count


def load_rime_dict(
    path: Path,
    scores: dict[str, float],
    min_freq: int,
    base_scale: float,
    max_entries: int | None = None,
) -> int:
    if not path.is_file():
        return 0
    in_body = False
    collected: list[tuple[str, int]] = []
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            s = line.strip()
            if not in_body:
                if s == "...":
                    in_body = True
                continue
            if not s or s.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            word = parts[0].strip()
            if not is_pure_cjk(word) or len(word) < 2 or len(word) > 8:
                continue
            freq = 1
            for p in parts[1:]:
                p = p.strip()
                if p.isdigit():
                    freq = int(p)
                    break
            if freq < min_freq:
                continue
            collected.append((word, freq))
    if max_entries is not None and len(collected) > max_entries:
        collected.sort(key=lambda x: x[1], reverse=True)
        collected = collected[:max_entries]
    for word, freq in collected:
        w = base_scale * (1.0 + math.log1p(freq) * 0.35)
        add_phrase_ngrams(scores, word, w, include_rear=False)
    return len(collected)


def main() -> int:
    ap = argparse.ArgumentParser(description="Build hybrid Chinese+Hakka hakka-zh-hans.gram")
    ap.add_argument("--build-grammar", required=True, help="Path to build_grammar binary")
    ap.add_argument("--assets-dir", required=True, help="Path to hkrime/app/src/main/assets/rime")
    ap.add_argument("--lccc-gz", default="", help="Spoken corpus: LCCC .jsonl.gz slice")
    ap.add_argument("--clue-txt", default="", help="Written corpus: CLUE plain text slice")
    ap.add_argument("--wiki-json", default="", help="Written corpus: zhwiki JSON slice")
    ap.add_argument("--max-chars-per-side", type=int, default=18_000_000, help="Char cap per side (spoken / written)")
    ap.add_argument("--corpus-cap", type=float, default=12000.0, help="Max weight cap for open corpus layer (lower = personal-first)")
    ap.add_argument("--userdb-txt", action="append", default=[], help="Exported userdb .txt files")
    ap.add_argument("--bigram-tsv", action="append", default=[], help="User bigram .tsv files")
    ap.add_argument("--personal-sentences", action="append", default=[], help="Personal corpus/sentences.tsv files")
    ap.add_argument("--extra-dict", action="append", default=[], help="Extra Rime .dict.yaml files (optional :weight suffix)")
    ap.add_argument("--lang", default="hakka-zh-hans", help="Output language name")
    ap.add_argument("--out-dir", required=True, help="Directory to write <lang>.gram")
    ap.add_argument("--max-grams", type=int, default=2000000, help="Max collocations (2 million is about 13 MB)")
    ap.add_argument("--inspect-gram", action="append", default=[], help="Report a collocation's score and frequency rank")
    args = ap.parse_args()

    assets = Path(args.assets_dir)
    spoken_counts: Counter[str] = Counter()
    written_counts: Counter[str] = Counter()

    if args.lccc_gz:
        s_sent, s_chars = process_lccc_gz(Path(args.lccc_gz), spoken_counts, args.max_chars_per_side)
        print(f"[spoken/LCCC] {s_sent:,} clauses, {s_chars:,} CJK chars, {len(spoken_counts):,} raw grams")

    jieba = None
    if args.clue_txt or args.wiki_json or args.personal_sentences:
        jieba = load_jieba_with_hakka_vocab(assets)
    if args.clue_txt or args.wiki_json:
        clue_cap = int(args.max_chars_per_side * 0.65)
        wiki_cap = args.max_chars_per_side - clue_cap
        if args.clue_txt:
            w1_sent, w1_chars = process_plain_text(Path(args.clue_txt), jieba, written_counts, clue_cap)
            print(f"[written/CLUE] {w1_sent:,} clauses, {w1_chars:,} CJK chars")
        if args.wiki_json:
            w2_sent, w2_chars = process_wiki_json(Path(args.wiki_json), jieba, written_counts, wiki_cap)
            print(f"[written/WIKI] {w2_sent:,} clauses, {w2_chars:,} CJK chars")
        print(f"[written/total] {len(written_counts):,} raw grams")

    # A witnessed 3..5-character collocation is useful even when it occurs once.
    # Short fragments still require repetition; rear markers are not transitions.
    def keep_collocation(k: str, v: float) -> bool:
        return v >= 2.0 or (not k.endswith("$") and len(k) >= 3 and v >= 1.0)

    spoken_pruned = {k: v for k, v in spoken_counts.items() if keep_collocation(k, v)}
    written_pruned = {k: v for k, v in written_counts.items() if keep_collocation(k, v)}
    spoken_sum = sum(spoken_pruned.values()) or 1.0
    written_sum = sum(written_pruned.values()) or 1.0

    # Normalize 50% spoken + 50% written so total corpus mass is balanced,
    # with max corpus weight capped around ~40,000 so ln(w) - 12 stays strictly negative (< -1.4).
    corpus_scores: dict[str, float] = defaultdict(float)
    target_side_mass = 50_000_000.0
    s_scale = target_side_mass / spoken_sum
    w_scale = target_side_mass / written_sum
    for k, v in spoken_pruned.items():
        corpus_scores[k] += v * s_scale
    for k, v in written_pruned.items():
        corpus_scores[k] += v * w_scale

    # Compress extreme top frequencies smoothly into [1.5, corpus_cap]
    if corpus_scores:
        max_raw = max(corpus_scores.values())
        cap = args.corpus_cap
        for k in list(corpus_scores.keys()):
            v = corpus_scores[k]
            # Power 0.85 preserves relative frequency ranking while keeping tail above 1.5
            norm_v = 2.0 + (cap - 2.0) * ((v / max_raw) ** 0.85)
            # Do not erase observed rare contexts during frequency normalization.
            corpus_scores[k] = norm_v
    print(f"[corpus merged 50/50] {len(corpus_scores):,} grams")

    # Layer 2: Hakka + Personal Data (protected & boosted so Hakka grammar isn't drowned)
    hakka_scores: dict[str, float] = defaultdict(float)
    for u in args.userdb_txt:
        n = load_userdb_export(Path(u), hakka_scores, multiplier=22.0)
        print(f"[userdb] {u}: {n:,} phrases")
    for b in args.bigram_tsv:
        n = load_bigram_tsv(Path(b), hakka_scores, multiplier=45.0)
        print(f"[bigram] {b}: {n:,} transitions")
    for ps in args.personal_sentences:
        n = load_personal_sentences_tsv(Path(ps), jieba, hakka_scores, multiplier=60.0)
        print(f"[personal-sentences] {ps}: {n:,} clauses")

    n_hakka = load_rime_dict(assets / "hakka.dict.yaml", hakka_scores, min_freq=1, base_scale=10.0)
    n_zon = load_rime_dict(assets / "hakka_zon.dict.yaml", hakka_scores, min_freq=1, base_scale=14.0)
    for spec in args.extra_dict:
        if ":" in spec and not Path(spec).is_file():
            p_str, w_str = spec.rsplit(":", 1)
            extra_w = float(w_str)
        else:
            p_str, extra_w = spec, 6.0
        n_ex = load_rime_dict(Path(p_str), hakka_scores, min_freq=1, base_scale=extra_w)
        print(f"[extra-dict] {p_str} (w={extra_w}): {n_ex:,} phrases")
    print(f"[dicts] hakka={n_hakka:,}, hakka_zon={n_zon:,}, hakka_grams={len(hakka_scores):,}")

    # Merge corpus + Hakka (cap final weight at 55,000 so ln(55000)-12 = -1.08 < 0)
    merged: dict[str, float] = dict(corpus_scores)
    for k, hv in hakka_scores.items():
        merged[k] = min(55000.0, merged.get(k, 0.0) + min(30000.0, hv))
    for key in args.inspect_gram:
        value = merged.get(key)
        rank = 1 + sum(v > value for v in merged.values()) if value is not None else None
        print(f"[inspect] {key}: score={value}, rank={rank}")

    # Guarantee all strong Hakka/personal grams survive truncation, then fill remaining budget with top corpus grams
    hakka_keep = {k for k, hv in hakka_scores.items() if hv >= 12.0}
    items = [(k, v) for k, v in merged.items() if v >= 2.0]
    items.sort(key=lambda kv: (0 if kv[0] in hakka_keep else 1, -kv[1], kv[0]))
    if len(items) > args.max_grams:
        # Keep hakka_keep (up to 25% of budget) + top overall by score
        must_keep = [kv for kv in items if kv[0] in hakka_keep][: args.max_grams // 4]
        must_keys = {k for k, _ in must_keep}
        rest = [kv for kv in items if kv[0] not in must_keys]
        rest.sort(key=lambda kv: (-kv[1], kv[0]))
        items = must_keep + rest[: args.max_grams - len(must_keep)]

    # Sort by descending weight for readability; build_grammar sorts keys internally if needed
    items.sort(key=lambda kv: (-kv[1], kv[0]))
    print(f"[final] {len(items):,} collocations (top 20): {[(k, round(v, 1)) for k, v in items[:20]]}")

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    payload = "".join(f"{k}\t{v:.4f}\n" for k, v in items)

    proc = subprocess.run(
        [str(Path(args.build_grammar).resolve()), args.lang],
        input=payload,
        text=True,
        cwd=str(out_dir),
        capture_output=True,
    )
    if proc.returncode != 0:
        sys.stderr.write(proc.stderr)
        return proc.returncode

    gram_path = out_dir / f"{args.lang}.gram"
    size_mb = gram_path.stat().st_size / (1024.0 * 1024.0)
    print(f"[done] built {gram_path} ({size_mb:.2f} MB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
