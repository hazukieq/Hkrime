#!/usr/bin/env python3
"""
Local 5-Stage Syntax-Guided Dialect Transcriber (`dialect_transcriber.py`).

Offline Mandarin -> Dialect corpus augmentation engine designed for building `.gram`
language models and on-device neural reranker training data — 100% local, deterministic,
zero external LLM calls, and fully data-driven via YAML transfer profiles.

5-Stage Architecture:
  Stage 1 (`SourceAnalyzer`):
    Segments & POS-tags the Mandarin clause while protecting L0 modern/technical words,
    and detects syntactic construction frames (comparative, disposal, passive, ditransitive,
    negative potential complement, unrealized aspect, pre-verbal `先`, yes/no question, etc.).
  Stage 2 (`LexicalTransferDecider`):
    Applies 4-tier lexical transfer policy (L0 Keep / L1 Functional / L2 Register Content /
    L3 Context Disambiguation) conditioned on register (`formal` vs `colloquial`).
  Stage 3 (`ConstructionRealizer`):
    Performs syntax-guided word-order & frame rewriting to emit primary + alternative
    dialect candidate realizations.
  Stage 4 (`SymbolicGrammarChecker`):
    Runs deterministic case/orthography repairs, residual-Mandarin violation checks, and
    Viterbi lattice coherence scoring via `GrammarGuidedSegmenter` (`dialect_segmenter.py`).
  Stage 5 (`LocalLanguageModelReranker`):
    Scores surviving candidates with a local interpolated Bigram+Trigram LM (trained from
    real dialect reference corpora) + Stage 4 grammar coherence, selecting the optimal
    realization and assigning a quality grade (`A` / `B` / `C`).

Subcommands:
  transcribe  Batch-convert Mandarin text/files/stdin into dialect corpus (txt/tsv/jsonl)
  trace       Print full 5-stage diagnostic trace for sample sentence(s)
  eval        Run golden transfer benchmark cases from the transfer profile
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
from typing import Iterable, Sequence

_TOOLS_DIR = Path(__file__).resolve().parent
if str(_TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(_TOOLS_DIR))

from dialect_segmenter import (  # noqa: E402
    CJK_RUN_RE,
    DialectSegmenter,
    GrammarGuidedSegmenter,
    iter_input_texts,
    load_profile,
    strip_markdown_markup,
)

DEFAULT_TRANSFER_PROFILE = _TOOLS_DIR / "profiles" / "hakka_gaofeng_transfer.yaml"
CLAUSE_SPLIT_RE = re.compile(r"([，。！？；：、\n]+)")


@dataclass(frozen=True)
class SourceToken:
    text: str
    pos: str  # jieba POS tag (e.g. 'r', 'v', 'n', 'a', 'd', 'p', 'u', 'c', 'm', 'q', 'y')


@dataclass(frozen=True)
class TransferDecision:
    src: str
    tgt: str
    level: str  # "L0_KEEP" | "L1_FUNC" | "L2_CONTENT" | "L3_DISAMBIG" | "L0_PASS"
    reason: str
    pos: str


@dataclass(frozen=True)
class CandidateResult:
    text: str
    strategy: str
    ops: list[str]
    repairs: list[str]
    violations: list[str]
    tokens: list[str]
    grammar_score: float
    lm_score: float
    total_score: float
    grade: str  # "A" | "B" | "C"


@dataclass
class ClauseTrace:
    source: str
    register: str
    source_tokens: list[SourceToken]
    detected_frames: list[str]
    decisions: list[TransferDecision]
    candidates: list[CandidateResult]
    best: CandidateResult


@dataclass
class TransferProfile:
    dialect_id: str
    name: str
    version: str
    segmenter_profile_path: Path
    parallel_vocab_paths: tuple[Path, ...]
    parallel_vocab_authority_paths: tuple[Path, ...]
    parallel_vocab_exclude_targets: frozenset[str]
    parallel_vocab_exclude_sources: frozenset[str]
    concept_slots: list[dict]
    l0_keep: frozenset[str]
    l1_functional: dict[str, dict[str, str]]
    l2_content: dict[str, dict[str, str]]
    achievement_verbs: frozenset[str]
    endpoint_verbs: frozenset[str]
    possessive_pronouns: dict[str, dict[str, str]]
    num_clf_prefixes: frozenset[str]
    num_clf_transfer: dict[str, str]
    literary_neg_keep: frozenset[str]
    potential_comp_map: dict[str, str]
    constructions: dict[str, object]
    forbidden_standalone: dict[str, str]
    forbidden_substrings: tuple[str, ...]
    case_repairs: tuple[tuple[str, str], ...]
    golden_transfers: list[dict]


def _normalize_reg_map(raw: dict) -> dict[str, dict[str, str]]:
    out: dict[str, dict[str, str]] = {}
    for k, v in (raw or {}).items():
        if isinstance(v, dict):
            f = str(v.get("formal", v.get("colloquial", k)))
            c = str(v.get("colloquial", f))
            out[str(k)] = {"formal": f, "colloquial": c}
        else:
            s = str(v)
            out[str(k)] = {"formal": s, "colloquial": s}
    return out


def load_transfer_profile(path: str | Path) -> TransferProfile:
    p = Path(path).resolve()
    import yaml  # type: ignore

    data = yaml.safe_load(p.read_text(encoding="utf-8"))
    seg_rel = data.get("segmenter_profile") or "hakka_gaofeng.yaml"
    seg_path = (p.parent / seg_rel).resolve()

    l3 = data.get("l3_disambig") or {}
    gc = data.get("grammar_checker") or {}

    pv_paths: list[Path] = []
    for raw_pv in (data.get("parallel_vocab_files") or []):
        pv_p = Path(str(raw_pv))
        if not pv_p.is_absolute():
            pv_p = (p.parent / pv_p).resolve()
        pv_paths.append(pv_p)

    auth_paths: list[Path] = []
    for raw_ap in (data.get("parallel_vocab_authority_dicts") or []):
        ap = Path(str(raw_ap))
        if not ap.is_absolute():
            ap = (p.parent / ap).resolve()
        auth_paths.append(ap)

    return TransferProfile(
        dialect_id=str(data.get("dialect_id") or p.stem),
        name=str(data.get("name") or p.stem),
        version=str(data.get("version") or "1.0"),
        segmenter_profile_path=seg_path,
        parallel_vocab_paths=tuple(pv_paths),
        parallel_vocab_authority_paths=tuple(auth_paths),
        parallel_vocab_exclude_targets=frozenset(str(w) for w in (data.get("parallel_vocab_exclude_targets") or [])),
        parallel_vocab_exclude_sources=frozenset(str(w) for w in (data.get("parallel_vocab_exclude_sources") or [])),
        concept_slots=list(data.get("concept_slots") or []),
        l0_keep=frozenset(str(w) for w in (data.get("l0_keep") or [])),
        l1_functional=_normalize_reg_map(data.get("l1_functional") or {}),
        l2_content=_normalize_reg_map(data.get("l2_content") or {}),
        achievement_verbs=frozenset(str(w) for w in (l3.get("achievement_verbs") or [])),
        endpoint_verbs=frozenset(str(w) for w in (l3.get("endpoint_verbs") or [])),
        possessive_pronouns={
            str(k): {str(sk): str(sv) for sk, sv in v.items()}
            for k, v in (l3.get("possessive_pronouns") or {}).items()
            if isinstance(v, dict)
        },
        num_clf_prefixes=frozenset(str(l3.get("num_clf_prefixes") or "")),
        num_clf_transfer={str(k): str(v) for k, v in (l3.get("num_clf_transfer") or {}).items()},
        literary_neg_keep=frozenset(str(w) for w in (l3.get("literary_neg_keep") or [])),
        potential_comp_map={str(k): str(v) for k, v in (l3.get("potential_comp_map") or {}).items()},
        constructions=dict(data.get("constructions") or {}),
        forbidden_standalone={str(k): str(v) for k, v in (gc.get("forbidden_standalone") or {}).items()},
        forbidden_substrings=tuple(str(x) for x in (gc.get("forbidden_substrings") or [])),
        case_repairs=tuple((str(a), str(b)) for a, b in (gc.get("case_repairs") or [])),
        golden_transfers=list(data.get("golden_transfers") or []),
    )


def _load_authority_lexicon(paths: Sequence[str | Path]) -> frozenset[str]:
    """Load dialect words from authority Rime dict YAML/TSV files for conflict tie-breaking."""
    words: set[str] = set()
    for raw_p in paths:
        p = Path(raw_p)
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line or line.startswith("#") or "\t" not in line:
                continue
            w = line.split("\t", 1)[0].strip()
            if w and CJK_RUN_RE.fullmatch(w):
                words.add(w)
    return frozenset(words)


_ORTHOGRAPHY_NORMALIZE: tuple[tuple[str, str], ...] = (
    ("昌年婆", "丈人婆"),
    ("昌年佬", "丈人佬"),
    ("尔人", "汝人"),
    ("木该", "木該"),
    ("恁久", "佇久"),
    ("恁多", "佇多"),
    ("忘记开了", "忘记开矣"),
    ("惗倒了", "惗倒矣"),
)


def _normalize_orthography(word: str) -> str:
    for old, new in _ORTHOGRAPHY_NORMALIZE:
        if old in word:
            word = word.replace(old, new)
    return word


def load_parallel_vocab(
    paths: Sequence[str | Path],
    blocked: frozenset[str] = frozenset(),
    authority_dicts: Sequence[str | Path] = (),
    exclude_targets: frozenset[str] = frozenset(),
    exclude_sources: frozenset[str] = frozenset(),
) -> dict[str, str]:
    """
    Scientifically curate clean, unambiguous 2-4 char Mandarin -> Dialect lexical pairs
    from reference parallel glossaries (TSV: col0=dialect_word, col3=mandarin_gloss).
    Four quality gates prevent mechanical pollution:
      1. Skip entries whose gloss carries parenthetical contextual restrictions (e.g. `叉子（六指儿）`).
      2. Self-identity protection: if `M -> M` exists in the glossary (e.g. `平原 -> 平原`),
         never overwrite `M` with a narrower dialect synonym.
      3. Multi-target conflict resolution: if `M` maps to multiple dialect words, only accept
         a unique winner attested in `authority_dicts`; otherwise drop rather than guess.
      4. Explicit declarative exclusions (`exclude_sources`, `exclude_targets`, `blocked`).
    """
    auth_lex = _load_authority_lexicon(authority_dicts)
    all_blocked = blocked | exclude_sources
    bad_markers = ("的", "一种", "指", "用来", "用于", "称", "某", "比喻", "形容")

    self_identity: set[str] = set()
    candidates: dict[str, set[str]] = collections.defaultdict(set)

    for raw_p in paths:
        p = Path(raw_p)
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line or line.startswith("#") or "\t" not in line:
                continue
            parts = line.split("\t")
            if len(parts) < 4:
                continue
            dial = _normalize_orthography(parts[0].strip())
            gloss = parts[3].strip()
            if not dial or not gloss or len(dial) > 4 or dial in exclude_targets:
                continue
            # Gate 1: Skip glosses with parenthetical contextual restrictions / examples
            # (still record exact self-identity if present before parens)
            has_paren = ("（" in gloss or "(" in gloss)
            clean = re.sub(r"[（(][^）)]*[）)]", "", gloss).strip()
            if not clean:
                continue
            for cand in re.split(r"[、，,/；;]", clean):
                m = cand.strip()
                if not (2 <= len(m) <= 4 and CJK_RUN_RE.fullmatch(m)):
                    continue
                if m == dial:
                    self_identity.add(m)
                    continue
                if has_paren:
                    continue
                if (
                    m not in all_blocked
                    and not any(bm in m for bm in bad_markers)
                    and len(dial) <= len(m) + 2
                ):
                    candidates[m].add(dial)

    pairs: dict[str, str] = {}
    for m, dials in candidates.items():
        # Gate 2: Never override a Mandarin word that is natively identical in the glossary
        if m in self_identity:
            continue
        if len(dials) == 1:
            pairs[m] = next(iter(dials))
        elif auth_lex:
            # Gate 3: Resolve multi-target collision only if authority lexicon uniquely attests one
            attested = [d for d in dials if d in auth_lex]
            if len(attested) == 1:
                pairs[m] = attested[0]
    return pairs


# ─── Stage 1: Source Analyzer ──────────────────────────────────────────────


class SourceAnalyzer:
    """Mandarin POS tagger + syntactic construction frame detector (100% local)."""

    def __init__(self, profile: TransferProfile, parallel_vocab: dict[str, str] | None = None) -> None:
        self.profile = profile
        self.parallel_vocab = parallel_vocab or {}
        self._concept_trigger_set: frozenset[str] = frozenset(
            str(t) for s in profile.concept_slots for t in (s.get("triggers") or [])
        )
        self._pseg = None
        self._init_posseg()

    def _init_posseg(self) -> None:
        try:
            import jieba  # type: ignore
            import jieba.posseg as pseg  # type: ignore

            jieba.setLogLevel(60)
            # Ensure L0 keep words & multi-char L1/L2/parallel source entries are never shredded by jieba
            for w in self.profile.l0_keep:
                if len(w) >= 2:
                    jieba.add_word(w, freq=50000)
            for w in self.profile.l1_functional:
                if len(w) >= 2:
                    jieba.add_word(w, freq=40000)
            for slot in self.profile.concept_slots:
                for trig in (slot.get("triggers") or []):
                    if len(str(trig)) >= 2:
                        jieba.add_word(str(trig), freq=45000)
            for w in self.profile.l2_content:
                if len(w) >= 2:
                    jieba.add_word(w, freq=35000)
            for w in self.parallel_vocab:
                if len(w) >= 2:
                    jieba.add_word(w, freq=25000)
            # Keep `先` separable from following verb so PRE_ADV_XIAN frame is visible
            jieba.suggest_freq(("先", "做好"), tune=True)
            jieba.suggest_freq(("先", "去"), tune=True)
            jieba.suggest_freq(("先", "吃"), tune=True)
            jieba.suggest_freq(("先", "看"), tune=True)
            jieba.suggest_freq(("学", "了"), tune=True)
            jieba.suggest_freq(("买", "衣服"), tune=True)
            self._pseg = pseg
        except Exception:
            self._pseg = None

    def analyze(self, clause: str) -> tuple[list[SourceToken], list[str]]:
        if self._pseg is not None:
            raw_toks = [SourceToken(w.word, w.flag) for w in self._pseg.cut(clause) if w.word]
        else:
            raw_toks = [SourceToken(ch, "x") for ch in clause]

        # Post-split certain glued Mandarin tokens so construction rules see clean boundaries
        tokens: list[SourceToken] = []
        for tok in raw_toks:
            w = tok.text
            if (
                w in self.profile.l0_keep
                or w in self.profile.l1_functional
                or w in self.profile.l2_content
                or w in self.parallel_vocab
            ):
                tokens.append(tok)
                continue
            # Split `就 / 还 / 也 / 都 + core 1-char verb` generically (e.g. `就要->著爱`, `还要->还爱`, `都要->佟爱`, `就吃->著食`)
            if (
                len(w) == 2
                and w[0] in ("就", "还", "也", "都")
                and w[1] in ("要", "会", "能", "去", "来", "吃", "喝", "说", "看", "找", "拿", "走", "跑", "做", "买", "给", "玩", "想")
                and w not in self.profile.l0_keep
                and w not in self.profile.l1_functional
                and w not in self.profile.l2_content
                and w not in self._concept_trigger_set
            ):
                tokens.append(SourceToken(w[0], "d"))
                tokens.append(SourceToken(w[1], "v"))
                continue
            # Split `很 / 太 / 最 / 挺 / 蛮 + 1-char Adj` generically so NO stem list is ever needed
            # (e.g. `很穷->很+穷->佇穷`, `太晚->太+晚->太迟`, `最亮->最+亮->最光`)
            if (
                len(w) == 2
                and w[0] in ("很", "太", "最", "挺", "蛮")
                and w not in ("太极", "太空", "太平", "太阳", "太太", "太监", "太守", "太后", "太子", "太师", "最初", "最后", "最近", "最终", "挺拔", "挺立", "挺身", "蛮横", "蛮夷")
                and w not in self.profile.l0_keep
                and w not in self.profile.l1_functional
                and w not in self.profile.l2_content
                and w not in self._concept_trigger_set
            ):
                tokens.append(SourceToken(w[0], "d"))
                tokens.append(SourceToken(w[1], "a"))
                continue
            # Split `让 + 人/我/你/他/她/大家` when jieba glues `让人` into a 2-char token
            if w == "让人":
                tokens.append(SourceToken("让", "v"))
                tokens.append(SourceToken("人", "n"))
                continue
            # Split 3-char glued `真是太 / 真是好 / 只是太` (jieba sometimes tags `真是太` as `nr`)
            if len(w) == 3 and w[1] == "是" and w[0] in "真只总都也还":
                tokens.append(SourceToken(w[:2], "d"))
                tokens.append(SourceToken(w[2], "d"))
                continue
            # Split `先 + V...` only when token is verbal (never split nouns like `先期 / 先例 / 先驱`)
            if (
                len(w) >= 2
                and w.startswith("先")
                and tok.pos.startswith("v")
                and w not in ("先生", "先后", "先进", "先前", "先锋", "先期", "先例", "先驱", "先天", "先导")
            ):
                tokens.append(SourceToken("先", "d"))
                tokens.append(SourceToken(w[1:], "v"))
                continue
            # Split `给 + 我/你/他`
            if w in ("给我", "给你", "给他", "给她", "给我们", "给你们", "给他们"):
                tokens.append(SourceToken("给", "p"))
                tokens.append(SourceToken(w[1:], "r"))
                continue
            # Split `我的/你的/他的/我们的...`
            if w in ("我的", "你的", "他的", "她的", "我们的", "你们的", "他们的"):
                tokens.append(SourceToken(w[:-1], "r"))
                tokens.append(SourceToken("的", "uj"))
                continue
            # Split `我/你/他` glued to a verb if jieba merged them, and split `不+Adj` like `不好`
            if len(w) == 2 and w[0] in ("我", "你", "他", "她") and w not in ("我们", "你们", "他们", "她们", "我家", "你家", "他家", "大家"):
                tokens.append(SourceToken(w[0], "r"))
                tokens.append(SourceToken(w[1], "v"))
                continue
            # Split `拿走` -> `拿` + `走` so `拿` transfers to `摞` without dropping directional `走`
            if w == "拿走" and "拿" in self.profile.l2_content:
                tokens.append(SourceToken("拿", "v"))
                tokens.append(SourceToken("走", "v"))
                continue
            # Split `的话` into `的` + `话` (noun head `话` vs conditional `...的话`)
            if w == "的话":
                tokens.append(SourceToken("的", "uj"))
                tokens.append(SourceToken("话", "n"))
                continue
            # Split `V + 了` when glued (e.g. `学了`, `吃了`, `去了`)
            if len(w) == 2 and w.endswith("了") and w not in ("了解", "了结", "了不起", "为了"):
                tokens.append(SourceToken(w[0], "v"))
                tokens.append(SourceToken("了", "ul"))
                continue
            # Split `V + 着` when glued (e.g. `看着`, `听着`)
            if len(w) == 2 and w.endswith("着") and w not in ("着急", "着迷", "着手", "着重", "穿着", "执着", "沉着"):
                tokens.append(SourceToken(w[0], "v"))
                tokens.append(SourceToken("着", "uz"))
                continue
            # Split `V + 完` (2-char `吃完/做完`) and `V + 完 + O` (3-char `吃完饭/上完课`) for §15.1 completive `齐`
            if len(w) == 2 and w.endswith("完") and w not in ("完全", "完美", "完善", "完成", "完整", "完结", "完好", "完毕", "完备"):
                tokens.append(SourceToken(w[0], "v"))
                tokens.append(SourceToken("完", "v"))
                continue
            if len(w) == 3 and w[1] == "完" and w not in self.profile.l0_keep:
                tokens.append(SourceToken(w[0], "v"))
                tokens.append(SourceToken("完", "v"))
                tokens.append(SourceToken(w[2], "n"))
                continue
            # Split `V + 到` when glued and not already in L2
            if len(w) == 2 and w.endswith("到") and (
                w[0] in self.profile.achievement_verbs or w[0] in self.profile.endpoint_verbs
            ):
                tokens.append(SourceToken(w[0], "v"))
                tokens.append(SourceToken("到", "v"))
                continue
            tokens.append(tok)

        # Merge clause-final `了` + `吗` -> `了吗` (unrealized `吂`), and `了` + `吧` -> `了吧` (clean `矣`, no `矣吧`)
        if len(tokens) >= 2 and tokens[-2].text == "了" and tokens[-1].text == "吗":
            tokens[-2:] = [SourceToken("了吗", "y")]
        elif len(tokens) >= 2 and tokens[-2].text == "了" and tokens[-1].text == "吧":
            tokens[-2:] = [SourceToken("了", "ul")]

        frames = self._detect_frames(tokens)
        return tokens, frames

    def _detect_frames(self, tokens: list[SourceToken]) -> list[str]:
        frames: list[str] = []
        words = [t.text for t in tokens]
        if "比" in words and words.index("比") > 0 and words.index("比") < len(words) - 2:
            frames.append("COMPARATIVE")
        if any(t.text == "把" and t.pos == "p" for t in tokens):
            frames.append("DISPOSAL")
        if any((t.text == "被" and t.pos == "p") or t.text == "遭到" for t in tokens):
            frames.append("PASSIVE")
        if "给" in words:
            frames.append("DITRANSITIVE")
        if any(
            (
                len(w) == 3
                and w[1] == "不"
                and w[0] != w[2]
                and w[2] in self.profile.potential_comp_map
                and w not in self.profile.l0_keep
                and w not in ("岂不是", "要不是", "不得不")
            )
            for w in words
        ) or any(
            i + 2 < len(words) and words[i + 1] == "不" and words[i + 2] in self.profile.potential_comp_map
            and tokens[i].pos.startswith("v")
            for i in range(len(words))
        ):
            frames.append("NEG_POTENTIAL")
        if any(w in ("还没", "还没有", "未曾") for w in words):
            frames.append("UNREALIZED")
        if (
            "先" in words
            and words.index("先") < len(words) - 1
            and not any(seq_conj in words for seq_conj in ("再", "然后", "接着", "才"))
        ):
            frames.append("PRE_ADV_XIAN")
        if words and words[-1] in ("吗", "了吗"):
            frames.append("YES_NO_Q")
        if "了" in words:
            frames.append("ASPECT_LE")
        if "着" in words:
            frames.append("PROGRESSIVE")
        if words.count("越") >= 2:
            frames.append("CORRELATIVE_YUE")
        return frames


# ─── Stage 2: Lexical Transfer Decider ─────────────────────────────────────


class LexicalTransferDecider:
    """4-tier lexical transfer policy (L0 Keep / L1 Func / L2 Content+ParallelVocab / L3 Disambig)."""

    def __init__(
        self,
        profile: TransferProfile,
        extra_protected: frozenset[str] = frozenset(),
        parallel_vocab: dict[str, str] | None = None,
    ) -> None:
        self.profile = profile
        self.l0_all = profile.l0_keep | extra_protected
        self.parallel_vocab = parallel_vocab or {}
        # Build concept-slot lookup indexes (trigger -> (slot_name, {formal, colloquial}))
        self._concept_triggers: dict[str, tuple[str, dict[str, str]]] = {}
        self._concept_prefix_rules: list[tuple[str, str, frozenset[str], str]] = []
        for item in profile.concept_slots:
            sname = str(item.get("slot") or "CONCEPT")
            if item.get("triggers"):
                f_val = str(item.get("formal", item.get("colloquial", "")))
                c_val = str(item.get("colloquial", f_val))
                for trig in item["triggers"]:
                    self._concept_triggers[str(trig)] = (sname, {"formal": f_val, "colloquial": c_val})
            elif item.get("prefix") and item.get("stems") and item.get("target_prefix"):
                self._concept_prefix_rules.append(
                    (sname, str(item["prefix"]), frozenset(str(item["stems"])), str(item["target_prefix"]))
                )

    def decide(
        self,
        tokens: list[SourceToken],
        register: str = "formal",
    ) -> list[TransferDecision]:
        decisions: list[TransferDecision] = []
        n = len(tokens)
        i = 0
        while i < n:
            tok = tokens[i]
            w = tok.text
            next_w = tokens[i + 1].text if i + 1 < n else ""
            prev_w = tokens[i - 1].text if i > 0 else ""

            # L3-0: Symmetric A-not-A yes/no question (e.g. `会 + 不会` -> `会无会/会冇会`, `要 + 不要` -> `爱无爱/爱冇爱`)
            if len(w) == 1 and next_w == ("不" + w) and "不" in self.profile.l1_functional:
                v_tgt = self._lookup_inner(w, register)
                neg_tgt = self.profile.l1_functional["不"][register]
                decisions.append(TransferDecision(w + next_w, v_tgt + neg_tgt + v_tgt, "L3_DISAMBIG", f"symmetric_anota:{w}不{w}", tok.pos))
                i += 2
                continue
            if len(w) == 3 and w[1] == "不" and w[0] == w[2] and w not in self._concept_triggers and "不" in self.profile.l1_functional:
                v_tgt = self._lookup_inner(w[0], register)
                neg_tgt = self.profile.l1_functional["不"][register]
                decisions.append(TransferDecision(w, v_tgt + neg_tgt + v_tgt, "L3_DISAMBIG", f"symmetric_anota3:{w}", tok.pos))
                i += 1
                continue

            # L3-1: Possessive pronoun + 的 -> 我个 / 汝 / 渠 / 吾人个 ...
            if w in self.profile.possessive_pronouns and next_w == "的":
                tgt = self.profile.possessive_pronouns[w]["before_de"]
                decisions.append(TransferDecision(w + "的", tgt, "L3_DISAMBIG", "possessive_pron+的", "r"))
                i += 2
                continue

            # L3-1b: Locative demonstrative after `在/到/去/来` (语法体系 §2 `#107 吾在埕，尔在介埕`)
            #   `在这 -> 在埕`, `在那 -> 在介埕`, `在哪 -> 在哪埕` (when not followed by a classifier/noun)
            if (
                w in ("这", "那", "哪")
                and prev_w in ("在", "到", "去", "来")
                and (not next_w or tokens[i + 1].pos.startswith(("v", "d", "u", "y", "c", "p")) or next_w in ("里", "儿"))
            ):
                if next_w in ("里", "儿"):
                    loc = "埕" if (w == "这" and prev_w == "在") else ("亟埕" if w == "这" else ("介埕" if w == "那" else "哪埕"))
                    decisions.append(TransferDecision(w + next_w, loc, "L3_DISAMBIG", f"loc_dem:{prev_w}+{w}{next_w}->{loc}", "r"))
                    i += 2
                    continue
                loc = "埕" if (w == "这" and prev_w == "在") else ("亟埕" if w == "这" else ("介埕" if w == "那" else "哪埕"))
                decisions.append(TransferDecision(w, loc, "L3_DISAMBIG", f"loc_dem:{prev_w}+{w}->{loc}", "r"))
                i += 1
                continue

            # L3-2: Bare pronoun directly before kinship/possession noun (e.g. 我家 -> 我家/吾屋家, 你鞋 -> 汝鞋)
            if w in self.profile.possessive_pronouns and next_w in ("家", "屋家", "鞋", "手", "妈", "爸", "哥", "弟", "姐", "妹"):
                tgt = self.profile.possessive_pronouns[w]["bare"]
                decisions.append(TransferDecision(w, tgt, "L3_DISAMBIG", "possessive_pron+N", "r"))
                i += 1
                continue

            # L3-3: Productive Numeral/Quantifier + Classifier / Time-unit
            # Handles both 2-char (`一天->一日`, `每天->每日`, `两个->两只`) and 4-char parallel (`一天两天->一日两日`, `一个两个->一只两只`)
            if (
                len(w) >= 2
                and w not in self.l0_all
                and w not in self.profile.l1_functional
                and w not in self.profile.l2_content
                and w[-1] in self.profile.num_clf_transfer
                and w[-2] in self.profile.num_clf_prefixes
            ):
                chars = list(w)
                changed_any = False
                for k in range(1, len(chars)):
                    if chars[k] in self.profile.num_clf_transfer and chars[k - 1] in self.profile.num_clf_prefixes:
                        chars[k] = self.profile.num_clf_transfer[chars[k]]
                        changed_any = True
                if changed_any:
                    tgt = "".join(chars)
                    decisions.append(TransferDecision(w, tgt, "L3_DISAMBIG", f"num_clf:{w}->{tgt}", tok.pos))
                    i += 1
                    continue
            if (
                w in self.profile.num_clf_transfer
                and prev_w
                and (tokens[i - 1].pos == "m" or prev_w[-1] in self.profile.num_clf_prefixes)
            ):
                new_clf = self.profile.num_clf_transfer[w]
                decisions.append(TransferDecision(w, new_clf, "L3_DISAMBIG", f"num_clf_split:{w}->{new_clf}", tok.pos))
                i += 1
                continue

            # L3-3b: Bare classifier `个` after copula/verb (`是个/真是个/来个/买个`) -> `只`
            if w == "个" and (
                tok.pos == "q"
                or (prev_w and (prev_w.endswith("是") or prev_w in ("来", "有", "买", "做", "找", "拿", "给")))
            ):
                decisions.append(TransferDecision(w, "只", "L3_DISAMBIG", "bare_clf_ge->只", "q"))
                i += 1
                continue

            # L3-4: `到` disambiguation (achievement `倒` vs endpoint `到`)
            if w == "到" and prev_w:
                last_prev = prev_w[-1]
                if last_prev in self.profile.achievement_verbs:
                    decisions.append(TransferDecision(w, "倒", "L3_DISAMBIG", "achievement_dau3", "v"))
                    i += 1
                    continue
                if last_prev in self.profile.endpoint_verbs:
                    decisions.append(TransferDecision(w, "到", "L3_DISAMBIG", "endpoint_dau4", "v"))
                    i += 1
                    continue

            # L3-5: `了` disambiguation (clause-final / reduplicated `V了V了` -> `矣`, post-verbal -> `开`)
            if w == "了":
                is_end = (i == n - 1) or (i == n - 2 and next_w in ("吗", "呢", "吧", "呀", "啊"))
                is_redup_le = (i >= 1 and i + 2 < n and tokens[i + 1].text == prev_w and tokens[i + 2].text == "了")
                if is_end or is_redup_le:
                    sfp = self._reg_val(self.profile.constructions.get("sfp_change"), register, "矣")
                    decisions.append(TransferDecision(w, sfp, "L3_DISAMBIG", "clause_final_le->sfp", "y"))
                else:
                    asp = str(self.profile.constructions.get("aspect_complete") or "开")
                    decisions.append(TransferDecision(w, asp, "L3_DISAMBIG", "post_verbal_le->asp", "u"))
                i += 1
                continue

            # L3-6: `着` progressive -> `紧`
            if w == "着":
                prog = str(self.profile.constructions.get("aspect_progressive") or "紧")
                decisions.append(TransferDecision(w, prog, "L3_DISAMBIG", "progressive_zhe->asp", "u"))
                i += 1
                continue

            # L3-6b: §15.1 Completive `完` after verb -> `齐` (e.g. 吃完 -> 食齐, 上完课 -> 上齐课)
            if w == "完" and prev_w and tokens[i - 1].pos.startswith("v"):
                fin = str(self.profile.constructions.get("aspect_finish") or "齐")
                decisions.append(TransferDecision(w, fin, "L3_DISAMBIG", "completive_wan->齐", "u"))
                i += 1
                continue

            # L3-6c: §15.1 Directional `起来` after verb -> `䟘身来` (e.g. 讲起来 -> 讲䟘身来)
            if w == "起来" and prev_w and tokens[i - 1].pos.startswith("v"):
                decisions.append(TransferDecision(w, "䟘身来", "L3_DISAMBIG", "post_v_qilai->䟘身来", "v"))
                i += 1
                continue

            # L3-6d: §13.1 Human/title noun + `们` -> `N + 渠人` (e.g. 老师们 -> 老师渠人, 大人们 -> 大人渠人)
            if len(w) >= 3 and w.endswith("们") and w not in self.l0_all and w not in self.profile.l1_functional:
                base_n = w[:-1]
                base_tgt = self._lookup_inner(base_n, register)
                decisions.append(TransferDecision(w, base_tgt + "渠人", "L3_DISAMBIG", "plural_men->渠人", "n"))
                i += 1
                continue
            if w == "们" and prev_w and tokens[i - 1].pos.startswith("n"):
                decisions.append(TransferDecision(w, "渠人", "L3_DISAMBIG", "plural_men_split->渠人", "n"))
                i += 1
                continue

            # L3-7: `地` disambiguation: only adverbial `地` (`uv`, preceded by non-quantifier & followed by predicate v/a/d/p) -> `个`
            if w == "地":
                prev_is_num_q = bool(prev_w) and (tokens[i - 1].pos in ("m", "q") or prev_w[-1] in self.profile.num_clf_prefixes or prev_w.endswith("里"))
                next_is_pred = bool(next_w) and tokens[i + 1].pos.startswith(("v", "a", "d", "p"))
                if tok.pos == "uv" and not prev_is_num_q and next_is_pred:
                    decisions.append(TransferDecision(w, "个", "L3_DISAMBIG", "adverbial_de->个", tok.pos))
                else:
                    decisions.append(TransferDecision(w, "地", "L3_DISAMBIG", "nominal_di_keep", tok.pos))
                i += 1
                continue

            # L3-7b: Causative `让` before pronoun/person across ALL registers (语法体系 §15.2 `分/爱 + O + VP`)
            if w == "让" and next_w and tokens[i + 1].pos.startswith(("r", "n")):
                if register == "colloquial" and prev_w not in ("要", "爱", "想", "想要") and next_w != "人":
                    caus = "爱"
                else:
                    caus = "分"
                decisions.append(TransferDecision(w, caus, "L3_DISAMBIG", f"causative_rang->{caus}", tok.pos))
                i += 1
                continue

            # L3-7c: Post-verbal / post-adjectival `点` (split by jieba: `做 + 点`, `吃 + 点`) -> `啲`
            if w == "点" and prev_w and tokens[i - 1].pos.startswith(("v", "a")) and prev_w not in self.profile.num_clf_prefixes:
                decisions.append(TransferDecision(w, "啲", "L3_DISAMBIG", "post_va_dian->啲", "q"))
                i += 1
                continue

            # L0: Strict keep (modern / technical / protected words)
            if w in self.l0_all:
                decisions.append(TransferDecision(w, w, "L0_KEEP", "protected_modern_word", tok.pos))
                i += 1
                continue

            # L1: Exact functional words (always take priority over productive prefix rules, e.g. `多少 -> 几多`)
            if w in self.profile.l1_functional:
                tgt = self.profile.l1_functional[w][register]
                decisions.append(TransferDecision(w, tgt, "L1_FUNC", f"l1_functional({register})", tok.pos))
                i += 1
                continue

            # Concept-Slot Semantic Projection (handles synonymous variants & productive WH+Adj)
            if w in self._concept_triggers:
                sname, reg_map = self._concept_triggers[w]
                tgt = reg_map[register]
                decisions.append(TransferDecision(w, tgt, "L1_CONCEPT", f"concept:{sname}({register})", tok.pos))
                i += 1
                continue
            # Also match 2-token adjacent concept trigger (e.g. `咋` + `回事` -> `該回事`)
            if next_w and (w + next_w) in self._concept_triggers:
                combo = w + next_w
                sname, reg_map = self._concept_triggers[combo]
                tgt = reg_map[register]
                decisions.append(TransferDecision(combo, tgt, "L1_CONCEPT", f"concept_bigram:{sname}({register})", tok.pos))
                i += 2
                continue
            # Productive prefix+stem concept rules (handles both glued 2-char `多久` and split `多 + 远`)
            concept_hit = False
            if len(w) == 2:
                for sname, pref, stems, tgt_pref in self._concept_prefix_rules:
                    if w[0] == pref and w[1] in stems:
                        stem_tgt = self._lookup_inner(w[1], register)
                        decisions.append(
                            TransferDecision(w, tgt_pref + stem_tgt, "L1_CONCEPT", f"concept_prod:{sname}", tok.pos)
                        )
                        i += 1
                        concept_hit = True
                        break
            elif next_w and len(next_w) == 1:
                for sname, pref, stems, tgt_pref in self._concept_prefix_rules:
                    if w == pref and next_w in stems:
                        stem_tgt = self._lookup_inner(next_w, register)
                        decisions.append(
                            TransferDecision(w + next_w, tgt_pref + stem_tgt, "L1_CONCEPT", f"concept_prod_split:{sname}", tok.pos)
                        )
                        i += 2
                        concept_hit = True
                        break
            if concept_hit:
                continue

            # L2: Content dialect lexicon (register-aware)
            # POS guard: nominal `需要` (e.g. `自己的需要`) stays `需要`; only verbal `需要` -> `爱`
            if w == "需要" and (not tok.pos.startswith("v") or prev_w == "的"):
                decisions.append(TransferDecision(w, w, "L0_KEEP", "nominal_xuyao_keep", tok.pos))
                i += 1
                continue
            # Guard: standalone `小` before a multi-char modern noun (`小 + 青年/学生/时候`) stays `小`
            if w == "小" and next_w and len(next_w) >= 2 and tokens[i + 1].pos.startswith(("n", "t")):
                decisions.append(TransferDecision(w, w, "L0_KEEP", "modern_xiao_compound_prefix", tok.pos))
                i += 1
                continue
            if w in self.profile.l2_content:
                tgt = self.profile.l2_content[w][register]
                decisions.append(TransferDecision(w, tgt, "L2_CONTENT", f"l2_content({register})", tok.pos))
                i += 1
                continue

            # L2b: Reference parallel dialect glossary (strictly colloquial-only so modern formal prose stays clean)
            if register == "colloquial" and w in self.parallel_vocab:
                dial_w = self.parallel_vocab[w]
                decisions.append(TransferDecision(w, dial_w, "L2_CONTENT", "parallel_vocab(colloquial)", tok.pos))
                i += 1
                continue

            # L3-8: Generative morphological decomposition for glued Mandarin functional compounds
            #   Avoids piecemeal hardcoding of every `X+是`, `X+的`, `不/没+X`, `这/那/哪+CL(+N)`
            decomp = self._try_morph_decomp(w, tok.pos, register)
            if decomp is not None:
                tgt, reason = decomp
                decisions.append(TransferDecision(w, tgt, "L3_DISAMBIG", reason, tok.pos))
                i += 1
                continue

            # Pass-through content word
            decisions.append(TransferDecision(w, w, "L0_PASS", "content_passthrough", tok.pos))
            i += 1
        return decisions

    def _lookup_inner(self, seg: str, register: str) -> str:
        if seg in self.l0_all:
            return seg
        if seg in self.profile.l1_functional:
            return self.profile.l1_functional[seg][register]
        if seg in self.profile.l2_content:
            return self.profile.l2_content[seg][register]
        return seg

    def _try_morph_decomp(self, w: str, pos: str, register: str) -> tuple[str, str] | None:
        if len(w) < 2 or len(w) > 4 or w in self.l0_all or w in self.profile.literary_neg_keep:
            return None
        # 1. `X + 是` (2-3 chars: 真是->真係, 只是->只係, 而是->而係, 是否是->是否係)
        if len(w) <= 3 and w.endswith("是") and "是" in self.profile.l1_functional:
            prefix = w[:-1]
            if (len(prefix) == 1 and prefix in "真只总都也还便倒才就却更偏仍本而") or prefix in ("是否", "或者", "抑或", "尤其"):
                p_tgt = self._lookup_inner(prefix, register)
                cop_tgt = self.profile.l1_functional["是"][register]
                return p_tgt + cop_tgt, f"morph_x_shi:{w}->{p_tgt+cop_tgt}"
        # 1b. `有没有` / `什么样` productive functional compounds
        if w == "有没有" and "没有" in self.profile.l1_functional:
            neg_y = self.profile.l1_functional["没有"][register]
            return "有" + neg_y, f"morph_you_meiyou:{w}->有{neg_y}"
        if w == "什么样" and "什么" in self.profile.l1_functional:
            wh = self.profile.l1_functional["什么"][register]
            return wh + "样", f"morph_shenmeyang:{w}->{wh}样"
        # 2. `X + 的` (e.g. 真的->真个, 好的->好个, 有的->有个, 别的->别个)
        if len(w) == 2 and w[1] == "的" and "的" in self.profile.l1_functional:
            prefix = w[0]
            if prefix in "真好有别大小新老红白黑多":
                p_tgt = self._lookup_inner(prefix, register)
                de_tgt = self.profile.l1_functional["的"][register]
                return p_tgt + de_tgt, f"morph_x_de:{w}->{p_tgt+de_tgt}"
        # 2b. `Adj/V + 点(儿)` -> `Adj/V + 啲(儿)` (语法体系 §13.2 `早啲儿/快啲/慢啲/做啲/食啲/买啲`)
        if len(w) <= 3 and w.endswith(("点", "点儿")) and w not in ("一点", "两点", "三点", "四点", "五点", "六点", "七点", "八点", "九点", "十点", "重点", "优点", "缺点", "特点", "观点", "焦点", "热点", "考点", "盲点", "起点", "终点", "节点", "要点", "难点", "亮点", "污点", "冰点", "沸点", "弱点", "卖点", "看点", "痛点", "拐点", "盘点", "清点", "指点", "点点"):
            stem = w[:-2] if w.endswith("点儿") else w[:-1]
            if len(stem) == 1 and stem in "早晚快慢大小多少长短高低远近好轻重软硬松紧亮黑热冷清做吃喝买看读听写讲拿找学玩给放加减留省":
                s_tgt = self._lookup_inner(stem, register)
                sfx = "啲儿" if w.endswith("点儿") or stem == "早" else "啲"
                return s_tgt + sfx, f"morph_adj_v_dian:{w}->{s_tgt+sfx}"
        # 3. `不 / 没 + rest` (2-4 chars, POS-gated: excludes idioms `pos == "i"` like 不可思议/不知所措)
        if w[0] in ("不", "没") and w[0] in self.profile.l1_functional and pos != "i":
            # Do not split 3-char V+不+C potential complements here (Stage 3 handles them)
            if not (len(w) == 3 and w[1] == "不"):
                neg_tgt = self.profile.l1_functional[w[0]][register]
                rest = w[1:]
                rest_tgt = self._lookup_inner(rest, register)
                if len(w) in (2, 3, 4):
                    return neg_tgt + rest_tgt, f"morph_neg_prefix:{w[0]}+{rest}"
        # 4. Demonstrative prefix `这 / 那 / 哪` (2-3 chars, e.g. 这边->亟边, 那本书->介本书)
        if w[0] in ("这", "那", "哪") and w[0] in self.profile.l1_functional:
            dem_tgt = self.profile.l1_functional[w[0]][register]
            if len(w) == 2:
                clf_or_stem = self.profile.num_clf_transfer.get(w[1], w[1])
                return dem_tgt + clf_or_stem, f"morph_dem2:{w}->{dem_tgt+clf_or_stem}"
            if len(w) == 3:
                clf_ch = self.profile.num_clf_transfer.get(w[1], w[1])
                return dem_tgt + clf_ch + w[2], f"morph_dem3:{w}->{dem_tgt+clf_ch+w[2]}"
        return None

    @staticmethod
    def _reg_val(entry: object, register: str, default: str) -> str:
        if isinstance(entry, dict):
            return str(entry.get(register, entry.get("formal", default)))
        return str(entry) if entry else default


# ─── Stage 3: Construction Realizer ────────────────────────────────────────


class ConstructionRealizer:
    """Rewrites grammatical construction frames and emits primary + alternative candidates."""

    def __init__(self, profile: TransferProfile) -> None:
        self.profile = profile

    _NP_POS_PREFIXES = ("n", "r", "m", "q", "t", "f", "b", "s", "l", "z")
    _COMMON_ADJ_CHARS = frozenset("高矮大小长短快慢早晚多少远近重轻贵好坏强弱冷热深浅厚薄宽窄胖瘦新旧美丑亮暗甜苦酸辣咸淡香臭")

    @classmethod
    def _is_adj_token(cls, src: str, pos: str) -> bool:
        if pos.startswith("a"):
            return True
        if len(src) == 1 and src in cls._COMMON_ADJ_CHARS:
            return True
        return False

    @classmethod
    def _is_pure_np_span(cls, span: list[tuple[str, str, str]]) -> bool:
        if not span or len(span) > 4:
            return False
        for src, _, pos in span:
            if pos.startswith("v") or pos in ("c", "p", "d", "y"):
                return False
            if not (pos.startswith(cls._NP_POS_PREFIXES) or pos in ("uj", "a")):
                return False
        return True

    @classmethod
    def _find_comparative_span(
        cls, seq: list[tuple[str, str, str]], bi_idx: int
    ) -> tuple[int, int] | None:
        """
        Shallow-chunk local comparative span `[bi_idx+1 .. adj_idx)`:
          - `B` must be 1..4 nominal/pronoun/time/modifier tokens.
          - Immediately followed by an adjective `Adj` (optionally preceded by `还/更/要`).
          - Trailing complements (`很多了`) or subsequent clauses (`是咋回事`) stay untouched!
        """
        n = len(seq)
        max_b_end = min(n, bi_idx + 6)
        for j in range(bi_idx + 1, max_b_end):
            src_j, _, pos_j = seq[j]
            if j > bi_idx + 1 and cls._is_adj_token(src_j, pos_j):
                return bi_idx + 1, j
            # Stop scanning if we hit a verb/conjunction/punctuation before finding Adj
            if pos_j.startswith("v") or pos_j in ("c", "y", "p"):
                return None
        return None

    def realize(
        self,
        decisions: list[TransferDecision],
        frames: list[str],
        register: str = "formal",
    ) -> list[tuple[str, str, list[str]]]:
        """Return list of `(candidate_text, strategy_name, applied_ops)`."""
        c = self.profile.constructions
        neg_base = "无" if register == "formal" else "冇"
        sfp_unreal = LexicalTransferDecider._reg_val(c.get("sfp_unrealized"), register, "才")
        sfp_xian = LexicalTransferDecider._reg_val(c.get("sfp_xian"), register, "先")
        sfp_yesno_r = str(c.get("sfp_yesno_realized") or "冇")
        sfp_yesno_u = str(c.get("sfp_yesno_unrealized") or "吂")

        # Work on mutable token list of (src, tgt, pos)
        seq = [(d.src, d.tgt, d.pos) for d in decisions]
        conservative_seq = list(seq)
        did_reorder = False
        ops: list[str] = []
        alt_variants: list[tuple[str, list[tuple[str, str, str]], list[str]]] = []

        # 1. Comparative (shallow-chunked & conservative):
        #    [..., A, 比, B(1..4 NP), Adj, tail...] -> [..., A, Adj, 过, B, tail...]
        if "COMPARATIVE" in frames:
            for idx, (src, _, _) in enumerate(seq):
                if src == "比" and 0 < idx < len(seq) - 2:
                    span = self._find_comparative_span(seq, idx)
                    if span is None:
                        continue
                    b_start, adj_idx = span
                    b_toks = seq[b_start:adj_idx]
                    adj_tok = seq[adj_idx]
                    tail = seq[adj_idx + 1 :]
                    marker = str(c.get("comparative_marker") or "过")
                    seq = seq[:idx] + [adj_tok, ("过", marker, "u")] + b_toks + tail
                    b_str = "".join(t[1] for t in b_toks)
                    ops.append(f"COMPARATIVE: 比+{b_str}+{adj_tok[1]} -> {adj_tok[1]}+{marker}+{b_str}")
                    did_reorder = True
                    break

        # 2. Ditransitive (conservative):
        #    Default: `给 -> 分` in-place (never corrupts pre-verbal `给我说...`!).
        #    Only flip `V + 给 + Recip + Obj` -> `V + Obj + 分 + Recip` when Obj is a strict pure NP (1..4 tokens).
        if "DITRANSITIVE" in frames:
            prep = str(c.get("ditransitive_prep") or "分")
            for idx, (src, _, _) in enumerate(seq):
                if src == "给":
                    tail_after_recip = seq[idx + 2 :]
                    can_flip = (
                        idx > 0
                        and idx + 2 < len(seq)
                        and seq[idx - 1][2].startswith("v")
                        and seq[idx + 1][2].startswith(("r", "n"))
                        and self._is_pure_np_span(tail_after_recip)
                    )
                    if can_flip:
                        recip = seq[idx + 1]
                        seq = seq[:idx] + tail_after_recip + [("分", prep, "p"), recip]
                        ops.append(f"DITRANSITIVE: V+给+Recip+Obj -> V+Obj+{prep}+Recip")
                        did_reorder = True
                    else:
                        seq[idx] = ("分", prep, "p")
                        ops.append(f"DITRANSITIVE: 给 -> {prep}")
                    break

        # 3. Negative potential complement: V + 不 + C -> 无/冇 + V + 得 + C (primary) & V + 无/冇 + C (alt)
        if "NEG_POTENTIAL" in frames:
            comp_map = self.profile.potential_comp_map
            new_seq: list[tuple[str, str, str]] = []
            alt_seq: list[tuple[str, str, str]] | None = None
            i = 0
            while i < len(seq):
                src, tgt, pos = seq[i]
                if (
                    len(src) == 3
                    and src[1] == "不"
                    and src[0] != src[2]
                    and src[2] in comp_map
                    and src not in ("岂不是", "要不是", "不得不")
                    and tgt == src
                ):
                    v_ch = src[0]
                    if v_ch in self.profile.l2_content:
                        v_ch = self.profile.l2_content[v_ch][register]
                    c_ch = comp_map.get(src[2], src[2])
                    primary_form = f"{neg_base}{v_ch}得{c_ch}"
                    alt_form = f"{v_ch}{neg_base}{c_ch}"
                    if alt_seq is None:
                        alt_seq = list(new_seq)
                    new_seq.append((src, primary_form, "v"))
                    alt_seq.append((src, alt_form, "v"))
                    ops.append(f"NEG_POTENTIAL: {src} -> {primary_form}")
                    i += 1
                    continue
                if i + 2 < len(seq) and seq[i + 1][0] == "不" and seq[i + 2][0] in comp_map and pos.startswith("v"):
                    v_txt = tgt
                    c_txt = comp_map[seq[i + 2][0]]
                    primary_form = f"{neg_base}{v_txt}得{c_txt}"
                    alt_form = f"{v_txt}{neg_base}{c_txt}"
                    if alt_seq is None:
                        alt_seq = list(new_seq)
                    new_seq.append((src + "不" + seq[i + 2][0], primary_form, "v"))
                    alt_seq.append((src + "不" + seq[i + 2][0], alt_form, "v"))
                    ops.append(f"NEG_POTENTIAL: {v_txt}不{seq[i+2][0]} -> {primary_form}")
                    i += 3
                    continue
                new_seq.append((src, tgt, pos))
                if alt_seq is not None:
                    alt_seq.append((src, tgt, pos))
                i += 1
            seq = new_seq
            if alt_seq is not None:
                alt_variants.append(("alt_mid_neg_potential", alt_seq, list(ops) + ["ALT: mid_neg_potential"]))

        # 4. Disposal: 把 -> 穰 (primary) / 拿 (alt)
        if "DISPOSAL" in frames:
            disp_cfg = c.get("disposal_prep") or {}
            prim_p = str(disp_cfg.get("primary", "穰")) if isinstance(disp_cfg, dict) else "穰"
            alt_p = str(disp_cfg.get("alt", "拿")) if isinstance(disp_cfg, dict) else "拿"
            alt_seq = list(seq)
            for idx, (src, _, _) in enumerate(seq):
                if src == "把" and seq[idx][2] == "p":
                    seq[idx] = ("把", prim_p, "p")
                    alt_seq[idx] = ("把", alt_p, "p")
                    ops.append(f"DISPOSAL: 把 -> {prim_p}")
            alt_variants.append(("alt_disposal_na", alt_seq, list(ops) + [f"ALT: disposal->{alt_p}"]))

        # 5. Passive: 被/遭到 -> 着 (primary) / 分 (alt)
        if "PASSIVE" in frames:
            pass_cfg = c.get("passive_prep") or {}
            prim_p = str(pass_cfg.get("primary", "着")) if isinstance(pass_cfg, dict) else "着"
            alt_p = str(pass_cfg.get("alt", "分")) if isinstance(pass_cfg, dict) else "分"
            alt_seq = list(seq)
            for idx, (src, _, _) in enumerate(seq):
                if (src == "被" and seq[idx][2] == "p") or src == "遭到":
                    seq[idx] = (src, prim_p, "p")
                    alt_seq[idx] = (src, alt_p, "p")
                    ops.append(f"PASSIVE: {src} -> {prim_p}")
            alt_variants.append(("alt_passive_bun", alt_seq, list(ops) + [f"ALT: passive->{alt_p}"]))

        # 6. Pre-verbal `先` (compact single-predicate constraint):
        #    Only postpose `先` when remaining span is <= 5 tokens and has no second subject pronoun
        if "PRE_ADV_XIAN" in frames:
            for idx, (src, _, _) in enumerate(seq):
                if src == "先" and idx < len(seq) - 1:
                    after = seq[idx + 1 :]
                    has_second_subj = any(t[2] == "r" and t[0] in ("我", "你", "他", "她", "我们", "你们", "他们") for t in after[1:])
                    if len(after) <= 5 and not has_second_subj:
                        seq = seq[:idx] + after + [("先", sfp_xian, "d")]
                        ops.append(f"POSTPOSE_XIAN: 先+VP -> VP+{sfp_xian}")
                        did_reorder = True
                    break

        # 7. Unrealized aspect: 吂/吂曾 ... + 呢 -> 吂/吂曾 ... + 才
        if "UNREALIZED" in frames and seq:
            if seq[-1][0] == "呢":
                seq[-1] = ("呢", sfp_unreal, "y")
                ops.append(f"UNREALIZED_SFP: 呢 -> {sfp_unreal}")

        # 8. Yes/No question: ... + 吗 / 了吗 -> ... + 冇 / 吂
        if "YES_NO_Q" in frames and seq:
            last_src = seq[-1][0]
            if last_src == "了吗":
                seq[-1] = ("了吗", sfp_yesno_u, "y")
                ops.append(f"YES_NO_Q: 了吗 -> {sfp_yesno_u}")
            elif last_src == "吗":
                q_sfp = sfp_yesno_u if "UNREALIZED" in frames else sfp_yesno_r
                seq[-1] = ("吗", q_sfp, "y")
                ops.append(f"YES_NO_Q: 吗 -> {q_sfp}")

        # 9. Strip redundant `正在` when `紧` already realized
        if "PROGRESSIVE" in frames:
            seq = [t for t in seq if t[0] != "正在"]

        # 10. §16.2 Correlative progression: `越 + X + 越 + Y` -> `紧 + X + 紧 + Y`
        if "CORRELATIVE_YUE" in frames:
            yue_positions = [k for k, t in enumerate(seq) if t[0] == "越"]
            if len(yue_positions) >= 2:
                for k in yue_positions[:2]:
                    seq[k] = ("越", "紧", "d")
                ops.append("CORRELATIVE_YUE: 越...越... -> 紧...紧...")

        # If any structural word-order rewrite ran, also emit a conservative (no-reorder) candidate
        # so Stage 5 LM / neural reranker can veto unnatural reorderings.
        if did_reorder:
            alt_variants.append(("conservative_no_reorder", conservative_seq, ["CONSERVATIVE: no_reorder"]))

        primary_text = "".join(t[1] for t in seq)
        results: list[tuple[str, str, list[str]]] = [(primary_text, "primary", ops)]
        seen_texts = {primary_text}
        for name, a_seq, a_ops in alt_variants:
            txt = "".join(t[1] for t in a_seq)
            if txt not in seen_texts:
                seen_texts.add(txt)
                results.append((txt, name, a_ops))
        return results


# ─── Stage 4: Symbolic Grammar Checker ─────────────────────────────────────


class SymbolicGrammarChecker:
    """Deterministic orthography/case repair + GrammarGuidedSegmenter lattice coherence scorer."""

    def __init__(self, profile: TransferProfile, segmenter: GrammarGuidedSegmenter) -> None:
        self.profile = profile
        self.segmenter = segmenter

    def check_and_repair(self, text: str) -> tuple[str, list[str], list[str], list[str], float]:
        """Returns `(repaired_text, repairs, violations, tokens, grammar_coherence_score)`."""
        repairs: list[str] = []
        s = text

        # 1. Explicit case/collocation repairs from profile
        for bad, good in self.profile.case_repairs:
            if bad in s:
                s = s.replace(bad, good)
                repairs.append(f"case_repair:{bad}->{good}")

        # 2. Deduplicate accidental adjacent identical particles (e.g. `矣矣` -> `矣`, `个个` -> `个`)
        for ch in ("矣", "个", "开", "哇", "先"):
            if ch + ch in s:
                s = s.replace(ch + ch, ch)
                repairs.append(f"dedup:{ch}{ch}->{ch}")

        # 3. Segment with GrammarGuidedSegmenter and repair forbidden standalone Mandarin tokens
        steps = self.segmenter.explain_clause(s)
        rebuilt: list[str] = []
        for st in steps:
            w = st.token.text
            if w in self.profile.forbidden_standalone:
                repl = self.profile.forbidden_standalone[w]
                rebuilt.append(repl)
                repairs.append(f"standalone:{w}->{repl}")
            else:
                rebuilt.append(w)
        if repairs:
            s = "".join(rebuilt)
            steps = self.segmenter.explain_clause(s)

        # 4. Detect remaining hard violations
        violations: list[str] = []
        toks = [st.token.text for st in steps]
        for sub in self.profile.forbidden_substrings:
            if sub in s:
                violations.append(f"forbidden_substr:{sub}")
        for st in steps:
            if st.token.text in self.profile.forbidden_standalone:
                violations.append(f"residual_mandarin:{st.token.text}")
            if st.token.text == "比" and st.token.tag == "content":
                violations.append("residual_comparative_bi")

        # 5. Compute grammar coherence score from Viterbi transition + positional + non-fragmentation
        if not steps:
            return s, repairs, violations, toks, 0.0
        trans_sum = sum(st.transition for st in steps)
        pos_sum = sum(st.positional for st in steps)
        # Reward dialect grammar richness (frozen + slot coverage) and penalize excessive OOV single chars
        n_toks = len(steps)
        n_oov_char = sum(1 for st in steps if st.source == "char")
        grammar_score = (trans_sum + pos_sum) / n_toks - 0.15 * (n_oov_char / n_toks)
        return s, repairs, violations, toks, round(grammar_score, 4)


# ─── Stage 5: Local N-gram Language Model Reranker ─────────────────────────


class LocalNgramLM:
    """Zero-dependency interpolated Bigram+Trigram LM for local candidate reranking."""

    def __init__(self, segmenter: GrammarGuidedSegmenter) -> None:
        self.segmenter = segmenter
        self.uni: collections.Counter[str] = collections.Counter()
        self.bi: collections.Counter[tuple[str, str]] = collections.Counter()
        self.tri: collections.Counter[tuple[str, str, str]] = collections.Counter()
        self.total_uni = 0
        self.trained = False

    def fit_clauses(self, clauses: Iterable[Sequence[str]]) -> int:
        n_clauses = 0
        for toks in clauses:
            if not toks:
                continue
            n_clauses += 1
            padded = ["<BOS>", "<BOS>"] + list(toks) + ["<EOS>"]
            for t in toks:
                self.uni[t] += 1
                self.total_uni += 1
            for i in range(1, len(padded)):
                self.bi[(padded[i - 1], padded[i])] += 1
            for i in range(2, len(padded)):
                self.tri[(padded[i - 2], padded[i - 1], padded[i])] += 1
        self.trained = self.total_uni > 0
        return n_clauses

    def fit_files(self, paths: Sequence[str | Path]) -> int:
        clauses: list[list[str]] = []
        for p in paths:
            path_obj = Path(p)
            if not path_obj.exists():
                continue
            raw = path_obj.read_text(encoding="utf-8", errors="ignore")
            for line in raw.splitlines():
                # Handle TSV corpus files (3-col qzone/pure TSV or 6-col grammar example TSV -> last col)
                if "\t" in line:
                    cols = line.split("\t")
                    if len(cols) >= 3:
                        line = cols[-1]
                clauses.extend(self.segmenter.segment_text(line, min_clause_len=2))
        return self.fit_clauses(clauses)

    def score_tokens(self, tokens: Sequence[str]) -> float:
        """Mean interpolated log-probability per token."""
        if not self.trained or not tokens:
            return 0.0
        v_size = max(len(self.uni), 1)
        padded = ["<BOS>", "<BOS>"] + list(tokens) + ["<EOS>"]
        total_lp = 0.0
        for i in range(2, len(padded)):
            w0, w1, w2 = padded[i - 2], padded[i - 1], padded[i]
            p1 = (self.uni[w2] + 0.5) / (self.total_uni + 0.5 * v_size)
            bi_denom = self.uni[w1] if w1 != "<BOS>" else self.bi[("<BOS>", "<BOS>")] + 1
            p2 = (self.bi[(w1, w2)] + 0.2) / (bi_denom + 0.2 * v_size) if bi_denom > 0 else p1
            tri_denom = self.bi[(w0, w1)]
            p3 = (self.tri[(w0, w1, w2)] + 0.1) / (tri_denom + 0.1 * v_size) if tri_denom > 0 else p2
            p = 0.50 * p3 + 0.35 * p2 + 0.15 * p1
            total_lp += math.log(max(p, 1e-12))
        return round(total_lp / (len(tokens) + 1), 4)


class NeuralCharGRULM:
    """
    Optional local PyTorch CharGRU language model scorer (zero hard dependency).
    Scores candidate dialect clauses with mean per-char log-probability under the `<HAKKA>`
    (or dialect language) prefix to catch unnatural word-order / fluency anomalies.
    """

    def __init__(self, checkpoint_path: str | Path, vocab_path: str | Path, lang_token: str = "<HAKKA>") -> None:
        self.ready = False
        self._model = None
        self._vocab: dict[str, int] = {}
        self._lang_id = 3
        self._unk_id = 1
        self._eos_id = 4
        self._torch = None
        cp = Path(checkpoint_path)
        vp = Path(vocab_path)
        if not (cp.exists() and vp.exists()):
            return
        try:
            import torch  # type: ignore
            import torch.nn as nn  # type: ignore

            ckpt = torch.load(cp, map_location="cpu", weights_only=False)
            vocab = json.loads(vp.read_text(encoding="utf-8"))
            vsize = int(ckpt["vocab_size"])
            edim = int(ckpt["embed_dim"])
            hdim = int(ckpt["hidden_dim"])
            nlayers = int(ckpt["num_layers"])

            has_proj_bias = "proj.bias" in ckpt["state_dict"]

            class _CharGRU(nn.Module):
                def __init__(self) -> None:
                    super().__init__()
                    self.embed = nn.Embedding(vsize, edim, padding_idx=0)
                    self.gru = nn.GRU(edim, hdim, num_layers=nlayers, batch_first=True)
                    self.proj = nn.Linear(hdim, edim, bias=has_proj_bias)
                    self.out_bias = nn.Parameter(torch.zeros(vsize))

                def forward(self, x):
                    e = self.embed(x)
                    out, _ = self.gru(e)
                    h = self.proj(out)
                    return torch.matmul(h, self.embed.weight.t()) + self.out_bias

            model = _CharGRU()
            model.load_state_dict(ckpt["state_dict"], strict=True)
            model.eval()
            self._model = model
            self._vocab = vocab
            self._lang_id = int(vocab.get(lang_token, 3))
            self._unk_id = int(vocab.get("<UNK>", 1))
            self._eos_id = int(vocab.get("<EOS>", 4))
            self._torch = torch
            self.ready = True
        except Exception:
            self.ready = False

    def score_text(self, text: str) -> float:
        """Mean per-character log-probability under `<HAKKA>` conditioning (higher is more fluent)."""
        if not self.ready or not text:
            return 0.0
        torch = self._torch
        ids = [self._lang_id] + [self._vocab.get(ch, self._unk_id) for ch in text] + [self._eos_id]
        if len(ids) < 3:
            return 0.0
        with torch.no_grad():
            x = torch.tensor([ids[:-1]], dtype=torch.long)
            y = torch.tensor([ids[1:]], dtype=torch.long)
            logits = self._model(x)
            log_probs = torch.log_softmax(logits, dim=-1)
            tok_lp = log_probs.gather(-1, y.unsqueeze(-1)).squeeze(-1)
            return round(float(tok_lp.mean().item()), 4)


# ─── Unified 5-Stage Orchestrator ──────────────────────────────────────────


class DialectTranscriber:
    """Full 5-stage local syntax-guided Mandarin -> Dialect transcriber."""

    def __init__(
        self,
        transfer_profile: TransferProfile,
        lm_corpus_paths: Sequence[str | Path] = (),
        extra_parallel_vocabs: Sequence[str | Path] = (),
        neural_lm_path: str | Path | None = None,
        neural_vocab_path: str | Path | None = None,
    ) -> None:
        self.profile = transfer_profile
        seg_profile = load_profile(transfer_profile.segmenter_profile_path)
        self.segmenter = GrammarGuidedSegmenter(seg_profile, backend="auto")
        blocked = (
            transfer_profile.l0_keep
            | frozenset(transfer_profile.l1_functional.keys())
            | frozenset(transfer_profile.l2_content.keys())
            | transfer_profile.literary_neg_keep
        )
        pv_paths = list(transfer_profile.parallel_vocab_paths) + list(extra_parallel_vocabs)
        self.parallel_vocab = load_parallel_vocab(
            pv_paths,
            blocked=blocked,
            authority_dicts=transfer_profile.parallel_vocab_authority_paths,
            exclude_targets=transfer_profile.parallel_vocab_exclude_targets,
            exclude_sources=transfer_profile.parallel_vocab_exclude_sources,
        )
        self.analyzer = SourceAnalyzer(transfer_profile, parallel_vocab=self.parallel_vocab)
        self.decider = LexicalTransferDecider(transfer_profile, parallel_vocab=self.parallel_vocab)
        self.realizer = ConstructionRealizer(transfer_profile)
        self.checker = SymbolicGrammarChecker(transfer_profile, self.segmenter)
        self.lm = LocalNgramLM(self.segmenter)
        if lm_corpus_paths:
            self.lm.fit_files(lm_corpus_paths)
        self.neural_lm: NeuralCharGRULM | None = None
        if neural_lm_path and neural_vocab_path:
            nlm = NeuralCharGRULM(neural_lm_path, neural_vocab_path)
            if nlm.ready:
                self.neural_lm = nlm

    def transcribe_clause(self, clause: str, register: str = "formal") -> ClauseTrace:
        # Stage 1: Parse & detect frames
        src_toks, frames = self.analyzer.analyze(clause)
        # Stage 2: 4-tier lexical transfer decision
        decisions = self.decider.decide(src_toks, register=register)
        # Stage 3: Construction realization (primary + alternatives)
        raw_cands = self.realizer.realize(decisions, frames, register=register)
        # Stage 4 + Stage 5: Symbolic grammar check + local/neural LM rerank
        scored: list[CandidateResult] = []
        for raw_txt, strategy, ops in raw_cands:
            repaired, repairs, violations, toks, gram_sc = self.checker.check_and_repair(raw_txt)
            if self.neural_lm is not None:
                lm_sc = self.neural_lm.score_text(repaired)
                total = 0.55 * lm_sc + 0.45 * gram_sc
            elif self.lm.trained:
                lm_sc = self.lm.score_tokens(toks)
                total = 0.35 * lm_sc + 0.65 * gram_sc
            else:
                lm_sc = 0.0
                total = gram_sc
            if strategy == "primary":
                total += 0.25
            elif strategy == "conservative_no_reorder":
                # Conservative baseline wins only if primary reorder significantly hurts LM fluency
                total -= 0.15
            total -= 3.0 * len(violations)
            # Fluency anomaly guard when neural LM is active (severe anomaly => logp < -6.5)
            low_fluency = self.neural_lm is not None and lm_sc < -6.5
            if not violations and not low_fluency and gram_sc >= 0.0:
                grade = "A"
            elif not violations and not low_fluency:
                grade = "B"
            else:
                grade = "C"
            scored.append(
                CandidateResult(
                    text=repaired,
                    strategy=strategy,
                    ops=ops,
                    repairs=repairs,
                    violations=violations,
                    tokens=toks,
                    grammar_score=gram_sc,
                    lm_score=lm_sc,
                    total_score=round(total, 4),
                    grade=grade,
                )
            )
        scored.sort(key=lambda c: (-c.total_score, c.strategy != "primary"))
        return ClauseTrace(
            source=clause,
            register=register,
            source_tokens=src_toks,
            detected_frames=frames,
            decisions=decisions,
            candidates=scored,
            best=scored[0],
        )

    def transcribe_sentence(self, text: str, register: str = "formal") -> tuple[str, list[ClauseTrace]]:
        """Transcribe a multi-clause sentence preserving original punctuation."""
        parts = CLAUSE_SPLIT_RE.split(text.strip())
        out_chunks: list[str] = []
        traces: list[ClauseTrace] = []
        for part in parts:
            if not part:
                continue
            if CLAUSE_SPLIT_RE.fullmatch(part):
                out_chunks.append(part)
            elif CJK_RUN_RE.search(part):
                tr = self.transcribe_clause(part, register=register)
                traces.append(tr)
                out_chunks.append(tr.best.text)
            else:
                out_chunks.append(part)
        return "".join(out_chunks), traces


# ─── CLI ───────────────────────────────────────────────────────────────────


def _build_transcriber(args: argparse.Namespace) -> DialectTranscriber:
    prof = load_transfer_profile(args.profile)
    lm_paths = list(getattr(args, "lm_corpus", []) or [])
    nlm_p = getattr(args, "neural_lm", "") or None
    nvoc_p = getattr(args, "neural_vocab", "") or None
    return DialectTranscriber(prof, lm_corpus_paths=lm_paths, neural_lm_path=nlm_p, neural_vocab_path=nvoc_p)


def _cmd_trace(args: argparse.Namespace) -> int:
    tr = _build_transcriber(args)
    text = " ".join(args.text) if args.text else sys.stdin.read().strip()
    registers = ("formal", "colloquial") if args.register == "both" else (args.register,)
    for reg in registers:
        result, traces = tr.transcribe_sentence(text, register=reg)
        print(f"================ [{reg.upper()}] ================")
        print(f"源句: {text}")
        print(f"译句: {result}")
        for ct in traces:
            print(f"\n  [Stage 1 成分与构式] frames={ct.detected_frames or ['NONE']}")
            print("    " + "  ".join(f"{t.text}/{t.pos}" for t in ct.source_tokens))
            print("  [Stage 2 词项分级转化]")
            for d in ct.decisions:
                arrow = f"{d.src} -> {d.tgt}" if d.src != d.tgt else f"{d.src} (保留)"
                print(f"    {arrow:<18} [{d.level:<11}] {d.reason}")
            print("  [Stage 3-5 候选生成、文法校正与重审]")
            for idx, c in enumerate(ct.candidates):
                mark = "★" if idx == 0 else " "
                print(
                    f"    {mark} ({c.strategy}) {c.text}  "
                    f"[grade={c.grade} total={c.total_score:+.3f} gram={c.grammar_score:+.3f} lm={c.lm_score:+.3f}]"
                )
                if c.ops:
                    print(f"       构式重排: {'; '.join(c.ops)}")
                if c.repairs:
                    print(f"       自动校正: {', '.join(c.repairs)}")
                if c.violations:
                    print(f"       文法告警: {', '.join(c.violations)}")
                print(f"       分词回环: {' / '.join(c.tokens)}")
    return 0


def _cmd_transcribe(args: argparse.Namespace) -> int:
    tr = _build_transcriber(args)
    grade_rank = {"A": 3, "B": 2, "C": 1}
    min_rank = grade_rank[args.min_grade]
    out_stream = open(args.output, "w", encoding="utf-8") if args.output else sys.stdout
    written = 0
    skipped = 0
    try:
        for _, raw in iter_input_texts(args.inputs):
            cleaned = strip_markdown_markup(raw) if args.strip_markdown else raw
            for line in cleaned.splitlines():
                s = line.strip()
                if not s or not CJK_RUN_RE.search(s):
                    continue
                regs = ("formal", "colloquial") if args.register == "both" else (args.register,)
                for reg in regs:
                    res, traces = tr.transcribe_sentence(s, register=reg)
                    worst_grade = min((t.best.grade for t in traces), key=lambda g: grade_rank[g], default="A")
                    if grade_rank[worst_grade] < min_rank:
                        skipped += 1
                        continue
                    written += 1
                    if args.format == "txt":
                        out_stream.write(res + "\n")
                    elif args.format == "tsv":
                        out_stream.write(f"{reg}\t{worst_grade}\t{s}\t{res}\n")
                    elif args.format == "jsonl":
                        rec = {
                            "src": s,
                            "tgt": res,
                            "register": reg,
                            "grade": worst_grade,
                            "tokens": [tok for t in traces for tok in t.best.tokens],
                            "frames": [f for t in traces for f in t.detected_frames],
                        }
                        out_stream.write(json.dumps(rec, ensure_ascii=False) + "\n")
    finally:
        if args.output:
            out_stream.close()
    if args.output:
        print(f"Done: wrote {written} sentences (filtered {skipped} below grade {args.min_grade}) -> {args.output}")
    return 0


def _cmd_eval(args: argparse.Namespace) -> int:
    tr = _build_transcriber(args)
    cases = tr.profile.golden_transfers
    passed = 0
    failures: list[str] = []
    for item in cases:
        src = str(item["src"])
        reg = str(item.get("register", "formal"))
        out, traces = tr.transcribe_sentence(src, register=reg)
        errs: list[str] = []
        for req in item.get("must_contain") or []:
            if req not in out:
                errs.append(f"missing {req!r}")
        for forb in item.get("must_not_contain") or []:
            if forb in out:
                errs.append(f"forbidden {forb!r}")
        for ct in traces:
            if ct.best.violations:
                errs.append(f"violations={ct.best.violations}")
        if not errs:
            passed += 1
        else:
            failures.append(f"[FAIL] ({reg}) {src} -> {out} ({', '.join(errs)})")
    print(f"[{tr.profile.dialect_id}] transfer eval: {passed}/{len(cases)} passed (lm_trained={tr.lm.trained})")
    for f in failures:
        print(" ", f)
    return 0 if passed == len(cases) else 1


def build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="Local 5-Stage Syntax-Guided Dialect Transcriber")
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--profile", default=str(DEFAULT_TRANSFER_PROFILE), help="Transfer profile YAML path")
    common.add_argument(
        "--register",
        choices=("formal", "colloquial", "both"),
        default="formal",
        help="Target register: formal (书面雅正体), colloquial (日常口语体), or both",
    )
    common.add_argument(
        "--lm-corpus",
        action="append",
        default=[],
        help="Optional real dialect corpus file(s) to train Stage 5 local n-gram LM reranker",
    )
    common.add_argument(
        "--neural-lm",
        default="",
        help="Optional local CharGRU .pt checkpoint for Stage 5 neural fluency reranking & anomaly guard",
    )
    common.add_argument(
        "--neural-vocab",
        default="",
        help="Vocab JSON path paired with --neural-lm",
    )

    sub = p.add_subparsers(dest="cmd", required=True)

    p_tr = sub.add_parser("transcribe", parents=[common], help="Batch transcribe Mandarin corpus into dialect")
    p_tr.add_argument("inputs", nargs="*", help="Input files, directories, or '-' for stdin")
    p_tr.add_argument("-o", "--output", default="", help="Output path (default: stdout)")
    p_tr.add_argument("-f", "--format", choices=("txt", "tsv", "jsonl"), default="txt")
    p_tr.add_argument("--min-grade", choices=("A", "B", "C"), default="B", help="Minimum quality grade to keep")
    p_tr.add_argument("--strip-markdown", action="store_true")
    p_tr.set_defaults(func=_cmd_transcribe)

    p_tc = sub.add_parser("trace", parents=[common], help="Show full 5-stage diagnostic trace for sentence(s)")
    p_tc.add_argument("text", nargs="*", help="Mandarin sentence(s) to trace")
    p_tc.set_defaults(func=_cmd_trace)

    p_ev = sub.add_parser("eval", parents=[common], help="Run golden transfer benchmark cases")
    p_ev.set_defaults(func=_cmd_eval)

    return p


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
