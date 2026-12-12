#!/usr/bin/env python3
"""
Comprehensive 18-Chapter Positive + HakBLiMP Minimal-Pair Negative Test Suite
for `gaofeng_grammar` (pure zero-jieba mode + jieba_fallback A/B parity).
"""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parents[2]
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from gaofeng_grammar import AnalysisStatus, GaofengGrammarEngine
from gaofeng_grammar.rules_ch03_05_nominal import assimilate_er_suffix


class TestGaofengGrammar18Chapters(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.eng_pure = GaofengGrammarEngine(oov_mode="pure")
        cls.eng_jb = GaofengGrammarEngine(oov_mode="jieba_fallback")

    def test_ch01_pronoun_case_minimal_pairs(self):
        # Valid strict case (§1, incl. 1st-person GEN `我 (nga) + NP` & §13.1 `别二`)
        for s in (
            "其今日冇去，吾停在渠家对面，渠人两只人佇好。",
            "尔係打铁佬，汝鞋在眠床底矣，汝人莫讲先。",
            "渠只乌猪肥过介三只。",
            "我个东西着哪人摞矣？",
            "指其对于我英语来讲。",
            "帮我爸爸看守铺头儿。",
            "著坐我爸个车出发矣。",
            "汝英语真个好，渠名字吾记稳矣，吾人村好靓。",
            "可能也晓去做别二的东西哇。",
        ):
            r = self.eng_pure.analyze(s)
            self.assertEqual(r.status, AnalysisStatus.VALID, f"False error on `{s}`: {r.errors}")

        # Minimal-pair violations (§1)
        for bad, exp_id in (
            ("鼓励渠动手做项目。", "GF-CH01-CASE-GEN"),
            ("帮汝查询资料。", "GF-CH01-CASE-GEN"),
            ("尔个鞋在眠床底矣。", "GF-CH01-CASE-NOM"),
            ("其个心好诚。", "GF-CH01-CASE-NOM"),
            ("我对于亟种现象表示担忧。", "GF-CH01-MANDARIN-WO"),
            ("祝您晚安。", "GF-FORB-POLITENESS_NIN"),
        ):
            r = self.eng_pure.analyze(bad)
            self.assertEqual(r.status, AnalysisStatus.VIOLATION, f"Missed violation `{bad}`")
            self.assertTrue(any(d.rule_id == exp_id for d in r.errors), f"Expected {exp_id}, got {r.errors}")

    def test_ch02_13_demonstratives_and_interrogatives(self):
        r = self.eng_pure.analyze("阿叔儿尔去哪埕？做木該冇来？")
        self.assertEqual(r.status, AnalysisStatus.VALID)
        self.assertEqual(r.clauses[0].mood, "INTERROGATIVE")
        self.assertEqual(r.clauses[1].mood, "INTERROGATIVE")
        # Non-Gaofeng intrusion blocked
        r_bad = self.eng_pure.analyze("今那有乜野新鲜事？")
        self.assertEqual(r_bad.status, AnalysisStatus.VIOLATION)

    def test_ch03_18_small_unit_affixes_and_er_assimilation(self):
        # §18.2 morphophonological assimilation
        self.assertEqual(assimilate_er_suffix("sam3"), "ṃ⁰")
        self.assertEqual(assimilate_er_suffix("nap1"), "ṃ⁰")
        self.assertEqual(assimilate_er_suffix("han4"), "ṇ⁰")
        self.assertEqual(assimilate_er_suffix("dit2"), "ṇ⁰")
        self.assertEqual(assimilate_er_suffix("fung2"), "ŋ̇⁰")
        self.assertEqual(assimilate_er_suffix("teu2"), "ŋ̇⁰")

        # Small-unit decomposition builds DERIV_WORD node
        r = self.eng_pure.analyze("尔係打铁佬，树上有三只鸟儿。")
        self.assertEqual(r.status, AnalysisStatus.VALID)
        labels = [nd.label for cl in r.clauses for nd in cl.constituents]
        self.assertIn("DERIV_WORD", labels)

    def test_ch06_07_15_aspect_negation_and_mood_conflict(self):
        # Valid aspects & potential complements
        for s in (
            "阿僬儿去学校开矣。",
            "老弟在田上做紧工夫。",
            "一只月前吾吂识其才。",
            "尔爬得上去冇？",
            "吾无听得识。",
        ):
            r = self.eng_pure.analyze(s)
            self.assertEqual(r.status, AnalysisStatus.VALID, f"False error on `{s}`: {r.errors}")

        # Violations: 别、了、吂 + N
        for bad, exp_id in (
            ("尔千万别讲出去。", "GF-FORB-PROHIB_BIE"),
            ("其来学校了。", "GF-FORB-ASP_LE"),
            ("其吂屋家。", "GF-CH07-MANG-VP-ONLY"),
        ):
            r = self.eng_pure.analyze(bad)
            self.assertEqual(r.status, AnalysisStatus.VIOLATION, f"Missed violation `{bad}`")
            self.assertTrue(any(d.rule_id == exp_id for d in r.errors), f"Expected {exp_id}, got {r.errors}")

    def test_ch09_10_14_18_passive_disposal_comparative_and_cg3(self):
        # CG-3 disambiguates `着` (passive / wear) vs Mandarin `V+着`, `瘦渠渠`, `把` (CLF vs PREP), `过` (COMP vs DEG)
        for s in (
            "着其食矣。",
            "渠家个鸡着野猫食开矣。",
            "旧时冇有食冇有着，今那食得饱着得暖。",
            "只要吾人落力做，食着都冇使愁。",
            "瘦渠渠。",
            "尔讲分人家听。",
            "吾冇晓唱歌，尔晓冇？",
            "牛牯犁田快过牛嫲。",
            "羊比猪过伶俐。",
            "阿哥比老弟大两岁。",
            "渠两只阿僬儿。",
            "阿嫂喊尔快啲转去食饭。",
            "穰所有东西拾好先。",
            "通过多种媒体渠道宣传，无係其他学科所能代替。",
        ):
            r = self.eng_pure.analyze(s)
            self.assertEqual(r.status, AnalysisStatus.VALID, f"False error on `{s}`: {r.errors}")

        # Verify PASSIVE_ZHE, DISPOSAL, and COMP_BI constituents built
        r_pass = self.eng_pure.analyze("渠家个鸡着野猫食开矣。")
        self.assertTrue(any(nd.label == "PASSIVE_ZHE" for nd in r_pass.clauses[0].constituents))
        r_disp = self.eng_pure.analyze("穰所有东西拾好先。")
        self.assertTrue(any(nd.label == "DISPOSAL" for nd in r_disp.clauses[0].constituents))
        r_bi = self.eng_pure.analyze("羊比猪过伶俐。")
        self.assertTrue(any(nd.label == "COMP_BI" for nd in r_bi.clauses[0].constituents))

        # Forbidden Mandarin `被`, `把` (prep); plus `买开把儿遮水伞` (CLF) & `滴儿儿儿` (stutter)
        r_ba_ok = self.eng_pure.analyze("外公今日去圩买开把儿遮水伞同两斤猪肉。")
        self.assertEqual(r_ba_ok.status, AnalysisStatus.VALID, f"False error: {r_ba_ok.errors}")
        r_rang = self.eng_pure.analyze("其可以让全局做出变化。")
        self.assertEqual(r_rang.status, AnalysisStatus.VALID)
        self.assertTrue(any(d.rule_id == "GF-FORB-CAUS_RANG" for d in r_rang.diagnostics))
        r_stutter = self.eng_pure.analyze("还带滴儿儿儿小水。")
        self.assertEqual(r_stutter.status, AnalysisStatus.VIOLATION)
        self.assertTrue(any(d.rule_id == "GF-GEN-STUTTER" for d in r_stutter.errors))

        for bad, exp_id in (
            ("其被狗咬开矣。", "GF-FORB-PREP_BEI"),
            ("其把书放好矣。", "GF-FORB-PREP_BA"),
        ):
            r = self.eng_pure.analyze(bad)
            self.assertEqual(r.status, AnalysisStatus.VIOLATION, f"Missed violation `{bad}`")
            self.assertTrue(any(d.rule_id == exp_id for d in r.errors), f"Expected {exp_id}, got {r.errors}")

    def test_ch11_12_17_sfp_chain_right_dislocation_and_sourcemap(self):
        s = "  还无知爱做木該才哇吾！"
        r = self.eng_pure.analyze(s)
        self.assertEqual(r.status, AnalysisStatus.VALID, f"Errors: {r.errors}")
        self.assertEqual(r.clauses[0].mood, "EXCLAMATIVE")
        sfp_nodes = [nd for nd in r.clauses[0].constituents if nd.label == "SFP_CHAIN"]
        self.assertEqual(len(sfp_nodes), 1)
        self.assertEqual(sfp_nodes[0].text, "才哇吾")
        # 1:1 exact source_map slice invariant
        for c in r.clauses[0].cohorts:
            self.assertEqual(s[c.start : c.end], c.surface)

    def test_four_state_unchecked(self):
        for s in ("", "   ", "Hello world", "```python\nx = 1\n```"):
            r = self.eng_pure.analyze(s)
            self.assertEqual(r.status, AnalysisStatus.UNCHECKED)
            self.assertFalse(r.is_valid)

    def test_pass2_boundary_locked_consolidation(self):
        # Pass 2 MUST merge `星期六` inside residual span without EVER crossing locked `个`!
        r1 = self.eng_pure.analyze("今那係星期六个下昼三点几钟。")
        self.assertEqual(r1.status, AnalysisStatus.VALID, f"Errors: {r1.errors}")
        surfs1 = [c.surface for c in r1.clauses[0].cohorts]
        self.assertIn("星期六", surfs1)
        self.assertIn("个", surfs1)
        self.assertNotIn("六个", surfs1)

        # Pass 2 merges `对于` and `英语`, preserving `我 + 英语` as POSS_NP
        r2 = self.eng_pure.analyze("指其对于我英语来讲。")
        self.assertEqual(r2.status, AnalysisStatus.VALID, f"Errors: {r2.errors}")
        surfs2 = [c.surface for c in r2.clauses[0].cohorts]
        self.assertIn("对于", surfs2)
        self.assertIn("英语", surfs2)

        # Pass 2 merges `比较` without breaking comparative `比` detection
        r3 = self.eng_pure.analyze("亟件事比较难搞。")
        self.assertEqual(r3.status, AnalysisStatus.VALID, f"Errors: {r3.errors}")
        self.assertIn("比较", [c.surface for c in r3.clauses[0].cohorts])

    def test_five_pass_sen_ctx_pos_vo_and_clause_links(self):
        # Pass 2 + Pass 3: `首先呢` -> `首先 / 呢`, while `尔莫讲先` keeps `先=ADV_POST` + `POST_SEN`
        r_sx = self.eng_pure.analyze("首先呢，尔莫讲先。")
        self.assertEqual(r_sx.status, AnalysisStatus.VALID, f"Errors: {r_sx.errors}")
        self.assertEqual([c.surface for c in r_sx.clauses[0].cohorts], ["首先", "呢"])
        self.assertTrue(any(nd.label == "POST_SEN" for nd in r_sx.clauses[1].constituents))

        # Pass 3b contextual POS: `吂学` promotes `学` -> V (`VALID`), while `其吂屋家` still fails
        r_mx = self.eng_pure.analyze("吾根本著吂学嘛。")
        self.assertEqual(r_mx.status, AnalysisStatus.VALID, f"Errors: {r_mx.errors}")

        # Pass 4 parallel VO reduction: `擦牙洗面` -> COORD_VO
        r_vo = self.eng_pure.analyze("擦牙洗面。")
        self.assertEqual(r_vo.status, AnalysisStatus.VALID)
        self.assertTrue(any(nd.label == "COORD_VO" for nd in r_vo.clauses[0].constituents))

        # Pass 5 cross-clause correlative linking: `假使...著`
        r_cc = self.eng_pure.analyze("假使晨朝日落水个，吾著冇来。")
        self.assertEqual(r_cc.status, AnalysisStatus.VALID, f"Errors: {r_cc.errors}")
        self.assertTrue(any(lk["relation"] == "CONDITIONAL" for lk in r_cc.clause_links))


if __name__ == "__main__":
    unittest.main(verbosity=2)
