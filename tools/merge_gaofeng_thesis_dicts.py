#!/usr/bin/env python3
"""
将《高峰客家话研究论文》产出的单字音表与方言词汇表，增量合并到 hkrime 词库：
  - hkrime/app/src/main/assets/rime/hakka.dict.yaml
  - hkrime/app/src/main/assets/rime/hakka_zon.dict.yaml

核心原则：
1. 去除声调数字（1/2/3/4）并将 -w 韵母合并至 -u（cw->cu, thw->thu, zw->zu, sw->su）。
2. 对论文中不在 838 标准音节集内的 21 个音节按高峰客家话音系规律修正回标准拼写：
   - 儿化鼻化变韵回本字音：cing->ci, jng->ji, ling->li, ming->mi, zing->zi,
     peng->pe, theng->the, zeng->ze
   - 特殊方言变韵回标准音：bon->ban, gian->gia, mian->man
   - 中古推导声韵异化修正：bim->bin, pim->pin, bip->bit, biam->ben, miam->men,
     fot->fat, vot->vat, giut->git, siut->sit, beu->peu
3. 保留现有 hakka.dict.yaml 全部条目与百万级高频口语权重骨架；
   - 论文实测读音（wt=100 §3.6 同音字表、wt=80 第4章核验词汇）缺失项以合理字频补入；
   - 论文中古推导读音（wt=30）仅作为低权重兜底补入，绝不顶掉常用字与实测音。
4. 增量合并 gaofeng_hakka_vocab.dict.yaml 至 hakka_zon.dict.yaml，
   保留现有核心用语与现代/口语词条，严格去重并校验 100% 落入 838 标准音节集。
"""
from __future__ import annotations

import argparse
import os
import re
from collections import defaultdict
from pathlib import Path

SYL_FIX: dict[str, str] = {
    # 儿化鼻化变韵回本字音
    "cing": "ci",
    "jng": "ji",
    "ling": "li",
    "ming": "mi",
    "zing": "zi",
    "peng": "pe",
    "theng": "the",
    "zeng": "ze",
    # 特殊方言变韵回标准音
    "bon": "ban",
    "gian": "gia",
    "mian": "man",
    # 中古推导声韵配合异化修正（双唇闭口异化、唇齿合口、细音合口）
    "bim": "bin",
    "pim": "pin",
    "bip": "bit",
    "biam": "ben",
    "miam": "men",
    "fot": "fat",
    "vot": "vat",
    "giut": "git",
    "siut": "sit",
    "beu": "peu",
}


def norm_syl(raw: str) -> str:
    s = re.sub(r"[1-9]$", "", raw.strip())
    if s.endswith("w"):
        s = s[:-1] + "u"
    return SYL_FIX.get(s, s)


