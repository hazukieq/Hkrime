"""Offline contextual multi-POS harvester powered by HanLP 2.x (CTB tagset).

Runs locally on GPU over Mandarin reference sentences (zero runtime dependency
for `gaofeng_grammar`), aggregates high-confidence contextual multi-POS tags
(e.g. `研究 v|n`, `理想 a|n`, `后续 d|n`, `增进 v`), and writes an auditable
supplement table `hanlp_std_pos.txt` consumed by `build_static_pos.py` at lowest
priority (never overriding curated dialect core or `dialect_kb.sqlite` entries).
"""

from __future__ import annotations

import argparse
import random
import re
import time
from collections import Counter, defaultdict
from pathlib import Path

CJK_RE = re.compile(r"^[\u4e00-\u9fff]{2,4}$")

# CTB POS -> gaofeng_static_pos tag
CTB_TO_STATIC = {
    "VV": "v",
    "VA": "a",
    "JJ": "a",
    "NN": "n",
    "NR": "n",
    "NT": "t",
    "AD": "d",
    "P": "p",
    "CC": "c",
    "CS": "c",
    "ON": "o",
}

# Only harvest open-class & safe adverb/prep/conj tags; never harvest pronouns/nums/classifiers/particles.
ALLOWED_TAGS = frozenset({"v", "a", "n", "t", "d", "p", "c", "o"})

# Characters belonging to Hakka/Mandarin closed-class boundaries that must never be fused
# (matches morph_lattice.py's closed-class guard so HanLP only enriches pure content words).
FORBIDDEN_CHARS = frozenset(
    "个矣係系冇吂莫著哪的了把被您别紧稳倒齐噻过吾尔汝渠俺咱么啥嘛呢吧呀啊啦唔佢乜睇"
    "我你他她它又也都就才很太不没来去开在对从向往为给和与或但而因所如若让这那"
)
NUM_PREFIX = frozenset("一二两三四五六七八九十几每各")
CLF_CHARS = frozenset("岁棵只条块件本张把间座倍寸尺斤两克米升斗担日年月点分秒次摆帮幅家口群堆批组套双对副碗杯瓶袋箱盒包桶")

DEFAULT_CORPUS = Path.home() / ".local/share/hkrime-lm/clean/qwen3_14b_gold_200k.tsv"
OUT_PATH = Path(__file__).resolve().parent / "hanlp_std_pos.txt"


def load_mandarin_sentences(corpus_path: Path, limit: int, seed: int) -> list[str]:
    sents: list[str] = []
    seen: set[str] = set()
    for ln in corpus_path.read_text(encoding="utf-8").splitlines():
        parts = ln.split("\t")
        if len(parts) < 3:
            continue
        zh = parts[2].strip()
        if not (6 <= len(zh) <= 60) or zh in seen:
            continue
        seen.add(zh)
        sents.append(zh)
    rng = random.Random(seed)
    if len(sents) > limit:
        sents = rng.sample(sents, limit)
    return sents


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", type=Path, default=DEFAULT_CORPUS)
    ap.add_argument("--limit", type=int, default=30000)
    ap.add_argument("--batch-size", type=int, default=256)
    ap.add_argument("--seed", type=int, default=2026)
    ap.add_argument("--min-total", type=int, default=5)
    ap.add_argument("--min-tag-count", type=int, default=3)
    ap.add_argument("--min-tag-ratio", type=float, default=0.20)
    ap.add_argument("--out", type=Path, default=OUT_PATH)
    args = ap.parse_args()

    import hanlp

    sents = load_mandarin_sentences(args.corpus, args.limit, args.seed)
    print(f"Loaded {len(sents)} unique Mandarin sentences from {args.corpus}")

    t0 = time.time()
    mtl = hanlp.load(
        hanlp.pretrained.mtl.CLOSE_TOK_POS_NER_SRL_DEP_SDP_CON_ELECTRA_SMALL_ZH
    )
    print(f"Loaded HanLP model in {time.time() - t0:.2f}s")

    counts: dict[str, Counter[str]] = defaultdict(Counter)
    t1 = time.time()
    for i in range(0, len(sents), args.batch_size):
        batch = sents[i : i + args.batch_size]
        res = mtl(batch, tasks=["tok/fine", "pos/ctb"])
        for toks, poss in zip(res["tok/fine"], res["pos/ctb"]):
            for w, p in zip(toks, poss):
                mapped = CTB_TO_STATIC.get(p)
                if not mapped or not CJK_RE.match(w):
                    continue
                if any(ch in FORBIDDEN_CHARS for ch in w):
                    continue
                if len(w) == 2 and w[0] in NUM_PREFIX and w[1] in CLF_CHARS:
                    continue
                counts[w][mapped] += 1
        if (i // args.batch_size) % 20 == 0:
            done = min(i + args.batch_size, len(sents))
            print(f"  processed {done}/{len(sents)} ({time.time() - t1:.1f}s)")

    print(f"Finished tagging in {time.time() - t1:.1f}s; raw vocab={len(counts)}")

    lines: list[str] = []
    for w in sorted(counts):
        c = counts[w]
        total = sum(c.values())
        min_req = args.min_total if len(w) == 2 else max(args.min_total * 2, 10)
        if total < min_req:
            continue
        tags = [
            tag
            for tag, cnt in c.most_common()
            if tag in ALLOWED_TAGS
            and cnt >= args.min_tag_count
            and (cnt / total) >= args.min_tag_ratio
        ]
        if not tags:
            continue
        # For 3-4 char words, only keep clean nominal/adjectival/adverbial/verbal idioms (no p/c)
        if len(w) >= 3 and any(t in ("p", "c") for t in tags):
            continue
        lines.append(f"{w} {total} {'|'.join(tags)}")

    args.out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {len(lines)} high-confidence HanLP multi-POS entries to {args.out}")


if __name__ == "__main__":
    main()
