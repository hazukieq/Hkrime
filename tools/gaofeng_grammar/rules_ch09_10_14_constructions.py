#!/usr/bin/env python3
"""
Chapters 9, 10, 14, 15.2, 18.1 — Structural Particle `个` (4-in-1), Prepositions, Comparatives,
Similatives, Disposal (`穰/拿/将`), Passive (`着/分`), Ditransitive, Causative, Post-Verbal `先`,
and Voice Alternation (`绠 gang/kang`, `夹 giap/kiap`).
Source: 高峰镇客家方言系统语法体系.md §9, §10, §14, §15.2, §18.1.
"""
from __future__ import annotations

from .avm import FeatureSet, MorphemeReading
from .cg_engine import CGRule, ContextTest, ReadingMatcher
from .valency import (
    CONF_CONFIRMED,
    LexicalSense,
    RoleSlot,
    SLOT_OPTIONAL,
    SLOT_REQUIRED,
    SLOT_SHAREABLE,
    SLOT_TOPIC_RECOVERABLE,
)


def _r(surface: str, pos: str, feats: dict, py: str, gloss: str, ch: str) -> MorphemeReading:
    return MorphemeReading(
        surface=surface, lemma=surface, pos=pos,
        features=FeatureSet.from_dict(feats),
        pinyin=py, gloss=gloss, provenance="grammar_18ch", chapter_ref=ch, confidence=1.0,
    )


