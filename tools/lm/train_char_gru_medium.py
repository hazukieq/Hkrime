#!/usr/bin/env python3
"""
Train CharGRU-Medium (vocab=9000, embed=256, hidden=384, layers=2, ~4.2 MB INT8)
in two clean stages:
  Stage 1 (--stage pretrain): Massive modern Chinese streaming pretraining on
      pretrain_tokens.u16 (hundreds of millions of CJK chars, bf16 AMP on GPU).
  Stage 2 (--stage adapt): Bilingual (<ZH> + <HAKKA>) register adaptation with
      massive modern replay + personal/Hakka/thesis/Qwen-v3-distilled data so
      the model learns dialect-vs-Mandarin switching without forgetting general Chinese.

Directly compatible with export_hklm_v2.py and rime-jni/glue/neural_lm.cc (HKLM v2).
"""
from __future__ import annotations

import argparse
import json
import math
import random
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader, Dataset

from train_tiny_gru import (
    EOS_ID,
    HAKKA_ID,
    PAD_ID,
    UNK_ID,
    ZH_ID,
    TinyCharGRU,
    collate_pad,
    encode_row,
    eval_loss,
    load_tsv,
)


class TokenBlockDataset(Dataset):
    """Memory-mapped uint16 stream sliced into contiguous blocks for high-throughput GPU pretraining."""

    def __init__(self, bin_path: Path, seq_len: int = 128, max_blocks: int = 0):
        self.data = np.memmap(bin_path, dtype=np.uint16, mode="r")
        self.seq_len = seq_len
        n_blocks = (len(self.data) - 1) // seq_len
        if max_blocks > 0:
            n_blocks = min(n_blocks, max_blocks)
        self.n_blocks = n_blocks

    def __len__(self) -> int:
        return self.n_blocks

    def __getitem__(self, idx: int):
        start = idx * self.seq_len
        chunk = np.asarray(self.data[start : start + self.seq_len + 1], dtype=np.int64)
        return torch.from_numpy(chunk[:-1]), torch.from_numpy(chunk[1:])


