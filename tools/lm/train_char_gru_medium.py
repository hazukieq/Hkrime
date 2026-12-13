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
import re
import time
from pathlib import Path

CONTAMINATION_RE = re.compile(r"(乜野|乜嘢|佢|么个|脉个|仰般|□|/)")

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


def eval_three_domain_val(
    model: TinyCharGRU,
    val_rows: list[tuple[str, str, int, str]],
    blind_texts: list[str],
    mixed_texts: list[str],
    vocab: dict[str, int],
    device: torch.device,
):
    zh_enc = [encode_row("ZH", t, vocab) for lang, _, _, t in val_rows if lang != "HAKKA"]
    hk_pure_enc = [encode_row("HAKKA", t, vocab) for t in blind_texts if len(t) >= 2]
    hk_mixed_enc = [encode_row("HAKKA", t, vocab) for t in mixed_texts if len(t) >= 2]
    _, zh_ppl = eval_loss(model, DataLoader(zh_enc, batch_size=256, collate_fn=collate_pad), device) if zh_enc else (0.0, 0.0)
    _, hk_pure_ppl = eval_loss(model, DataLoader(hk_pure_enc, batch_size=256, collate_fn=collate_pad), device) if hk_pure_enc else (0.0, 0.0)
    _, hk_mixed_ppl = eval_loss(model, DataLoader(hk_mixed_enc, batch_size=256, collate_fn=collate_pad), device) if hk_mixed_enc else (0.0, 0.0)
    geo = (max(zh_ppl, 1.0) * max(hk_pure_ppl, 1.0) * max(hk_mixed_ppl, 1.0)) ** (1.0 / 3.0)
    return geo, zh_ppl, hk_pure_ppl, hk_mixed_ppl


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

    # Snapshot base weights for L2-SP Anchor Loss (prevents catastrophic forgetting of base priors)
    init_params: dict[str, torch.Tensor] = {}
    if args.anchor_alpha > 0.0:
        for name, p in model.named_parameters():
            if p.requires_grad:
                init_params[name] = p.detach().clone()

    # 1. Load held-out evaluation sets (blind-50 pure Hakka + hakka_400 mixed) and strictly exclude from training
    exclude_texts: set[str] = set()
    blind_texts: list[str] = []
    if args.blind_tsv and args.blind_tsv.exists():
        for line in args.blind_tsv.read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) >= 2 and parts[1].strip():
                t = parts[1].strip().replace("囥", "㔷")
                blind_texts.append(t)
                exclude_texts.add(t)

    mixed_texts: list[str] = []
    if args.mixed_eval_tsv and args.mixed_eval_tsv.exists():
        for line in args.mixed_eval_tsv.read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) >= 2 and parts[1].strip():
                t = parts[1].strip().replace("囥", "㔷")
                mixed_texts.append(t)
                exclude_texts.add(t)

    # 2. Collect Diglossic Continuum bilingual adaptation corpus:
    #    - ZERO isolated dictionary entries (hakka_dict / zh_dict belong in Rime/KenLM, not GRU)
    #    - <HAKKA> slot mixes authoritative Gaofeng Hakka + audited distilled Hakka + ~35-40%
    #      modern colloquial/chat replay (Diglossic Replay) so <HAKKA> handles both pure dialect
    #      and modern Mandarin-register typing without suppressing common chars like 你/了/的.
    #    - <ZH> slot keeps strong modern Chinese replay for zero Mandarin regression.
    rng = random.Random(42)
    encoded_rows: list[list[int]] = []

    def is_valid_sent(text: str) -> bool:
        t = text.strip().replace("囥", "㔷")
        if len(t) < 3 or t in exclude_texts:
            return False
        if CONTAMINATION_RE.search(t):
            return False
        return True

    def add_sentences(texts: list[str], lang: str, repeat: int = 1, max_rows: int = 0) -> int:
        clean = [t.strip().replace("囥", "㔷") for t in texts if is_valid_sent(t)]
        if max_rows > 0 and len(clean) > max_rows:
            rng.shuffle(clean)
            clean = clean[:max_rows]
        reps = max(1, min(repeat, 8))  # Hard cap max_mult <= 8
        added = 0
        for t in clean:
            enc = encode_row(lang, t, vocab)
            if len(enc) < 4:
                continue
            for _ in range(reps):
                encoded_rows.append(enc)
                added += 1
        return added

    lm_root = Path.home() / ".local/share/hkrime-lm"
    lm_clean = lm_root / "clean"
    lm_qlora = lm_root / "qlora"

    # 2a) Real sentences from train.tsv (excluding isolated dictionary rows!) — skipped in --public-release
    zh_personal: list[str] = []
    hk_personal: list[str] = []
    wechat_self_sents: list[str] = []
    train_tsv = lm_clean / "train.tsv"
    if not args.public_release and train_tsv.exists():
        for lang, src, _w, text in load_tsv(train_tsv):
            if src in ("hakka_dict", "zh_dict"):
                continue
            if src == "wechat_self":
                wechat_self_sents.append(text)
            if lang == "HAKKA":
                hk_personal.append(text)
            else:
                zh_personal.append(text)

    # 2b) Authoritative thesis 459 (updated clean 466 sentences) + native 265 articles + qzone
    thesis_sents = [t for _, _, _, t in load_tsv(lm_clean / "thesis_grammar_459.tsv")] if (lm_clean / "thesis_grammar_459.tsv").exists() else []
    qzone_sents = [t for _, _, _, t in load_tsv(lm_clean / "qzone_hakka.tsv")] if (not args.public_release and (lm_clean / "qzone_hakka.tsv").exists()) else []
    native_art_sents: list[str] = []
    art_jsonl = lm_qlora / "personal_articles_parsed.jsonl"
    if not args.public_release and art_jsonl.exists():
        for line in art_jsonl.read_text(encoding="utf-8").splitlines():
            if line.strip():
                native_art_sents.append(json.loads(line).get("text", ""))

    # 2c) Audited agent Hakka corpus + full verified Qwen corpus
    agent_sents: list[str] = []
    if not args.public_release and args.agent_corpus and args.agent_corpus.exists():
        for line in args.agent_corpus.read_text(encoding="utf-8").splitlines():
            if line.strip():
                agent_sents.append((json.loads(line).get("hk") or "").strip())

    distilled_sents: list[str] = []
    if args.distilled_tsv and args.distilled_tsv.exists():
        for line in args.distilled_tsv.read_text(encoding="utf-8").splitlines():
            ps = line.split("\t")
            if len(ps) >= 4:
                distilled_sents.append(ps[3])

    # 2d) Reservoir-sample modern Chinese corpus for <ZH> replay AND <HAKKA> diglossic replay
    total_modern_need = args.replay_samples + args.hakka_diglossic_replay
    modern_pool: list[str] = []
    if args.replay_txt and args.replay_txt.exists() and total_modern_need > 0:
        with args.replay_txt.open("r", encoding="utf-8") as f:
            for idx, line in enumerate(f):
                s = line.strip()
                if len(s) < 4 or len(s) > 56 or s in exclude_texts:
                    continue
                if len(modern_pool) < total_modern_need:
                    modern_pool.append(s)
                else:
                    j = rng.randint(0, idx)
                    if j < total_modern_need:
                        modern_pool[j] = s
    rng.shuffle(modern_pool)
    zh_modern = modern_pool[: args.replay_samples]
    hk_modern = modern_pool[args.replay_samples : args.replay_samples + args.hakka_diglossic_replay]

    n_hk_thesis = add_sentences(thesis_sents, "HAKKA", repeat=10 if args.public_release else 6)
    n_hk_art = add_sentences(native_art_sents, "HAKKA", repeat=6)
    n_hk_agent = add_sentences(agent_sents, "HAKKA", repeat=4)
    n_hk_pers = add_sentences(hk_personal + qzone_sents, "HAKKA", repeat=4)
    n_hk_dist = add_sentences(distilled_sents, "HAKKA", repeat=1, max_rows=args.max_distilled)
    n_hk_wechat = add_sentences(wechat_self_sents, "HAKKA", repeat=2)
    n_hk_diglossic = add_sentences(hk_modern, "HAKKA", repeat=1)

    n_zh_pers = add_sentences(zh_personal, "ZH", repeat=1)
    n_zh_replay = add_sentences(zh_modern, "ZH", repeat=1)

    hk_total = n_hk_thesis + n_hk_art + n_hk_agent + n_hk_pers + n_hk_dist + n_hk_wechat + n_hk_diglossic
    zh_total = n_zh_pers + n_zh_replay
    print(
        f"[adapt] HAKKA={hk_total:,} (thesis={n_hk_thesis:,}, art={n_hk_art:,}, agent={n_hk_agent:,}, pers={n_hk_pers:,}, "
        f"verified={n_hk_dist:,}, wechat={n_hk_wechat:,}, diglossic_modern={n_hk_diglossic:,}) | "
        f"ZH={zh_total:,} (pers={n_zh_pers:,}, replay={n_zh_replay:,}) -> total={len(encoded_rows):,}",
        flush=True,
    )

    loader = DataLoader(encoded_rows, batch_size=args.batch_size, shuffle=True, collate_fn=collate_pad, num_workers=2, pin_memory=True)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=args.epochs * len(loader), eta_min=args.lr * 0.05)

    geo0, zh0, hkp0, hkm0 = eval_three_domain_val(model, val_rows, blind_texts, mixed_texts, vocab, device)
    print(f"[adapt init] geo={geo0:.2f} (zh={zh0:.2f}, hk_pure={hkp0:.2f}, hk_mixed={hkm0:.2f})", flush=True)
    best_geo = geo0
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
                if args.anchor_alpha > 0.0 and init_params:
                    anc = torch.zeros((), device=device, dtype=torch.float32)
                    for name, p in model.named_parameters():
                        if name in init_params:
                            diff = p.float() - init_params[name]
                            anc = anc + (diff * diff).mean()
                    loss = loss + args.anchor_alpha * anc
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            tot_loss += float(loss.item())
            n_b += 1

        geo, zh_ppl, hkp_ppl, hkm_ppl = eval_three_domain_val(model, val_rows, blind_texts, mixed_texts, vocab, device)
        lz_rms = eval_logz_rms(model, val_rows, vocab, device) if args.self_norm_alpha > 0.0 else 0.0
        print(
            f"[adapt ep {ep:2d}/{args.epochs}] tr_loss={tot_loss/max(1,n_b):.3f} "
            f"geo={geo:.2f} (zh={zh_ppl:.2f}, hk_pure={hkp_ppl:.2f}, hk_mixed={hkm_ppl:.2f}) "
            f"logz_rms={lz_rms:.3f} ({time.time()-t0:.0f}s)",
            flush=True,
        )
        if geo < best_geo:
            best_geo = geo
            save_ckpt(
                model,
                args.out_ckpt,
                {
                    "stage": "adapt_diglossia",
                    "epoch": ep,
                    "geo_ppl": geo,
                    "zh_ppl": zh_ppl,
                    "hk_pure_ppl": hkp_ppl,
                    "hk_mixed_ppl": hkm_ppl,
                },
            )

    print(f"[adapt DONE] best geo_ppl={best_geo:.2f} -> {args.out_ckpt}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--stage", choices=["pretrain", "adapt"], required=True)
    ap.add_argument("--vocab", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/vocab_medium.json")
    ap.add_argument("--val-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/val.tsv")
    ap.add_argument("--tokens-bin", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/pretrain_tokens.u16")
    ap.add_argument("--replay-txt", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/modern_corpus.txt")
    ap.add_argument("--blind-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/hakka_pure_50.tsv")
    ap.add_argument("--mixed-eval-tsv", type=Path, default=Path.home() / ".local/share/hkrime-test-data/current/corpus/hakka_400.tsv")
    ap.add_argument("--agent-corpus", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/agent_hakka_corpus.jsonl")
    ap.add_argument("--distilled-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/verified_full.tsv")
    ap.add_argument("--max-distilled", type=int, default=45000)
    ap.add_argument("--hakka-diglossic-replay", type=int, default=25000)
    ap.add_argument("--anchor-alpha", type=float, default=1e-3, help="L2-SP anchor weight tying adapted params to base pretrain checkpoint")
    ap.add_argument("--init-ckpt", type=Path, default=Path.home() / ".local/share/hkrime-lm/models/char_gru_large_sn_base.pt")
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
    ap.add_argument("--public-release", action="store_true",
                    help="Strictly exclude all personal/private corpora (only thesis sentences + Qwen distilled + public modern replay)")
    ap.add_argument("--self-norm-alpha", type=float, default=0.0,
                    help="Self-normalization penalty alpha * (log Z)^2 for O(1) HKLM v3 output")
    args = ap.parse_args()

    if args.stage == "pretrain":
        run_pretrain(args)
    else:
        run_adapt(args)


if __name__ == "__main__":
    main()
