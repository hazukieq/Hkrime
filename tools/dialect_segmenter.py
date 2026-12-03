#!/usr/bin/env python3
"""
Dialect Functional-Slot Grammar Segmenter & Corpus Training Tool (`dialect_segmenter.py`).

A deterministic, data-driven segmentation and corpus-preparation pipeline for Chinese
dialects (Hakka, Cantonese, Minnan, Wu, etc.) and dual-register corpora. All linguistic
rules live in external YAML/JSON dialect profiles (e.g. `tools/profiles/hakka_gaofeng.yaml`)
and optional Rime `.dict.yaml` lexicons — zero dialect hardcoding in the core engine.

Subcommands:
  cut       Segment raw text / Markdown / directory into tokens (txt / tsv / jsonl)
  ngrams    Extract n-gram collocation counts for `.gram` / octagram training
  discover  Mine high-PMI candidate dialect compounds (OOV phrases) from corpus
  eval      Run golden regression cases + lossless round-trip invariant checks
  stats     Inspect corpus coverage, token-length distribution, and slot breakdown
"""

from __future__ import annotations

import argparse
import collections
import json
import math
import os
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable, Iterator, Sequence

# Full CJK Unified Ideographs + Extension A..G + Compatibility Ideographs
CJK_RUN_RE = re.compile(r"[\u3400-\u9fff\uf900-\ufaff\U00020000-\U000323af]+")

# Markdown cleanup patterns
_FRONTMATTER_RE = re.compile(r"\A---\s*\n.*?\n---\s*\n", re.DOTALL)
_FENCED_CODE_RE = re.compile(r"```.*?```", re.DOTALL)
_INLINE_CODE_RE = re.compile(r"`[^`]*`")
_MD_IMAGE_RE = re.compile(r"!\[[^\]]*\]\([^)]*\)")
_MD_LINK_RE = re.compile(r"\[([^\]]+)\]\([^)]*\)")
_URL_RE = re.compile(r"https?://\S+")

DEFAULT_PROFILE_PATH = Path(__file__).resolve().parent / "profiles" / "hakka_gaofeng.yaml"


@dataclass(frozen=True)
class Token:
    text: str
    tag: str  # "frozen" | "protected" | "slot:<category>" | "content"


@dataclass
class DialectProfile:
    dialect_id: str
    name: str = ""
    version: str = "1.0"
    frozen_compounds: frozenset[str] = frozenset()
    protected_words: frozenset[str] = frozenset()
    functional_slots: dict[str, frozenset[str]] = field(default_factory=dict)
    golden_cases: list[tuple[str, list[str]]] = field(default_factory=list)

    @property
    def all_slot_chars(self) -> frozenset[str]:
        chars: set[str] = set()
        for s in self.functional_slots.values():
            chars.update(s)
        return frozenset(chars)

    def char_to_slot(self) -> dict[str, str]:
        mapping: dict[str, str] = {}
        for cat, chars in self.functional_slots.items():
            for ch in chars:
                if ch not in mapping:
                    mapping[ch] = cat
        return mapping


def _load_yaml_or_json(path: Path) -> dict:
    raw = path.read_text(encoding="utf-8")
    if path.suffix.lower() == ".json":
        return json.loads(raw)
    try:
        import yaml  # type: ignore
        data = yaml.safe_load(raw)
        if not isinstance(data, dict):
            raise ValueError(f"Profile {path} must be a YAML mapping")
        return data
    except ImportError:
        return _minimal_yaml_load(raw)


