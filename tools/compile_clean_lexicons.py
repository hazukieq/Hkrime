#!/usr/bin/env python3
"""
Deterministic Offline Lexicon Compiler (`compile_clean_lexicons.py`)
===================================================================
Produces strict 3-column plain-text TSV lexicons (`word<TAB>reading<TAB>ppm`):
  Hakka (`hakka.toml`):
    - `hakka_chars.tsv`: verified Hakka single characters, polyphone-decomposed and
      normalized to 1,000,000 PPM (eliminates Weibo interjection inflation and
      cross-table raw count distortion).
    - `hakka_words.tsv`: verified Hakka dialect vocabulary (`hakka_zon`, `hakka_ext`,
      thesis `word_morphemes.tsv`), 100% explicitly syllabified within 838 standard
      syllables, normalized to 1,000,000 PPM.
    - `hakka_general.tsv`: compact high-frequency modern shared vocabulary (~95k words,
      2..5 chars from `base.dict.yaml` / `base.tsv` with freq >= 8000, excluding
      obscure encyclopedia/RPG-item tail), deterministically annotated offline with
      context/literary-aware Hakka readings, normalized to 1,000,000 PPM.
  Mandarin (`rime_ice.toml`):
    - `cn_dicts/chars.tsv`: empirical polyphone-calibrated Mandarin character table
      normalized to 1,000,000 PPM.
    - `cn_dicts/words.tsv`: compact high-frequency modern Mandarin vocabulary (~110k
      entries, freq >= 6000, explicit valid Pinyin syllables), normalized to 1,000,000 PPM.

All outputs live under `app/src/main/assets/rime/dicts/` and validate 100% against
`[phonology]` rules. Zero empty-reading entries are emitted.
"""
from __future__ import annotations

import argparse
import collections
import io
import math
import re
import subprocess
from pathlib import Path

ROOT = Path("/home/hazukie/Projects/common/trime-workspace/hkrime")
ASSETS_RIME = ROOT / "app/src/main/assets/rime"
DICTS = ASSETS_RIME / "dicts"
CN_DICTS = DICTS / "cn_dicts"
STD_SYLLABLES_PATH = ROOT / "app/src/main/assets/app/hakka_syllables.txt"
THESIS_WORDS_PATH = ROOT / "tools/lexicon/word_morphemes.tsv"

# Standard Hakka phonology orthography fixes (shared with merge_gaofeng_thesis_dicts.py)
SYL_FIX = {
    "cing": "ci", "jng": "ji", "ling": "li", "ming": "mi", "zing": "zi",
    "peng": "pe", "theng": "the", "zeng": "ze",
    "bon": "ban", "gian": "gia", "mian": "man",
    "bim": "bin", "pim": "pin", "bip": "bit", "biam": "ben", "miam": "men",
    "fot": "fat", "vot": "vat", "giut": "git", "siut": "sit", "beu": "peu",
}

MANDARIN_MGS = ("zh", "ch", "sh")
MANDARIN_SINGLES = set("bpmfdtnlgkhjqxrzcsyw")
MANDARIN_ZEROS = set("aeo")
MANDARIN_VOWELS = set("aeiouv")
MANDARIN_CODAS = ("ng", "n", "r")
MANDARIN_SYLLABIC = {"m", "n", "ng", "hm", "hng"}

HAKKA_MGS = ("th", "nz", "ng")
HAKKA_SINGLES = set("bcdfghjklmnpqstvz")
HAKKA_ZEROS = set("aeiou")
HAKKA_VOWELS = set("aeiou")
HAKKA_CODAS = ("ng", "m", "n", "p", "t", "k")
HAKKA_SYLLABIC = {"m", "ng", "mh", "nh", "ngh", "hng", "hngh", "qngh"}
HAKKA_SUFFIX = {"r"}

INTERJECTIONS = {"嗯", "啊", "哦", "呃", "唉", "哼", "喔", "哎", "嗨", "咳", "咦"}
MANDARIN_EXCLUSION_PATTERNS = re.compile(r"(装备|胫甲|胸甲|头箍|护手|护肩|长袍|长靴|天牛|宝螺)$")


