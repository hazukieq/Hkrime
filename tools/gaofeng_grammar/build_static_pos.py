"""Build the repo-owned, audited static POS dictionary (`gaofeng_static_pos.txt`).

Replaces direct runtime dependence on third-party `jieba/dict.txt`, which has
severe POS mis-tags (e.g. tagging verbs like 同意/反对 and nouns like 暗处/暗门/本意/比分
as adverb `d`, plus 70k+ noisy Mandarin person names `nr`).

Policy:
1. Keep only entries that actually intersect our Hakka/Rime/paper/modern vocabulary
   (plus single CJK characters needed for morpheme composition).
2. Drop noisy web proper names (`nr`, `nrt`, `nrfg`, `nt`, `nz`, `ns` unless in Hakka dicts)
   and unverified `d` tags: ONLY a curated closed class of genuine adverbs may carry `d`.
3. Reclassify high-frequency verbs/nouns that jieba mis-tagged as `d` (e.g. 同意 -> v,
   反对 -> v, 暗处/本意/比分 -> n) instead of propagating corrupt tags.
"""

from __future__ import annotations

import json
import sqlite3
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

from gaofeng_grammar.morph_lattice import (
    DEFAULT_KB_PATH,
    PAPER_ZIDIAN_PATH,
    PMI_LEXICON_PATH,
    RIME_BASE,
    RIME_CHAR_DICTS,
    RIME_DICTS_DIR,
)

OUT_PATH = Path(__file__).resolve().parent / "gaofeng_static_pos.txt"

# Audited closed class of genuine Chinese/Hakka adverbs allowed to keep `d`.
VERIFIED_ADVERBS: frozenset[str] = frozenset(
    {
        "已经", "一定", "必须", "特别", "一直", "分别", "非常", "比较", "甚至", "原来",
        "不断", "当然", "其实", "终于", "共同", "几乎", "似乎", "真正", "首先", "更加",
        "仍然", "通常", "逐渐", "同样", "忽然", "经常", "尤其", "立即", "也许", "大概",
        "可能", "居然", "竟然", "果然", "依然", "曾经", "刚刚", "马上", "立刻", "赶紧",
        "赶快", "连忙", "稍微", "略微", "十分", "极其", "格外", "相当", "永远", "始终",
        "顿时", "渐渐", "慢慢", "悄悄", "暗暗", "偷偷", "明明", "偏偏", "恰好", "刚好",
        "恰恰", "正好", "简直", "实在", "确实", "的确", "肯定", "必定", "必然", "未必",
        "大约", "大致", "左右", "上下", "总共", "一共", "全部", "完全", "彻底", "全都",
        "统统", "一齐", "一起", "一同", "互相", "相互", "亲自", "特地", "特意", "专门",
        "姑且", "暂且", "暂时", "赶紧", "连忙", "顺便", "随便", "尽量", "尽可能", "越发",
        "愈发", "越来", "越", "最", "更", "很", "太", "挺", "蛮", "颇", "极", "都", "也",
        "还", "就", "才", "再", "又", "只", "仅", "仅仅", "光", "单", "单单", "净", "共",
        "总", "全", "各", "互", "相", "暂", "先", "后", "别", "莫", "不", "没", "未",
        "非", "勿", "毋", "白白", "徒然", "居然", "竟然", "到底", "究竟", "毕竟", "反正",
        "横竖", "幸亏", "幸好", "好在", "难道", "莫非", "何必", "何苦", "多半", "多亏",
        "千万", "万万", "切莫", "决不", "绝不", "毫不", "并不", "并未", "未必", "不大",
        "不太", "不很", "不甚", "不再", "不必", "不用", "何尝", "何曾", "屡次", "再三",
        "反复", "不断", "不停", "连续", "陆续", "纷纷", "一一", "逐一", "逐步", "渐渐",
        "一边", "一面", "同时", "随时", "按时", "按期", "准时", "及时", "早晚", "迟早",
        "向来", "素来", "历来", "从来", "一向", "一直", "一贯", "往往", "常常", "时常",
        "时不时", "偶尔", "偶然", "间或", "猛然", "突然", "骤然", "陡然", "霍然", "忽然",
        "果然", "诚然", "固然", "显然", "明显", "分明", "依然", "照旧", "照常", "照样",
        "依旧", "仍旧", "还是", "仍是", "正是", "就是", "只是", "却是", "倒是", "真是",
        "光是", "净是", "全是", "总是", "老是", "尽是", "一味", "简直", "索性", "干脆",
        "宁可", "宁愿", "何况", "况且", "甚至", "连同", "极其", "极为", "异常", "分外",
        "倍加", "益发", "更为", "更加", "愈加", "略略", "稍稍", "微微", "轻轻", "重重",
        "深深", "紧紧", "牢牢", "死死", "狠狠", "好好", "快快", "早早", "远远", "静静",
        "偷偷", "暗自", "私下", "暗中", "公开", "当面", "当场", "现场", "原地", "就地",
        "几时", "常年", "历年", "终年", "全年", "连年", "长年", "多年", "平时", "平常",
    }
)

