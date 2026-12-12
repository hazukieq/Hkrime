#!/usr/bin/env python3
"""
Chapters 1, 2, 13.1, 18.3 — Pronouns (Strict Case Split), Demonstratives & Interrogatives.
Source: 高峰镇客家方言系统语法体系.md §1, §2, §13.1, §18.3.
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


# ── §1 & §18.3 Personal / Reflexive / Indefinite Pronouns ──
PRONOUN_LEXICON: list[MorphemeReading] = [
    # 1st person: 吾 (ngai) NOM_ACC / GEN; 我 (nga) GEN-only in `我个/我家/我屋家`
    _r("吾", "PRON", {"PERSON": 1, "NUM": "SG", "CASE": "NOM_ACC", "SEMTYPE": "HUMAN"}, "ngai", "我", "§1"),
    _r("吾", "PRON", {"PERSON": 1, "NUM": "SG", "CASE": "GEN", "SEMTYPE": "HUMAN"}, "nga", "我的", "§1"),
    _r("我", "PRON", {"PERSON": 1, "NUM": "SG", "CASE": "GEN", "SEMTYPE": "HUMAN", "MANDARIN_IF_NOM": True}, "nga", "我的(领属格 nga)", "§1"),
    _r("吾人", "PRON", {"PERSON": 1, "NUM": "PL", "CASE": "ANY", "SEMTYPE": "HUMAN", "PL_SUFFIX": "n0"}, "ngai r", "我们", "§1,§18.3"),
    # 2nd person: STRICT case split `尔 (nzi)` NOM_ACC vs `汝 (nzia)` GEN
    _r("尔", "PRON", {"PERSON": 2, "NUM": "SG", "CASE": "NOM_ACC", "SEMTYPE": "HUMAN"}, "nzi", "你", "§1"),
    _r("汝", "PRON", {"PERSON": 2, "NUM": "SG", "CASE": "GEN", "SEMTYPE": "HUMAN"}, "nzia", "你的", "§1"),
    _r("汝人", "PRON", {"PERSON": 2, "NUM": "PL", "CASE": "ANY", "SEMTYPE": "HUMAN", "PL_SUFFIX": "n0"}, "nzia r", "你们", "§1,§18.3"),
    # 3rd person: STRICT case split `其 (gi)` NOM_ACC vs `渠 (gia)` GEN
    _r("其", "PRON", {"PERSON": 3, "NUM": "SG", "CASE": "NOM_ACC", "SEMTYPE": "HUMAN"}, "gi", "他/她/它", "§1"),
    _r("渠", "PRON", {"PERSON": 3, "NUM": "SG", "CASE": "GEN", "SEMTYPE": "HUMAN"}, "gia", "他的/她的", "§1"),
    _r("渠", "REDUP_SFX", {"REDUP": "ABB"}, "gia", "叠音后缀(如瘦渠渠)", "§9"),
    _r("渠人", "PRON", {"PERSON": 3, "NUM": "PL", "CASE": "ANY", "SEMTYPE": "HUMAN", "APPOS_PL": True}, "gia r", "他们/…等人", "§1,§13.1,§18.3"),
    _r("渠儿", "PRON", {"PERSON": 3, "NUM": "PL", "CASE": "ANY", "SEMTYPE": "HUMAN"}, "gia r", "他们", "§1"),
    # Reflexive / Indefinite / Collective
    _r("自家", "PRON", {"TYPE": "REFL", "CASE": "ANY", "SEMTYPE": "HUMAN"}, "zu ga", "自己", "§1"),
    _r("人家", "PRON", {"TYPE": "OTHER", "CASE": "ANY", "SEMTYPE": "HUMAN"}, "ngh ga", "别人", "§1"),
    _r("大家", "PRON", {"TYPE": "COLL", "CASE": "ANY", "SEMTYPE": "HUMAN"}, "tai ga", "大家", "§1"),
    _r("齐家", "PRON", {"TYPE": "COLL", "CASE": "ANY", "SEMTYPE": "HUMAN"}, "ce ga", "大家", "§1"),
]

# ── §2 & §13.1 Demonstratives & Interrogatives (incl. 4 non-interrogative bleached uses) ──
DEM_INTERROG_LEXICON: list[MorphemeReading] = [
    # Proximal
    _r("亟", "DEM", {"DEIXIS": "PROX"}, "git1", "这", "§2"),
    _r("亟只", "DEM_CLF", {"DEIXIS": "PROX", "NUM": "SG"}, "git1 zak1", "这个", "§2,§13.1"),
    _r("亟啲", "DEM_CLF", {"DEIXIS": "PROX", "NUM": "PL"}, "git1 dit2", "这些", "§2,§13.1"),
    _r("一啲", "DEM_CLF", {"DEIXIS": "PROX", "NUM": "PL"}, "jit1 dit2", "这些/一些", "§2,§13.1"),
    _r("亟种", "DEM_CLF", {"DEIXIS": "PROX", "KIND": True}, "git1 zung3", "这种", "§13.1"),
    _r("亟埕", "PRON_LOC", {"DEIXIS": "PROX", "SEMTYPE": "PLACE"}, "git1 tang2", "这里", "§2,§13.1"),
    _r("边只", "DEM_CLF", {"DEIXIS": "PROX", "NUM": "SG"}, "ben1 zak1", "这个(边=近指这，由埕边/边埕缩略)", "§2,§13.1"),
    _r("边埕", "PRON_LOC", {"DEIXIS": "PROX", "SEMTYPE": "PLACE"}, "ben1 tang2", "这里/这边", "§2,§13.1"),
    _r("埕边", "PRON_LOC", {"DEIXIS": "PROX", "SEMTYPE": "PLACE"}, "tang2 ben1", "这里/这边", "§2,§13.1"),
    # Distal
    _r("介", "DEM", {"DEIXIS": "DIST"}, "gai4", "那", "§2"),
    _r("亚", "DEM", {"DEIXIS": "DIST"}, "qa1", "那", "§2"),
    _r("介只", "DEM_CLF", {"DEIXIS": "DIST", "NUM": "SG"}, "gai4 zak1", "那个", "§2,§13.1"),
    _r("亚只", "DEM_CLF", {"DEIXIS": "DIST", "NUM": "SG"}, "qa1 zak1", "那个", "§2,§13.1"),
    _r("介啲", "DEM_CLF", {"DEIXIS": "DIST", "NUM": "PL"}, "gai4 dit2", "那些", "§2,§13.1"),
    _r("亚啲", "DEM_CLF", {"DEIXIS": "DIST", "NUM": "PL"}, "qa1 dit2", "那些", "§2,§13.1"),
    _r("介种", "DEM_CLF", {"DEIXIS": "DIST", "KIND": True}, "gai4 zung3", "那种", "§13.1"),
    _r("亚种", "DEM_CLF", {"DEIXIS": "DIST", "KIND": True}, "qa1 zung3", "那种", "§13.1"),
    _r("介埕", "PRON_LOC", {"DEIXIS": "DIST", "SEMTYPE": "PLACE"}, "gai4 tang2", "那里", "§2,§13.1"),
    _r("亚埕", "PRON_LOC", {"DEIXIS": "DIST", "SEMTYPE": "PLACE"}, "qa1 tang2", "那里", "§2,§13.1"),
    _r("别二", "DEM", {"DEIXIS": "OTHER"}, "pet2 nzi4", "别的/另外的", "§13.1"),
    _r("别二埕", "PRON_LOC", {"DEIXIS": "OTHER", "SEMTYPE": "PLACE"}, "pet2 nzi4 tang2", "别处", "§13.1"),
    _r("多埕", "PRON_LOC", {"DEIXIS": "MULTI", "SEMTYPE": "PLACE"}, "do1 tang2", "多处", "§13.1"),
    # Manner demonstratives (§13.1)
    _r("咁样子", "PRON_MANNER", {"DEIXIS": "PROX"}, "gam3 jong4 zu3", "这样子", "§13.1"),
    _r("敢样子", "PRON_MANNER", {"DEIXIS": "PROX"}, "gam3 jong4 zu3", "这样子", "§13.1"),
    _r("唵样子", "PRON_MANNER", {"DEIXIS": "PROX"}, "gam3 jong4 zu3", "这样子", "§13.1"),
    _r("亚样子", "PRON_MANNER", {"DEIXIS": "DIST"}, "qa1 jong4 zu3", "那样子", "§13.1"),
    _r("亚样", "PRON_MANNER", {"DEIXIS": "DIST"}, "qa1 jong4", "那样", "§14.3"),
    # Interrogatives (§2, §13.1)
    _r("哪人", "PRON_WH", {"WH_KIND": "HUMAN", "SEMTYPE": "HUMAN"}, "na3 nzin2", "谁", "§2"),
    _r("哪只", "PRON_WH", {"WH_KIND": "ENTITY"}, "na3 zak1", "哪个", "§2"),
    _r("哪埕", "PRON_WH", {"WH_KIND": "PLACE", "SEMTYPE": "PLACE"}, "na3 tang2", "哪里", "§2"),
    _r("哪", "PRON_WH", {"WH_KIND": "ANY"}, "na3", "哪", "§2"),
    _r("木該", "PRON_WH", {"WH_KIND": "THING", "ENUM_CAPABLE": True}, "muk1 gai2", "什么(該本字为何 gai2)", "§2,§13.1"),
    _r("木该", "PRON_WH", {"WH_KIND": "THING", "ENUM_CAPABLE": True}, "muk1 gai2", "什么", "§2,§13.1"),
    _r("物介", "PRON_WH", {"WH_KIND": "THING", "ENUM_CAPABLE": True}, "vut2 gai2", "什么(木該异写)", "§2,§13.1"),
    _r("物何", "PRON_WH", {"WH_KIND": "THING", "ENUM_CAPABLE": True}, "vut2 gai2", "什么(木該本字异写)", "§2,§13.1"),
    _r("該", "PRON_WH", {"WH_KIND": "THING"}, "gai2", "什么(木該缩写，本字何 gai2，略带质问语气)", "§2,§13.1"),
    _r("哪样", "PRON_WH", {"WH_KIND": "MANNER"}, "nai4 jong4", "怎么", "§2"),
    _r("哪样子", "PRON_WH", {"WH_KIND": "MANNER"}, "nai4 jong4 zu3", "怎么样", "§2,§13.1"),
    _r("让边样", "PRON_WH", {"WH_KIND": "MANNER"}, "nziong4 ben1 jong4", "怎么样(仅此词写让)", "§2"),
    _r("样般", "PRON_WH", {"WH_KIND": "MANNER"}, "nziong4 ban1", "怎么样(与样边同义，ban/ben 一音之差)", "§2"),
    _r("样边", "PRON_WH", {"WH_KIND": "MANNER"}, "nziong4 ben1", "怎么样(与样般同义，ban/ben 一音之差)", "§2"),
    _r("样得", "PRON_WH", {"WH_KIND": "MANNER"}, "nziong4 det1", "怎么会/怎么能(样训读 nziong4)", "§2"),
    _r("做木该", "PRON_WH", {"WH_KIND": "REASON"}, "zo4 muk1 gai4", "为什么", "§2"),
    _r("做木該", "PRON_WH", {"WH_KIND": "REASON"}, "zo4 muk1 gai4", "为什么", "§2"),
    _r("做儿該", "PRON_WH", {"WH_KIND": "REASON"}, "zo4 r gai2", "为什么(做木該音变而来)", "§2"),
    _r("作該", "PRON_WH", {"WH_KIND": "REASON"}, "zok1 gai4", "为什么(做木該合音 zo r gai -> zok gai)", "§2"),
    _r("作该", "PRON_WH", {"WH_KIND": "REASON"}, "zok1 gai4", "为什么(做木該合音)", "§2"),
    _r("作物介", "PRON_WH", {"WH_KIND": "REASON"}, "zok1 vut2 gai4", "为什么", "§2"),
    _r("做物介", "PRON_WH", {"WH_KIND": "REASON"}, "zo4 vut2 gai4", "为什么", "§2"),
    _r("几多", "PRON_WH", {"WH_KIND": "AMOUNT"}, "gi3 do1", "多少", "§2"),
    _r("几", "ADV_WH", {"WH_KIND": "DEGREE"}, "gi3", "多(大/久/好)", "§2"),
    # Rhetorical attribution (§13.1)
    _r("哪喊", "CONJ_RHET", {"WH_KIND": "RHETORICAL"}, "na3 ham4", "谁让/谁叫", "§13.1"),
    _r("哪人喊", "CONJ_RHET", {"WH_KIND": "RHETORICAL"}, "na3 nzin2 ham4", "谁让/谁叫", "§13.1"),
    # Indefinite existential
    _r("有啲", "DEM_CLF", {"DEIXIS": "INDEF", "NUM": "PL"}, "jiu1 dit2", "有些", "§2,§13.1"),
    _r("有的", "DEM_CLF", {"DEIXIS": "INDEF", "NUM": "PL"}, "jiu1 dit2", "有些", "§13.1"),
]

# ── CG-3 Disambiguation Rules for Chapters 1 & 2 ──
CH01_02_CG_RULES: list[CGRule] = [
    # `瘦渠渠`: when `渠` is adjacent to another `渠` after an ADJ, select REDUP_SFX (not PRON GEN!)
    CGRule(
        rule_id="CG-CH01-QU-REDUP-1",
        chapter_ref="§9",
        action="SELECT",
        target=ReadingMatcher(surface="渠", pos="REDUP_SFX"),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(surface="渠")),),
        description="ABB 叠音前字 `渠`（如 瘦渠渠）选作 REDUP_SFX，不作领属代词",
    ),
    CGRule(
        rule_id="CG-CH01-QU-REDUP-2",
        chapter_ref="§9",
        action="SELECT",
        target=ReadingMatcher(surface="渠", pos="REDUP_SFX"),
        contexts=(ContextTest(offset=-1, matcher=ReadingMatcher(surface="渠")),),
        description="ABB 叠音后字 `渠`（如 瘦渠渠）选作 REDUP_SFX",
    ),
    CGRule(
        rule_id="CG-CH01-QU-DEFAULT-PRON",
        chapter_ref="§1",
        action="REMOVE",
        target=ReadingMatcher(surface="渠", pos="REDUP_SFX"),
        contexts=(
            ContextTest(offset=1, matcher=ReadingMatcher(surface="渠", negate=True)),
        ),
        description="非叠音环境下移除 `渠` 的 REDUP_SFX 读法，保留领属代词 PRON[CASE=GEN]",
    ),
    # `吾`: before `个` or nominal head (without intervening verb), select GEN; otherwise NOM_ACC
    CGRule(
        rule_id="CG-CH01-NGAI-GEN",
        chapter_ref="§1",
        action="SELECT",
        target=ReadingMatcher(surface="吾", pos="PRON", features=(("CASE", "GEN"),)),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(surface=frozenset({"个", "手", "家", "屋家", "叔儿", "阿爸", "阿妈", "老弟", "老妹"}))),),
        description="`吾` 后接领属标记 `个` 或亲属/身体名词时选属格 `nga`",
    ),
    CGRule(
        rule_id="CG-CH01-NGAI-NOM",
        chapter_ref="§1",
        action="SELECT",
        target=ReadingMatcher(surface="吾", pos="PRON", features=(("CASE", "NOM_ACC"),)),
        contexts=(ContextTest(offset=1, matcher=ReadingMatcher(pos=frozenset({"V", "V_COP", "V_MOD", "NEG", "ADV", "PREP"}))),),
        description="`吾` 后接谓词/否定/副词时选主格 `ngai`",
    ),
]

LEXICON = PRONOUN_LEXICON + DEM_INTERROG_LEXICON
CG_RULES = CH01_02_CG_RULES
