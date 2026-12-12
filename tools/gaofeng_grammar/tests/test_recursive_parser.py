"""Tree tests use the paper and the speaker-confirmed contrasts."""

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from dialect_compiler.compiler import DialectCompiler
from dialect_compiler.paper_examples import load_paper_examples
from gaofeng_grammar.benchmark_pure_vs_jieba import G459
from gaofeng_grammar.chart_parser import PIVOTAL_VERBS
from gaofeng_grammar.recursive_parser import parse


@pytest.fixture(scope="module")
def compiler():
    instance = DialectCompiler(backend="gaofeng_18ch", auto_bootstrap=False)
    yield instance
    instance.close()


@pytest.fixture(scope="module")
def corpus(compiler):
    rows = load_paper_examples(G459)
    return {row["num"]: compiler.analyze(row["hk_body"]) for row in rows}


def check_spans(n, text, covered):
    b, e = n["span"]
    assert 0 <= b <= e <= len(text)
    if "args" in n:
        for child in n["args"].values():
            assert b <= child["span"][0] <= child["span"][1] <= e
            check_spans(child, text, covered)
    elif n.get("implicit"):
        assert b == e
    else:
        assert text[b:e] == n["text"] and b < e
        covered.extend(range(b, e))


def test_all_paper_spans(corpus):
    assert len(corpus) == 459
    for doc in corpus.values():
        text = doc["text"]
        assert (
            doc["complete"] == (doc["tree"] is not None) == (doc["status"] == "PARSED")
        )
        if doc["complete"]:
            covered = []
            check_spans(doc["tree"], text, covered)
            for gap in doc["trivia"]:
                check_spans(gap, text, covered)
            assert sorted(covered) == list(range(len(text)))
        for cl in doc["clauses"]:
            for cand in cl["candidates"]:
                positions = []
                check_spans(cand["tree"], text, positions)
                assert positions == list(range(*cl["span"]))
            for fragment in cl["fragments"]:
                positions = []
                check_spans(fragment, text, positions)
                assert positions == list(range(*fragment["span"]))


def test_ban_causation_and_implicit_actor(compiler):
    doc = compiler.analyze("莫分细阿僬儿搞坏开电脑。")
    assert doc["expression"] == "禁止(使役(细阿僬儿, 完成(搞坏(电脑))))"
    assert doc["tree"]["args"]["事件"]["args"]["事件"]["op"] == "动宾"
    omitted = compiler.analyze("莫分搞坏开")
    assert omitted["expression"] == "禁止(使役(Ø, 完成(搞坏)))"
    assert omitted["references"][0]["implicit"]
    assert omitted["references"][0]["source"] == [2, 2]


@pytest.mark.parametrize("v", "食行走扯做")
def test_directive_vs_aspect(compiler, v):
    assert (
        compiler.analyze(v, context="directive")["expression"]
        == f"祈使(听话人, {v}, 催促=无标记)"
    )
    doc = compiler.analyze(v + "开")
    assert doc["expression"] == f"祈使(听话人, {v}, 催促=加强)"
    assert compiler.analyze(v + "开", context="statement")["expression"] == f"完成({v})"


def test_scopes(corpus, compiler):
    assert compiler.analyze("食开矣")["expression"] == "句尾(完成(食), 矣)"
    assert "禁止(后置修饰(讲, 先))" in corpus[78]["expression"]
    assert "禁止(使役(其, 完成(走)))" in corpus[107]["expression"]
    for i in (304, 305):
        assert "完成(走)" in corpus[i]["expression"]
    assert "被动(大风, 完成(结果(吹, 断)))" in corpus[245]["expression"]
    assert "被动(Ø" in corpus[247]["expression"]
    assert "可能(开, 得, 倒)" in corpus[256]["expression"]
    assert "得补(笑, 得, 主谓(眼泪水," in corpus[372]["expression"]
    assert corpus[409]["tree"]["op"] == "极性问"
    root = corpus[445]["tree"]
    assert root["op"] == "条件"
    assert "主谓(落水, 大)" in corpus[445]["expression"]
    assert "禁止" not in str(root["args"]["条件"])
    assert "禁止" in str(root["args"]["结论"])
    assert (
        compiler.analyze(corpus[445]["text"].replace("，", "。"))["tree"]["op"]
        == "话语"
    )


def test_controller_bindings(corpus):
    assert "兼语(选, 其, 做(模范))" in corpus[389]["expression"]
    doc = corpus[390]
    assert doc["expression"].count("使役(") == 2
    pairs = {
        (r["role"], doc["text"][slice(*r["source"])], doc["text"][slice(*r["target"])])
        for r in doc["references"]
    }
    assert pairs == {
        ("主项", "其", "舀碗粥分老弟食"),
        ("主项", "老弟", "食"),
        ("对象", "碗粥", "食"),
    }
    assert next(r for r in doc["references"] if r["role"] == "对象")["inferred"]


@pytest.mark.parametrize("i", [392, 394])
def test_giving_orders(corpus, i):
    assert corpus[i]["expression"] == corpus[i + 1]["expression"]
    assert {corpus[k]["tree"]["args"]["谓项"]["op"] for k in (i, i + 1)} == {
        "授前",
        "授后",
    }


