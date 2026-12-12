"""Generic lexical-sense, valency-slot, and event-frame data types (P0.2).

This module defines ONLY domain-agnostic data structures and generic valency
operations. Verified dialect senses and frame registries live in the domain
rule modules (e.g. `rules_ch09_10_14_constructions.py`).
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

# Slot fulfillment policies
SLOT_REQUIRED = "required"
SLOT_OPTIONAL = "optional"
SLOT_TOPIC_RECOVERABLE = "topic_recoverable"
SLOT_SHAREABLE = "shareable"

# Confidence levels
CONF_CONFIRMED = "confirmed"
CONF_INFERRED = "inferred"
CONF_TENTATIVE = "tentative"


@dataclass(frozen=True, slots=True)
class RoleSlot:
    """One argument slot in a predicate's valency frame."""

    role: str
    status: str = SLOT_REQUIRED  # required | optional | topic_recoverable | shareable
    share_from: str | None = None


@dataclass(frozen=True, slots=True)
class LexicalSense:
    """One lexical sense entry (multiple senses allowed per surface form)."""

    surface: str
    pos: str
    sense_id: str
    frame_kind: str  # transfer | info_transfer | marriage | causative | modal | action | ...
    category: str  # Chart category seeded for this sense
    slots: tuple[RoleSlot, ...] = ()
    pinyin: str = ""  # Empty when tone is unverified or ambiguous in plain text
    evidence: str = ""
    confidence: str = CONF_CONFIRMED
    preference_cost: int = 0
    transitive_object: bool = False  # True if predicate expects a shareable object when bare

    def open_slot_names(self) -> tuple[str, ...]:
        return tuple(s.role for s in self.slots if s.status != SLOT_OPTIONAL)


@dataclass(frozen=True, slots=True)
class RoleBinding:
    """Concrete binding of a role slot to a Unicode half-open span."""

    role: str
    span: tuple[int, int]
    realization: str = "explicit"  # explicit | implicit | topic
    certainty: str = "certain"  # certain | inferred
    scope_path: tuple[str, ...] = ()

    def to_dict(self, text: str) -> dict[str, Any]:
        b, e = self.span
        return {
            "role": self.role,
            "span": [b, e],
            "text": text[b:e] if b < e else "Ø",
            "realization": self.realization,
            "certainty": self.certainty,
            "scope_path": list(self.scope_path),
        }


@dataclass
class EventFrame:
    """Projected event record for one predicate occurrence inside a candidate."""

    predicate_span: tuple[int, int]
    sense_id: str
    frame_kind: str
    scope_path: tuple[str, ...] = ()
    bindings: list[RoleBinding] = field(default_factory=list)
    open_slots: list[str] = field(default_factory=list)

    def has_role(self, role: str) -> bool:
        return any(b.role == role for b in self.bindings)

    def bind(
        self,
        role: str,
        span: tuple[int, int],
        *,
        realization: str = "explicit",
        certainty: str = "certain",
        scope_path: tuple[str, ...] | None = None,
        allow_overwrite: bool = False,
    ) -> bool:
        """Bind a role slot. Never overwrites an explicit binding by default."""
        if not allow_overwrite and self.has_role(role):
            return False
        if span == self.predicate_span:
            return False
        self.bindings.append(
            RoleBinding(
                role=role,
                span=span,
                realization=realization,
                certainty=certainty,
                scope_path=scope_path if scope_path is not None else self.scope_path,
            )
        )
        if role in self.open_slots:
            self.open_slots.remove(role)
        return True

    def to_dict(self, text: str) -> dict[str, Any]:
        b, e = self.predicate_span
        return {
            "predicate_span": [b, e],
            "predicate_text": text[b:e],
            "sense_id": self.sense_id,
            "frame_kind": self.frame_kind,
            "scope_path": list(self.scope_path),
            "arguments": [arg.to_dict(text) for arg in self.bindings],
            "open_slots": list(self.open_slots),
        }
