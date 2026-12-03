#!/usr/bin/env python3
"""
Local corpus preparation for Hkrime bilingual (<ZH> / <HAKKA>) Tiny Char-LM + Reranker.

Privacy contract:
  - Runs 100% locally offline.
  - All inputs and outputs stay outside git (e.g. ~/.local/share/hkrime-lm/).
  - Prints only aggregate statistics, never raw personal text.
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import random
import re
import zlib
from collections import Counter
from pathlib import Path

FRONTMATTER_RE = re.compile(r"\A---\s*\n.*?\n---\s*\n", re.DOTALL)
FENCED_CODE_RE = re.compile(r"```.*?```", re.DOTALL)
INLINE_CODE_RE = re.compile(r"`[^`\n]+`")
MD_IMAGE_RE = re.compile(r"!\[[^\]]*\]\([^)]+\)")
MD_LINK_RE = re.compile(r"\[([^\]]+)\]\([^)]+\)")
HTML_TAG_RE = re.compile(r"<[^>]+>")
URL_RE = re.compile(r"https?://\S+|www\.\S+", re.IGNORECASE)
LONG_DIGITS_RE = re.compile(r"\d{6,}")
SPLIT_RE = re.compile(r"[\r\n。！？!?；;]+")
KEEP_CHAR_RE = re.compile(r"[^\u3400-\u9fff\uF900-\uFAFF\U00020000-\U0002A6DF，、：]")
CJK_RE = re.compile(r"[\u3400-\u9fff\uF900-\uFAFF\U00020000-\U0002A6DF]")

HAKKA_STRONG_MARKERS = set("𠊎佢冇係嘅咁吂忒佢哋𠊎兜")
HAKKA_PHRASE_MARKERS = (
    "转屋", "轉屋", "食饭", "食飯", "讲话", "講話", "系唔系", "係唔係",
    "无么", "冇麼", "么个", "麼个", "做么", "做麼", "哪位", "里只", "箇只",
    "几多", "幾多", "后生", "後生", "日头", "日頭", "落水", "天光", "暗晡",
)


def is_hakka_text(text: str, hint_hakka: bool = False) -> bool:
    if hint_hakka:
        return True
    if any(ch in HAKKA_STRONG_MARKERS for ch in text):
        return True
    if any(p in text for p in HAKKA_PHRASE_MARKERS):
        return True
    return False


def clean_sentence(raw: str) -> str:
    s = URL_RE.sub(" ", raw)
    s = HTML_TAG_RE.sub(" ", s)
    if LONG_DIGITS_RE.search(s):
        return ""
    s = KEEP_CHAR_RE.sub("", s)
    s = re.sub(r"[，、：]{2,}", "，", s).strip("，、：")
    cjk_count = len(CJK_RE.findall(s))
    if cjk_count < 2 or len(s) > 120:
        return ""
    if cjk_count / max(1, len(s)) < 0.75:
        return ""
    return s


def read_tsv_sentences(path: Path) -> list[tuple[str, str]]:
    """Read (schema_or_source, sentence) pairs from sentences.tsv."""
    if not path.exists():
        return []
    out: list[tuple[str, str]] = []
    with path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            line = line.rstrip("\r\n")
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) >= 3:
                schema, text = parts[1], parts[2]
            elif len(parts) == 2:
                schema, text = parts[0], parts[1]
            else:
                schema, text = "", parts[0]
            for seg in SPLIT_RE.split(text):
                c = clean_sentence(seg)
                if c:
                    out.append((schema, c))
    return out


def extract_markdown_dir(root: Path) -> list[tuple[bool, str]]:
    if not root.exists():
        return []
    out: list[tuple[bool, str]] = []
    for p in sorted(root.rglob("*.md")):
        if "/.trash/" in str(p) or "/.git/" in str(p):
            continue
        name_lower = p.name.lower()
        hint_hakka = ("客家" in p.name) or ("客语" in p.name) or ("hakka" in name_lower)
        try:
            raw = p.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        raw = FRONTMATTER_RE.sub("", raw)
        raw = FENCED_CODE_RE.sub("\n", raw)
        raw = INLINE_CODE_RE.sub(" ", raw)
        raw = MD_IMAGE_RE.sub(" ", raw)
        raw = MD_LINK_RE.sub(r"\1", raw)
        for line in raw.splitlines():
            stripped = line.strip()
            if not stripped or stripped.startswith("|") or stripped.startswith("#"):
                continue
            for seg in SPLIT_RE.split(stripped):
                c = clean_sentence(seg)
                if c:
                    out.append((hint_hakka, c))
    return out


def read_rime_dict_words(paths: list[Path], min_len: int = 2, max_len: int = 8) -> list[tuple[str, int]]:
    words: dict[str, int] = {}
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
                w = parts[0].strip()
                if not (min_len <= len(w) <= max_len):
                    continue
                if len(CJK_RE.findall(w)) != len(w):
                    continue
                freq = 1
                if len(parts) >= 3:
                    try:
                        freq = max(1, int(float(parts[2])))
                    except ValueError:
                        freq = 1
                if w not in words or freq > words[w]:
                    words[w] = freq
    return list(words.items())


def extract_lccc_gz(path: Path, max_sents: int = 180000) -> list[str]:
    """Read spoken dialogue sentences from a (possibly Range-truncated) LCCC .jsonl.gz slice."""
    if not path.exists():
        return []
    out: list[str] = []
    decomp = zlib.decompressobj(16 + zlib.MAX_WBITS)
    buf = ""
    with path.open("rb") as f:
        while len(out) < max_sents:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            try:
                text = decomp.decompress(chunk).decode("utf-8", errors="ignore")
            except zlib.error:
                break
            buf += text
            lines = buf.split("\n")
            buf = lines.pop()
            for line in lines:
                if len(out) >= max_sents:
                    break
                line = line.strip()
                if not line:
                    continue
                try:
                    obj = json.loads(line)
                except json.JSONDecodeError:
                    continue
                utts = obj.get("conversation") if isinstance(obj, dict) else (obj if isinstance(obj, list) else None)
                if not isinstance(utts, list):
                    continue
                for u in utts:
                    if not isinstance(u, str):
                        continue
                    for seg in SPLIT_RE.split(u.replace(" ", "")):
                        c = clean_sentence(seg)
                        if c and len(c) >= 4:
                            out.append(c)
                            if len(out) >= max_sents:
                                break
    return out


def extract_wiki_json(path: Path, max_sents: int = 120000) -> list[str]:
    """Read written Chinese sentences from a (possibly Range-truncated) wikipedia-cn JSON slice."""
    if not path.exists():
        return []
    raw = path.read_text(encoding="utf-8", errors="ignore")
    out: list[str] = []
    comp_re = re.compile(r'"completion"\s*:\s*"((?:[^"\\]|\\.)*)"')
    for m in comp_re.finditer(raw):
        if len(out) >= max_sents:
            break
        try:
            text = json.loads('"' + m.group(1) + '"')
        except json.JSONDecodeError:
            continue
        for seg in SPLIT_RE.split(text):
            c = clean_sentence(seg)
            if c and len(c) >= 5:
                out.append(c)
                if len(out) >= max_sents:
                    break
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description="Prepare local bilingual corpus for Tiny Char-LM")
    ap.add_argument("--lm-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm")
    ap.add_argument("--mds-dir", type=Path, default=Path.home() / "documents/mds")
    ap.add_argument("--blogs-dir", type=Path, default=Path.home() / "Documents/blogs/posts")
    ap.add_argument("--assets-dir", type=Path, default=Path("hkrime/app/src/main/assets/rime"))
    ap.add_argument("--lccc-gz", type=Path, default=Path.home() / ".local/share/hkrime-lm/public/lccc_slice.jsonl.gz")
    ap.add_argument("--wiki-json", type=Path, default=Path.home() / ".local/share/hkrime-lm/public/wiki_slice.json")
    ap.add_argument("--val-ratio", type=float, default=0.05)
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    clean_dir = args.lm_dir / "clean"
    raw_dir = args.lm_dir / "raw"
    clean_dir.mkdir(parents=True, exist_ok=True)

    # Collect natural sentences: (lang, source, weight, text)
    # Deduplicate by (lang, text), keeping highest weight.
    natural: dict[tuple[str, str], tuple[str, int]] = {}

    def add_natural(lang: str, source: str, weight: int, text: str) -> None:
        key = (lang, text)
        prev = natural.get(key)
        if prev is None or weight > prev[1]:
            natural[key] = (source, weight)

    # 1) Phone live sentences (highest personal weight)
    for schema, text in read_tsv_sentences(raw_dir / "phone_sentences.tsv"):
        lang = "HAKKA" if ("hakka" in schema.lower() or is_hakka_text(text)) else "ZH"
        add_natural(lang, "phone", 4, text)

    # 2) WeChat self-only (only from user-specified conversations, never others)
    for _, text in read_tsv_sentences(clean_dir / "wechat_self.tsv"):
        lang = "HAKKA" if is_hakka_text(text) else "ZH"
        add_natural(lang, "wechat_self", 3, text)

    # 3) Personal markdown notes & Hakka articles (weight 2)
    for hint_hakka, text in extract_markdown_dir(args.mds_dir):
        lang = "HAKKA" if is_hakka_text(text, hint_hakka) else "ZH"
        add_natural(lang, "mds", 2, text)

    for hint_hakka, text in extract_markdown_dir(args.blogs_dir):
        lang = "HAKKA" if is_hakka_text(text, hint_hakka) else "ZH"
        add_natural(lang, "blogs", 2, text)

    # Stratified train / val split (95% / 5%)
    rng = random.Random(args.seed)
    by_bucket: dict[tuple[str, str], list[tuple[str, int]]] = {}
    for (lang, text), (source, weight) in natural.items():
        by_bucket.setdefault((lang, source), []).append((text, weight))

    train_rows: list[tuple[str, str, int, str]] = []
    val_rows: list[tuple[str, str, int, str]] = []

    for (lang, source), items in sorted(by_bucket.items()):
        items.sort(key=lambda x: hashlib.md5(x[0].encode("utf-8")).hexdigest())
        rng.shuffle(items)
        n_val = max(1, int(len(items) * args.val_ratio)) if len(items) >= 20 else 0
        for text, weight in items[:n_val]:
            val_rows.append((lang, source, weight, text))
        for text, weight in items[n_val:]:
            train_rows.append((lang, source, weight, text))

    # 4) Dictionary lexical priors (TRAIN ONLY — never leak into val)
    hakka_dicts = [
        args.assets_dir / "hakka.dict.yaml",
        args.assets_dir / "hakka_zon.dict.yaml",
    ]
    extra_hakka_dir = Path.home() / "Projects/common/rime"
    if extra_hakka_dir.exists():
        hakka_dicts.extend(sorted(extra_hakka_dir.glob("hakka_*.dict.yaml")))
    hakka_words = read_rime_dict_words(hakka_dicts, min_len=2, max_len=8)
    val_texts = {t for _, _, _, t in val_rows}
    for w, _ in hakka_words:
        if w not in val_texts:
            train_rows.append(("HAKKA", "hakka_dict", 1, w))

    # Top Mandarin dictionary words (train prior for short/common words)
    zh_dicts = [
        args.assets_dir / "cn_dicts/base.dict.yaml",
    ]
    zh_words = read_rime_dict_words(zh_dicts, min_len=2, max_len=6)
    zh_words.sort(key=lambda x: x[1], reverse=True)
    for w, _ in zh_words[:60000]:
        if w not in val_texts:
            train_rows.append(("ZH", "zh_dict", 1, w))

    train_path = clean_dir / "train.tsv"
    val_path = clean_dir / "val.tsv"
    with train_path.open("w", encoding="utf-8") as f:
        for lang, source, weight, text in train_rows:
            f.write(f"{lang}\t{source}\t{weight}\t{text}\n")
    with val_path.open("w", encoding="utf-8") as f:
        for lang, source, weight, text in val_rows:
            f.write(f"{lang}\t{source}\t{weight}\t{text}\n")

    # 5) Public Chinese base pretraining corpus (LCCC spoken + Wiki written, strictly disjoint from val)
    pub_lccc = [s for s in extract_lccc_gz(args.lccc_gz, max_sents=180000) if s not in val_texts]
    pub_wiki = [s for s in extract_wiki_json(args.wiki_json, max_sents=120000) if s not in val_texts]
    public_path = clean_dir / "public_pretrain.tsv"
    with public_path.open("w", encoding="utf-8") as f:
        for s in pub_lccc:
            f.write(f"ZH\tpub_lccc\t1\t{s}\n")
        for s in pub_wiki:
            f.write(f"ZH\tpub_wiki\t1\t{s}\n")

    stats = {
        "train_total": len(train_rows),
        "val_total": len(val_rows),
        "public_pretrain_lccc": len(pub_lccc),
        "public_pretrain_wiki": len(pub_wiki),
        "train_by_lang": dict(Counter(r[0] for r in train_rows)),
        "val_by_lang": dict(Counter(r[0] for r in val_rows)),
        "train_by_source": dict(Counter(f"{r[0]}:{r[1]}" for r in train_rows)),
        "val_by_source": dict(Counter(f"{r[0]}:{r[1]}" for r in val_rows)),
        "train_chars": sum(len(r[3]) for r in train_rows),
        "val_chars": sum(len(r[3]) for r in val_rows),
    }
    (clean_dir / "stats.json").write_text(json.dumps(stats, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(stats, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
