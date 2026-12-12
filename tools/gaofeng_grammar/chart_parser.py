#!/usr/bin/env python3
"""
Feature-Unification Construction & Chart Parser (`chart_parser.py`) + Unified Engine (`GaofengGrammarEngine`).

Recognizes local constructions over the disambiguated cohort stream.
VALID means no diagnosed violation under the available rules. It does not
certify a complete parse of every clause.
"""
from __future__ import annotations

import re
from pathlib import Path

from .avm import (
    AnalysisResult,
    ClauseAnalysis,
    Cohort,
    ConstituentNode,
    FeatureSet,
    MorphemeReading,
    RuleDiagnostic,
    Severity,
)
from .cg_engine import ConstraintGrammarEngine
from .morph_lattice import CJK_RE, DEFAULT_KB_PATH, MorphemeLatticeBuilder
from . import (
    rules_ch01_02_pronouns as ch01_02,
    rules_ch03_05_nominal as ch03_05,
    rules_ch06_15_aspect as ch06_15,
    rules_ch07_16_neg_mod as ch07_16,
    rules_ch09_10_14_constructions as ch09_10_14,
    rules_ch11_12_17_clause as ch11_12_17,
)

NOMINAL_POS = {"N", "N_STD", "N_TIME", "N_STAGE", "LOC", "PRON_LOC"}
POSSESSED_POS = {"N", "N_STD", "LOC"}  # NEVER treat untyped LEX_CHAR or OOV_CHAR as possessed nouns!
VERB_POS = {"V", "V_COP", "V_MOD", "V_NEG", "V_EXIST", "V_CAUS", "V_SIM", "V_MOD_NEG", "V_COP_NEG"}
PIVOTAL_VERBS = {"建议", "鼓励", "提醒", "提示", "帮", "教", "请", "叫", "劝", "逼", "派", "让", "分", "带", "喊", "爱", "允许", "要求", "通知"}


