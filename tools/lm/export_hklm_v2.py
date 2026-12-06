#!/usr/bin/env python3
"""
Pack vocab + INT8 TinyCharGRU + FP32 FusionMLP into a single self-contained binary
(`HKLM` v2) for zero-dependency C++ on-device inference in librime_jni.so.
"""

from __future__ import annotations

import argparse
import json
import struct
from pathlib import Path

import torch


def write_int8_matrix(f, tensor: torch.Tensor) -> None:
    t = tensor.detach().cpu().float()
    assert t.ndim == 2, f"Expected 2D tensor, got {t.shape}"
    scales = t.abs().amax(dim=1).clamp(min=1e-8) / 127.0
    q = torch.round(t / scales.unsqueeze(1)).clamp(-127, 127).to(torch.int8)
    f.write(scales.numpy().astype("<f4").tobytes())
    f.write(q.numpy().tobytes())


def write_fp32_vector(f, tensor: torch.Tensor) -> None:
    t = tensor.detach().cpu().float().contiguous().view(-1)
    f.write(t.numpy().astype("<f4").tobytes())


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lm-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm")
    ap.add_argument("--ckpt", type=Path, default=None)
    ap.add_argument("--vocab", type=Path, default=None)
    ap.add_argument("--out", type=Path, default=None)
    ap.add_argument("--version", type=int, choices=[2, 3], default=2,
                    help="HKLM binary version: 2=full softmax, 3=self-normalized O(1) output")
    args = ap.parse_args()

    model_dir = args.lm_dir / "models"
    out_path = args.out or (model_dir / "hkrime_bilingual_lm.bin")

    vocab_path = args.vocab or (model_dir / "vocab.json")
    ckpt_path = args.ckpt or (model_dir / "tiny_gru.pt")
    vocab: dict[str, int] = json.loads(vocab_path.read_text(encoding="utf-8"))
    gru_ckpt = torch.load(ckpt_path, map_location="cpu", weights_only=True)
    state = gru_ckpt["state_dict"]

    vocab_size = int(gru_ckpt["vocab_size"])
    embed_dim = int(gru_ckpt["embed_dim"])
    hidden_dim = int(gru_ckpt["hidden_dim"])
    num_layers = int(gru_ckpt["num_layers"])

    mlp_path = model_dir / "fusion_mlp.pt"
    mlp_state = torch.load(mlp_path, map_location="cpu", weights_only=True) if mlp_path.exists() else None
    if mlp_state is not None:
        mlp_hidden, mlp_in_dim = mlp_state["net.0.weight"].shape
    else:
        mlp_hidden, mlp_in_dim = 0, 0

    # Build id -> Unicode codepoint array (0 for special tokens)
    codepoints = [0] * vocab_size
    for tok, idx in vocab.items():
        if 0 <= idx < vocab_size and len(tok) == 1:
            codepoints[idx] = ord(tok)

    with out_path.open("wb") as f:
        f.write(b"HKLM")
        f.write(struct.pack("<IIIIIII", args.version, vocab_size, embed_dim, hidden_dim, num_layers, mlp_in_dim, mlp_hidden))
        f.write(struct.pack(f"<{vocab_size}I", *codepoints))

        # 1) Tied embedding / output matrix
        write_int8_matrix(f, state["embed.weight"])
        # 2) GRU layers
        for l in range(num_layers):
            write_int8_matrix(f, state[f"gru.weight_ih_l{l}"])
            write_int8_matrix(f, state[f"gru.weight_hh_l{l}"])
            write_fp32_vector(f, state[f"gru.bias_ih_l{l}"])
            write_fp32_vector(f, state[f"gru.bias_hh_l{l}"])
        # 3) Output projection + bias
        write_int8_matrix(f, state["proj.weight"])
        write_fp32_vector(f, state["proj.bias"])
        write_fp32_vector(f, state["out_bias"])
        # 4) Optional Fusion MLP
        if mlp_state is not None:
            write_fp32_vector(f, mlp_state["net.0.weight"])
            write_fp32_vector(f, mlp_state["net.0.bias"])
            write_fp32_vector(f, mlp_state["net.2.weight"])
            write_fp32_vector(f, mlp_state["net.2.bias"])

    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(f"[exported] {out_path} ({out_path.stat().st_size:,} B = {size_mb:.2f} MB) "
          f"v{args.version} vocab={vocab_size} emb={embed_dim} hid={hidden_dim} layers={num_layers} mlp={mlp_in_dim}->{mlp_hidden}->1")


if __name__ == "__main__":
    main()
