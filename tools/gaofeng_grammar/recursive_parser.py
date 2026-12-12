"""Bounded phrase chart for the 18-chapter backend.

Categories control *where* a construction may attach. Roles control the
projection to predicate arguments. Every reduction consumes >=2 disjoint spans.
The chart never uses corpus IDs, reference trees or sentence-specific rewrites.
"""

from __future__ import annotations

import re
from collections import defaultdict
from dataclasses import dataclass

from .avm import AnalysisResult, MorphemeReading
from .rules_ch09_10_14_constructions import RECURSIVE_FRAMES, VALENCY_SENSES
from .valency import EventFrame, LexicalSense


@dataclass(frozen=True, slots=True)
class Node:
    op: str
    start: int
    end: int
    cost: int = 0
    args: tuple[tuple[str, Node], ...] = ()
    source: str = ""
    internal: tuple[str, ...] = ()
    sense: str = ""
    open_slots: tuple[str, ...] = ()

    def json(self, text):
        out = {"span": [self.start, self.end]}
        if self.args:
            out.update(op=self.op, args={k: v.json(text) for k, v in self.args})
            if self.op == "主谓" and self.args[0][1].op == "DISCOURSE":
                out["args"]["主项"]["referent"] = "前文"
            if self.op == "承接" and "范围" in out["args"]:
                out["function_candidates"] = ["回指", "转折", "语气"]
        elif self.start == self.end:
            out["implicit"] = True
        else:
            out.update(
                text=text[self.start : self.end], pos=self.op, source=self.source
            )
        if self.internal:
            out["internal"] = list(self.internal)
        if self.sense:
            out["sense"] = self.sense
        return out


def combine(op, children, penalty=0, *, sense="", open_slots=()):
    args = tuple(children)
    return Node(
        op,
        args[0][1].start,
        args[-1][1].end,
        penalty + sum(v.cost for _, v in args),
        args,
        sense=sense,
        open_slots=open_slots,
    )


_SENSE_BY_ID: dict[str, LexicalSense] = {
    s.sense_id: s for senses in VALENCY_SENSES.values() for s in senses
}
_TRANSFER_SENSE_IDS: frozenset[str] = frozenset(
    s.sense_id for s in _SENSE_BY_ID.values() if s.frame_kind == "transfer"
)
_SHAREABLE_OBJ_SENSE_IDS: frozenset[str] = frozenset(
    s.sense_id for s in _SENSE_BY_ID.values() if s.transitive_object
)


@dataclass(frozen=True)
class Rule:
    category: str
    op: str
    parts: tuple[tuple[str, str], ...]
    penalty: int


