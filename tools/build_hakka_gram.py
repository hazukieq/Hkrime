#!/usr/bin/env python3
"""
Build a hybrid Chinese-grammar + Hakka-first librime-octagram language model
(`hakka-zh-hans.gram`) combining:
  1. 50% Spoken Chinese dialogue corpus (e.g. LCCC)
  2. 50% Written Chinese news/web/encyclopedia corpora (e.g. CLUECorpus, zhwiki)
  3. Hakka dictionaries (`hakka.dict.yaml`, `hakka_zon.dict.yaml`)
  4. Real user data (`hakka.userdb` exports + `hakka.bigram.tsv`)

Privacy note:
  - Raw userdb exports & corpora stay in /tmp and are NEVER committed.
  - Only pure-CJK 2..5-char statistical collocations (+ sentence-end `$` markers)
    are emitted into the compiled `.gram` binary.
"""

from __future__ import annotations

import argparse
import json
import math
import re
import subprocess
import sys
import zlib
from collections import Counter, defaultdict
from pathlib import Path

CJK_RE = re.compile(r"^[\u3400-\u9fff]+$")
SPLIT_RE = re.compile(r"[^\u3400-\u9fff]+")
WIKI_COMPLETION_RE = re.compile(r'"completion"\s*:\s*"((?:[^"\\]|\\.)*)"')


def is_pure_cjk(text: str) -> bool:
    return bool(text) and bool(CJK_RE.match(text))