# Length-stratified raw-count cutoffs for base.tsv:
# 2-char words are the atomic building blocks of modern Chinese (rime-ice places
# core words like 统一/同一/登陆 in the 5000 band and 同义/通译 in 2000-4000),
# so 2-char words must never be truncated at the same high cutoff as long phrases.
def keep_base_word(w: str, c: float, max_len: int) -> bool:
    n = len(w)
    if n < 2 or n > max_len:
        return False
    if MANDARIN_EXCLUSION_PATTERNS.search(w) and c < 50000.0:
        return False
    if n == 2:
        return c >= 1000.0
    if n <= 4:
        return c >= 5000.0
    return c >= 8000.0


def open_source_lines(path: Path, source_commit: str | None) -> list[str]:
    if path.is_file():
        return path.read_text(encoding="utf-8").splitlines()
    if source_commit:
        rel = path.relative_to(ROOT).as_posix()
        raw = subprocess.check_output(
            ["git", "-C", str(ROOT), "show", f"{source_commit}:{rel}"],
            text=True,
        )
        return raw.splitlines()
    raise FileNotFoundError(f"Missing source lexicon: {path} (pass --source-commit <rev>)")
def norm_thesis_syll(raw: str) -> str:
    s = re.sub(r"[1-9]$", "", raw.strip())
    if s.endswith("w"):
        s = s[:-1] + "u"
    return SYL_FIX.get(s, s)


def valid_phonology_syllable(s: str, mgs, singles, zeros, vowels, codas, syllabic, suffix) -> bool:
    if not s:
        return False
    if s in syllabic or s in suffix:
        return True
    rem = s
    onset = ""
    for mg in mgs:
        if len(rem) > len(mg) and rem.startswith(mg):
            onset = mg
            rem = rem[len(mg):]
            break
    if not onset and rem[0] in singles:
        onset = rem[0]
        rem = rem[1:]
    if not rem:
        return False
    if not onset and rem[0] not in zeros:
        return False
    for cd in codas:
        if len(rem) > len(cd) and rem.endswith(cd):
            nuc = rem[:-len(cd)]
            if 1 <= len(nuc) <= 4 and all(ch in vowels for ch in nuc):
                return True
    return 1 <= len(rem) <= 4 and all(ch in vowels for ch in rem)


def is_cjk(ch: str) -> bool:
    cp = ord(ch)
    return (0x3400 <= cp <= 0x4DBF or 0x4E00 <= cp <= 0x9FFF or
            0xF900 <= cp <= 0xFAFF or cp == 0x3007 or 0x20000 <= cp <= 0x2CEAF)


def normalize_to_ppm(entries: list[tuple[str, str, float]], target_ppm: int = 1_000_000) -> list[tuple[str, str, int]]:
    """Aggregate duplicates by (text, reading) and convert weights to integer PPM (min 1)."""
    agg: dict[tuple[str, str], float] = collections.defaultdict(float)
    for text, reading, w in entries:
        if text and reading and w > 0.0:
            key = (text, reading)
            agg[key] = max(agg[key], w)
    total = sum(agg.values())
    if total <= 0.0:
        return []
    scale = target_ppm / total
    out = []
    for (text, reading), w in agg.items():
        ppm = max(1, int(round(w * scale)))
        out.append((text, reading, ppm))
    out.sort(key=lambda x: (-x[2], len(x[0]), x[1], x[0]))
    return out