CONSTRUCTION_LEXICON: list[MorphemeReading] = [
    # §14.1 Structural Particle `个` (4-in-1: ATTR / ADV / NOM / SFP)
    _r("个", "PART_GE", {"FUNC": "ATTR", "SLOT": 1}, "ge", "定语标记(的)", "§14.1"),
    _r("个", "PART_GE", {"FUNC": "ADV"}, "ge", "状语标记(地)", "§14.1"),
    _r("个", "PART_GE", {"FUNC": "NOM"}, "ge", "名物化标记(的)", "§14.1"),
    _r("个", "SFP", {"FUNC": "SFP_EMPH", "SLOT": 1}, "ge", "句末判断/强调助词", "§12,§14.1,§17.3"),

    # §10.1 & §15.2 Multi-functional `着` (CRITICAL: 4 distinct readings disambiguated by CG-3!)
    _r("着", "P_PASS", {"VOICE": "PASSIVE"}, "cok2", "被动介词(着+施事+V)", "§10.1,§15.2"),
    _r("着", "V", {"WEAR_OR_AFFECT": True}, "cok2", "穿/戴/中/受(如着衫裤/着得暖)", "§6,§10.1"),
    _r("着", "V_MOD", {"MODALITY": "DEONTIC_MUST"}, "cok2", "必须/应当(如着等尔)", "§8,§12"),
    _r("着", "ASP_MANDARIN", {"FORBIDDEN": "ASP_ZHE"}, "", "普通话进行体着(应用紧/稳)", "§6"),

    # §10.1 & §15.2 Multi-functional `分` (Give / Dative / Passive-Causative)
    _r("分", "P_DAT", {"ROLE": "RECIPIENT"}, "bun1", "给予介词(V+物+分+人)", "§10.1"),
    _r("分", "P_CAUS_PASS", {"VOICE": "CAUS_OR_PASS"}, "bun1", "使役/被动(分+施事+V)", "§10.1,§15.2"),
    _r("分", "V", {"GIVE": True}, "bun1", "给", "§10.1"),

    # §10.2 & §15.2 Native Disposal Prepositions (vs forbidden Mandarin `把`)
    _r("穰", "P_DISP", {"DISPOSAL": "NATIVE_NZIONG"}, "nziong1", "原生处置介词(归置/落实)", "§10.2,§15.2"),
    _r("拿", "P_DISP", {"DISPOSAL": "SERIAL_NA"}, "na1", "连动处置(拿+O+V)", "§10.2,§15.2"),
    _r("将", "P_DISP", {"DISPOSAL": "FORMAL_ZIONG"}, "ziong1", "书面处置(将+O+V)", "§10.2,§15.2"),
    _r("拈", "P_DISP", {"DISPOSAL": "HOLD_NEN"}, "nen1", "拿/取处置", "§10.2"),
    _r("把", "P_MANDARIN", {"FORBIDDEN": "PREP_BA"}, "", "普通话处置介词把(应用穰/拿/将)", "§10.2"),
    _r("把", "CLF", {"DOMAIN": "HANDLE"}, "ba3", "量词把(一把刀/买把锄头)", "§10.2"),
    _r("被", "P_MANDARIN", {"FORBIDDEN": "PREP_BEI"}, "", "普通话被动介词被(应用着/分)", "§10.1"),
    _r("让", "V_MANDARIN", {"FORBIDDEN": "CAUS_RANG"}, "", "普通话使役/允许动词让(高峰客语应用分/喊/爱)", "§10.1,§15.2"),
    _r("让", "V", {"YIELD": True}, "nziong4", "谦让/礼让", "§10.1"),
    _r("比", "P_COMP", {"COMP_TYPE": "BI"}, "bi3", "差比介词(A+比+B+Adj / A+比+B+过+Adj，与过字式并存)", "§9.1"),

    # §10.3 & §14.2 Prepositions (Source / Comitative / Locative)
    _r("打", "PREP", {"ROLE": "SOURCE_FROM"}, "da3", "从(时间/处所/依据起点)", "§5,§14.2"),
    _r("打", "V", {"ACTION": True}, "da3", "打", "§14.2"),
    _r("同", "PREP", {"ROLE": "COMITATIVE_CONJ"}, "tung2", "和/跟/替", "§10.3,§14.2"),
    _r("捞", "PREP", {"ROLE": "COMITATIVE_CONJ"}, "lau1", "和/跟", "§9.2,§10.3,§14.2"),
    _r("跟", "PREP", {"ROLE": "COMITATIVE"}, "gin1", "跟", "§14.2"),
    _r("在", "PREP", {"ROLE": "LOCATIVE"}, "coi4", "在", "§4,§14.2"),

    # §9.2 & §14.3 Equative & Similative
    _r("共样", "ADJ", {"EQUATIVE": True}, "kiung4 jong4", "一样/同样", "§9.2"),
    _r("著像", "V_SIM", {"SIMILATIVE": True}, "zu4 siong4", "就像", "§14.3"),
    _r("捞过", "PREP_SIM", {"SIMILATIVE": True}, "lau1 go4", "好像/犹如", "§14.3"),

    # §15.2 Causative & Post-Verbal `先`
    _r("整得", "V_CAUS", {"CAUSATIVE": True}, "zin3 det1", "弄得", "§15.2"),
    _r("搞得", "V_CAUS", {"CAUSATIVE": True}, "gau3 det1", "弄得", "§15.2"),
    _r("喊", "V_CAUS", {"CAUSATIVE": True}, "ham4", "叫/使", "§15.2"),
    _r("喊做", "V", {"NAMING": True}, "ham4 zo4", "叫做", "§15.2"),
    _r("先", "ADV_POST", {"POST_VERBAL": True, "SLOT": 1}, "sen1", "后置副词先(VP+先)", "§7,§15.2,§17.3"),
    _r("先", "LEX_CHAR", {"BOUND_MORPH": True}, "sen1", "词内语素先(如首先/预先/原先)", "§14.2"),

    # §18.1 Phonology-Syntax Interface: Unaspirated (Active) vs Aspirated (Passive/Causative)
    _r("绠", "V", {"VOICE_ALT": "ACTIVE_UNASP"}, "gang4", "自己绊倒(不送气 gang)", "§18.1"),
    _r("绠", "V", {"VOICE_ALT": "PASSIVE_ASP"}, "kang4", "被阻碍/挡住(送气 kang)", "§18.1"),
    _r("夹", "V", {"VOICE_ALT": "ACTIVE_UNASP"}, "giap1", "主动用工具夹(不送气 giap)", "§18.1"),
    _r("夹", "V", {"VOICE_ALT": "PASSIVE_ASP"}, "kiap1", "被夹住/挟持/挂果(送气 kiap)", "§18.1"),
]

