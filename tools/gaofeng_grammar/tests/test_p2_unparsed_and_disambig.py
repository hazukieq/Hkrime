"""P2 tests: 0 UNPARSED across all 459 paper examples + semantic checks on all 15 former UNPARSED sentences."""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from dialect_compiler.paper_examples import load_paper_examples
from gaofeng_grammar import GaofengGrammarEngine
from gaofeng_grammar.benchmark_pure_vs_jieba import G459


@pytest.fixture(scope="module")
def engine():
    return GaofengGrammarEngine()


@pytest.fixture(scope="module")
def paper_rows():
    return {r["num"]: r["hk_body"] for r in load_paper_examples(G459)}


def test_zero_unparsed_across_459(engine):
    rows = load_paper_examples(G459)
    unparsed = [
        r["num"] for r in rows if engine.parse(r["hk_body"])["status"] == "UNPARSED"
    ]
    assert unparsed == [], f"Remaining UNPARSED sentences: {unparsed}"


def test_p2_former_unparsed_constructions(engine, paper_rows):
    # #86 inline lexical slash variant
    d86 = engine.parse(paper_rows[86])
    assert d86["expression"] == "主谓(尔, 动宾(异文词(睥, /, 搵), 哪人))"

    # #89 & #90 interrogative determiner & V_NEG predicate
    d89 = engine.parse(paper_rows[89])
    assert d89["expression"] == "主谓(啲, 判断(係, 指示限定(儿該, 花)))"
    d90 = engine.parse(paper_rows[90])
    assert d90["expression"] == "主谓(木該, 副词修饰(都, 冇有))"

    # #139 fractions
    d139 = engine.parse(paper_rows[139])
    assert d139["expression"] == "话语(主谓(吾, 爱(分数(三, 分, 一))), 主谓(尔, 爱(分数(三, 分, 二))))"

    # #190, #202, #206, #267 onomatopoeia, adverbial 个, ABB state reduplication
    assert engine.parse(paper_rows[190])["expression"] == "话语(拟声修饰(哈哈, 笑), 拟声修饰(嘿嘿, 笑))"
    assert engine.parse(paper_rows[202])["expression"] == "状中(止止管管, 个, 洗)"
    assert engine.parse(paper_rows[206])["expression"] == "状中(止止管管, 个, 种)"
    assert engine.parse(paper_rows[267])["expression"] == "状态重叠(瘦, 猛猛)"

    # #312 degree + volition modal
    assert engine.parse(paper_rows[312])["expression"] == "主谓(吾, 副词修饰(冇正, 情态(想, 食)))"

    # #414 quantity predicate + elliptical follow-up question
    assert engine.parse(paper_rows[414])["expression"] == "话语(主谓(其, 数量(二十, 岁)), 句尾(尔, 呢))"

    # #415 polar question with split V+V
    assert engine.parse(paper_rows[415])["complete"]
    assert engine.parse(paper_rows[415])["tree"]["op"] == "极性问"

    # #457 & #458 paired 一...著... construction
    assert engine.parse(paper_rows[457])["expression"] == "主谓(其, 一就(一, 讲, 著, 冇时停))"
    assert engine.parse(paper_rows[458])["expression"] == "一就(一, 看, 著, 晓)"


def test_low_level_lexical_cost_and_topic_invariants(engine):
    # 1-5: Verified V_COMP not split at 得, intact OPEN words not shredded into 1+1,
    # multi-POS ADV preserved by Pass 3b, 4-char modal IME phrase decomposed,
    # and comma-separated subjectless clause recovers revocable topic subject.
    s = "吾觉得今那训练出来个模型效果系比较得利矣个，希望后续通过微调可以得到一只理想个方言模型"
    res = engine.parse(s)
    assert res["complete"]
    expr = res["expression"]
    assert "宾语从句(觉得," in expr
    assert "得补(觉, 得" not in expr
    assert "主谓(理, 想)" not in expr
    assert "时间限定(后, 续)" not in expr
    assert "复合名词(方言, 模型)" in expr
    assert "定中(理想, 个, 复合名词(方言, 模型))" in expr
    assert "可以得到" not in expr

    # Pass 3b preserves ADV on multi-POS d|v words before PART_POT
    doc = engine.analyze(s)
    cmp_cohort = next(c for cl in doc.clauses for c in cl.cohorts if c.surface == "比较")
    assert any(r.pos == "ADV" for r in cmp_cohort.readings)

    # Comma-separated subjectless clause recovers revocable inferred topic subject `吾`
    assert any(
        r["role"] == "主项" and r["source"] == [0, 1] and r.get("inferred")
        for r in res["references"]
    )
    assert any(
        arg["role"] == "主项"
        and arg["realization"] == "topic"
        and arg["certainty"] == "inferred"
        for ev in res["events"]
        for arg in ev["arguments"]
    )

    # Sentence-final boundary (`。`) must isolate independent sentences (no topic leakage)
    s_split = "吾转屋家矣。希望明日好天。"
    res_split = engine.parse(s_split)
    assert not any(
        r["role"] == "主项" and r["source"] == [0, 1] and r.get("inferred")
        for r in res_split["references"]
    )