def load_std_syllables(path: Path) -> set[str]:
    syls: set[str] = set()
    with path.open(encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            if s and not s.startswith("#"):
                syls.add(s)
    return syls


def load_modern_char_freq(cn_dict_path: Path) -> dict[str, int]:
    """从 8105.dict.yaml 读取单字现代字频，取每个字的最大权重。"""
    freq: dict[str, int] = {}
    if not cn_dict_path.exists():
        return freq
    in_body = False
    with cn_dict_path.open(encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\r\n")
            if not in_body:
                if line == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) >= 3 and len(parts[0]) == 1 and parts[2].isdigit():
                ch, wt = parts[0], int(parts[2])
                if wt > freq.get(ch, 0):
                    freq[ch] = wt
    return freq


def split_header_and_body(path: Path) -> tuple[list[str], list[str]]:
    header: list[str] = []
    body: list[str] = []
    in_body = False
    with path.open(encoding="utf-8") as f:
        for line in f:
            raw = line.rstrip("\r\n")
            if not in_body:
                header.append(raw)
                if raw == "...":
                    in_body = True
            else:
                body.append(raw)
    return header, body


def parse_rime_entries(body: list[str]) -> list[tuple[str, str, str]]:
    out: list[tuple[str, str, str]] = []
    for line in body:
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        w = parts[0]
        c = parts[1] if len(parts) > 1 else ""
        wt = parts[2] if len(parts) > 2 else ""
        out.append((w, c, wt))
    return out


def merge_chars(
    hakka_dict_path: Path,
    thesis_chars_path: Path,
    std_syls: set[str],
    modern_freq: dict[str, int],
    dry_run: bool,
) -> dict[str, int]:
    header, body = split_header_and_body(hakka_dict_path)
    # 避免重复写入历史追加段：若之前已合并过，截断旧的论文合并区
    marker = "# === 论文《高峰客家话研究》增补单字音"
    clean_body: list[str] = []
    for line in body:
        if line.startswith(marker):
            break
        clean_body.append(line)
    while clean_body and not clean_body[-1].strip():
        clean_body.pop()

    existing_entries = parse_rime_entries(clean_body)

    existing_pairs: set[tuple[str, str]] = set()
    existing_char_max_wt: dict[str, int] = defaultdict(int)
    existing_char_min_wt: dict[str, int] = {}
    for w, c, wt_str in existing_entries:
        existing_pairs.add((w, c))
        wt = int(wt_str) if wt_str.isdigit() else 100
        if wt > existing_char_max_wt[w]:
            existing_char_max_wt[w] = wt
        if w not in existing_char_min_wt or wt < existing_char_min_wt[w]:
            existing_char_min_wt[w] = wt

    _, t_body = split_header_and_body(thesis_chars_path)
    t_entries = parse_rime_entries(t_body)

    # 先按 (char, norm_syl) 聚合，保留论文中最高来源权重（100 > 80 > 30）
    best_thesis: dict[tuple[str, str], int] = {}
    skipped_invalid = 0
    for w, c, wt_str in t_entries:
        if len(w) != 1:
            continue
        s = norm_syl(c)
        if s not in std_syls:
            skipped_invalid += 1
            continue
        src_wt = int(wt_str) if wt_str.isdigit() else 30
        key = (w, s)
        if src_wt > best_thesis.get(key, 0):
            best_thesis[key] = src_wt

    added_attested_new_char: list[tuple[str, str, int]] = []
    added_derived_new_char: list[tuple[str, str, int]] = []
    skipped_existing_char_alt = 0

    for (ch, syl), src_wt in sorted(best_thesis.items(), key=lambda x: (-x[1], x[0][0], x[0][1])):
        if (ch, syl) in existing_pairs:
            continue
        # 仅补入原词典完全缺失的汉字，不向已有字注入异读，防止污染 Rime 对 base.dict.yaml 的自动编码
        if ch in existing_char_max_wt:
            skipped_existing_char_alt += 1
            continue
        mf = modern_freq.get(ch, 0)

        if src_wt >= 80:
            # 原词典缺失字的新增实测读音（§3.6 同音字表 100 / Ch.4 核验词表 80）
            base = mf if mf > 0 else (1000 if src_wt == 100 else 800)
            wt = max(500, min(base, 500000))
            added_attested_new_char.append((ch, syl, wt))
        else:
            # 原词典缺失字的中古推导读音（约 1.2 万生僻/书面字）：按 0.15 衰减保留现代字频相对序
            wt = max(10, min(int(mf * 0.15), 2000)) if mf > 0 else 30
            added_derived_new_char.append((ch, syl, wt))

    if not dry_run:
        out_lines: list[str] = []
        out_lines.extend(header)
        out_lines.extend(clean_body)
        out_lines.append("")
        out_lines.append(
            f"{marker}（实测缺失字 {len(added_attested_new_char)} / "
            f"中古推导缺失字 {len(added_derived_new_char)}） ==="
        )
        for ch, syl, wt in sorted(added_attested_new_char, key=lambda x: (-x[2], x[0], x[1])):
            out_lines.append(f"{ch}\t{syl}\t{wt}")
        for ch, syl, wt in sorted(added_derived_new_char, key=lambda x: (-x[2], x[0], x[1])):
            out_lines.append(f"{ch}\t{syl}\t{wt}")
        hakka_dict_path.write_text("\n".join(out_lines) + "\n", encoding="utf-8")

    return {
        "existing_entries": len(existing_entries),
        "existing_chars": len(existing_char_max_wt),
        "added_attested_new_char": len(added_attested_new_char),
        "added_derived_new_char": len(added_derived_new_char),
        "skipped_existing_char_alt": skipped_existing_char_alt,
        "skipped_invalid": skipped_invalid,
        "total_chars_after": len(set(existing_char_max_wt.keys()) | {c for c, _, _ in added_attested_new_char} | {c for c, _, _ in added_derived_new_char}),
    }


def parse_paper_dict_entries(paper_dict_path: Path) -> list[tuple[str, str, str]]:
    """从权威《论文内的词典.txt》（Tab 分隔：词汇\t高峰拼音\tIPA\t释义）读取词条。"""
    if not paper_dict_path.exists():
        return []
    out: list[tuple[str, str, str]] = []
    for line in paper_dict_path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 2:
            continue
        w = parts[0].strip().replace("囥", "㔷")
        py = parts[1].strip()
        if len(w) >= 2 and "□" not in w and py:
            out.append((w, py, "100"))
    return out


def merge_vocab(
    hakka_zon_path: Path,
    thesis_vocab_path: Path,
    paper_dict_path: Path,
    std_syls: set[str],
    dry_run: bool,
) -> dict[str, int]:
    header, body = split_header_and_body(hakka_zon_path)
    marker = "# === 论文《高峰客家话研究》增补方言词汇"
    clean_body: list[str] = []
    for line in body:
        if line.startswith(marker):
            break
        clean_body.append(line)
    while clean_body and not clean_body[-1].strip():
        clean_body.pop()

    existing_entries = parse_rime_entries(clean_body)
    existing_word_code: set[tuple[str, str]] = set()
    existing_words: set[str] = set()
    for w, c, _ in existing_entries:
        existing_words.add(w)
        existing_word_code.add((w, c.strip()))

    # 优先读取最新权威《论文内的词典.txt》，再补充 gaofeng_hakka_vocab.dict.yaml
    t_entries = parse_paper_dict_entries(paper_dict_path)
    if thesis_vocab_path.exists():
        _, t_body = split_header_and_body(thesis_vocab_path)
        t_entries.extend(parse_rime_entries(t_body))

    added_new_words: list[tuple[str, str, int]] = []
    added_coded_readings: list[tuple[str, str, int]] = []
    seen_new: set[tuple[str, str]] = set()
    skipped_invalid = 0
    skipped_dup = 0

    for w, c, wt_str in t_entries:
        if len(w) < 2:
            continue
        syls = [norm_syl(x) for x in c.split()]
        if not syls or len(syls) != len(w) or any(s not in std_syls for s in syls):
            skipped_invalid += 1
            continue
        norm_code = " ".join(syls)
        key = (w, norm_code)
        if key in existing_word_code or key in seen_new:
            skipped_dup += 1
            continue
        seen_new.add(key)
        src_wt = int(wt_str) if wt_str.isdigit() else 90
        out_wt = 25000 if src_wt >= 100 else 20000
        if w not in existing_words:
            added_new_words.append((w, norm_code, out_wt))
        else:
            skipped_dup += 1

    if not dry_run:
        out_lines: list[str] = []
        out_lines.extend(header)
        out_lines.extend(clean_body)
        out_lines.append("")
        out_lines.append(
            f"{marker}（新增方言词 {len(added_new_words)}） ==="
        )
        for w, code, wt in added_new_words:
            out_lines.append(f"{w}\t{code}\t{wt}")
        hakka_zon_path.write_text("\n".join(out_lines) + "\n", encoding="utf-8")

    return {
        "existing_entries": len(existing_entries),
        "existing_words": len(existing_words),
        "added_new_words": len(added_new_words),
        "added_coded_readings": len(added_coded_readings),
        "skipped_invalid": skipped_invalid,
        "skipped_dup": skipped_dup,
        "total_words_after": len(existing_words) + len({w for w, _, _ in added_new_words}),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="合并《高峰客家话研究论文》单字表与词汇表到 hkrime")
    parser.add_argument(
        "--thesis-dir",
        type=Path,
        default=Path("/home/hazukie/Documents/texs/高峰客家话研究论文"),
    )
    parser.add_argument(
        "--rime-dir",
        type=Path,
        default=Path("hkrime/app/src/main/assets/rime"),
    )
    parser.add_argument(
        "--std-syllables",
        type=Path,
        default=Path("hkrime/app/src/main/assets/app/hakka_syllables.txt"),
    )
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--vocab-only", action="store_true", help="仅增量合并方言词库 hakka_zon.dict.yaml，不改动单字表")
    args = parser.parse_args()

    std_syls = load_std_syllables(args.std_syllables)
    modern_freq = load_modern_char_freq(args.rime_dir / "cn_dicts" / "8105.dict.yaml")
    print(f"Loaded std_syllables={len(std_syls)}, modern_char_freq={len(modern_freq)}")

    dicts_dir = args.rime_dir / "dicts"
    if not args.vocab_only:
        char_stats = merge_chars(
            dicts_dir / "hakka.dict.yaml",
            args.thesis_dir / "gaofeng_hakka_chars.dict.yaml",
            std_syls,
            modern_freq,
            args.dry_run,
        )
        print("hakka.dict.yaml merge stats:", char_stats)

    vocab_stats = merge_vocab(
        dicts_dir / "hakka_zon.dict.yaml",
        args.thesis_dir / "gaofeng_hakka_vocab.dict.yaml",
        args.thesis_dir / "论文内的词典.txt",
        std_syls,
        args.dry_run,
    )
    print("hakka_zon.dict.yaml merge stats:", vocab_stats)


if __name__ == "__main__":
    main()