# ── CG-3 Disambiguation Rules for Chapters 9, 10, 14, 15.2, 18.1 ──
CH09_10_14_CG_RULES: list[CGRule] = [
    # 1. `着` 4-way disambiguation (ZERO animal whitelists!)
    CGRule(
        rule_id="CG-CH10-ZHE-PASSIVE",
        chapter_ref="§10.1,§15.2",
        action="SELECT",
        target=ReadingMatcher(surface="着", pos="P_PASS"),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos="V", negate=True)),
            ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"N", "PRON", "PRON_WH", "DEM_CLF", "OOV_CHAR", "OPEN"}))),
            ContextTest(offset=2, scan=True, max_dist=4, matcher=ReadingMatcher(pos=frozenset({"V", "ASP", "COMP_RES", "OPEN"})), barrier=ReadingMatcher(pos="SFP")),
        ),
        description="`着 + (施事 NP/PRON) + ... + V` 选为高峰原生被动介词 P_PASS（如 着其食矣、着野猫食开矣）",
    ),
    CGRule(
        rule_id="CG-CH10-ZHE-PASSIVE-BARE",
        chapter_ref="§15.2",
        action="SELECT",
        target=ReadingMatcher(surface="着", pos="P_PASS"),
        contexts=(
            ContextTest(offset=1, matcher=ReadingMatcher(pos="V")),
            ContextTest(offset=2, matcher=ReadingMatcher(pos=frozenset({"ASP", "SFP", "COMP_RES"}))),
        ),
        description="`着 + V + 开/矣`（无显性施事被动，如 衫裤佟着淋湿开矣、马上着惊醒矣）选为 P_PASS",
    ),
    CGRule(
        rule_id="CG-CH06-ZHE-WEAR",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="着", pos="V", features=(("WEAR_OR_AFFECT", True),)),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"PRON", "NEG", "V_NEG", "V_MOD", "ADV_SCOPE"}))),
        ),
        description="主语/否定/能愿后直接接 `着`（如 冇有着、着得暖、着衫裤）选为实义动词 V[穿/受]",
    ),
    CGRule(
        rule_id="CG-CH06-ZHE-COMP",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="着", pos="V", features=(("WEAR_OR_AFFECT", True),)),
        contexts=(
            ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"PART_POT", "ASP", "SFP"}))),
        ),
        description="`着` 后接补语/体貌 `得/紧/稳/开/矣` 时选为实义动词 V（普通话进行体着不可带补语/体貌）",
    ),
    CGRule(
        rule_id="CG-CH06-ZHE-COORD-V",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="着", pos="V", features=(("WEAR_OR_AFFECT", True),)),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos="V")),
            ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"ADV_SCOPE", "NEG", "V_NEG", "V_COP"}))),
        ),
        description="并列实义动词 `V+着`（如 食着都冇使愁＝吃穿都不愁）后接范围副词/否定/判断时选为实义动词 V[穿]，非普通话进行体着",
    ),
    CGRule(
        rule_id="CG-CH06-ZHE-MANDARIN",
        chapter_ref="§6",
        action="SELECT",
        target=ReadingMatcher(surface="着", pos="ASP_MANDARIN"),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos="V")),
        ),
        description="非被动/非穿戴环境下紧跟普通动词后的 `着`（如 笑着看吾）选为 ASP_MANDARIN 报错",
    ),
    # 2. `把`: after numeral, verb, or aspect `开` (`一把刀`, `买把锄头`, `买开把儿遮水伞`, `只把两只`) -> CLF; otherwise P_MANDARIN
    CGRule(
        rule_id="CG-CH10-BA-CLF",
        chapter_ref="§10.2",
        action="SELECT",
        target=ReadingMatcher(surface="把", pos="CLF"),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(surface=frozenset({"一", "两", "三", "几", "买", "拿", "拈", "有", "找", "借", "送", "带", "只", "开"}))),
        ),
        description="数词/动词/完成体开后 `把` 选为量词 CLF，不误报普通话处置介词",
    ),
    CGRule(
        rule_id="CG-CH10-BA-PREP",
        chapter_ref="§10.2",
        action="SELECT",
        target=ReadingMatcher(surface="把", pos="P_MANDARIN"),
        contexts=(
            ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"N", "PRON", "DEM", "DEM_CLF"}))),
        ),
        description="非量词环境 `把 + NP` 选为 P_MANDARIN 触发处置违规",
    ),
    # 2b. `让`: causative `让 + NP/PRON + ... + V/ADJ` -> V_MANDARIN (GF-FORB-CAUS_RANG); otherwise V[yield]
    CGRule(
        rule_id="CG-CH15-RANG-CAUS",
        chapter_ref="§10.1,§15.2",
        action="SELECT",
        target=ReadingMatcher(surface="让", pos="V_MANDARIN"),
        contexts=(
            ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"N", "N_STD", "PRON", "DEM", "DEM_CLF", "OOV_CHAR", "WORD_STD", "OPEN"}))),
            ContextTest(offset=2, scan=True, max_dist=4, matcher=ReadingMatcher(pos=frozenset({"V", "V_COP", "V_MOD", "ADJ", "ASP", "OPEN"})), barrier=ReadingMatcher(pos="SFP")),
        ),
        description="普通话使役结构 `让 + 宾语 + 谓词`（如 让全局做出变化/让吾去）选为 V_MANDARIN 报错（应用 分/喊/爱）",
    ),
    CGRule(
        rule_id="CG-CH15-RANG-YIELD",
        chapter_ref="§10.1",
        action="SELECT",
        target=ReadingMatcher(surface="让", pos="V"),
        contexts=(
            ContextTest(offset=1, matcher=ReadingMatcher(surface=frozenset({"路", "位", "步", "开", "一"}))),
        ),
        description="非使役 `让路/让位/让步` 选为实义动词 V",
    ),
    # 3. `个`: before N/LOC -> ATTR; before V/ADJ -> ADV; before SFP or at end -> SFP
    CGRule(
        rule_id="CG-CH14-GE-ATTR",
        chapter_ref="§14.1",
        action="SELECT",
        target=ReadingMatcher(surface="个", pos="PART_GE", features=(("FUNC", "ATTR"),)),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"N", "N_TIME", "N_STAGE", "LOC"}))),),
        description="`个 + N` 选为定语标记 ATTR",
    ),
    CGRule(
        rule_id="CG-CH14-GE-ADV",
        chapter_ref="§14.1",
        action="SELECT",
        target=ReadingMatcher(surface="个", pos="PART_GE", features=(("FUNC", "ADV"),)),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(pos="V")),),
        description="`个 + V` 选为状语标记 ADV",
    ),
    CGRule(
        rule_id="CG-CH14-GE-SFP",
        chapter_ref="§14.1,§17.3",
        action="SELECT",
        target=ReadingMatcher(surface="个", pos="SFP"),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(pos="SFP")),),
        description="`个 + 语气词`（如 个啦/个哇/个呢）选为句末判断助词 SFP",
    ),
    # 4. `打`: before time/loc/pron_wh (`打天光`, `打哪来`, `打小`) -> PREP[SOURCE_FROM]
    CGRule(
        rule_id="CG-CH14-DA-PREP",
        chapter_ref="§14.2",
        action="SELECT",
        target=ReadingMatcher(surface="打", pos="PREP"),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"N_TIME", "LOC", "PRON_LOC", "PRON_WH"}))),),
        description="`打 + 时间/处所` 选为起点介词 PREP[从]",
    ),
    # 5. §18.1 `夹/绠`: after `分 + Agent` -> PASSIVE_ASP (`kiap/kang`)
    CGRule(
        rule_id="CG-CH18-VOICE-ASP",
        chapter_ref="§18.1",
        action="SELECT",
        target=ReadingMatcher(surface=frozenset({"夹", "绠"}), features=(("VOICE_ALT", "PASSIVE_ASP"),)),
        contexts=(ContextTest(offset=-1, scan=True, max_dist=3, matcher=ReadingMatcher(surface=frozenset({"分", "着"}))),),
        description="`分/着 + 施事 + 夹/绠` 选为送气他致/被动读音（kiap / kang）",
    ),
    # 6. §15.2 `先`: only ADV_POST (`VP + 先`) when preceded by V/ASP/COMP/ADJ/N_OBJ;
    #    release as bound morpheme `LEX_CHAR` when forming a lexicalized compound (`首先/原先/预先/事先/优先/领先`)
    CGRule(
        rule_id="CG-CH15-SEN-POST",
        chapter_ref="§15.2,§17.3",
        action="SELECT",
        target=ReadingMatcher(surface="先", pos="ADV_POST"),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"V", "ASP", "COMP_RES", "COMP_DIR", "ADJ", "PRON_MANNER"}))),
        ),
        description="谓词/补语/方式指代后的 `先`（如 莫讲先、拾好先、咁样子先啰）选为后置副词 ADV_POST",
    ),
    CGRule(
        rule_id="CG-CH15-SEN-BOUND",
        chapter_ref="§14.2",
        action="SELECT",
        target=ReadingMatcher(surface="先", pos="LEX_CHAR"),
        contexts=(
            ContextTest(offset=-1, matcher=ReadingMatcher(pos=frozenset({"V", "ASP", "COMP_RES", "COMP_DIR", "ADJ", "PRON_MANNER"}), negate=True)),
        ),
        description="非谓词后的 `先`（如 首先、原先、预先）释放为词内语素，交由 Pass 3 合并成词",
    ),
]

