#!/usr/bin/env python3
"""
Gaofeng / Huiyang Hakka Functional-Slot Word Segmenter (`hakka_segmenter.py`).

Implements the 3 confirmed linguistic word-boundary rules for offline `.gram`
and neural LM corpus preparation (zero engine hardcoding):
  1. Peel Hakka functional slots as independent single-char units (never glue
     aspect/mood/focus/negation/structural markers onto adjacent content words):
     - Aspect/Complement: 开(hoi), 紧(gin), 倒(dau), 过(go), 忒(tet), 噻(thai)
     - Structural/Final: 个(ge), 矣(qe), 才(coi), 哇(va), 呢(ne), 哦, 噢, 嘛, 啰
     - Focus/Negation/Prep: 著(zu), 正, 无(mo), 冇(mau), 吂(men), 唔, 莫, 分(bun), 捞, 喊(hem/ham)
     - Modal/Attitude/Core Verbs: 会, 爱(qoi), 孬(nau), 嫽(liau), 惗(nem), 睥(pe)
     - Single Pronouns: 吾(ngai), 我(nga), 尔(nzi), 汝(nzia), 其(gi), 渠(gia), 佢
  2. Preserve genuinely frozen Hakka compounds as atomic multi-char words
     (著係, 无係, 无知, 知得, 吂曾, 冇得冇, 想爱, 喊做, 敢啱, 假使, 无个话,
      自家, 屋家, 屋家话, 吾人, 汝人, 渠人, 亟只, 一只, 几只, 一啲, 非啲, 亚啲,
      哪埕, 亟埕, 别二埕, 今摆, 上高, 下背, 落背, 之背, 底背, 唇边, 物介, 咁样, 哪样...).
  3. Preserve modern Chinese content words via jieba on remaining spans.
"""

from __future__ import annotations

import re
from typing import Iterable

# Frozen multi-char Hakka compounds (longest match first)
FROZEN_HAKKA_COMPOUNDS: frozenset[str] = frozenset({
    # 4-char
    "可无可以", "好识不识", "客音方典", "无然个话", "讲䟘身来",
    # 3-char
    "屋家话", "屋家人", "转屋家", "客家话", "客家人", "无个话", "无知得",
    "冇得冇", "无办法", "无要紧", "无明白", "著不过", "咁样子", "哪样子", "唵样子",
    "别二埕", "试下子", "做无成", "係个哇", "吾人个", "汝人个", "渠人个",
    "大家个", "齐家个", "梅县腔", "四县腔",
    "系亢该", "系亢該", "係亢該", "迒过系", "迒过係", "杭过系",
    "系无咯", "係无咯", "毋单止", "无法度", "差粒儿", "作物介", "做物介", "作木该", "做木该",
    "清早朝", "晨朝日", "明朝日", "参日夜", "打上高", "发火起",
    # 2-char
    "著係", "著系", "无係", "无系", "靡係", "靡系", "係靡", "系靡", "佟係", "佟系", "正係", "正系",
    "系吁", "係吁", "系呜", "係呜", "亢该", "亢該", "迒过", "杭过", "弥著", "弥有",
    "无知", "无晓", "无识", "无有", "无使", "无会", "无正", "学晓",
    "毋过", "毋管", "故所", "除开", "跟首", "捞过", "共样", "榜尾", "傍尾",
    "知得", "吂曾", "想爱", "喊做", "哪喊", "敢啱", "假使", "自家", "屋家", "我家", "渠家",
    "大家", "齐家", "吾人", "汝人", "渠人", "佢兜", "尔兜",
    "亟只", "这只", "一只", "介只", "亚只", "哪只", "几只", "上只", "完只", "只只",
    "亟埕", "这埕", "一埕", "介埕", "亚埕", "哪埕", "多埕", "在埕",
    "亟啲", "这啲", "一啲", "介啲", "亚啲", "哪啲", "非啲", "亚的", "亚种",
    "今摆", "每摆", "一摆", "今那", "头那", "介时", "亚时", "往时", "前先", "头先", "埕先", "今尾", "紧后",
    "上高", "下背", "落背", "之背", "底背", "唇边", "打小",
    "物介", "木该", "木該", "咁样", "哪样", "哪人", "让般", "下子", "罢矣", "真个",
    "客话", "客音", "食饭", "讲话", "返转", "发癫", "䟘身", "迒身", "落力", "勤力", "得闲", "差火", "捩头", "细人", "阿婆",
    "爱去", "听倒", "收倒", "遇倒", "查倒", "讲倒", "睥倒", "紧惗", "接紧", "接等", "整噻",
    "我个", "吾个", "其个", "渠个", "尔个", "汝个",
    "矣哇", "矣啦", "矣噜", "矣咯", "矣呐", "个哇", "个呢", "个啦", "个吆", "个咯",
})

# Single-char Hakka functional slots that MUST be peeled as independent units
# when not part of a frozen compound or a genuine modern multi-char word.
FUNCTIONAL_SLOT_CHARS: frozenset[str] = frozenset(
    "开紧倒过忒噻个矣才哇吆噜喔噢咯啦呢哦嘛啰呀啊吧哈咧嘞呗呐咩啵喽诶吁呜么"
    "著正无冇吂唔莫毋弥靡佟分捞喊爱孬嫽惗睥恁偌咁蛮介亚吾尔汝其渠佢"
)

