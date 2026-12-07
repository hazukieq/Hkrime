#!/usr/bin/env python3
"""Unit & regression test suite for the 5-stage local `dialect_transcriber.py`."""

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

from dialect_transcriber import (  # noqa: E402
    DEFAULT_TRANSFER_PROFILE,
    DialectTranscriber,
    load_transfer_profile,
)


class DialectTranscriberTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.profile = load_transfer_profile(DEFAULT_TRANSFER_PROFILE)
        cls.transcriber = DialectTranscriber(cls.profile)

    def test_golden_transfers_all_pass(self) -> None:
        for item in self.profile.golden_transfers:
            src = str(item["src"])
            reg = str(item.get("register", "formal"))
            out, traces = self.transcriber.transcribe_sentence(src, register=reg)
            for req in item.get("must_contain") or []:
                self.assertIn(req, out, msg=f"({reg}) {src} -> {out}")
            for forb in item.get("must_not_contain") or []:
                self.assertNotIn(forb, out, msg=f"({reg}) {src} -> {out}")
            for ct in traces:
                self.assertEqual(ct.best.violations, [], msg=f"Violations on {src} -> {out}: {ct.best.violations}")

    def test_register_formal_vs_colloquial_contrast(self) -> None:
        src = "我还没吃饭呢，先做好一个拼音表。"
        out_f, _ = self.transcriber.transcribe_sentence(src, register="formal")
        out_c, _ = self.transcriber.transcribe_sentence(src, register="colloquial")
        self.assertIn("吂曾", out_f)
        self.assertIn("才", out_f)
        self.assertIn("先。", out_f)
        self.assertIn("吂", out_c)
        self.assertIn("先。", out_c)
        self.assertNotEqual(out_f, out_c)

    def test_stage4_symbolic_checker_repairs_and_grades(self) -> None:
        repaired, repairs, violations, toks, gram_sc = self.transcriber.checker.check_and_repair("尔鞋在眠床底矣矣")
        self.assertEqual(repaired, "汝鞋在眠床底矣")
        self.assertEqual(violations, [])
        self.assertTrue(any("尔鞋->汝鞋" in r for r in repairs))
        self.assertTrue(any("dedup:矣矣->矣" in r for r in repairs))
        self.assertIn("汝", toks)
        self.assertIsInstance(gram_sc, float)

    def test_stage5_local_lm_reranker(self) -> None:
        self.transcriber.lm.fit_clauses([
            ["吾", "穰", "东西", "拾好", "先"],
            ["吾", "穰", "实现", "思路", "写", "开", "下来"],
            ["我个", "东西", "着", "哪人", "摞", "矣"],
        ])
        self.assertTrue(self.transcriber.lm.trained)
        sc_good = self.transcriber.lm.score_tokens(["吾", "穰", "东西", "拾好", "先"])
        sc_rand = self.transcriber.lm.score_tokens(["东西", "先", "吾", "拾好", "穰"])
        self.assertGreater(sc_good, sc_rand)

    def test_cli_eval_and_batch_transcribe_jsonl(self) -> None:
        script = str(TOOLS_DIR / "dialect_transcriber.py")
        res_eval = subprocess.run([sys.executable, script, "eval"], capture_output=True, text=True, check=False)
        self.assertEqual(res_eval.returncode, 0, msg=res_eval.stdout + res_eval.stderr)

        with tempfile.TemporaryDirectory() as td:
            in_path = Path(td) / "mandarin.txt"
            out_path = Path(td) / "hakka.jsonl"
            in_path.write_text("他比我高。\n我把所有东西收拾好先。\n", encoding="utf-8")
            res = subprocess.run(
                [sys.executable, script, "transcribe", str(in_path), "--register", "both", "-f", "jsonl", "-o", str(out_path)],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(res.returncode, 0, msg=res.stderr)
            recs = [json.loads(l) for l in out_path.read_text(encoding="utf-8").splitlines() if l.strip()]
            self.assertEqual(len(recs), 4)
            self.assertEqual(recs[0]["tgt"], "其高过吾。")
            self.assertIn("穰", recs[2]["tgt"])

    def test_structural_safety_invariants(self) -> None:
        # 1. Long comparative with trailing complement / trailing clause must NOT hoist clause tail
        out1, _ = self.transcriber.transcribe_sentence("现在女生发育都比我们以前早很多了", register="colloquial")
        self.assertIn("早过吾人往时偌多矣", out1)
        out2, _ = self.transcriber.transcribe_sentence("一个女生感觉声线比他雄厚是咋回事", register="colloquial")
        self.assertIn("雄厚过其係該回事", out2)
        # 2. Pre-verbal `给我 + V` must NOT flip following verb phrase behind `分吾`
        out3, _ = self.transcriber.transcribe_sentence("难吃你可以不吃给我说搞啥子", register="colloquial")
        self.assertIn("分吾讲搞儿該", out3)
        # 3. Sequential `先...再...` must NOT postpose `先` to clause end
        out4, _ = self.transcriber.transcribe_sentence("先去学校再回家", register="colloquial")
        self.assertTrue(out4.startswith("先去学校"), msg=out4)
        # 4. Generative morphological decomposition (`X+是`, `X+的`) without piecemeal YAML listing
        out5, _ = self.transcriber.transcribe_sentence("这真是很好的办法，只是我总是忘记", register="formal")
        self.assertIn("真係", out5)
        self.assertIn("只係", out5)
        self.assertIn("总係", out5)
        # 5. Formal register must NOT be polluted by colloquial thesis glossary words like `估计->计倒`
        out6, _ = self.transcriber.transcribe_sentence("真是无法估计", register="formal")
        self.assertIn("真係无法估计", out6)

    def test_full_grammar_system_coverage(self) -> None:
        # §13.1 plural kinship/title + 们 -> 渠人
        out1, _ = self.transcriber.transcribe_sentence("老师们下午吃完饭了", register="colloquial")
        self.assertIn("老师渠人", out1)
        self.assertIn("下昼", out1)
        self.assertIn("食齐", out1)
        # §15.1 V + 起来 -> 䟘身来 & §16.2 越...越... -> 紧...紧...
        out2, _ = self.transcriber.transcribe_sentence("说起来，我越想越觉得幸亏早点来了", register="colloquial")
        self.assertIn("讲䟘身来", out2)
        self.assertIn("紧惗紧觉得", out2)
        self.assertIn("好得", out2)
        # §16.1/§17.1 是不是 / 可不可以 / 除了 / 才行 / 吧->哇
        out3, _ = self.transcriber.transcribe_sentence("除了你，是不是这样才行吧？", register="colloquial")
        self.assertIn("除开", out3)
        self.assertIn("係靡係", out3)
        self.assertIn("正得", out3)
        self.assertIn("哇", out3)


if __name__ == "__main__":
    unittest.main()