LEXICON = CONSTRUCTION_LEXICON
CG_RULES = CH09_10_14_CG_RULES

# Additional lexical frames licensed by §15 and the appendix. Kept separate
# from the local diagnostic pass, which selects a single contextual POS.
RECURSIVE_FRAMES = {
    "树": (("N", "附录 #1、203"),),
    "一下": (("TOTAL", "附录 #114、320"),),
    "听": (("CONCESSIVE", "附录 #331"),),
    "信": (("V", "附录 #331"),),
    "过": (("POT_VERB", "附录 #442 · 通过 go4"),),
    "行": (("V", "母语者确认 · 催促式祈使"),),
    "选": (("PIVOT", "§15 #389"),),
    "出来": (("DIR", "附录 #372"),),
    "种": (("N_TAIL", "附录 #392–393"), ("V", "附录 #1、364")),
    "紧": (("DEG", "§9 #364"),),
    "还": (("DEG", "§9 #364"),),
    "管": (("CL", "§5 #334 · 笔类量词"),),
    "成": (("CL", "§5 #138 · 成数单位"),),
    "跟": (("V", "§10.3 #116 · 跟随"),),
    "等": (("V", "§8,§12 #450 · 等待"),),
    "学": (("V", "§17 #459 · 学习"),),
    "花": (("N", "§2 #89 · 花"),),
    "睥": (("V", "§2 #86 · 找"),),
    "搵": (("V", "§2 #86 · 找"),),
    "一": (("ONCE", "§17.1 #457,#458 · 一……著"),),
    "冇时停": (("VP", "§17 #457 · 没完没了"),),
    "想": (("MOD", "§8,§16.2 #312 · 想要"),),
    "添": (("POST", "§15.2 #335 · 后置追加添"),),
    "岁": (("CL", "§5 #289 · 年龄量词"),),
    "到": (("V", "§6,§10 · 到达"), ("PREP", "§14.2 · 到/至")),
    "拿": (("V", "§10.2 · 拿取"),),
    "下儿": (("CL", "§5,§6 · 动量下儿"),),
}

