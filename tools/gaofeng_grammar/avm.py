#!/usr/bin/env python3
"""
Core Attribute-Value Matrix (AVM) & Symbolic IR for Gaofeng Hakka Grammar (`gaofeng_grammar`).

Design grounded in:
  - Feature Unification Grammar (HPSG / LFG f-structure)
  - Universal Dependencies (UD_Cantonese-HK) morphosyntactic features
  - Explicit 4-state epistemic status (VALID / VIOLATION / AMBIGUOUS / UNCHECKED)
"""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from typing import Any


class AnalysisStatus(str, Enum):
    VALID = "VALID"             # Parsed & unified with zero rule violations and high lexical coverage
    VIOLATION = "VIOLATION"     # Explicit chapter rule or unification constraint violated
    AMBIGUOUS = "AMBIGUOUS"     # All CJK unknown or high OOV share in longer text
    UNCHECKED = "UNCHECKED"     # Empty / pure ASCII / code-only (no dialect prose to check)


class Severity(str, Enum):
    ERROR = "ERROR"
    WARN = "WARN"
    INFO = "INFO"


@dataclass(frozen=True)
class FeatureSet:
    """Immutable Attribute-Value Matrix (AVM) supporting deterministic feature unification."""
    attrs: tuple[tuple[str, Any], ...] = ()

    @classmethod
    def from_dict(cls, d: dict[str, Any]) -> "FeatureSet":
        return cls(tuple(sorted((k, v) for k, v in d.items() if v is not None)))

    def get(self, key: str, default: Any = None) -> Any:
        for k, v in self.attrs:
            if k == key:
                return v
        return default

    def to_dict(self) -> dict[str, Any]:
        return dict(self.attrs)

    def matches(self, required: dict[str, Any]) -> bool:
        d = self.to_dict()
        for k, v in required.items():
            cur = d.get(k)
            if isinstance(v, (set, frozenset, tuple, list)):
                if cur not in v:
                    return False
            elif cur != v:
                return False
        return True

    def unify(self, other: "FeatureSet") -> "FeatureSet | None":
        """Standard feature unification: returns merged FeatureSet or None on conflict."""
        merged = self.to_dict()
        for k, v in other.attrs:
            if k in merged and merged[k] != v:
                if merged[k] == "ANY":
                    merged[k] = v
                elif v == "ANY":
                    continue
                else:
                    return None
            else:
                merged[k] = v
        return FeatureSet.from_dict(merged)


@dataclass(frozen=True)
class MorphemeReading:
    """One candidate morphosyntactic reading inside a Cohort (FST output)."""
    surface: str
    lemma: str
    pos: str                            # Fine-grained POS (PRON, V, V_MOD, ASP, NEG, CLF, LOC, SFP, ...)
    features: FeatureSet = field(default_factory=FeatureSet)
    pinyin: str = ""
    gloss: str = ""
    provenance: str = "grammar_18ch"    # grammar_18ch | paper_dict | hakka_zon | morph_rule | oov_char | oov_jieba
    chapter_ref: str = ""               # e.g. "§1", "§6", "§10.1"
    confidence: float = 1.0


@dataclass
class Cohort:
    """
    A small-unit span `[start, end)` in the original raw text carrying ALL candidate readings
    (zero premature single-best guessing!).
    """
    surface: str
    start: int                          # Exact 1:1 char offset in original raw_text
    end: int
    readings: list[MorphemeReading] = field(default_factory=list)
    trace: list[str] = field(default_factory=list)

    @property
    def primary(self) -> MorphemeReading | None:
        return self.readings[0] if self.readings else None

    def has_pos(self, pos: str | set[str]) -> bool:
        if isinstance(pos, str):
            return any(r.pos == pos for r in self.readings)
        return any(r.pos in pos for r in self.readings)

    def has_feature(self, key: str, val: Any) -> bool:
        if isinstance(val, (set, frozenset, tuple, list)):
            return any(r.features.get(key) in val for r in self.readings)
        return any(r.features.get(key) == val for r in self.readings)


@dataclass(frozen=True)
class ConstituentNode:
    """Hierarchical phrase or construction node built by the Chart / Unification Parser."""
    label: str                          # e.g. POSS_NP, PASSIVE_ZHE, DISPOSAL_NZIONG, COMP_GO, SFP_CHAIN
    chapter_ref: str                    # Exact chapter citation in 高峰镇客家方言系统语法体系.md
    start_idx: int                      # Cohort start index (inclusive)
    end_idx: int                        # Cohort end index (exclusive)
    char_span: tuple[int, int]          # Exact 1:1 char span in original raw_text
    head_idx: int | None = None
    slots: tuple[tuple[str, int], ...] = ()  # Functional slots (e.g. ("OWNER", 0), ("HEAD", 2))
    features: FeatureSet = field(default_factory=FeatureSet)
    text: str = ""


@dataclass(frozen=True)
class RuleDiagnostic:
    rule_id: str                        # e.g. "GF-CH01-CASE-GEN", "GF-CH10-PASS-BEI"
    chapter_ref: str                    # e.g. "§1", "§10.1"
    severity: Severity
    span: tuple[int, int]               # Exact 1:1 char span in original raw_text
    token_text: str
    message: str


@dataclass
class ClauseAnalysis:
    clause_idx: int
    raw_text: str                       # Includes terminal punctuation `？/！`
    start_offset: int
    cohorts: list[Cohort] = field(default_factory=list)
    constituents: list[ConstituentNode] = field(default_factory=list)
    mood: str = "DECLARATIVE"           # DECLARATIVE | INTERROGATIVE | IMPERATIVE_NEG | EXCLAMATIVE
    diagnostics: list[RuleDiagnostic] = field(default_factory=list)


@dataclass
class AnalysisResult:
    raw_text: str
    oov_mode: str                       # "pure" | "jieba_fallback"
    clauses: list[ClauseAnalysis] = field(default_factory=list)
    clause_links: list[dict[str, Any]] = field(default_factory=list)  # Pass 5 cross-clause correlatives (§12, §17.1)
    diagnostics: list[RuleDiagnostic] = field(default_factory=list)
    checked_cjk_chars: int = 0
    oov_cjk_chars: int = 0

    @property
    def errors(self) -> list[RuleDiagnostic]:
        return [d for d in self.diagnostics if d.severity == Severity.ERROR]

    @property
    def warnings(self) -> list[RuleDiagnostic]:
        return [d for d in self.diagnostics if d.severity == Severity.WARN]

    @property
    def oov_ratio(self) -> float:
        return self.oov_cjk_chars / max(1, self.checked_cjk_chars)

    @property
    def status(self) -> AnalysisStatus:
        if self.errors:
            return AnalysisStatus.VIOLATION
        if self.checked_cjk_chars == 0:
            return AnalysisStatus.UNCHECKED
        if self.oov_cjk_chars == self.checked_cjk_chars or (self.oov_ratio > 0.65 and self.checked_cjk_chars >= 6):
            return AnalysisStatus.AMBIGUOUS
        return AnalysisStatus.VALID

    @property
    def is_valid(self) -> bool:
        return self.status == AnalysisStatus.VALID