# Each RHS item is category:role. Categories do not leak through a clause
# boundary. In particular, command force cannot attach inside a causative.
def _grammar():
    rules = defaultdict(list)

    def add(lhs, op, rhs, cost=0):
        parts = tuple(tuple(x.split(":")) for x in rhs.split())
        assert len(parts) >= 2 and len({role for _, role in parts}) == len(parts)
        rules[parts[0][0]].append(Rule(lhs, op, parts, cost))

    # §§1–5,13,14. Genitive pronouns never act as free subjects.
    add("NP", "领属", "GEN:领者 NP:中心")
    add("NP", "领属", "GEN:领者 GE:标记 NP:中心")
    add("NP", "定中", "NP:修饰 GE:标记 NP:中心", 1)
    add("NP", "定中", "VP:修饰 GE:标记 NP:中心", 2)
    add("NP", "定中", "S:修饰 GE:标记 NP:中心", 3)
    add("TIME", "时间定中", "VP:修饰 GE:标记 TIME:中心", 1)
    add("TIME", "时间定中", "S:修饰 GE:标记 TIME:中心", 1)
    add("TIME", "频度限定", "EVERY:限定 CL:量", 1)
    add("TIME", "频度限定", "EVERY:限定 TIME:量", 1)
    add("TIME", "频度限定", "EVERY:限定 NUM:量", 2)
    add("TIME", "频度限定", "EVERY:限定 N:量", 2)
    add("NP", "引用", "QUOTE_L:左引 BODY:内容 QUOTE_R:右引")
    add("NP", "引用", "QUOTE_L:左引 NP:内容 QUOTE_R:右引")
    add("NP", "名物化", "GEN:基底 GE:标记")
    add("NP", "名物化", "VP:基底 GE:标记", 4)
    add("NP", "复指", "PRO:锚 SELF:反身")
    add("NP", "同位", "PRO:锚 QNP:说明")
    add("NP", "并列", "NP:左项 AND:标记 NP:右项")
    add("NP", "方位", "NP:基准 LOC:方位词")
    add("NP", "定中", "ADJ:修饰 NP:中心", 2)
    add("VP", "状中", "NP:修饰 GE:标记 VP:中心", 5)
    add("VP", "状中", "ADJ:修饰 GE:标记 VP:中心", 5)
    add("VP", "状中", "ADV:修饰 GE:标记 VP:中心", 3)
    add("NP", "定中", "ADV:修饰 GE:标记 NP:中心", 3)
    add("VP", "拟声修饰", "INTERJ:拟声 V:谓核")
    add("VP", "拟声补语", "V:谓核 INTERJ:拟声")
    add("ADJ", "状态重叠", "ADJ:性质 REDUPL:叠尾")
    add("ADJ", "状态重叠", "ADJ:性质 INTERJ:叠尾", 1)
    add("NP", "分数", "NUM:分母 GIVE:标记 NUM:分子")
    add("NP", "异文词", "NP:词1 SLASH:分隔 NP:词2")
    add("V", "异文词", "V:词1 SLASH:分隔 V:词2")
    add("VP", "一就", "ONCE:前标 VP:前项 THEN:后标 VP:后项")
    add("VP", "一就", "ONCE:前标 VP:前项 THEN:后标 MOD:后项", 1)
    add("NP", "复合名词", "N:前项 N:后项", 2)
    add("NP", "复合名词", "N:前项 N_TAIL:后项")
    add("NP", "派生词", "ADJ:词干 SFX_HUMAN:后缀")
    add("NP", "派生词", "V:词干 SFX_HUMAN:后缀", 1)
    add("NP", "派生词", "N:词干 SFX_HUMAN:后缀", 1)
    add("NP", "儿化名词", "N:词干 SUFFIX:儿尾")
    add("ADJ", "儿化形容词", "ADJ:性质 SUFFIX:儿尾")
    add("Q", "数量", "NUM:数 CL:量")
    add("Q", "数量", "NUM:数 NUM:量", 1)
    add("CL", "儿化量词", "CL:量词 SUFFIX:儿尾")
    add("ELLIPSIS", "省略号", "ELLIPSIS_CHAR:前 ELLIPSIS_CHAR:后")
    add("NUM_RANGE", "省略范围", "NUM:起项 ELLIPSIS:省略 NUM:止项")
    add("NP", "省略范围", "NP:起项 ELLIPSIS:省略 NP:止项")
    add("NP", "数量限定", "CL:数量 NP:中心", 1)
    add("NP", "数量限定", "NUM:数量 NP:中心", 1)
    add("NP", "数量限定", "Q:数量 NP:中心")
    add("QNP", "数量限定", "Q:数量 NP:中心")
    add("NP", "指示限定", "DEM:限定 NP:中心")
    # §§6–9. H is a predicate stem. OP is an aspect-bearing stem.
    add("H", "结果", "V:谓核 V:结果", 3)
    add("H", "结果", "V:谓核 ADJ:结果", 1)
    add("H", "结果", "V:谓核 RES:结果")
    add("H", "趋向", "V:谓核 DIR:路径")
    add("OP", "完成", "H:谓核 PERF:标记")
    add("OP", "持续", "H:谓核 DUR:标记")
    add("OP", "经历", "H:谓核 EXP:标记")
    add("OP", "完结", "H:谓核 END:标记")
    add("OP", "耗尽", "H:谓核 EXHAUST:标记")
    add("OP", "尝试", "H:谓核 TRY:标记")
    add("VP", "动宾", "H:谓核 NP:对象")
    add("VP", "动宾", "OP:谓核 NP:对象")
    add("VP", "宾语从句", "V_COMP:谓核 S:从句", 0)
    add("VP", "宾语从句", "OP_COMP:谓核 S:从句", 2)
    add("OP_COMP", "完成", "V_COMP:谓核 PERF:标记")
    add("OP_COMP", "持续", "V_COMP:谓核 DUR:标记")
    add("OP_COMP", "经历", "V_COMP:谓核 EXP:标记")
    add("OP_COMP", "结果", "V_COMP:谓核 RES:结果")
    add("OP_COMP", "经历", "OP_COMP:谓核 EXP:标记")
    add("VP", "完成", "VP:谓核 PERF:标记", 2)
    add("VP", "数量补语", "OP:谓核 Q:量值")
    add("VP", "数量补语", "V:谓核 Q:量值")
    add("VP", "动量动宾", "OP:谓核 Q:动量 NP:对象")
    add("VP", "动量动宾", "H:谓核 Q:动量 NP:对象", 1)
    add("VP", "动量动宾", "OP:谓核 CL:动量 NP:对象", 1)
    # V-得 can stand alone or take a measure of capacity.
    add("VP", "可能", "V:谓核 DE:标记 Q:量值")
    add("ROOT", "正反问", "ABILITY:正项 NEG:反标 ABILITY:复现")
    # The recipient is an argument of the lexical verb. The topic supplies
    # the theme, while the postverbal marker remains outside the transfer.
    add("TRANSFER", "给付", "GIVE:谓核 NP:受领者")
    add("S", "给付物前置", "NP:物 TOTAL:范围 TRANSFER:事件 POSTVERBAL:尾部")
    add("VP", "方式", "WH_MANNER:修饰 V:范围")
    add("ADV_END", "前件尾", "SUFFIX:儿尾 DE:标记")
    add("CONC", "让步前件", "CONCESSIVE:标记 S:前项 ADV_END:尾部")
    for verb in ("V", "POT_VERB"):
        add("POTENTIAL", "可能", f"{verb}:谓核 DE:标记")
    add("NEG_POT", "否定", "NEG:标记 POTENTIAL:范围")
    add("VP", "副词修饰", "CONFIRM:修饰 NEG_POT:范围")
    add("VP", "可能", "V:谓核 DE:标记 V:补项")
    add("VP", "可能", "V:谓核 DE:标记 RES:补项")
    add("VP", "可能", "V:谓核 DE:标记 END:补项")
    add("VP", "可能", "V:谓核 DE:标记 NP:对象", 1)
    add("VP", "得补", "V:中心 DE:标记 ADJ:补项")
    add("VP", "得补", "V:中心 DE:标记 S:补项")
    add("VP", "得补", "V:中心 DE:标记 VP:补项", 2)
    add("VP", "程度", "DEG:程度 ADJ:被修饰项")
    add("VP", "程度量化", "ADJ:性质 EXIST:标记 Q:量值")
    add("VP", "副词修饰", "DEG:修饰 V:范围", 1)
    add("VP", "副词修饰", "DEG:修饰 VP:范围", 2)
    add("ROOT", "句尾", "TIME:范围 TAIL:尾串", 2)
    add("VP", "判断", "COP:标记 NP:表语")
    add("VP", "判断问", "COP_Q:标记 NP:表语")
    add("VP", "判断问", "COP_Q:标记 VP:表语", 1)
    add("VP", "判断问", "COP_Q:标记 S:表语", 2)
    add("VP", "焦点判断", "COP:标记 VP:内容", 1)
    add("VP", "焦点判断", "COP:标记 S:内容", 2)
    add("VP", "焦点判断", "FOCUS_COP:标记 VP:内容", 1)
    add("VP", "焦点判断", "FOCUS_COP:标记 S:内容", 2)
    add("VP", "原因判断", "COP:标记 CLAUSE_CONN:连接 NP:范围", 1)
    add("VP", "否定判断", "NEG_COP:标记 NP:表语")
    add("VP", "否定判断", "NEG_COP:标记 VP:表语", 1)
    add("VP", "处所谓语", "PREP:标记 NP:位置", 2)
    add("VP", "进行", "PREP:标记 VP:范围", 2)
    add("VP", "介词修饰", "PREP:介词 NP:介宾 VP:范围")
    add("PREP_ASP", "持续", "PREP:谓核 DUR:标记")
    add("VP", "介词修饰", "PREP_ASP:介词 NP:介宾 VP:范围")
    add("VP", "方式呼应", "V:前谓 WH:前变 THEN:标记 WH:后变")
    add("VP", "处所后置", "V:谓核 PREP:标记 NP:位置")
    add("VP", "存现兼语", "EXIST:标记 NP:枢纽 VP:后谓")
    add("NEG_VP", "否定", "NEG:标记 VP:范围")
    add("NEG_VP", "否定", "NEG:标记 MOD:范围", 1)
    add("NEG_VP", "无有", "NEG:标记 NP:对象", 2)
    add("NEG_PAIR", "并列否定", "NEG_VP:前项 NEG_VP:后项", 2)
    add("VP", "未然", "NOTYET:标记 VP:范围")
    add("VP", "情态", "MOD:情态项 VP:范围")
    add("VP", "否定情态", "NEG_MOD:标记 VP:范围")
    add("VP", "副词修饰", "ADV:修饰 VP:范围")
    add("VP", "时间限定", "TIME:时间 VP:范围")
    add("VP", "后置修饰", "VP:范围 POST:修饰")
    add("BODY", "承接", "VP:前项 THEN:标记 VP:后项", 2)
    add("VP", "连动", "VP:前项 VP:后项", 6)
    add("VP", "趋向", "VP:谓核 DIR:路径", 2)
    add("VP", "过字比较", "ADJ:性质 THAN:标记 NP:基准")
    add("VP", "比字比较", "BI:标记 NP:基准 ADJ:性质")
    add("VP", "混合比较", "BI:前标 NP:基准 THAN:后标 ADJ:性质")
    add("ADJ", "差量", "ADJ:性质 Q:差值")
    add("ADJ", "后置程度", "ADJ:性质 CL:程度", 1)
    add("ADJ", "程度", "DEG:程度 ADJ:被修饰项")
    add("VP", "状中修饰", "ADJ:修饰 VP:范围", 3)
    # §§10,15. Attach to the complete VP, not only its first verb.
    add("VP", "使役", "CAUSE:标记 NP:施事 VP:事件")
    add("VP", "使役", "BUN:标记 NP:施事 VP:事件")
    add("OMITTED", "使役", "BUN:标记 VP:事件", 4)
    add("VP", "禁止", "PROHIB:标记 OMITTED:事件")
    add("VP", "被动", "PASS:标记 NP:施事 VP:事件")
    add("VP", "被动", "PASS:标记 VP:事件", 2)
    add("VP", "处置", "DISP:标记 NP:受事 VP:事件")
    add("VP", "兼语", "PIVOT:谓核 NP:枢纽 VP:后谓", 1)
    add("DITRANS_POST", "授后", "V:谓核 NP:物 DAT:标记 NP:受领者")
    add("VP", "给付目的", "DITRANS_POST:给付 VP:目的", 7)
    add("VP", "信息传递", "V_SPEECH:谓核 DAT:标记 NP:受领者 VP:事件")
    add("VP", "信息传递", "V_SPEECH:谓核 DAT:标记 NP:受领者", 1)
    add("VP", "婚配", "V_MARRY:谓核 DAT:标记 NP:婚配对象")
    add("VP", "授前", "V:谓核 DAT:标记 NP:受领者 NP:物")
    add("VP", "授直", "GIVE:谓核 NP:物 NP:受领者")
    add("VP", "授续", "GIVE:谓核 NP:物 NP:受领者 VP:事件")
    # §12. Keep a discourse marker outside the proposition it introduces.
    add("AFFIRM", "确认", "CONFIRM:标记 COP:判断")
    add("ROOT", "主谓", "DISCOURSE:主项 AFFIRM:谓项")
    add("ROOT", "强断言", "DISCOURSE:承接 FOCUS_COP:判断")
    add("ROOT", "承接", "DISCOURSE:标记 S:范围")
    add("ROOT", "极性问", "COP:范围 QEND:疑问尾")
    add("NP", "选择", "NP:左项 ALT:标记 NP:右项")
    add("VP", "追加", "ADD:标记 VP:范围")
    # §§7,11,12,17. Separate speech acts from embedded aspect.
    add("VP", "禁止", "PROHIB:标记 VP:事件")
    add("ACT", "催促", "V:事件 URGE:标记")
    add("S", "主谓", "NP:主项 VP:谓项")
    add("S", "主谓", "NP:主项 ADJ:谓项")
    add("S", "主谓", "NP:主项 Q:谓项", 2)
    add("S", "主谓", "NP:主项 MOD:谓项", 3)
    add("ROOT", "句尾", "NP:范围 TAIL:尾串", 2)
    add("EVAL_VP", "副词修饰", "ADV:修饰 ABILITY:范围")
    add("S", "许可", "S:主项 EVAL_VP:许可")
    add("S", "许可", "VP:主项 EVAL_VP:许可", 1)
    add("S", "许可", "S:主项 ABILITY:许可", 1)
    add("S", "连字焦点", "FOCUS_PREP:标记 NP:焦点 VP:范围")
    add("ROOT", "句际承接", "CLAUSE_CONN:连接 BODY:范围")
    add("ROOT", "句际承接", "CLAUSE_CONN:连接 ROOT:范围", 1)
    add("ROOT", "句际承接", "CLAUSE_CONN:连接 NP:范围", 2)
    add("CLAUSE_CONN", "句尾", "CLAUSE_CONN:连接 TAIL:尾串", 1)
    add("ADV", "句尾", "ADV:修饰 TAIL:尾串", 1)
    add("ROOT", "句尾", "COP:范围 TAIL:尾串", 1)
    add("ROOT", "句尾", "NEG_COP:范围 TAIL:尾串", 1)
    add("VP", "连词修饰", "CLAUSE_CONN:连接 VP:范围", 1)
    add("VP", "并列谓语", "VP:左项 CLAUSE_CONN:连接 VP:右项", 2)
    add("VP", "选择谓语", "VP:左项 ALT:标记 VP:右项", 1)
    add("S", "时间限定", "TIME:时间 S:范围")
    add("S", "话题", "NP:话题 S:述题", 5)
    add("S", "话题", "VP:话题 NEG_PAIR:述题", 4)
    add("ROOT", "否则", "ALT:标记 S:范围")
    add("ROOT", "否则", "ALT:标记 BODY:范围", 1)
    add("ANT", "条件前件", "IF:标记 BODY:条件")
    add("ANT", "条件前件", "IF:标记 ROOT:条件")
    add("BODY", "极性问", "BODY:范围 QEND:疑问尾")
    add("ROOT", "承接", "DISCOURSE:标记 BODY:范围", 1)
    add("TAIL", "尾串", "TAIL:前 TAIL:后")
    add("ROOT", "句尾", "BODY:范围 TAIL:尾串")
    return rules