def test_bounds_and_no_fake_root(compiler):
    engine = compiler._grammar_engine()
    for text in ("", "。", "食开。😀", "食开 abc"):
        assert engine.parse(text)["tree"] is None
    text = "莫分细阿僬儿搞坏开电脑。"
    assert engine.parse(text) == engine.parse(text)
    for params in ({"budget": 1}, {"max_chars": 2}):
        doc = parse(
            engine.analyze(text), engine.lattice.lexicon, PIVOTAL_VERBS, **params
        )
        assert doc["status"] == "RESOURCE_LIMIT" and not doc["complete"]
    with pytest.raises(ValueError):
        engine.parse(text, beam=0)


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        ("㖷係", "确认(係)"),
        ("卡㖷係", "确认(回指(前文))"),
        ("卡其去？", "承接(疑问(主谓(其, 去)))"),
        ("卡著係！", "强断言(著係)"),
        ("系靡", "极性问(系)"),
        ("阿去", "追加(去)"),
        ("也去", "追加(去)"),
    ],
)
def test_speaker_discourse_forms(compiler, text, expected):
    assert compiler.analyze(text)["expression"] == expected


def test_tone_and_role_contrasts(compiler, corpus):
    lex = compiler._grammar_engine().lattice.lexicon
    for form, pos, reading in [
        ("㖷", "CONFIRM", "si2"),
        ("卡", "DISCOURSE", "ka4"),
        ("靡", "Q_TAIL", "me1"),
        ("靡係", "CONJ_ALT", "me2 he4"),
        ("弥係", "CONJ_COND", "me1 he4"),
        ("也", "ADV_ADD", "a1"),
        ("也", "ADV_ADD", "ja1"),
    ]:
        assert any(r.pos == pos and r.pinyin == reading for r in lex[form])
    assert all(r.pos != "CONFIRM" for r in lex["时"])
    assert "追加(去)" in corpus[417]["expression"]


def test_particle_before_negated_potential(corpus):
    doc = corpus[442]
    assert doc["text"] == "路咁狭，车㖷冇过得。"
    assert doc["complete"]
    assert doc["clauses"][1]["candidates"][0]["expression"] == (
        "主谓(车, 副词修饰(㖷, 否定(可能(过))))"
    )
    assert "七八月时" in corpus[49]["text"]
    assert "介时" in corpus[208]["text"]


def test_discourse_reference_vs_paused_question(compiler):
    confirmation = compiler.analyze("卡㖷係")
    assert confirmation["tree"]["args"]["主项"]["referent"] == "前文"
    assert confirmation["tree"]["args"]["谓项"]["op"] == "确认"
    question = compiler.analyze("尔去无？")
    assert question["expression"] == "极性问(主谓(尔, 去))"
    doc = compiler.analyze("卡、尔去无？")
    assert doc["expression"] == "承接(极性问(主谓(尔, 去)))"
    assert doc["tree"]["args"]["范围"]["args"]["疑问尾"]["text"] == "无"
    assert [g["text"] for g in doc["trivia"]] == ["、", "？"]
    assert "转折" in doc["tree"]["function_candidates"]
    assert compiler.analyze("卡。尔去无？")["tree"] is None


def test_confirmed_predicates_and_scope(compiler, corpus):
    lex = compiler._grammar_engine().lattice.lexicon
    assert {"ADV_CERT", "V"} <= {r.pos for r in lex["拿稳"]}
    assert any(r.pinyin == "fo3 si3" and r.gloss == "发火" for r in lex["火起"])
    assert "否定(副词修饰(定, 来))" in corpus[137]["expression"]
    assert "承接(副词修饰(止管, 完成(种)), 著, 算)" in corpus[205]["expression"]
    assert "副词修饰(拿稳, 来)" in corpus[307]["expression"]
    assert "极性问(主谓(尔, 副词修饰(真架, 火起)))" in corpus[315]["expression"]
    clause = corpus[429]["clauses"][1]["candidates"][0]
    predicate = clause["tree"]["args"]["范围"]["args"]["谓项"]
    assert predicate["op"] == "完成"
    stem = predicate["args"]["谓核"]
    assert stem["text"] == "冇见"
    assert stem["internal"] == ["冇", "见"]
    assert "未然(经历(见(其)))" in corpus[406]["expression"]


def test_imperative_marker_and_fronted_theme(compiler, corpus):
    imperative = corpus[203]["tree"]["args"]["单元2"]
    assert imperative["op"] == "催促"
    assert imperative["args"]["标记"]["text"] == "开去"
    assert (
        compiler.analyze("斫开")["expression"]
        == compiler.analyze("斫开去")["expression"]
    )
    assert "完成(死)" in corpus[203]["expression"]
    give = corpus[320]["tree"]["args"]["事件"]
    assert give["op"] == "给付"
    assert give["args"]["谓核"]["text"] == "分"
    assert give["args"]["受领者"]["text"] == "尔"
    assert corpus[320]["references"] == [
        {"role": "物", "source": [0, 4], "target": [6, 8]}
    ]


def test_modal_and_concessive_readings(compiler, corpus):
    assert corpus[331]["tree"]["op"] == "让步"
    assert "讲儿得" in corpus[331]["text"]
    assert corpus[373]["expression"] == "主谓(其, 可能(㧡(百二斤)))"
    assert compiler.analyze("其做得")["expression"] == "主谓(其, 可能(做))"
    assert compiler.analyze("得无得")["tree"]["op"] == "正反问"
    assert "得补" in corpus[372]["expression"]


def test_intensified_time_adverb(corpus):
    modifier = corpus[403]["tree"]["args"]["单元1"]["args"]["谓项"]["args"]["修饰"]
    assert modifier["text"] == "入啱"
    assert modifier["internal"] == ["入", "啱"]
    assert "连动(入" not in corpus[403]["expression"]
