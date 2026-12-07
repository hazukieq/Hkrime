#!/usr/bin/env python3
"""Regression & unit test suite for `dialect_segmenter.py` and `hakka_segmenter.py`."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent.parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from dialect_segmenter import (  # noqa: E402
    CharBMESModel,
    DEFAULT_PROFILE_PATH,
    DialectProfile,
    DialectSegmenter,
    GrammarGuidedSegmenter,
    LexiconViterbi,
    PrefixDict,
    discover_oov_compounds,
    evaluate_golden,
    extract_ngrams,
    load_profile,
    strip_markdown_markup,
)
import hakka_segmenter  # noqa: E402


class DialectSegmenterTest(unittest.TestCase):
    def setUp(self) -> None:
        self.profile = load_profile(DEFAULT_PROFILE_PATH)
        self.seg = DialectSegmenter(self.profile, backend="auto")

    def test_hakka_profile_golden_cases_pass(self) -> None:
        passed, total, failures = evaluate_golden(self.seg, self.profile.golden_cases)
        self.assertGreaterEqual(total, 10)
        self.assertEqual(passed, total, msg="\n".join(failures))

    def test_lossless_roundtrip_and_cjk_ext_chars(self) -> None:
        samples = [
            "讲䟘身来弥著无使担心",
            "𠊎屋家话讲得蛮正宗个哇",
            "开始开发软件不过个人无法分开",
            "吾吂曾食饭尔先去嫽",
        ]
        for s in samples:
            toks = self.seg.segment_clause(s)
            self.assertEqual("".join(toks), s)
            self.assertIn("讲䟘身来", self.seg.segment_clause("讲䟘身来弥著无使担心"))
            self.assertEqual(self.seg.segment_clause("𠊎屋家话")[0], "𠊎")
            self.assertEqual(self.seg.segment_clause("𠊎屋家话")[1], "屋家话")

    def test_tagged_output_preserves_slot_categories(self) -> None:
        tagged = self.seg.segment_clause_tagged("吾吂曾食饭矣")
        self.assertEqual([(t.text, t.tag) for t in tagged], [
            ("吾", "slot:pronoun"),
            ("吂曾", "frozen"),
            ("食饭", "frozen"),
            ("矣", "slot:structural_final"),
        ])

    def test_lexicon_viterbi_zero_dependency_backend(self) -> None:
        lex = LexiconViterbi({
            "制作": 5000,
            "软件": 8000,
            "动机": 3000,
            "非常": 9000,
            "单纯": 4000,
            "制": 100,
            "作": 100,
            "软": 100,
            "件": 100,
        })
        seg = DialectSegmenter(self.profile, backend="lexicon", lexicon=lex)
        got = seg.segment_clause("制作亟只软件个动机係非常之单纯个")
        self.assertEqual(got, ["制作", "亟只", "软件", "个", "动机", "係", "非常", "之", "单纯", "个"])

    def test_custom_cantonese_profile_dialect_agnostic(self) -> None:
        canto = DialectProfile(
            dialect_id="cantonese_demo",
            name="粤语示例",
            frozen_compounds=frozenset({"唔係", "點解", "屋企"}),
            protected_words=frozenset({"開始", "經過"}),
            functional_slots={
                "aspect": frozenset("咗緊過"),
                "final": frozenset("嘅啦咩"),
                "negation": frozenset("唔冇"),
                "pronoun": frozenset("佢"),
            },
        )
        lex = LexiconViterbi({"返": 500, "食飯": 3000, "工作": 4000})
        seg = DialectSegmenter(canto, backend="lexicon", lexicon=lex)
        self.assertEqual(seg.segment_clause("佢唔係返屋企食飯嘅咩"), ["佢", "唔係", "返", "屋企", "食飯", "嘅", "咩"])
        self.assertEqual(seg.segment_clause("開始工作咗"), ["開始", "工作", "咗"])

    def test_markdown_strip_and_ngrams_and_oov_discovery(self) -> None:
        md = (
            "---\ntitle: test\n---\n"
            "# 客语笔记\n"
            "```python\nprint('跳过代码')\n```\n"
            "吾去[学堂](https://example.com)读书矣。吾去学堂读书矣。吾去学堂读书矣。\n"
        )
        clauses = self.seg.segment_text(md, strip_markdown=True)
        # Code block text must be stripped
        flat = " ".join("".join(c) for c in clauses)
        self.assertNotIn("跳过代码", flat)
        self.assertIn("学堂", flat)

        bigrams = extract_ngrams(clauses, n=2, min_count=3)
        self.assertTrue(any(ng == ("读书", "矣") and c == 3 for ng, c in bigrams))

        # Test OOV discovery on repeated adjacent single-char content tokens
        toy_clauses = [["新", "造", "词", "来"], ["新", "造", "词", "去"], ["新", "造", "词", "啦"], ["别", "个", "人", "来"]]
        cands = discover_oov_compounds(
            toy_clauses,
            known_words=frozenset(),
            slot_chars=self.profile.all_slot_chars,
            min_count=3,
            min_pmi=0.5,
        )
        cand_words = [w for w, _, _ in cands]
        self.assertIn("新造", cand_words)

    def test_backward_compatible_hakka_segmenter_wrapper(self) -> None:
        self.assertEqual(
            hakka_segmenter.segment_hakka_clause("吾吂曾食饭"),
            ["吾", "吂曾", "食饭"],
        )
        self.assertIn("著係", hakka_segmenter.FROZEN_HAKKA_COMPOUNDS)
        self.assertIn("嫽", hakka_segmenter.FUNCTIONAL_SLOT_CHARS)

    def test_cli_eval_and_cut_jsonl(self) -> None:
        script = str(TOOLS_DIR / "dialect_segmenter.py")
        res_eval = subprocess.run(
            [sys.executable, script, "eval"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res_eval.returncode, 0, msg=res_eval.stdout + res_eval.stderr)

        with tempfile.TemporaryDirectory() as td:
            in_path = Path(td) / "sample.txt"
            out_path = Path(td) / "out.jsonl"
            in_path.write_text("吾吂曾食饭，尔先去嫽矣哇！\n", encoding="utf-8")
            res_cut = subprocess.run(
                [sys.executable, script, "cut", str(in_path), "-f", "jsonl", "-o", str(out_path)],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(res_cut.returncode, 0, msg=res_cut.stderr)
            lines = [json.loads(l) for l in out_path.read_text(encoding="utf-8").splitlines() if l.strip()]
            self.assertEqual(len(lines), 2)
            self.assertEqual(lines[0]["tokens"], ["吾", "吂曾", "食饭"])
            self.assertEqual(lines[1]["tokens"], ["尔", "先", "去", "嫽", "矣哇"])

    def test_prefix_dict_dag_and_soft_grammar_disambiguation(self) -> None:
        # `公开` is NOT in protected_words, yet contains aspect slot char `开`.
        # The unified DAG + 2D Viterbi should preserve `公开` while still splitting `写开` -> `写 / 开`.
        self.assertNotIn("公开", self.profile.protected_words)
        self.assertEqual(self.seg.segment_clause("公开透明"), ["公开", "透明"])
        self.assertEqual(self.seg.segment_clause("写开下来"), ["写", "开", "下来"])

        # Verify PrefixDict DAG directly
        pd = PrefixDict()
        pd.add_word("高峰", 100.0)
        pd.add_word("高峰镇", 200.0)
        pd.finalize()
        dag = pd.get_dag("高峰镇")
        self.assertEqual(dag[0], [1, 2])

    def test_productive_morphology_edges(self) -> None:
        self.assertEqual(self.seg.segment_clause("慢慢儿行"), ["慢慢儿", "行"])
        self.assertEqual(self.seg.segment_clause("闪闪儿"), ["闪闪儿"])
        self.assertEqual(self.seg.segment_clause("三棵梨树"), ["三棵", "梨树"])

    def test_char_bmes_hmm_oov_recovery(self) -> None:
        hmm = CharBMESModel()
        hmm.fit_from_weights({"山坡": 500, "山地": 500, "高地": 500, "草地": 500, "田": 500})
        self.assertTrue(hmm.trained)
        # `高坡` is OOV, but `高` has strong B-prob and `坡` has strong E-prob
        self.assertEqual(hmm.viterbi_cut("高坡"), ["高坡"])

    def test_explain_clause_and_cli_explain(self) -> None:
        steps = self.seg.explain_clause("吾穰我个实现思路写开下来")
        self.assertIs(GrammarGuidedSegmenter, DialectSegmenter)
        self.assertEqual([s.token.text for s in steps], ["吾", "穰", "我个", "实现", "思路", "写", "开", "下来"])
        # Verify aspect marker `开` received positive grammar transition bonus after `写`
        kai_step = [s for s in steps if s.token.text == "开"][0]
        self.assertEqual(kai_step.token.tag, "slot:aspect_complement")
        self.assertGreater(kai_step.transition, 0.0)

        script = str(TOOLS_DIR / "dialect_segmenter.py")
        res = subprocess.run(
            [sys.executable, script, "explain", "吾吂曾食饭"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, msg=res.stderr)
        self.assertIn("吾 / 吂曾 / 食饭", res.stdout)


if __name__ == "__main__":
    unittest.main()