RULES = _grammar()
# Promotions are views of the same node, never epsilon productions.
VIEWS = {
    "V": ("H", "VP", "BODY"),
    "POTENTIAL": ("VP", "BODY"),
    "NEG_POT": ("VP", "BODY"),
    "NEG_VP": ("VP", "BODY"),
    "NEG_PAIR": ("VP", "BODY"),
    "DITRANS_POST": ("VP", "BODY"),
    "H": ("VP", "BODY"),
    "OP": ("VP", "BODY"),
    "VP": ("BODY",),
    "S": ("BODY",),
    "N": ("NP",),
    "PRO": ("NP",),
    "ADJ": ("VP", "BODY"),
}
POS = {
    "POSTVERBAL": "POSTVERBAL",
    "SFX_DIM": "SUFFIX",
    "SFX_HUMAN": "SFX_HUMAN",
    "INTERJ": "ROOT",
    "CONFIRM": "CONFIRM",
    "DISCOURSE": "DISCOURSE",
    "DISC": "DISCOURSE",
    "N": "N",
    "N_STD": "N",
    "N_LOC": "N",
    "N_STAGE": "N",
    "LOC": "N",
    "PRON_LOC": "NP",
    "PRON_WH": "NP",
    "PRON_INTERROG": "NP",
    "PRON_MANNER": "NP",
    "QUANT": "NP",
    "NUM_APPROX": "Q",
    "SFX_GENDER": "SFX_HUMAN",
    "V_COP_Q": "COP_Q",
    "V": "V",
    "V_NEG": "V",
    "V_SIM": "V",
    "V_COP_NEG": "NEG_COP",
    "ADJ": "ADJ",
    "NUM": "NUM",
    "CLF": "CL",
    "CLF_V": "CL",
    "DEM_CLF": "DEM",
    "DEM": "DEM",
    "NEG_PROHIB": "PROHIB",
    "V_MOD": "MOD",
    "V_MOD_NEG": "NEG_MOD",
    "V_MOD_COND": "EVAL_VP",
    "CONJ": "CLAUSE_CONN",
    "CONJ_COND": "IF",
    "CONJ_ADVERS": "CLAUSE_CONN",
    "CONJ_CAUSE": "CLAUSE_CONN",
    "CONJ_RHET": "CLAUSE_CONN",
    "PREP_FOCUS": "FOCUS_PREP",
    "PREP_SIM": "PREP",
    "PREP_EXCL": "PREP",
    "V_COP": "COP",
    "V_EXIST": "EXIST",
    "ADV_POST": "POST",
    "V_CAUS": "CAUSE",
    "P_DAT": "DAT",
    "P_PASS": "PASS",
    "P_COMP": "BI",
    "COMP_RES": "RES",
    "COMP_DIR": "DIR",
    "SFP": "TAIL",
    "PART_GE": "GE",
    "PART_POT": "DE",
    "PREP": "PREP",
    "LOC_MK": "LOC",
    "P_DISP": "DISP",
}


def categories(r: MorphemeReading):
    """Return (category, preference cost), keeping uncertain inferences visible."""
    pos, f = r.pos, r.features
    if f.get("FORBIDDEN") or r.provenance.startswith("oov"):
        return
    if pos == "PRON":
        if f.get("TYPE") == "REFL":
            yield "SELF", 0
        if f.get("CASE") != "GEN":
            yield "PRO", 0
        if f.get("CASE") not in ("NOM_ACC", "NOM"):
            yield "GEN", 0
    elif pos == "ASP":
        yield (
            {
                "PERF": "PERF",
                "EXP": "EXP",
                "COMPLETIVE": "END",
                "EXHAUSTIVE": "EXHAUST",
                "DELIM": "TRY",
            }.get(f.get("ASPECT"), "DUR"),
            0,
        )
        if f.get("ASPECT") == "PERF":
            yield "URGE", 0
    elif pos == "NEG":
        yield ("NOTYET" if f.get("POLARITY") == "NEG_UNREALIZED" else "NEG"), 0
    elif pos == "N_TIME":
        yield "TIME", 0
        yield "NP", 2
    elif pos == "ADV_ADD":
        yield "ADD", 0
    elif pos == "CONJ_ALT" and (
        f.get("REL") == "ALTERNATIVE" or f.get("Q_TYPE") == "ALTERNATIVE"
    ):
        yield "ALT", 0
        yield "CLAUSE_CONN", 1
    elif pos == "CONJ_ALT" and f.get("REL") == "OTHERWISE":
        yield "CLAUSE_CONN", 0
    elif pos == "ADV_DEG":
        yield "DEG", 0
    elif pos.startswith("ADV") and pos != "ADV_POST":
        yield "ADV", 0
    elif pos == "P_COMP" and f.get("COMP_TYPE") == "DIFF":
        yield "THAN", 0
    elif pos in POS:
        yield POS[pos], 0
        if pos == "PRON_WH":
            yield "WH", 0
            yield "DEM", 1
            if r.surface == "几多":
                yield "NUM", 0
        if pos in ("DEM", "DEM_CLF") and not f.get("UNIVERSAL"):
            yield "NP", 2
        if pos == "PRON_INTERROG":
            yield "WH", 0
            yield "DEM", 0
        if pos == "PRON_MANNER":
            yield "ADV", 1
        if pos == "CONJ":
            yield "AND", 1
        if pos == "INTERJ":
            yield "INTERJ", 0
        if pos == "V_MOD" and r.surface == "爱":
            yield "V", 1
        if pos == "DEM" and f.get("UNIVERSAL"):
            yield "EVERY", 0
    if pos == "WORD_STD":
        yield "N", 2
    if pos == "OPEN":
        yield "N", 1
        yield "ADJ", 2
        yield "V", 3
    if pos == "V" and r.surface in (
        "可以", "能够", "应该", "必须", "需要", "愿意", "敢", "肯", "能", "会",
    ):
        yield "MOD", 0
    if pos == "V" and r.surface in (
        "讲", "说", "知", "知道", "惗", "想", "希望", "觉得", "认为", "相信",
        "认可", "发现", "记得", "忘记", "担心", "害怕", "怕", "念", "听", "看",
        "问", "答", "承认", "否认", "同意", "反对", "决定", "打算", "表示", "证明",
    ):
        yield "V_COMP", 0
    if pos == "V_COP" and f.get("FOCUS"):
        yield "FOCUS_COP", 0
    if f.get("FOCUS") == "THEN_JUST":
        yield "THEN", 0
    if f.get("URGE"):
        yield "URGE", 0
    if f.get("MODALITY") == "ABILITY_PERM":
        yield "ABILITY", 0
    if f.get("WH_KIND") == "MANNER":
        yield "WH_MANNER", 0
    if f.get("CAN_FINAL_Q"):
        yield "QEND", 0
    if f.get("ROLE") == "COMITATIVE_CONJ":
        yield "AND", 0
    if f.get("GIVE"):
        yield "GIVE", 0
    if pos == "P_CAUS_PASS":
        yield "BUN", 0
    if f.get("VO_VERB"):
        yield "NP", 0
    if pos == "V_EXIST":
        yield "V", 0
    if pos == "LOC_MK":
        yield "NP", 1
    if pos == "CLF":
        yield "N", 4
    if pos == "LEX_CHAR":
        yield "N", 5
    if pos == "CONJ_TIME" and f.get("REL") == "TEMPORAL_WAIT":
        yield "CAUSE", 2


class BudgetExceeded(Exception):
    pass


