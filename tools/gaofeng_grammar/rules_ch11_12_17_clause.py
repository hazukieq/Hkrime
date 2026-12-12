#!/usr/bin/env python3
"""
Chapters 11, 12, 17 — Interrogative Sentence Types, Complex Clause Correlatives,
Right-Dislocated Subject, Topic Pause Markers, and Ordered Compound SFP Matrix.
Source: 高峰镇客家方言系统语法体系.md §11, §12, §17.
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


CLAUSE_DISCOURSE_LEXICON: list[MorphemeReading] = [
    # §11 Alternative & Yes-No Question Connectors
    _r("也係", "CONJ_ALT", {"Q_TYPE": "ALTERNATIVE"}, "ja1 he4", "还是(选择问)", "§11"),
    _r("还係", "CONJ_ALT", {"Q_TYPE": "ALTERNATIVE"}, "han2 he4", "还是(选择问)", "§11"),
    _r("也冇", "CONJ_ALT_NEG", {"Q_TYPE": "A_NOT_A"}, "ja1 mau2", "还是不(VO也冇V)", "§11"),
    _r("可无可以", "V_MOD_Q", {"Q_TYPE": "A_NOT_A"}, "ho3 mo2 ho3 ji3", "可不可以", "§16.1"),
    _r("係冇係", "V_COP_Q", {"Q_TYPE": "A_NOT_A"}, "he4 mau2 he4", "是不是", "§16.1"),
    _r("係靡係", "V_COP_Q", {"Q_TYPE": "A_NOT_A"}, "he4 me2 he4", "是不是", "§16.1"),

    # §12 & §17.1 Complex Clause Correlatives (11 semantic relations)
    _r("假使", "CONJ_COND", {"REL": "CONDITIONAL"}, "ga3 su3", "如果/假使", "§12,§17.1"),
    _r("若係", "CONJ_COND", {"REL": "CONDITIONAL"}, "nzok2 he4", "若是", "§17.1"),
    _r("弥", "CONJ_COND", {"REL": "CONDITIONAL"}, "me1", "假设", "§12"),
    _r("弥係", "CONJ_COND", {"REL": "CONDITIONAL"}, "me1 he4", "假设", "§12"),
    _r("弥系", "CONJ_COND", {"REL": "CONDITIONAL"}, "me1 he4", "假设", "§12"),
    _r("靡係", "CONJ_ALT", {"REL": "ALTERNATIVE"}, "me2 he4", "选择或引出另一可能", "§12"),
    _r("靡係著", "CONJ_ALT", {"REL": "ALTERNATIVE"}, "me2 he4 zu4", "选择", "§12"),
    _r("靡", "Q_TAIL", {"CAN_FINAL_Q": True}, "me1", "是非问尾", "§11"),
    _r("㖷", "CONFIRM", {"SCOPE": "COPULA_OR_NEG_POTENTIAL"}, "si2", "判断或否定可能式前的虚词，约定借字", "§12"),
    _r("卡", "DISCOURSE", {"SCOPE": "DISCOURSE", "ANAPHORIC": True}, "ka4", "回指前文，亦可承接、转折或调节语气", "§12"),
    _r("阿", "ADV_ADD", {"READING": "a1"}, "a1", "也，追加", "§12"),
    _r("也", "ADV_ADD", {"READING": "a1"}, "a1", "追加，附录记 qa1", "§12"),
    _r("也", "ADV_ADD", {"READING": "ja1"}, "ja1", "追加", "§12"),
    _r("无个话", "CONJ_ALT", {"REL": "OTHERWISE"}, "mo2 ge3 va4", "否则", "§17.1"),
    _r("无然个话", "CONJ_ALT", {"REL": "OTHERWISE"}, "mo2 nzen2 ge3 va4", "不然的话", "§17.1"),
    _r("故所", "CONJ_CAUSE", {"REL": "RESULT"}, "gu4 so3", "所以", "§12,§17.1"),
    _r("毋过", "CONJ_ADVERS", {"REL": "ADVERSATIVE"}, "m2 go4", "不过", "§12,§17.1"),
    _r("可係", "CONJ_ADVERS", {"REL": "ADVERSATIVE"}, "ho3 he4", "可是", "§17.1"),
    _r("但係", "CONJ_ADVERS", {"REL": "ADVERSATIVE"}, "tan4 he4", "但是", "§17.1"),
    _r("著不过", "CONJ_ADVERS", {"REL": "ADVERSATIVE"}, "zu4 but1 go4", "只不过", "§17.1"),
    _r("倒係", "CONJ_ADVERS", {"REL": "ADVERSATIVE"}, "dau3 he4", "倒是", "§17.1"),
    _r("无论", "CONJ_CONC", {"REL": "UNCONDITIONAL"}, "mo2 lun4", "无论", "§17.1"),
    _r("毋管", "CONJ_CONC", {"REL": "UNCONDITIONAL"}, "m2 gon3", "不管", "§17.1"),
    _r("尽使", "CONJ_CONC", {"REL": "CONCESSIVE"}, "cin4 su3", "尽管/即使", "§17.1"),
    _r("著得", "V_MOD_COND", {"REL": "SUFFICIENT"}, "zu4 det1", "就行/都可以", "§17.1"),
    _r("正得", "V_MOD_COND", {"REL": "NECESSARY"}, "zang4 det1", "才行", "§17.1"),
    _r("无单止", "CONJ_PROG", {"REL": "ADDITIVE"}, "mo2 dan1 zi3", "不但", "§17.1"),
    _r("毋单止", "CONJ_PROG", {"REL": "ADDITIVE"}, "m2 dan1 zi3", "不但", "§17.1"),
    _r("除开", "PREP_EXCL", {"REL": "EXCLUSION"}, "cu2 hoi1", "除了", "§17.1"),
    _r("连", "PREP_FOCUS", {"REL": "SCALAR_FOCUS"}, "len2", "连(...著/佟/都)", "§17.1"),
    _r("等", "CONJ_TIME", {"REL": "TEMPORAL_WAIT"}, "den3", "等到(...矣正)", "§17.1"),

    # §12 & §17.3 Ordered Sentence-Final Particles (SFP Slot 1: Aspect/Focus/Limit; Slot 2: Modal)
    _r("才", "SFP", {"SLOT": 1, "SFP_KIND": "UNREALIZED_EMPH"}, "coi2", "呢(未然/强调)", "§6,§12,§17.3"),
    _r("吆", "SFP", {"SLOT": 1, "SFP_KIND": "LIMIT_CONCESS"}, "jau1", "而已/罢了/虽然", "§12,§17.3"),
    _r("罢矣", "SFP", {"SLOT": 1, "SFP_KIND": "LIMIT"}, "ba4 qe", "罢了", "§17.3"),
    _r("啰", "SFP", {"SLOT": 2, "SFP_KIND": "ADVISE_EXCL"}, "lo", "啰(劝告/感叹)", "§12,§17.3"),
    _r("喔", "SFP", {"SLOT": 2, "SFP_KIND": "REMIND"}, "vo", "喔(提醒)", "§12"),
    _r("哦", "SFP", {"SLOT": 2, "SFP_KIND": "CONFIRM_TOPIC"}, "o", "哦(确认/话题停顿)", "§11,§12,§17.2"),
    _r("噢", "SFP", {"SLOT": 2, "SFP_KIND": "TOPIC_PAUSE"}, "o", "噢(话题停顿)", "§17.2"),
    _r("呢", "SFP", {"SLOT": 2, "SFP_KIND": "FOLLOWUP_Q"}, "ni", "呢(追问/话题)", "§12,§17.2,§17.3"),
    _r("哇", "SFP", {"SLOT": 2, "SFP_KIND": "EXCL"}, "va", "哇", "§12,§17.3"),
    _r("啦", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "la", "啦", "§12,§17.3"),
    _r("呐", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "na", "呐", "§12,§17.3"),
    _r("噜", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "lu", "噜", "§17.3"),
    _r("咯", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "lo", "咯", "§17.3"),
    _r("嘛", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "ma", "嘛", "§17.3"),
    _r("咧", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "le", "咧", "§17.3"),
    _r("也", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL_LIST"}, "ja", "也(语气/列举)", "§17.1,§17.3"),
    _r("呀", "SFP", {"SLOT": 2, "SFP_KIND": "TOPIC_EXCL"}, "ja", "呀", "§17.2"),
    _r("哟", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "jo", "哟", "§12"),
    _r("捏", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "ne", "捏", "§12"),
    _r("挪", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "no", "挪", "§12"),
    _r("哜", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "ze", "哜", "§12"),
    _r("哕", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "ve", "哕", "§12"),
    _r("其哦", "SFP", {"SLOT": 2, "SFP_KIND": "MODAL"}, "gio", "其哦", "§12"),

    # §17.2 Discourse Organizers & §13.2 4-char Idioms
    _r("讲实际话", "DISC", {"DISCOURSE": True}, "gong3 sit2 zi4 va4", "说实话", "§17.2"),
    _r("好识不识", "IDIOM", {"DISCOURSE": True}, "hau3 sit1 but1 sit1", "好歹/不管怎样", "§13.2,§17.2"),
    _r("嫌之嫌北", "IDIOM", {}, "hiam2 di1 hiam2 bet1", "挑三拣四", "§13.2"),
    _r("半烂灿", "IDIOM", {}, "ban4 lan4 can4", "半吊子", "§13.2"),
    _r("无得无讲", "DISC", {"DISCOURSE": True}, "mo2 det1 mo2 gong3", "不得不说", "§13.2,§17.2"),
]

# Ordered SFP Slot 1 & Slot 2 sets for §17.3 compound SFP chain recognition (`矣啦`, `欸矣`, `才哇吾`, ...)
SFP_SLOT1: frozenset[str] = frozenset({"矣", "欸矣", "个", "吆", "才", "罢矣", "先"})
SFP_SLOT2: frozenset[str] = frozenset({"啦", "哇", "呐", "呢", "噜", "咯", "嘛", "咧", "也", "啰", "喔", "哦", "呀", "哟", "捏", "挪"})
RIGHT_DISLOC_SUBJS: frozenset[str] = frozenset({"吾", "尔", "其", "吾人", "汝人", "渠人"})

LEXICON = CLAUSE_DISCOURSE_LEXICON
CG_RULES: list[CGRule] = []
