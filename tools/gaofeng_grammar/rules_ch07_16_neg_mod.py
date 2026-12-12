#!/usr/bin/env python3
"""
Chapters 7, 8, 16 — Negation System (Strict Functional Split), Copula, Modals, Focus & Degree Adverbs.
Source: 高峰镇客家方言系统语法体系.md §7, §8, §16.
"""
from __future__ import annotations

from .avm import FeatureSet, MorphemeReading
from .cg_engine import CGRule


def _r(surface: str, pos: str, feats: dict, py: str, gloss: str, ch: str) -> MorphemeReading:
    return MorphemeReading(
        surface=surface, lemma=surface, pos=pos,
        features=FeatureSet.from_dict(feats),
        pinyin=py, gloss=gloss, provenance="grammar_18ch", chapter_ref=ch, confidence=1.0,
    )


NEGATION_MODAL_LEXICON: list[MorphemeReading] = [
    # §7 & §16.1 Negation System (strict functional split)
    _r("冇", "NEG", {"POLARITY": "NEG_FACT", "REGISTER": "COLLOQ", "CAN_FINAL_Q": True}, "mau2", "不/没/吗", "§7,§11,§16.1"),
    _r("冇有", "V_NEG", {"POLARITY": "NEG_EXIST", "REGISTER": "COLLOQ"}, "mau2 jiu1", "没有", "§7,§16.1"),
    _r("冇得", "V_NEG", {"POLARITY": "NEG_POT"}, "mau2 det1", "不能/不行/没得", "§7,§16.1"),
    _r("无", "NEG", {"POLARITY": "NEG_FORMAL", "REGISTER": "FORMAL", "CAN_FINAL_Q": True}, "mo2", "不/没，句尾可构成是非问", "§7,§11,§16.1"),
    _r("无有", "V_NEG", {"POLARITY": "NEG_EXIST", "REGISTER": "FORMAL"}, "mo2 jiu1", "没有", "§7,§16.1"),
    _r("无使", "V_MOD_NEG", {"POLARITY": "NEG_NEED"}, "mo2 su3", "不用/不必", "§7,§16.1"),
    _r("冇使爱", "V_MOD_NEG", {"POLARITY": "NEG_NEED"}, "mau2 su3 qoi4", "不必", "§16.1"),
    _r("吂", "NEG", {"POLARITY": "NEG_UNREALIZED", "VP_ONLY": True, "CAN_FINAL_Q": True}, "men2", "还没(仅修饰VP)", "§6,§7,§11"),
    _r("吂曾", "NEG", {"POLARITY": "NEG_UNREALIZED", "VP_ONLY": True}, "men2 ten2", "未曾", "§6,§7"),
    _r("莫", "NEG_PROHIB", {"POLARITY": "PROHIB", "MOOD": "IMPERATIVE_NEG"}, "muk2", "别/不要(祈使禁止)", "§7"),
    _r("切莫", "NEG_PROHIB", {"POLARITY": "PROHIB", "MOOD": "IMPERATIVE_NEG"}, "cet1 muk2", "切莫", "§7"),
    _r("千万莫", "NEG_PROHIB", {"POLARITY": "PROHIB", "MOOD": "IMPERATIVE_NEG"}, "cen1 van4 muk2", "千万别", "§7"),
    _r("约莫", "ADV", {"APPROX": True}, "jok1 mok2", "大约(副词，非禁止词莫)", "§8"),
    _r("计", "ADV", {"APPROX": True}, "ge4", "约/大约(约量副词)", "§5,§8 #121,#131"),
    _r("靡", "NEG", {"POLARITY": "NEG_SOFT"}, "", "旧文否定候选，读音待核", "§11,§16.1"),
    _r("靡係", "V_COP_NEG", {"POLARITY": "NEG_SOFT"}, "", "旧文否定候选，读音待核", "§16.1"),
    _r("无正", "ADV_NEG", {"POLARITY": "NEG_SOFT_DEG"}, "mo2 zin4", "不太/不怎么", "§16.1"),
    _r("冇正", "ADV_NEG", {"POLARITY": "NEG_SOFT_DEG"}, "mau2 zin4", "不太/不怎么", "§16.1"),
    _r("冇得冇", "ADV_NEG", {"POLARITY": "DOUBLE_NEG"}, "mau2 det1 mau2", "不得不", "§16.1"),
    _r("无得无", "ADV_NEG", {"POLARITY": "DOUBLE_NEG"}, "mo2 det1 mo2", "不得不", "§16.1"),
    _r("无係", "V_COP_NEG", {"POLARITY": "NEG_FORMAL"}, "mo2 he4", "不是", "§7,§16.1"),
    _r("冇係", "V_COP_NEG", {"POLARITY": "NEG_FACT"}, "mau2 he4", "不是", "§7,§12"),
    # Forbidden Mandarin prohibition & politeness
    _r("别", "NEG_MANDARIN", {"FORBIDDEN": "PROHIB_BIE"}, "", "普通话禁止词别(应用莫)", "§7"),
    _r("您", "PRON_MANDARIN", {"FORBIDDEN": "POLITENESS_NIN"}, "", "普通话敬称您(高峰无敬称，用尔/汝)", "§1"),

    # §8 & §16.2 Copula & Modals
    _r("係", "V_COP", {"COPULA": True}, "he4", "是", "§8"),
    _r("系", "V_COP", {"COPULA": True}, "he4", "是", "§8"),
    _r("著係", "V_COP", {"COPULA": True, "FOCUS": True}, "zu4 he4", "就是", "§8,§12"),
    _r("正係", "V_COP", {"COPULA": True, "FOCUS": True}, "zang4 he4", "正是", "§8,§17.1"),
    _r("爱", "V_MOD", {"MODALITY": "VOLITION_DEONTIC", "CAUS_CAPABLE": True}, "qoi4", "要/想要/使得", "§8,§15.2,§16.2"),
    _r("愿", "V_MOD", {"MODALITY": "VOLITION"}, "nzien4", "愿意/肯", "§8,§16.2"),
    _r("愿", "V", {"VOLITION": True}, "nzien4", "愿意/肯(独立谓词)", "§8,§16.2"),
    _r("想爱", "V_MOD", {"MODALITY": "VOLITION"}, "siong3 qoi4", "想要", "§16.2"),
    _r("惗爱", "V_MOD", {"MODALITY": "VOLITION"}, "nem3 qoi4", "想要", "§16.2"),
    _r("晓", "V_MOD", {"MODALITY": "ABILITY_EPISTEMIC"}, "sau3/hiau3", "会/懂得/将会", "§8,§16.2"),
    _r("有", "V_EXIST", {"EXIST": True}, "jiu1", "有", "§6"),

    # §8 & §16.2 Focus, Scope, Manner, Degree & Progressive Adverbs
    _r("著", "ADV_FOCUS", {"FOCUS": "THEN_JUST"}, "zu4", "就", "§8,§12"),
    _r("正", "ADV_FOCUS", {"FOCUS": "ONLY_THEN"}, "zang4", "才", "§8,§17.1"),
    _r("佟", "ADV_SCOPE", {"SCOPE": "ALL"}, "dung1", "都", "§8,§17.1"),
    _r("都", "ADV_SCOPE", {"SCOPE": "ALL"}, "du1", "都", "§8"),
    _r("定", "ADV_CERT", {"CERTAINTY": True}, "tin4", "一定", "§7 #137"),
    _r("拿稳", "ADV_CERT", {"CERTAINTY": True}, "na1 vun1", "一定", "§8 #307"),
    _r("拿稳", "V", {"FIXED": True}, "", "把东西拿牢", "§8 母语补证"),
    _r("止管", "ADV_MANNER", {"MANNER": "CARELESS"}, "zi3 gon3", "胡乱/随便", "§8 #205"),
    _r("火起", "V", {"FIXED": True}, "fo3 si3", "发火", "§11 #315"),
    _r("冇见", "V", {"FIXED": True, "INTERNAL": ("冇", "见")}, "mau2 gen4", "不见、消失", "§7 #429"),
    _r("仅知", "ADV_MANNER", {"MANNER": "CARELESS"}, "gun3 di1", "胡乱/随便", "§8"),
    _r("真架", "ADV_DEG", {"DEGREE": "HIGH"}, "zin1 ga4", "真的/很(论文标准用字)", "§8,§16.2"),
    _r("真个", "ADV_DEG", {"DEGREE": "HIGH"}, "zin1 ge3", "真的/很", "§8,§16.2"),
    _r("真真个", "ADV_DEG", {"DEGREE": "VERY_HIGH"}, "zin1 zin1 ge3", "真正地", "§16.2"),
    _r("不啲", "ADV_DEG", {"DEGREE": "EXTREME"}, "but1 dit2", "非常/极了", "§8"),
    _r("非啲", "ADV_DEG", {"DEGREE": "EXTREME"}, "bui1 dit2", "非常/极了", "§8,§16.2"),
    _r("蛮", "ADV_DEG", {"DEGREE": "HIGH"}, "man2", "蛮/挺", "§8"),
    _r("咁", "ADV_DEG", {"DEGREE": "DEICTIC"}, "gam3", "这么/那么", "§8"),
    _r("佇", "ADV_DEG", {"DEGREE": "HIGH"}, "nen1", "很/真", "§8,§16.2"),
    _r("恁", "ADV_DEG", {"DEGREE": "HIGH"}, "nim1", "很/挺", "§8"),
    _r("偌", "ADV_DEG", {"DEGREE": "VERY_HIGH"}, "nzia4", "非常/好(多)", "§8,§16.2"),
    _r("紧得紧", "ADV_PROG_DEG", {"DEGREE": "INCREASING"}, "gin3 det1 gin3", "越来越", "§16.2"),
    _r("迒过", "ADV_DEG", {"DEGREE": "MORE"}, "hong4 go4", "更加/还要", "§16.2"),
    _r("杭过", "ADV_DEG", {"DEGREE": "MORE"}, "hong4 go4", "更加/还要", "§16.2"),
    _r("入啱", "ADV_TIME", {"TIME": "JUST", "EMPH": True, "HEAD": "啱", "INTERNAL": ("入", "啱"), "FIXED": True}, "ngip2 ngam1", "刚刚，入为强调音节", "§5 #403"),
    _r("啱", "ADV_TIME", {"TIME": "JUST"}, "ngam1", "刚刚", "§16.2"),
    _r("啱啱", "ADV_TIME", {"TIME": "JUST"}, "ngam1 ngam1", "刚刚", "§8"),
    _r("敢啱", "ADV", {"MODALITY": "COINCIDE"}, "gam3 ngam1", "恰好", "§16.2,§17.1"),
    _r("净係", "ADV_FOCUS", {"SCOPE": "ONLY"}, "ciang4 he4", "只是/光是", "§16.2"),
    _r("好得", "ADV_EVAL", {"EVAL": "FORTUNATELY"}, "hau3 det1", "幸亏", "§16.2"),
    _r("好得个系", "ADV_EVAL", {"EVAL": "FORTUNATELY"}, "hau3 det1 ge3 he4", "幸亏", "§16.2"),
]

# Non-Gaofeng cross-dialect / Cantonese intrusion tokens (§1, §2, AGENTS.md)
NON_GAOFENG_INTRUSIONS: frozenset[str] = frozenset({
    "乜野", "乜嘢", "乜个", "么个", "脉个", "佢", "仰般", "睇",
    "吾兜", "尔兜", "渠兜", "里个", "里只", "囥",
})

# ── CG-3 Disambiguation Rules for Chapters 7, 8, 16 ──
# §11 final-question mood is a clause property of CAN_FINAL_Q.
# These markers only have a single NEG reading, so no CG pruning applies.
CH07_16_CG_RULES: list[CGRule] = []

LEXICON = NEGATION_MODAL_LEXICON
CG_RULES = CH07_16_CG_RULES