# Verified lexical senses and valency frames (P0.2).
# Multiple frames may coexist under the same surface form; chart disambiguation
# retains competing senses until role/scope conflict or beam ranking resolves them.
_TRANSFER_SLOTS = (
    RoleSlot("给付者", SLOT_TOPIC_RECOVERABLE),
    RoleSlot("物", SLOT_TOPIC_RECOVERABLE),
    RoleSlot("受领者", SLOT_REQUIRED),
)
_INFO_TRANSFER_SLOTS = (
    RoleSlot("信息来源", SLOT_TOPIC_RECOVERABLE),
    RoleSlot("信息受领者", SLOT_OPTIONAL),
    RoleSlot("信息内容", SLOT_OPTIONAL),
)
_MARRIAGE_SLOTS = (
    RoleSlot("施事", SLOT_TOPIC_RECOVERABLE),
    RoleSlot("婚配对象", SLOT_REQUIRED),
)
_CAUSATIVE_SLOTS = (
    RoleSlot("使役者", SLOT_TOPIC_RECOVERABLE),
    RoleSlot("被使者", SLOT_OPTIONAL),
    RoleSlot("下层事件", SLOT_REQUIRED),
)
_SHAREABLE_OBJ_SLOTS = (
    RoleSlot("施事", SLOT_TOPIC_RECOVERABLE),
    RoleSlot("对象", SLOT_SHAREABLE, share_from="物"),
)