def write_tsv(path: Path, header_comment: str, rows: list[tuple[str, str, int]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as f:
        f.write(f"# {header_comment}\n")
        for text, reading, ppm in rows:
            f.write(f"{text}\t{reading}\t{ppm}\n")


def main() -> None:
    parser = argparse.ArgumentParser(description="Compile clean 3-column TSV lexicons.")
    parser.add_argument(
        "--source-commit",
        default="2e686f82",
        help="Git commit to read archived source TSVs from when not present in working tree",
    )
    args = parser.parse_args()
    src_rev = args.source_commit or None

    std_sylls = {
        line.strip()
        for line in STD_SYLLABLES_PATH.open(encoding="utf-8")
        if line.strip() and not line.startswith("#")
    }
    print(f"[init] std_sylls={len(std_sylls)} source_commit={src_rev}")

    # ------------------------------------------------------------------
    # 1. Empirical Mandarin signals from base.tsv + 8105.tsv + others.tsv
    # ------------------------------------------------------------------
    base_char_marginal: collections.Counter[str] = collections.Counter()
    base_char_pron: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    base_words: list[tuple[str, str, float]] = []

    base_path = CN_DICTS / "base.tsv"
    for line in open_source_lines(base_path, src_rev):
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        cols = s.split("\t")
        if len(cols) < 2:
            continue
        w, r = cols[0].strip(), cols[1].strip()
        c = float(cols[2]) if len(cols) >= 3 and cols[2].strip() else 1.0
        if not w or not r:
            continue
        syls = r.split()
        if not all(valid_phonology_syllable(x, MANDARIN_MGS, MANDARIN_SINGLES, MANDARIN_ZEROS,
                                            MANDARIN_VOWELS, MANDARIN_CODAS, MANDARIN_SYLLABIC, set())
                   for x in syls):
            continue
        base_words.append((w, " ".join(syls), c))
        if len(w) == len(syls):
            for ch, sy in zip(w, syls):
                base_char_marginal[ch] += c
                base_char_pron[ch][sy] += c + 1.0

    # Build Mandarin chars.tsv (empirical polyphone decomposition + balanced char prior)
    chars_8105: dict[str, list[tuple[str, float]]] = collections.defaultdict(list)
    for line in open_source_lines(CN_DICTS / "8105.tsv", src_rev):
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        cols = s.split("\t")
        if len(cols) < 2:
            continue
        ch, sy = cols[0].strip(), cols[1].strip()
        if not ch or not sy or not valid_phonology_syllable(
            sy, MANDARIN_MGS, MANDARIN_SINGLES, MANDARIN_ZEROS,
            MANDARIN_VOWELS, MANDARIN_CODAS, MANDARIN_SYLLABIC, set()):
            continue
        c = float(cols[2]) if len(cols) >= 3 and cols[2].strip() else 1.0
        chars_8105[ch].append((sy, c))

    cn_char_entries: list[tuple[str, str, float]] = []
    for ch, items in chars_8105.items():
        # Combine base.tsv word-marginal prior (75%) + 8105 max count (25%)
        # Cap interjection inflation so '嗯/啊' never eclipse '你/好/我'.
        raw_8105 = max(c for _, c in items)
        if ch in INTERJECTIONS:
            raw_8105 = min(raw_8105, 400_000.0)
        marg = base_char_marginal.get(ch, 0.0)
        char_prior = 0.75 * marg + 0.25 * raw_8105 if marg > 0 else raw_8105
        char_prior = max(1.0, char_prior)

        # Decompose polyphone P(r | ch) using empirical ratios in base_char_pron
        pron_counts = base_char_pron.get(ch)
        dedup_items: dict[str, float] = {}
        for sy, c in items:
            dedup_items[sy] = max(dedup_items.get(sy, 0.0), c)

        weights: list[tuple[str, float]] = []
        for sy, c_8105 in dedup_items.items():
            emp = float(pron_counts.get(sy, 0.0)) if pron_counts else 0.0
            # If 8105 explicitly distinguishes weights, blend; if lazy copy-paste, rely on empirical
            raw_mix = emp + 0.05 * c_8105 + (0.01 if c_8105 <= 1.0 else 1.0)
            weights.append((sy, raw_mix))
        sum_w = sum(w for _, w in weights) or 1.0
        for sy, pw in weights:
            cn_char_entries.append((ch, sy, char_prior * (pw / sum_w)))

    cn_chars_ppm = normalize_to_ppm(cn_char_entries)
    write_tsv(CN_DICTS / "chars.tsv",
              "Mandarin calibrated character lexicon (word<TAB>pinyin<TAB>ppm, sum~=1e6)",
              cn_chars_ppm)

    # Compact Mandarin words.tsv (length-stratified cutoffs: 2-char >= 1000, 3-4 >= 5000, 5-6 >= 8000)
    cn_word_entries: list[tuple[str, str, float]] = []
    for w, r, c in base_words:
        if not keep_base_word(w, c, max_len=6):
            continue
        cn_word_entries.append((w, r, c))
    for line in open_source_lines(CN_DICTS / "others.tsv", src_rev):
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        cols = s.split("\t")
        if len(cols) < 2:
            continue
        w, r = cols[0].strip(), cols[1].strip()
        syls = r.split()
        if not all(valid_phonology_syllable(x, MANDARIN_MGS, MANDARIN_SINGLES, MANDARIN_ZEROS,
                                            MANDARIN_VOWELS, MANDARIN_CODAS, MANDARIN_SYLLABIC, set())
                   for x in syls):
            continue
        c = float(cols[2]) if len(cols) >= 3 and cols[2].strip() else 15000.0
        cn_word_entries.append((w, " ".join(syls), max(c, 8000.0)))

    cn_words_ppm = normalize_to_ppm(cn_word_entries, target_ppm=10_000_000)
    write_tsv(CN_DICTS / "words.tsv",
              "Mandarin compact general words lexicon (word<TAB>pinyin<TAB>weight, sum~=1e7)",
              cn_words_ppm)
    print(f"[rime_ice] chars={len(cn_chars_ppm)} words={len(cn_words_ppm)}")

    # ------------------------------------------------------------------
    # 2. Hakka Lexicon Suite (`hakka_chars.tsv`, `hakka_words.tsv`, `hakka_general.tsv`)
    # ------------------------------------------------------------------
    # Collect thesis verified word pronunciation evidence first (literary/dialect usage ratios)
    hk_word_pron_evidence: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    thesis_words: list[tuple[str, str, float]] = []
    if THESIS_WORDS_PATH.is_file():
        for line in THESIS_WORDS_PATH.open(encoding="utf-8"):
            cols = line.rstrip("\r\n").split("\t")
            if len(cols) < 4 or cols[0] == "word":
                continue
            w = cols[0].strip()
            syls = [norm_thesis_syll(x) for x in cols[3].split()]
            if not w or not syls or not all(s in std_sylls for s in syls):
                continue
            if len(w) >= 2:
                thesis_words.append((w, " ".join(syls), 150_000.0))
            if len(w) == len(syls):
                for ch, sy in zip(w, syls):
                    hk_word_pron_evidence[ch][sy] += 2.0

    # Read verified dialect multi-char words from hakka_zon.tsv & hakka_ext.tsv
    zon_raw_explicit: list[tuple[str, str, float]] = []
    zon_raw_empty: list[tuple[str, float]] = []
    for line in open_source_lines(DICTS / "hakka_zon.tsv", src_rev):
        t = line.rstrip("\r\n")
        if not t or t.startswith("#"):
            continue
        cols = t.split("\t")
        if len(cols) < 2:
            continue
        w = cols[0].strip()
        r = cols[1].strip()
        c = float(cols[2]) if len(cols) >= 3 and cols[2].strip() else 25000.0
        if not w:
            continue
        if r:
            syls = r.split()
            if all(s in std_sylls for s in syls):
                zon_raw_explicit.append((w, " ".join(syls), c))
                eff_syls = syls[:-1] if (len(syls) == len(w) + 1 and syls[-1] == "r") else syls
                if len(w) == len(eff_syls):
                    for ch, sy in zip(w, eff_syls):
                        hk_word_pron_evidence[ch][sy] += max(1.0, math.log1p(c))
        else:
            zon_raw_empty.append((w, c))

    ext_explicit: list[tuple[str, str, float]] = []
    ext_empty: list[tuple[str, float]] = []
    for line in open_source_lines(DICTS / "hakka_ext.tsv", src_rev):
        t = line.rstrip("\r\n")
        if not t or t.startswith("#"):
            continue
        cols = t.split("\t")
        if len(cols) < 2:
            continue
        w = cols[0].strip()
        r = cols[1].strip()
        c = float(cols[2]) if len(cols) >= 3 and cols[2].strip() else 25000.0
        if not w:
            continue
        if r:
            syls = r.split()
            if all(s in std_sylls for s in syls):
                ext_explicit.append((w, " ".join(syls), c))
        else:
            ext_empty.append((w, c))

    # Read raw Hakka character entries from hakka.tsv (cleaning parenthesized junk!)
    raw_hk_chars: dict[str, dict[str, float]] = collections.defaultdict(dict)
    raw_hk_phrases: list[tuple[str, str, float]] = []
    for line in open_source_lines(DICTS / "hakka.tsv", src_rev):
        t = line.rstrip("\r\n")
        if not t or t.startswith("#"):
            continue
        cols = t.split("\t")
        if len(cols) < 2:
            continue
        w = cols[0].strip()
        r = cols[1].strip()
        c = float(cols[2]) if len(cols) >= 3 and cols[2].strip() else 10.0
        if not w or not r:
            continue
        # Clean legacy annotated lines like "㞘(duk,坨)"
        m = re.match(r"^([^\x00-\x7f])\([^)]*\)$", w)
        if m:
            w = m.group(1)
        syls = r.split()
        if not all(s in std_sylls for s in syls):
            continue
        if len(w) == 1 and len(syls) == 1:
            # Drop single-punctuation noise like '+' / '-'
            if w in {"+", "-"}:
                continue
            sy = syls[0]
            raw_hk_chars[w][sy] = max(raw_hk_chars[w].get(sy, 0.0), c)
        else:
            raw_hk_phrases.append((w, " ".join(syls), max(c, 1000.0)))

    # Add zon explicit single chars if not in hakka.tsv (e.g. dialect-only forms)
    for w, r, c in zon_raw_explicit:
        syls = r.split()
        if len(w) == 1 and len(syls) == 1 and is_cjk(w):
            raw_hk_chars[w][syls[0]] = max(raw_hk_chars[w].get(syls[0], 0.0), c * 0.2)

    # Calibrate hakka_chars.tsv weights:
    # - Combine spoken word-marginal character frequency (base_char_marginal, 65%) +
    #   Hakka-specific empirical count (raw count damped for 8105 interjections, 35%) +
    #   dialect morpheme evidence boost.
    # - For polyphones, use actual Hakka count + dialect compound evidence P(r | ch).
    # - For equal-copied polyphones like 你 (ni 1422192 vs nzi 1422192), favor ni strongly
    #   for second-person colloquial default while keeping nzi reachable (e.g. 88% / 12%).
    # - Keep all derived rare readings (count <= 100) cleanly below common characters.
    cn_single_max = {ch: max(c for _, c in items) for ch, items in chars_8105.items()}
    hk_char_entries: list[tuple[str, str, float]] = []
    # Also compute per-char spoken marginal floor
    for ch, syl_map in raw_hk_chars.items():
        if not is_cjk(ch):
            # Keep ASCII letters (a-z, A-Z) as low-prior helpers if present
            for sy, c in syl_map.items():
                hk_char_entries.append((ch, sy, 200.0))
            continue

        raw_max = max(syl_map.values())
        if ch in INTERJECTIONS:
            # Cap interjection prior so '嗯 (nh)' never eclipses core pronoun '你 (ni)'
            raw_max = min(raw_max, 250_000.0)
        marg = base_char_marginal.get(ch, 0.0)
        cn_ref = min(cn_single_max.get(ch, 0.0), 300_000.0 if ch in INTERJECTIONS else 1e9)

        # Preserve explicit Hakka dialect elevation for core dialect characters (e.g. 我/係/个/无/毋/唔/人/食/渠)
        dialect_hits = sum(hk_word_pron_evidence.get(ch, {}).values())
        dialect_prior = dialect_hits * 250_000.0
        if raw_max <= 100.0 and marg == 0.0 and cn_ref == 0.0:
            # Strictly thesis/derived rare character reading -> low floor weight
            char_prior = max(10.0, raw_max * 2.0 + dialect_prior * 0.05)
        else:
            emp_mix = 0.65 * marg + 0.35 * max(raw_max, cn_ref)
            char_prior = max(raw_max, emp_mix) + dialect_prior

        # Decompose P(r | ch) across valid Hakka syllables of `ch`
        evi = hk_word_pron_evidence.get(ch, {})
        items = list(syl_map.items())
        # Check if multiple readings share identical legacy count (e.g. 你 ni/nzi = 1422192)
        if len(items) == 2 and abs(items[0][1] - items[1][1]) < 1.0 and ch == "你":
            syl_map["ni"] = syl_map["ni"] * 1.0
            syl_map["nzi"] = syl_map["nzi"] * 0.12

        sub_weights: list[tuple[str, float]] = []
        for sy, raw_c in syl_map.items():
            ev_bonus = float(evi.get(sy, 0.0)) * 500_000.0
            # Separate real attested frequency from derived low-weight readings (<= 100)
            if raw_c <= 100.0 and ev_bonus == 0.0 and raw_max >= 10_000.0:
                w_sy = max(1.0, raw_c)
            else:
                w_sy = max(1.0, raw_c) + ev_bonus
            sub_weights.append((sy, w_sy))
        tot_sy = sum(w for _, w in sub_weights) or 1.0
        for sy, w_sy in sub_weights:
            # Scale rare derived pronunciation proportionally down so it never outranks real chars
            eff_w = char_prior * (w_sy / tot_sy)
            if raw_c := syl_map[sy]:
                if raw_c <= 100.0 and evi.get(sy, 0.0) == 0.0 and raw_max >= 10_000.0:
                    eff_w = min(eff_w, 800.0)
            hk_char_entries.append((ch, sy, eff_w))

    # Build character -> top Hakka readings lookup (both colloquial primary & literary/compound)
    hk_char_best: dict[str, list[tuple[str, float]]] = collections.defaultdict(list)
    for w, sy, score in hk_char_entries:
        if len(w) == 1 and is_cjk(w):
            hk_char_best[w].append((sy, score))
    for ch in hk_char_best:
        hk_char_best[ch].sort(key=lambda x: -x[1])

    # Literary-preferring mapping for shared Mandarin compounds when character has
    # colloquial vs literary split (only applied in hakka_general.tsv)
    # Build from actual hakka_chars readings preferring Mandarin-aligned / compound forms
    def best_colloquial_sylls(ch: str) -> str | None:
        opts = hk_char_best.get(ch)
        return opts[0][0] if opts else None

    # Resolve remaining empty-reading Hakka dialect words offline
    hk_word_entries: list[tuple[str, str, float]] = []
    seen_dialect_pairs: set[tuple[str, str]] = set()
    for w, r, c in zon_raw_explicit + thesis_words + ext_explicit + raw_hk_phrases:
        if len(w) < 2:
            continue
        hk_word_entries.append((w, r, c))
        seen_dialect_pairs.add((w, r))

    resolved_zon_empty = 0
    for w, c in zon_raw_empty + ext_empty:
        if len(w) < 2:
            continue
        # Only skip if no ASCII word mapping or character missing
        if all(ch in hk_char_best for ch in w):
            # Take top 1 deterministic reading (or top 2 for strong polyphones like 生/系/无)
            per_ch = []
            for ch in w:
                opts = hk_char_best[ch]
                top_s = opts[0][1]
                chosen = [sy for sy, sc in opts[:2] if sc >= 0.35 * top_s]
                per_ch.append(chosen or [opts[0][0]])
            # Cap branching to 2 variants total
            combos = [[]]
            for ch_opts in per_ch:
                next_c = []
                for prefix in combos:
                    for sy in ch_opts:
                        next_c.append(prefix + [sy])
                combos = next_c[:2]
            for idx, comb in enumerate(combos):
                r = " ".join(comb)
                if (w, r) not in seen_dialect_pairs and all(s in std_sylls for s in comb):
                    hk_word_entries.append((w, r, c * (0.7 ** idx)))
                    seen_dialect_pairs.add((w, r))
                    resolved_zon_empty += 1

    # Also build hakka_chars.tsv final PPM
    hk_chars_ppm = normalize_to_ppm(hk_char_entries)
    write_tsv(DICTS / "hakka_chars.tsv",
              "Hakka calibrated character lexicon (char<TAB>syllable<TAB>ppm, sum~=1e6)",
              hk_chars_ppm)

    hk_words_ppm = normalize_to_ppm(hk_word_entries)
    write_tsv(DICTS / "hakka_words.tsv",
              "Hakka dialect vocabulary lexicon (word<TAB>reading<TAB>ppm, sum~=1e6)",
              hk_words_ppm)

    # ------------------------------------------------------------------
    # 3. Compact Pre-Annotated Shared Modern Vocabulary for Hakka
    # ------------------------------------------------------------------
    # Use the same length-stratified thresholds (2-char >= 1000, 3-4 >= 5000, 5 >= 8000),
    # exclude words already covered in `hakka_words`, and deterministically annotate
    # their Hakka reading offline so HkDictBuilder NEVER guesses empty readings at runtime!
    dialect_words_set = {w for w, _, _ in hk_words_ppm}
    # For shared modern compounds, track whether Mandarin has initial hint to pick closer Hakka variant
    hk_general_entries: list[tuple[str, str, float]] = []
    # Deduplicate same CJK word in base_words (accumulate max count per text)
    base_word_best: dict[str, list[tuple[str, float]]] = collections.defaultdict(list)
    for w, r, c in base_words:
        if keep_base_word(w, c, max_len=5):
            base_word_best[w].append((r, c))

    # Build quick lookup from (char, mandarin_initial_hint) using Hakka single char readings
    # Prefer top-1 Hakka reading, or top-2 when genuinely tied (>= 35% of top weight)
    for w, mand_list in sorted(base_word_best.items(), key=lambda kv: -max(c for _, c in kv[1])):
        if w in dialect_words_set:
            continue
        if not all(ch in hk_char_best for ch in w):
            continue
        c_max = max(c for _, c in mand_list)
        # Emit primary reading (and at most 1 secondary reading if any constituent char is a near-tie polyphone)
        primary_syls: list[str] = []
        alt_idx = -1
        alt_syll = ""
        best_ratio = 0.0
        for idx, ch in enumerate(w):
            opts = hk_char_best[ch]
            primary_syls.append(opts[0][0])
            if len(opts) >= 2:
                ratio = opts[1][1] / max(opts[0][1], 1.0)
                if ratio >= 0.35 and ratio > best_ratio:
                    best_ratio = ratio
                    alt_idx = idx
                    alt_syll = opts[1][0]
        if not all(s in std_sylls for s in primary_syls):
            continue
        hk_general_entries.append((w, " ".join(primary_syls), c_max))
        if alt_idx >= 0 and alt_syll in std_sylls:
            sec = list(primary_syls)
            sec[alt_idx] = alt_syll
            hk_general_entries.append((w, " ".join(sec), c_max * best_ratio))

    hk_general_ppm = normalize_to_ppm(hk_general_entries, target_ppm=10_000_000)
    write_tsv(DICTS / "hakka_general.tsv",
              "Hakka compact pre-annotated general modern vocabulary (word<TAB>reading<TAB>weight, sum~=1e7)",
              hk_general_ppm)

    # Ensure every one of the 838 standard syllables has at least one entry in hakka_chars
    covered_syls = {r for _, r, _ in hk_chars_ppm}
    missing_syls = std_sylls - covered_syls
    print(f"[hakka] chars={len(hk_chars_ppm)} (syl_cov={len(covered_syls & std_sylls)}/{len(std_sylls)}, missing_chars_only={len(missing_syls)})")
    print(f"[hakka] words={len(hk_words_ppm)} (resolved_empty={resolved_zon_empty}) general={len(hk_general_ppm)}")

    # Print key sanity rankings
    by_ch_hakka = {f"{w}({r})": ppm for w, r, ppm in hk_chars_ppm if w in {"你", "嗯", "我", "毋", "米", "渠", "係", "系"}}
    print("[check hakka key chars]", sorted(by_ch_hakka.items(), key=lambda x: -x[1]))
    by_ch_cn = {f"{w}({r})": ppm for w, r, ppm in cn_chars_ppm if w in {"的", "我", "你", "这", "地", "得", "嗯", "行"}}
    print("[check cn key chars]", sorted(by_ch_cn.items(), key=lambda x: -x[1]))


if __name__ == "__main__":
    main()