# Modern multi-char words containing functional chars that should NOT be split
# (e.g. 开始/开发/开心/打开/应该/非常/一般/比较/打针/学校/专业/课程/时间/功能/软件)
PROTECTED_MODERN_PREFIXES: frozenset[str] = frozenset({
    "开始", "开发", "开心", "开源", "打开", "点开", "展开", "离开", "分开", "开关",
    "开关", "开会", "开车", "开放", "开端", "开局", "开朗", "开头",
    "紧张", "赶紧", "要紧", "不要紧", "紧密", "紧凑", "紧急",
    "倒霉", "倒闭", "倒退", "倒车", "倒数", "倒计时", "颠倒", "推倒", "摔倒",
    "不过", "过程", "过去", "超过", "通过", "经过", "难过", "过来", "过度", "过滤",
    "个人", "个体", "个性", "个别", "各个", "这个", "那个", "每个", "哪个", "一个", "几个", "整个",
    "刚才", "才能", "天才", "人才", "才华", "才艺", "刚才",
    "著名", "著作", "着手", "着急", "着迷", "着凉", "着火", "执着", "沉着",
    "正常", "正式", "正确", "正在", "正好", "反正", "真正", "正面", "正直", "正义", "正则", "改正",
    "无法", "无奈", "无限", "无聊", "无论", "无所谓", "无语", "无意", "无视", "无敌", "无线", "无辜",
    "分享", "分类", "分离", "分析", "分钟", "分别", "分布", "分解", "部分", "十分", "充分", "区分", "积分", "评分",
    "爱心", "爱好", "爱情", "可爱", "恋爱", "亲爱", "热爱", "爱护", "关爱",
    "其实", "其他", "其中", "其次", "其余", "尤其", "极其", "顺其自然",
    "我们", "我家", "我国", "自我", "忘我",
    "而且", "而已", "从而", "进而", "反而", "因而", "然而", "偶尔", "尔后",
    "一样", "一般", "一直", "一起", "一定", "一下", "一点", "一些", "一边", "一切", "一天",
    "比较", "学校", "专业", "课程", "打针", "好多", "很多", "软件", "界面", "数据", "拼音", "方案", "问题",
})

MAX_FROZEN_LEN = max(len(w) for w in FROZEN_HAKKA_COMPOUNDS)
MAX_PROTECTED_LEN = max(len(w) for w in PROTECTED_MODERN_PREFIXES)
CJK_RUN_RE = re.compile(r"[\u3400-\u9fff]+")


def segment_hakka_clause(clause: str, jieba_mod=None) -> list[str]:
    """Segment a pure-CJK Hakka clause respecting functional slots and frozen compounds."""
    tokens: list[str] = []
    n = len(clause)
    i = 0
    buf_start = -1

    def flush_buf(end: int) -> None:
        nonlocal buf_start
        if buf_start < 0 or buf_start >= end:
            buf_start = -1
            return
        span = clause[buf_start:end]
        buf_start = -1
        if len(span) <= 1 or jieba_mod is None:
            if span:
                tokens.append(span)
            return
        for tok in jieba_mod.cut(span, HMM=False):
            if tok:
                tokens.append(tok)

    while i < n:
        # 1. Check frozen Hakka compounds (longest match)
        matched = ""
        for L in range(min(MAX_FROZEN_LEN, n - i), 1, -1):
            sub = clause[i : i + L]
            if sub in FROZEN_HAKKA_COMPOUNDS:
                matched = sub
                break
        if matched:
            flush_buf(i)
            tokens.append(matched)
            i += len(matched)
            continue

        # 2. Check protected modern multi-char words containing functional chars
        for L in range(min(MAX_PROTECTED_LEN, n - i), 1, -1):
            sub = clause[i : i + L]
            if sub in PROTECTED_MODERN_PREFIXES:
                matched = sub
                break
        if matched:
            flush_buf(i)
            tokens.append(matched)
            i += len(matched)
            continue

        # 3. Peel single-char Hakka functional slot
        if clause[i] in FUNCTIONAL_SLOT_CHARS:
            flush_buf(i)
            tokens.append(clause[i])
            i += 1
            continue

        # 4. Accumulate content span for jieba
        if buf_start < 0:
            buf_start = i
        i += 1

    flush_buf(n)
    return tokens


def segment_hakka_text(text: str, jieba_mod=None) -> list[list[str]]:
    """Split text into CJK clauses and segment each clause."""
    out: list[list[str]] = []
    for clause in CJK_RUN_RE.findall(text):
        if len(clause) >= 2:
            out.append(segment_hakka_clause(clause, jieba_mod))
    return out


if __name__ == "__main__":
    try:
        import jieba  # type: ignore
        jieba.setLogLevel(60)
    except Exception:
        jieba = None

    samples = [
        "其著会去我家嫽",
        "吾一般比较孬打针",
        "在学校学开好多专业个课程矣",
        "吾吂去才",
        "吾吂曾食饭",
        "制作亟只软件个动机係非常之单纯个",
        "尔著会乱读一通矣哇",
        "著会分人一种卡卡个感觉",
        "吾紧惗紧觉得有亟只必要",
        "在平常时也遇倒过咁样子个情况哇",
    ]
    for s in samples:
        toks = segment_hakka_clause(s, jieba)
        print(f"  {s}  ->  {' / '.join(toks)}")