class Chart:
    """Sparse bottom-up chart keyed by Unicode offsets and category."""

    def __init__(self, text, beam, budget, *, trace=False):
        self.text = text
        self.cells = defaultdict(lambda: defaultdict(dict))
        self.beam = beam
        self.remaining = budget
        self.pruned = False
        self.trace = trace
        self.diagnostics = (
            {
                "seed": {"cohorts": [], "lex_edges": [], "splits": []},
                "fill": {"applied": [], "rejected": []},
                "put": {"pruned": [], "deduped": 0},
                "roots": None,
            }
            if trace
            else None
        )

    def step(self):
        self.remaining -= 1
        if self.remaining < 0:
            raise BudgetExceeded

    def put(self, cat, node):
        for c in (cat, *VIEWS.get(cat, ())):
            choices = self.cells[node.start][c].setdefault(node.end, [])
            if any(
                n.op == node.op
                and n.args == node.args
                and n.sense == node.sense
                and n.open_slots == node.open_slots
                and n.cost <= node.cost
                for n in choices
            ):
                if self.trace:
                    self.diagnostics["put"]["deduped"] += 1
                continue
            choices[:] = [
                n
                for n in choices
                if n.op != node.op
                or n.args != node.args
                or n.sense != node.sense
                or n.open_slots != node.open_slots
            ]
            if len(choices) == self.beam and choices[-1].cost <= node.cost:
                self.pruned = True
                if self.trace:
                    self.diagnostics["put"]["pruned"].append(
                        {
                            "span": [node.start, node.end],
                            "cat": c,
                            "dropped_op": node.op,
                            "dropped_cost": node.cost,
                            "kept_max_cost": choices[-1].cost,
                            "beam": self.beam,
                            "reason": "beam_full_incoming",
                        }
                    )
                continue
            if node not in choices:
                choices.append(node)
                choices.sort(key=lambda n: n.cost)
                if len(choices) > self.beam:
                    evicted = choices.pop()
                    self.pruned = True
                    if self.trace:
                        self.diagnostics["put"]["pruned"].append(
                            {
                                "span": [evicted.start, evicted.end],
                                "cat": c,
                                "dropped_op": evicted.op,
                                "dropped_cost": evicted.cost,
                                "kept_max_cost": choices[-1].cost,
                                "beam": self.beam,
                                "reason": "beam_evicted",
                            }
                        )

    def lex(self, start, reading, cost, *, origin="cohort"):
        end = start + len(reading.surface)
        senses = VALENCY_SENSES.get(reading.surface, ())
        for cat, penalty in categories(reading):
            matched_sense = next((s for s in senses if s.category == cat), None)
            sense_id = matched_sense.sense_id if matched_sense else ""
            open_slots = matched_sense.open_slot_names() if matched_sense else ()
            if self.trace:
                self.diagnostics["seed"]["lex_edges"].append(
                    {
                        "span": [start, end],
                        "surface": reading.surface,
                        "cat": cat,
                        "pos": reading.pos,
                        "pinyin": reading.pinyin,
                        "gloss": reading.gloss,
                        "source": reading.provenance,
                        "sense": sense_id,
                        "base_cost": cost,
                        "category_penalty": penalty,
                        "total_cost": cost + penalty,
                        "origin": origin,
                    }
                )
            self.put(
                cat,
                Node(
                    cat,
                    start,
                    end,
                    cost + penalty,
                    source=reading.provenance,
                    internal=reading.features.get("INTERNAL") or (),
                    sense=sense_id,
                    open_slots=open_slots,
                ),
            )

    def valency_frames(self, surface, start, cost=0, *, origin="valency"):
        """Seed specialized valency categories (e.g. V_SPEECH, V_MARRY) without duplicating V."""
        end = start + len(surface)
        for s in VALENCY_SENSES.get(surface, ()):
            if s.category in ("V", "GIVE", "DAT", "BUN"):
                continue
            total = cost + s.preference_cost
            if self.trace:
                self.diagnostics["seed"]["lex_edges"].append(
                    {
                        "span": [start, end],
                        "surface": surface,
                        "cat": s.category,
                        "pos": s.pos,
                        "pinyin": s.pinyin,
                        "gloss": s.frame_kind,
                        "source": s.evidence,
                        "sense": s.sense_id,
                        "base_cost": cost,
                        "category_penalty": s.preference_cost,
                        "total_cost": total,
                        "origin": origin,
                    }
                )
            self.put(
                s.category,
                Node(
                    s.category,
                    start,
                    end,
                    total,
                    source=s.evidence,
                    sense=s.sense_id,
                    open_slots=s.open_slot_names(),
                ),
            )

    def frames(self, surface, start, cost=0, *, origin="frame"):
        for cat, ref in RECURSIVE_FRAMES.get(surface, ()):
            if self.trace:
                self.diagnostics["seed"]["lex_edges"].append(
                    {
                        "span": [start, start + len(surface)],
                        "surface": surface,
                        "cat": cat,
                        "pos": cat,
                        "pinyin": "",
                        "gloss": "",
                        "source": ref,
                        "base_cost": cost,
                        "category_penalty": 0,
                        "total_cost": cost,
                        "origin": origin,
                    }
                )
            self.put(cat, Node(cat, start, start + len(surface), cost, source=ref))

    def seed(self, clause, lexicon, pivots, conditional, *, skip_start=None):
        cohorts = clause.cohorts
        for idx, c in enumerate(cohorts):
            if skip_start is not None and c.start < skip_start:
                continue
            if c.surface == "/":
                self.put("SLASH", Node("SLASH", c.start, c.end, source="slash_variant"))
                continue
            if c.surface in ("「", "『", "“"):
                self.put("QUOTE_L", Node("QUOTE_L", c.start, c.end, source="quote_open"))
                continue
            if c.surface in ("」", "』", "”"):
                self.put("QUOTE_R", Node("QUOTE_R", c.start, c.end, source="quote_close"))
                continue
            if c.surface == "…":
                self.put("ELLIPSIS_CHAR", Node("ELLIPSIS_CHAR", c.start, c.end, source="ellipsis"))
                continue
            if c.surface == "……":
                self.put("ELLIPSIS", Node("ELLIPSIS", c.start, c.end, source="ellipsis"))
                continue
            if (
                idx + 1 < len(cohorts)
                and len(c.surface) == 1
                and cohorts[idx + 1].surface == c.surface
                and cohorts[idx + 1].start == c.end
            ):
                self.put(
                    "REDUPL",
                    Node("REDUPL", c.start, cohorts[idx + 1].end, source="redupl_aa"),
                )
            if any(r.features.get("FORBIDDEN") for r in c.readings):
                if self.trace:
                    self.diagnostics["seed"]["cohorts"].append(
                        {
                            "span": [c.start, c.end],
                            "surface": c.surface,
                            "readings": [
                                {
                                    "pos": r.pos,
                                    "pinyin": r.pinyin,
                                    "gloss": r.gloss,
                                    "source": r.provenance,
                                }
                                for r in c.readings
                            ],
                            "skipped_reason": "forbidden_reading",
                        }
                    )
                continue
            if self.trace:
                self.diagnostics["seed"]["cohorts"].append(
                    {
                        "span": [c.start, c.end],
                        "surface": c.surface,
                        "readings": [
                            {
                                "pos": r.pos,
                                "pinyin": r.pinyin,
                                "gloss": r.gloss,
                                "source": r.provenance,
                            }
                            for r in c.readings
                        ],
                        "skipped_reason": None,
                    }
                )
            if conditional and c.start == clause.start_offset:
                if self.trace:
                    self.diagnostics["seed"]["lex_edges"].append(
                        {
                            "span": [c.start, c.end],
                            "surface": c.surface,
                            "cat": "IF",
                            "pos": "IF",
                            "pinyin": "",
                            "gloss": "",
                            "source": "§17.1",
                            "base_cost": 0,
                            "category_penalty": 0,
                            "total_cost": 0,
                            "origin": "conditional",
                        }
                    )
                self.put("IF", Node("IF", c.start, c.end, source="§17.1"))
            self.frames(c.surface, c.start)
            self.valency_frames(c.surface, c.start)
            original = lexicon.get(c.surface, ())
            is_verified_lex_verb = (
                len(c.surface) >= 2
                and any(
                    x.pos == "V" and x.confidence >= 0.70 and x.provenance != "oov_char"
                    for x in original
                )
            )
            for i, r in enumerate(c.readings):
                penalty = min(i, 2)
                if r.pos == "V" and any(x.pos == "NUM" for x in original):
                    penalty += 5
                if (
                    r.pos == "V"
                    and not is_verified_lex_verb
                    and any(
                        x.pos == "PART_POT" for x in lexicon.get(c.surface[1:], ())
                    )
                ):
                    penalty += 2
                if r.pos == "V" and r.features.get("CN_FREQ"):
                    penalty += 2
                # LEXICAL_OPEN penalty (+3) only applies to fused V+开 paper_dict entries
                # (e.g. 行开), NOT to honest OPEN-class words which already pay their
                # category cost in categories().
                if r.pos != "OPEN" and r.features.get("LEXICAL_OPEN"):
                    penalty += 3
                if (
                    r.pos == "V"
                    and r.provenance == "paper_dict"
                    and len(c.surface) == 2
                    and any(x.pos == "ADV_FOCUS" for x in lexicon.get(c.surface[:1], ()))
                    and any(x.pos in ("V", "V_EXIST") for x in lexicon.get(c.surface[1:], ()))
                ):
                    penalty += 2
                self.lex(c.start, r, penalty, origin="cohort")
            # Local reductions may already have chosen the dative reading.
            # Reopen competing frames without mutating the diagnostic stream.
            for r in original:
                if (
                    r.pos
                    in (
                        "P_DAT",
                        "P_CAUS_PASS",
                        "CLF_V",
                        "NUM",
                        "P_COMP",
                        "ADV_CERT",
                        "Q_TAIL",
                        "CONJ_ALT",
                        "ADV_ADD",
                        "DISCOURSE",
                        "CONFIRM",
                    )
                    or r.features.get("GIVE")
                    or r.features.get("FIXED")
                    or (r.pos == "SFP" and c.end == clause.cohorts[-1].end)
                    or (r.pos == "PART_GE" and c.end < clause.cohorts[-1].end)
                    or (
                        r.pos == "CLF"
                        and idx > 0
                        and any(x.pos == "ASP" for x in cohorts[idx - 1].readings)
                    )
                ):
                    self.lex(c.start, r, 0, origin="reopen")
                elif r.pos == "V_MOD" and not any(x.pos == "V_MOD" for x in c.readings):
                    # Reopen modal reading at penalty 3 so CG-selected passive (cost 2)
                    # is never overridden, while non-passive modal clauses (e.g. 着等尔) still parse.
                    self.lex(c.start, r, 3, origin="reopen_modal")
            if c.surface in pivots and not c.has_pos("V_CAUS"):
                if self.trace:
                    self.diagnostics["seed"]["lex_edges"].append(
                        {
                            "span": [c.start, c.end],
                            "surface": c.surface,
                            "cat": "PIVOT",
                            "pos": "PIVOT",
                            "pinyin": "",
                            "gloss": "",
                            "source": "pivotal_frame",
                            "base_cost": 1,
                            "category_penalty": 0,
                            "total_cost": 1,
                            "origin": "pivot",
                        }
                    )
                self.put(
                    "PIVOT", Node("PIVOT", c.start, c.end, 1, source="pivotal_frame")
                )
            # Reconsider a fused edge only when both parts have lexical
            # evidence and a grammatical boundary is available.
            for cut in range(c.start + 1, c.end):
                left_text = self.text[c.start : cut]
                right_text = self.text[cut : c.end]
                left = lexicon.get(left_text, ())
                right = lexicon.get(right_text, ())
                if any(r.pos == "POSTVERBAL" for r in original):
                    if self.trace:
                        self.diagnostics["seed"]["splits"].append(
                            {
                                "span": [c.start, c.end],
                                "cut": cut,
                                "left_text": left_text,
                                "right_text": right_text,
                                "accepted": False,
                                "reason": "postverbal_guard",
                                "split_cost": None,
                            }
                        )
                    break
                if not (left and right):
                    if self.trace:
                        self.diagnostics["seed"]["splits"].append(
                            {
                                "span": [c.start, c.end],
                                "cut": cut,
                                "left_text": left_text,
                                "right_text": right_text,
                                "accepted": False,
                                "reason": "missing_lexicon",
                                "split_cost": None,
                            }
                        )
                    continue
                if any(r.pos in ("PRON", "NEG", "SFP", "LOC_MK") for r in original):
                    if self.trace:
                        self.diagnostics["seed"]["splits"].append(
                            {
                                "span": [c.start, c.end],
                                "cut": cut,
                                "left_text": left_text,
                                "right_text": right_text,
                                "accepted": False,
                                "reason": "protected_pos",
                                "split_cost": None,
                            }
                        )
                    continue
                verb_object = any(r.pos == "V" for r in left) and any(
                    r.pos in ("N", "N_LOC", "N_STD", "LOC", "OPEN") for r in right
                )
                verb_verb = (
                    any(r.pos == "V" for r in left)
                    and any(r.pos == "V" for r in right)
                    and any(
                        r.provenance in ("pmi_discovered", "cn_prob_lex")
                        for r in c.readings
                    )
                )
                discourse_boundary = (
                    c.start == clause.start_offset
                    and any(r.pos == "DISCOURSE" for r in left)
                    and any(r.pos == "PRON" for r in right)
                )
                if (
                    not discourse_boundary
                    and not verb_object
                    and not verb_verb
                    and not any(
                        r.pos.startswith("ADV")
                        or r.pos
                        in (
                            "ASP",
                            "NUM",
                            "CLF",
                            "PART_POT",
                            "P_DAT",
                            "V_MOD",
                            "ADJ",
                        )
                        for r in (*left, *right)
                    )
                ):
                    if self.trace:
                        self.diagnostics["seed"]["splits"].append(
                            {
                                "span": [c.start, c.end],
                                "cut": cut,
                                "left_text": left_text,
                                "right_text": right_text,
                                "accepted": False,
                                "reason": "no_grammatical_boundary",
                                "split_cost": None,
                            }
                        )
                    continue
                boundary = (
                    any(r.pos == "ASP" for r in right)
                    or (
                        any(r.pos == "ASP" for r in left)
                        and any(r.pos == "CLF" for r in right)
                    )
                    or (
                        (
                            any(r.pos == "V_MOD" for r in left)
                            and not any(r.pos == "PART_POT" for r in left)
                            or any(
                                cat == "MOD"
                                for cat, _ in RECURSIVE_FRAMES.get(left_text, ())
                            )
                        )
                        and any(r.pos == "V" for r in right)
                    )
                    or (
                        any(r.pos == "V_EXIST" for r in left)
                        and any(r.pos == "NUM" for r in right)
                    )
                    or (
                        not is_verified_lex_verb
                        and any(r.pos == "PART_POT" for r in right)
                    )
                    or (
                        any(r.pos == "V" for r in left)
                        and any(r.pos == "P_DAT" for r in right)
                    )
                    or (
                        any(
                            cat == "ONCE"
                            for cat, _ in RECURSIVE_FRAMES.get(left_text, ())
                        )
                        and any(r.pos == "V" for r in right)
                    )
                    or (
                        any(r.pos == "ADV_FOCUS" for r in left)
                        and any(r.pos in ("V", "V_EXIST") for r in right)
                    )
                )
                # Non-grammatical splits must cost strictly more than keeping an intact
                # OPEN word (N:+1, V/ADJ:+2), so intact words are never shredded into
                # accidental 1+1 char parses unless needed as a fallback.
                split_cost = 0 if boundary or discourse_boundary else 3
                if self.trace:
                    self.diagnostics["seed"]["splits"].append(
                        {
                            "span": [c.start, c.end],
                            "cut": cut,
                            "left_text": left_text,
                            "right_text": right_text,
                            "accepted": True,
                            "reason": "grammatical_boundary",
                            "split_cost": split_cost,
                        }
                    )
                self.frames(left_text, c.start, split_cost, origin="split_frame_left")
                self.frames(right_text, cut, split_cost, origin="split_frame_right")
                self.valency_frames(
                    left_text, c.start, split_cost, origin="split_valency_left"
                )
                self.valency_frames(
                    right_text, cut, split_cost, origin="split_valency_right"
                )
                for r in left:
                    self.lex(c.start, r, split_cost, origin="split_left")
                for r in right:
                    self.lex(cut, r, split_cost, origin="split_right")
                if any(r.pos == "ASP" for r in right) and any(
                    r.pos == "LEX_CHAR" for r in left
                ):
                    if self.trace:
                        self.diagnostics["seed"]["lex_edges"].append(
                            {
                                "span": [c.start, cut],
                                "surface": left_text,
                                "cat": "V",
                                "pos": "V",
                                "pinyin": "",
                                "gloss": "",
                                "source": "context_before_aspect",
                                "base_cost": 4,
                                "category_penalty": 0,
                                "total_cost": 4,
                                "origin": "context_before_aspect",
                            }
                        )
                    self.put(
                        "V", Node("V", c.start, cut, 4, source="context_before_aspect")
                    )

    def match(self, parts, start, end):
        cat, role = parts[0]
        entries = self.cells[start].get(cat, {})
        if len(parts) == 1:
            for node in entries.get(end, ()):
                self.step()
                yield ((role, node),)
            return
        for mid in tuple(entries):
            if mid > end - len(parts) + 1:
                continue
            self.step()
            for tail in self.match(parts[1:], mid, end):
                for node in entries[mid]:
                    self.step()
                    yield ((role, node), *tail)

    def fill(self, start, end):
        for width in range(2, end - start + 1):
            for i in range(start, end - width + 1):
                j = i + width
                for first in tuple(self.cells[i]):
                    for rule in RULES.get(first, ()):
                        if width < len(rule.parts):
                            continue
                        for args in self.match(rule.parts, i, j):
                            cost = rule.penalty
                            adjustments = [] if self.trace else None
                            # An aspect after a bare stem already has an OP edge.
                            if (
                                rule.op == "完成"
                                and rule.parts[0][0] == "VP"
                                and args[0][1].op != "动宾"
                            ):
                                if self.trace:
                                    self.diagnostics["fill"]["rejected"].append(
                                        {
                                            "span": [i, j],
                                            "cat": rule.category,
                                            "op": rule.op,
                                            "rule_parts": [
                                                f"{c}:{r}" for c, r in rule.parts
                                            ],
                                            "children_spans": [
                                                [role, [n.start, n.end], n.op]
                                                for role, n in args
                                            ],
                                            "reason": "redundant_vp_perf_non_vo",
                                        }
                                    )
                                continue
                            if rule.op == "授前" and args[2][1].op in ("同位", "领属"):
                                cost += 4
                                if self.trace:
                                    adjustments.append(["ditrans_pre_complex_rcpt", 4])
                            if rule.op == "数量限定" and args[1][1].op in ("选择", "并列"):
                                cost += 2
                                if self.trace:
                                    adjustments.append(["quant_over_coord_np", 2])
                            if rule.op in ("使役", "被动") and len(args) == 2:
                                p = args[0][1].end
                                args = (args[0], ("施事", Node("Ø", p, p)), args[1])
                            # Prefer wide scope for prefix operators.
                            if rule.op == "连动" and args[0][1].op in (
                                "禁止",
                                "使役",
                                "被动",
                                "情态",
                                "否定",
                            ):
                                cost += 4
                                if self.trace:
                                    adjustments.append(["serial_prefix_scope", 4])
                            if (
                                rule.op == "结果"
                                and args[0][1].source == "grammar_18ch"
                            ):
                                cost += 3
                                if self.trace:
                                    adjustments.append(["result_from_grammar_18ch", 3])
                            if (
                                rule.op == "结果"
                                and args[1][1].op == "ADJ"
                                and (args[0][1].end - args[0][1].start) >= 2
                                and (args[1][1].end - args[1][1].start) >= 2
                            ):
                                cost += 4
                                if self.trace:
                                    adjustments.append(["disyllabic_resultative", 4])
                            if rule.op == "给付目的":
                                # Prefer transfer+purpose when the matrix verb has a lexical transfer valency.
                                ditrans_head = dict(args[0][1].args).get("谓核")
                                if ditrans_head and ditrans_head.sense in _TRANSFER_SENSE_IDS:
                                    cost -= 3
                                    if self.trace:
                                        adjustments.append(["transfer_valency_satisfied", -3])
                            node = combine(rule.op, args, cost)
                            if self.trace:
                                self.diagnostics["fill"]["applied"].append(
                                    {
                                        "span": [i, j],
                                        "cat": rule.category,
                                        "op": rule.op,
                                        "rule_parts": [
                                            f"{c}:{r}" for c, r in rule.parts
                                        ],
                                        "children_spans": [
                                            [role, [n.start, n.end], n.op, n.cost]
                                            for role, n in args
                                        ],
                                        "base_penalty": rule.penalty,
                                        "adjustments": adjustments,
                                        "children_cost": sum(
                                            n.cost for _, n in args
                                        ),
                                        "total_cost": node.cost,
                                    }
                                )
                            self.put(rule.category, node)

    def roots(self, start, end, context, conditional):
        cells = self.cells[start]

        def get(cat):
            return cells.get(cat, {}).get(end, ())

        roots = [*get("ROOT"), *get("AFFIRM"), *get("BODY")]
        branch = "default"
        all_candidates = None
        if context == "directive" and get("V"):
            verb = get("V")[0]
            selected = [combine("祈使", (("事件", verb),))]
            branch = "directive_verb"
            all_candidates = selected
        elif conditional and get("ANT"):
            selected = list(get("ANT"))
            branch = "conditional_ant"
            all_candidates = selected
        else:
            commands = list(get("ACT"))
            if context == "directive" and commands:
                selected = commands
                branch = "directive_act"
                all_candidates = selected
            else:
                if context != "statement":
                    roots = commands + roots
                if not roots:
                    roots = [*get("COP"), *get("NEG_COP"), *get("TAIL")]
                all_candidates = sorted(roots, key=lambda n: n.cost)
                selected = all_candidates[: self.beam]
        if self.trace:
            self.diagnostics["roots"] = {
                "span": [start, end],
                "context": context,
                "conditional": conditional,
                "raw_counts": {
                    cat: len(get(cat))
                    for cat in ("ROOT", "AFFIRM", "BODY", "ACT", "ANT", "V")
                },
                "selected_branch": branch,
                "selected": [
                    {
                        "op": n.op,
                        "span": [n.start, n.end],
                        "cost": n.cost,
                        "expression": project(n, self.text),
                    }
                    for n in selected
                ],
                "dropped_by_beam": [
                    {
                        "op": n.op,
                        "span": [n.start, n.end],
                        "cost": n.cost,
                        "expression": project(n, self.text),
                    }
                    for n in all_candidates[len(selected) :]
                ],
            }
        return selected

    def fragments(self):
        # Only expose reduced spans, never upgrade a bag of words to a tree.
        found = []
        for cells in self.cells.values():
            for cat in ("ROOT", "BODY", "NP"):
                for choices in cells.get(cat, {}).values():
                    if choices[0].args:
                        found.append(choices[0])
        selected = []
        for node in sorted(found, key=lambda n: (n.start - n.end, n.cost, n.start)):
            if all(node.start >= t.end or node.end <= t.start for t in selected):
                selected.append(node)
        return [n.json(self.text) for n in sorted(selected, key=lambda n: n.start)]


