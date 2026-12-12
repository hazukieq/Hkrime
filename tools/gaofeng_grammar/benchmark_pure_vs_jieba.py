#!/usr/bin/env python3
"""
A/B Benchmark: Mode A (`oov_mode="pure"`, static POS, no jieba segmentation) vs Mode B (`oov_mode="jieba_fallback"`)
on real authoritative Gaofeng Hakka corpora (`高峰镇客家方言语法例句.md` & `personal_articles_parsed.jsonl`).
"""
from __future__ import annotations

import json
import sys
import time
from collections import Counter
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent.parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from gaofeng_grammar import GaofengGrammarEngine
from dialect_compiler.paper_examples import load_paper_examples

G459 = Path.home() / "Documents/texs/高峰客家话研究论文/高峰镇客家方言语法例句.md"
ART265 = Path.home() / ".local/share/hkrime-lm/qlora/personal_articles_parsed.jsonl"


def run_bench(name: str, sentences: list[str], eng_a: GaofengGrammarEngine, eng_b: GaofengGrammarEngine) -> None:
    print(f"\n==================== A/B BENCHMARK: {name} (N={len(sentences)}) ====================")
    for label, eng in (("Mode A (pure, static POS)", eng_a), ("Mode B (jieba_fallback)   ", eng_b)):
        t0 = time.perf_counter()
        st_cnt = Counter()
        err_cnt = Counter()
        total_cjk = 0
        total_oov = 0
        clauses = structured = multi_pos = 0
        constructions = Counter()
        fired = set()
        for s in sentences:
            r = eng.analyze(s)
            st_cnt[r.status.value] += 1
            total_cjk += r.checked_cjk_chars
            total_oov += r.oov_cjk_chars
            for cl in r.clauses:
                clauses += 1
                structured += bool(cl.constituents)
                constructions.update(node.label for node in cl.constituents)
                for co in cl.cohorts:
                    multi_pos += len({rd.pos for rd in co.readings}) > 1
                    fired.update(t.split(":")[1].split("(")[0] for t in co.trace
                                 if t.startswith(("SELECT:", "REMOVE:")))
            for e in r.errors:
                err_cnt[e.rule_id] += 1
        dt_ms = (time.perf_counter() - t0) * 1000
        print(
            f"  {label} | {dt_ms:6.1f} ms ({dt_ms/max(1,len(sentences)):.2f} ms/sent) | "
            f"status={dict(st_cnt)} | oov_cjk={total_oov}/{total_cjk} ({total_oov/max(1,total_cjk)*100:.1f}%)"
        )
        print(f"    clauses with nodes={structured}/{clauses}, multiple POS={multi_pos}, "
              f"CG pruning rules fired={len(fired)}/{len(eng.cg.rules)}")
        print("    construction counts", dict(constructions))
        if err_cnt:
            print(f"    top diagnostics: {err_cnt.most_common(6)}")

    # Print concrete status differences between A and B
    diffs = []
    for s in sentences:
        ra = eng_a.analyze(s)
        rb = eng_b.analyze(s)
        if ra.status != rb.status:
            diffs.append((s[:48], ra.status.value, [e.rule_id for e in ra.errors], rb.status.value, [e.rule_id for e in rb.errors]))
    print(f"  Status diffs (A vs B): {len(diffs)}")
    for d in diffs[:5]:
        print(f"    {d[0]} | A={d[1]}{d[2]} vs B={d[3]}{d[4]}")


def main() -> int:
    eng_a = GaofengGrammarEngine(oov_mode="pure")
    eng_b = GaofengGrammarEngine(oov_mode="jieba_fallback")

    examples = load_paper_examples(G459)
    g459_sents = [row["hk_body"] for row in examples]
    print("Source SHA-256", examples[0]["source_sha256"],
          "editorial notes", [(row["num"], row["field_lines"]["hk"], row["hk_note_span"])
                              for row in examples if row["hk_note_span"]])

    art_sents = [
        json.loads(ln).get("text", "").strip().replace("囥", "㔷")
        for ln in ART265.read_text(encoding="utf-8").splitlines()
        if ln.strip()
    ]
    art_sents = [s for s in art_sents if s and "□" not in s]

    run_bench("Thesis 459 Grammar Sentences", g459_sents, eng_a, eng_b)
    run_bench("Native 265 Modern Articles", art_sents, eng_a, eng_b)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