VALENCY_SENSES: dict[str, tuple[LexicalSense, ...]] = {
    "分": (
        LexicalSense(
            surface="分",
            pos="V",
            sense_id="bun_give",
            frame_kind="transfer",
            category="GIVE",
            slots=_TRANSFER_SLOTS,
            pinyin="bun1",
            evidence="§10.1 #320,#391",
            confidence=CONF_CONFIRMED,
        ),
        LexicalSense(
            surface="分",
            pos="P_DAT",
            sense_id="bun_dative",
            frame_kind="dative_marker",
            category="DAT",
            slots=(RoleSlot("受领者", SLOT_REQUIRED),),
            pinyin="bun1",
            evidence="§10.1 #82,#239,#392-395,#426",
            confidence=CONF_CONFIRMED,
        ),
        LexicalSense(
            surface="分",
            pos="P_CAUS_PASS",
            sense_id="bun_causative",
            frame_kind="causative",
            category="BUN",
            slots=_CAUSATIVE_SLOTS,
            pinyin="bun1",
            evidence="§10.1,§15.2 #107,#390",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "讲": (
        LexicalSense(
            surface="讲",
            pos="V",
            sense_id="gong_info_transfer",
            frame_kind="info_transfer",
            category="V_SPEECH",
            slots=_INFO_TRANSFER_SLOTS,
            pinyin="gong3",
            evidence="§10.1 #82",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "话": (
        LexicalSense(
            surface="话",
            pos="V",
            sense_id="va_info_transfer",
            frame_kind="info_transfer",
            category="V_SPEECH",
            slots=_INFO_TRANSFER_SLOTS,
            pinyin="va4",
            evidence="§10.1",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "嫁": (
        LexicalSense(
            surface="嫁",
            pos="V",
            sense_id="ga_marry",
            frame_kind="marriage",
            category="V_MARRY",
            slots=_MARRIAGE_SLOTS,
            pinyin="ga4",
            evidence="§10.1 #239",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "卖": (
        LexicalSense(
            surface="卖",
            pos="V",
            sense_id="mai_sell",
            frame_kind="transfer",
            category="V",
            slots=_TRANSFER_SLOTS,
            pinyin="mai4",
            evidence="§10.1 #392,#393",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "借": (
        LexicalSense(
            surface="借",
            pos="V",
            sense_id="zia_transfer",
            frame_kind="transfer",
            category="V",
            slots=_TRANSFER_SLOTS,
            pinyin="zia4",
            evidence="§10.1 #394,#395,#426",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "送": (
        LexicalSense(
            surface="送",
            pos="V",
            sense_id="sung_give",
            frame_kind="transfer",
            category="V",
            slots=_TRANSFER_SLOTS,
            pinyin="sung4",
            evidence="§10.1",
            confidence=CONF_CONFIRMED,
        ),
    ),
    "食": (
        LexicalSense(
            surface="食",
            pos="V",
            sense_id="sit_eat",
            frame_kind="action",
            category="V",
            slots=_SHAREABLE_OBJ_SLOTS,
            pinyin="sit2",
            evidence="§15 #390",
            confidence=CONF_CONFIRMED,
            transitive_object=True,
        ),
    ),
    "使": (
        LexicalSense(
            surface="使",
            pos="V",
            sense_id="thw_use",
            frame_kind="action",
            category="V",
            slots=_SHAREABLE_OBJ_SLOTS,
            pinyin="thw3",
            evidence="§15 #426",
            confidence=CONF_CONFIRMED,
            transitive_object=True,
        ),
    ),
    "饮": (
        LexicalSense(
            surface="饮",
            pos="V",
            sense_id="jim_drink",
            frame_kind="action",
            category="V",
            slots=_SHAREABLE_OBJ_SLOTS,
            pinyin="jim3",
            evidence="§15",
            confidence=CONF_CONFIRMED,
            transitive_object=True,
        ),
    ),
    "穿": (
        LexicalSense(
            surface="穿",
            pos="V",
            sense_id="con_wear",
            frame_kind="action",
            category="V",
            slots=_SHAREABLE_OBJ_SLOTS,
            pinyin="con1",
            evidence="§15",
            confidence=CONF_CONFIRMED,
            transitive_object=True,
        ),
    ),
    "愿": (
        LexicalSense(
            surface="愿",
            pos="V_MOD",
            sense_id="nzien_volition",
            frame_kind="modal",
            category="MOD",
            slots=(
                RoleSlot("施事", SLOT_TOPIC_RECOVERABLE),
                RoleSlot("下层事件", SLOT_REQUIRED),
            ),
            pinyin="nzien4",
            evidence="§8,§16.2 #239",
            confidence=CONF_CONFIRMED,
        ),
    ),
}
