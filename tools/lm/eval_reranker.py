#!/usr/bin/env python3
"""
Evaluate Route B (Tiny Char-GRU) + Route A (Feature-Fusion MLP Reranker) on held-out
personal Mandarin (9-key) and Hakka (12-key) validation sentences.

Scenarios tested (simulating librime Top-32 recall -> neural reranking):
  1. 9-key 2..4-key pure initial-only (首拼) word disambiguation with real prefix context
  2. 9-key 2-key full-syllable single char vs 2-key abbrev word collision (e.g. de->的 vs 地方/等等, wo->我 vs 我们)
  3. 12-key Hakka multi-key candidate disambiguation (full + abbrev + core single chars like ge->个)

Privacy: reads only local ~/.local/share/hkrime-lm/ and prints only aggregate metrics.
"""

from __future__ import annotations

import argparse
import json
import math
import random
import re
import time
from collections import defaultdict
from pathlib import Path

import torch
import torch.nn as nn
import torch.nn.functional as F

from train_tiny_gru import EOS_ID, HAKKA_ID, PAD_ID, UNK_ID, ZH_ID, TinyCharGRU

CJK_RE = re.compile(r"[\u3400-\u9fff\uF900-\uFAFF]")

T9_MAP = {
    **{c: "2" for c in "abc"},
    **{c: "3" for c in "def"},
    **{c: "4" for c in "ghi"},
    **{c: "5" for c in "jkl"},
    **{c: "6" for c in "mno"},
    **{c: "7" for c in "pqrs"},
    **{c: "8" for c in "tuv"},
    **{c: "9" for c in "wxyz"},
}

HAKKA12_MAP = {
    **{c: "a" for c in "abc"},
    **{c: "e" for c in "def"},
    **{c: "i" for c in "ghi"},
    **{c: "5" for c in "kl"},
    **{c: "4" for c in "mno"},
    **{c: "7" for c in "ps"},
    **{c: "9" for c in "qt"},
    **{c: "3" for c in "uvr"},
    **{c: "8" for c in "zj"},
}


def encode_t9(s: str) -> str:
    return "".join(T9_MAP.get(c, "") for c in s.lower())


def encode_hakka12_syllable(syl: str) -> str:
    s = syl.lower()
    out = []
    i = 0
    if s.startswith("th"):
        out.append("w")
        i = 2
    elif s.startswith("ng"):
        out.append("1")
        i = 2
    elif s.startswith("nz"):
        out.append("y")
        i = 2
    while i < len(s):
        c = HAKKA12_MAP.get(s[i], "")
        if not c:
            return ""
        out.append(c)
        i += 1
    return "".join(out)


def hakka12_initial_key(syl: str) -> str:
    s = syl.lower()
    if s.startswith("th"):
        return "w"
    if s.startswith("ng"):
        return "1"
    if s.startswith("nz"):
        return "y"
    return HAKKA12_MAP.get(s[:1], "")


