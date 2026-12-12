#!/usr/bin/env python3
"""
Chapters 6, 9.3, 15.1 — Verb Aspect Markers, Resultative/Directional/Potential/Degree Complements.
Source: 高峰镇客家方言系统语法体系.md §6, §9.3, §15.1.
"""
from __future__ import annotations

from .avm import FeatureSet, MorphemeReading
from .cg_engine import CGRule, ContextTest, ReadingMatcher


def _r(surface: str, pos: str, feats: dict, py: str, gloss: str, ch: str) -> MorphemeReading:
    return MorphemeReading(
        surface=surface, lemma=surface, pos=pos,
        features=FeatureSet.from_dict(feats),
        pinyin=py, gloss=gloss, provenance="grammar_18ch", chapter_ref=ch, confidence=1.0,
    )


ASPECT_COMPLEMENT_LEXICON: list[MorphemeReading] = [
    # §6 & §15.1 Core Aspect Markers (multi-reading cohorts disambiguated by CG-3!)
    _r("开去", "POSTVERBAL", {"URGE": True, "FIXED": True}, "hoi1 si4", "动后固定组合，指令中加强催促", "§6 #203、320"),
    _r("开", "ASP", {"ASPECT": "PERF", "POST_VERBAL": True}, "hoi1", "完成体(动后)", "§6,§15.1"),
    _r("开", "V", {"LEXICAL_OPEN": True}, "hoi1", "打开/开启", "§6"),
    _r("矣", "SFP", {"ASPECT": "CHANGE", "SLOT": 1}, "qe", "句末变化/完成助词", "§6,§12,§17.3"),
    _r("欸矣", "SFP", {"ASPECT": "CHANGE", "EMPH": True, "SLOT": 1}, "qe1 qe2", "同音异调强调完成", "§17.3"),
    _r("紧", "ASP", {"ASPECT": "PROG", "SEPARABLE_VO": True}, "gin3", "进行/持续体", "§6,§15.1"),
    _r("紧", "ADJ", {"TIGHT": True}, "gin3", "紧", "§6"),
    _r("稳", "ASP", {"ASPECT": "DUR_HOLD"}, "vun3", "稳持/附着持续体", "§6"),
    _r("倒", "COMP_RES", {"TELIC": "ATTAINMENT"}, "dau3", "结果达成补语(上声 dau3)", "§6,§15.1"),
    _r("到", "COMP_DIR", {"TELIC": "GOAL_ENDPOINT"}, "dau4", "趋向终点补语(去声 dau4)", "§15.1"),
    _r("齐", "ASP", {"ASPECT": "COMPLETIVE"}, "ce2", "完结体(完/全部完成)", "§15.1"),
    _r("噻", "ASP", {"ASPECT": "EXHAUSTIVE"}, "thai1", "耗尽体(光/掉)", "§15.1"),
    _r("过", "ASP", {"ASPECT": "EXP"}, "go4", "经历体", "§6"),
    _r("过", "P_COMP", {"COMP_TYPE": "DIFF"}, "go4", "差比标记(A+Adj+过+B)", "§9.1"),
    _r("过", "ADV_DEG", {"DEGREE": "EXCESSIVE"}, "go4", "太/过于(过+Adj)", "§16.2"),
    _r("下儿", "ASP", {"ASPECT": "DELIM"}, "han4 r", "尝试/短时体(一下)", "§6,§13.2"),
    _r("一下儿", "ASP", {"ASPECT": "DELIM"}, "jit1 han4 r", "一下", "§13.2"),
    _r("一下的", "ASP", {"ASPECT": "DELIM"}, "jit1 han4 dit2", "一下", "§13.2"),
    _r("下子", "ASP", {"ASPECT": "DELIM"}, "han4 zu3", "一下", "§13.2"),
    # Directional & compound complements (§6, §15.1)
    _r("䟘身", "COMP_DIR", {"DIR": "UP"}, "hong1 sin1", "起来/起身", "§15.1"),
    _r("䟘身来", "COMP_DIR", {"DIR": "UP_TOWARD"}, "hong1 sin1 loi2", "起来", "§15.1"),
    _r("返转", "COMP_DIR", {"DIR": "BACK"}, "fan3 zon3", "返回", "§15.1"),
    _r("颠倒转来", "ADV", {"DIR": "REVERSE"}, "den1 dau3 zon3 loi2", "反过来", "§15.1"),
    _r("亢該", "COMP_DEG", {"DEGREE": "EXTREME"}, "kong4 gai4", "极了/得要命", "§15.1"),
    _r("亢该", "COMP_DEG", {"DEGREE": "EXTREME"}, "kong4 gai4", "极了/得要命", "§15.1"),
    # Potential / Degree complement linker `得`
    _r("得", "PART_POT", {"POTENTIAL": True}, "det1", "可能/程度补语标记", "§9.3,§15.1"),
    _r("得", "V_MOD", {"MODALITY": "ABILITY_PERM"}, "det1", "可以/行", "§8"),
    # §6 Native VO verb `成果` (sang2 go3 = 结果实, e.g. `成无成` / `今年著成果矣`) vs Mandarin N `成果`
    _r("成", "V", {"FRUIT_BEAR": True}, "sang2", "结果实/成为(如 啲果成咁多/成无成)", "§6"),
    _r("成果", "V", {"VO_VERB": True}, "sang2 go3", "结果实(成无成)", "§6"),
    _r("成果", "N", {"SEMTYPE": "ABSTRACT"}, "sin2 go3", "成果(书面语名词)", "§6"),
    # Mandarin aspect markers flagged as violations unless protected
    _r("了", "ASP_MANDARIN", {"FORBIDDEN": "ASP_LE"}, "", "普通话动态助词了(应用开/矣)", "§6"),
]