def project(node, text):
    """Normalize surface order. Never use projected text to calculate spans."""
    if not node.args:
        return text[node.start : node.end] or "Ø"
    k = node.op
    a = dict(node.args)

    def arg(key):
        return project(a[key], text)

    def call(name, *xs):
        return name + "(" + ", ".join(xs) + ")"

    if k in ("使役", "被动"):
        return call(k, arg("施事"), arg("事件"))
    if k == "祈使":
        return call(k, "听话人", arg("事件"), "催促=无标记")
    if k == "催促":
        return call("祈使", "听话人", arg("事件"), "催促=加强")
    if k == "主谓" and a["主项"].op == "DISCOURSE":
        return call("确认", call("回指", "前文"))
    if k == "承接" and "范围" in a:
        body = arg("范围")
        if a["范围"].op != "极性问" and text[node.end : node.end + 1] in ("？", "?"):
            body = call("疑问", body)
        return call(k, body)
    if k in ("确认", "强断言"):
        return call(k, arg("判断"))
    if k == "给付物前置":
        event = dict(a["事件"].args)
        return call(
            k,
            call(
                "给付",
                project(event["谓核"], text),
                project(event["受领者"], text),
                arg("物"),
            ),
            arg("范围"),
            arg("尾部"),
        )
    if k == "可能" and "量值" in a:
        q = a["量值"]
        return call(k, call(arg("谓核"), text[q.start : q.end]))
    if k == "可能" and len(a) == 2:
        return call(k, arg("谓核"))
    if k == "追加":
        return call(k, arg("范围"))
    if k == "禁止":
        return call(k, arg("事件"))
    if k in ("否定", "未然", "极性问", "条件前件"):
        return call(k, project(node.args[-1 if k != "极性问" else 0][1], text))
    if k in ("授前", "授后", "授直"):
        return call("给付", arg("谓核"), arg("受领者"), arg("物"))
    if k == "给付目的":
        return call("给付目的", arg("给付"), arg("目的"))
    if k == "信息传递":
        if "事件" in a:
            return call("信息传递", arg("谓核"), arg("受领者"), arg("事件"))
        return call("信息传递", arg("谓核"), arg("受领者"))
    if k == "婚配":
        return call("婚配", arg("谓核"), arg("婚配对象"))
    if k in ("过字比较", "比字比较", "混合比较"):
        return call("比较", arg("性质"), arg("基准"))
    if k in ("完成", "持续", "经历", "完结", "耗尽", "尝试"):
        return call(k, arg("谓核"))
    if k == "动宾":
        h = a["谓核"]
        if h.op in ("完成", "持续", "经历", "完结", "耗尽", "尝试"):
            return call(h.op, call(project(dict(h.args)["谓核"], text), arg("对象")))
        if not h.args:
            return call(arg("谓核"), arg("对象"))
    if k == "程度量化":
        return call("程度量化", arg("性质"), arg("量值"))
    if k == "方式呼应":
        return call("方式呼应", arg("前谓"), arg("前变"), arg("后变"))
    if k == "省略范围":
        return call("省略范围", arg("起项"), arg("止项"))
    if k == "引用":
        return call("引用", arg("内容"))
    if k == "连字焦点":
        return call("连字焦点", arg("焦点"), arg("范围"))
    if k == "无有":
        return call("无有", arg("对象"))
    if k == "尾串":
        return text[node.start : node.end]
    return call(k, *(project(x, text) for _, x in node.args))