def _minimal_yaml_load(raw: str) -> dict:
    """Zero-dependency fallback parser for the subset of YAML used by dialect profiles."""
    result: dict = {}
    cur_section: str | None = None
    cur_case: dict | None = None
    for line in raw.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(line) - len(line.lstrip(" "))
        if indent == 0 and ":" in stripped:
            key, val = stripped.split(":", 1)
            key = key.strip()
            val = val.strip().strip('"').strip("'")
            cur_case = None
            if val:
                result[key] = val
                cur_section = None
            else:
                if key in ("frozen_compounds", "protected_words", "golden_cases"):
                    result[key] = []
                else:
                    result[key] = {}
                cur_section = key
            continue
        if cur_section in ("frozen_compounds", "protected_words") and stripped.startswith("- "):
            item = stripped[2:].strip().strip('"').strip("'")
            if item:
                result[cur_section].append(item)
        elif cur_section == "functional_slots" and ":" in stripped:
            k, v = stripped.split(":", 1)
            result[cur_section][k.strip()] = v.strip().strip('"').strip("'")
        elif cur_section == "golden_cases":
            if stripped.startswith("- text:"):
                val = stripped[len("- text:"):].strip().strip('"').strip("'")
                cur_case = {"text": val, "tokens": []}
                result[cur_section].append(cur_case)
            elif cur_case is not None and stripped.startswith("tokens:"):
                tok_str = stripped[len("tokens:"):].strip()
                cur_case["tokens"] = json.loads(tok_str)
    return result


def load_profile(path: str | Path) -> DialectProfile:
    p = Path(path)
    data = _load_yaml_or_json(p)
    frozen = frozenset(str(w).strip() for w in (data.get("frozen_compounds") or []) if str(w).strip())
    protected = frozenset(str(w).strip() for w in (data.get("protected_words") or []) if str(w).strip())

    raw_slots = data.get("functional_slots") or {}
    slots: dict[str, frozenset[str]] = {}
    if isinstance(raw_slots, dict):
        for cat, chars in raw_slots.items():
            if isinstance(chars, str):
                slots[str(cat)] = frozenset(ch for ch in chars if not ch.isspace())
            elif isinstance(chars, list):
                slots[str(cat)] = frozenset(str(ch).strip() for ch in chars if str(ch).strip())
    elif isinstance(raw_slots, str):
        slots["default"] = frozenset(ch for ch in raw_slots if not ch.isspace())

    golden: list[tuple[str, list[str]]] = []
    for item in (data.get("golden_cases") or []):
        if isinstance(item, dict) and item.get("text") and isinstance(item.get("tokens"), list):
            golden.append((str(item["text"]), [str(t) for t in item["tokens"]]))

    return DialectProfile(
        dialect_id=str(data.get("dialect_id") or p.stem),
        name=str(data.get("name") or p.stem),
        version=str(data.get("version") or "1.0"),
        frozen_compounds=frozen,
        protected_words=protected,
        functional_slots=slots,
        golden_cases=golden,
    )