def save_ckpt(model: TinyCharGRU, path: Path, meta: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    torch.save(
        {
            "vocab_size": model.vocab_size,
            "embed_dim": model.embed_dim,
            "hidden_dim": model.hidden_dim,
            "num_layers": model.num_layers,
            "state_dict": model.state_dict(),
            "meta": meta,
        },
        path,
    )


def compute_lm_loss(logits: torch.Tensor, ys: torch.Tensor, self_norm_alpha: float) -> torch.Tensor:
    logits_flat = logits.view(-1, logits.size(-1))
    ys_flat = ys.view(-1)
    loss = F.cross_entropy(logits_flat, ys_flat, ignore_index=PAD_ID)
    if self_norm_alpha > 0.0:
        valid = ys_flat != PAD_ID
        if valid.any():
            log_z = torch.logsumexp(logits_flat[valid].float(), dim=-1)
            loss = loss + self_norm_alpha * (log_z * log_z).mean()
    return loss


@torch.no_grad()
def eval_logz_rms(model: TinyCharGRU, val_rows: list[tuple[str, str, int, str]], vocab: dict[str, int], device: torch.device) -> float:
    model.eval()
    enc = [encode_row(lang, t, vocab) for lang, _, _, t in val_rows[:512]]
    loader = DataLoader(enc, batch_size=128, collate_fn=collate_pad)
    sq_sum = 0.0
    count = 0
    for xs, ys in loader:
        xs = xs.to(device)
        ys = ys.to(device)
        logits, _ = model(xs)
        valid = ys.view(-1) != PAD_ID
        if valid.any():
            lz = torch.logsumexp(logits.view(-1, logits.size(-1))[valid].float(), dim=-1)
            sq_sum += float((lz * lz).sum().item())
            count += int(valid.sum().item())
    return math.sqrt(sq_sum / max(1, count))


def eval_bilingual_val(model: TinyCharGRU, val_rows: list[tuple[str, str, int, str]], vocab: dict[str, int], device: torch.device):
    zh_enc = [encode_row("ZH", t, vocab) for lang, _, _, t in val_rows if lang != "HAKKA"]
    hk_enc = [encode_row("HAKKA", t, vocab) for lang, _, _, t in val_rows if lang == "HAKKA"]
    all_enc = zh_enc + hk_enc
    _, all_ppl = eval_loss(model, DataLoader(all_enc, batch_size=256, collate_fn=collate_pad), device)
    _, zh_ppl = eval_loss(model, DataLoader(zh_enc, batch_size=256, collate_fn=collate_pad), device) if zh_enc else (0.0, 0.0)
    _, hk_ppl = eval_loss(model, DataLoader(hk_enc, batch_size=256, collate_fn=collate_pad), device) if hk_enc else (0.0, 0.0)
    return all_ppl, zh_ppl, hk_ppl


def run_pretrain(args) -> None:
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    vocab: dict[str, int] = json.loads(args.vocab.read_text(encoding="utf-8"))
    val_rows = load_tsv(args.val_tsv)

    model = TinyCharGRU(
        vocab_size=len(vocab),
        embed_dim=args.embed_dim,
        hidden_dim=args.hidden_dim,
        num_layers=args.num_layers,
        dropout=args.dropout,
    ).to(device)
    n_params = sum(p.numel() for p in model.parameters())
    print(f"[pretrain] CharGRU-Medium params={n_params/1e6:.2f}M (vocab={len(vocab)}, emb={args.embed_dim}, hid={args.hidden_dim}, layers={args.num_layers}) on {device}", flush=True)

    ds = TokenBlockDataset(args.tokens_bin, seq_len=args.seq_len, max_blocks=args.max_blocks)
    loader = DataLoader(ds, batch_size=args.batch_size, shuffle=True, num_workers=2, pin_memory=True, drop_last=True)
    total_steps = len(loader) * args.epochs
    print(f"[pretrain] blocks={len(ds):,} ({len(ds)*args.seq_len/1e6:.1f}M toks/epoch), steps={total_steps:,}, epochs={args.epochs}", flush=True)

    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01, betas=(0.9, 0.98))
    warmup = min(500, max(50, total_steps // 20))

    def lr_lambda(step: int) -> float:
        if step < warmup:
            return float(step + 1) / float(warmup)
        prog = (step - warmup) / max(1, total_steps - warmup)
        return 0.05 + 0.95 * 0.5 * (1.0 + math.cos(math.pi * prog))

    sched = torch.optim.lr_scheduler.LambdaLR(opt, lr_lambda)
    best_ppl = 1e9
    step = 0
    t0 = time.time()

    for ep in range(1, args.epochs + 1):
        model.train()
        running_loss = 0.0
        running_n = 0
        for xs, ys in loader:
            xs = xs.to(device, non_blocking=True)
            ys = ys.to(device, non_blocking=True)
            opt.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=(device.type == "cuda")):
                logits, _ = model(xs)
                loss = compute_lm_loss(logits, ys, args.self_norm_alpha)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            step += 1
            running_loss += float(loss.item())
            running_n += 1

            if step % args.log_every == 0 or step == total_steps:
                tr_loss = running_loss / max(1, running_n)
                running_loss = 0.0
                running_n = 0
                all_ppl, zh_ppl, hk_ppl = eval_bilingual_val(model, val_rows, vocab, device)
                model.train()
                dt = time.time() - t0
                tok_s = (step * args.batch_size * args.seq_len) / max(1e-3, dt)
                print(
                    f"[ep {ep} step {step:5d}/{total_steps}] lr={sched.get_last_lr()[0]:.2e} "
                    f"tr_loss={tr_loss:.3f} val_ppl={all_ppl:.2f} (zh={zh_ppl:.2f}, hk={hk_ppl:.2f}) "
                    f"{tok_s/1e3:.0f}k tok/s ({dt:.0f}s)",
                    flush=True,
                )
                if all_ppl < best_ppl:
                    best_ppl = all_ppl
                    save_ckpt(model, args.out_ckpt, {"stage": "pretrain", "step": step, "val_ppl": all_ppl, "zh_ppl": zh_ppl, "hk_ppl": hk_ppl})

    print(f"[pretrain DONE] best val_ppl={best_ppl:.2f} -> {args.out_ckpt}")


def run_adapt(args) -> None:
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    vocab: dict[str, int] = json.loads(args.vocab.read_text(encoding="utf-8"))
    val_rows = load_tsv(args.val_tsv)

    ckpt = torch.load(args.init_ckpt, map_location="cpu", weights_only=True)
    model = TinyCharGRU(
        vocab_size=int(ckpt["vocab_size"]),
        embed_dim=int(ckpt["embed_dim"]),
        hidden_dim=int(ckpt["hidden_dim"]),
        num_layers=int(ckpt["num_layers"]),
        dropout=args.dropout,
    ).to(device)
    model.load_state_dict(ckpt["state_dict"])
    print(f"[adapt] loaded {args.init_ckpt} (meta={ckpt.get('meta')})", flush=True)

    # 1. Load blind test set to exclude from training
    exclude_texts: set[str] = set()
    if args.blind_tsv and args.blind_tsv.exists():
        for line in args.blind_tsv.read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) >= 2:
                exclude_texts.add(parts[1].strip())

    # 2. Collect bilingual adaptation corpus:
    #    - Personal & clean Hakka (train.tsv, qzone_hakka.tsv, thesis_grammar_459.tsv)
    #    - Gentle replay of massive modern corpus (prevents catastrophic forgetting!)
    rng = random.Random(42)
    encoded_rows: list[list[int]] = []

    def add_tsv(path: Path, lang_override: str | None = None, repeat: int = 1, max_rows: int = 0):
        if not path or not path.exists():
            return 0
        added = 0
        rows = load_tsv(path)
        if max_rows > 0 and len(rows) > max_rows:
            rng.shuffle(rows)
            rows = rows[:max_rows]
        for lang, src, w, text in rows:
            if text.strip() in exclude_texts:
                continue
            use_lang = lang_override or lang
            enc = encode_row(use_lang, text, vocab)
            if len(enc) < 4:
                continue
            reps = max(1, min(repeat, w)) if lang_override is None else repeat
            for _ in range(reps):
                encoded_rows.append(enc)
                added += 1
        return added

    lm_clean = Path.home() / ".local/share/hkrime-lm/clean"
    n_train = add_tsv(lm_clean / "train.tsv", repeat=2)
    n_qzone = add_tsv(lm_clean / "qzone_hakka.tsv", lang_override="HAKKA", repeat=4)
    n_thesis = add_tsv(lm_clean / "thesis_grammar_459.tsv", lang_override="HAKKA", repeat=4)
    # Optional Qwen v3 distilled bilingual sentences
    n_qlora = add_tsv(lm_clean / "qlora_hakka.tsv", lang_override="HAKKA", repeat=1, max_rows=2000)

    # Massive modern replay (sample 120,000 real sentences from modern_corpus.txt)
    n_replay = 0
    if args.replay_txt and args.replay_txt.exists():
        replay_lines: list[str] = []
        with args.replay_txt.open("r", encoding="utf-8") as f:
            for idx, line in enumerate(f):
                s = line.strip()
                if len(s) < 4 or len(s) > 64:
                    continue
                if len(replay_lines) < args.replay_samples:
                    replay_lines.append(s)
                else:
                    j = rng.randint(0, idx)
                    if j < args.replay_samples:
                        replay_lines[j] = s
        for s in replay_lines:
            encoded_rows.append(encode_row("ZH", s, vocab))
            n_replay += 1

    print(
        f"[adapt] rows: train={n_train:,}, qzone={n_qzone:,}, thesis={n_thesis:,}, "
        f"qlora={n_qlora:,}, modern_replay={n_replay:,} -> total={len(encoded_rows):,}",
        flush=True,
    )

    loader = DataLoader(encoded_rows, batch_size=args.batch_size, shuffle=True, collate_fn=collate_pad, num_workers=2, pin_memory=True)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=args.epochs * len(loader), eta_min=args.lr * 0.05)

    all_ppl0, zh_ppl0, hk_ppl0 = eval_bilingual_val(model, val_rows, vocab, device)
    print(f"[adapt init] val_ppl={all_ppl0:.2f} (zh={zh_ppl0:.2f}, hk={hk_ppl0:.2f})", flush=True)
    best_ppl = all_ppl0
    t0 = time.time()

    for ep in range(1, args.epochs + 1):
        model.train()
        tot_loss = 0.0
        n_b = 0
        for xs, ys in loader:
            xs = xs.to(device, non_blocking=True)
            ys = ys.to(device, non_blocking=True)
            opt.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=(device.type == "cuda")):
                logits, _ = model(xs)
                loss = compute_lm_loss(logits, ys, args.self_norm_alpha)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            tot_loss += float(loss.item())
            n_b += 1

        all_ppl, zh_ppl, hk_ppl = eval_bilingual_val(model, val_rows, vocab, device)
        lz_rms = eval_logz_rms(model, val_rows, vocab, device) if args.self_norm_alpha > 0.0 else 0.0
        print(
            f"[adapt ep {ep:2d}/{args.epochs}] tr_loss={tot_loss/max(1,n_b):.3f} "
            f"val_ppl={all_ppl:.2f} (zh={zh_ppl:.2f}, hk={hk_ppl:.2f}) "
            f"logz_rms={lz_rms:.3f} ({time.time()-t0:.0f}s)",
            flush=True,
        )
        if all_ppl < best_ppl:
            best_ppl = all_ppl
            save_ckpt(model, args.out_ckpt, {"stage": "adapt", "epoch": ep, "val_ppl": all_ppl, "zh_ppl": zh_ppl, "hk_ppl": hk_ppl})

    print(f"[adapt DONE] best val_ppl={best_ppl:.2f} -> {args.out_ckpt}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--stage", choices=["pretrain", "adapt"], required=True)
    ap.add_argument("--vocab", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/vocab_medium.json")
    ap.add_argument("--val-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/val.tsv")
    ap.add_argument("--tokens-bin", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/pretrain_tokens.u16")
    ap.add_argument("--replay-txt", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/modern_corpus.txt")
    ap.add_argument("--blind-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/hakka_pure_50.tsv")
    ap.add_argument("--init-ckpt", type=Path, default=Path.home() / ".local/share/hkrime-lm/models/char_gru_medium_base.pt")
    ap.add_argument("--out-ckpt", type=Path, required=True)
    ap.add_argument("--embed-dim", type=int, default=256)
    ap.add_argument("--hidden-dim", type=int, default=384)
    ap.add_argument("--num-layers", type=int, default=2)
    ap.add_argument("--dropout", type=float, default=0.10)
    ap.add_argument("--seq-len", type=int, default=128)
    ap.add_argument("--max-blocks", type=int, default=0)
    ap.add_argument("--batch-size", type=int, default=256)
    ap.add_argument("--epochs", type=int, default=2)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--log-every", type=int, default=500)
    ap.add_argument("--replay-samples", type=int, default=120000)
    ap.add_argument("--self-norm-alpha", type=float, default=0.0,
                    help="Self-normalization penalty alpha * (log Z)^2 for O(1) HKLM v3 output")
    args = ap.parse_args()

    if args.stage == "pretrain":
        run_pretrain(args)
    else:
        run_adapt(args)


if __name__ == "__main__":
    main()