_OUTER_OP_CHILD_KEY = {
    "完成": "谓核",
    "持续": "谓核",
    "经历": "谓核",
    "完结": "谓核",
    "耗尽": "谓核",
    "尝试": "谓核",
    "可能": "谓核",
    "动宾": "谓核",
    "数量补语": "谓核",
    "趋向": "谓核",
    "结果": "谓核",
    "处所后置": "谓核",
    "给付": "谓核",
    "授前": "谓核",
    "授后": "谓核",
    "授直": "谓核",
    "授续": "谓核",
    "信息传递": "谓核",
    "婚配": "谓核",
    "得补": "中心",
    "否定": "范围",
    "未然": "范围",
    "情态": "范围",
    "副词修饰": "范围",
    "时间限定": "范围",
    "后置修饰": "范围",
    "介词修饰": "范围",
    "方式": "范围",
    "追加": "范围",
    "极性问": "范围",
    "句尾": "范围",
    "承接": "范围",
    "禁止": "事件",
    "祈使": "事件",
    "催促": "事件",
    "给付目的": "给付",
}

_MODIFIER_WRAP_OPS = frozenset(
    {
        "完成",
        "持续",
        "经历",
        "完结",
        "耗尽",
        "尝试",
        "可能",
        "否定",
        "未然",
        "情态",
        "副词修饰",
        "时间限定",
        "后置修饰",
        "介词修饰",
        "方式",
        "追加",
        "极性问",
        "句尾",
        "承接",
        "禁止",
        "祈使",
        "催促",
    }
)


def _unwrap_head(n: Node) -> Node:
    cur = n
    seen = set()
    while cur.args and id(cur) not in seen:
        seen.add(id(cur))
        key = _OUTER_OP_CHILD_KEY.get(cur.op)
        if not key:
            break
        a = dict(cur.args)
        if key not in a:
            break
        cur = a[key]
    return cur


def _extract_explicit_object(n: Node) -> Node | None:
    cur = n
    seen = set()
    while cur.args and id(cur) not in seen:
        seen.add(id(cur))
        a = dict(cur.args)
        if cur.op == "动宾" and "对象" in a:
            return a["对象"]
        if cur.op in ("授前", "授后", "授直", "授续", "给付物前置") and "物" in a:
            return a["物"]
        if cur.op == "给付目的" and "给付" in a:
            cur = a["给付"]
            continue
        if cur.op in _MODIFIER_WRAP_OPS:
            key = _OUTER_OP_CHILD_KEY.get(cur.op)
            if key and key in a:
                cur = a[key]
                continue
        break
    return None


