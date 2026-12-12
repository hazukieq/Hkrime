#!/usr/bin/env python3
"""
Declarative Constraint Grammar (CG-3 Style) Disambiguator in Pure Python.

Implements the VISL CG-3 paradigm:
  - Operates on a sequence of `Cohort`s (each holding all candidate `MorphemeReading`s).
  - Applies ordered `CGRule` (`SELECT` or `REMOVE`) with explicit relative context tests:
      * Exact offsets: `-1`, `+1`, `-2`, `+2`
      * Scanning offsets: `-1*` (scan left), `+1*` (scan right) with explicit `barrier` predicates!
  - Safety invariant (core CG-3 guarantee): a `REMOVE` rule NEVER deletes the last remaining
    reading of a Cohort (prevents catastrophic zero-reading crashes).
  - Records full rule firing trace (`cohort.trace`) for 100% explainable debugging.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Literal

from .avm import Cohort, MorphemeReading


@dataclass(frozen=True)
class ReadingMatcher:
    """Declarative predicate matching a `MorphemeReading` by surface, POS, and/or AVM features."""
    surface: str | frozenset[str] | None = None
    pos: str | frozenset[str] | None = None
    features: tuple[tuple[str, Any], ...] = ()
    negate: bool = False

    def matches(self, r: MorphemeReading) -> bool:
        ok = True
        if self.surface is not None:
            if isinstance(self.surface, str):
                ok = ok and (r.surface == self.surface)
            else:
                ok = ok and (r.surface in self.surface)
        if ok and self.pos is not None:
            if isinstance(self.pos, str):
                ok = ok and (r.pos == self.pos)
            else:
                ok = ok and (r.pos in self.pos)
        if ok and self.features:
            ok = ok and r.features.matches(dict(self.features))
        return (not ok) if self.negate else ok

    def matches_cohort(self, c: Cohort) -> bool:
        if self.negate:
            # Negated cohort test: NO reading in cohort satisfies the inner positive matcher
            pos_m = ReadingMatcher(surface=self.surface, pos=self.pos, features=self.features, negate=False)
            return not any(pos_m.matches(r) for r in c.readings)
        return any(self.matches(r) for r in c.readings)


@dataclass(frozen=True)
class ContextTest:
    """
    CG-3 positional context test relative to the target cohort index `i`:
      - `offset`: e.g. -1, +1, -2, +2
      - `scan`: if True, scans from `i + offset` in the direction of `sign(offset)` up to `max_dist`,
                stopping immediately if a cohort satisfies `barrier`.
      - `matcher`: `ReadingMatcher` that must match the context cohort.
    """
    offset: int
    matcher: ReadingMatcher
    scan: bool = False
    max_dist: int = 5
    barrier: ReadingMatcher | None = None

    def holds(self, cohorts: list[Cohort], i: int) -> bool:
        n = len(cohorts)
        if not self.scan:
            j = i + self.offset
            if j < 0 or j >= n:
                return False
            return self.matcher.matches_cohort(cohorts[j])

        step = 1 if self.offset > 0 else -1
        j = i + self.offset
        steps = 0
        while 0 <= j < n and steps < self.max_dist:
            if self.matcher.matches_cohort(cohorts[j]):
                return True
            if self.barrier is not None and self.barrier.matches_cohort(cohorts[j]):
                return False
            j += step
            steps += 1
        return False


@dataclass(frozen=True)
class CGRule:
    """Declarative Constraint Grammar rule (SELECT or REMOVE)."""
    rule_id: str
    chapter_ref: str
    action: Literal["SELECT", "REMOVE"]
    target: ReadingMatcher
    contexts: tuple[ContextTest, ...] = ()
    description: str = ""


class ConstraintGrammarEngine:
    """Deterministic CG-3 disambiguator executing ordered `CGRule` sets over Cohorts."""

    def __init__(self, rules: list[CGRule]):
        self.rules = rules

    def disambiguate(self, cohorts: list[Cohort]) -> list[Cohort]:
        for rule in self.rules:
            for i, cohort in enumerate(cohorts):
                if len(cohort.readings) <= 1:
                    continue
                if not any(rule.target.matches(r) for r in cohort.readings):
                    continue
                if not all(ctx.holds(cohorts, i) for ctx in rule.contexts):
                    continue

                if rule.action == "SELECT":
                    kept = [r for r in cohort.readings if rule.target.matches(r)]
                    if kept and len(kept) < len(cohort.readings):
                        cohort.readings = kept
                        cohort.trace.append(f"SELECT:{rule.rule_id}({rule.chapter_ref})")
                else:  # REMOVE
                    kept = [r for r in cohort.readings if not rule.target.matches(r)]
                    # CG-3 safety invariant: NEVER delete the last remaining reading!
                    if kept and len(kept) < len(cohort.readings):
                        cohort.readings = kept
                        cohort.trace.append(f"REMOVE:{rule.rule_id}({rule.chapter_ref})")
        return cohorts