class Lexicon:
    """Simulates librime Top-K recall for full-code and initial-only multi-key queries."""

    def __init__(self) -> None:
        # word -> (freq, list of syllables)
        self.word_info: dict[str, tuple[int, list[str]]] = {}
        # code -> list of (word, freq, match_type)  match_type: 0=full, 1=abbrev
        self.by_code: dict[str, list[tuple[str, int, int]]] = defaultdict(list)

    def load_rime_dict(self, paths: list[Path], mode: str, max_words: int = 80000) -> None:
        raw: dict[str, tuple[int, list[str]]] = {}
        for p in paths:
            if not p.exists():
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
                    parts = s.split("\t")
                    if len(parts) < 2:
                        continue
                    w = parts[0].strip()
                    if not (1 <= len(w) <= 4) or len(CJK_RE.findall(w)) != len(w):
                        continue
                    syls = parts[1].strip().split()
                    if len(syls) != len(w):
                        continue
                    freq = 100
                    if len(parts) >= 3:
                        try:
                            freq = max(1, int(float(parts[2])))
                        except ValueError:
                            freq = 100
                    if w not in raw or freq > raw[w][0]:
                        raw[w] = (freq, syls)

        # Keep top words by freq + all single chars
        singles = [(w, v) for w, v in raw.items() if len(w) == 1]
        multis = sorted([(w, v) for w, v in raw.items() if len(w) >= 2], key=lambda x: x[1][0], reverse=True)[:max_words]
        for w, (freq, syls) in singles + multis:
            self.word_info[w] = (freq, syls)
            if mode == "t9":
                full_code = "".join(encode_t9(sy) for sy in syls)
                init_code = "".join(encode_t9(sy[:1]) for sy in syls)
            else:
                full_code = "".join(encode_hakka12_syllable(sy) for sy in syls)
                init_code = "".join(hakka12_initial_key(sy) for sy in syls)
            if full_code:
                self.by_code[full_code].append((w, freq, 0))
            if len(w) >= 2 and init_code and init_code != full_code:
                self.by_code[init_code].append((w, freq, 1))

        # Sort each bucket by librime-like static score (full > slight abbrev penalty, then log freq)
        for code, items in self.by_code.items():
            dedup: dict[str, tuple[int, int]] = {}
            for w, freq, mtype in items:
                prev = dedup.get(w)
                if prev is None or mtype < prev[1] or (mtype == prev[1] and freq > prev[0]):
                    dedup[w] = (freq, mtype)
            ranked = [(w, freq, mtype) for w, (freq, mtype) in dedup.items()]
            ranked.sort(key=lambda x: math.log(x[1] + 1.0) - (1.2 if x[2] == 1 else 0.0), reverse=True)
            self.by_code[code] = ranked[:64]


class FusionMLP(nn.Module):
    """Route A: Tiny 2-layer feature fusion reranker (< 200 params)."""

    def __init__(self, in_dim: int = 9, hidden: int = 16):
        super().__init__()
        self.net = nn.Sequential(
            nn.Linear(in_dim, hidden),
            nn.ReLU(),
            nn.Linear(hidden, 1),
        )

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        return self.net(x).squeeze(-1)


@torch.no_grad()
def score_candidates_gru(
    model: TinyCharGRU,
    vocab: dict[str, int],
    lang: str,
    prefix: str,
    candidates: list[tuple[str, int, int]],
    device: torch.device,
) -> list[tuple[float, float]]:
    """Return [(avg_logp, first_char_logp)] for each candidate using incremental GRU state."""
    bos = HAKKA_ID if lang == "HAKKA" else ZH_ID
    pref_ids = [bos] + [vocab.get(ch, UNK_ID) for ch in prefix[-24:]]
    x_pref = torch.tensor([pref_ids], dtype=torch.long, device=device)
    logits_pref, h_pref = model(x_pref)
    first_logp_vec = F.log_softmax(logits_pref[0, -1], dim=-1)

    results: list[tuple[float, float]] = []
    # Batch multi-char candidates for fast GPU/CPU scoring
    multi_indices: list[int] = []
    multi_seqs: list[list[int]] = []
    for idx, (word, _, _) in enumerate(candidates):
        ids = [vocab.get(ch, UNK_ID) for ch in word]
        c0_lp = first_logp_vec[ids[0]].item()
        if len(ids) == 1:
            results.append((c0_lp, c0_lp))
        else:
            results.append((c0_lp, c0_lp))
            multi_indices.append(idx)
            multi_seqs.append(ids)

    if multi_seqs:
        max_l = max(len(s) for s in multi_seqs) - 1
        B = len(multi_seqs)
        xs = torch.full((B, max_l), PAD_ID, dtype=torch.long, device=device)
        for bi, s in enumerate(multi_seqs):
            for j in range(len(s) - 1):
                xs[bi, j] = s[j]
        h_rep = h_pref.expand(-1, B, -1).contiguous()
        logits_m, _ = model(xs, h_rep)
        logp_m = F.log_softmax(logits_m, dim=-1)
        for bi, orig_idx in enumerate(multi_indices):
            ids = multi_seqs[bi]
            c0_lp = results[orig_idx][1]
            tot = c0_lp
            for j in range(len(ids) - 1):
                tot += logp_m[bi, j, ids[j + 1]].item()
            results[orig_idx] = (tot / len(ids), c0_lp)
    return results