class LexiconViterbi:
    """Deterministic unigram Viterbi DP segmenter backed by Rime `.dict.yaml` word frequencies."""

    def __init__(self, word_weights: dict[str, float] | None = None, max_word_len: int = 8) -> None:
        self.word_weights: dict[str, float] = {}
        self.max_word_len = max_word_len
        self.total_weight = 1.0
        self._log_total = 0.0
        self._oov_penalty = -16.0
        if word_weights:
            self.add_words(word_weights)

    def add_words(self, word_weights: dict[str, float]) -> None:
        for w, wt in word_weights.items():
            if not w or len(w) > self.max_word_len:
                continue
            prev = self.word_weights.get(w, 0.0)
            if wt > prev:
                self.word_weights[w] = wt
        self._recompute_norm()

    def load_rime_dict(self, path: str | Path) -> int:
        """Load word weights from a Rime `.dict.yaml` file (skips header until `...`)."""
        p = Path(path)
        in_body = False
        added = 0
        with p.open("r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                s = line.strip()
                if not in_body:
                    if s == "...":
                        in_body = True
                    continue
                if not s or s.startswith("#"):
                    continue
                parts = line.rstrip("\r\n").split("\t")
                word = parts[0].strip()
                if not word or len(word) > self.max_word_len:
                    continue
                if not CJK_RUN_RE.fullmatch(word):
                    continue
                weight = 10.0
                # Format: word\treading\tweight  OR  word\tweight
                for col in reversed(parts[1:]):
                    col_s = col.strip().rstrip("%")
                    if not col_s:
                        continue
                    try:
                        weight = max(1.0, float(col_s))
                        break
                    except ValueError:
                        continue
                prev = self.word_weights.get(word, 0.0)
                if weight > prev:
                    self.word_weights[word] = weight
                added += 1
        self._recompute_norm()
        return added

    def _recompute_norm(self) -> None:
        total = sum(self.word_weights.values())
        self.total_weight = max(total, 1.0)
        self._log_total = math.log(self.total_weight)
        self._oov_penalty = -self._log_total - 6.0

    def cut(self, span: str) -> list[str]:
        n = len(span)
        if n <= 1:
            return [span] if span else []
        if not self.word_weights:
            return list(span)
        # Viterbi DP maximizing sum of log P(w)
        dp = [-1e18] * (n + 1)
        back = [0] * (n + 1)
        dp[0] = 0.0
        max_L = min(self.max_word_len, n)
        for i in range(n):
            if dp[i] <= -1e17:
                continue
            # Single char always allowed
            ch = span[i]
            wt1 = self.word_weights.get(ch)
            score1 = (math.log(wt1) - self._log_total) if wt1 else self._oov_penalty
            if dp[i] + score1 > dp[i + 1]:
                dp[i + 1] = dp[i] + score1
                back[i + 1] = i
            # Multi-char lexicon words (small bonus per char encourages genuine compounds)
            upper = min(n, i + max_L)
            for j in range(i + 2, upper + 1):
                sub = span[i:j]
                wt = self.word_weights.get(sub)
                if wt is not None:
                    score = math.log(wt) - self._log_total + 0.5 * (j - i - 1)
                    cand = dp[i] + score
                    if cand > dp[j]:
                        dp[j] = cand
                        back[j] = i
        out: list[str] = []
        pos = n
        while pos > 0:
            prev = back[pos]
            out.append(span[prev:pos])
            pos = prev
        out.reverse()
        return out


class DialectSegmenter:
    """
    Deterministic 4-tier dialect functional-slot segmenter:
      1. Longest-match `frozen_compounds`
      2. Longest-match `protected_words`
      3. Single-char `functional_slots` peeling
      4. Content-span segmentation via jieba and/or Rime `.dict.yaml` LexiconViterbi
    """

    def __init__(
        self,
        profile: DialectProfile,
        backend: str = "auto",
        lexicon: LexiconViterbi | None = None,
        jieba_mod=None,
    ) -> None:
        self.profile = profile
        self.frozen = profile.frozen_compounds
        self.protected = profile.protected_words
        self.char_slot = profile.char_to_slot()
        self.max_frozen_len = max((len(w) for w in self.frozen), default=0)
        self.max_protected_len = max((len(w) for w in self.protected), default=0)
        self.lexicon = lexicon
        self.backend = backend
        self.jieba_mod = jieba_mod
        if self.jieba_mod is None and backend in ("auto", "jieba"):
            self.jieba_mod = self._try_import_jieba()

    @staticmethod
    def _try_import_jieba():
        try:
            import jieba  # type: ignore
            jieba.setLogLevel(60)
            return jieba
        except Exception:
            return None

    def _cut_content_span(self, span: str) -> list[str]:
        if len(span) <= 1:
            return [span] if span else []
        if self.backend == "lexicon":
            if self.lexicon and self.lexicon.word_weights:
                return self.lexicon.cut(span)
            return list(span)
        if self.backend == "jieba":
            if self.jieba_mod is not None:
                return [t for t in self.jieba_mod.cut(span, HMM=False) if t]
            return list(span)
        # auto: prefer LexiconViterbi if loaded, else jieba, else single-char
        if self.lexicon and self.lexicon.word_weights:
            return self.lexicon.cut(span)
        if self.jieba_mod is not None:
            return [t for t in self.jieba_mod.cut(span, HMM=False) if t]
        return [span]

    def segment_clause_tagged(self, clause: str) -> list[Token]:
        """Segment a pure-CJK clause and annotate each token with its grammar tier."""
        tokens: list[Token] = []
        n = len(clause)
        i = 0
        buf_start = -1

        def flush_buf(end: int) -> None:
            nonlocal buf_start
            if buf_start < 0 or buf_start >= end:
                buf_start = -1
                return
            span = clause[buf_start:end]
            buf_start = -1
            for tok in self._cut_content_span(span):
                if tok:
                    tokens.append(Token(tok, "content"))

        while i < n:
            # 1. Frozen dialect compounds (longest match)
            matched = ""
            if self.max_frozen_len >= 2:
                for L in range(min(self.max_frozen_len, n - i), 1, -1):
                    sub = clause[i : i + L]
                    if sub in self.frozen:
                        matched = sub
                        break
            if matched:
                flush_buf(i)
                tokens.append(Token(matched, "frozen"))
                i += len(matched)
                continue

            # 2. Protected modern words containing functional chars (longest match)
            if self.max_protected_len >= 2:
                for L in range(min(self.max_protected_len, n - i), 1, -1):
                    sub = clause[i : i + L]
                    if sub in self.protected:
                        matched = sub
                        break
            if matched:
                flush_buf(i)
                tokens.append(Token(matched, "protected"))
                i += len(matched)
                continue

            # 3. Single-char functional slot
            slot_cat = self.char_slot.get(clause[i])
            if slot_cat is not None:
                flush_buf(i)
                tokens.append(Token(clause[i], f"slot:{slot_cat}"))
                i += 1
                continue

            # 4. Accumulate content span
            if buf_start < 0:
                buf_start = i
            i += 1

        flush_buf(n)
        return tokens

    def segment_clause(self, clause: str) -> list[str]:
        return [t.text for t in self.segment_clause_tagged(clause)]

    def segment_text(
        self,
        text: str,
        min_clause_len: int = 2,
        strip_markdown: bool = False,
    ) -> list[list[str]]:
        cleaned = strip_markdown_markup(text) if strip_markdown else text
        out: list[list[str]] = []
        for clause in CJK_RUN_RE.findall(cleaned):
            if len(clause) >= min_clause_len:
                out.append(self.segment_clause(clause))
        return out

    def segment_text_tagged(
        self,
        text: str,
        min_clause_len: int = 2,
        strip_markdown: bool = False,
    ) -> list[tuple[str, list[Token]]]:
        cleaned = strip_markdown_markup(text) if strip_markdown else text
        out: list[tuple[str, list[Token]]] = []
        for clause in CJK_RUN_RE.findall(cleaned):
            if len(clause) >= min_clause_len:
                out.append((clause, self.segment_clause_tagged(clause)))
        return out


def strip_markdown_markup(text: str) -> str:
    """Strip Markdown syntax while preserving prose CJK text."""
    s = _FRONTMATTER_RE.sub("", text)
    s = _FENCED_CODE_RE.sub("\n", s)
    s = _INLINE_CODE_RE.sub(" ", s)
    s = _MD_IMAGE_RE.sub(" ", s)
    s = _MD_LINK_RE.sub(r"\1", s)
    s = _URL_RE.sub(" ", s)
    return s


def iter_input_texts(paths: Sequence[str]) -> Iterator[tuple[str, str]]:
    """Yield `(source_label, text)` from files, directories (recursive .txt/.md/.tsv), or stdin."""
    if not paths or (len(paths) == 1 and paths[0] == "-"):
        yield ("<stdin>", sys.stdin.read())
        return
    for raw in paths:
        p = Path(raw)
        if p.is_dir():
            for child in sorted(p.rglob("*")):
                if child.is_file() and child.suffix.lower() in (".txt", ".md", ".tsv", ".jsonl"):
                    yield (str(child), child.read_text(encoding="utf-8", errors="ignore"))
        elif p.is_file():
            yield (str(p), p.read_text(encoding="utf-8", errors="ignore"))
        else:
            raise FileNotFoundError(f"Input path not found: {raw}")


def extract_ngrams(
    segmented_clauses: Iterable[Sequence[str]],
    n: int = 2,
    min_count: int = 2,
) -> list[tuple[tuple[str, ...], int]]:
    """Extract n-gram counts with frequency >= min_count, sorted descending."""
    counts: collections.Counter[tuple[str, ...]] = collections.Counter()
    for toks in segmented_clauses:
        if len(toks) < n:
            continue
        for i in range(len(toks) - n + 1):
            counts[tuple(toks[i : i + n])] += 1
    items = [(ng, c) for ng, c in counts.items() if c >= min_count]
    items.sort(key=lambda kv: (-kv[1], kv[0]))
    return items


def discover_oov_compounds(
    segmented_clauses: Iterable[Sequence[str]],
    known_words: frozenset[str],
    slot_chars: frozenset[str],
    min_count: int = 3,
    min_pmi: float = 2.0,
    top_k: int = 100,
) -> list[tuple[str, int, float]]:
    """
    Mine high-PMI candidate multi-char dialect compounds from segmented corpus.
    Returns list of `(candidate_compound, count, pmi)` sorted by score.
    """
    uni: collections.Counter[str] = collections.Counter()
    bi: collections.Counter[tuple[str, str]] = collections.Counter()
    total_toks = 0
    total_bi = 0
    for toks in segmented_clauses:
        for t in toks:
            uni[t] += 1
            total_toks += 1
        for i in range(len(toks) - 1):
            bi[(toks[i], toks[i + 1])] += 1
            total_bi += 1
    if total_toks == 0 or total_bi == 0:
        return []

    candidates: list[tuple[str, int, float]] = []
    for (w1, w2), cnt in bi.items():
        if cnt < min_count:
            continue
        cand = w1 + w2
        if len(cand) > 4 or cand in known_words:
            continue
        # Skip pure functional-slot pairs (unless user wants them separately)
        if w1 in slot_chars and w2 in slot_chars:
            continue
        p_xy = cnt / total_bi
        p_x = uni[w1] / total_toks
        p_y = uni[w2] / total_toks
        pmi = math.log2(p_xy / (p_x * p_y))
        if pmi >= min_pmi:
            candidates.append((cand, cnt, round(pmi, 3)))
    candidates.sort(key=lambda x: (-x[1] * max(x[2], 0.1), -x[1], x[0]))
    return candidates[:top_k]


def evaluate_golden(
    segmenter: DialectSegmenter,
    cases: Sequence[tuple[str, list[str]]],
) -> tuple[int, int, list[str]]:
    """Verify golden cases + lossless round-trip invariant `''.join(tokens) == text`."""
    passed = 0
    failures: list[str] = []
    for text, expected in cases:
        got = segmenter.segment_clause(text)
        if "".join(got) != text:
            failures.append(f"[LOSSLESS FAIL] {text!r} -> {got!r} (joined={''.join(got)!r})")
            continue
        if got == expected:
            passed += 1
        else:
            failures.append(f"[MISMATCH] {text}\n  expected: {' / '.join(expected)}\n  got:      {' / '.join(got)}")
    return passed, len(cases), failures


def build_segmenter_from_args(args: argparse.Namespace) -> DialectSegmenter:
    profile = load_profile(args.profile)
    lexicon: LexiconViterbi | None = None
    if getattr(args, "dicts", None):
        lexicon = LexiconViterbi()
        for dpath in args.dicts:
            lexicon.load_rime_dict(dpath)
    return DialectSegmenter(profile=profile, backend=args.backend, lexicon=lexicon)


def _cmd_cut(args: argparse.Namespace) -> int:
    seg = build_segmenter_from_args(args)
    seen: set[str] = set()
    out_stream = open(args.output, "w", encoding="utf-8") if args.output else sys.stdout
    try:
        for _, text in iter_input_texts(args.inputs):
            for clause, toks in seg.segment_text_tagged(
                text,
                min_clause_len=args.min_len,
                strip_markdown=args.strip_markdown,
            ):
                if args.dedup:
                    if clause in seen:
                        continue
                    seen.add(clause)
                tok_strs = [t.text for t in toks]
                if args.format == "txt":
                    out_stream.write(" ".join(tok_strs) + "\n")
                elif args.format == "tsv":
                    out_stream.write(f"{clause}\t{' '.join(tok_strs)}\n")
                elif args.format == "jsonl":
                    rec = {
                        "clause": clause,
                        "tokens": tok_strs,
                        "tags": [t.tag for t in toks],
                    }
                    out_stream.write(json.dumps(rec, ensure_ascii=False) + "\n")
    finally:
        if args.output:
            out_stream.close()
    return 0


def _cmd_ngrams(args: argparse.Namespace) -> int:
    seg = build_segmenter_from_args(args)
    clauses: list[list[str]] = []
    for _, text in iter_input_texts(args.inputs):
        clauses.extend(seg.segment_text(text, min_clause_len=args.min_len, strip_markdown=args.strip_markdown))
    items = extract_ngrams(clauses, n=args.n, min_count=args.min_count)
    out_stream = open(args.output, "w", encoding="utf-8") if args.output else sys.stdout
    try:
        for ng, cnt in items:
            if args.format == "gram":
                out_stream.write(f"{''.join(ng)}\t{cnt}\n")
            else:
                out_stream.write(f"{' '.join(ng)}\t{cnt}\n")
    finally:
        if args.output:
            out_stream.close()
    return 0


def _cmd_discover(args: argparse.Namespace) -> int:
    seg = build_segmenter_from_args(args)
    clauses: list[list[str]] = []
    for _, text in iter_input_texts(args.inputs):
        clauses.extend(seg.segment_text(text, min_clause_len=2, strip_markdown=args.strip_markdown))
    known = set(seg.frozen) | set(seg.protected)
    if seg.lexicon:
        known.update(seg.lexicon.word_weights.keys())
    cands = discover_oov_compounds(
        clauses,
        known_words=frozenset(known),
        slot_chars=seg.profile.all_slot_chars,
        min_count=args.min_count,
        min_pmi=args.min_pmi,
        top_k=args.top_k,
    )
    print(f"# Discovered {len(cands)} OOV candidate compounds (min_count={args.min_count}, min_pmi={args.min_pmi})")
    for cand, cnt, pmi in cands:
        print(f"{cand}\t{cnt}\t{pmi:.3f}")
    return 0


def _cmd_eval(args: argparse.Namespace) -> int:
    seg = build_segmenter_from_args(args)
    cases = list(seg.profile.golden_cases)
    if args.golden:
        extra = _load_yaml_or_json(Path(args.golden))
        for item in (extra.get("golden_cases") or []):
            cases.append((str(item["text"]), [str(t) for t in item["tokens"]]))
    if not cases:
        print("No golden_cases found in profile.")
        return 1
    passed, total, failures = evaluate_golden(seg, cases)
    print(f"[{seg.profile.dialect_id}] eval: {passed}/{total} passed (backend={args.backend})")
    for f in failures:
        print(f)
    return 0 if passed == total else 1


def _cmd_stats(args: argparse.Namespace) -> int:
    seg = build_segmenter_from_args(args)
    n_clauses = 0
    n_chars = 0
    n_tokens = 0
    len_hist: collections.Counter[int] = collections.Counter()
    tag_hist: collections.Counter[str] = collections.Counter()
    uni: collections.Counter[str] = collections.Counter()
    bi: collections.Counter[tuple[str, str]] = collections.Counter()

    for _, text in iter_input_texts(args.inputs):
        for clause, toks in seg.segment_text_tagged(
            text, min_clause_len=args.min_len, strip_markdown=args.strip_markdown
        ):
            n_clauses += 1
            n_chars += len(clause)
            n_tokens += len(toks)
            for t in toks:
                len_hist[len(t.text)] += 1
                tag_hist[t.tag] += 1
                uni[t.text] += 1
            for i in range(len(toks) - 1):
                bi[(toks[i].text, toks[i + 1].text)] += 1

    avg_len = (n_chars / n_tokens) if n_tokens else 0.0
    print(f"Profile: {seg.profile.dialect_id} ({seg.profile.name})")
    print(f"Clauses: {n_clauses} | Chars: {n_chars} | Tokens: {n_tokens} | Avg token len: {avg_len:.2f}")
    print("Token length distribution:", dict(sorted(len_hist.items())))
    print("Tag breakdown:", dict(tag_hist.most_common()))
    print("Top 15 tokens:", ", ".join(f"{w}({c})" for w, c in uni.most_common(15)))
    print("Top 15 bigrams:", ", ".join(f"{a}|{b}({c})" for (a, b), c in bi.most_common(15)))
    return 0


def build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        description="Dialect Functional-Slot Grammar Segmenter & Corpus Training Tool"
    )
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument(
        "--profile",
        default=str(DEFAULT_PROFILE_PATH),
        help="Path to dialect grammar profile YAML/JSON (default: profiles/hakka_gaofeng.yaml)",
    )
    common.add_argument(
        "--dict",
        dest="dicts",
        action="append",
        default=[],
        help="Optional Rime .dict.yaml file(s) for LexiconViterbi content segmentation (repeatable)",
    )
    common.add_argument(
        "--backend",
        choices=("auto", "jieba", "lexicon"),
        default="auto",
        help="Content-span backend: auto (lexicon->jieba), jieba, or lexicon (zero-dep Viterbi)",
    )
    common.add_argument("--strip-markdown", action="store_true", help="Strip Markdown markup before clause splitting")
    common.add_argument("--min-len", type=int, default=2, help="Minimum CJK clause length (default: 2)")

    sub = p.add_subparsers(dest="cmd", required=True)

    p_cut = sub.add_parser("cut", parents=[common], help="Segment corpus into tokens")
    p_cut.add_argument("inputs", nargs="*", help="Input files, directories, or '-' for stdin")
    p_cut.add_argument("-o", "--output", default="", help="Output file path (default: stdout)")
    p_cut.add_argument("-f", "--format", choices=("txt", "tsv", "jsonl"), default="txt")
    p_cut.add_argument("--dedup", action="store_true", help="Deduplicate identical clauses")
    p_cut.set_defaults(func=_cmd_cut)

    p_ng = sub.add_parser("ngrams", parents=[common], help="Extract n-gram collocation counts")
    p_ng.add_argument("inputs", nargs="*", help="Input files, directories, or '-' for stdin")
    p_ng.add_argument("-o", "--output", default="", help="Output file path (default: stdout)")
    p_ng.add_argument("-n", type=int, default=2, help="N-gram order (default: 2)")
    p_ng.add_argument("--min-count", type=int, default=2, help="Minimum n-gram frequency (default: 2)")
    p_ng.add_argument("-f", "--format", choices=("tsv", "gram"), default="tsv")
    p_ng.set_defaults(func=_cmd_ngrams)

    p_disc = sub.add_parser("discover", parents=[common], help="Mine high-PMI OOV candidate dialect compounds")
    p_disc.add_argument("inputs", nargs="*", help="Input files, directories, or '-' for stdin")
    p_disc.add_argument("--min-count", type=int, default=3)
    p_disc.add_argument("--min-pmi", type=float, default=2.0)
    p_disc.add_argument("--top-k", type=int, default=100)
    p_disc.set_defaults(func=_cmd_discover)

    p_eval = sub.add_parser("eval", parents=[common], help="Run golden regression test cases")
    p_eval.add_argument("--golden", default="", help="Optional extra golden cases YAML/JSON")
    p_eval.set_defaults(func=_cmd_eval)

    p_stats = sub.add_parser("stats", parents=[common], help="Print corpus segmentation statistics")
    p_stats.add_argument("inputs", nargs="*", help="Input files, directories, or '-' for stdin")
    p_stats.set_defaults(func=_cmd_stats)

    return p


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
