#!/usr/bin/env python3
"""
Grammar-Guided Dialect Lattice Segmenter & Corpus Training Tool (`dialect_segmenter.py`).

A jieba-inspired, data-driven **Prefix-Trie DAG + 2D Grammar-Guided Viterbi + Char-BMES HMM**
segmenter for Chinese dialects (Hakka, Cantonese, Minnan, Wu, etc.) and dual-register corpora.

Unlike naive greedy/regex splitters, this engine constructs a unified Directed Acyclic Graph
(DAG) over the entire clause where all candidate segmentations compete globally:
  1. `PrefixDict` (jieba-style prefix trie) indexing profile frozen compounds, protected words,
     Rime `.dict.yaml` lexicons, and optional base Chinese dictionary frequencies.
  2. Data-driven productive morphological edge generators (reduplication AA / AA+diminutive,
     numeral+classifier, compound sentence-final particles) declared in the dialect profile.
  3. 2D Tag-Aware Viterbi DP (`dp[pos][tag]`) combining lexical emission log-probabilities,
     functional-slot crossing penalties, clause-positional priors (BOS/MID/EOS), and
     first-order grammar slot transition weights `P(tag_t | tag_{t-1})`.
  4. `CharBMESModel` (jieba Finalseg-style character-level BMES HMM Viterbi decoder) trained
     automatically from the loaded lexicon to recover OOV multi-character words.

All linguistic rules live in external YAML/JSON dialect profiles (e.g. `profiles/hakka_gaofeng.yaml`)
— zero dialect hardcoding in the core engine.

Subcommands:
  cut       Segment raw text / Markdown / directory into tokens (txt / tsv / jsonl)
  explain   Print the DAG candidates, chosen Viterbi path, grammar tags, and score breakdown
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
_NEG_INF = -1e18


@dataclass(frozen=True)
class Token:
    text: str
    tag: str  # "frozen" | "protected" | "slot:<category>" | "content"


@dataclass(frozen=True)
class LatticeEdge:
    start: int
    end: int
    word: str
    tag: str
    emission: float
    source: str  # "frozen" | "protected" | "lexicon" | "slot" | "morph:*" | "char"


@dataclass(frozen=True)
class ExplainedStep:
    token: Token
    start: int
    end: int
    source: str
    emission: float
    transition: float
    positional: float
    total: float


@dataclass(frozen=True)
class MorphologyConfig:
    diminutive_suffixes: frozenset[str] = frozenset()
    numerals: frozenset[str] = frozenset()
    classifiers: frozenset[str] = frozenset()
    sfp_heads: frozenset[str] = frozenset()
    sfp_tails: frozenset[str] = frozenset()
    allow_reduplication: bool = True


@dataclass
class DialectProfile:
    dialect_id: str
    name: str = ""
    version: str = "1.0"
    frozen_compounds: frozenset[str] = frozenset()
    protected_words: frozenset[str] = frozenset()
    functional_slots: dict[str, frozenset[str]] = field(default_factory=dict)
    golden_cases: list[tuple[str, list[str]]] = field(default_factory=list)
    morphology: MorphologyConfig = field(default_factory=MorphologyConfig)
    positional_priors: dict[str, tuple[float, float, float]] = field(default_factory=dict)
    grammar_transitions: dict[tuple[str, str], float] = field(default_factory=dict)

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
    cur_subkey: str | None = None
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
            cur_subkey = None
            if val:
                result[key] = val
                cur_section = None
            else:
                if key in ("frozen_compounds", "protected_words", "golden_cases", "grammar_transitions"):
                    result[key] = []
                else:
                    result[key] = {}
                cur_section = key
            continue
        if cur_section in ("frozen_compounds", "protected_words") and stripped.startswith("- "):
            item = stripped[2:].strip().strip('"').strip("'")
            if item:
                result[cur_section].append(item)
        elif cur_section == "grammar_transitions" and stripped.startswith("- "):
            result[cur_section].append(json.loads(stripped[2:].strip()))
        elif cur_section in ("functional_slots", "morphology") and ":" in stripped:
            k, v = stripped.split(":", 1)
            v_clean = v.strip().strip('"').strip("'")
            if v_clean.lower() in ("true", "false"):
                result[cur_section][k.strip()] = (v_clean.lower() == "true")
            else:
                result[cur_section][k.strip()] = v_clean
        elif cur_section == "positional_priors" and ":" in stripped:
            k, v = stripped.split(":", 1)
            k_clean = k.strip().strip('"').strip("'")
            v_clean = v.strip()
            if indent <= 2 and not v_clean:
                cur_subkey = k_clean
                result[cur_section][cur_subkey] = {}
            elif cur_subkey is not None and v_clean:
                result[cur_section][cur_subkey][k_clean] = float(v_clean)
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

    raw_morph = data.get("morphology") or {}
    morph = MorphologyConfig(
        diminutive_suffixes=frozenset(str(raw_morph.get("diminutive_suffixes") or "")),
        numerals=frozenset(str(raw_morph.get("numerals") or "")),
        classifiers=frozenset(str(raw_morph.get("classifiers") or "")),
        sfp_heads=frozenset(str(raw_morph.get("sfp_heads") or "")),
        sfp_tails=frozenset(str(raw_morph.get("sfp_tails") or "")),
        allow_reduplication=bool(raw_morph.get("allow_reduplication", True)),
    )

    pos_priors: dict[str, tuple[float, float, float]] = {}
    for tag, vals in (data.get("positional_priors") or {}).items():
        if isinstance(vals, dict):
            pos_priors[str(tag)] = (
                float(vals.get("bos", 0.0)),
                float(vals.get("mid", 0.0)),
                float(vals.get("eos", 0.0)),
            )

    transitions: dict[tuple[str, str], float] = {}
    for item in (data.get("grammar_transitions") or []):
        if isinstance(item, (list, tuple)) and len(item) == 3:
            transitions[(str(item[0]), str(item[1]))] = float(item[2])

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
        morphology=morph,
        positional_priors=pos_priors,
        grammar_transitions=transitions,
    )


class PrefixDict:
    """
    Jieba-style Prefix Dictionary Trie (`pfdict`) for O(n * L) DAG construction.

    Stores every word's positive weight alongside `0.0` sentinel entries for all strict prefixes,
    enabling immediate early termination during DAG lattice expansion.
    """

    def __init__(self, max_word_len: int = 8) -> None:
        self.freq: dict[str, float] = {}
        self.max_word_len = max_word_len
        self.total: float = 0.0
        self.log_total: float = 0.0

    def add_word(self, word: str, weight: float) -> None:
        if not word or len(word) > self.max_word_len or weight <= 0.0:
            return
        prev = self.freq.get(word, 0.0)
        if weight > prev:
            self.total += (weight - prev)
            self.freq[word] = weight
            for k in range(1, len(word)):
                prefix = word[:k]
                if prefix not in self.freq:
                    self.freq[prefix] = 0.0

    def finalize(self) -> None:
        self.log_total = math.log(max(self.total, 1.0))

    def get_dag(self, clause: str) -> dict[int, list[int]]:
        """Build a jieba-style Directed Acyclic Graph mapping start index -> list of inclusive end indices."""
        dag: dict[int, list[int]] = {}
        n = len(clause)
        freq = self.freq
        for k in range(n):
            ends: list[int] = []
            i = k
            frag = clause[k]
            while i < n and frag in freq:
                if freq[frag] > 0.0:
                    ends.append(i)
                i += 1
                if i < n:
                    frag = clause[k : i + 1]
            if not ends:
                ends.append(k)
            dag[k] = ends
        return dag


class CharBMESModel:
    """
    Jieba Finalseg-style 4-state (B/M/E/S) Character-level HMM Viterbi OOV recognizer.

    Automatically estimates character-position log-probabilities P(ch | state) from the loaded
    lexicon with Laplace smoothing (zero external model files required).
    """

    STATES = ("B", "M", "E", "S")
    # Valid transitions in BMES tagging
    PREV_STATUS = {
        "B": ("E", "S"),
        "M": ("M", "B"),
        "S": ("S", "E"),
        "E": ("B", "M"),
    }
    START_PROB = {
        "B": -0.26268660809250016,
        "E": _NEG_INF,
        "M": _NEG_INF,
        "S": -1.4652633398537678,
    }
    TRANS_PROB = {
        "B": {"E": -0.510825623765990, "M": -0.916290731874155},
        "E": {"B": -0.5897149736854513, "S": -0.8085250474669937},
        "M": {"E": -0.33344856811948514, "M": -1.2603623820268226},
        "S": {"B": -0.7211965654669841, "S": -0.6658631448798212},
    }

    def __init__(self) -> None:
        self.emit_logp: dict[str, dict[str, float]] = {s: {} for s in self.STATES}
        self.default_emit: dict[str, float] = {s: -12.0 for s in self.STATES}
        self.trained = False

    def fit_from_weights(self, word_weights: dict[str, float]) -> None:
        counts: dict[str, collections.Counter[str]] = {s: collections.Counter() for s in self.STATES}
        totals: dict[str, float] = {s: 0.0 for s in self.STATES}
        vocab: set[str] = set()

        for w, wt in word_weights.items():
            if wt <= 0.0 or not w:
                continue
            # Dampened weight prevents a handful of ultra-high-freq words from swamping OOV cues
            c = math.log1p(wt)
            L = len(w)
            if L == 1:
                counts["S"][w] += c
                totals["S"] += c
                vocab.add(w)
            else:
                counts["B"][w[0]] += c
                totals["B"] += c
                counts["E"][w[-1]] += c
                totals["E"] += c
                vocab.add(w[0])
                vocab.add(w[-1])
                for ch in w[1:-1]:
                    counts["M"][ch] += c
                    totals["M"] += c
                    vocab.add(ch)

        if not vocab:
            self.trained = False
            return

        v_size = max(len(vocab), 1)
        alpha = 0.5
        for s in self.STATES:
            denom = totals[s] + alpha * v_size
            log_denom = math.log(max(denom, 1.0))
            self.default_emit[s] = math.log(alpha) - log_denom
            self.emit_logp[s] = {
                ch: math.log(cnt + alpha) - log_denom
                for ch, cnt in counts[s].items()
            }
        self.trained = True

    def viterbi_cut(self, span: str) -> list[str]:
        """Decode an OOV single-char content span via 4-state BMES Viterbi."""
        n = len(span)
        if n <= 1 or not self.trained:
            return list(span) if span else []

        V: list[dict[str, float]] = [{}]
        path: dict[str, list[str]] = {}
        for y in self.STATES:
            em = self.emit_logp[y].get(span[0], self.default_emit[y])
            V[0][y] = self.START_PROB[y] + em
            path[y] = [y]

        for t in range(1, n):
            V.append({})
            newpath: dict[str, list[str]] = {}
            ch = span[t]
            for y in self.STATES:
                em = self.emit_logp[y].get(ch, self.default_emit[y])
                best_prob = _NEG_INF
                best_prev = "S"
                for y0 in self.PREV_STATUS[y]:
                    prob = V[t - 1][y0] + self.TRANS_PROB[y0].get(y, _NEG_INF) + em
                    if prob > best_prob:
                        best_prob = prob
                        best_prev = y0
                V[t][y] = best_prob
                newpath[y] = path[best_prev] + [y]
            path = newpath

        end_state = "E" if V[n - 1]["E"] > V[n - 1]["S"] else "S"
        pos_list = path[end_state]

        out: list[str] = []
        begin = 0
        next_i = 0
        for i, ch in enumerate(span):
            st = pos_list[i]
            if st == "B":
                begin = i
            elif st == "E":
                out.append(span[begin : i + 1])
                next_i = i + 1
            elif st == "S":
                out.append(ch)
                next_i = i + 1
        if next_i < n:
            out.append(span[next_i:])
        return out


class LexiconViterbi:
    """
    Deterministic unigram Viterbi DP segmenter backed by Rime `.dict.yaml` word frequencies.
    Also serves as the lexicon container passed into `DialectSegmenter` to populate its unified DAG.
    """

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
        dp = [_NEG_INF] * (n + 1)
        back = [0] * (n + 1)
        dp[0] = 0.0
        max_L = min(self.max_word_len, n)
        for i in range(n):
            if dp[i] <= _NEG_INF / 2:
                continue
            ch = span[i]
            wt1 = self.word_weights.get(ch)
            score1 = (math.log(wt1) - self._log_total) if wt1 else self._oov_penalty
            if dp[i] + score1 > dp[i + 1]:
                dp[i + 1] = dp[i] + score1
                back[i + 1] = i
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


# Process-level cache of jieba's prefix dictionary so repeated DialectSegmenter instantiations are instant
_JIEBA_FREQ_CACHE: dict[str, float] | None = None


class DialectSegmenter:
    """
    Grammar-Guided Dialect Lattice Segmenter (Prefix-Trie DAG + 2D Viterbi + Char-BMES HMM).

    Instead of greedy left-to-right regex/string peeling, builds a unified jieba-style DAG
    over the entire clause and decodes the globally optimal path under:
      Score(path) = sum_k [ Emission(w_k, tag_k) + Transition(tag_{k-1} -> tag_k) + Positional(tag_k, pos) ]
    followed by optional BMES HMM OOV merging for consecutive unknown single-char content spans.
    """

    # Calibrated log-score hyperparameters (dialect-agnostic)
    _FROZEN_BASE_EMISSION = -1.2
    _FROZEN_LEN_BONUS = 2.6
    _PROTECTED_BASE_EMISSION = -1.6
    _PROTECTED_LEN_BONUS = 2.4
    _SLOT_BASE_EMISSION = -6.2
    _LEX_LEN_BONUS = 1.65
    _SLOT_CROSS_PENALTY = 5.5
    _MORPH_REDUP_EMISSION = -5.4
    _MORPH_DIM_EMISSION = -4.0
    _MORPH_NUMCLF_EMISSION = -4.8
    _MORPH_SFP_EMISSION = -4.2

    def __init__(
        self,
        profile: DialectProfile,
        backend: str = "auto",
        lexicon: LexiconViterbi | None = None,
        jieba_mod=None,
        use_hmm: bool = True,
    ) -> None:
        self.profile = profile
        self.frozen = profile.frozen_compounds
        self.protected = profile.protected_words
        self.char_slot = profile.char_to_slot()
        self.slot_chars = profile.all_slot_chars
        self.morph = profile.morphology
        self.pos_priors = profile.positional_priors
        self.transitions = profile.grammar_transitions
        self.max_frozen_len = max((len(w) for w in self.frozen), default=0)
        self.max_protected_len = max((len(w) for w in self.protected), default=0)
        self.lexicon = lexicon
        self.backend = backend
        self.use_hmm = use_hmm
        self.jieba_mod = jieba_mod

        if self.jieba_mod is None and backend in ("auto", "jieba") and not (lexicon and lexicon.word_weights):
            self.jieba_mod = self._try_import_jieba()

        self.prefix_dict = PrefixDict(max_word_len=max(8, self.max_frozen_len, self.max_protected_len))
        self.hmm = CharBMESModel()
        self._build_unified_dictionary()

    @staticmethod
    def _try_import_jieba():
        try:
            import jieba  # type: ignore
            jieba.setLogLevel(60)
            return jieba
        except Exception:
            return None

    def _load_jieba_freq(self) -> dict[str, float]:
        global _JIEBA_FREQ_CACHE
        if self.jieba_mod is None:
            return {}
        if _JIEBA_FREQ_CACHE is None:
            self.jieba_mod.initialize()
            _JIEBA_FREQ_CACHE = {
                w: float(f)
                for w, f in self.jieba_mod.dt.FREQ.items()
                if f and f > 0 and len(w) <= 6 and CJK_RUN_RE.fullmatch(w)
            }
        return _JIEBA_FREQ_CACHE

    def _build_unified_dictionary(self) -> None:
        """Populate the unified PrefixDict and fit the CharBMESModel."""
        pd = self.prefix_dict
        bmes_weights: dict[str, float] = {}

        # 1. Base lexicon: prefer explicit Rime LexiconViterbi if supplied; otherwise import jieba's FREQ into DAG
        if self.lexicon and self.lexicon.word_weights:
            for w, wt in self.lexicon.word_weights.items():
                pd.add_word(w, wt)
                bmes_weights[w] = max(bmes_weights.get(w, 0.0), wt)
        elif self.backend in ("auto", "jieba") and self.jieba_mod is not None:
            jfreq = self._load_jieba_freq()
            for w, wt in jfreq.items():
                pd.add_word(w, wt)
            # Fit BMES on a representative high-signal subset (or full dict if compact)
            bmes_weights.update(jfreq)

        # 2. Profile frozen dialect compounds & protected words (always in PrefixDict)
        base_boost = max(pd.total * 0.002, 500.0)
        for w in self.frozen:
            pd.add_word(w, base_boost * 2.0)
            bmes_weights[w] = max(bmes_weights.get(w, 0.0), 5000.0)
        for w in self.protected:
            pd.add_word(w, base_boost * 1.5)
            bmes_weights[w] = max(bmes_weights.get(w, 0.0), 4000.0)

        pd.finalize()
        self._oov_char_emission = -pd.log_total - 4.5
        if self.use_hmm and bmes_weights:
            self.hmm.fit_from_weights(bmes_weights)

    def _positional_score(self, tag: str, start: int, end: int, n: int) -> float:
        prior = self.pos_priors.get(tag)
        if prior is None:
            return 0.0
        bos_s, mid_s, eos_s = prior
        if start == 0 and end == n:
            return (bos_s + eos_s) * 0.5
        if start == 0:
            return bos_s
        if end == n:
            return eos_s
        return mid_s

    def _transition_score(self, prev_tag: str, cur_tag: str) -> float:
        return self.transitions.get((prev_tag, cur_tag), 0.0)

    def build_lattice(self, clause: str) -> list[list[LatticeEdge]]:
        """Construct the full candidate edge lattice for `clause`."""
        n = len(clause)
        lattice: list[list[LatticeEdge]] = [[] for _ in range(n)]
        dag = self.prefix_dict.get_dag(clause)
        freq = self.prefix_dict.freq
        log_total = self.prefix_dict.log_total

        for i in range(n):
            seen_keys: set[tuple[int, str]] = set()

            def add_edge(end: int, word: str, tag: str, emission: float, source: str) -> None:
                key = (end, tag)
                if key in seen_keys:
                    # Keep highest emission if duplicate span+tag
                    for idx, existing in enumerate(lattice[i]):
                        if existing.end == end and existing.tag == tag:
                            if emission > existing.emission:
                                lattice[i][idx] = LatticeEdge(i, end, word, tag, emission, source)
                            return
                seen_keys.add(key)
                lattice[i].append(LatticeEdge(i, end, word, tag, emission, source))

            # 1. Dictionary DAG edges (multi-char & single-char)
            for end_incl in dag[i]:
                end = end_incl + 1
                word = clause[i:end]
                L = end - i
                if L >= 2:
                    if word in self.frozen:
                        em = self._FROZEN_BASE_EMISSION + self._FROZEN_LEN_BONUS * (L - 1)
                        add_edge(end, word, "frozen", em, "frozen")
                    elif word in self.protected:
                        em = self._PROTECTED_BASE_EMISSION + self._PROTECTED_LEN_BONUS * (L - 1)
                        add_edge(end, word, "protected", em, "protected")
                    else:
                        wt = freq.get(word, 0.0)
                        if wt > 0.0:
                            # Soft grammar constraint: penalize unverified lexicon words that straddle functional slots
                            slot_hits = sum(1 for ch in word if ch in self.slot_chars)
                            em = (
                                math.log(wt)
                                - log_total
                                + self._LEX_LEN_BONUS * (L - 1)
                                - self._SLOT_CROSS_PENALTY * slot_hits
                            )
                            add_edge(end, word, "content", em, "lexicon")

            # 2. Single-character functional slot OR content character edge
            ch = clause[i]
            slot_cat = self.char_slot.get(ch)
            if slot_cat is not None:
                add_edge(i + 1, ch, f"slot:{slot_cat}", self._SLOT_BASE_EMISSION, "slot")
            else:
                wt1 = freq.get(ch, 0.0)
                em1 = (math.log(wt1) - log_total) if wt1 > 0.0 else self._oov_char_emission
                # Clamp single-char content emission so OOV chars stay well-scaled relative to functional slots
                em1 = max(min(em1, -6.5), -11.5)
                add_edge(i + 1, ch, "content", em1, "char")

            # 3. Data-driven productive morphological edges (compete globally in Viterbi)
            m = self.morph
            # 3a. AA reduplication (e.g. 卡卡, 慢慢, 白白)
            if (
                m.allow_reduplication
                and i + 2 <= n
                and clause[i] == clause[i + 1]
                and clause[i] not in self.slot_chars
            ):
                add_edge(i + 2, clause[i : i + 2], "content", self._MORPH_REDUP_EMISSION, "morph:redup")
                # AA + diminutive suffix (e.g. 慢慢儿, 闪闪儿, 粒粒儿)
                if i + 3 <= n and clause[i + 2] in m.diminutive_suffixes:
                    add_edge(i + 3, clause[i : i + 3], "content", self._MORPH_DIM_EMISSION, "morph:redup_dim")

            # 3b. Numeral + Classifier (e.g. 两只, 三棵, 一摆)
            if (
                i + 2 <= n
                and clause[i] in m.numerals
                and clause[i + 1] in m.classifiers
                and clause[i] not in self.slot_chars
                and clause[i + 1] not in self.slot_chars
            ):
                add_edge(i + 2, clause[i : i + 2], "content", self._MORPH_NUMCLF_EMISSION, "morph:num_clf")

            # 3c. Compound Sentence-Final Particle at clause end (e.g. 矣哇, 个啦, 才哇)
            if (
                i + 2 <= n
                and clause[i] in m.sfp_heads
                and clause[i + 1] in m.sfp_tails
                and (i + 2 == n or (i + 3 == n and self.char_slot.get(clause[i + 2]) == "pronoun"))
            ):
                w2 = clause[i : i + 2]
                tag2 = "frozen" if w2 in self.frozen else "slot:structural_final"
                add_edge(i + 2, w2, tag2, self._MORPH_SFP_EMISSION, "morph:sfp")

        return lattice

    def _viterbi_decode(self, clause: str) -> list[ExplainedStep]:
        n = len(clause)
        if n == 0:
            return []
        lattice = self.build_lattice(clause)

        # dp[pos][tag] = best cumulative log-score ending at `pos` with `tag`
        dp: list[dict[str, float]] = [{} for _ in range(n + 1)]
        back: list[dict[str, tuple[int, str, LatticeEdge, float, float]]] = [{} for _ in range(n + 1)]
        dp[0]["BOS"] = 0.0

        for i in range(n):
            if not dp[i]:
                continue
            for prev_tag, prev_score in dp[i].items():
                for edge in lattice[i]:
                    tr = self._transition_score(prev_tag, edge.tag)
                    ps = self._positional_score(edge.tag, edge.start, edge.end, n)
                    cand = prev_score + edge.emission + tr + ps
                    if cand > dp[edge.end].get(edge.tag, _NEG_INF):
                        dp[edge.end][edge.tag] = cand
                        back[edge.end][edge.tag] = (i, prev_tag, edge, tr, ps)

        best_end_tag = max(dp[n].items(), key=lambda kv: kv[1])[0]
        steps: list[ExplainedStep] = []
        pos = n
        cur_tag = best_end_tag
        while pos > 0:
            prev_pos, prev_tag, edge, tr, ps = back[pos][cur_tag]
            steps.append(
                ExplainedStep(
                    token=Token(edge.word, edge.tag),
                    start=edge.start,
                    end=edge.end,
                    source=edge.source,
                    emission=round(edge.emission, 3),
                    transition=round(tr, 3),
                    positional=round(ps, 3),
                    total=round(edge.emission + tr + ps, 3),
                )
            )
            pos = prev_pos
            cur_tag = prev_tag
        steps.reverse()
        return steps

    def _apply_hmm_oov(self, steps: list[ExplainedStep]) -> list[ExplainedStep]:
        """Run BMES HMM Viterbi on consecutive truly-OOV single-char content spans."""
        if not self.use_hmm or not self.hmm.trained:
            return steps
        freq = self.prefix_dict.freq
        out: list[ExplainedStep] = []
        i = 0
        m = len(steps)
        while i < m:
            st = steps[i]
            # Collect runs of consecutive single-char content tokens
            if st.token.tag == "content" and len(st.token.text) == 1:
                j = i
                has_oov = False
                while j < m and steps[j].token.tag == "content" and len(steps[j].token.text) == 1:
                    if freq.get(steps[j].token.text, 0.0) <= 0.0:
                        has_oov = True
                    j += 1
                run_len = j - i
                # Only invoke HMM when at least one char in the span is truly OOV
                if run_len >= 2 and has_oov:
                    span = "".join(steps[k].token.text for k in range(i, j))
                    base_start = steps[i].start
                    offset = 0
                    for tok in self.hmm.viterbi_cut(span):
                        tok_len = len(tok)
                        out.append(
                            ExplainedStep(
                                token=Token(tok, "content"),
                                start=base_start + offset,
                                end=base_start + offset + tok_len,
                                source="hmm:bmes" if tok_len >= 2 else "char",
                                emission=0.0,
                                transition=0.0,
                                positional=0.0,
                                total=0.0,
                            )
                        )
                        offset += tok_len
                    i = j
                    continue
            out.append(st)
            i += 1
        return out

    def explain_clause(self, clause: str) -> list[ExplainedStep]:
        """Segment a pure-CJK clause and return the full Viterbi score breakdown per token."""
        steps = self._viterbi_decode(clause)
        return self._apply_hmm_oov(steps)

    def segment_clause_tagged(self, clause: str) -> list[Token]:
        """Segment a pure-CJK clause and annotate each token with its grammar tier."""
        return [step.token for step in self.explain_clause(clause)]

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


# Semantic alias emphasizing the upgraded Grammar-Guided Lattice architecture
GrammarGuidedSegmenter = DialectSegmenter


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
    return DialectSegmenter(
        profile=profile,
        backend=args.backend,
        lexicon=lexicon,
        use_hmm=not getattr(args, "no_hmm", False),
    )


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


def _cmd_explain(args: argparse.Namespace) -> int:
    seg = build_segmenter_from_args(args)
    text = " ".join(args.text) if args.text else sys.stdin.read()
    for clause in CJK_RUN_RE.findall(text):
        steps = seg.explain_clause(clause)
        print(f"=== {clause} ===")
        print("  Result:", " / ".join(s.token.text for s in steps))
        for s in steps:
            print(
                f"  [{s.start}:{s.end}] {s.token.text:<8} "
                f"tag={s.token.tag:<26} src={s.source:<12} "
                f"emit={s.emission:+.2f} trans={s.transition:+.2f} pos={s.positional:+.2f} sum={s.total:+.2f}"
            )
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
    print(f"[{seg.profile.dialect_id}] eval: {passed}/{total} passed (backend={args.backend}, hmm={seg.use_hmm})")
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
        description="Grammar-Guided Dialect Lattice Segmenter (DAG + 2D Viterbi + Char-BMES HMM)"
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
        help="Optional Rime .dict.yaml file(s) for unified DAG lexicon (repeatable)",
    )
    common.add_argument(
        "--backend",
        choices=("auto", "jieba", "lexicon"),
        default="auto",
        help="Dictionary source: auto (Rime dict -> jieba FREQ), jieba (import jieba FREQ), or lexicon (zero-dep)",
    )
    common.add_argument("--no-hmm", action="store_true", help="Disable Char-BMES HMM OOV recognizer")
    common.add_argument("--strip-markdown", action="store_true", help="Strip Markdown markup before clause splitting")
    common.add_argument("--min-len", type=int, default=2, help="Minimum CJK clause length (default: 2)")

    sub = p.add_subparsers(dest="cmd", required=True)

    p_cut = sub.add_parser("cut", parents=[common], help="Segment corpus into tokens")
    p_cut.add_argument("inputs", nargs="*", help="Input files, directories, or '-' for stdin")
    p_cut.add_argument("-o", "--output", default="", help="Output file path (default: stdout)")
    p_cut.add_argument("-f", "--format", choices=("txt", "tsv", "jsonl"), default="txt")
    p_cut.add_argument("--dedup", action="store_true", help="Deduplicate identical clauses")
    p_cut.set_defaults(func=_cmd_cut)

    p_exp = sub.add_parser("explain", parents=[common], help="Explain DAG + Viterbi grammar score breakdown")
    p_exp.add_argument("text", nargs="*", help="Clause(s) to analyze (or read from stdin)")
    p_exp.set_defaults(func=_cmd_explain)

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