def build_feature_matrix(
    candidates: list[tuple[str, int, int]],
    lm_scores: list[tuple[float, float]],
    is_t9: bool,
) -> torch.Tensor:
    max_logf = max((math.log(c[1] + 1.0) for c in candidates), default=1.0)
    max_avg_lp = max((s[0] for s in lm_scores), default=0.0)
    max_c0_lp = max((s[1] for s in lm_scores), default=0.0)
    feats = []
    for (word, freq, mtype), (avg_lp, c0_lp) in zip(candidates, lm_scores):
        logf = math.log(freq + 1.0)
        feats.append([
            avg_lp / 10.0,
            c0_lp / 10.0,
            (avg_lp - max_avg_lp) / 10.0,
            (c0_lp - max_c0_lp) / 10.0,
            logf / 15.0,
            (logf - max_logf) / 10.0,
            1.0 if mtype == 1 else 0.0,
            1.0 if len(word) == 1 else 0.0,
            min(len(word), 4) / 4.0 if is_t9 else (min(len(word), 4) / 4.0) * 0.8,
        ])
    return torch.tensor(feats, dtype=torch.float32)


def sample_queries(
    sentences: list[str],
    lex: Lexicon,
    mode: str,
    query_type: str,
    max_queries: int,
    seed: int = 42,
) -> list[tuple[str, str, list[tuple[str, int, int]], int]]:
    """
    Generate realistic (prefix, target_word, candidates, gold_idx) queries.
    query_type:
      - 'abbrev': 2..4-char word typed via pure initial-only keys
      - 'collision2': 2-key code where BOTH full-syllable single chars (e.g. de->的, wo->我)
                      and 2-char abbrev words compete
      - 'hakka_mix': Hakka 12-key mix of full-code & abbrev words
    """
    rng = random.Random(seed)
    sents = list(sentences)
    rng.shuffle(sents)
    queries: list[tuple[str, str, list[tuple[str, int, int]], int]] = []

    for sent in sents:
        if len(queries) >= max_queries:
            break
        n = len(sent)
        positions = list(range(0, n))
        rng.shuffle(positions)
        picked = 0
        for pos in positions:
            if picked >= 2 or len(queries) >= max_queries:
                break
            prefix = sent[:pos]
            if query_type == "abbrev":
                for wlen in (2, 3, 4):
                    w = sent[pos : pos + wlen]
                    if len(w) != wlen or w not in lex.word_info:
                        continue
                    _, syls = lex.word_info[w]
                    code = "".join(encode_t9(sy[:1]) for sy in syls) if mode == "t9" else "".join(hakka12_initial_key(sy) for sy in syls)
                    cands = lex.by_code.get(code, [])[:32]
                    gold_idx = next((i for i, c in enumerate(cands) if c[0] == w), -1)
                    if gold_idx >= 0 and len(cands) >= 3:
                        queries.append((prefix, w, cands, gold_idx))
                        picked += 1
                        break
            elif query_type == "collision2":
                # Either 1-char full syllable of code len 2 (e.g. de/wo/le/ta) OR 2-char abbrev of code len 2
                w1 = sent[pos : pos + 1]
                w2 = sent[pos : pos + 2]
                target = None
                code = ""
                if len(w2) == 2 and w2 in lex.word_info and rng.random() < 0.5:
                    _, syls = lex.word_info[w2]
                    c = "".join(encode_t9(sy[:1]) for sy in syls)
                    if len(c) == 2:
                        target, code = w2, c
                if target is None and len(w1) == 1 and w1 in lex.word_info:
                    _, syls = lex.word_info[w1]
                    c = encode_t9(syls[0])
                    if len(c) == 2:
                        target, code = w1, c
                if target and code:
                    cands = lex.by_code.get(code, [])[:32]
                    has_single = any(len(c[0]) == 1 for c in cands)
                    has_abbrev = any(c[2] == 1 for c in cands)
                    gold_idx = next((i for i, c in enumerate(cands) if c[0] == target), -1)
                    if has_single and has_abbrev and gold_idx >= 0:
                        queries.append((prefix, target, cands, gold_idx))
                        picked += 1
            elif query_type == "hakka_mix":
                for wlen in (2, 1):
                    w = sent[pos : pos + wlen]
                    if len(w) != wlen or w not in lex.word_info:
                        continue
                    _, syls = lex.word_info[w]
                    code = "".join(encode_hakka12_syllable(sy) for sy in syls) if wlen == 1 else "".join(hakka12_initial_key(sy) for sy in syls)
                    cands = lex.by_code.get(code, [])[:32]
                    gold_idx = next((i for i, c in enumerate(cands) if c[0] == w), -1)
                    if gold_idx >= 0 and len(cands) >= 2:
                        queries.append((prefix, w, cands, gold_idx))
                        picked += 1
                        break
    return queries


