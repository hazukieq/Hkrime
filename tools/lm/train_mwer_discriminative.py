#!/usr/bin/env python3
"""
Stage 3: Minimum Word Error Rate (MWER, Prabhavalkar et al. 2018) Discriminative
Fine-Tuning for CharGRU-Medium on 100% REAL human 12-key & 26-key homophone
confusion N-best lists mined directly from the Rime + KenLM MKN engine.

Zero synthetic/AI-generated sentences. Zero leakage with hakka_400 / hakka_pure_50 / val.tsv.
"""
from __future__ import annotations

import argparse
import json
import math
import random
import time
from pathlib import Path

import torch
import torch.nn.functional as F

from train_char_gru_medium import eval_bilingual_val, save_ckpt
from train_tiny_gru import EOS_ID, HAKKA_ID, PAD_ID, UNK_ID, ZH_ID, TinyCharGRU, load_tsv


def levenshtein(a: str, b: str) -> int:
    if a == b:
        return 0
    if not a:
        return len(b)
    if not b:
        return len(a)
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        curr = [i] + [0] * len(b)
        for j, cb in enumerate(b, 1):
            cost = 0 if ca == cb else 1
            curr[j] = min(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
        prev = curr
    return prev[-1]


def load_mwer_groups(path: Path, vocab: dict[str, int], max_cands: int = 10):
    groups = []
    with path.open("r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except Exception:
                continue
            target = obj.get("target", "").strip()
            raw_cands = obj.get("cands", [])
            if not target or not raw_cands:
                continue
            # Build candidate list: target at index 0 + competing homophone confusions
            seen = {target}
            cands = [target]
            for c in raw_cands:
                c = c.strip()
                if c and c not in seen:
                    seen.add(c)
                    cands.append(c)
                if len(cands) >= max_cands:
                    break
            if len(cands) < 2:
                continue

            # Always train under <HAKKA> slot (since hakka schema uses lang_id=1 at runtime!)
            bos = HAKKA_ID
            seqs = [[bos] + [vocab.get(ch, UNK_ID) for ch in c] for c in cands]
            errs = [0.0] + [levenshtein(c, target) / max(1, len(target)) for c in cands[1:]]
            # Weight 12-key slightly higher since 12-key has higher homophone ambiguity
            w = 1.3 if obj.get("mode") == "12k" else 1.0
            groups.append((seqs, errs, w))
    return groups


def score_group_batch(model: TinyCharGRU, batch_groups: list, device: torch.device, tau: float, ce_weight: float):
    # Flatten all candidate sequences across all groups in the mini-batch for 1 fast GPU forward!
    flat_seqs = []
    group_slices = []
    flat_errs = []
    group_weights = []
    for seqs, errs, w in batch_groups:
        start = len(flat_seqs)
        flat_seqs.extend(seqs)
        group_slices.append((start, len(flat_seqs)))
        flat_errs.append(errs)
        group_weights.append(w)

    max_len = max(len(s) for s in flat_seqs) - 1
    bsz = len(flat_seqs)
    xs = torch.full((bsz, max_len), PAD_ID, dtype=torch.long)
    ys = torch.full((bsz, max_len), PAD_ID, dtype=torch.long)
    lens = torch.zeros(bsz, dtype=torch.float32)
    for i, s in enumerate(flat_seqs):
        L = len(s) - 1
        xs[i, :L] = torch.tensor(s[:-1], dtype=torch.long)
        ys[i, :L] = torch.tensor(s[1:], dtype=torch.long)
        lens[i] = float(L)

    xs = xs.to(device, non_blocking=True)
    ys = ys.to(device, non_blocking=True)
    lens = lens.to(device, non_blocking=True)

    with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=(device.type == "cuda")):
        logits, _ = model(xs)
        logp = F.log_softmax(logits.float(), dim=-1)
        tok_lp = logp.gather(-1, ys.unsqueeze(-1)).squeeze(-1)
        mask = (ys != PAD_ID).float()
        # Length-normalized avg log-prob — exact match to neural_lm.cc's avg_lps!
        avg_lp = (tok_lp * mask).sum(dim=1) / lens.clamp(min=1.0)

    total_mwer = torch.tensor(0.0, device=device)
    total_ce = torch.tensor(0.0, device=device)
    hits = 0
    for (st, ed), errs, gw in zip(group_slices, flat_errs, group_weights):
        s_g = avg_lp[st:ed]
        e_g = torch.tensor(errs, dtype=torch.float32, device=device)
        probs = F.softmax(tau * s_g, dim=0)
        mean_e = e_g.mean()
        # Prabhavalkar et al. (2018) MWER objective with mean-error baseline
        mwer = (probs * (e_g - mean_e)).sum()
        total_mwer = total_mwer + gw * mwer
        total_ce = total_ce - gw * s_g[0]  # NLL of true target (index 0)
        if int(s_g.argmax().item()) == 0:
            hits += 1

    n = float(len(batch_groups))
    loss = (total_mwer / n) + ce_weight * (total_ce / n)
    return loss, float(total_mwer.item() / n), hits


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--init-ckpt", type=Path, default=Path.home() / ".local/share/hkrime-lm/models/char_gru_medium_adapt.pt")
    ap.add_argument("--vocab", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/vocab_medium.json")
    ap.add_argument("--val-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/val.tsv")
    ap.add_argument("--mwer-jsonl", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/mwer_nbest_real.jsonl")
    ap.add_argument("--out-ckpt", type=Path, default=Path.home() / ".local/share/hkrime-lm/models/char_gru_medium_mwer.pt")
    ap.add_argument("--epochs", type=int, default=6)
    ap.add_argument("--groups-per-batch", type=int, default=24)
    ap.add_argument("--lr", type=float, default=8e-5)
    ap.add_argument("--tau", type=float, default=2.0)
    ap.add_argument("--ce-weight", type=float, default=0.35)
    args = ap.parse_args()

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    vocab: dict[str, int] = json.loads(args.vocab.read_text(encoding="utf-8"))
    val_rows = load_tsv(args.val_tsv)

    ckpt = torch.load(args.init_ckpt, map_location="cpu", weights_only=True)
    model = TinyCharGRU(
        vocab_size=int(ckpt["vocab_size"]),
        embed_dim=int(ckpt["embed_dim"]),
        hidden_dim=int(ckpt["hidden_dim"]),
        num_layers=int(ckpt["num_layers"]),
        dropout=0.08,
    ).to(device)
    model.load_state_dict(ckpt["state_dict"])

    groups = load_mwer_groups(args.mwer_jsonl, vocab)
    rng = random.Random(42)
    rng.shuffle(groups)
    split = int(len(groups) * 0.92)
    tr_groups, va_groups = groups[:split], groups[split:]
    print(f"[mwer] loaded {len(groups):,} real N-best groups (train={len(tr_groups):,}, val={len(va_groups):,})", flush=True)

    all_ppl0, zh_ppl0, hk_ppl0 = eval_bilingual_val(model, val_rows, vocab, device)
    model.eval()
    with torch.no_grad():
        va_hits0 = 0
        for i in range(0, len(va_groups), 64):
            _, _, h = score_group_batch(model, va_groups[i : i + 64], device, args.tau, args.ce_weight)
            va_hits0 += h
    print(f"[mwer init] val_ppl={all_ppl0:.2f} (zh={zh_ppl0:.2f}, hk={hk_ppl0:.2f}) nbest_top1={va_hits0}/{len(va_groups)} ({100*va_hits0/max(1,len(va_groups)):.1f}%)", flush=True)

    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    n_steps = args.epochs * math.ceil(len(tr_groups) / args.groups_per_batch)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=max(1, n_steps), eta_min=args.lr * 0.1)

    best_score = -1e9
    t0 = time.time()
    for ep in range(1, args.epochs + 1):
        rng.shuffle(tr_groups)
        model.train()
        tr_hits = 0
        tr_mwer = 0.0
        n_b = 0
        for i in range(0, len(tr_groups), args.groups_per_batch):
            batch = tr_groups[i : i + args.groups_per_batch]
            opt.zero_grad(set_to_none=True)
            loss, mwer_v, hits = score_group_batch(model, batch, device, args.tau, args.ce_weight)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            tr_hits += hits
            tr_mwer += mwer_v
            n_b += 1

        all_ppl, zh_ppl, hk_ppl = eval_bilingual_val(model, val_rows, vocab, device)
        model.eval()
        with torch.no_grad():
            va_hits = 0
            for i in range(0, len(va_groups), 64):
                _, _, h = score_group_batch(model, va_groups[i : i + 64], device, args.tau, args.ce_weight)
                va_hits += h
        va_acc = 100.0 * va_hits / max(1, len(va_groups))
        tr_acc = 100.0 * tr_hits / max(1, len(tr_groups))
        print(
            f"[mwer ep {ep}/{args.epochs}] tr_top1={tr_acc:.1f}% va_top1={va_acc:.1f}% "
            f"val_ppl={all_ppl:.2f} (zh={zh_ppl:.2f}, hk={hk_ppl:.2f}) ({time.time()-t0:.0f}s)",
            flush=True,
        )
        if va_acc > best_score:
            best_score = va_acc
            save_ckpt(
                model,
                args.out_ckpt,
                {"stage": "mwer", "epoch": ep, "va_top1": va_acc, "val_ppl": all_ppl, "zh_ppl": zh_ppl, "hk_ppl": hk_ppl},
            )

    print(f"[mwer DONE] best va_top1={best_score:.1f}% -> {args.out_ckpt}")


if __name__ == "__main__":
    main()