def build_events_and_references(node: Node, text: str = ""):
    """Valency- and control-driven event projection and span references.

    Binds explicit arguments first, then local control and valency-licensed
    inferred object sharing. Never overwrites explicit arguments, never creates
    cyclic references, and never crosses independent discourse units or choices.
    """
    edges: list[dict] = []
    seen_edges: set[tuple] = set()
    events_by_pred: dict[tuple[int, int], EventFrame] = {}

    def add_edge(
        role: str,
        source: tuple[int, int],
        target: tuple[int, int],
        *,
        implicit: bool | None = None,
        inferred: bool = False,
    ) -> None:
        if source == target:
            return
        key = (role, source, target)
        if key in seen_edges:
            return
        seen_edges.add(key)
        edge = {
            "role": role,
            "target": [target[0], target[1]],
            "source": [source[0], source[1]],
        }
        if implicit is not None:
            edge["implicit"] = implicit
        if inferred:
            edge["inferred"] = True
        edges.append(edge)

    def get_event(
        head: Node,
        scope_path: tuple[str, ...],
        frame_kind: str = "",
    ) -> EventFrame:
        sp = (head.start, head.end)
        ev = events_by_pred.get(sp)
        if ev is None:
            sense_obj = _SENSE_BY_ID.get(head.sense)
            fk = frame_kind or (sense_obj.frame_kind if sense_obj else "action")
            open_slots = list(head.open_slots) if head.open_slots else (
                list(sense_obj.open_slot_names()) if sense_obj else []
            )
            ev = EventFrame(
                predicate_span=sp,
                sense_id=head.sense or head.op,
                frame_kind=fk,
                scope_path=scope_path,
                open_slots=open_slots,
            )
            events_by_pred[sp] = ev
        elif len(scope_path) > len(ev.scope_path):
            ev.scope_path = scope_path
        return ev

    def try_share_object(prev_obj: Node | None, target_event: Node, controller: Node | None, path: tuple[str, ...]) -> None:
        if prev_obj is None:
            return
        if _extract_explicit_object(target_event) is not None:
            return
        head = _unwrap_head(target_event)
        if head.sense not in _SHAREABLE_OBJ_SENSE_IDS:
            return
        if prev_obj.end > target_event.start:
            return
        if controller is not None and (prev_obj.start, prev_obj.end) == (controller.start, controller.end):
            return
        add_edge(
            "对象",
            (prev_obj.start, prev_obj.end),
            (target_event.start, target_event.end),
            inferred=True,
        )
        ev = get_event(head, path)
        ev.bind(
            "对象",
            (prev_obj.start, prev_obj.end),
            realization="explicit",
            certainty="inferred",
            scope_path=path,
        )

    def visit(n: Node, subject: Node | None = None, path: tuple[str, ...] = ()) -> None:
        if not n.args:
            return
        a = dict(n.args)
        next_path = (*path, n.op)

        # Isolate alternatives, coordinations, and slash variants completely.
        if n.op in ("选择", "并列", "异文"):
            for _, child in n.args:
                visit(child, None, next_path)
            return

        # For `话语`, isolate across sentence-final boundaries (`。？！?!\n/`),
        # while allowing revocable inferred topic-subject recovery for subjectless
        # comma-separated clauses within the same sentence.
        if n.op == "话语":
            topic_subj: Node | None = None
            prev_child: Node | None = None
            for _, child in n.args:
                if prev_child is not None and text:
                    sep = text[prev_child.end : child.start]
                    if any(ch in sep for ch in "。？！?!\n/"):
                        topic_subj = None
                child_subj: Node | None = None
                core_child = child
                while core_child.op == "句尾" and core_child.args:
                    nxt = dict(core_child.args).get("范围")
                    if nxt is None or nxt is core_child:
                        break
                    core_child = nxt
                if core_child.op == "主谓":
                    ca = dict(core_child.args)
                    topic_subj = ca.get("主项")
                elif (
                    topic_subj is not None
                    and topic_subj.end <= child.start
                    and core_child.op not in ("主谓", "话题", "并列", "选择", "异文", "话语")
                    and core_child.args
                ):
                    c_head = _unwrap_head(core_child)
                    if c_head is not None and c_head.op not in ("NP", "PRO", "N", "TIME", "LOC"):
                        child_subj = topic_subj
                        add_edge(
                            "主项",
                            (topic_subj.start, topic_subj.end),
                            (core_child.start, core_child.end),
                            inferred=True,
                        )
                        c_ev = get_event(c_head, next_path)
                        c_ev.bind(
                            "主项",
                            (topic_subj.start, topic_subj.end),
                            realization="topic",
                            certainty="inferred",
                            scope_path=next_path,
                        )
                visit(child, child_subj, next_path)
                prev_child = child
            return

        # 0. Correlative wh-manner binding (each variant binds its own pair)
        if n.op == "方式呼应":
            v1, v2 = a["前变"], a["后变"]
            add_edge("呼应", (v1.start, v1.end), (v2.start, v2.end))

        # 1. Information transfer: V_SPEECH + DAT + NP(受领者) [+ VP(事件)]
        if n.op == "信息传递":
            head = _unwrap_head(a["谓核"])
            rcpt = a["受领者"]
            ev = get_event(head, next_path, frame_kind="info_transfer")
            if subject is not None:
                ev.bind("信息来源", (subject.start, subject.end), scope_path=next_path)
            ev.bind("信息受领者", (rcpt.start, rcpt.end), scope_path=next_path)
            if "事件" in a:
                sub_ev = a["事件"]
                add_edge(
                    "主项",
                    (rcpt.start, rcpt.end),
                    (sub_ev.start, sub_ev.end),
                    implicit=rcpt.start == rcpt.end,
                )
                sub_head = _unwrap_head(sub_ev)
                sub_frame = get_event(sub_head, next_path)
                sub_frame.bind("施事", (rcpt.start, rcpt.end), scope_path=next_path)

        # 2. Marriage frame: V_MARRY + DAT + NP(婚配对象) — no transferred theme!
        if n.op == "婚配":
            head = _unwrap_head(a["谓核"])
            partner = a["婚配对象"]
            ev = get_event(head, next_path, frame_kind="marriage")
            if subject is not None:
                ev.bind("施事", (subject.start, subject.end), scope_path=next_path)
            ev.bind("婚配对象", (partner.start, partner.end), scope_path=next_path)

        # 3. Transfer + Purpose: DITRANS_POST(给付) + VP(目的)
        if n.op == "给付目的":
            give_node = a["给付"]
            purpose = a["目的"]
            ga = dict(give_node.args)
            rcpt = ga.get("受领者")
            theme = ga.get("物")
            if rcpt is not None:
                add_edge(
                    "主项",
                    (rcpt.start, rcpt.end),
                    (purpose.start, purpose.end),
                    implicit=rcpt.start == rcpt.end,
                )
                p_head = _unwrap_head(purpose)
                p_ev = get_event(p_head, next_path)
                p_ev.bind("施事", (rcpt.start, rcpt.end), scope_path=next_path)
            try_share_object(theme, purpose, rcpt, next_path)

        # 4. Serial verb + Causative: valency-driven object sharing (replaces shape hack)
        if n.op == "连动" and a["后项"].op == "使役":
            later = dict(a["后项"].args)
            if later["标记"].op == "BUN":
                prev_obj = _extract_explicit_object(a["前项"])
                try_share_object(prev_obj, later["事件"], later.get("施事"), (*next_path, "使役"))

        # 5. Fronted theme transfer
        if n.op == "给付物前置":
            theme, event = a["物"], a["事件"]
            add_edge("物", (theme.start, theme.end), (event.start, event.end))
            ev_args = dict(event.args)
            head = _unwrap_head(ev_args["谓核"])
            ev = get_event(head, (*next_path, event.op), frame_kind="transfer")
            ev.bind("物", (theme.start, theme.end), scope_path=(*next_path, event.op))
            if "受领者" in ev_args:
                rcpt = ev_args["受领者"]
                ev.bind("受领者", (rcpt.start, rcpt.end), scope_path=(*next_path, event.op))

        # 6. Standard ditransitive / giving events
        if n.op in ("授前", "授后", "授直", "授续"):
            head = _unwrap_head(a["谓核"])
            ev = get_event(head, next_path, frame_kind="transfer")
            if subject is not None:
                ev.bind("给付者", (subject.start, subject.end), scope_path=next_path)
            if "受领者" in a:
                ev.bind("受领者", (a["受领者"].start, a["受领者"].end), scope_path=next_path)
            if "物" in a:
                ev.bind("物", (a["物"].start, a["物"].end), scope_path=next_path)

        if n.op == "主谓":
            subject = a["主项"]

        for role, child in n.args:
            controller = subject
            if role in ("事件", "后谓"):
                if n.op in ("使役", "被动", "授续", "兼语", "存现兼语"):
                    controller = a.get("施事") or a.get("枢纽") or a.get("受领者")
                    if controller is not None:
                        add_edge(
                            "主项",
                            (controller.start, controller.end),
                            (child.start, child.end),
                            implicit=controller.start == controller.end,
                        )
                        c_head = _unwrap_head(child)
                        c_ev = get_event(c_head, next_path)
                        c_ev.bind(
                            "主项",
                            (controller.start, controller.end),
                            realization="implicit" if controller.start == controller.end else "explicit",
                            scope_path=next_path,
                        )
                if n.op in ("被动", "处置"):
                    patient = a.get("受事") or subject
                    if patient is not None:
                        add_edge(
                            "受事",
                            (patient.start, patient.end),
                            (child.start, child.end),
                        )
                        c_head = _unwrap_head(child)
                        c_ev = get_event(c_head, next_path)
                        c_ev.bind("受事", (patient.start, patient.end), scope_path=next_path)
            if role in ("主项", "对象", "施事", "受事", "枢纽", "受领者", "物", "婚配对象"):
                controller = None
            visit(child, controller, next_path)

    visit(node)
    events = [ev.to_dict(text) for _, ev in sorted(events_by_pred.items())]
    return events, edges


def references(node):
    """Span references for controller/argument sharing; no duplicate leaves."""
    _, edges = build_events_and_references(node)
    return edges


def _candidate(n, text):
    events, refs = build_events_and_references(n, text)
    return {
        "tree": n.json(text),
        "expression": project(n, text),
        "cost": n.cost,
        "references": refs,
        "events": events,
    }


def _inject_enum_subject(node: Node, prefix_items: list[Node]) -> Node | None:
    """Attach `、` enumerated NP items onto the subject of a following `主谓` clause."""
    if node.op == "主谓":
        a = dict(node.args)
        enum_nodes = [*prefix_items, a["主项"]]
        enum_subj = combine(
            "列举", [(f"项{k}", item) for k, item in enumerate(enum_nodes, 1)]
        )
        return combine("主谓", (("主项", enum_subj), ("谓项", a["谓项"])))
    if node.op == "句尾":
        a = dict(node.args)
        inner = _inject_enum_subject(a["范围"], prefix_items)
        if inner is not None:
            return combine("句尾", (("范围", inner), ("尾串", a["尾串"])))
    return None