# High-frequency verbs that jieba dict.txt notoriously mistags as `d` or `n`.
VERIFIED_VERBS: frozenset[str] = frozenset(
    {
        "同意", "反对", "支持", "赞成", "赞同", "否认", "承认", "拒绝", "接受", "答应",
        "允许", "禁止", "要求", "建议", "提醒", "通知", "告诉", "询问", "回答", "解释",
        "讨论", "研究", "考虑", "思考", "决定", "打算", "准备", "计划", "安排", "组织",
        "希望", "相信", "怀疑", "认为", "觉得", "以为", "发现", "感觉", "感到", "知道",
        "了解", "理解", "明白", "懂得", "记得", "忘记", "认识", "熟悉", "习惯", "适应",
        "喜欢", "讨厌", "害怕", "担心", "关心", "照顾", "保护", "帮助", "协助", "配合",
        "开始", "继续", "结束", "停止", "完成", "进行", "开展", "举办", "参加", "参与",
        "出现", "消失", "发生", "产生", "形成", "造成", "导致", "引起", "改变", "变化",
        "增加", "减少", "提高", "降低", "加强", "改善", "解决", "处理", "面对", "遇到",
        "比对", "比肩", "不服", "不顾", "不解", "不理", "不论", "不免", "不怕", "不屑",
        "不知", "不敢", "不能", "不懂", "不肯", "不愿", "不会", "不行", "不对", "不够",
        "可以", "不是",
    }
)

# High-frequency adjectives that jieba mistags as `d` or `c`.
VERIFIED_ADJS: frozenset[str] = frozenset(
    {
        "相同", "不同", "相似", "一致", "相反", "平等", "公平", "合理", "正常", "自然",
        "不少", "不多", "不小", "不凡", "不错", "不妥", "不当", "不利", "不便", "不安",
        "长期", "短期", "永久", "临时", "定期", "不定期", "如此",
    }
)

VERIFIED_TIMES: frozenset[str] = frozenset({"此时", "当时", "同时", "现时", "届时"})

NOUN_SUFFIXES = ("处", "门", "须", "意", "分", "相", "点", "期", "速", "率", "度", "力", "权", "者", "家", "员")


def _collect_needed_vocab() -> set[str]:
    needed: set[str] = set()
    # 1. dialect_kb.sqlite
    if DEFAULT_KB_PATH.exists():
        con = sqlite3.connect(DEFAULT_KB_PATH)
        for (hk,) in con.execute("SELECT hk FROM lexemes"):
            if hk:
                needed.add(hk)
                for ch in hk:
                    needed.add(ch)
        con.close()
    # 2. paper zidian
    if PAPER_ZIDIAN_PATH.exists():
        for ln in PAPER_ZIDIAN_PATH.read_text("utf-8").splitlines():
            if ln and not ln.startswith("#"):
                w = ln.split("\t")[0].strip()
                if w:
                    needed.add(w)
                    for ch in w:
                        needed.add(ch)
    # 3. PMI lexicon
    if PMI_LEXICON_PATH.exists():
        data = json.loads(PMI_LEXICON_PATH.read_text("utf-8"))
        words_obj = data.get("words", {})
        iter_words = words_obj.keys() if isinstance(words_obj, dict) else (x.get("w", "") for x in words_obj)
        for w in iter_words:
            if w:
                needed.add(w)
                for ch in w:
                    needed.add(ch)
    # 4. Rime dicts
    for name in (*[n for n, _ in RIME_CHAR_DICTS], RIME_BASE):
        p = RIME_DICTS_DIR / name
        if not p.exists():
            continue
        in_body = False
        for ln in p.read_text("utf-8").splitlines():
            if ln.strip() == "...":
                in_body = True
                continue
            if not in_body or not ln or ln.startswith("#"):
                continue
            parts = ln.split("\t")
            w = parts[0].strip()
            if not w:
                continue
            if name == RIME_BASE:
                freq = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 0
                if (
                    len(w) == 1
                    or len(w) == 2
                    or (len(w) == 3 and freq >= 30_000)
                    or (len(w) == 4 and freq >= 5_000)
                ):
                    needed.add(w)
            else:
                needed.add(w)
    return needed


def main() -> None:
    import jieba

    src = Path(jieba.__file__).parent / "dict.txt"
    needed = _collect_needed_vocab()
    rows: dict[str, tuple[int, str]] = {}
    retagged_d = 0
    dropped_d = 0

    for ln in src.read_text("utf-8").splitlines():
        parts = ln.split()
        if len(parts) < 3:
            continue
        w, freq_s, pos = parts[0], parts[1], parts[2]
        freq = int(freq_s) if freq_s.isdigit() else 1
        if len(w) > 1 and w not in needed:
            continue
        # Drop noisy Mandarin person/org proper nouns unless single char
        if len(w) > 1 and pos in ("nr", "nrt", "nrfg"):
            continue
        if w in VERIFIED_VERBS:
            if pos != "v":
                retagged_d += 1
            pos = "v"
        elif w in VERIFIED_ADJS:
            if pos != "a":
                retagged_d += 1
            pos = "a"
        elif w in VERIFIED_TIMES:
            if pos != "t":
                retagged_d += 1
            pos = "t"
        elif pos == "d" and w not in VERIFIED_ADVERBS:
            # Never blindly trust jieba's corrupted `d` tag!
            if len(w) >= 2 and w.endswith(NOUN_SUFFIXES):
                pos = "n"
                retagged_d += 1
            else:
                dropped_d += 1
                continue
        rows[w] = (freq, pos)

    # Ensure every verified verb/adj/adverb is present
    for w in VERIFIED_VERBS:
        rows.setdefault(w, (10000, "v"))
    for w in VERIFIED_ADJS:
        rows.setdefault(w, (10000, "a"))
    for w in VERIFIED_ADVERBS:
        rows.setdefault(w, (10000, "d"))

    lines = [f"{w} {freq} {pos}" for w, (freq, pos) in sorted(rows.items())]
    OUT_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {len(lines)} audited POS entries to {OUT_PATH}")
    print(f"Retagged corrupted tags: {retagged_d}, dropped unreliable d tags: {dropped_d}")


if __name__ == "__main__":
    main()