# ── CG-3 Disambiguation Rules for Chapters 6 & 15.1 ──
CH06_15_CG_RULES: list[CGRule] = [
    # `开`: after a verb or resultative complement -> ASP[PERF]; clause-initial or after modal/neg -> V[open]
    CGRule(
        rule_id="CG-CH06-HOI-ASP",
        chapter_ref="§6,§15.1",
        action="SELECT",
        target=ReadingMatcher(surface="开", pos="ASP"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"V", "COMP_RES", "COMP_DIR", "ADJ", "ASP"}))),),
        description="动词/补语/形容词后紧跟 `开` 选为完成体 ASP[PERF]",
    ),
    CGRule(
        rule_id="CG-CH06-HOI-VERB",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="开", pos="V"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"V_MOD", "NEG", "PRON"}))),),
        description="主语/否定/能愿后直接出现的 `开` 选为实义动词 V",
    ),
    # `过`: before ADJ -> ADV_DEG (`过少/过多`); after ADJ & before NP/PRON -> P_COMP (`高过西面头个`); after V -> ASP[EXP]
    CGRule(
        rule_id="CG-CH16-GO-DEG",
        chapter_ref="§16.2",
        action="SELECT",
        target=ReadingMatcher(surface="过", pos="ADV_DEG"),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(pos="ADJ")),),
        description="`过 + Adj`（如 过少/过多）选为程度副词 ADV_DEG",
    ),
    CGRule(
        rule_id="CG-CH09-GO-COMP",
        chapter_ref="§9.1",
        action="SELECT",
        target=ReadingMatcher(surface="过", pos="P_COMP"),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos="ADJ")),
            ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"N", "PRON", "DEM", "DEM_CLF", "LOC"}))),
        ),
        description="`Adj + 过 + NP/PRON` 选为高峰差比标记 P_COMP",
    ),
    CGRule(
        rule_id="CG-CH06-GO-EXP",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="过", pos="ASP"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"V", "COMP_RES", "COMP_DIR"}))),),
        description="动词后紧跟 `过` 选为经历体 ASP[EXP]",
    ),
    # `紧`: after V -> ASP[PROG]
    CGRule(
        rule_id="CG-CH06-GIN-ASP",
        chapter_ref="§6,§15.1",
        action="SELECT",
        target=ReadingMatcher(surface="紧", pos="ASP"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"V", "V_EXIST"}))),),
        description="动词/存在动词后紧跟 `紧` 选为进行/持续体 ASP[PROG]",
    ),
    # `得`: between V and C/ADV/ADJ -> PART_POT; after `都/著/正` -> V_MOD
    CGRule(
        rule_id="CG-CH09-DET-POT",
        chapter_ref="§9.3,§15.1",
        action="SELECT",
        target=ReadingMatcher(surface="得", pos="PART_POT"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos="V")),),
        description="动词后紧跟 `得` 选为可能/程度补语标记 PART_POT",
    ),
    CGRule(
        rule_id="CG-CH08-DET-MOD",
        chapter_ref="§8",
        action="SELECT",
        target=ReadingMatcher(surface="得", pos="V_MOD"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(surface=frozenset({"都", "著", "正", "冇", "无"}))),),
        description="`都/著/正/冇/无 + 得` 选为能愿动词 V_MOD",
    ),
    # `成果`: after focus/neg/modal/time (`今年著成果矣`) -> V[sang2 go3 结果实]; after `个`/CLF/V -> N
    CGRule(
        rule_id="CG-CH06-SANGGO-VERB",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="成果", pos="V"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"ADV_FOCUS", "NEG", "V_MOD", "ADV_TIME"}))),),
        description="焦点副词/否定/能愿后 `成果`（如 今年著成果矣）选为客语动宾动词 V[sang2 go3 结果实]",
    ),
    CGRule(
        rule_id="CG-CH06-SANGGO-NOUN",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="成果", pos="N"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"PART_GE", "CLF", "DEM_CLF", "V"}))),),
        description="定语/量词/动词后 `成果`（如 研究个成果、取得成果）选为书面语名词 N",
    ),
]

LEXICON = ASPECT_COMPLEMENT_LEXICON
CG_RULES = CH06_15_CG_RULES
