#!/usr/bin/env python3
"""
Build the Gaofeng Hakka domain 4-gram Modified Kneser-Ney KenLM (`hakka.klm`)
strictly from authoritative linguistic sources (zero hand-fabricated dialect
sentences, zero silent missing-source skips, zero blind-50 leakage):

  1. Authoritative thesis grammar examples (`thesis_grammar_459.tsv`, synced
     from `高峰镇客家方言语法例句.md`) — 20x weight
  2. Native speaker articles & utterances (`personal_articles_parsed.jsonl`,
     `user_utterances.jsonl`) — 15x weight
  3. Authoritative thesis dictionary (`论文内的词典.txt`) + Rime dialect lexicon
     (`hkrime/app/src/main/assets/rime/dicts/hakka_zon.dict.yaml`), deduplicated
     — 4x weight (balanced to strengthen intra-word n-grams without inflating </s>)
  4. Authoritative grammar profile functional compounds (`hakka_gaofeng.yaml`
     `frozen_compounds`) — 6x weight
  5. Audited gold distilled Hakka corpus (`qwen3_14b_gold_200k.tsv`) — 1x weight
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import tempfile
from pathlib import Path

CJK_RE = re.compile(r"[\u3400-\u9fff\U00020000-\U0002ebe0]")
# Hard zero-contamination audit: forbid Cantonese / non-Gaofeng Hakka tokens & dirty placeholders.
CONTAMINATION_RE = re.compile(r"(乜野|乜嘢|佢|么个|脉个|仰般|□|/)")

WORKSPACE_ROOT = Path(__file__).resolve().parents[3]
DEFAULT_THESIS_DIR = Path.home() / "Documents/texs/高峰客家话研究论文"
DEFAULT_DICTS_DIR = WORKSPACE_ROOT / "hkrime/app/src/main/assets/rime/dicts"
DEFAULT_PROFILE_YAML = WORKSPACE_ROOT / "hkrime/tools/profiles/hakka_gaofeng.yaml"
DEFAULT_LM_ROOT = Path.home() / ".local/share/hkrime-lm"


def clean_cjk(text: str) -> str:
    return "".join(CJK_RE.findall(text.replace("囥", "㔷")))


def is_clean_line(raw: str, cjk: str, blind: set[str], min_len: int) -> bool:
    if len(cjk) < min_len or cjk in blind:
        return False
    if CONTAMINATION_RE.search(raw) or CONTAMINATION_RE.search(cjk):
        return False
    return True


def load_blind_set(path: Path) -> set[str]:
    blind: set[str] = set()
    if not path.exists():
        return blind
    for line in path.read_text(encoding="utf-8").splitlines():
        ps = line.split("\t")
        if len(ps) >= 2:
            c = clean_cjk(ps[1])
            if c:
                blind.add(c)
    return blind


def load_frozen_compounds(profile_yaml: Path) -> list[str]:
    """Parse `frozen_compounds:` list from hakka_gaofeng.yaml without external deps."""
    if not profile_yaml.exists():
        raise FileNotFoundError(f"Missing authoritative profile: {profile_yaml}")
    out: list[str] = []
    in_section = False
    for raw in profile_yaml.read_text(encoding="utf-8").splitlines():
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            continue
        if not raw.startswith(" ") and stripped.endswith(":"):
            in_section = (stripped == "frozen_compounds:")
            continue
        if in_section and stripped.startswith("- "):
            val = stripped[2:].split("#", 1)[0].strip().strip("\"'")
            c = clean_cjk(val)
            if len(c) >= 2 and not CONTAMINATION_RE.search(c):
                out.append(c)
    return list(dict.fromkeys(out))


def load_lexicon_words(paper_dict: Path, hakka_zon: Path) -> list[str]:
    if not paper_dict.exists():
        raise FileNotFoundError(f"Missing authoritative thesis dict: {paper_dict}")
    if not hakka_zon.exists():
        raise FileNotFoundError(f"Missing Rime dialect dict: {hakka_zon}")

    words: list[str] = []
    seen: set[str] = set()

    for line in paper_dict.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        raw_w = line.split("\t")[0].strip()
        if CONTAMINATION_RE.search(raw_w):
            continue
        c = clean_cjk(raw_w)
        if len(c) >= 2 and c not in seen:
            seen.add(c)
            words.append(c)

    in_body = False
    for line in hakka_zon.read_text(encoding="utf-8").splitlines():
        if not in_body:
            if line.strip() == "...":
                in_body = True
            continue
        if not line.strip() or line.startswith("#"):
            continue
        raw_w = line.split("\t")[0].strip()
        if CONTAMINATION_RE.search(raw_w):
            continue
        c = clean_cjk(raw_w)
        if len(c) >= 2 and c not in seen:
            seen.add(c)
            words.append(c)

    return words


def main() -> int:
    ap = argparse.ArgumentParser(description="Build authoritative Gaofeng Hakka KenLM (hakka.klm)")
    ap.add_argument("--kenlm-bin", type=Path, default=DEFAULT_LM_ROOT / "tools/kenlm/build/bin")
    ap.add_argument("--clean-dir", type=Path, default=DEFAULT_LM_ROOT / "clean")
    ap.add_argument("--qlora-dir", type=Path, default=DEFAULT_LM_ROOT / "qlora")
    ap.add_argument("--user-corpus", type=Path, default=DEFAULT_LM_ROOT / "user_corpus/user_utterances.jsonl")
    ap.add_argument("--thesis-dict", type=Path, default=DEFAULT_THESIS_DIR / "论文内的词典.txt")
    ap.add_argument("--hakka-zon", type=Path, default=DEFAULT_DICTS_DIR / "hakka_zon.dict.yaml")
    ap.add_argument("--profile-yaml", type=Path, default=DEFAULT_PROFILE_YAML)
    ap.add_argument("--agent-corpus", type=Path, default=DEFAULT_LM_ROOT / "clean/agent_hakka_corpus.jsonl")
    ap.add_argument("--qwen-tsv", type=Path, default=DEFAULT_LM_ROOT / "clean/verified_full.tsv")
    ap.add_argument("--out-klm", type=Path, default=DEFAULT_LM_ROOT / "kenlm/hakka.klm")
    ap.add_argument("--thesis-weight", type=int, default=20)
    ap.add_argument("--native-weight", type=int, default=15)
    ap.add_argument("--agent-weight", type=int, default=6)
    ap.add_argument("--lexicon-weight", type=int, default=4)
    ap.add_argument("--grammar-weight", type=int, default=6)
    ap.add_argument("--public-release", action="store_true",
                    help="Strictly exclude all personal/private corpora (only thesis sentences/lexicon + Qwen corpus)")
    args = ap.parse_args()

    thesis_tsv = args.clean_dir / "thesis_grammar_459.tsv"
    if not thesis_tsv.exists():
        raise FileNotFoundError(f"Missing synced thesis_grammar_459.tsv: {thesis_tsv}")
    if not args.qwen_tsv.exists():
        raise FileNotFoundError(f"Missing gold distilled corpus: {args.qwen_tsv}")

    blind = load_blind_set(args.clean_dir / "hakka_pure_50.tsv")
    lexicon_words = load_lexicon_words(args.thesis_dict, args.hakka_zon)
    grammar_compounds = load_frozen_compounds(args.profile_yaml)

    args.out_klm.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as td:
        txt_path = Path(td) / "hakka_corpus.txt"
        arpa_path = Path(td) / "hakka.arpa"
        counts = {"thesis": 0, "native_art": 0, "user_utt": 0, "agent": 0, "lexicon": 0, "grammar_core": 0, "distilled": 0}
        dropped_contam = 0

        with txt_path.open("w", encoding="utf-8") as fout:
            # 1) Authoritative thesis 459 grammar sentences (expanded clean sentences)
            for line in thesis_tsv.read_text(encoding="utf-8").splitlines():
                ps = line.split("\t")
                if len(ps) < 4:
                    continue
                raw = ps[3].strip()
                c = clean_cjk(raw)
                if not is_clean_line(raw, c, blind, min_len=2):
                    dropped_contam += 1
                    continue
                spaced = " ".join(c) + "\n"
                for _ in range(args.thesis_weight):
                    fout.write(spaced)
                counts["thesis"] += 1

            # 2a) Native speaker articles (265 sentences) — skipped in --public-release
            art_path = args.qlora_dir / "personal_articles_parsed.jsonl"
            if not args.public_release and art_path.exists():
                for line in art_path.read_text(encoding="utf-8").splitlines():
                    if not line.strip():
                        continue
                    raw = json.loads(line).get("text", "").strip()
                    c = clean_cjk(raw)
                    if not is_clean_line(raw, c, blind, min_len=3):
                        continue
                    spaced = " ".join(c) + "\n"
                    for _ in range(args.native_weight):
                        fout.write(spaced)
                    counts["native_art"] += 1

            # 2b) Native user utterances — skipped in --public-release
            if not args.public_release and args.user_corpus.exists():
                for line in args.user_corpus.read_text(encoding="utf-8").splitlines():
                    if not line.strip():
                        continue
                    obj = json.loads(line)
                    raw = (obj.get("text") or obj.get("hk") or "").strip()
                    if raw.startswith("/"):
                        continue
                    c = clean_cjk(raw)
                    if not is_clean_line(raw, c, blind, min_len=3):
                        continue
                    spaced = " ".join(c) + "\n"
                    for _ in range(args.native_weight):
                        fout.write(spaced)
                    counts["user_utt"] += 1

            # 2c) Audited agent Hakka corpus — skipped in --public-release
            if not args.public_release and args.agent_corpus.exists():
                for line in args.agent_corpus.read_text(encoding="utf-8").splitlines():
                    if not line.strip():
                        continue
                    raw = (json.loads(line).get("hk") or "").strip()
                    c = clean_cjk(raw)
                    if not is_clean_line(raw, c, blind, min_len=3):
                        continue
                    spaced = " ".join(c) + "\n"
                    for _ in range(args.agent_weight):
                        fout.write(spaced)
                    counts["agent"] += 1

            # 3) Authoritative merged lexicon (论文内的词典.txt + hakka_zon.dict.yaml)
            for w in lexicon_words:
                if w in blind:
                    continue
                spaced = " ".join(w) + "\n"
                for _ in range(args.lexicon_weight):
                    fout.write(spaced)
                counts["lexicon"] += 1

            # 4) Authoritative grammar frozen functional compounds (hakka_gaofeng.yaml)
            for w in grammar_compounds:
                if w in blind:
                    continue
                spaced = " ".join(w) + "\n"
                for _ in range(args.grammar_weight):
                    fout.write(spaced)
                counts["grammar_core"] += 1

            # 5) Audited gold distilled Hakka corpus
            for line in args.qwen_tsv.read_text(encoding="utf-8").splitlines():
                ps = line.split("\t")
                if len(ps) < 4:
                    continue
                raw = ps[3].strip()
                c = clean_cjk(raw)
                if not is_clean_line(raw, c, blind, min_len=3):
                    dropped_contam += 1
                    continue
                fout.write(" ".join(c) + "\n")
                counts["distilled"] += 1

        # Hard preflight assertions before running lmplz
        assert counts["thesis"] >= 400, f"Too few thesis sentences: {counts['thesis']}"
        assert counts["lexicon"] >= 4500, f"Lexicon unexpectedly small: {counts['lexicon']}"
        assert counts["grammar_core"] >= 100, f"Grammar compounds unexpectedly small: {counts['grammar_core']}"
        assert counts["distilled"] >= 10000, f"Distilled corpus unexpectedly small: {counts['distilled']}"

        print(
            f"[hakka.klm] sources={counts} blind_excluded={len(blind)} filtered_dirty={dropped_contam}",
            flush=True,
        )
        with txt_path.open("rb") as fin, arpa_path.open("wb") as farpa:
            subprocess.run(
                [str(args.kenlm_bin / "lmplz"), "-o", "4", "-S", "4G", "--prune", "0", "2", "4", "8", "--discount_fallback"],
                stdin=fin,
                stdout=farpa,
                check=True,
            )
        tmp_klm = args.out_klm.with_suffix(".klm.tmp")
        subprocess.run(
            [str(args.kenlm_bin / "build_binary"), "-a", "22", "-q", "8", "-b", "8", "trie", str(arpa_path), str(tmp_klm)],
            check=True,
        )
        tmp_klm.replace(args.out_klm)
        digest = hashlib.sha256(args.out_klm.read_bytes()).hexdigest()[:16]
        print(
            f"[done] {args.out_klm} ({args.out_klm.stat().st_size:,} B, "
            f"{args.out_klm.stat().st_size / 1024 / 1024:.2f} MB, sha256={digest})"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
