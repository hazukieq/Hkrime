"""Role-assertion evaluator and candidate failure classifier for P0.1+.

Operates strictly on parser outputs (tree, references, optional events, optional
Chart trace) and test-side assertion specs. Never imported by the runtime parser.
"""

from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

# Six canonical alignment failure categories specified in P0.1.
FAIL_LEXICAL_GAP = "词项缺失"
FAIL_CONSTRUCTION_GAP = "构式缺失"
FAIL_ROLE_CONFLICT = "角色冲突"
FAIL_PRUNED_LOSS = "剪枝丢失"
FAIL_RANKING_ERROR = "排序错误"
FAIL_REFERENCE_DIFF = "参考差异"

# Equivalent role aliases so surface syntactic labels and semantic valency labels
# can be checked uniformly across P0.1 (tree+references) and P0.2/P0.3 (events).
ROLE_ALIASES: dict[str, set[str]] = {
    "施事": {"施事", "主项", "给付者", "信息来源", "使役者", "使用者"},
    "主项": {"主项", "施事", "被使者", "使用者"},
    "被使者": {"被使者", "主项", "施事"},
    "给付者": {"给付者", "施事", "主项"},
    "信息来源": {"信息来源", "施事", "主项"},
    "受领者": {"受领者", "借入者"},
    "借入者": {"借入者", "受领者"},
    "信息受领者": {"信息受领者", "受领者"},
    "婚配对象": {"婚配对象"},
    "物": {"物", "对象"},
    "对象": {"对象", "物"},
    "受事": {"受事"},
    "领者": {"领者"},
    "修饰": {"修饰"},
}


def text_sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _head_spans(node: dict[str, Any]) -> list[tuple[int, int]]:
    """Return lexical predicate head span(s) of a subtree."""
    if not node:
        return []
    if "args" not in node:
        return [tuple(node["span"])]
    op = node["op"]
    args = node["args"]
    if op in (
        "完成",
        "持续",
        "经历",
        "完结",
        "耗尽",
        "尝试",
        "可能",
        "动宾",
        "数量补语",
        "趋向",
        "结果",
        "处所后置",
        "给付",
        "授前",
        "授后",
        "授直",
        "授续",
        "兼语",
    ):
        if "谓核" in args:
            return _head_spans(args["谓核"])
    if op in ("得补",):
        if "中心" in args:
            return _head_spans(args["中心"])
    if op in (
        "否定",
        "未然",
        "情态",
        "副词修饰",
        "时间限定",
        "后置修饰",
        "介词修饰",
        "方式",
        "追加",
        "极性问",
        "句尾",
        "承接",
        "主谓",
    ):
        for key in ("范围", "谓项"):
            if key in args:
                return _head_spans(args[key])
    if op in ("禁止", "祈使", "催促"):
        if "事件" in args:
            return _head_spans(args["事件"])
    if op in ("使役", "被动", "处置"):
        if "事件" in args:
            return _head_spans(args["事件"])
    if op == "连动":
        # Serial verbs: subject of the serial construction typically controls the first VP.
        if "前项" in args:
            return _head_spans(args["前项"])
    return [tuple(node["span"])]


@dataclass(frozen=True)
class ExtractedFact:
    predicate_span: tuple[int, int]
    role: str
    argument_span: tuple[int, int]
    realization: str  # "explicit" | "implicit"
    certainty: str  # "certain" | "inferred"
    scope_path: tuple[str, ...]
    source: str  # "tree" | "reference" | "event"


@dataclass
class CandidateExtraction:
    facts: list[ExtractedFact] = field(default_factory=list)
    node_ops: list[tuple[str, tuple[int, int], tuple[str, ...]]] = field(
        default_factory=list
    )
    leaves: list[tuple[tuple[int, int], str, str, tuple[str, ...]]] = field(
        default_factory=list
    )