class GaofengChartParser:
    """
    Shallow construction parser. Selected output labels:
      - §1, §13.1: `POSS_NP` (with `个`, bare head, classifier `渠只乌猪`, prepositional modifier), `APPOS_PL` (`NP + 渠人`)
      - §3, §13.2: `DERIV_WORD` (`X+佬/儿/公/嫲/牯`), `CLF_REDUP` (`CL+CL+都`)
      - §4, §14.2: `LOC_NP` (`NP + 埕/亚埕/埕边/上高/下背/...`)
      - §6, §9.3, §15.1: `VP_ASPECT`, `POTENTIAL_COMP` (`V得C`, `V冇C`, `无V得C`)
      - §9.1, §14.3: `COMP_DIFF` (`A+Adj+过+B`)
      - §10, §15.2: `PASSIVE_ZHE` (`着+(Agent)+V`), `DISPOSAL` (`穰/拿/将+O+V`), `DITRANSITIVE` (`V+O+分+IO`), `CAUS_PASS`, `POST_SEN` (`VP+先`)
      - §11, §12, §17: `INTERROGATIVE`, `SFP_CHAIN` (`[Slot1]+[Slot2]+[RightDisloc]`)
    """

    def parse_clause(self, clause_idx: int, raw_text: str, start_offset: int, cohorts: list[Cohort]) -> ClauseAnalysis:
        ca = ClauseAnalysis(clause_idx=clause_idx, raw_text=raw_text, start_offset=start_offset, cohorts=cohorts)
        n = len(cohorts)
        if n == 0:
            return ca

        def pos_of(idx: int) -> str:
            p = cohorts[idx].primary
            return p.pos if p else "UNK"

        def span_of(a: int, b: int) -> tuple[int, int]:
            return (cohorts[a].start, cohorts[b - 1].end)

        def text_of(a: int, b: int) -> str:
            return "".join(c.surface for c in cohorts[a:b])

        # ── 1. Clause Mood Detection (§7, §11, §12, §13.1 bleached wh-uses) ──
        bleached_wh = any(cohorts[i].surface in ("无知", "冇知", "无论", "毋管", "无有", "冇有") for i in range(n))
        if any(pos_of(i) == "NEG_PROHIB" or cohorts[i].surface in ("莫", "切莫", "千万莫", "别") for i in range(n)):
            ca.mood = "IMPERATIVE_NEG"
        elif raw_text.endswith(("！", "!")):
            ca.mood = "EXCLAMATIVE"
        elif (
            raw_text.endswith(("？", "?"))
            or (not bleached_wh and any(pos_of(i) in ("PRON_WH", "ADV_WH", "V_MOD_Q", "V_COP_Q", "CONJ_ALT_NEG") for i in range(n)))
            or (n >= 2 and cohorts[-1].has_feature("CAN_FINAL_Q", True))
        ):
            ca.mood = "INTERROGATIVE"

        # ── 2. §17.3 Ordered Compound SFP Chain + Right-Dislocated Subject (`[Slot1]+[Slot2]+[吾]`) ──
        end_cursor = n
        rd_idx = None
        if end_cursor >= 2 and cohorts[end_cursor - 1].surface in ch11_12_17.RIGHT_DISLOC_SUBJS:
            if cohorts[end_cursor - 2].surface in (ch11_12_17.SFP_SLOT1 | ch11_12_17.SFP_SLOT2):
                rd_idx = end_cursor - 1
                end_cursor -= 1
        sfp_end = end_cursor
        sfp_start = end_cursor
        if sfp_start > 0 and cohorts[sfp_start - 1].surface in ch11_12_17.SFP_SLOT2:
            sfp_start -= 1
        if sfp_start > 0 and cohorts[sfp_start - 1].surface in ch11_12_17.SFP_SLOT1:
            sfp_start -= 1
        if sfp_start < sfp_end or rd_idx is not None:
            actual_end = (rd_idx + 1) if rd_idx is not None else sfp_end
            slots = []
            if rd_idx is not None:
                slots.append(("RIGHT_DISLOC_SUBJ", rd_idx))
            ca.constituents.append(ConstituentNode(
                label="SFP_CHAIN", chapter_ref="§12,§17.2,§17.3",
                start_idx=sfp_start, end_idx=actual_end, char_span=span_of(sfp_start, actual_end),
                slots=tuple(slots), text=text_of(sfp_start, actual_end),
            ))

        # ── 3. §3 & §18.2 Small-Unit Derivational Morphology (`X + 佬/儿/公/嫲/牯`) ──
        for i in range(n):
            surf = cohorts[i].surface
            if i > 0 and pos_of(i) in ("SFX_HUMAN", "SFX_DIM", "SFX_GENDER"):
                prev_py = cohorts[i - 1].primary.pinyin if cohorts[i - 1].primary else ""
                feats = {"AFFIX": surf}
                if surf == "儿" and prev_py:
                    feats["ER_ASSIM"] = ch03_05.assimilate_er_suffix(prev_py)
                ca.constituents.append(ConstituentNode(
                    label="DERIV_WORD", chapter_ref="§3,§18.2",
                    start_idx=i - 1, end_idx=i + 1, char_span=span_of(i - 1, i + 1),
                    head_idx=i - 1, features=FeatureSet.from_dict(feats), text=text_of(i - 1, i + 1),
                ))
            elif len(surf) >= 2 and surf[-1] in ("佬", "儿", "公", "嫲", "牯") and surf not in ("渠儿", "下儿", "啲儿"):
                # Dual-layer morphological exposure: lexicalized derived words in paper_dict still expose affix structure!
                py = cohorts[i].primary.pinyin if cohorts[i].primary else ""
                feats = {"AFFIX": surf[-1], "LEXICALIZED": True}
                if surf[-1] == "儿" and py:
                    parts_py = py.split()
                    if len(parts_py) >= 2:
                        feats["ER_ASSIM"] = ch03_05.assimilate_er_suffix(parts_py[-2])
                ca.constituents.append(ConstituentNode(
                    label="DERIV_WORD", chapter_ref="§3,§18.2",
                    start_idx=i, end_idx=i + 1, char_span=span_of(i, i + 1),
                    head_idx=i, features=FeatureSet.from_dict(feats), text=surf,
                ))

        # ── 4. §1 & §13.1 Possessive NP (`POSS_NP`) & Appositive Plural (`NP + 渠人`) ──
        # §1 unified rule: `[吾/我/汝/渠/吾人/汝人/渠人] + (个) + NP` (`个` is optional for ALL genitive/plural pronouns!)
        NON_NP_FOLLOWERS = frozenset({
            "对", "在", "从", "于", "把", "被", "比", "也", "都", "就", "才", "很",
            "不", "没", "要", "会", "想", "说", "看", "去", "来", "给", "和", "跟",
            "先", "又", "再", "还", "却", "而", "但", "则", "便", "即",
        })
        GEN_OR_PL_PRONS = frozenset({"吾", "我", "汝", "渠", "吾人", "汝人", "渠人"})
        poss_owner_indices: set[int] = set()
        for i in range(n - 1):
            c = cohorts[i]
            if pos_of(i) == "PRON" and c.surface in ("吾", "我", "尔", "汝", "其", "渠", "吾人", "汝人", "渠人"):
                nxt = cohorts[i + 1]
                prev = cohorts[i - 1] if i > 0 else None
                # Pivotal object (`鼓励渠动手`, `帮汝查询`) ONLY when `nxt` is a predicate/adv/neg,
                # NOT when `Pron + NP` forms a possessed object (`帮我爸爸看守铺头儿`, `帮渠阿哥拿书`)!
                is_pivotal = (
                    prev is not None
                    and (
                        (prev.surface in PIVOTAL_VERBS and (
                            pos_of(i + 1) in (VERB_POS | {"ADV", "ADV_FOCUS", "ADV_DEG", "NEG"})
                            or bool(nxt.primary and nxt.primary.features.get("VO_VERB"))
                            or (
                                c.surface in ("尔", "其", "吾")
                                and any(pos_of(j) in VERB_POS for j in range(i + 1, min(n, i + 4)))
                            )
                        ))
                        or (pos_of(i - 1) == "P_COMP" and c.surface in ("尔", "其", "吾"))
                    )
                )
                is_a_not_a = (i + 2 < n and cohorts[i + 2].surface in ("冇", "无"))
                is_cond_ge_hua = (
                    nxt.surface == "个"
                    and i + 2 == n - 1
                    and cohorts[i + 2].surface == "话"
                    and prev is not None
                    and pos_of(i - 1) in VERB_POS
                )
                is_scope_adv_v = (
                    c.surface in ("尔", "其")
                    and nxt.surface in ("光", "净", "白", "乱", "瞎", "硬", "死", "专")
                    and i + 2 < n
                    and pos_of(i + 2) in VERB_POS
                )
                if nxt.surface == "个" and not is_cond_ge_hua:
                    end_i = i + 3 if (i + 2 < n and pos_of(i + 2) in POSSESSED_POS) else i + 2
                    poss_owner_indices.add(i)
                    ca.constituents.append(ConstituentNode(
                        label="POSS_NP", chapter_ref="§1,§14.1",
                        start_idx=i, end_idx=end_i, char_span=span_of(i, end_i),
                        head_idx=end_i - 1, slots=(("OWNER", i), ("LINK", i + 1)), text=text_of(i, end_i),
                    ))
                elif not is_pivotal and not is_a_not_a and not is_cond_ge_hua and not is_scope_adv_v:
                    if c.surface in GEN_OR_PL_PRONS and (
                        pos_of(i + 1) in ("CLF", "DEM_CLF")
                        or (pos_of(i + 1) == "NUM" and i + 2 < n and pos_of(i + 2) in ("CLF", "N", "N_STD", "N_TIME", "OOV_CHAR"))
                    ):
                        # §1, §3: universal possessive `渠只乌猪`, `渠两只阿僬儿`, `汝条狗`, `借汝担边`
                        end_i = min(n, i + 4 if pos_of(i + 1) == "NUM" else i + 3)
                        poss_owner_indices.add(i)
                        ca.constituents.append(ConstituentNode(
                            label="POSS_NP", chapter_ref="§1,§3",
                            start_idx=i, end_idx=end_i, char_span=span_of(i, end_i),
                            head_idx=end_i - 1, slots=(("OWNER", i), ("QUANT_CLF", i + 1)), text=text_of(i, end_i),
                        ))
                    elif (
                        pos_of(i + 1) in POSSESSED_POS
                        or (
                            bool(nxt.primary and nxt.primary.features.get("VERBAL_NOUN"))
                            and (i + 2 >= n or pos_of(i + 2) not in ("ASP", "PART_POT", "N", "PRON"))
                        )
                        or nxt.surface in ("家", "屋家", "屋", "鞋", "衫", "手", "脚", "头", "名", "名字")
                    ):
                        poss_owner_indices.add(i)
                        ca.constituents.append(ConstituentNode(
                            label="POSS_NP", chapter_ref="§1",
                            start_idx=i, end_idx=i + 2, char_span=span_of(i, i + 2),
                            head_idx=i + 1, slots=(("OWNER", i), ("HEAD", i + 1)), text=text_of(i, i + 2),
                        ))
                    elif (
                        c.surface in GEN_OR_PL_PRONS
                        and pos_of(i + 1) in ("OOV_CHAR", "LEX_CHAR", "WORD_STD")
                        and nxt.surface not in NON_NP_FOLLOWERS
                        and not nxt.surface.startswith(("对于", "关于", "因为", "所以", "如果", "但是", "还是", "已经", "正在", "可以", "应该", "需要", "觉得", "认为"))
                        and (i + 2 >= n or pos_of(i + 2) not in ("ASP", "PART_POT"))
                    ):
                        # §1 unified rule: ALL genitive/plural pronouns (`我/吾/汝/渠/吾人/汝人/渠人`)
                        # may directly modify ANY bare/OOV noun phrase without `个` (`我英语`, `汝英语`, `渠名字`, `吾人技术`)!
                        poss_owner_indices.add(i)
                        ca.constituents.append(ConstituentNode(
                            label="POSS_NP", chapter_ref="§1",
                            start_idx=i, end_idx=i + 2, char_span=span_of(i, i + 2),
                            head_idx=i + 1, slots=(("OWNER", i), ("HEAD", i + 1)), text=text_of(i, i + 2),
                        ))
                    elif c.surface in ("我", "汝", "渠") and pos_of(i + 1) == "PREP":
                        # Long prepositional-modifier possessive NP (`我在上只学期写个字`, `渠在...个 N`)
                        for j in range(i + 2, min(n, i + 10)):
                            if cohorts[j].surface == "个" and j + 1 < n and pos_of(j + 1) in NOMINAL_POS:
                                poss_owner_indices.add(i)
                                ca.constituents.append(ConstituentNode(
                                    label="POSS_NP", chapter_ref="§1,§14.1",
                                    start_idx=i, end_idx=j + 2, char_span=span_of(i, j + 2),
                                    head_idx=j + 1, slots=(("OWNER", i), ("HEAD", j + 1)), text=text_of(i, j + 2),
                                ))
                                break
            # §13.1 Appositive plural `NP + 渠人`
            if c.surface == "渠人" and i > 0 and pos_of(i - 1) in NOMINAL_POS:
                ca.constituents.append(ConstituentNode(
                    label="APPOS_PL", chapter_ref="§13.1",
                    start_idx=i - 1, end_idx=i + 1, char_span=span_of(i - 1, i + 1),
                    head_idx=i - 1, text=text_of(i - 1, i + 1),
                ))

        # ── 5. §10.1 & §15.2 Passive Construction (`着/分 + (Agent) + V`) ──
        for i in range(n):
            if pos_of(i) == "P_PASS":
                v_idx = next((j for j in range(i + 1, min(n, i + 6)) if pos_of(j) in VERB_POS), None)
                end_i = (v_idx + 1) if v_idx is not None else min(n, i + 2)
                ca.constituents.append(ConstituentNode(
                    label="PASSIVE_ZHE", chapter_ref="§10.1,§15.2",
                    start_idx=i, end_idx=end_i, char_span=span_of(i, end_i),
                    head_idx=v_idx, slots=(("MARKER", i),), text=text_of(i, end_i),
                ))

        # ── 6. §10.2 & §15.2 Disposal Construction (`穰/拿/将/拈 + O + V`) ──
        for i in range(n):
            if pos_of(i) == "P_DISP":
                v_idx = next((j for j in range(i + 2, min(n, i + 8)) if pos_of(j) in VERB_POS), None)
                if v_idx is not None:
                    ca.constituents.append(ConstituentNode(
                        label="DISPOSAL", chapter_ref="§10.2,§15.2",
                        start_idx=i, end_idx=v_idx + 1, char_span=span_of(i, v_idx + 1),
                        head_idx=v_idx, slots=(("PREP", i), ("VERB", v_idx)), text=text_of(i, v_idx + 1),
                    ))

        # ── 7. §9.1 Comparative Construction (`A + Adj + 过 + B` & `A + 比 + B + (过) + Adj`) ──
        for i in range(1, n - 1):
            if cohorts[i].surface == "过" and pos_of(i) == "P_COMP":
                ca.constituents.append(ConstituentNode(
                    label="COMP_DIFF", chapter_ref="§9.1",
                    start_idx=i - 1, end_idx=i + 2, char_span=span_of(i - 1, i + 2),
                    head_idx=i - 1, slots=(("ADJ", i - 1), ("MARKER", i), ("STD", i + 1)), text=text_of(i - 1, i + 2),
                ))
            elif cohorts[i].surface == "比" and pos_of(i) == "P_COMP":
                end_i = min(n, i + 3)
                ca.constituents.append(ConstituentNode(
                    label="COMP_BI", chapter_ref="§9.1",
                    start_idx=i - 1, end_idx=end_i, char_span=span_of(i - 1, end_i),
                    head_idx=i, slots=(("SUBJ", i - 1), ("MARKER", i), ("STD", i + 1)), text=text_of(i - 1, end_i),
                ))

        # ── 8. §9.3 & §15.1 Potential Complements (`V得C`, `V冇/无C`, `无/冇V得C`) ──
        for i in range(n - 2):
            if pos_of(i) == "V" and cohorts[i + 1].surface == "得":
                ca.constituents.append(ConstituentNode(
                    label="POT_COMP_AFF", chapter_ref="§9.3,§15.1",
                    start_idx=i, end_idx=i + 3, char_span=span_of(i, i + 3),
                    head_idx=i, text=text_of(i, i + 3),
                ))
            elif pos_of(i) == "NEG" and cohorts[i].surface in ("无", "冇") and i + 3 < n and pos_of(i + 1) == "V" and cohorts[i + 2].surface == "得":
                ca.constituents.append(ConstituentNode(
                    label="POT_COMP_PRE_NEG", chapter_ref="§15.1",
                    start_idx=i, end_idx=i + 4, char_span=span_of(i, i + 4),
                    head_idx=i + 1, text=text_of(i, i + 4),
                ))

        # ── 8b. Pass 4 Phrase & Construction Reductions (§4, §6, §10, §14.2, §15) ──
        # (a) `VP_ASPECT`: V + ASP/COMP_RES/COMP_DIR (§6, §15.1)
        for i in range(n - 1):
            if pos_of(i) in VERB_POS and pos_of(i + 1) in ("ASP", "COMP_RES", "COMP_DIR"):
                ca.constituents.append(ConstituentNode(
                    label="VP_ASPECT", chapter_ref="§6,§15.1",
                    start_idx=i, end_idx=i + 2, char_span=span_of(i, i + 2),
                    head_idx=i, slots=(("VERB", i), ("ASP", i + 1)), text=text_of(i, i + 2),
                ))

        # (b) `VO_PHRASE` (`V + N` or Pass-2 `VO_VERB`) & parallel `COORD_VO` (`擦牙洗面`)
        vo_spans: list[tuple[int, int]] = []
        vi = 0
        while vi < n:
            r_vi = cohorts[vi].primary
            if r_vi and r_vi.features.get("VO_VERB"):
                vo_spans.append((vi, vi + 1))
                ca.constituents.append(ConstituentNode(
                    label="VO_PHRASE", chapter_ref="§6",
                    start_idx=vi, end_idx=vi + 1, char_span=span_of(vi, vi + 1),
                    head_idx=vi, text=cohorts[vi].surface,
                ))
                vi += 1
            elif vi + 1 < n and pos_of(vi) == "V" and pos_of(vi + 1) in ("N", "N_STD") and not (r_vi and r_vi.surface in PIVOTAL_VERBS):
                vo_spans.append((vi, vi + 2))
                ca.constituents.append(ConstituentNode(
                    label="VO_PHRASE", chapter_ref="§6",
                    start_idx=vi, end_idx=vi + 2, char_span=span_of(vi, vi + 2),
                    head_idx=vi, slots=(("VERB", vi), ("OBJ", vi + 1)), text=text_of(vi, vi + 2),
                ))
                vi += 2
            else:
                vi += 1
        for k in range(len(vo_spans) - 1):
            s1, e1 = vo_spans[k]
            s2, e2 = vo_spans[k + 1]
            if e1 == s2:
                ca.constituents.append(ConstituentNode(
                    label="COORD_VO", chapter_ref="§6,§17.1",
                    start_idx=s1, end_idx=e2, char_span=span_of(s1, e2),
                    text=text_of(s1, e2),
                ))

        # §10.1, §15.2. A preceding predicate may govern a coordinated
        # direct object. Stop at the edge of the NP, never skip a clause barrier.
        for i, marker in enumerate(cohorts[:-1]):
            if not marker.has_pos({"P_DAT", "P_CAUS_PASS"}):
                continue
            if pos_of(i + 1) not in NOMINAL_POS | {"PRON"}:
                continue
            left = i - 1
            while left >= 0:
                token = cohorts[left]
                if pos_of(left) in NOMINAL_POS | {"NUM", "CLF", "DEM_CLF", "PART_GE"}:
                    left -= 1
                elif (token.has_feature("ROLE", "COMITATIVE_CONJ") and 0 < left < i - 1
                      and pos_of(left - 1) in NOMINAL_POS and pos_of(left + 1) in NOMINAL_POS):
                    left -= 1
                else:
                    break
            if left >= 0 and pos_of(left) in VERB_POS:
                label, pos = "DITRANSITIVE", "P_DAT"
                start, end, head = left, i + 2, left
                slots = (("VERB", left), ("DAT", i), ("IOBJ", i + 1))
                required = {"ROLE": "RECIPIENT"}
            elif i + 2 < n and pos_of(i + 2) in VERB_POS:
                label, pos = "CAUS_PASS", "P_CAUS_PASS"
                start, end, head = i, i + 3, i + 2
                slots = (("MARKER", i), ("AGENT", i + 1), ("VERB", head))
                required = {"VOICE": "CAUS_OR_PASS"}
            else:
                continue
            constraint = FeatureSet.from_dict(required)
            for reading in marker.readings:
                if reading.pos != pos:
                    continue
                features = reading.features.unify(constraint)
                if features is None:
                    continue
                marker.readings = [reading]
                marker.trace.append(f"FRAME->{label}")
                ca.constituents.append(ConstituentNode(
                    label=label, chapter_ref="§10.1,§15.2", start_idx=start, end_idx=end,
                    char_span=span_of(start, end), head_idx=head, slots=slots,
                    features=features, text=text_of(start, end),
                ))
                break

        # (d) `POST_SEN`: `VP + 先` (§15.2)
        for i in range(1, n):
            if cohorts[i].surface == "先" and pos_of(i) == "ADV_POST":
                ca.constituents.append(ConstituentNode(
                    label="POST_SEN", chapter_ref="§15.2",
                    start_idx=i - 1, end_idx=i + 1, char_span=span_of(i - 1, i + 1),
                    head_idx=i - 1, text=text_of(i - 1, i + 1),
                ))

        # (e) `LOC_NP` & `PP_LOC`: `NP + 埕/上高/下背/中/上/底...` & `在 + ... + LOC` (§4, §14.2)
        for i in range(1, n):
            if (pos_of(i) in ("LOC", "LOC_MK") or cohorts[i].surface in ("中", "上", "下", "内", "外", "里", "底")) and pos_of(i - 1) in (NOMINAL_POS | {"PRON"}):
                start_loc = i - 1
                if start_loc > 0 and pos_of(start_loc - 1) in ("N", "V", "ADJ") and cohorts[start_loc - 1].surface not in ("在", "去", "来"):
                    start_loc -= 1
                ca.constituents.append(ConstituentNode(
                    label="LOC_NP", chapter_ref="§4,§14.2",
                    start_idx=start_loc, end_idx=i + 1, char_span=span_of(start_loc, i + 1),
                    head_idx=i, text=text_of(start_loc, i + 1),
                ))
                if start_loc > 0 and cohorts[start_loc - 1].surface == "在":
                    ca.constituents.append(ConstituentNode(
                        label="PP_LOC", chapter_ref="§4,§14.2",
                        start_idx=start_loc - 1, end_idx=i + 1, char_span=span_of(start_loc - 1, i + 1),
                        head_idx=start_loc - 1, text=text_of(start_loc - 1, i + 1),
                    ))

        # ── 9. Feature Unification & Chapter Invariant Checks ──
        diags = ca.diagnostics
        for i, c in enumerate(cohorts):
            r = c.primary
            if r is None:
                continue

            # (A) §1 Strict Pronoun Case Unification
            if r.pos == "PRON" and r.features.get("PERSON") in (2, 3):
                required_case = "GEN" if i in poss_owner_indices else "NOM_ACC"
                constraint = FeatureSet.from_dict({"CASE": required_case})
                compatible = [x for x in c.readings if x.pos == "PRON"
                              and x.features.unify(constraint) is not None]
                if compatible:
                    c.readings = compatible
                else:
                    owner = required_case == "GEN"
                    diags.append(RuleDiagnostic(
                        rule_id="GF-CH01-CASE-NOM" if owner else "GF-CH01-CASE-GEN",
                        chapter_ref="§1", severity=Severity.ERROR,
                        span=(c.start, c.end), token_text=c.surface,
                        message=(f"主宾格代词 `{c.surface}` 不可作领属定语" if owner
                                 else f"领属格代词 `{c.surface}` 不可作主语/宾语/兼语"),
                    ))
            if r.pos == "PRON" and i in poss_owner_indices and r.features.get("CASE") != "NOM_ACC":
                # Promote bare `LEX_CHAR` head of `POSS_NP` (`汝人村`, `吾伯`) to `N`
                if i + 1 < n and pos_of(i + 1) == "LEX_CHAR":
                    h_r = cohorts[i + 1].primary
                    if h_r is not None:
                        cohorts[i + 1].readings = [
                            MorphemeReading(
                                surface=h_r.surface, lemma=h_r.lemma, pos="N",
                                features=h_r.features, pinyin=h_r.pinyin, gloss=h_r.gloss,
                                provenance=h_r.provenance, chapter_ref=h_r.chapter_ref, confidence=h_r.confidence,
                            )
                        ] + [x for x in cohorts[i + 1].readings if x != h_r]
                        cohorts[i + 1].trace.append("PASS3B_POSS_HEAD->N")
            elif r.features.get("MANDARIN_IF_NOM") and i not in poss_owner_indices:
                diags.append(RuleDiagnostic(
                    rule_id="GF-CH01-MANDARIN-WO", chapter_ref="§1", severity=Severity.ERROR,
                    span=(c.start, c.end), token_text=c.surface,
                    message="第一人称主宾格应用 `吾 (ngai)`，仅领属定语（我+NP，如 我英语/我爸/我个）可用 `我 (nga)`",
                ))

            # 禁止语气可覆盖带体标记的结果事件，不能仅凭两者共现判错。
            # (C) §7 `吂` VP-only restriction (never modifies bare NP directly unless clause-final Q)
            if c.surface == "吂" and i + 1 < n and pos_of(i + 1) in ("N", "N_STD", "N_LOC", "LOC"):
                diags.append(RuleDiagnostic(
                    rule_id="GF-CH07-MANG-VP-ONLY", chapter_ref="§7", severity=Severity.ERROR,
                    span=(c.start, cohorts[i + 1].end), token_text=f"吂{cohorts[i + 1].surface}",
                    message="未然否定词 `吂` 专用于动词前，不可直接修饰名词",
                ))

            # (D) Forbidden Mandarin & Non-Gaofeng intrusions (§1, §2, §6, §7, §9, §10)
            forb = r.features.get("FORBIDDEN")
            if forb:
                sev = Severity.WARN if forb == "CAUS_RANG" else Severity.ERROR
                diags.append(RuleDiagnostic(
                    rule_id=f"GF-FORB-{forb}", chapter_ref=r.chapter_ref, severity=sev,
                    span=(c.start, c.end), token_text=c.surface,
                    message=r.gloss or f"禁用标记 `{c.surface}`",
                ))

        # (E) Generative stutter guard (ONLY impossible closed-class function stutters like `儿儿`/`咁咁`/`著著`/`係係`/`冇冇`/`矣矣`;
        # NEVER flag natural laughter/interjections like `哈哈哈`/`呀呀呀`/`啧啧啧`)
        for m in re.finditer(r"([儿咁著係冇矣])\1+", raw_text):
            diags.append(RuleDiagnostic(
                rule_id="GF-GEN-STUTTER", chapter_ref="§3", severity=Severity.ERROR,
                span=(start_offset + m.start(), start_offset + m.end()),
                token_text=m.group(0),
                message=f"生成复读异常 `{m.group(0)}`",
            ))

        return ca