def load_jieba_with_hakka_vocab(assets: Path):
    import jieba  # type: ignore

    jieba.initialize()
    added = 0
    for dict_name in ("hakka.dict.yaml", "hakka_zon.dict.yaml"):
        p = assets / dict_name
        if not p.is_file():
            continue
        in_body = False
        with p.open("r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                s = line.strip()
                if not in_body:
                    if s == "...":
                        in_body = True
                    continue
                if not s or s.startswith("#"):
                    continue
                word = line.split("\t", 1)[0].strip()
                if 2 <= len(word) <= 4 and is_pure_cjk(word):
                    jieba.add_word(word)
                    added += 1
    print(f"[jieba] loaded {added} Hakka vocab words")
    return jieba


def emit_sentence_tokens(tokens: list[str], counts: Counter[str], max_len: int = 5) -> int:
    """Emit cross-word 2-gram, 3-gram, boundary pairs, and rear `$` markers."""
    n = len(tokens)
    if n < 2:
        return 0
    emitted = 0
    for i in range(n - 1):
        w1 = tokens[i]
        w2 = tokens[i + 1]
        j2 = w1 + w2
        if 2 <= len(j2) <= max_len:
            counts[j2] += 1.0
            emitted += 1
        # Boundary suffix+prefix for Octagram multi-length lookup
        if len(w1) >= 2 and 2 <= 1 + len(w2) <= max_len:
            counts[w1[-1] + w2] += 0.35
        if i + 2 < n:
            w3 = tokens[i + 2]
            j3 = j2 + w3
            if 3 <= len(j3) <= max_len:
                counts[j3] += 1.25
                emitted += 1
    # Rear sentence-end markers ($)
    last = tokens[-1]
    if 1 <= len(last) <= 3:
        counts[last + "$"] += 0.55
    if n >= 2:
        tail2 = tokens[-2] + tokens[-1]
        if 2 <= len(tail2) <= 4:
            counts[tail2 + "$"] += 0.65
    return emitted


def process_lccc_gz(path: Path, counts: Counter[str], max_chars: int) -> tuple[int, int]:
    """Stream-decompress a (possibly partial) .jsonl.gz LCCC dialogue slice."""
    if not path.is_file():
        return 0, 0
    dec = zlib.decompressobj(16 + zlib.MAX_WBITS)
    buf = ""
    sentences = 0
    total_chars = 0
    with path.open("rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            try:
                text = dec.decompress(chunk).decode("utf-8", errors="ignore")
            except zlib.error:
                break
            buf += text
            lines = buf.split("\n")
            buf = lines.pop()
            for line in lines:
                line = line.strip()
                if not line.startswith("["):
                    continue
                try:
                    turns = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if not isinstance(turns, list):
                    continue
                for turn in turns:
                    if not isinstance(turn, str):
                        continue
                    # LCCC turns are already space-segmented; split clauses on punctuation
                    cur_tokens: list[str] = []
                    for raw_tok in turn.split():
                        if is_pure_cjk(raw_tok):
                            cur_tokens.append(raw_tok)
                        else:
                            if len(cur_tokens) >= 2:
                                emit_sentence_tokens(cur_tokens, counts)
                                sentences += 1
                                total_chars += sum(len(t) for t in cur_tokens)
                            cur_tokens = []
                    if len(cur_tokens) >= 2:
                        emit_sentence_tokens(cur_tokens, counts)
                        sentences += 1
                        total_chars += sum(len(t) for t in cur_tokens)
                    if max_chars > 0 and total_chars >= max_chars:
                        return sentences, total_chars
    return sentences, total_chars


def process_plain_text(path: Path, jieba, counts: Counter[str], max_chars: int) -> tuple[int, int]:
    """Process plain UTF-8 text (e.g. CLUECorpusSmall) into segmented clauses."""
    if not path.is_file():
        return 0, 0
    sentences = 0
    total_chars = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            for clause in SPLIT_RE.split(line):
                clen = len(clause)
                if clen < 3 or clen > 45:
                    continue
                tokens = [t for t in jieba.cut(clause, HMM=True) if is_pure_cjk(t)]
                if len(tokens) >= 2:
                    emit_sentence_tokens(tokens, counts)
                    sentences += 1
                    total_chars += clen
                    if max_chars > 0 and total_chars >= max_chars:
                        return sentences, total_chars
    return sentences, total_chars


def process_wiki_json(path: Path, jieba, counts: Counter[str], max_chars: int) -> tuple[int, int]:
    """Extract 'completion' strings from (possibly truncated) wikipedia JSON."""
    if not path.is_file():
        return 0, 0
    raw = path.read_text(encoding="utf-8", errors="ignore")
    sentences = 0
    total_chars = 0
    for m in WIKI_COMPLETION_RE.finditer(raw):
        try:
            text = json.loads('"' + m.group(1) + '"')
        except json.JSONDecodeError:
            continue
        for clause in SPLIT_RE.split(text):
            clen = len(clause)
            if clen < 3 or clen > 45:
                continue
            tokens = [t for t in jieba.cut(clause, HMM=True) if is_pure_cjk(t)]
            if len(tokens) >= 2:
                emit_sentence_tokens(tokens, counts)
                sentences += 1
                total_chars += clen
                if max_chars > 0 and total_chars >= max_chars:
                    return sentences, total_chars
    return sentences, total_chars


def add_phrase_ngrams(
    scores: dict[str, float],
    text: str,
    base_weight: float,
    include_rear: bool = True,
    max_len: int = 5,
) -> None:
    if not is_pure_cjk(text):
        return
    n = len(text)
    if n < 2 or n > 16:
        return
    if 2 <= n <= max_len:
        scores[text] += base_weight
    if n >= 3:
        for win in (4, 3, 2):
            if win >= n:
                continue
            scale = 0.65 if win >= 3 else 0.35
            for i in range(0, n - win + 1):
                scores[text[i : i + win]] += base_weight * scale
    if include_rear and n >= 2:
        scores[text[-2:] + "$"] += base_weight * 0.4


def load_userdb_export(path: Path, scores: dict[str, float], multiplier: float) -> int:
    if not path.is_file():
        return 0
    count = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            if not line or line.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            word = parts[0].strip()
            meta = parts[2].strip()
            if meta.isdigit():
                c = int(meta)
            else:
                m = re.search(r"c=(\d+)", meta)
                c = int(m.group(1)) if m else 0
            if c <= 0 or not is_pure_cjk(word) or len(word) < 2:
                continue
            w = multiplier * (1.0 + math.log1p(c) * 2.5)
            add_phrase_ngrams(scores, word, w, include_rear=True)
            count += 1
    return count


def load_personal_sentences_tsv(
    path: Path,
    jieba,
    scores: dict[str, float],
    multiplier: float,
) -> int:
    """Load `<timestamp>\\t<schema>\\t<sentence>` recorded by SentenceCorpusRecorder."""
    if not path.is_file():
        return 0
    counts: Counter[str] = Counter()
    sent_count = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            s = line.strip()
            if not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            sentence = parts[2].strip() if len(parts) >= 3 else parts[-1].strip()
            for clause in SPLIT_RE.split(sentence):
                if len(clause) < 2 or len(clause) > 60:
                    continue
                tokens = [t for t in jieba.cut(clause, HMM=True) if is_pure_cjk(t)]
                if len(tokens) >= 2:
                    emit_sentence_tokens(tokens, counts)
                    sent_count += 1
    for k, c in counts.items():
        scores[k] += multiplier * (1.0 + math.log1p(c) * 3.0)
    return sent_count


def load_bigram_tsv(path: Path, scores: dict[str, float], multiplier: float) -> int:
    if not path.is_file():
        return 0
    count = 0
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            if not line or line.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            prev_w, next_w = parts[0].strip(), parts[1].strip()
            try:
                c = float(parts[2])
            except ValueError:
                continue
            if c <= 0 or prev_w == "^":
                continue
            joined = prev_w + next_w
            if is_pure_cjk(joined) and 2 <= len(joined) <= 8:
                w = multiplier * (1.0 + math.log1p(c) * 3.0)
                add_phrase_ngrams(scores, joined, w, include_rear=True)
                count += 1
    return count


def load_rime_dict(
    path: Path,
    scores: dict[str, float],
    min_freq: int,
    base_scale: float,
    max_entries: int | None = None,
) -> int:
    if not path.is_file():
        return 0
    in_body = False
    collected: list[tuple[str, int]] = []
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            s = line.strip()
            if not in_body:
                if s == "...":
                    in_body = True
                continue
            if not s or s.startswith("#"):
                continue
            parts = line.rstrip("\n").split("\t")
            word = parts[0].strip()
            if not is_pure_cjk(word) or len(word) < 2 or len(word) > 8:
                continue
            freq = 1
            for p in parts[1:]:
                p = p.strip()
                if p.isdigit():
                    freq = int(p)
                    break
            if freq < min_freq:
                continue
            collected.append((word, freq))
    if max_entries is not None and len(collected) > max_entries:
        collected.sort(key=lambda x: x[1], reverse=True)
        collected = collected[:max_entries]
    for word, freq in collected:
        w = base_scale * (1.0 + math.log1p(freq) * 0.35)
        add_phrase_ngrams(scores, word, w, include_rear=False)
    return len(collected)


def main() -> int:
    ap = argparse.ArgumentParser(description="Build hybrid Chinese+Hakka hakka-zh-hans.gram")
    ap.add_argument("--build-grammar", required=True, help="Path to build_grammar binary")
    ap.add_argument("--assets-dir", required=True, help="Path to hkrime/app/src/main/assets/rime")
    ap.add_argument("--lccc-gz", default="", help="Spoken corpus: LCCC .jsonl.gz slice")
    ap.add_argument("--clue-txt", default="", help="Written corpus: CLUE plain text slice")
    ap.add_argument("--wiki-json", default="", help="Written corpus: zhwiki JSON slice")
    ap.add_argument("--max-chars-per-side", type=int, default=18_000_000, help="Char cap per side (spoken / written)")
    ap.add_argument("--corpus-cap", type=float, default=12000.0, help="Max weight cap for open corpus layer (lower = personal-first)")
    ap.add_argument("--userdb-txt", action="append", default=[], help="Exported userdb .txt files")
    ap.add_argument("--bigram-tsv", action="append", default=[], help="User bigram .tsv files")
    ap.add_argument("--personal-sentences", action="append", default=[], help="Personal corpus/sentences.tsv files")
    ap.add_argument("--extra-dict", action="append", default=[], help="Extra Rime .dict.yaml files (optional :weight suffix)")
    ap.add_argument("--hakka-projection", action="store_true", help="Project high-frequency Chinese collocations through principled Hakka lexical-syntactic correspondences")
    ap.add_argument("--lang", default="hakka-zh-hans", help="Output language name")
    ap.add_argument("--out-dir", required=True, help="Directory to write <lang>.gram")
    ap.add_argument("--max-grams", type=int, default=2000000, help="Max collocations (2 million is about 13 MB)")
    ap.add_argument("--inspect-gram", action="append", default=[], help="Report a collocation's score and frequency rank")
    args = ap.parse_args()

    assets = Path(args.assets_dir)
    spoken_counts: Counter[str] = Counter()
    written_counts: Counter[str] = Counter()

    if args.lccc_gz:
        s_sent, s_chars = process_lccc_gz(Path(args.lccc_gz), spoken_counts, args.max_chars_per_side)
        print(f"[spoken/LCCC] {s_sent:,} clauses, {s_chars:,} CJK chars, {len(spoken_counts):,} raw grams")

    jieba = None
    if args.clue_txt or args.wiki_json or args.personal_sentences:
        jieba = load_jieba_with_hakka_vocab(assets)
    if args.clue_txt or args.wiki_json:
        clue_cap = int(args.max_chars_per_side * 0.65)
        wiki_cap = args.max_chars_per_side - clue_cap
        if args.clue_txt:
            w1_sent, w1_chars = process_plain_text(Path(args.clue_txt), jieba, written_counts, clue_cap)
            print(f"[written/CLUE] {w1_sent:,} clauses, {w1_chars:,} CJK chars")
        if args.wiki_json:
            w2_sent, w2_chars = process_wiki_json(Path(args.wiki_json), jieba, written_counts, wiki_cap)
            print(f"[written/WIKI] {w2_sent:,} clauses, {w2_chars:,} CJK chars")
        print(f"[written/total] {len(written_counts):,} raw grams")

    # A witnessed 3..5-character collocation is useful even when it occurs once.
    # Short fragments still require repetition; rear markers are not transitions.
    def keep_collocation(k: str, v: float) -> bool:
        return v >= 2.0 or (not k.endswith("$") and len(k) >= 3 and v >= 1.0)

    spoken_pruned = {k: v for k, v in spoken_counts.items() if keep_collocation(k, v)}
    written_pruned = {k: v for k, v in written_counts.items() if keep_collocation(k, v)}
    spoken_sum = sum(spoken_pruned.values()) or 1.0
    written_sum = sum(written_pruned.values()) or 1.0

    # Normalize 50% spoken + 50% written so total corpus mass is balanced,
    # with max corpus weight capped around ~40,000 so ln(w) - 12 stays strictly negative (< -1.4).
    corpus_scores: dict[str, float] = defaultdict(float)
    target_side_mass = 50_000_000.0
    s_scale = target_side_mass / spoken_sum
    w_scale = target_side_mass / written_sum
    for k, v in spoken_pruned.items():
        corpus_scores[k] += v * s_scale
    for k, v in written_pruned.items():
        corpus_scores[k] += v * w_scale

    # Compress extreme top frequencies smoothly into [1.5, corpus_cap]
    if corpus_scores:
        max_raw = max(corpus_scores.values())
        cap = args.corpus_cap
        for k in list(corpus_scores.keys()):
            v = corpus_scores[k]
            # Power 0.85 preserves relative frequency ranking while keeping tail above 1.5
            norm_v = 2.0 + (cap - 2.0) * ((v / max_raw) ** 0.85)
            # Do not erase observed rare contexts during frequency normalization.
            corpus_scores[k] = norm_v
    print(f"[corpus merged 50/50] {len(corpus_scores):,} grams")

    # Layer 2: Hakka + Personal Data (protected & boosted so Hakka grammar isn't drowned)
    hakka_scores: dict[str, float] = defaultdict(float)
    for u in args.userdb_txt:
        n = load_userdb_export(Path(u), hakka_scores, multiplier=22.0)
        print(f"[userdb] {u}: {n:,} phrases")
    for b in args.bigram_tsv:
        n = load_bigram_tsv(Path(b), hakka_scores, multiplier=45.0)
        print(f"[bigram] {b}: {n:,} transitions")
    for ps in args.personal_sentences:
        n = load_personal_sentences_tsv(Path(ps), jieba, hakka_scores, multiplier=60.0)
        print(f"[personal-sentences] {ps}: {n:,} clauses")

    n_hakka = load_rime_dict(assets / "hakka.dict.yaml", hakka_scores, min_freq=1, base_scale=10.0)
    n_zon = load_rime_dict(assets / "hakka_zon.dict.yaml", hakka_scores, min_freq=1, base_scale=14.0)

    if args.hakka_projection and corpus_scores:
        # Principled public Hakka lexical-syntactic projection (zero personal data):
        # Project high-frequency Chinese collocations into authentic Gaofeng Hakka
        # structural equivalents so pure Hakka essays and spoken Hakka get real
        # cross-word collocation evidence instead of being pulled toward Mandarin.
        SINGLE_SUBS = [
            ("的", "个", 0.90),
            ("是", "係", 0.85),
            ("是", "系", 0.85),
            ("了", "矣", 0.55),
            ("了", "开", 0.40),
            ("到", "倒", 0.70),
            ("着", "紧", 0.65),
            ("没", "无", 0.75),
            ("没", "冇", 0.65),
            ("没", "吂", 0.50),
            ("不", "无", 0.55),
            ("不", "唔", 0.55),
            ("我", "吾", 0.55),
            ("你", "尔", 0.55),
            ("你", "汝", 0.50),
            ("他", "其", 0.55),
            ("他", "渠", 0.55),
            ("他", "佢", 0.55),
            ("说", "讲", 0.85),
            ("吃", "食", 0.85),
            ("看", "睥", 0.45),
            ("想", "惗", 0.45),
            ("要", "爱", 0.65),
            ("怕", "孬", 0.70),
            ("玩", "嫽", 0.70),
            ("给", "分", 0.65),
            ("叫", "喊", 0.65),
            ("啊", "哇", 0.70),
            ("啊", "吆", 0.45),
            ("啊", "呀", 0.60),
            ("吗", "么", 0.70),
            ("吗", "嘛", 0.55),
            ("啦", "噜", 0.50),
            ("哦", "噢", 0.65),
            ("哦", "喔", 0.50),
            ("吧", "咯", 0.55),
            ("吧", "咧", 0.50),
            ("吧", "呗", 0.50),
            ("呢", "呐", 0.45),
            ("了", "诶", 0.40),
            ("就", "著", 0.60),
        ]
        MULTI_SUBS = [
            ("就是", "著係", 0.95),
            ("就是", "著系", 0.90),
            ("不是", "无係", 0.90),
            ("不是", "无系", 0.85),
            ("不是", "靡係", 0.85),
            ("不是", "靡系", 0.85),
            ("是吗", "系靡", 0.85),
            ("是吗", "係靡", 0.85),
            ("更是", "迒过系", 0.85),
            ("更是", "迒过係", 0.85),
            ("更加", "迒过", 0.80),
            ("更加", "杭过", 0.75),
            ("都是", "佟係", 0.80),
            ("都是", "佟系", 0.80),
            ("如果", "弥", 0.80),
            ("那就", "弥著", 0.85),
            ("不过", "毋过", 0.80),
            ("不管", "毋管", 0.80),
            ("不用", "无使", 0.85),
            ("所以", "故所", 0.75),
            ("一样", "共样", 0.80),
            ("为什么", "做物介", 0.80),
            ("为什么", "作物介", 0.75),
            ("这么", "恁", 0.80),
            ("那么", "偌", 0.80),
            ("没有", "无有", 0.90),
            ("没有", "冇有", 0.85),
            ("没有", "吂有", 0.75),
            ("还没", "吂曾", 0.90),
            ("还没", "吂", 0.85),
            ("一个", "一只", 0.95),
            ("这个", "亟只", 0.95),
            ("几个", "几只", 0.90),
            ("自己", "自家", 0.95),
            ("家里", "屋家", 0.95),
            ("这样", "咁样", 0.95),
            ("怎么", "哪样", 0.90),
            ("什么", "物介", 0.85),
            ("知道", "知得", 0.90),
            ("如果", "假使", 0.85),
            ("吃饭", "食饭", 0.95),
            ("说话", "讲话", 0.95),
            ("一些", "一啲", 0.90),
            ("一点", "一啲", 0.85),
            ("非常", "非啲", 0.75),
            ("这么", "咁", 0.75),
            ("上面", "上高", 0.85),
            ("下面", "下背", 0.85),
            ("后面", "之背", 0.80),
            ("旁边", "唇边", 0.85),
            ("这次", "今摆", 0.85),
            ("以前", "往时", 0.85),
            ("回来", "返转", 0.85),
            ("回去", "返转", 0.85),
            ("罢了", "罢矣", 0.90),
            ("一下", "下子", 0.80),
            ("刚好", "敢啱", 0.85),
            ("到处", "哪埕", 0.80),
            ("叫做", "喊做", 0.90),
            ("否则", "无个话", 0.85),
        ]
        # Project top 500,000 corpus collocations into Hakka structural equivalents
        top_corpus = sorted(corpus_scores.items(), key=lambda kv: -kv[1])[:500000]
        proj_count = 0
        for gram, score in top_corpus:
            is_rear = gram.endswith("$")
            body = gram[:-1] if is_rear else gram
            for src_s, dst_s, factor in MULTI_SUBS:
                if src_s in body:
                    cand = body.replace(src_s, dst_s, 1)
                    if 2 <= len(cand) <= 5:
                        key = cand + "$" if is_rear else cand
                        hakka_scores[key] = max(hakka_scores[key], score * factor)
                        proj_count += 1
            if score >= 10.0:
                for src_c, dst_c, factor in SINGLE_SUBS:
                    if src_c in body:
                        cand = body.replace(src_c, dst_c, 1)
                        if 2 <= len(cand) <= 5:
                            key = cand + "$" if is_rear else cand
                            hakka_scores[key] = max(hakka_scores[key], score * factor)
                            proj_count += 1

        # 7-Slot Class-Based Gaofeng / Huiyang Hakka Grammar Collocations (100% public)
        def add_gram(g: str, w: float) -> None:
            nonlocal proj_count
            body = g[:-1] if g.endswith("$") else g
            if 2 <= len(body) <= 5:
                hakka_scores[g] = max(hakka_scores[g], w)
                proj_count += 1

        # Slot 1: Common verbs x Hakka aspect/complement markers (开/紧/倒/过/忒/噻)
        CORE_VERBS = [
            "学", "写", "做", "食", "吃", "看", "睥", "听", "讲", "说", "买", "卖",
            "用", "去", "来", "回", "转", "读", "念", "找", "查", "打", "点", "揿",
            "坐", "企", "行", "走", "跑", "睡", "洗", "煮", "放", "拿", "带", "借",
            "送", "换", "改", "修", "装", "删", "发", "收", "问", "答", "想", "惗",
            "帮", "教", "练", "试", "算", "记", "忘", "留", "停", "等", "出", "进",
            "上", "落", "下", "起", "见", "遇", "碰", "拍", "画", "唱", "喝", "穿",
            "搬", "拉", "推", "提", "切", "接", "连", "选", "定", "存", "取", "补",
            "整", "湿", "咬", "死", "懂", "晓", "识", "知", "得", "完", "成", "好",
            "学习", "工作", "使用", "开发", "设计", "实现", "查询", "搜索", "下载",
            "安装", "更新", "测试", "修改", "备份", "清理", "处理", "解决", "具备",
            "封装", "采用", "推出", "体验", "涉及", "完成", "开始", "准备", "迟延",
        ]
        for v in CORE_VERBS:
            for asp, w in [("开", 4200.0), ("紧", 3600.0), ("倒", 4200.0), ("过", 3500.0), ("忒", 2600.0), ("噻", 2600.0)]:
                add_gram(v + asp, w)
            if len(v) == 1:
                add_gram(v + "倒开", 3600.0)
                add_gram(v + "倒过", 3400.0)
                add_gram(v + "倒个", 3600.0)
                add_gram(v + "开个", 3600.0)
                add_gram(v + "好矣", 3800.0)
                add_gram(v + "开矣", 3800.0)
                add_gram(v + "矣$", 3200.0)
                add_gram(v + "才$", 2800.0)
                add_gram("吂" + v, 4000.0)
                add_gram("吂" + v + "才", 3600.0)
                add_gram("吂曾" + v, 3800.0)
                add_gram("无" + v, 3200.0)
                add_gram("冇" + v, 3200.0)
                add_gram("紧" + v, 3000.0)

        # Slot 2: Pronouns x Focus/Negation/Modal/Verb
        PRONOUNS = ["我", "吾", "你", "尔", "汝", "他", "其", "渠", "佢", "吾人", "汝人", "渠人", "自家", "大家"]
        MOD_AUX = [
            ("著", 4800.0), ("著会", 5500.0), ("著係", 5800.0), ("著系", 5200.0),
            ("著惗", 4200.0), ("著想", 4200.0), ("著爱", 4200.0), ("著去", 4200.0),
            ("正", 3800.0), ("正係", 4500.0), ("都", 4500.0), ("也", 4500.0), ("还", 4200.0),
            ("会", 4800.0), ("爱", 4500.0), ("想", 4500.0), ("惗", 4200.0), ("孬", 4200.0),
            ("係", 5500.0), ("系", 5500.0), ("无", 4500.0), ("冇", 4200.0), ("吂", 4500.0),
            ("吂曾", 4500.0), ("有", 4800.0), ("去", 4800.0), ("来", 4800.0), ("讲", 4500.0),
            ("食", 4500.0), ("一般", 4200.0), ("比较", 4200.0), ("觉得", 4500.0), ("知得", 4500.0),
            ("个", 5200.0),
        ]
        for p in PRONOUNS:
            for aux, w in MOD_AUX:
                add_gram(p + aux, w)
        for mv in ["会", "去", "来", "做", "讲", "食", "想", "爱", "惗", "得", "分", "用", "看", "写", "学", "吂", "无", "係", "系"]:
            add_gram("著" + mv, 4500.0)
            add_gram("著会" + mv, 4800.0)

        # Slot 3: Degree x Attitude/State (恁/偌/咁/非啲/迒过/杭过/蛮 + 亢该/死)
        DEGREES = ["一般", "比较", "好", "真", "非常", "非啲", "咁", "恁", "偌", "迒过", "杭过", "蛮", "最", "太", "有点", "一啲", "真个", "真真个"]
        STATES = ["孬", "怕", "惊", "靓", "甜", "苦", "贵", "快", "慢", "多", "少", "大", "细", "好", "坏", "烦", "累", "懒", "远", "久", "开心", "发癫", "简单", "重要", "熟悉", "明显", "专业", "优秀", "容易", "无好", "不敢相信", "差火", "落力", "讽刺", "极端"]
        for d in DEGREES:
            for st in STATES:
                add_gram(d + st, 4200.0)
        for st in ["懒", "讽刺", "烦", "累", "靓", "好", "大", "多", "慢", "快", "贵", "苦", "甜", "系", "係"]:
            add_gram(st + "亢该", 4600.0)
            add_gram(st + "亢該", 4600.0)
            add_gram(st + "亢该$", 5000.0)
            add_gram(st + "亢該$", 5000.0)
        for cond_p in ["弥", "弥著", "假使", "若係", "若系", "毋过", "毋管", "故所"]:
            for subj in ["吾", "我", "尔", "汝", "其", "渠", "吾人", "汝人", "渠人", "自家", "大家", "也", "无", "有", "係", "系"]:
                add_gram(cond_p + subj, 4400.0)
        for cop in ["靡係", "靡系", "係靡", "系靡", "系吁", "係吁", "系呜", "係呜", "迒过系", "迒过係", "系亢该", "系亢該", "係亢該", "佟係", "佟系", "正係", "正系", "无使"]:
            add_gram(cop, 5200.0)
            add_gram(cop + "$", 5400.0)
        NAU_OBJS = ["打针", "吃药", "食药", "去", "来", "讲", "食", "做", "看", "听", "写", "读", "学", "问", "见", "买", "走", "跑", "睡", "等", "试", "死", "人", "狗", "鬼", "黑", "痛", "冷", "热", "麻烦"]
        for obj in NAU_OBJS:
            add_gram("孬" + obj, 4800.0)

        # Slot 4: Prepositions (分/捞/同/喊/著) x Pronouns/Nouns
        PREP_OBJS = ["我", "吾", "你", "尔", "汝", "他", "其", "渠", "佢", "人", "大家", "自家", "吾人", "渠人", "狗", "细人", "阿婆", "老师", "朋友", "后期", "别人"]
        for prep in ["分", "捞", "同", "喊", "著"]:
            for obj in PREP_OBJS:
                add_gram(prep + obj, 4000.0)

        # Slot 5: Motion + Place + Purpose (嫽 liau!)
        PLACES = ["我家", "屋家", "渠家", "学校", "公司", "医院", "街上", "外面", "哪埕", "亟埕", "公园", "铺头"]
        for pl in PLACES:
            for m in ["去", "来", "转", "回", "到", "在"]:
                add_gram(m + pl, 4600.0)
            for purp in ["嫽", "食", "看", "做", "买", "学", "住", "坐", "停"]:
                add_gram(pl + purp, 4400.0)
            add_gram(pl + "嫽$", 9500.0)
        add_gram("我家嫽$", 14000.0)
        add_gram("去我家嫽", 12000.0)
        for m in ["去", "来", "出外", "转去", "一起"]:
            add_gram(m + "嫽", 4500.0)

        # Slot 6: Demonstratives x Classifiers/Locatives & 个/矣/才 structural endings
        for dem in ["亟", "这", "介", "亚", "哪", "一", "几", "上", "下", "每", "完"]:
            for clf in ["只", "埕", "啲", "摆", "时", "样", "样子", "种", "日"]:
                add_gram(dem + clf, 4200.0)
        for clf_p in ["一只", "上只", "下只", "亟只", "每只", "几只", "完只"]:
            for cn in ["学期", "尝试", "软件", "方法", "问题", "情况", "功能", "界面", "数据", "方案", "课程", "例子", "时间", "地方", "东西", "事情", "人", "月", "礼拜", "星期", "寒假", "暑假"]:
                add_gram(clf_p + cn, 4400.0)
        for pre in ["专业", "好多", "很多", "新", "旧", "大", "细", "好", "坏", "真", "假", "普通", "重要", "主要", "具体", "简单", "复杂", "基本", "常见", "不同", "相同", "一样", "咁样", "哪样", "设计好矣", "好矣"]:
            add_gram(pre + "个", 4600.0)
        for noun in ["课程", "软件", "界面", "数据", "读音", "问题", "情况", "方案", "框架", "技术", "功能", "东西", "地方", "时间", "时候", "人", "话", "字", "书", "事", "饭", "钱", "手机", "电脑"]:
            add_gram("个" + noun, 4600.0)
            add_gram(noun + "矣", 4200.0)
            add_gram(noun + "矣$", 4500.0)
            add_gram(noun + "哇$", 3600.0)
        add_gram("为开", 5000.0)
        add_gram("为开$", 5200.0)
        add_gram("平常时", 5200.0)
        add_gram("爱使", 4800.0)
        add_gram("读音", 5000.0)
        add_gram("当尔", 4800.0)
        add_gram("学开好多", 4800.0)
        add_gram("开好多", 4500.0)
        add_gram("专业个课程", 4800.0)
        add_gram("课程矣$", 4800.0)
        add_gram("去才$", 4800.0)
        add_gram("吂去才", 5200.0)
        add_gram("吾吂去才", 5500.0)

        # Slot 7: Hakka clause-final mouth-radical modal particles ($)
        # Rich sentence-final particle system (哇/吆/噜/喔/噢/咯/啦/呢/哦/嘛/啰/呀/吧/咧/嘞/呗/呐/咩/啵/诶)
        MODAL_PARTICLES = [
            ("哇", 4600.0), ("吆", 4400.0), ("噜", 4400.0), ("喔", 4000.0), ("噢", 4400.0),
            ("咯", 4400.0), ("啦", 4600.0), ("呢", 4800.0), ("哦", 4600.0), ("嘛", 4400.0),
            ("啰", 4400.0), ("呀", 4600.0), ("吧", 4400.0), ("咧", 4200.0), ("嘞", 3800.0),
            ("呗", 4000.0), ("呐", 4000.0), ("咩", 3800.0), ("啵", 3800.0), ("诶", 4400.0),
        ]
        PRE_MODAL_ANCHORS = [
            "个", "矣", "开", "倒", "过", "好", "去", "来", "係", "系", "无", "冇", "吂", "才",
            "了", "的", "话", "事", "人", "字", "时", "背", "做", "讲", "食", "用", "看",
            "方向", "情况", "问题", "软件", "课程", "意思", "样子", "下子", "罢矣", "无係",
            "著係", "可惜", "好喝", "月饼", "落背", "屋家", "自家", "咁样", "哪样", "物介",
        ]
        for anchor in PRE_MODAL_ANCHORS:
            for mp, w in MODAL_PARTICLES:
                add_gram(anchor + mp, w * 0.85)
                add_gram(anchor + mp + "$", w)
        for p1, p2 in [("矣", "哇"), ("矣", "啦"), ("矣", "噜"), ("矣", "咯"), ("矣", "吆"), ("矣", "呢"), ("矣", "哦"), ("矣", "噢"),
                       ("个", "哇"), ("个", "呢"), ("个", "啦"), ("个", "吆"), ("个", "咯"), ("个", "哦"), ("个", "噢"), ("个", "嘛"),
                       ("了", "咯"), ("了", "吧"), ("了", "呀"), ("了", "呢"), ("了", "啦"), ("了", "嘛"), ("了", "诶")]:
            add_gram(p1 + p2 + "$", 5600.0)

        # Boost core Hakka functional bigrams/trigrams directly
        CORE_HAKKA_PATTERNS = [
            ("我係", 8000), ("我系", 8000), ("吾係", 6000), ("吾系", 5000),
            ("尔係", 5000), ("汝係", 5000), ("其係", 5000), ("渠係", 5000), ("佢係", 5000),
            ("著係", 9000), ("著系", 7000), ("无係", 7000), ("无系", 6000),
            ("佟係", 5000), ("真係", 7000), ("还係", 7000), ("都係", 7000),
            ("也係", 7000), ("我个", 8000), ("吾个", 5000), ("其个", 6000), ("渠个", 6000),
            ("佢个", 6000), ("自家个", 7000), ("屋家话", 8000), ("客家话", 9000),
            ("客家人", 9000), ("亟只", 8000), ("一只", 8000), ("几只", 7000),
            ("无知得", 7000), ("无识", 7000), ("无晓", 7000), ("冇得冇", 7000),
            ("咁样子", 8000), ("哪样子", 8000), ("敢啱", 7000), ("假使", 7000),
            ("假使尔", 6000), ("假使係", 6000), ("假使系", 6000), ("尔著会", 6000),
            ("试下子", 6000), ("罢矣", 6000), ("矣哇", 5000), ("係个哇", 6000),
            ("在屋家", 6000), ("回屋家", 6000), ("用屋家话", 6000), ("查自家", 6000),
            ("爱去", 7000), ("去哪埕", 6000), ("别二埕", 6000), ("在落背", 6000),
            ("遇倒过", 6000), ("查倒个", 6000), ("听倒", 7000), ("收倒", 7000),
            ("无晓读", 6000), ("识读", 6000), ("乱读", 5000), ("有的字", 6000),
            ("去念", 5000), ("软件个", 6000), ("情况哇", 5000), ("目的係", 6000),
            ("目的系", 6000), ("学习紧", 6000), ("紧惗", 5000), ("做无成", 6000),
            ("讲个", 6000), ("有大人", 5000), ("大人个话", 5000), ("吾学习", 5000),
            ("吂曾", 7000), ("无个话", 7000), ("可无可以", 7000), ("喊做", 6000),
            # General dual-register (spoken + written + linguistics/UI) collocation anchors
            ("我挺", 5000), ("挺佩服", 4800), ("估计不是", 5200), ("不是了", 5200),
            ("就是等", 4800), ("又继续", 5500), ("继续玩", 5200), ("继续上", 4800),
            ("问了下", 5000), ("最关注", 5800), ("关注的", 5600), ("自己改", 5200),
            ("改设置", 5200), ("个人情绪", 5200), ("不同以往", 5500), ("生无可恋", 5800),
            ("第一回", 5200), ("消耗内存", 5500), ("长按", 5500), ("长按复制", 5800),
            ("搜索框", 5800), ("查询框", 5800), ("执行单", 5000), ("具有", 6500),
            ("嫉妒", 5200), ("粉店", 4800), ("开门了", 5200), ("催着走", 4800),
            ("点杯", 4800), ("瑞幸", 5200), ("到时", 5200), ("后才", 5400),
            ("才有点", 5200), ("才解冻", 4800), ("梅县", 6000), ("四县", 6000),
            ("梅县腔", 6200), ("四县腔", 6200), ("词组", 6200), ("词组卡", 5800),
            ("音典", 6000), ("客家拼音", 6200), ("国际音标", 6200), ("显示隐藏", 5800),
            ("右旁", 5200), ("其右", 5400), ("其下", 5400), ("涉及倒", 6500),
            ("读音时", 5800), ("读音数据", 5800), ("数据哪样", 5200), ("问题同", 5200),
            ("字有", 5000), ("多个读音", 5800), ("终是", 5000), ("较顺利", 5000),
            ("慢慢个", 5400), ("奏响", 5000), ("美妙", 5200), ("纷繁", 5000),
        ]
        for pat, w in CORE_HAKKA_PATTERNS:
            hakka_scores[pat] = max(hakka_scores[pat], float(w))
        print(f"[hakka-projection] projected {proj_count:,} Hakka structural collocations (unique hakka_grams={len(hakka_scores):,})")
    for spec in args.extra_dict:
        if ":" in spec and not Path(spec).is_file():
            p_str, w_str = spec.rsplit(":", 1)
            extra_w = float(w_str)
        else:
            p_str, extra_w = spec, 6.0
        n_ex = load_rime_dict(Path(p_str), hakka_scores, min_freq=1, base_scale=extra_w)
        print(f"[extra-dict] {p_str} (w={extra_w}): {n_ex:,} phrases")
    print(f"[dicts] hakka={n_hakka:,}, hakka_zon={n_zon:,}, hakka_grams={len(hakka_scores):,}")

    # Merge corpus + Hakka (cap final weight at 55,000 so ln(55000)-12 = -1.08 < 0)
    merged: dict[str, float] = dict(corpus_scores)
    for k, hv in hakka_scores.items():
        merged[k] = min(55000.0, merged.get(k, 0.0) + min(30000.0, hv))
    for key in args.inspect_gram:
        value = merged.get(key)
        rank = 1 + sum(v > value for v in merged.values()) if value is not None else None
        print(f"[inspect] {key}: score={value}, rank={rank}")

    # Guarantee all strong Hakka/personal grams survive truncation, then fill remaining budget with top corpus grams
    hakka_keep = {k for k, hv in hakka_scores.items() if hv >= 12.0}
    items = [(k, v) for k, v in merged.items() if v >= 2.0]
    items.sort(key=lambda kv: (0 if kv[0] in hakka_keep else 1, -kv[1], kv[0]))
    if len(items) > args.max_grams:
        # Keep hakka_keep (up to 25% of budget) + top overall by score
        must_keep = [kv for kv in items if kv[0] in hakka_keep][: args.max_grams // 4]
        must_keys = {k for k, _ in must_keep}
        rest = [kv for kv in items if kv[0] not in must_keys]
        rest.sort(key=lambda kv: (-kv[1], kv[0]))
        items = must_keep + rest[: args.max_grams - len(must_keep)]

    # Sort by descending weight for readability; build_grammar sorts keys internally if needed
    items.sort(key=lambda kv: (-kv[1], kv[0]))
    print(f"[final] {len(items):,} collocations (top 20): {[(k, round(v, 1)) for k, v in items[:20]]}")

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    payload = "".join(f"{k}\t{v:.4f}\n" for k, v in items)

    proc = subprocess.run(
        [str(Path(args.build_grammar).resolve()), args.lang],
        input=payload,
        text=True,
        cwd=str(out_dir),
        capture_output=True,
    )
    if proc.returncode != 0:
        sys.stderr.write(proc.stderr)
        return proc.returncode

    gram_path = out_dir / f"{args.lang}.gram"
    size_mb = gram_path.stat().st_size / (1024.0 * 1024.0)
    print(f"[done] built {gram_path} ({size_mb:.2f} MB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