def extract_candidate(candidate: dict[str, Any]) -> CandidateExtraction:
    """Extract predicate-argument facts, node ops, and leaves from a single candidate."""
    ext = CandidateExtraction()
    tree = candidate.get("tree")
    if not tree:
        return ext

    span_scope: dict[tuple[int, int], tuple[str, ...]] = {}
    span_heads: dict[tuple[int, int], list[tuple[int, int]]] = {}
    deferred_facts: list[tuple[tuple[int, int], str, tuple[int, int], str, str, tuple[str, ...], str]] = []

    def add_fact(
        pred_span: tuple[int, int],
        role: str,
        arg_span: tuple[int, int],
        *,
        realization: str = "explicit",
        certainty: str = "certain",
        scope_path: tuple[str, ...],
        source: str = "tree",
        use_pred_scope: bool = False,
    ) -> None:
        if use_pred_scope:
            deferred_facts.append(
                (pred_span, role, arg_span, realization, certainty, scope_path, source)
            )
            return
        ext.facts.append(
            ExtractedFact(
                predicate_span=pred_span,
                role=role,
                argument_span=arg_span,
                realization=realization,
                certainty=certainty,
                scope_path=scope_path,
                source=source,
            )
        )

    def walk(node: dict[str, Any], path: tuple[str, ...]) -> None:
        sp = tuple(node["span"])
        span_scope.setdefault(sp, path)
        span_heads[sp] = _head_spans(node)
        if "args" not in node:
            if not node.get("implicit"):
                ext.leaves.append((sp, node.get("text", ""), node.get("pos", ""), path))
            return

        op = node["op"]
        next_path = (*path, op)
        ext.node_ops.append((op, sp, path))
        args = node["args"]

        # 1. Subject-Predicate: bind subject to lexical head of predicate
        #    (excluding passive where subject is patient, handled via references/passive).
        if op == "主谓" and "主项" in args and "谓项" in args:
            subj = args["主项"]
            pred = args["谓项"]
            subj_span = tuple(subj["span"])
            subj_real = "implicit" if subj.get("implicit") or subj_span[0] == subj_span[1] else "explicit"
            # Determine if the top-level predicate is passive (possibly inside adverb/neg/mod)
            is_passive = pred.get("op") == "被动" or (
                pred.get("op") in ("副词修饰", "否定", "情态", "时间限定")
                and pred.get("args", {}).get("范围", {}).get("op") == "被动"
            )
            if not is_passive:
                for hspan in _head_spans(pred):
                    add_fact(
                        hspan,
                        "施事",
                        subj_span,
                        realization=subj_real,
                        scope_path=next_path,
                        use_pred_scope=True,
                    )

        # 2. Ditransitive / Giving constructions
        if op in ("给付", "授前", "授后", "授直", "授续"):
            pred_heads = _head_spans(args["谓核"]) if "谓核" in args else [sp]
            for hspan in pred_heads:
                if "受领者" in args:
                    add_fact(
                        hspan,
                        "受领者",
                        tuple(args["受领者"]["span"]),
                        scope_path=next_path,
                    )
                if "物" in args:
                    add_fact(
                        hspan,
                        "物",
                        tuple(args["物"]["span"]),
                        scope_path=next_path,
                    )

        # 3. Verb-Object
        if op == "动宾" and "谓核" in args and "对象" in args:
            obj_span = tuple(args["对象"]["span"])
            for hspan in _head_spans(args["谓核"]):
                add_fact(hspan, "对象", obj_span, scope_path=next_path)

        # 4. Possessive
        if op == "领属" and "领者" in args and "中心" in args:
            add_fact(
                tuple(args["中心"]["span"]),
                "领者",
                tuple(args["领者"]["span"]),
                scope_path=next_path,
            )

        # 5. Aspect / Trial modifier (e.g. 使 + 下儿)
        if op in ("尝试", "完成", "持续", "经历", "完结", "耗尽") and "谓核" in args and "标记" in args:
            for hspan in _head_spans(args["谓核"]):
                add_fact(
                    hspan,
                    "修饰",
                    tuple(args["标记"]["span"]),
                    scope_path=next_path,
                )

        # 6. Causative / Passive marker scope
        if op == "使役" and "标记" in args and "施事" in args:
            actor = args["施事"]
            actor_span = tuple(actor["span"])
            actor_real = "implicit" if actor.get("implicit") or actor_span[0] == actor_span[1] else "explicit"
            add_fact(
                tuple(args["标记"]["span"]),
                "被使者",
                actor_span,
                realization=actor_real,
                scope_path=next_path,
            )

        for child in args.values():
            walk(child, next_path)

    walk(tree, ())

    for pred_span, role, arg_span, realization, certainty, fallback_scope, source in deferred_facts:
        ext.facts.append(
            ExtractedFact(
                predicate_span=pred_span,
                role=role,
                argument_span=arg_span,
                realization=realization,
                certainty=certainty,
                scope_path=span_scope.get(pred_span, fallback_scope),
                source=source,
            )
        )

    # 7. Span references from recursive_parser.references()
    for ref in candidate.get("references", ()):
        role = ref["role"]
        src_span = tuple(ref["source"])
        tgt_span = tuple(ref["target"])
        realization = "implicit" if ref.get("implicit") or src_span[0] == src_span[1] else "explicit"
        certainty = "inferred" if ref.get("inferred") else "certain"
        tgt_scope = span_scope.get(tgt_span, ())
        # Attach to both target span and its lexical head(s)
        targets = {tgt_span, *span_heads.get(tgt_span, ())}
        for tspan in targets:
            add_fact(
                tspan,
                role,
                src_span,
                realization=realization,
                certainty=certainty,
                scope_path=span_scope.get(tspan, tgt_scope),
                source="reference",
            )

    # 8. Future P0.2/P0.3 structured events (if present on candidate)
    for ev in candidate.get("events", ()):
        pred_span = tuple(ev["predicate_span"])
        ev_scope = tuple(ev.get("scope_path", span_scope.get(pred_span, ())))
        for arg in ev.get("arguments", ()):
            add_fact(
                pred_span,
                arg["role"],
                tuple(arg["span"]),
                realization=arg.get("realization", "explicit"),
                certainty=arg.get("certainty", "certain"),
                scope_path=tuple(arg.get("scope_path", ev_scope)),
                source="event",
            )

    return ext


