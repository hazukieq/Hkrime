#!/usr/bin/env python3
"""
Train a compact bilingual (<ZH> / <HAKKA>) 2-layer GRU Tiny Char-LM with tied embeddings
for on-device multi-key candidate reranking.

Outputs (outside git, in ~/.local/share/hkrime-lm/models/):
  - tiny_gru.pt                     (PyTorch checkpoint for evaluation & MLP reranker)
  - hkrime_bilingual_gru_int8.bin   (INT8 per-row quantized weights, ~1.4 MB)
  - vocab.json                      (token <-> id table)
"""

from __future__ import annotations

import argparse
import json
import math
import random
import struct
import time
from collections import Counter
from pathlib import Path

import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader, Dataset

PAD_ID = 0
UNK_ID = 1
ZH_ID = 2
HAKKA_ID = 3
EOS_ID = 4
SPECIAL_TOKENS = ["<PAD>", "<UNK>", "<ZH>", "<HAKKA>", "<EOS>"]


class TinyCharGRU(nn.Module):
    def __init__(self, vocab_size: int, embed_dim: int = 128, hidden_dim: int = 192, num_layers: int = 2, dropout: float = 0.15):
        super().__init__()
        self.vocab_size = vocab_size
        self.embed_dim = embed_dim
        self.hidden_dim = hidden_dim
        self.num_layers = num_layers
        self.embed = nn.Embedding(vocab_size, embed_dim, padding_idx=PAD_ID)
        self.drop = nn.Dropout(dropout)
        self.gru = nn.GRU(
            embed_dim,
            hidden_dim,
            num_layers=num_layers,
            batch_first=True,
            dropout=dropout if num_layers > 1 else 0.0,
        )
        self.proj = nn.Linear(hidden_dim, embed_dim)
        self.out_bias = nn.Parameter(torch.zeros(vocab_size))

    def forward(self, x: torch.Tensor, h: torch.Tensor | None = None):
        emb = self.drop(self.embed(x))
        out, h_next = self.gru(emb, h)
        out = self.drop(self.proj(out))
        logits = F.linear(out, self.embed.weight, self.out_bias)
        return logits, h_next


class SentenceDataset(Dataset):
    def __init__(self, encoded: list[list[int]]):
        self.encoded = encoded

    def __len__(self) -> int:
        return len(self.encoded)

    def __getitem__(self, idx: int) -> list[int]:
        return self.encoded[idx]


def collate_pad(batch: list[list[int]]) -> tuple[torch.Tensor, torch.Tensor]:
    max_len = max(len(seq) for seq in batch) - 1
    xs = torch.full((len(batch), max_len), PAD_ID, dtype=torch.long)
    ys = torch.full((len(batch), max_len), PAD_ID, dtype=torch.long)
    for i, seq in enumerate(batch):
        L = len(seq) - 1
        xs[i, :L] = torch.tensor(seq[:-1], dtype=torch.long)
        ys[i, :L] = torch.tensor(seq[1:], dtype=torch.long)
    return xs, ys


