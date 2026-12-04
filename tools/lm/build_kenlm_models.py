#!/usr/bin/env python3
"""
Build the Gaofeng Hakka domain 4-gram Modified Kneser-Ney KenLM (`hakka.klm`)
from public linguistic sources + grammar-linted Hakka structural projections
over modern Chinese dialogue/web text (zero personal data, blind-50 excluded).
"""
from __future__ import annotations

import argparse
import re
import subprocess
import tempfile
from pathlib import Path

CJK_RE = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
BAD_GRAMMAR_RE = re.compile(r"(这只|刚开始|把.{1,6}[拿放给弄搞做吃看]|冇冇|无无|係係)")

# Principled Gaofeng Hakka structural correspondences (from docs/20-gaofeng-hakka-grammar-system.md)
MULTI_SUBS = [
    ("就是", "著係"), ("不是", "无係"), ("都是", "佟係"), ("不用", "无使"),
    ("没有", "冇有"), ("还没", "吂曾"), ("一个", "一只"), ("这个", "亟只"),
    ("那个", "介只"), ("这些", "亟啲"), ("那些", "亚啲"), ("这里", "亟埕"),
    ("那里", "介埕"), ("哪里", "哪埕"), ("刚开始", "啱开始"), ("越来越", "紧得紧"),
    ("不得不", "冇得冇"), ("不然的话", "无个话"), ("否则", "无个话"), ("才行", "正得"),
    ("几个", "几只"), ("自己", "自家"), ("家里", "屋家"), ("这样", "咁样"),
    ("怎么", "哪样"), ("什么", "木该"), ("知道", "知得"), ("吃饭", "食饭"),
    ("说话", "讲话"), ("一些", "一啲"), ("上面", "上高"), ("下面", "下背"),
    ("后面", "背尾"), ("旁边", "唇边"), ("回来", "转来"), ("回去", "转去"),
    ("今天", "今日"), ("明天", "晨朝日"), ("昨天", "参日"), ("现在", "今那"),
    ("我们", "吾人"), ("你们", "汝人"), ("他们", "渠人"), ("罢了", "罢矣"),
    ("刚好", "敢啱"), ("平时", "平常时"), ("所以", "故所"), ("如果", "假使"),
    ("不过", "毋过"), ("不管", "毋管"), ("一样", "共样"), ("为什么", "做物介"),
    ("可以吗", "可无可以"), ("吃了吗", "食饭吂"), ("吃饭了吗", "食饭吂"),
    ("听到", "听倒"), ("收到", "收倒"), ("看到", "看倒"), ("遇到", "遇倒"),
    ("找到", "寻倒"), ("查到", "查倒"), ("叫作", "喊做"), ("叫做", "喊做"),
    ("不会", "无晓"), ("不懂", "无识"), ("不知道", "无知得"), ("试试", "试下子"),
    ("回家", "回屋家"), ("在家", "在屋家"), ("出去", "出落背"),
]
SINGLE_SUBS = [
    ("的", "个"), ("是", "係"), ("了", "矣"), ("到", "倒"), ("着", "紧"),
    ("没", "冇"), ("说", "讲"), ("吃", "食"), ("要", "爱"), ("怕", "孬"),
    ("玩", "嫽"), ("给", "分"), ("叫", "喊"), ("就", "著"), ("很", "蛮"),
    ("啊", "哇"),
]