def _scope_subsequence(required: list[str], actual: tuple[str, ...]) -> bool:
    """Check that every op in `required` appears in `actual` in order."""
    if not required:
        return True
    idx = 0
    for op in actual:
        if op == required[idx]:
            idx += 1
            if idx == len(required):
                return True
    return False


def _role_matches(expected_role: str, actual_role: str) -> bool:
    if expected_role == actual_role:
        return True
    return actual_role in ROLE_ALIASES.get(expected_role, set())


def _check_requirement(req: dict[str, Any], ext: CandidateExtraction) -> tuple[bool, str]:
    """Check one required assertion against a single candidate's extraction."""
    kind = req.get("kind", "role")
    if kind == "op_scope":
        # Verify an op exists at/covering span with required scope_path
        want_op = req["op"]
        want_span = tuple(req["span"]) if "span" in req else None
        want_scope = req.get("scope_path", [])
        for op, sp, path in ext.node_ops:
            if op == want_op and (want_span is None or sp == want_span):
                if _scope_subsequence(want_scope, (*path, op)):
                    return True, ""
        return False, f"missing op_scope {want_op}@{want_span} under {want_scope}"

    pred_span = tuple(req["predicate_span"])
    arg_span = tuple(req["argument_span"])
    role = req["role"]
    want_real = req["realization"]
    want_cert = req["certainty"]
    want_scope = req.get("scope_path", [])

    # First check if predicate_span exists as any fact predicate or leaf
    for fact in ext.facts:
        if (
            fact.predicate_span == pred_span
            and fact.argument_span == arg_span
            and _role_matches(role, fact.role)
            and fact.realization == want_real
            and fact.certainty == want_cert
            and _scope_subsequence(want_scope, fact.scope_path)
        ):
            return True, ""

    # Produce a concise diagnostic reason
    same_pred_arg = [
        f
        for f in ext.facts
        if f.predicate_span == pred_span and f.argument_span == arg_span
    ]
    if same_pred_arg:
        return (
            False,
            f"role/scope mismatch for pred={list(pred_span)} arg={list(arg_span)}: "
            f"wanted ({role},{want_real},{want_cert},scope={want_scope}), "
            f"got {[(f.role, f.realization, f.certainty, list(f.scope_path)) for f in same_pred_arg]}",
        )
    return (
        False,
        f"missing relation {role}(pred={list(pred_span)} '{req.get('predicate_text','')}', "
        f"arg={list(arg_span)} '{req.get('argument_text','')}', {want_real}/{want_cert}, scope={want_scope})",
    )


def _check_forbidden(forb: dict[str, Any], ext: CandidateExtraction) -> tuple[bool, str]:
    """Return (violated, reason) if a forbidden pattern occurs in this candidate."""
    kind = forb["kind"]
    if kind == "fused_predicate":
        sp = tuple(forb["span"])
        for leaf_sp, leaf_text, _, _ in ext.leaves:
            if leaf_sp == sp:
                return True, f"forbidden fused_predicate '{leaf_text}'@{list(sp)}: {forb.get('reason','')}"
        return False, ""

    if kind == "node_op":
        want_op = forb["op"]
        want_span = tuple(forb["span"]) if "span" in forb else None
        for op, sp, _ in ext.node_ops:
            if op == want_op and (want_span is None or sp == want_span):
                return True, f"forbidden node_op {op}@{list(sp)}: {forb.get('reason','')}"
        return False, ""

    if kind == "role":
        pred_span = tuple(forb["predicate_span"])
        arg_span = tuple(forb["argument_span"])
        role = forb["role"]
        for fact in ext.facts:
            if (
                fact.predicate_span == pred_span
                and fact.argument_span == arg_span
                and _role_matches(role, fact.role)
            ):
                return True, f"forbidden role {role}(pred={list(pred_span)}, arg={list(arg_span)}): {forb.get('reason','')}"
        return False, ""

    if kind == "scope_order":
        # Forbidden if `outer` appears before `inner` in any node's scope_path
        outer, inner = forb["outer"], forb["inner"]
        want_span = tuple(forb["span"]) if "span" in forb else None
        for op, sp, path in ext.node_ops:
            full = (*path, op)
            if want_span is not None and sp != want_span:
                continue
            if _scope_subsequence([outer, inner], full):
                return True, f"forbidden scope_order {outer}>{inner} at {list(sp)}: {forb.get('reason','')}"
        return False, ""

    raise ValueError(f"Unknown forbidden kind: {kind}")


