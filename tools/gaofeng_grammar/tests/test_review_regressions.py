"""Regression checks use original numbered examples and read-only local corpora."""
import json
from pathlib import Path
import sys
from types import SimpleNamespace

import pytest

TOOLS = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(TOOLS))
from dataset_pipeline.fingerprints import FingerprintError, collect_language_dependencies
from dataset_pipeline.gates import gate2
from dataset_pipeline.ingestion import RawRecord
from dataset_pipeline.pipeline import filter_compiler
from dialect_compiler.compiler import DialectCompiler
from dialect_compiler.paper_examples import load_paper_examples
from dialect_compiler.schema import VerifyStatus
from gaofeng_grammar import AnalysisStatus, morph_lattice
from gaofeng_grammar.benchmark_pure_vs_jieba import G459
from hakka_pivot_bridge import LocalHakkaTranslator, TranslationVerifier


@pytest.fixture(scope="module")
def compiler():
    instance = DialectCompiler(backend="gaofeng_18ch", auto_bootstrap=False)
    instance.verify("")
    yield instance
    instance.close()


@pytest.fixture(scope="module")
def examples():
    return load_paper_examples(G459)


@pytest.mark.parametrize("length", [1, 5, 6])
def test_unseen_input_is_never_verified(compiler, examples, length):
    engine = compiler._gaofeng_18ch
    text = "".join(chr(i) for i in range(0x3400, 0x4dc0) if chr(i) not in engine.lattice.lexicon)[:length]
    assert engine.analyze(text).status is AnalysisStatus.AMBIGUOUS
    ir = compiler.verify(text)
    assert ir.analysis_status == "AMBIGUOUS"
    assert ir.status is VerifyStatus.UNCHECKED
    assert ir.diagnostics[0].code == "W_GRAMMAR_AMBIGUOUS"
    messages = [{"role": "assistant", "content": text}]
    record = RawRecord("sft_train", 1, "translate_zh2hk", messages, "formal", 1)
    kept, rejected = filter_compiler([record], compiler)
    assert not kept and len(rejected) == 1
    ctx = SimpleNamespace(compiler=compiler, bundle=SimpleNamespace(preferences=[]),
                          rows=[("train", dict(vars(record), record_id="probe"))])
    assert not gate2(ctx).passed
    assert not TranslationVerifier(compiler).verify(examples[1]["zh"], text, []).ok


def test_protected_code_is_not_a_prose_translation(compiler, examples):
    verifier = TranslationVerifier(compiler)
    code = "`ABC123`"
    assert verifier.verify(code, code, ["ABC123"]).ok
    for text in ("ABC123", code):
        assert not verifier.verify(examples[1]["zh"], text, []).ok


def test_paper_provenance_and_body(compiler, examples):
    assert [r["num"] for r in examples if r["hk_note_span"]] == [187, 188]
    for row in examples:
        assert row["hk_body"] == row["hk"][slice(*row["hk_body_span"])]
        if row["hk_note_span"]:
            assert row["hk_body"] + row["hk"][slice(*row["hk_note_span"])] == row["hk"]
        assert compiler.verify(row["hk_body"]).is_clean, row["num"]
    assert not compiler.verify(examples[186]["hk"]).is_clean  # no global text stripping


@pytest.mark.parametrize("number,label,pos", [
    (8, "DITRANSITIVE", "P_DAT"), (81, "CAUS_PASS", "P_CAUS_PASS"),
    (107, "CAUS_PASS", "P_CAUS_PASS"), (174, "PASSIVE_ZHE", "P_PASS"),
    (245, "PASSIVE_ZHE", "P_PASS"), (247, "PASSIVE_ZHE", "P_PASS"),
    (367, "PASSIVE_ZHE", "P_PASS"),
])
def test_voice_and_recipient_frames(compiler, examples, number, label, pos):
    text = examples[number - 1]["hk_body"]
    analysis = compiler._gaofeng_18ch.analyze(text)
    (clause, node), = [(cl, n) for cl in analysis.clauses for n in cl.constituents if n.label == label]
    assert text[slice(*node.char_span)] == node.text
    slots = dict(node.slots)
    marker = clause.cohorts[slots["DAT" if label == "DITRANSITIVE" else "MARKER"]]
    assert marker.primary.pos == pos
    if label == "DITRANSITIVE":
        assert node.features.get("ROLE") == "RECIPIENT"
        assert slots["DAT"] - slots["VERB"] > 3
    if label == "CAUS_PASS":
        assert node.features.get("VOICE") == "CAUS_OR_PASS"
        assert slots["MARKER"] < slots["AGENT"] < slots["VERB"]


def test_negation_and_case(compiler):
    path = Path.home() / ".local/share/hkrime-lm/colab_bundle/simpo_pairs.jsonl"
    pairs = [json.loads(line) for line in path.read_text().splitlines() if line.strip()]
    ir = compiler.verify(pairs[32]["good"])
    assert ir.is_clean
    assert any(a.pos == "NEG" and b.pos == "PREP" for cl in ir.clauses
               for a, b in zip(cl.tokens, cl.tokens[1:]))
    assert compiler.verify("尔哪样冇转去见汝丈人婆啊？").is_clean
    assert "GF-CH01-CASE-NOM" in {
        d.code for d in compiler.verify("尔哪样冇转去见尔丈人婆啊？").errors
    }


@pytest.mark.parametrize("text", ["莫分细阿僬儿搞坏开电脑。", "莫分搞坏开"])
def test_prohibition_can_scope_over_result(compiler, text):
    assert compiler.verify(text).is_clean
    clause = compiler._gaofeng_18ch.analyze(text).clauses[0]
    assert clause.mood == "IMPERATIVE_NEG"
    assert any(c.surface == "开" and c.primary.pos == "ASP" for c in clause.cohorts)


def test_final_mood_without_question_mark(compiler, examples):
    for i in (409, 410):
        text = examples[i-1]["hk_body"].rstrip("？")
        assert compiler._gaofeng_18ch.analyze(text).clauses[-1].mood == "INTERROGATIVE"


def test_resource_inventory_and_drift(tmp_path, monkeypatch):
    def collect():
        return collect_language_dependencies(TOOLS, morph_lattice.DEFAULT_KB_PATH)["files"]
    original = collect()
    assert set(original) >= {"paper_zidian", "rime/hakka.dict.yaml", "rime/hakka_zon.dict.yaml",
                             "rime/cn_dicts/base.dict.yaml", "jieba_pos"}
    test_path = tmp_path / "dictionary.txt"
    monkeypatch.setattr(morph_lattice, "PAPER_ZIDIAN_PATH", test_path)
    with pytest.raises(FingerprintError):
        collect()
    test_path.write_text("test-only")
    assert collect()["paper_zidian"] != original["paper_zidian"]

def test_unchecked_retry_falls_back_to_source(compiler, examples, monkeypatch):
    translator = LocalHakkaTranslator(compiler=compiler, max_retries=1)
    calls = []

    def respond(*args, **kwargs):
        calls.append(1)
        return "ABC123"

    monkeypatch.setattr(translator, "_call_ollama", respond)
    source = examples[1]["zh"]
    assert translator.zh_to_hakka(source, []) == source
    assert len(calls) == 2