def parse(
    result: AnalysisResult,
    lexicon,
    pivots,
    *,
    context="auto",
    beam=4,
    max_chars=64,
    budget=60000,
    trace=False,
):
    """Bound work per clause. Partial results never receive a document root."""
    if context not in ("auto", "directive", "statement") or not 1 <= beam <= 16:
        raise ValueError("expected auto/directive/statement and beam in 1..16")
    text = result.raw_text
    clauses = []
    roots = []
    conditions = set()
    slash_variants = set()
    enum_clauses = {}  # index -> "NP" | "NUM" | "NP_TAIL"
    paused_time_clauses = set()
    paused_conn_clauses = set()
    paused_adv_clauses = set()
    paused_topic_clauses = set()
    for link in result.clause_links:
        if link["relation"] != "CONDITIONAL":
            continue
        i = link["from_clause"] - 1
        first, second = result.clauses[i : i + 2]
        gap = text[first.start_offset + len(first.raw_text) : second.start_offset]
        if (
            first.raw_text.startswith(link["markers"][0])
            and not first.raw_text.endswith(("！", "？", "!", "?"))
            and re.fullmatch(r"[，,]\s*", gap)
        ):
            conditions.add(i)
    for index, c in enumerate(result.clauses):
        chart = Chart(text, beam, budget, trace=trace)
        start = c.start_offset
        raw = c.raw_text
        if raw.startswith("/") and index > 0:
            start += 1
            raw = raw[1:]
            slash_variants.add(index)
        end = start + len(raw.rstrip("！？!?"))
        out = {
            "span": [start, end],
            "candidates": [],
            "fragments": [],
            "status": "UNPARSED",
        }
        clauses.append(out)
        if end - start > max_chars:
            out["status"] = "RESOURCE_LIMIT"
            continue
        try:
            chart.seed(
                c,
                lexicon,
                pivots,
                index in conditions,
                skip_start=start if index in slash_variants else None,
            )
            chart.fill(start, end)
        except BudgetExceeded:
            out["status"] = "RESOURCE_LIMIT"
            continue
        mode = "statement" if raw.endswith(("？", "?")) else context
        chosen = chart.roots(start, end, mode, index in conditions)
        gap_before = (
            text[clauses[index - 1]["span"][1] : start] if index > 0 else ""
        )
        gap_after = (
            text[end : result.clauses[index + 1].start_offset]
            if index + 1 < len(result.clauses)
            else ""
        )
        # A paused discourse marker needs a following clause. Leave the pause
        # in trivia so every leaf retains its original character offsets.
        if index + 1 < len(result.clauses):
            following = result.clauses[index + 1]
            if re.fullmatch(r"[，,]\s*", gap_after) and any(
                r.features.get("SCOPE") == "ALL"
                for cohort in following.cohorts
                for r in cohort.readings
            ):
                pre = chart.cells[start].get("CONC", {}).get(end, ())
                if pre:
                    chosen = pre
            if re.fullmatch(r"[、，,]\s*", gap_after):
                markers = chart.cells[start].get("DISCOURSE", {}).get(end, ())
                if markers:
                    chosen = markers
            if not chosen and re.fullmatch(r"[，,]\s*", gap_after):
                ants = chart.cells[start].get("ANT", {}).get(end, ())
                if ants:
                    chosen = ants
            if not chosen and re.fullmatch(r"[，,]\s*", gap_after):
                conns = chart.cells[start].get("CLAUSE_CONN", {}).get(end, ())
                if conns:
                    chosen = conns
                    paused_conn_clauses.add(index)
            if not chosen and re.fullmatch(r"[，,]\s*", gap_after):
                advs = chart.cells[start].get("ADV", {}).get(end, ())
                if advs:
                    chosen = advs
                    paused_adv_clauses.add(index)
            if not chosen and re.fullmatch(r"[，,]\s*", gap_after):
                times = chart.cells[start].get("TIME", {}).get(end, ())
                if times:
                    chosen = times
                    paused_time_clauses.add(index)
        # Enumeration items separated by `、` (shared NP subjects or counting sequences).
        if not chosen and (
            re.fullmatch(r"[、]\s*", gap_after) or re.fullmatch(r"[、]\s*", gap_before)
        ):
            num_items = (
                chart.cells[start].get("NUM_RANGE", {}).get(end, ())
                or chart.cells[start].get("NUM", {}).get(end, ())
            )
            if num_items:
                chosen = num_items
                enum_clauses[index] = "NUM"
            elif re.fullmatch(r"[、]\s*", gap_after):
                np_items = chart.cells[start].get("NP", {}).get(end, ())
                if np_items:
                    chosen = np_items
                    enum_clauses[index] = "NP"
            elif re.fullmatch(r"[、]\s*", gap_before):
                np_items = chart.cells[start].get("NP", {}).get(end, ())
                if np_items:
                    chosen = np_items
                    enum_clauses[index] = "NP_TAIL"
        # Standalone paused topic NP before comma (e.g. 两只人，只高，只矮 / 一榤树，吾自家揹得上).
        if not chosen and index + 1 < len(result.clauses) and re.fullmatch(r"[，,]\s*", gap_after):
            np_topics = chart.cells[start].get("NP", {}).get(end, ())
            if np_topics:
                chosen = np_topics
                paused_topic_clauses.add(index)
        out["pruned"] = chart.pruned
        if trace:
            out["trace"] = chart.diagnostics
        if chosen:
            out.update(
                status="PARSED", candidates=[_candidate(n, text) for n in chosen]
            )
            roots.append(chosen[0])
        else:
            out["fragments"] = chart.fragments()
    # Splitter removes punctuation and masks protected code. Check the gaps
    # against the original before creating any cross-clause scope.
    trivia = []
    cursor = 0
    for c in clauses:
        b, e = c["span"]
        if cursor < b:
            trivia.append({"span": [cursor, b], "text": text[cursor:b]})
        cursor = e
    if cursor < len(text):
        trivia.append({"span": [cursor, len(text)], "text": text[cursor:]})
    slash_starts = {clauses[i]["span"][0] for i in slash_variants}
    complete = (
        bool(roots)
        and len(roots) == len(clauses)
        and all(
            re.fullmatch(r"[，。！？；：、,.!?;:\s]+", t["text"])
            or (
                t["span"][1] in slash_starts
                and re.fullmatch(r"[，。！？；：、,.!?;:\s]*/\s*", t["text"])
            )
            for t in trivia
        )
    )
    status = (
        "RESOURCE_LIMIT"
        if any(c["status"] == "RESOURCE_LIMIT" for c in clauses)
        else "PARSED"
        if complete
        else "PARTIAL"
        if roots or any(c["fragments"] for c in clauses)
        else "UNPARSED"
    )
    doc = {
        "backend": "gaofeng_18ch",
        "text": text,
        "status": status,
        "complete": complete,
        "analysis_status": result.status.value,
        "clauses": clauses,
        "trivia": trivia,
        "tree": None,
    }
    if complete:
        units = []
        enum_buf: list[Node] = []
        enum_kind: str | None = None  # "NP" | "NUM" | "MIXED"

        def flush_enum():
            nonlocal enum_buf, enum_kind
            if enum_buf:
                units.append(
                    combine(
                        "列举",
                        [(f"项{k}", item) for k, item in enumerate(enum_buf, 1)],
                    )
                )
                enum_buf = []
                enum_kind = None

        for i, n in enumerate(roots):
            ek = enum_clauses.get(i)
            if ek == "NUM":
                enum_kind = "NUM" if enum_kind in (None, "NUM") else "MIXED"
                enum_buf.append(n)
                continue
            if ek == "NP":
                enum_kind = "NP" if enum_kind in (None, "NP") else "MIXED"
                enum_buf.append(n)
                continue
            if ek == "NP_TAIL":
                enum_buf.append(n)
                flush_enum()
                continue
            if enum_buf:
                if enum_kind == "NP":
                    merged = _inject_enum_subject(n, enum_buf)
                    if merged is not None:
                        n = merged
                        enum_buf = []
                        enum_kind = None
                    else:
                        flush_enum()
                else:
                    flush_enum()
            if i in slash_variants and units:
                n = combine("异文", (("异文1", units.pop()), ("异文2", n)))
            if units and units[-1].op == "让步前件":
                n = combine("让步", (("前件", units.pop()), ("后件", n)))
            if units and units[-1].op == "DISCOURSE":
                n = combine("承接", (("标记", units.pop()), ("范围", n)))
            if units and i - 1 in paused_conn_clauses:
                n = combine("句际承接", (("连接", units.pop()), ("范围", n)))
            if units and i - 1 in paused_adv_clauses:
                n = combine("副词修饰", (("修饰", units.pop()), ("范围", n)))
            if units and i - 1 in paused_time_clauses:
                n = combine("时间限定", (("时间", units.pop()), ("范围", n)))
            elif units and len(units) >= 1 and units[-1].op == "TIME":
                n = combine("时间限定", (("时间", units.pop()), ("范围", n)))
            if units and i - 1 in paused_topic_clauses:
                n = combine("话题", (("话题", units.pop()), ("述题", n)))
            if units and units[-1].op == "条件前件":
                n = combine("条件", (("条件", units.pop()), ("结论", n)))
            units.append(n)
        flush_enum()
        root = (
            units[0]
            if len(units) == 1
            else combine("话语", [(f"单元{i}", u) for i, u in enumerate(units, 1)])
        )
        doc.update(_candidate(root, text))
    return doc
