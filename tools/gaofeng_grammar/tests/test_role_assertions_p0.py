"""P0.1–P0.3 tests: role assertions, Chart trace, valency dedup, control/sharing, and 15-sentence pass."""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from dialect_compiler.paper_examples import load_paper_examples
from gaofeng_grammar import GaofengGrammarEngine
from gaofeng_grammar.benchmark_pure_vs_jieba import G459
from gaofeng_grammar.recursive_parser import Chart, Node
from gaofeng_grammar.tests.role_eval import (
    evaluate_sentence,
    load_assertions,
    text_sha256,
)

ASSERTIONS_PATH = Path(__file__).resolve().parent / "role_assertions_p0.json"


@pytest.fixture(scope="module")
def engine():
    return GaofengGrammarEngine()


@pytest.fixture(scope="module")
def specs():
    return load_assertions(ASSERTIONS_PATH)


@pytest.fixture(scope="module")
def specs_by_id(specs):
    return {s["id"]: s for s in specs}


def test_assertion_schema_and_hashes(specs):
    assert len(specs) == 15
    rows = {r["num"]: r["hk_body"] for r in load_paper_examples(G459)}
    for spec in specs:
        txt = rows[spec["id"]]
        assert spec["text"] == txt
        assert spec["text_sha256"] == text_sha256(txt)
        for req in spec["shared_required"]:
            if req.get("kind", "role") == "role":
                ps = req["predicate_span"]
                as_ = req["argument_span"]
                assert 0 <= ps[0] < ps[1] <= len(txt)
                assert 0 <= as_[0] <= as_[1] <= len(txt)
                assert txt[ps[0] : ps[1]] == req["predicate_text"]
                if as_[0] < as_[1]:
                    assert txt[as_[0] : as_[1]] == req["argument_text"]
                else:
                    assert req["realization"] == "implicit"
                assert req["realization"] in ("explicit", "implicit")
                assert req["certainty"] in ("certain", "inferred")
                assert isinstance(req["scope_path"], list)


def test_trace_default_off_and_consistent(engine):
    doc_default = engine.parse("尔讲分人家听。")
    assert all("trace" not in cl for cl in doc_default["clauses"])

    doc_traced = engine.parse("尔讲分人家听。", trace=True)
    assert all("trace" in cl for cl in doc_traced["clauses"])
    tr = doc_traced["clauses"][0]["trace"]
    assert set(tr.keys()) == {"seed", "fill", "put", "roots"}
    assert tr["seed"]["cohorts"]
    assert tr["seed"]["lex_edges"]
    assert tr["fill"]["applied"]
    assert tr["roots"]["selected"]

    assert doc_traced["expression"] == doc_default["expression"]
    assert doc_traced["tree"] == doc_default["tree"]
    assert doc_traced["references"] == doc_default["references"]
    assert doc_traced["events"] == doc_default["events"]


def test_chart_put_dedup_distinguishes_sense_and_open_slots():
    chart = Chart("分", beam=4, budget=100)
    n1 = Node("V", 0, 1, cost=0, sense="bun_give", open_slots=("给付者", "物", "受领者"))
    n2 = Node("V", 0, 1, cost=0, sense="bun_causative", open_slots=("使役者", "下层事件"))
    chart.put("V", n1)
    chart.put("V", n2)
    kept = chart.cells[0]["V"][1]
    assert len(kept) == 2
    assert {n.sense for n in kept} == {"bun_give", "bun_causative"}


def test_all_15_p0_role_assertions_pass_top1(engine, specs):
    for spec in specs:
        rep = evaluate_sentence(engine, spec, beam=4, check_beam16=False)
        assert rep["doc_top1_hit"], (
            f"#{spec['id']} ({spec['text']}) failed top-1: "
            f"expr={rep['expression']}, "
            f"missing={rep['doc_top1_eval']['missing']}, "
            f"violations={rep['doc_top1_eval']['violations']}"
        )


def test_p0_3_detailed_semantics_and_multi_analysis(engine):
    # #82: compositional 讲 + 分, 人家 controls 听 AND is info recipient; 信息内容 stays open
    d82 = engine.parse("尔讲分人家听。")
    assert d82["expression"] == "主谓(尔, 信息传递(讲, 人家, 听))"
    ev_gong = next(ev for ev in d82["events"] if ev["predicate_span"] == [1, 2])
    assert ev_gong["frame_kind"] == "info_transfer"
    assert {(a["role"], tuple(a["span"])) for a in ev_gong["arguments"]} >= {
        ("信息来源", (0, 1)),
        ("信息受领者", (3, 5)),
    }
    assert "信息内容" not in {a["role"] for a in ev_gong["arguments"]}

    # #239: 愿 scopes over 嫁分其, 其 is 婚配对象 (no 物, no 结果(嫁,分)), 啰 outside 极性问
    d239 = engine.parse("尔愿嫁分其冇啰？ 吾愿。")
    assert d239["expression"] == "话语(句尾(极性问(主谓(尔, 情态(愿, 婚配(嫁, 其)))), 啰), 主谓(吾, 愿))"
    ev_marry = next(ev for ev in d239["events"] if ev["predicate_span"] == [2, 3])
    assert ev_marry["frame_kind"] == "marriage"
    assert {a["role"] for a in ev_marry["arguments"]} == {"施事", "婚配对象"}

    # #390: both causative and transfer+purpose analyses remain in candidates,
    # and inferred shared object 碗粥->食 is marked inferred=True
    d390 = engine.parse("渠㜷喊其舀碗粥分老弟食。")
    exprs_390 = [c["expression"] for c in d390["clauses"][0]["candidates"]]
    assert any("使役(老弟, 食)" in ex for ex in exprs_390)
    assert any("给付目的(" in ex for ex in exprs_390)
    assert any(r["role"] == "对象" and r.get("inferred") for r in d390["references"])

    # #426: 吾 is both borrower of 借 and user of 使, 汝担边 is inferred object of 使下儿,
    # and causative reading also remains available as an alternative candidate
    d426 = engine.parse("借汝担边分吾使下儿！")
    assert d426["expression"] == "给付目的(给付(借, 吾, 领属(汝, 担边)), 尝试(使))"
    exprs_426 = [c["expression"] for c in d426["clauses"][0]["candidates"]]
    assert any("使役(吾, 尝试(使))" in ex for ex in exprs_426)
    assert any(
        r["role"] == "对象" and r["source"] == [1, 4] and r["target"] == [6, 9] and r.get("inferred")
        for r in d426["references"]
    )
    assert any(
        r["role"] == "主项" and r["source"] == [5, 6] and r["target"] == [6, 9]
        for r in d426["references"]
    )
