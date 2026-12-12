#!/usr/bin/env python3
"""
Chapters 3, 4, 5, 13.2, 14.2, 18.2 — Noun Morphology, Classifiers, Localizers, Temporal System,
and Diminutive `-儿` Morphophonological Assimilation.
Source: 高峰镇客家方言系统语法体系.md §3, §4, §5, §13.2, §14.2, §18.2.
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


# ── §18.2 Morphophonological Assimilation Rule for Diminutive `-儿` (`r`) ──
def assimilate_er_suffix(prev_pinyin: str) -> str:
    """
    §18.2 Progressive place assimilation of diminutive `-儿` (`ŋ̇⁰`):
      - prev ends in bilabial `-m / -p`  -> `ṃ⁰`
      - prev ends in alveolar `-n / -t`  -> `ṇ⁰`
      - prev ends in velar `-ng / -k` or open vowel -> `ŋ̇⁰`
    """
    base = prev_pinyin.strip().lower().rstrip("123456")
    if base.endswith(("m", "p")):
        return "ṃ⁰"
    if base.endswith(("n", "t")) and not base.endswith("ng"):
        return "ṇ⁰"
    return "ŋ̇⁰"


# ── §3 & §18.2 Productive Small-Unit Derivational Affixes ──
AFFIX_LEXICON: list[MorphemeReading] = [
    _r("佬", "SFX_HUMAN", {"DERIV": "OCCUPATION_OR_TRAIT", "SEMTYPE": "HUMAN"}, "lau3", "职业/特征人称后缀", "§3"),
    _r("儿", "SFX_DIM", {"DERIV": "DIMINUTIVE", "CROSS_POS": True}, "r", "小称/儿化后缀(ṃ⁰/ṇ⁰/ŋ̇⁰)", "§3,§18.2"),
    _r("公", "SFX_GENDER", {"GENDER": "MALE", "SEMTYPE": "ANIMAL"}, "gung1", "雄性动物后置词缀", "§3"),
    _r("嫲", "SFX_GENDER", {"GENDER": "FEMALE", "SEMTYPE": "ANIMAL"}, "ma2", "雌性动物后置词缀", "§3"),
    _r("牯", "SFX_GENDER", {"GENDER": "MALE_LARGE", "SEMTYPE": "ANIMAL"}, "gu3", "大型雄性动物后置词缀", "§3"),
]

# 1-char classifiers that also appear inside modern/compound words (`时间/房间/口语/软件/条件/本来/紧张`)
_DUAL_CLF_SPECS = [
    ("棵", {"DOMAIN": "PLANT"}, "po1", "棵/株", "§3"),
    ("榤", {"DOMAIN": "SEGMENT"}, "kak2", "段/根", "§3"),
    ("幅", {"DOMAIN": "FIELD"}, "pok1", "片(田/禾)", "§3"),
    ("帮", {"DOMAIN": "GROUP"}, "bong1", "群", "§3"),
    ("摆", {"DOMAIN": "EVENT"}, "bai3", "次/趟", "§3"),
    ("条", {"DOMAIN": "LONG"}, "tiau2", "条", "§3"),
    ("块", {"DOMAIN": "FLAT"}, "koi4", "块", "§3"),
    ("件", {"DOMAIN": "CLOTHING_EVENT"}, "gen4", "件", "§3"),
    ("双", {"DOMAIN": "PAIR"}, "sung1", "双", "§3"),
    ("间", {"DOMAIN": "BUILDING"}, "gan1", "间", "§3"),
    ("座", {"DOMAIN": "BUILDING"}, "co4", "座", "§3"),
    ("张", {"DOMAIN": "SHEET"}, "zong1", "张", "§3"),
    ("本", {"DOMAIN": "BOOK"}, "bun3", "本", "§3"),
    ("架", {"DOMAIN": "VEHICLE"}, "ga4", "架/辆", "§18.1"),
    ("枚", {"DOMAIN": "SMALL_LONG"}, "mui2", "枚/根", "§18.1"),
    ("口", {"DOMAIN": "BITE"}, "heu3", "口", "§10.1"),
    ("堆", {"DOMAIN": "PILE"}, "dui1", "堆", "§3"),
    ("担", {"DOMAIN": "LOAD"}, "dam4", "担", "§3"),
]
_DUAL_CLF_SURFS = frozenset(x[0] for x in _DUAL_CLF_SPECS)

# ── §3 & §13.2 Classifiers & Approximatives ──
CLASSIFIER_LEXICON: list[MorphemeReading] = [
    _r("只", "CLF", {"GENERAL": True}, "zak1", "万能量词(个/只)", "§3,§13.2"),
    *[
        reading
        for surf, feats, py, gloss, ch in _DUAL_CLF_SPECS
        for reading in (
            _r(surf, "CLF" if surf != "摆" else "CLF_V", feats, py, gloss, ch),
            _r(surf, "LEX_CHAR", {"BOUND_MORPH": True}, py, f"词内语素({surf})", ch),
        )
    ],
    _r("啲", "CLF", {"NUM": "PL", "APPROX": True}, "dit2", "些", "§2,§13.2"),
    _r("啲儿", "CLF", {"APPROX": "TINY"}, "dit2 r", "一点儿", "§13.2,§18.2"),
    _r("的", "CLF", {"APPROX": "TINY", "LIGHT_DIT": True}, "dit2", "一点/一些(轻声 dit)", "§13.2"),
    # §3 Closed-class numerals
    _r("一", "NUM", {}, "jit1", "一", "§3"),
    _r("二", "NUM", {}, "nzi4", "二", "§3"),
    _r("两", "NUM", {}, "liong3", "两", "§3"),
    _r("三", "NUM", {}, "sam1", "三", "§3"),
    _r("四", "NUM", {}, "si4", "四", "§3"),
    _r("五", "NUM", {}, "ngh3", "五", "§3"),
    _r("六", "NUM", {}, "luk2", "六", "§3"),
    _r("七", "NUM", {}, "cit1", "七", "§3"),
    _r("八", "NUM", {}, "bat1", "八", "§3"),
    _r("九", "NUM", {}, "giu3", "九", "§3"),
    _r("十", "NUM", {}, "sip2", "十", "§3"),
    _r("百", "NUM", {}, "bak1", "百", "§3"),
    _r("千", "NUM", {}, "cen1", "千", "§3"),
    _r("万", "NUM", {}, "van4", "万", "§3"),
    _r("零", "NUM", {"APPROX": True}, "lang2", "零/余", "§13.2"),
    _r("只把两只", "NUM_APPROX", {"APPROX": True}, "zak1 ba3 liong3 zak1", "一两个", "§3"),
    _r("一侪人", "QUANT", {"UNIVERSAL": True, "SEMTYPE": "HUMAN"}, "jit1 ca2 nzin2", "每人", "§3"),
    _r("完只", "QUANT", {"WHOLE": True}, "von2 zak1", "整个", "§13.2"),
    _r("逐只", "QUANT", {"EACH": True}, "cuk2 zak1", "每只/独自", "§13.2"),
    _r("只只", "QUANT", {"UNIVERSAL": True}, "zak1 zak1", "每个", "§13.2"),
    _r("一世人", "N_TIME", {"SEMTYPE": "TIME"}, "jit1 se4 nzin2", "一辈子", "§13.2"),
    _r("差粒儿", "ADV", {"APPROX": True}, "ca1 nap1 r", "差一点儿", "§13.2"),
    _r("一粒儿", "ADV", {"APPROX": True}, "jit1 nap1 r", "一点儿", "§13.2"),
]

# ── §4 & §14.2 Localizers & Locativizer `埕` ──
LOCALIZER_LEXICON: list[MorphemeReading] = [
    _r("上高", "LOC", {"SEMTYPE": "PLACE"}, "song4 gau1", "上面", "§4"),
    _r("下背", "LOC", {"SEMTYPE": "PLACE"}, "ha1 boi4", "下面", "§4"),
    _r("念前", "LOC", {"SEMTYPE": "PLACE"}, "nziam4 cen2", "前面", "§4"),
    _r("傍尾", "LOC", {"SEMTYPE": "PLACE"}, "bon3 mui1", "后面/以后", "§4,§14.2"),
    _r("傍尾", "LOC", {"SEMTYPE": "PLACE"}, "bon3 mui1", "后来/最后", "§14.2"),
    _r("背尾", "LOC", {"SEMTYPE": "PLACE"}, "boi4 mui1", "后面/以后", "§4,§14.2"),
    _r("之背", "LOC", {"SEMTYPE": "PLACE"}, "di1 boi4", "里面", "§4"),
    _r("底背", "LOC", {"SEMTYPE": "PLACE"}, "dai3 boi4", "里面/下面", "§4"),
    _r("里背", "LOC", {"SEMTYPE": "PLACE"}, "li3 boi4", "里面", "§4"),
    _r("屋肚", "LOC", {"SEMTYPE": "PLACE"}, "quk1 du3", "屋里", "§4"),
    _r("落背", "LOC", {"SEMTYPE": "PLACE"}, "lok2 boi4", "外面", "§4"),
    _r("唇边", "LOC", {"SEMTYPE": "PLACE"}, "sun2 ben1", "旁边", "§4"),
    _r("眠床底", "LOC", {"SEMTYPE": "PLACE"}, "min1 cong2 dai3", "床底下", "§4"),
    _r("间阆", "LOC", {"SEMTYPE": "PLACE"}, "gan1 nong5", "房间/卧室", "§4"),
    _r("埕", "LOC_MK", {"SEMTYPE": "PLACE", "BLEACHED_TIME_DET": True}, "tang2", "处所化标记/近指时间", "§2,§13.1,§14.2"),
    _r("埕边", "LOC_MK", {"SEMTYPE": "PLACE"}, "tang2 ben1", "处所旁", "§14.2"),
    _r("每", "DEM", {"UNIVERSAL": True}, "mui1", "每(全称限定)", "§5"),
]

# ── §5 & §14.2 Complete Temporal System ──
TEMPORAL_LEXICON: list[MorphemeReading] = [
    _r("今日", "N_TIME", {"TENSE": "PRES", "SEMTYPE": "TIME"}, "gim1 nzit1", "今天", "§5"),
    _r("今那", "N_TIME", {"TENSE": "PRES", "SEMTYPE": "TIME"}, "gim1 na1", "现在", "§5,§14.2"),
    _r("今那下儿", "N_TIME", {"TENSE": "PRES", "SEMTYPE": "TIME"}, "gim1 na1 han4 r", "现在这会儿", "§14.2"),
    _r("今下", "N_TIME", {"TENSE": "PRES", "SEMTYPE": "TIME"}, "gim1 ha4", "现在", "§14.2"),
    _r("今朝", "N_TIME", {"TENSE": "PRES", "SEMTYPE": "TIME"}, "gim1 zau1", "今天早上", "§14.2"),
    _r("今摆", "N_TIME", {"TENSE": "PRES_FUT", "SEMTYPE": "TIME"}, "gim1 bai3", "这次/如今/将来", "§5,§14.2"),
    _r("今尾", "N_TIME", {"TENSE": "PRES_FUT", "SEMTYPE": "TIME"}, "gim1 mui1", "后面/接下来", "§14.2"),
    _r("参日", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "cam1 nzit1", "昨天", "§5,§14.2"),
    _r("参夜", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "cam1 ja4", "昨晚", "§14.2"),
    _r("参日夜", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "cam1 nzit1 ja4", "昨天晚上", "§14.2"),
    _r("前分日", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "cen2 bun1 nzit1", "前几天", "§14.2"),
    _r("晨朝日", "N_TIME", {"TENSE": "FUT", "SEMTYPE": "TIME"}, "sin2 zau1 nzit1", "明天", "§5,§14.2"),
    _r("明朝日", "N_TIME", {"TENSE": "FUT", "SEMTYPE": "TIME"}, "min2 zau1 nzit1", "明天", "§14.2"),
    _r("旧时", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "kiu4 si2", "以前", "§5,§14.2"),
    _r("先时", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "sen1 si2", "从前", "§5"),
    _r("往时", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "vong3 si2", "以前", "§5,§14.2"),
    _r("头先", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "teu2 sen1", "刚才", "§14.2"),
    _r("前先", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "cen2 sen1", "先前", "§14.2"),
    _r("埕先", "N_TIME", {"TENSE": "PAST", "SEMTYPE": "TIME"}, "tang2 sen1", "之前", "§14.2"),
    _r("平常时", "N_TIME", {"TENSE": "HAB", "SEMTYPE": "TIME"}, "pin2 song2 si2", "平时", "§14.2"),
    _r("有成时", "ADV_FREQ", {"SEMTYPE": "TIME"}, "jiu1 sin2 si2", "有时", "§14.2"),
    _r("扯常", "ADV_FREQ", {"SEMTYPE": "TIME"}, "ca3 song2", "常常", "§14.2"),
    _r("扯长", "ADV_FREQ", {"SEMTYPE": "TIME"}, "ca3 cong2", "常常", "§14.2"),
    _r("清早朝", "N_TIME", {"SEMTYPE": "TIME"}, "cin1 zau3 zau1", "大清早", "§14.2"),
    _r("下昼", "N_TIME", {"SEMTYPE": "TIME"}, "ha1 ziu4", "下午", "§14.2"),
    _r("上昼", "N_TIME", {"SEMTYPE": "TIME"}, "song4 ziu4", "上午", "§14.2"),
    _r("夜分头", "N_TIME", {"SEMTYPE": "TIME"}, "ja4 bun1 teu2", "晚上", "§14.2"),
    _r("细时", "N_TIME", {"SEMTYPE": "TIME"}, "se4 si2", "小时候", "§14.2"),
    _r("时境", "N_TIME", {"SEMTYPE": "TIME"}, "si2 gin3", "时候", "§14.2"),
    _r("时图", "N_TIME", {"SEMTYPE": "TIME"}, "si2 tu2", "时候", "§14.2"),
    _r("田地", "N_STAGE", {"SEMTYPE": "ABSTRACT"}, "ten2 ti4", "境地/阶段", "§14.2"),
    _r("紧后", "ADV_TIME", {"SEMTYPE": "TIME"}, "gin3 heu4", "随后", "§14.2"),
    _r("跟首", "ADV_TIME", {"SEMTYPE": "TIME"}, "gin1 siu3", "立刻/紧接着", "§14.2"),
    _r("捩头", "ADV_TIME", {"SEMTYPE": "TIME"}, "let2 teu2", "转头/马上", "§14.2"),
    _r("打天光到夜", "N_TIME", {"SEMTYPE": "TIME"}, "da3 ten1 gong1 dau4 ja4", "从早到晚", "§5"),
]

LEXICON = AFFIX_LEXICON + CLASSIFIER_LEXICON + LOCALIZER_LEXICON + TEMPORAL_LEXICON
CG_RULES: list[CGRule] = [
    # General §3 classifier disambiguation: 1-char classifiers (`间/口/本/件/张/条/...`) are ONLY `CLF`
    # when preceded by NUM / DEM / PRON / ADV_WH (`几`) or inside `CL+CL` reduplication;
    # otherwise release as `BOUND_MORPH` so Pass 3 merges `时间/口语/软件/条件/本来/房间/紧张` cleanly!
    CGRule(
        rule_id="CG-CH03-CLF-LICENSED",
        chapter_ref="§3",
        action="SELECT",
        target=ReadingMatcher(surface=_DUAL_CLF_SURFS, pos=frozenset({"CLF", "CLF_V"})),
        contexts=(
            ContextTest(
                offset=-1,
                matcher=ReadingMatcher(pos=frozenset({"NUM", "DEM", "ADV_WH", "PRON"})),
            ),
        ),
        description="数词/指示词/领属代词后的量词（如 一间屋、两棵树、渠担、一帮鸟儿）选作 CLF",
    ),
    # Identical `CL+CL` reduplication (`条条索都咁长`, `件件`, `间间`) — NEVER fuse two different classifiers like `条件`!
    *[
        CGRule(
            rule_id=f"CG-CH03-CLF-REDUP-{surf}",
            chapter_ref="§3",
            action="SELECT",
            target=ReadingMatcher(surface=surf, pos=frozenset({"CLF", "CLF_V"})),
            contexts=(ContextTest(offset=1, matcher=ReadingMatcher(surface=surf)),),
            description=f"量词重叠 `{surf}{surf}` 保留 CLF",
        )
        for surf in ("条", "件", "间", "块", "棵", "本", "张", "双")
    ],
    CGRule(
        rule_id="CG-CH03-CLF-RELEASE-MORPH",
        chapter_ref="§3",
        action="SELECT",
        target=ReadingMatcher(surface=_DUAL_CLF_SURFS, pos="LEX_CHAR", features=(("BOUND_MORPH", True),)),
        contexts=(
            ContextTest(
                offset=-1,
                matcher=ReadingMatcher(pos=frozenset({"NUM", "DEM", "ADV_WH", "PRON"}), negate=True),
            ),
        ),
        description="非数词/指示词/代词后的单字量词（如 时间、口语、软件、本来）释放为词内语素，交由 Pass 3 合并",
    ),
]