def evaluate_candidate(
    candidate: dict[str, Any],
    spec: dict[str, Any],
    *,
    clause_index: int | None = None,
) -> dict[str, Any]:
    """Evaluate a SINGLE candidate against all shared + acceptable + forbidden rules.

    All required relations MUST hold simultaneously inside this candidate.
    """
    ext = extract_candidate(candidate)

    def _matches_clause(item: dict[str, Any]) -> bool:
        if clause_index is None:
            return True
        return item.get("clause_index") == clause_index

    shared_reqs = [r for r in spec.get("shared_required", []) if _matches_clause(r)]
    forb_rules = [f for f in spec.get("forbidden", []) if _matches_clause(f)]

    missing: list[str] = []
    for req in shared_reqs:
        ok, msg = _check_requirement(req, ext)
        if not ok:
            missing.append(msg)

    violations: list[str] = []
    for forb in forb_rules:
        violated, msg = _check_forbidden(forb, ext)
        if violated:
            violations.append(msg)

    matched_analysis = None
    acceptable = spec.get("acceptable_analyses", [])
    if acceptable:
        branch_errors = []
        for branch in acceptable:
            branch_reqs = [r for r in branch.get("required", []) if _matches_clause(r)]
            b_missing = []
            for req in branch_reqs:
                ok, msg = _check_requirement(req, ext)
                if not ok:
                    b_missing.append(msg)
            if not b_missing:
                matched_analysis = branch["name"]
                break
            branch_errors.append(f"[{branch['name']}: {'; '.join(b_missing)}]")
        if matched_analysis is None:
            missing.append("no acceptable analysis matched: " + " | ".join(branch_errors))

    passed = not missing and not violations
    return {
        "passed": passed,
        "matched_analysis": matched_analysis,
        "missing": missing,
        "violations": violations,
        "expression": candidate.get("expression"),
        "cost": candidate.get("cost"),
    }


def classify_failure(
    spec: dict[str, Any],
    doc_beam4: dict[str, Any],
    doc_beam16: dict[str, Any] | None,
    top1_eval: dict[str, Any],
    top4_hit: bool,
    top16_hit: bool,
) -> str:
    """Classify why top-1 failed into one of the 6 P0.1 failure categories."""
    if top1_eval["passed"]:
        return FAIL_REFERENCE_DIFF

    # 1. Ranking error: a passing candidate already exists in beam=4!
    if top4_hit:
        return FAIL_RANKING_ERROR

    # 2. Pruned loss: passes when beam widens to 16
    if top16_hit:
        return FAIL_PRUNED_LOSS

    # 3. Check lexical coverage from trace (if available)
    required_spans: set[tuple[int, int]] = set()
    for req in spec.get("shared_required", []):
        if "predicate_span" in req:
            required_spans.add(tuple(req["predicate_span"]))
    for cl in doc_beam4.get("clauses", ()):
        tr = cl.get("trace")
        if not tr:
            continue
        lex_spans = {tuple(e["span"]) for e in tr["seed"]["lex_edges"]}
        c_start, c_end = cl["span"]
        for sp in required_spans:
            if c_start <= sp[0] and sp[1] <= c_end and sp not in lex_spans:
                return FAIL_LEXICAL_GAP

    # 4. Forbidden role/op fired on top-1 -> role conflict
    if top1_eval["violations"]:
        return FAIL_ROLE_CONFLICT

    # 5. Otherwise missing construction/valency frame
    return FAIL_CONSTRUCTION_GAP