def project_hakka_sentence(s: str) -> str | None:
    if "把" in s:
        return None  # Hakka has no Mandarin 把 disposal construction
    out = s
    changed = 0
    for src, dst in MULTI_SUBS:
        if src in out:
            out = out.replace(src, dst)
            changed += 1
    if changed == 0:
        # Apply at most 2 high-confidence single functional substitutions
        for src, dst in SINGLE_SUBS:
            if src in out:
                out = out.replace(src, dst, 1)
                changed += 1
                if changed >= 2:
                    break
    if changed == 0 or out == s:
        return None
    if BAD_GRAMMAR_RE.search(out):
        return None
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--kenlm-bin", type=Path, default=Path.home() / ".local/share/hkrime-lm/tools/kenlm/build/bin")
    ap.add_argument("--modern-txt", type=Path, default=Path.home() / ".local/share/hkrime-lm/massive/modern_corpus.txt")
    ap.add_argument("--assets-dir", type=Path, default=Path("/home/hazukie/projects/common/trime-workspace/hkrime/app/src/main/assets/rime"))
    ap.add_argument("--clean-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean")
    ap.add_argument("--qwen-tsv", type=Path, default=Path.home() / ".local/share/hkrime-lm/clean/qwen_v3_hakka_1m.tsv")
    ap.add_argument("--out-klm", type=Path, default=Path.home() / ".local/share/hkrime-lm/kenlm/hakka.klm")
    ap.add_argument("--max-proj-lines", type=int, default=0)
    args = ap.parse_args()

    blind: set[str] = set()
    bp = args.clean_dir / "hakka_pure_50.tsv"
    if bp.exists():
        for line in bp.read_text(encoding="utf-8").splitlines():
            ps = line.split("\t")
            if len(ps) >= 2:
                blind.add(ps[1].strip())

    args.out_klm.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as td:
        txt_path = Path(td) / "hakka_corpus.txt"
        arpa_path = Path(td) / "hakka.arpa"
        n_thesis = n_zon = n_qlora = n_proj = 0

        with txt_path.open("w", encoding="utf-8") as fout:
            # 1) Authentic thesis 459 grammar sentences (excluding blind 50), 25x weight
            tp = args.clean_dir / "thesis_grammar_459.tsv"
            if tp.exists():
                for line in tp.read_text(encoding="utf-8").splitlines():
                    ps = line.split("\t")
                    if len(ps) >= 4:
                        s = "".join(CJK_RE.findall(ps[3]))
                        if len(s) >= 2 and s not in blind:
                            spaced = " ".join(s) + "\n"
                            for _ in range(25):
                                fout.write(spaced)
                            n_thesis += 1

            # 2) hakka_zon.dict.yaml (5,705 dialect entries), 12x weight
            zp = args.assets_dir / "hakka_zon.dict.yaml"
            if zp.exists():
                in_body = False
                for line in zp.read_text(encoding="utf-8").splitlines():
                    if not in_body:
                        if line.strip() == "...":
                            in_body = True
                        continue
                    if not line or line.startswith("#"):
                        continue
                    w = "".join(CJK_RE.findall(line.split("\t")[0]))
                    if len(w) >= 2:
                        spaced = " ".join(w) + "\n"
                        for _ in range(12):
                            fout.write(spaced)
                        n_zon += 1

            # 3) Qwen v3 (HakBLiMP 90.0%) authentic distilled Hakka corpus (excluding blind 50)
            qp = args.qwen_tsv
            if qp and qp.exists():
                for line in qp.read_text(encoding="utf-8").splitlines():
                    ps = line.split("\t")
                    if len(ps) >= 4:
                        s = "".join(CJK_RE.findall(ps[3]))
                        if len(s) >= 3 and s not in blind:
                            fout.write(" ".join(s) + "\n")
                            n_qlora += 1

            # 4) Optional rule-based projection (disabled by default when max_proj_lines == 0)
            if args.max_proj_lines > 0 and args.modern_txt.exists():
                with args.modern_txt.open("r", encoding="utf-8") as fin:
                    for line in fin:
                        if n_proj >= args.max_proj_lines:
                            break
                        s = "".join(CJK_RE.findall(line))
                        if len(s) < 4 or len(s) > 48:
                            continue
                        proj = project_hakka_sentence(s)
                        if proj and proj not in blind:
                            fout.write(" ".join(proj) + "\n")
                            n_proj += 1

        print(f"[hakka.klm] thesis={n_thesis}, zon={n_zon}, qlora={n_qlora}, proj={n_proj:,}", flush=True)
        with txt_path.open("rb") as fin, arpa_path.open("wb") as farpa:
            subprocess.run(
                [str(args.kenlm_bin / "lmplz"), "-o", "4", "-S", "4G", "--prune", "0", "2", "4", "8", "--discount_fallback"],
                stdin=fin,
                stdout=farpa,
                check=True,
            )
        subprocess.run(
            [str(args.kenlm_bin / "build_binary"), "-a", "22", "-q", "8", "-b", "8", "trie", str(arpa_path), str(args.out_klm)],
            check=True,
        )
        print(f"[done] {args.out_klm} ({args.out_klm.stat().st_size / 1024 / 1024:.2f} MB)")


if __name__ == "__main__":
    main()
