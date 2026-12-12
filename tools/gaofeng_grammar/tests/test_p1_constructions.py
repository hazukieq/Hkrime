"""P1 tests: quantity/scope (Batch A), enumeration/variants (Batch B), complex clauses/topics (Batch C), and 35/35 review coverage."""

from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from dialect_compiler.paper_examples import load_paper_examples
from gaofeng_grammar import GaofengGrammarEngine
from gaofeng_grammar.benchmark_pure_vs_jieba import G459

EXAMPLES_JSONL = (
    Path(__file__).resolve().parents[4]
    / "artifacts/20261212-grammar-formal/examples.jsonl"
)


@pytest.fixture(scope="module")
def engine():
    return GaofengGrammarEngine()


@pytest.fixture(scope="module")
def paper_rows():
    return {r["num"]: r["hk_body"] for r in load_paper_examples(G459)}


def test_p1_batch_a_quantity_and_scope(engine, paper_rows):
    # #132: two alternative counts share 做一组, licensed by 都得
    d132 = engine.parse(paper_rows[132])
    assert d132["complete"]
    assert d132["tree"]["op"] == "许可"
    assert "选择(数量限定(数量(五六, 只), 人), 靡係著, 数量限定(数量(八九, 只), 人))" in d132["expression"]
    assert "副词修饰(都, 得)" in d132["expression"]

    # #334: 著 restricts possession quantity 有(管儿笔)
    d334 = engine.parse(paper_rows[334])
    assert d334["complete"]
    assert d334["expression"] == "句尾(主谓(吾, 副词修饰(著, 有(数量限定(儿化量词(管, 儿), 笔)))), 吆)"

    # #121: 计 must NOT merge into 鸡春
    d121 = engine.parse(paper_rows[121])
    assert d121["complete"]
    assert "复合名词(鸡春, 计)" not in d121["expression"]
    assert "副词修饰(计, 数量补语(有, 数量(一, 斤)))" in d121["expression"]

    # #131: 计 modifies 有五百人, not subject
    d131 = engine.parse(paper_rows[131])
    assert d131["complete"]
    assert "副词修饰(计, 有(" in d131["expression"]

    # #138: 七八成 quantifies 熟 as a unit
    d138 = engine.parse(paper_rows[138])
    assert d138["complete"]
    assert "程度量化(熟, 数量(七八, 成))" in d138["expression"]

    # #373: ability reading preserved
    d373 = engine.parse(paper_rows[373])
    assert d373["expression"] == "主谓(其, 可能(㧡(百二斤)))"


def test_p1_batch_b_enumeration_and_variants(engine, paper_rows):
    # #15: paused TIME + `、` enumerated shared subject
    d15 = engine.parse(paper_rows[15])
    assert d15["complete"]
    assert d15["expression"] == "时间限定(今那, 句尾(主谓(列举(盲佬, 耳聋佬, 哑佬), 追加(连动(去(学校), 读书))), 矣))"

    # #94: slash variants preserve original spans and bind each manner variable pair separately
    d94 = engine.parse(paper_rows[94])
    assert d94["complete"]
    assert d94["tree"]["op"] == "异文"
    assert d94["tree"]["args"]["异文1"]["span"] == [0, 7]
    assert d94["tree"]["args"]["异文2"]["span"] == [9, 18]
    assert d94["references"] == [
        {"role": "呼应", "target": [5, 7], "source": [2, 4]},
        {"role": "呼应", "target": [15, 18], "source": [11, 14]},
    ]

    # #116: 紧 attaches to 跟, counting enumeration preserves ellipsis without inventing omitted numbers
    d116 = engine.parse(paper_rows[116])
    assert d116["complete"]
    assert "持续(跟)" in d116["expression"]
    assert "列举(一, 二, 三, 四, 五, 省略范围(六, 一百))" in d116["expression"]


def test_p1_batch_c_complex_clauses_and_topics(engine, paper_rows):
    # #450: preserves distinct subjects (尔 vs 吾), 靡係 introduces alternative consequence
    d450 = engine.parse(paper_rows[450])
    assert d450["complete"]
    assert "主谓(尔," in d450["expression"]
    assert "否则(靡係, 主谓(吾, 情态(着, 等(尔))))" in d450["expression"]

    # #459: 驶牛 as topic, two 冇 separately scope over 学 and 晓
    d459 = engine.parse(paper_rows[459])
    assert d459["complete"]
    assert "话题(驶(牛)," in d459["expression"]
    assert "否定(学)" in d459["expression"]
    assert "否定(晓)" in d459["expression"]


def test_all_35_review_sentences_parsed(engine):
    if not EXAMPLES_JSONL.exists():
        pytest.skip("examples.jsonl not present")
    with EXAMPLES_JSONL.open() as f:
        review_rows = [r for r in map(json.loads, f) if r.get("note")]
    assert len(review_rows) == 35
    incomplete = []
    for r in review_rows:
        doc = engine.parse(r["hk_body"])
        if not doc["complete"]:
            incomplete.append((r["num"], r["hk_body"], doc["status"]))
    assert incomplete == [], f"Incomplete review sentences: {incomplete}"
