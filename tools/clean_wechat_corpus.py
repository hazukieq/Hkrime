#!/usr/bin/env python3
"""
Clean locally exported WeChat JSONL chat logs (e.g. from `wxextract --format jsonl`)
into a clean personal sentence corpus (`sentences.tsv`) compatible with
`build_hakka_gram.py --personal-sentences`.

Privacy note:
  - Runs 100% locally offline.
  - Filters out URLs, XML/system cards, media placeholders, long digit sequences
    (OTP / phone / ID numbers), and non-CJK lines.
  - Never commit exported chat logs or cleaned personal sentence corpora to git.
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

URL_RE = re.compile(r"https?://\S+|www\.\S+", re.IGNORECASE)
BRACKET_PLACEHOLDER_RE = re.compile(r"\[[^\]]{1,12}\]")
LONG_DIGITS_RE = re.compile(r"\d{6,}")
CJK_CHAR_RE = re.compile(r"[\u3400-\u9fff]")
SPLIT_SENT_RE = re.compile(r"[\r\n。！？!?；;]+")


def is_self_message(rec: dict) -> bool:
    for key in ("is_sender", "is_self", "from_me", "is_me", "self"):
        if key in rec:
            v = rec[key]
            if isinstance(v, bool):
                return v
            if isinstance(v, (int, float)):
                return int(v) == 1
            if isinstance(v, str):
                return v.strip().lower() in ("1", "true", "yes", "me", "self")
    direction = str(rec.get("direction", "")).strip().lower()
    if direction in ("out", "outgoing", "sent"):
        return True
    sender = str(rec.get("sender", rec.get("from", rec.get("role", "")))).strip().lower()
    if sender in ("me", "self", "我", "user", "owner"):
        return True
    return False


def is_plain_text_message(rec: dict) -> bool:
    msg_type = rec.get("type", rec.get("msg_type", rec.get("kind")))
    if msg_type is None:
        return True
    if isinstance(msg_type, int):
        return msg_type == 1
    s = str(msg_type).strip().lower()
    return s in ("1", "text", "txt", "message", "")


def extract_text(rec: dict) -> str:
    for key in ("text", "content", "body", "message", "msg"):
        v = rec.get(key)
        if isinstance(v, str) and v.strip():
            return v
    return ""


def clean_clause(raw: str) -> str | None:
    s = raw.strip()
    if not s or s.startswith("<") or "<msg>" in s or "<?xml" in s:
        return None
    s = URL_RE.sub("", s)
    s = BRACKET_PLACEHOLDER_RE.sub("", s)
    s = re.sub(r"[\t\r\n]+", " ", s).strip()
    s = s.strip("，,、。！？!?;；:：\"'“”‘’()（） ")
    if len(s) < 2 or len(s) > 120:
        return None
    if LONG_DIGITS_RE.search(s):
        return None
    if len(CJK_CHAR_RE.findall(s)) < 2:
        return None
    return s


def iter_jsonl_files(paths: list[str]):
    for raw in paths:
        p = Path(raw)
        if p.is_file():
            yield p
        elif p.is_dir():
            yield from sorted(p.rglob("*.jsonl"))


def main() -> int:
    ap = argparse.ArgumentParser(description="Clean WeChat JSONL export into sentences.tsv")
    ap.add_argument("inputs", nargs="+", help="JSONL files or directories containing .jsonl exports")
    ap.add_argument("-o", "--output", required=True, help="Output TSV path (e.g. /tmp/hkrime-gram-src/wechat_sentences.tsv)")
    ap.add_argument("--include-others", action="store_true", help="Include messages from other people too (default: self only)")
    ap.add_argument("--dedup", action="store_true", help="Deduplicate identical sentences globally")
    args = ap.parse_args()

    out_path = Path(args.output)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    total_records = 0
    kept_records = 0
    written_sentences = 0
    seen: set[str] = set()
    prev_sent = ""

    with out_path.open("w", encoding="utf-8") as fout:
        fout.write("# timestamp\tschema\tsentence\n")
        for jf in iter_jsonl_files(args.inputs):
            with jf.open("r", encoding="utf-8", errors="ignore") as fin:
                for line in fin:
                    line = line.strip()
                    if not line or not line.startswith("{"):
                        continue
                    try:
                        rec = json.loads(line)
                    except json.JSONDecodeError:
                        continue
                    total_records += 1
                    if not is_plain_text_message(rec):
                        continue
                    if not args.include_others and not is_self_message(rec):
                        continue
                    text = extract_text(rec)
                    if not text:
                        continue
                    kept_records += 1
                    ts = str(rec.get("timestamp", rec.get("time", rec.get("create_time", "wechat")))).strip()
                    for part in SPLIT_SENT_RE.split(text):
                        cleaned = clean_clause(part)
                        if not cleaned:
                            continue
                        if cleaned == prev_sent:
                            continue
                        if args.dedup:
                            if cleaned in seen:
                                continue
                            seen.add(cleaned)
                        prev_sent = cleaned
                        fout.write(f"{ts}\twechat\t{cleaned}\n")
                        written_sentences += 1

    print(
        f"[done] scanned={total_records:,}, matched_msgs={kept_records:,}, "
        f"clean_sentences={written_sentences:,} -> {out_path}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
