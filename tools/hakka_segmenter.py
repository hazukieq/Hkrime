#!/usr/bin/env python3
"""
Backward-compatible Hakka wrapper over the general `dialect_segmenter.py` training tool.

Loads `tools/profiles/hakka_gaofeng.yaml` as the single source of truth so all linguistic
rules are maintained in one YAML profile (zero duplication).
"""

from __future__ import annotations

from pathlib import Path
import sys

_TOOLS_DIR = Path(__file__).resolve().parent
if str(_TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(_TOOLS_DIR))

from dialect_segmenter import (  # noqa: E402
    CJK_RUN_RE,
    DEFAULT_PROFILE_PATH,
    DialectSegmenter,
    load_profile,
)

HAKKA_PROFILE = load_profile(DEFAULT_PROFILE_PATH)
FROZEN_HAKKA_COMPOUNDS: frozenset[str] = HAKKA_PROFILE.frozen_compounds
FUNCTIONAL_SLOT_CHARS: frozenset[str] = HAKKA_PROFILE.all_slot_chars
PROTECTED_MODERN_PREFIXES: frozenset[str] = HAKKA_PROFILE.protected_words
MAX_FROZEN_LEN: int = max((len(w) for w in FROZEN_HAKKA_COMPOUNDS), default=0)
MAX_PROTECTED_LEN: int = max((len(w) for w in PROTECTED_MODERN_PREFIXES), default=0)

_DEFAULT_SEGMENTER: DialectSegmenter | None = None


def _get_segmenter(jieba_mod=None) -> DialectSegmenter:
    global _DEFAULT_SEGMENTER
    if jieba_mod is not None:
        return DialectSegmenter(HAKKA_PROFILE, backend="jieba", jieba_mod=jieba_mod)
    if _DEFAULT_SEGMENTER is None:
        _DEFAULT_SEGMENTER = DialectSegmenter(HAKKA_PROFILE, backend="auto")
    return _DEFAULT_SEGMENTER


def segment_hakka_clause(clause: str, jieba_mod=None) -> list[str]:
    """Segment a pure-CJK Hakka clause respecting functional slots and frozen compounds."""
    return _get_segmenter(jieba_mod).segment_clause(clause)


def segment_hakka_text(text: str, jieba_mod=None) -> list[list[str]]:
    """Split text into CJK clauses and segment each clause."""
    return _get_segmenter(jieba_mod).segment_text(text, min_clause_len=2)


if __name__ == "__main__":
    from dialect_segmenter import main
    raise SystemExit(main(["eval", "--profile", str(DEFAULT_PROFILE_PATH)]))
