#!/usr/bin/env python3
"""
Unsupervised Gaofeng Hakka Word Discovery via PMI + Left/Right Branching Entropy
(Jin & Tanaka-Ishii, ACL 2006).

Runs purely over local authentic Gaofeng Hakka corpora (ZERO hand-added open-class words!)
to discover cohesive multi-character dialect & modern words with high internal cohesion (PMI)
and high external boundary freedom (min(H_left, H_right)).

Output: `hakka_pmi_lexicon.json` (`word -> {count, pmi, h_left, h_right, score}`).
"""
from __future__ import annotations

import json
import math
import re
from collections import Counter, defaultdict
from pathlib import Path

OUT_JSON = Path(__file__).resolve().parent / "hakka_pmi_lexicon.json"
LM_ROOT = Path.home() / ".local/share/hkrime-lm"
DOCS_ROOT = Path.home() / "Documents"

CJK_SPAN_RE = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]+")
BARE_PY_RE = re.compile(r"(?<=[\u4e00-\u9fff])[a-z]{1,6}[1-8]?(?=[\u4e00-\u9fff，。！？；：、,.!?;:\s]|$)")
YAML_FM_RE = re.compile(r"^---\n[\s\S]*?\n---\n*")


def collect_raw_hakka_spans() -> tuple[list[str], dict[str, int]]:
    spans: list[str] = []
    src_stats: dict[str, int] = {}

    def ingest_text(name: str, texts: list[str]) -> None:
        n_before = len(spans)
        for t in texts:
            cleaned = BARE_PY_RE.sub("", (t or "").replace("囥", "㔷"))
            for m in CJK_SPAN_RE.finditer(cleaned):
                seg = m.group(0)
                if len(seg) >= 2:
                    spans.append(seg)
        src_stats[name] = len(spans) - n_before

    # 1. Thesis 459 sentences
    p = LM_ROOT / "qlora/grammar_459_parsed.jsonl"
    if p.exists():
        ingest_text("grammar_459", [json.loads(ln).get("hk", "") for ln in p.read_text("utf-8").splitlines() if ln.strip()])

    # 2. Personal articles 265 sentences
    p = LM_ROOT / "qlora/personal_articles_parsed.jsonl"
    if p.exists():
        ingest_text("personal_articles", [json.loads(ln).get("text", "") for ln in p.read_text("utf-8").splitlines() if ln.strip()])

    # 3. User utterances
    p = LM_ROOT / "user_corpus/user_utterances.jsonl"
    if p.exists():
        ingest_text("user_utterances", [json.loads(ln).get("user_text", "") for ln in p.read_text("utf-8").splitlines() if ln.strip()])

    # 4. Agent Hakka corpus
    p = LM_ROOT / "clean/agent_hakka_corpus.jsonl"
    if p.exists():
        ingest_text("agent_corpus", [json.loads(ln).get("hk", "") for ln in p.read_text("utf-8").splitlines() if ln.strip()])

    # 5. SFT train assistant Hakka sentences (skip vocab-card arrows `→`)
    p = LM_ROOT / "colab_bundle/sft_train.jsonl"
    if p.exists():
        sft_texts = []
        for ln in p.read_text("utf-8").splitlines():
            if not ln.strip():
                continue
            obj = json.loads(ln)
            a = obj.get("assistant", "")
            if "→" not in a:
                sft_texts.append(a)
        ingest_text("sft_train", sft_texts)

    # 6. User's authentic Hakka markdown files in `Documents/mds` and `Documents/blogs/posts`
    md_texts = []
    for sub in (DOCS_ROOT / "mds", DOCS_ROOT / "blogs/posts"):
        if sub.exists():
            for fp in sorted(sub.glob("*.md")):
                txt = YAML_FM_RE.sub("", fp.read_text("utf-8", errors="ignore"))
                # Include files with authentic Hakka markers (`吾/尔/其/係/冇/矣/亟`)
                if sum(txt.count(k) for k in ("吾", "係", "冇", "矣", "亟", "渠")) >= 15:
                    md_texts.append(txt)
    ingest_text("user_markdown_essays", md_texts)
    return spans, src_stats


def _entropy(counter: Counter) -> float:
    tot = sum(counter.values())
    if tot <= 1:
        return 0.0
    h = 0.0
    for c in counter.values():
        p = c / tot
        h -= p * math.log(p)
    return h


def discover_words(
    spans: list[str],
    max_n: int = 4,
    min_count: int = 3,
    min_pmi: float = 2.5,
    min_entropy: float = 0.65,
) -> dict[str, dict]:
    ngram_counts: Counter = Counter()
    left_ctx: dict[str, Counter] = defaultdict(Counter)
    right_ctx: dict[str, Counter] = defaultdict(Counter)
    total_chars = 0

    for seg in spans:
        L = len(seg)
        total_chars += L
        for i in range(L):
            for n in range(1, min(max_n, L - i) + 1):
                w = seg[i : i + n]
                ngram_counts[w] += 1
                if n >= 2:
                    lc = seg[i - 1] if i > 0 else "<BOS>"
                    rc = seg[i + n] if i + n < L else "<EOS>"
                    left_ctx[w][lc] += 1
                    right_ctx[w][rc] += 1

    discovered: dict[str, dict] = {}
    for w, cnt in ngram_counts.items():
        if len(w) < 2 or cnt < min_count:
            continue
        p_w = cnt / total_chars
        # Weakest binary split PMI (standard Jin & Tanaka-Ishii cohesion metric)
        min_split_pmi = min(
            math.log(p_w / ((ngram_counts[w[:k]] / total_chars) * (ngram_counts[w[k:]] / total_chars)))
            for k in range(1, len(w))
        )
        if min_split_pmi < min_pmi:
            continue
        hl = _entropy(left_ctx[w])
        hr = _entropy(right_ctx[w])
        h_min = min(hl, hr)
        if h_min < min_entropy:
            continue
        score = min_split_pmi * h_min
        discovered[w] = {
            "count": cnt,
            "pmi": round(min_split_pmi, 3),
            "h_left": round(hl, 3),
            "h_right": round(hr, 3),
            "score": round(score, 3),
        }
    return discovered


def main() -> int:
    spans, src_stats = collect_raw_hakka_spans()
    total_chars = sum(len(s) for s in spans)
    discovered = discover_words(spans, max_n=4, min_count=3, min_pmi=2.5, min_entropy=0.65)
    payload = {
        "total_spans": len(spans),
        "total_cjk_chars": total_chars,
        "source_spans": src_stats,
        "discovered_count": len(discovered),
        "words": dict(sorted(discovered.items(), key=lambda kv: (-kv[1]["score"], -kv[1]["count"]))),
    }
    OUT_JSON.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[PMI DISCOVERY] spans={len(spans):,}, chars={total_chars:,}, discovered={len(discovered):,} -> {OUT_JSON}")
    print("  sources:", src_stats)
    top30 = list(payload["words"].items())[:30]
    print("  Top 30:", ", ".join(f"{w}({d['count']})" for w, d in top30))
    # Probe specific dialect/modern words to see if discovered ZERO-hardcoding!
    probes = ["今尾", "间阆", "铺头儿", "宿舍", "手机", "英语", "时间", "其他", "大部分", "无非", "有所", "星期六", "首先", "烦忧", "复习", "班车", "汽车站", "辅修", "收获", "按部就班", "两三", "眠床"]
    hits = {w: discovered[w]["count"] for w in probes if w in discovered}
    print("  Zero-hardcoding probe hits:", hits)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