def load_tsv(path: Path) -> list[tuple[str, str, int, str]]:
    rows: list[tuple[str, str, int, str]] = []
    with path.open("r", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\r\n").split("\t")
            if len(parts) < 4:
                continue
            rows.append((parts[0], parts[1], int(parts[2]), parts[3]))
    return rows


def build_vocab(train_rows: list[tuple[str, str, int, str]], max_vocab: int = 7000) -> dict[str, int]:
    cnt: Counter[str] = Counter()
    for lang, source, weight, text in train_rows:
        boost = weight * (4 if not source.endswith("_dict") else 1)
        for ch in text:
            cnt[ch] += boost
    vocab = {tok: i for i, tok in enumerate(SPECIAL_TOKENS)}
    for ch, _ in cnt.most_common(max_vocab - len(SPECIAL_TOKENS)):
        if ch not in vocab:
            vocab[ch] = len(vocab)
    return vocab


def encode_row(lang: str, text: str, vocab: dict[str, int]) -> list[int]:
    bos = HAKKA_ID if lang == "HAKKA" else ZH_ID
    return [bos] + [vocab.get(ch, UNK_ID) for ch in text] + [EOS_ID]


def export_int8(model: TinyCharGRU, path: Path) -> int:
    """Export per-row symmetric INT8 quantized weights in a simple binary format."""
    state = model.state_dict()
    with path.open("wb") as f:
        # Magic + header: magic(4B) + vocab + embed + hidden + layers
        f.write(b"HKLM")
        f.write(struct.pack("<IIII", model.vocab_size, model.embed_dim, model.hidden_dim, model.num_layers))
        f.write(struct.pack("<I", len(state)))
        for name, tensor in state.items():
            t = tensor.detach().cpu().float()
            name_b = name.encode("utf-8")
            f.write(struct.pack("<H", len(name_b)))
            f.write(name_b)
            f.write(struct.pack("<B", t.ndim))
            for dim in t.shape:
                f.write(struct.pack("<I", dim))
            if t.ndim >= 2:
                # Per-row INT8 quantization
                t2 = t.view(t.shape[0], -1)
                scales = t2.abs().amax(dim=1).clamp(min=1e-8) / 127.0
                q = torch.round(t2 / scales.unsqueeze(1)).clamp(-127, 127).to(torch.int8)
                f.write(struct.pack("<B", 1))  # int8 per-row
                f.write(scales.numpy().astype("<f4").tobytes())
                f.write(q.numpy().tobytes())
            else:
                f.write(struct.pack("<B", 0))  # fp32 vector
                f.write(t.numpy().astype("<f4").tobytes())
    return path.stat().st_size


@torch.no_grad()
def eval_loss(model: TinyCharGRU, loader: DataLoader, device: torch.device) -> tuple[float, float]:
    model.eval()
    total_loss = 0.0
    total_toks = 0
    for xs, ys in loader:
        xs = xs.to(device, non_blocking=True)
        ys = ys.to(device, non_blocking=True)
        logits, _ = model(xs)
        loss = F.cross_entropy(logits.view(-1, logits.size(-1)), ys.view(-1), ignore_index=PAD_ID, reduction="sum")
        toks = (ys != PAD_ID).sum().item()
        total_loss += loss.item()
        total_toks += toks
    avg = total_loss / max(1, total_toks)
    return avg, math.exp(min(avg, 20.0))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lm-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm")
    ap.add_argument("--pretrain-epochs", type=int, default=5)
    ap.add_argument("--finetune-epochs", type=int, default=8)
    ap.add_argument("--batch-size", type=int, default=256)
    ap.add_argument("--lr-pretrain", type=float, default=3e-3)
    ap.add_argument("--lr-finetune", type=float, default=1.2e-3)
    ap.add_argument("--max-vocab", type=int, default=7000)
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    random.seed(args.seed)
    torch.manual_seed(args.seed)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")

    clean_dir = args.lm_dir / "clean"
    model_dir = args.lm_dir / "models"
    model_dir.mkdir(parents=True, exist_ok=True)

    train_rows = load_tsv(clean_dir / "train.tsv")
    val_rows = load_tsv(clean_dir / "val.tsv")
    public_path = clean_dir / "public_pretrain.tsv"
    public_rows = load_tsv(public_path) if public_path.exists() else []

    # Build unified vocab covering both personal/Hakka and public base
    vocab = build_vocab(train_rows + public_rows[:120000], max_vocab=args.max_vocab)
    (model_dir / "vocab.json").write_text(json.dumps(vocab, ensure_ascii=False), encoding="utf-8")

    rng = random.Random(args.seed)
    natural_seqs: list[list[int]] = []
    dict_zh: list[list[int]] = []
    dict_hakka: list[list[int]] = []

    for lang, source, weight, text in train_rows:
        enc = encode_row(lang, text, vocab)
        if source == "zh_dict":
            dict_zh.append(enc)
        elif source == "hakka_dict":
            dict_hakka.append(enc)
        else:
            reps = weight * (4 if lang == "HAKKA" else 2)
            for _ in range(reps):
                natural_seqs.append(enc)

    rng.shuffle(dict_zh)
    rng.shuffle(dict_hakka)
    public_seqs = [encode_row(lang, text, vocab) for lang, _, _, text in public_rows]
    rng.shuffle(public_seqs)

    val_seqs = [encode_row(lang, text, vocab) for lang, _, _, text in val_rows]
    val_zh_seqs = [encode_row(lang, text, vocab) for lang, _, _, text in val_rows if lang == "ZH"]
    val_hk_seqs = [encode_row(lang, text, vocab) for lang, _, _, text in val_rows if lang == "HAKKA"]

    val_loader = DataLoader(SentenceDataset(val_seqs), batch_size=256, shuffle=False, collate_fn=collate_pad)
    val_zh_loader = DataLoader(SentenceDataset(val_zh_seqs), batch_size=256, shuffle=False, collate_fn=collate_pad)
    val_hk_loader = DataLoader(SentenceDataset(val_hk_seqs), batch_size=64, shuffle=False, collate_fn=collate_pad) if val_hk_seqs else None

    model = TinyCharGRU(vocab_size=len(vocab), embed_dim=128, hidden_dim=192, num_layers=2, dropout=0.15).to(device)
    n_params = sum(p.numel() for p in model.parameters())
    print(f"[init] device={device} vocab={len(vocab)} params={n_params:,} public={len(public_seqs):,} personal_natural={len(natural_seqs):,} val={len(val_seqs):,}")

    def run_stage(stage_name: str, seqs: list[list[int]], epochs: int, lr: float, save_path: Path) -> float:
        loader = DataLoader(SentenceDataset(seqs), batch_size=args.batch_size, shuffle=True, collate_fn=collate_pad, num_workers=2, pin_memory=True)
        opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-2)
        sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs, eta_min=1e-4)
        scaler = torch.amp.GradScaler("cuda", enabled=(device.type == "cuda"))
        best_v = float("inf")
        t0 = time.time()
        for epoch in range(1, epochs + 1):
            model.train()
            tr_loss = 0.0
            tr_toks = 0
            for xs, ys in loader:
                xs = xs.to(device, non_blocking=True)
                ys = ys.to(device, non_blocking=True)
                opt.zero_grad(set_to_none=True)
                with torch.amp.autocast("cuda", enabled=(device.type == "cuda")):
                    logits, _ = model(xs)
                    loss = F.cross_entropy(
                        logits.view(-1, logits.size(-1)),
                        ys.view(-1),
                        ignore_index=PAD_ID,
                        label_smoothing=0.05,
                    )
                scaler.scale(loss).backward()
                scaler.unscale_(opt)
                nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                scaler.step(opt)
                scaler.update()
                toks = (ys != PAD_ID).sum().item()
                tr_loss += loss.item() * toks
                tr_toks += toks
            sched.step()
            v_loss, v_ppl = eval_loss(model, val_loader, device)
            _, zh_ppl = eval_loss(model, val_zh_loader, device)
            hk_str = ""
            if val_hk_loader is not None:
                _, hk_ppl = eval_loss(model, val_hk_loader, device)
                hk_str = f" hk_ppl={hk_ppl:.1f}"
            dt = time.time() - t0
            mark = ""
            if v_loss < best_v:
                best_v = v_loss
                torch.save(
                    {
                        "state_dict": model.state_dict(),
                        "vocab_size": len(vocab),
                        "embed_dim": 128,
                        "hidden_dim": 192,
                        "num_layers": 2,
                        "val_loss": v_loss,
                        "val_ppl": v_ppl,
                    },
                    save_path,
                )
                mark = " *"
            print(f"[{stage_name}] ep {epoch:02d}/{epochs} ({dt:5.1f}s) train={tr_loss/max(1,tr_toks):.3f} val_ppl={v_ppl:.1f} zh_ppl={zh_ppl:.1f}{hk_str}{mark}", flush=True)
        return best_v

    # Stage 1: Public Chinese spoken + written base pretraining
    if public_seqs and args.pretrain_epochs > 0:
        pretrain_pool = public_seqs + dict_zh[:20000] + dict_hakka[:20000]
        run_stage("stage1-public", pretrain_pool, args.pretrain_epochs, args.lr_pretrain, model_dir / "tiny_gru_base.pt")
        ckpt_base = torch.load(model_dir / "tiny_gru_base.pt", map_location=device, weights_only=True)
        model.load_state_dict(ckpt_base["state_dict"])

    # Stage 2: Personal (self-only WeChat + mds + blogs + phone) + Hakka fine-tuning with 15% public replay
    replay_n = min(len(public_seqs), max(20000, len(natural_seqs) // 4))
    finetune_pool = natural_seqs + public_seqs[:replay_n] + dict_zh[:15000] + dict_hakka[:25000]
    run_stage("stage2-personal", finetune_pool, args.finetune_epochs, args.lr_finetune, model_dir / "tiny_gru.pt")

    ckpt = torch.load(model_dir / "tiny_gru.pt", map_location="cpu", weights_only=True)
    model.load_state_dict(ckpt["state_dict"])
    int8_path = model_dir / "hkrime_bilingual_gru_int8.bin"
    int8_bytes = export_int8(model, int8_path)
    print(f"[done] best_val_ppl={ckpt['val_ppl']:.2f} int8_model={int8_path} ({int8_bytes/1024/1024:.2f} MB)")


if __name__ == "__main__":
    main()