class GaofengGrammarEngine:
    """Top-level symbolic parser combining Lattice + CG-3 + 18-Chapter Unification Chart Parser."""

    def __init__(self, kb_path: Path = DEFAULT_KB_PATH, oov_mode: str = "pure"):
        self.oov_mode = oov_mode
        self.lattice = MorphemeLatticeBuilder(kb_path=kb_path, oov_mode=oov_mode)
        all_cg_rules = (
            ch01_02.CG_RULES
            + ch03_05.CG_RULES
            + ch06_15.CG_RULES
            + ch07_16.CG_RULES
            + ch09_10_14.CG_RULES
            + ch11_12_17.CG_RULES
        )
        self.cg = ConstraintGrammarEngine(all_cg_rules)
        self.parser = GaofengChartParser()

    @staticmethod
    def _refine_contextual_pos(cohorts: list[Cohort]) -> list[Cohort]:
        """
        Pass 3b: Dialect-Triggered Contextual POS Refinement.
        Uses Pass-1 locked dialect triggers (VP-selecting `吂/莫/爱/晓` or post-verbal `开/紧/稳/倒/齐/噻/得`)
        to promote adjacent ambiguous open-class tokens (like `学` in `吂学`) to `V`,
        while strictly protecting concrete nominal domains (`PLACE`, `HUMAN`, `ANIMAL`, `FOOD`, `TIME`).
        """
        n = len(cohorts)
        CONCRETE_NOUN_TYPES = {"PLACE", "HUMAN", "ANIMAL", "FOOD", "TIME"}
        VP_PRE_TRIGGERS = {"吂", "吂曾", "莫", "切莫", "千万莫", "爱", "晓", "无使", "冇使爱"}
        VP_POST_POS = {"ASP", "COMP_RES", "COMP_DIR", "PART_POT"}
        for i, c in enumerate(cohorts):
            r = c.primary
            if r is None or r.provenance == "grammar_18ch":
                continue
            # Only promote open-class content words (OPEN/N/ADJ/LEX_CHAR/N_STD);
            # never overwrite or strip functional/adverbial/prepositional POS (e.g. ADV in `d|v`).
            if r.pos not in ("OPEN", "N", "ADJ", "LEX_CHAR", "N_STD"):
                continue
            if r.features.get("SEMTYPE") in CONCRETE_NOUN_TYPES:
                continue
            prev_trig = i > 0 and cohorts[i - 1].surface in VP_PRE_TRIGGERS
            next_trig = i + 1 < n and cohorts[i + 1].primary is not None and cohorts[i + 1].primary.pos in VP_POST_POS
            if prev_trig or next_trig:
                existing_v = next((x for x in c.readings if x.pos == "V"), None)
                if existing_v is not None:
                    c.readings = [existing_v] + [x for x in c.readings if x != existing_v]
                else:
                    promoted = MorphemeReading(
                        surface=r.surface, lemma=r.lemma, pos="V",
                        features=r.features, pinyin=r.pinyin, gloss=r.gloss,
                        provenance=r.provenance, chapter_ref=r.chapter_ref, confidence=r.confidence,
                    )
                    # Preserve original reading(s) as fallback for global chart disambiguation
                    c.readings = [promoted] + list(c.readings)
                c.trace.append("PASS3B_CTX_POS->V")
        return cohorts

    @staticmethod
    def _link_complex_clauses(clauses: list[ClauseAnalysis]) -> list[dict]:
        """Pass 5: Cross-clause complex sentence correlative pairing (§12, §17.1)."""
        links: list[dict] = []
        if len(clauses) < 2:
            return links
        CORRELATIVES = [
            ("CONDITIONAL", "§12,§17.1", {"假使", "若係", "如果", "係", "弥係", "弥系"}, {"著", "正"}),
            ("ALT_CHOICE", "§12", {"冇係", "无係"}, {"著係"}),
            ("UNCONDITIONAL", "§17.1", {"无论", "毋管"}, {"著得", "都", "佟"}),
            ("NECESSARY", "§17.1", {"爱", "一定爱"}, {"正得"}),
            ("CAUSE_RESULT", "§12,§17.1", {"因为", "由于", "係因"}, {"故所", "故", "正"}),
            ("ADVERSATIVE", "§12,§17.1", {"虽然", "吆", "尽使"}, {"毋过", "但係", "可係", "倒係"}),
            ("ADDITIVE", "§17.1", {"无单止", "毋单止"}, {"还"}),
            ("TEMPORAL_SEQ", "§17.1", {"首先", "等", "起先"}, {"然后", "正", "著", "傍尾", "跟首"}),
        ]
        clause_surfs = [{c.surface for c in cl.cohorts} for cl in clauses]
        for i in range(len(clauses) - 1):
            s1, s2 = clause_surfs[i], clause_surfs[i + 1]
            for rel, ch, left_set, right_set in CORRELATIVES:
                l_hit = left_set & s1
                r_hit = right_set & s2
                if l_hit and r_hit:
                    links.append({
                        "relation": rel,
                        "chapter_ref": ch,
                        "from_clause": i + 1,
                        "to_clause": i + 2,
                        "markers": [sorted(l_hit)[0], sorted(r_hit)[0]],
                    })
                    break
        return links

    def parse(self, text: str, *, context: str = "auto", beam: int = 4, trace: bool = False) -> dict:
        """Build ranked recursive trees separately from lexical verification."""
        from .recursive_parser import parse
        return parse(self.analyze(text), self.lattice.lexicon, PIVOTAL_VERBS,
                     context=context, beam=beam, trace=trace)

    def analyze(self, text: str) -> AnalysisResult:
        res = AnalysisResult(raw_text=text, oov_mode=self.oov_mode)
        checked_cjk = 0
        oov_cjk = 0
        for idx, (offset, clause_text) in enumerate(self.lattice.split_clauses(text)):
            # Stage 1: Unified `-ln P(w)` Probabilistic Word/Morpheme Lattice (WFST)
            cohorts = self.lattice.build_cohorts(clause_text, base_offset=offset)
            # Stage 2: Pure Symbolic CG-3 Disambiguation + Dialect Contextual POS Refinement
            cohorts = self.cg.disambiguate(cohorts)
            cohorts = self._refine_contextual_pos(cohorts)
            # Stage 3: 18-Chapter Feature-Unification Construction & Chart Parser
            ca = self.parser.parse_clause(idx, clause_text, offset, cohorts)
            res.clauses.append(ca)
            res.diagnostics.extend(ca.diagnostics)
            for c in cohorts:
                n_cjk = len(CJK_RE.findall(c.surface))
                checked_cjk += n_cjk
                if c.primary and c.primary.provenance in ("oov_char", "oov_jieba"):
                    oov_cjk += n_cjk
        # Pass 5: Cross-clause complex sentence correlative linking
        res.clause_links = self._link_complex_clauses(res.clauses)
        res.checked_cjk_chars = checked_cjk
        res.oov_cjk_chars = oov_cjk
        return res