def eval_queries(
    name: str,
    queries: list[tuple[str, str, list[tuple[str, int, int]], int]],
    model: TinyCharGRU,
    mlp: FusionMLP,
    vocab: dict[str, int],
    lang: str,
    is_t9: bool,
    device: torch.device,
) -> dict[str, float]:
    n = len(queries)
    if n == 0:
        return {"n": 0}
    base_t1 = base_t3 = 0
    gru_t1 = gru_t3 = 0
    fus_t1 = fus_t3 = 0
    mlp.eval()
    with torch.no_grad():
        for prefix, target, cands, gold_idx in queries:
            if gold_idx == 0:
                base_t1 += 1
            if gold_idx < 3:
                base_t3 += 1

            lm_scores = score_candidates_gru(model, vocab, lang, prefix, cands, device)
            # Pure GRU order
            gru_order = sorted(range(len(cands)), key=lambda i: lm_scores[i][0], reverse=True)
            g_rank = gru_order.index(gold_idx)
            if g_rank == 0:
                gru_t1 += 1
            if g_rank < 3:
                gru_t3 += 1

            # Route B + Route A Fusion MLP order
            feats = build_feature_matrix(cands, lm_scores, is_t9)
            f_scores = mlp(feats).tolist()
            fus_order = sorted(range(len(cands)), key=lambda i: f_scores[i], reverse=True)
            f_rank = fus_order.index(gold_idx)
            if f_rank == 0:
                fus_t1 += 1
            if f_rank < 3:
                fus_t3 += 1

    res = {
        "n": n,
        "baseline_top1": round(base_t1 / n * 100, 2),
        "baseline_top3": round(base_t3 / n * 100, 2),
        "gru_only_top1": round(gru_t1 / n * 100, 2),
        "gru_only_top3": round(gru_t3 / n * 100, 2),
        "fusion_top1": round(fus_t1 / n * 100, 2),
        "fusion_top3": round(fus_t3 / n * 100, 2),
    }
    print(f"[{name}] n={n:4d} | Static Top1={res['baseline_top1']:5.1f}% (Top3={res['baseline_top3']:5.1f}%)"
          f" | GRU-only Top1={res['gru_only_top1']:5.1f}% (Top3={res['gru_only_top3']:5.1f}%)"
          f" | Fusion(B+A) Top1={res['fusion_top1']:5.1f}% (Top3={res['fusion_top3']:5.1f}%)")
    return res


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lm-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm")
    ap.add_argument("--assets-dir", type=Path, default=Path("hkrime/app/src/main/assets/rime"))
    args = ap.parse_args()

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model_dir = args.lm_dir / "models"
    clean_dir = args.lm_dir / "clean"

    vocab = json.loads((model_dir / "vocab.json").read_text(encoding="utf-8"))
    ckpt = torch.load(model_dir / "tiny_gru.pt", map_location=device, weights_only=True)
    model = TinyCharGRU(
        vocab_size=ckpt["vocab_size"],
        embed_dim=ckpt["embed_dim"],
        hidden_dim=ckpt["hidden_dim"],
        num_layers=ckpt["num_layers"],
        dropout=0.0,
    ).to(device)
    model.load_state_dict(ckpt["state_dict"])
    model.eval()

    # Load lexicons
    t0 = time.time()
    zh_lex = Lexicon()
    zh_lex.load_rime_dict(
        [args.assets_dir / "cn_dicts/8105.dict.yaml", args.assets_dir / "cn_dicts/base.dict.yaml"],
        mode="t9",
        max_words=60000,
    )
    hk_lex = Lexicon()
    hk_lex.load_rime_dict(
        [args.assets_dir / "hakka.dict.yaml", args.assets_dir / "hakka_zon.dict.yaml"],
        mode="hakka12",
        max_words=40000,
    )
    print(f"[lexicon] loaded in {time.time() - t0:.1f}s (zh_codes={len(zh_lex.by_code):,}, hk_codes={len(hk_lex.by_code):,})")

    def load_sents(path: Path) -> tuple[list[str], list[str]]:
        zh, hk = [], []
        with path.open("r", encoding="utf-8") as f:
            for line in f:
                parts = line.rstrip("\r\n").split("\t")
                if len(parts) < 4 or parts[1].endswith("_dict"):
                    continue
                if parts[0] == "HAKKA":
                    hk.append(parts[3])
                else:
                    zh.append(parts[3])
        return zh, hk

    tr_zh, tr_hk = load_sents(clean_dir / "train.tsv")
    va_zh, va_hk = load_sents(clean_dir / "val.tsv")

    # Build Route A MLP training samples from train split (2500 queries, fast!)
    mlp_train_q = (
        [(q, "ZH", True) for q in sample_queries(tr_zh, zh_lex, "t9", "abbrev", 1200, seed=1)]
        + [(q, "ZH", True) for q in sample_queries(tr_zh, zh_lex, "t9", "collision2", 1200, seed=2)]
        + [(q, "HAKKA", False) for q in sample_queries(tr_hk, hk_lex, "hakka12", "hakka_mix", 300, seed=3)]
    )
    mlp_feats: list[tuple[torch.Tensor, int]] = []
    for (prefix, _, cands, gold_idx), lang, is_t9 in mlp_train_q:
        lm_scores = score_candidates_gru(model, vocab, lang, prefix, cands, device)
        mlp_feats.append((build_feature_matrix(cands, lm_scores, is_t9), gold_idx))

    mlp = FusionMLP(in_dim=9, hidden=16)
    opt = torch.optim.Adam(mlp.parameters(), lr=1e-2, weight_decay=1e-4)
    rng = random.Random(42)
    for ep in range(15):
        rng.shuffle(mlp_feats)
        for feats, gold_idx in mlp_feats:
            opt.zero_grad()
            scores = mlp(feats)
            loss = F.cross_entropy(scores.unsqueeze(0), torch.tensor([gold_idx]))
            loss.backward()
            opt.step()
    torch.save(mlp.state_dict(), model_dir / "fusion_mlp.pt")

    # Evaluate on held-out validation sentences!
    q_abbrev = sample_queries(va_zh, zh_lex, "t9", "abbrev", 800, seed=10)
    q_coll2 = sample_queries(va_zh, zh_lex, "t9", "collision2", 800, seed=11)
    q_hk = sample_queries(va_hk, hk_lex, "hakka12", "hakka_mix", 200, seed=12)

    eval_queries("9-key 2..4键纯首拼整词 (val)", q_abbrev, model, mlp, vocab, "ZH", True, device)
    eval_queries("9-key 2键全拼单字vs首拼词 (val)", q_coll2, model, mlp, vocab, "ZH", True, device)
    eval_queries("12-key 客语混合消歧 (val)", q_hk, model, mlp, vocab, "HAKKA", False, device)

    # Benchmark CPU single-query latency (simulating phone single-thread CPU!)
    model_cpu = model.to("cpu").eval()
    sample_batch = q_abbrev[:50]
    t_cpu = time.perf_counter()
    for prefix, _, cands, _ in sample_batch:
        lm_scores = score_candidates_gru(model_cpu, vocab, "ZH", prefix, cands, torch.device("cpu"))
        feats = build_feature_matrix(cands, lm_scores, True)
        _ = mlp(feats)
    avg_ms = (time.perf_counter() - t_cpu) * 1000.0 / max(1, len(sample_batch))
    print(f"[cpu-bench] PyTorch FP32 single-query (prefix + Top-32 rerank): {avg_ms:.2f} ms/query")


if __name__ == "__main__":
    main()