def evaluate_sentence(
    engine: Any,
    spec: dict[str, Any],
    *,
    beam: int = 4,
    check_beam16: bool = True,
) -> dict[str, Any]:
    """Run traced parse on one sentence and evaluate clause-level + doc-level hits."""
    text = spec["text"]
    doc4 = engine.parse(text, beam=beam, trace=True)
    doc16 = engine.parse(text, beam=16, trace=False) if check_beam16 else None

    clause_reports = []
    all_target_clauses = spec.get("clauses")
    if all_target_clauses is None:
        all_target_clauses = list(range(len(doc4["clauses"])))

    for ci, cl in enumerate(doc4["clauses"]):
        cands = cl["candidates"]
        evals = [evaluate_candidate(c, spec, clause_index=ci) for c in cands]
        top1_ok = bool(evals and evals[0]["passed"])
        top4_ok = any(e["passed"] for e in evals[:4])
        no_cand = len(cands) == 0
        clause_reports.append(
            {
                "clause_index": ci,
                "span": cl["span"],
                "status": cl["status"],
                "pruned": cl.get("pruned", False),
                "num_candidates": len(cands),
                "top1_hit": top1_ok,
                "top4_hit": top4_ok,
                "no_candidate": no_cand,
                "top1_eval": evals[0] if evals else None,
                "candidate_evals": evals,
                "trace_summary": _summarize_trace(cl.get("trace")),
            }
        )

    # Document-level evaluation (whole sentence)
    if doc4["complete"]:
        doc_cand = {
            "tree": doc4["tree"],
            "expression": doc4["expression"],
            "cost": doc4["cost"],
            "references": doc4["references"],
            "events": doc4.get("events", []),
        }
        doc_top1_eval = evaluate_candidate(doc_cand, spec, clause_index=None)
    else:
        doc_top1_eval = {
            "passed": False,
            "matched_analysis": None,
            "missing": ["document incomplete: " + doc4["status"]],
            "violations": [],
            "expression": None,
            "cost": None,
        }

    # For single-clause sentences, doc top4_hit == clause[0] top4_hit.
    # For multi-clause sentences, top4_hit requires every target clause to have a top4 hit
    # (and document complete).
    if len(doc4["clauses"]) == 1:
        doc_top4_hit = clause_reports[0]["top4_hit"]
    else:
        doc_top4_hit = doc_top1_eval["passed"] or (
            doc4["complete"]
            and all(clause_reports[ci]["top4_hit"] for ci in all_target_clauses)
        )

    doc_no_cand = not doc4["complete"] and all(
        c["no_candidate"] for c in clause_reports
    )

    doc_top16_hit = False
    if doc16 is not None:
        if len(doc16["clauses"]) == 1:
            doc_top16_hit = any(
                evaluate_candidate(c, spec, clause_index=0)["passed"]
                for c in doc16["clauses"][0]["candidates"]
            )
        elif doc16["complete"]:
            doc_top16_hit = all(
                any(
                    evaluate_candidate(c, spec, clause_index=ci)["passed"]
                    for c in doc16["clauses"][ci]["candidates"]
                )
                for ci in all_target_clauses
            )

    failure_category = (
        None
        if doc_top1_eval["passed"]
        else classify_failure(
            spec, doc4, doc16, doc_top1_eval, doc_top4_hit, doc_top16_hit
        )
    )

    return {
        "id": spec["id"],
        "text": text,
        "status": doc4["status"],
        "complete": doc4["complete"],
        "expression": doc4.get("expression"),
        "doc_top1_hit": doc_top1_eval["passed"],
        "doc_top4_hit": doc_top4_hit,
        "doc_top16_hit": doc_top16_hit,
        "doc_no_candidate": doc_no_cand,
        "failure_category": failure_category,
        "doc_top1_eval": doc_top1_eval,
        "clauses": clause_reports,
    }


def _summarize_trace(trace: dict[str, Any] | None) -> dict[str, Any] | None:
    if not trace:
        return None
    return {
        "cohorts": [
            {"span": c["span"], "surface": c["surface"]}
            for c in trace["seed"]["cohorts"]
        ],
        "splits": trace["seed"]["splits"],
        "applied_rules": len(trace["fill"]["applied"]),
        "rejected_rules": len(trace["fill"]["rejected"]),
        "pruned_events": len(trace["put"]["pruned"]),
        "deduped_events": trace["put"]["deduped"],
        "roots_branch": trace["roots"]["selected_branch"] if trace["roots"] else None,
        "roots_selected": trace["roots"]["selected"] if trace["roots"] else [],
        "roots_dropped": len(trace["roots"]["dropped_by_beam"]) if trace["roots"] else 0,
    }


def load_assertions(path: Path) -> list[dict[str, Any]]:
    return json.loads(path.read_text(encoding="utf-8"))
