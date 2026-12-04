#!/usr/bin/env python3
"""
基于 Qwen2.5-3B Hakka QLoRA v2 的条件转移概率（Conditional Transition Log-Prob）
Neural-to-Ngram 权重重塑构建器。

设计原则（吸取前轮对照实验教训）：
1. 完整保留 50/50 公开主语料（LCCC + Wiki，power-0.85 压缩至 [2..12000]）与全量 18 万条
   客语投影底座，绝不因截断导致覆盖率流失。
2. 彻底移除机械拍脑袋的 Slot 1~7 固定死权重，改由 Qwen2.5-3B QLoRA v2 对 35,000 条高价值
   客语候选搭配计算真实条件转移概率 log P(tail | head)（而非易偏置叠词的整串 mean_logP），
   并过滤无意义同字重复（如 冇冇冇）。
3. 神经流畅度分数 u ∈ [0, 1] 连续门控每条客语搭配的最终伪频次（平滑落在自然 octagram 尺度，
   绝不顶穿主语料 12000 天花板）。
"""
from __future__ import annotations

import argparse
import json
import math
import re
import subprocess
import sys
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path

import torch
import torch.nn.functional as F

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_hakka_gram import (
    is_pure_cjk,
    load_jieba_with_hakka_vocab,
    process_lccc_gz,
    process_wiki_json,
    load_rime_dict,
    emit_sentence_tokens,
)


def is_degenerate_repeat(gram: str) -> bool:
    body = gram[:-1] if gram.endswith("$") else gram
    if len(body) >= 2 and len(set(body)) == 1:
        return True  # e.g. 冇冇, 冇冇冇, 个个
    if len(body) == 4 and body[:2] == body[2:]:
        return True  # e.g. 冇係冇係, 冇有冇有
    return False


def score_conditional_v2(
    candidates: list[str],
    model_id: str,
    adapter_dir: Path,
    batch_size: int = 128,
) -> dict[str, float]:
    """
    计算每个候选客语 n-gram 的条件流畅度综合分：
      score(g) = 0.65 * log P(tail_tokens | prefix + head_tokens) + 0.35 * mean_logP(g | prefix)
    兼顾“给定前文后半段是否自然（防止叠词偏置）”与“整段短语在客语中的先验合理性”。
    """
    from transformers import AutoTokenizer, AutoModelForCausalLM, BitsAndBytesConfig
    from peft import PeftModel

    tokenizer = AutoTokenizer.from_pretrained(model_id, trust_remote_code=True, padding_side="right")
    if tokenizer.pad_token_id is None:
        tokenizer.pad_token = tokenizer.eos_token

    bnb_cfg = BitsAndBytesConfig(
        load_in_4bit=True,
        bnb_4bit_quant_type="nf4",
        bnb_4bit_use_double_quant=True,
        bnb_4bit_compute_dtype=torch.bfloat16,
    )
    base = AutoModelForCausalLM.from_pretrained(
        model_id, quantization_config=bnb_cfg, device_map="auto", trust_remote_code=True, use_kernels=False
    )
    model = PeftModel.from_pretrained(base, str(adapter_dir))
    model.eval()

    prefix = "高峰客家话例句："
    prefix_ids = tokenizer.encode(prefix, add_special_tokens=False)
    plen = len(prefix_ids)

    scores: dict[str, float] = {}
    ordered = sorted(candidates, key=lambda s: len(s))
    t0 = time.time()
    for start in range(0, len(ordered), batch_size):
        batch = ordered[start:start + batch_size]
        texts = [prefix + (g[:-1] + "。" if g.endswith("$") else g) for g in batch]
        enc = tokenizer(texts, return_tensors="pt", padding=True, add_special_tokens=False).to("cuda")
        input_ids = enc["input_ids"]
        attn_mask = enc["attention_mask"]
        with torch.no_grad(), torch.amp.autocast("cuda", dtype=torch.bfloat16):
            logits = model(input_ids=input_ids, attention_mask=attn_mask).logits
        shift_logits = logits[:, plen - 1:-1, :].float()
        shift_labels = input_ids[:, plen:]
        shift_mask = attn_mask[:, plen:].float()
        log_probs = F.log_softmax(shift_logits, dim=-1)
        tok_lp = log_probs.gather(-1, shift_labels.unsqueeze(-1)).squeeze(-1) * shift_mask

        tok_lp_cpu = tok_lp.cpu()
        mask_cpu = shift_mask.cpu()
        for bi, g in enumerate(batch):
            valid_len = int(mask_cpu[bi].sum().item())
            if valid_len <= 0:
                scores[g] = -20.0
                continue
            vals = tok_lp_cpu[bi, :valid_len]
            mean_all = float(vals.mean().item())
            # 后半段条件转移概率（至少取最后 1 个 token，排除第一个字的无条件先验主导）
            split_idx = max(1, valid_len // 2) if valid_len >= 2 else 0
            cond_tail = float(vals[split_idx:].mean().item())
            scores[g] = 0.65 * cond_tail + 0.35 * mean_all

        done = min(start + batch_size, len(ordered))
        if done % 6400 == 0 or done == len(ordered):
            dt = time.time() - t0
            print(f"[v2-score] {done:5d}/{len(ordered)} ({dt:5.1f}s, {done/dt:.0f} gram/s)", flush=True)
    return scores


def main() -> int:
    parser = argparse.ArgumentParser(description="使用 Qwen2.5-3B QLoRA v2 重塑 hakka-zh-hans.gram 权重")
    parser.add_argument("--build-grammar", type=Path, required=True)
    parser.add_argument("--assets-dir", type=Path, required=True)
    parser.add_argument("--lccc-gz", type=Path, required=True)
    parser.add_argument("--wiki-json", type=Path, required=True)
    parser.add_argument("--grammar-md", type=Path, default=Path("/home/hazukie/Documents/texs/高峰客家话研究论文/高峰镇客家方言语法例句_系统用字.md"))
    parser.add_argument("--adapter-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm/qlora/qwen25_3b_hakka_v3_lora")
    parser.add_argument("--exclude-tsv", type=Path, action="append", default=[])
    parser.add_argument("--lang", default="hakka-zh-hans")
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument("--max-grams", type=int, default=2000000)
    args = parser.parse_args()

    exclude_texts: set[str] = set()
    for ep in args.exclude_tsv:
        if ep.exists():
            for line in ep.read_text(encoding="utf-8").splitlines():
                parts = line.split("\t")
                if len(parts) >= 2:
                    exclude_texts.add(parts[1].strip())
                elif parts:
                    exclude_texts.add(parts[0].strip())

    # 1. 公开主语料（LCCC + Wiki 50/50 融合 + [2..12000] power-0.85 压缩，完整保留）
    spoken_counts: Counter[str] = Counter()
    written_counts: Counter[str] = Counter()
    process_lccc_gz(args.lccc_gz, spoken_counts, 7_000_000)
    jieba = load_jieba_with_hakka_vocab(args.assets_dir)
    process_wiki_json(args.wiki_json, jieba, written_counts, 5_000_000)

    def keep_collocation(k: str, v: float) -> bool:
        return v >= 2.0 or (not k.endswith("$") and len(k) >= 3 and v >= 1.0)

    spoken_pruned = {k: v for k, v in spoken_counts.items() if keep_collocation(k, v)}
    written_pruned = {k: v for k, v in written_counts.items() if keep_collocation(k, v)}
    corpus_scores: dict[str, float] = defaultdict(float)
    s_tot = sum(spoken_pruned.values()) or 1.0
    w_tot = sum(written_pruned.values()) or 1.0
    for g, c in spoken_pruned.items():
        corpus_scores[g] += c * (50_000_000.0 / s_tot)
    for g, c in written_pruned.items():
        corpus_scores[g] += c * (50_000_000.0 / w_tot)

    corpus_cap = 12000.0
    max_raw = max(corpus_scores.values())
    for k in list(corpus_scores.keys()):
        corpus_scores[k] = 2.0 + (corpus_cap - 2.0) * ((corpus_scores[k] / max_raw) ** 0.85)
    print(f"[corpus] {len(corpus_scores):,} base grams (scale [2..{corpus_cap:.0f}])", flush=True)

    # 2. 全量客语基础投影底座（完整保留 18 万条覆盖，绝不丢覆盖！）
    hakka_base: dict[str, float] = defaultdict(float)
    load_rime_dict(args.assets_dir / "hakka_zon.dict.yaml", hakka_base, min_freq=1, base_scale=12.0)

    SINGLE_SUBS = [
        ("的", "个", 0.88), ("是", "係", 0.85), ("是", "系", 0.85),
        ("了", "矣", 0.65), ("了", "开", 0.55), ("到", "倒", 0.72),
        ("着", "紧", 0.68), ("没", "冇", 0.75), ("没", "无", 0.75),
        ("没", "吂", 0.65), ("不", "无", 0.60), ("不", "冇", 0.60),
        ("我", "吾", 0.72), ("你", "尔", 0.72), ("你", "汝", 0.65),
        ("他", "其", 0.72), ("他", "渠", 0.70), ("说", "讲", 0.85),
        ("吃", "食", 0.85), ("想", "惗", 0.55), ("要", "爱", 0.72),
        ("怕", "孬", 0.75), ("玩", "嫽", 0.75), ("给", "分", 0.70),
        ("叫", "喊", 0.68), ("就", "著", 0.70), ("才", "正", 0.65),
        ("很", "蛮", 0.65), ("回", "转", 0.68), ("吗", "冇", 0.60),
        ("呢", "才", 0.55), ("啊", "哇", 0.65), ("啦", "噜", 0.50),
    ]
    MULTI_SUBS = [
        ("就是", "著係", 0.92), ("就是", "著系", 0.88), ("不是", "无係", 0.88),
        ("不是", "冇係", 0.85), ("不是", "无系", 0.85), ("都是", "佟係", 0.80),
        ("不用", "无使", 0.85), ("所以", "故所", 0.78), ("没有", "冇有", 0.88),
        ("没有", "无有", 0.88), ("还没", "吂", 0.85), ("还没", "吂曾", 0.88),
        ("一个", "一只", 0.92), ("这个", "亟只", 0.92), ("那个", "介只", 0.88),
        ("这些", "亟啲", 0.88), ("那些", "亚啲", 0.88), ("这里", "亟埕", 0.88),
        ("那里", "介埕", 0.88), ("哪里", "哪埕", 0.88), ("刚开始", "啱开始", 0.88),
        ("越来越", "紧得紧", 0.88), ("不得不", "冇得冇", 0.88), ("不然的话", "无个话", 0.88),
        ("否则", "无个话", 0.85), ("起来", "䟘身来", 0.82), ("才行", "正得", 0.85),
        ("几个", "几只", 0.88), ("自己", "自家", 0.92), ("家里", "屋家", 0.92),
        ("这样", "咁样", 0.92), ("怎么", "哪样", 0.88), ("什么", "木该", 0.85),
        ("什么", "儿该", 0.82), ("知道", "知得", 0.88), ("吃饭", "食饭", 0.92),
        ("说话", "讲话", 0.92), ("一些", "一啲", 0.88), ("上面", "上高", 0.85),
        ("下面", "下背", 0.85), ("后面", "背尾", 0.85), ("旁边", "唇边", 0.85),
        ("里面", "知背", 0.85), ("外面", "落背", 0.85), ("屋里", "屋肚", 0.85),
        ("这次", "今摆", 0.85), ("回来", "转来", 0.88), ("回去", "转去", 0.88),
        ("今天", "今日", 0.88), ("明天", "晨朝日", 0.88), ("昨天", "参日", 0.85),
        ("现在", "今那", 0.88), ("我们", "吾人", 0.90), ("你们", "汝人", 0.88),
        ("他们", "渠人", 0.88), ("孩子", "阿僬儿", 0.88), ("罢了", "罢矣", 0.88),
        ("刚好", "敢啱", 0.85), ("到处", "哪埕", 0.82), ("平时", "平常时", 0.85),
    ]
    top_corpus = sorted(corpus_scores.items(), key=lambda kv: -kv[1])[:500000]
    for gram, score in top_corpus:
        is_rear = gram.endswith("$")
        body = gram[:-1] if is_rear else gram
        for src_s, dst_s, factor in MULTI_SUBS:
            if src_s in body:
                cand = body.replace(src_s, dst_s, 1)
                if 2 <= len(cand) <= 5 and not is_degenerate_repeat(cand):
                    key = cand + "$" if is_rear else cand
                    hakka_base[key] = max(hakka_base[key], score * factor)
        if score >= 10.0:
            for src_c, dst_c, factor in SINGLE_SUBS:
                if src_c in body:
                    cand = body.replace(src_c, dst_c, 1)
                    if 2 <= len(cand) <= 5 and not is_degenerate_repeat(cand):
                        key = cand + "$" if is_rear else cand
                        hakka_base[key] = max(hakka_base[key], score * factor)

    # 3. 收集 35,000 条高价值客语搭配交给 Qwen2.5-3B QLoRA v2 做条件转移概率重打分
    # 包含：论文 405 条公开语法例句共现（排除盲测）+ hakka_base 排名前 30,000 的非纯普通话客语搭配
    grammar_support: Counter[str] = Counter()
    if args.grammar_md and args.grammar_md.exists():
        md = args.grammar_md.read_text(encoding="utf-8")
        for m in re.finditer(r"^- \*\*注字\*\*：(.+)$", md, re.M):
            raw = re.sub(r"[（(][^）)]{1,30}[）)]", "", m.group(1)).strip()
            for part in raw.split("/"):
                s = part.strip()
                cjk = "".join(re.findall(r"[\u4e00-\u9fff\u3400-\u4dbf]", s))
                if len(cjk) < 3 or "□" in s or cjk in exclude_texts:
                    continue
                for clause in re.split(r"[，,。！？!?；;、\s]+", s):
                    clause = clause.strip()
                    if len(clause) < 2 or not is_pure_cjk(clause):
                        continue
                    toks = [t for t in jieba.cut(clause) if is_pure_cjk(t)]
                    if len(toks) >= 2:
                        c_loc: Counter[str] = Counter()
                        emit_sentence_tokens(toks, c_loc, max_len=4)
                        for g, cnt in c_loc.items():
                            if not is_degenerate_repeat(g):
                                grammar_support[g] += cnt

    # 选出待神经重打分的高价值候选集（<= 35,000 条）
    score_targets: list[str] = []
    seen_t: set[str] = set()
    for g, _ in grammar_support.most_common():
        if g not in seen_t:
            seen_t.add(g)
            score_targets.append(g)
    for g, _ in sorted(hakka_base.items(), key=lambda kv: -kv[1]):
        if len(score_targets) >= 35000:
            break
        if g not in seen_t and not is_degenerate_repeat(g):
            seen_t.add(g)
            score_targets.append(g)

    print(f"[candidates] hakka_base={len(hakka_base):,}, grammar_grams={len(grammar_support):,}, to_score_v2={len(score_targets):,}", flush=True)

    # 4. 使用当前指定的 Qwen QLoRA 计算条件转移对数概率（按 adapter 名称独立缓存）
    cache_path = args.adapter_dir.parent / f"neural_{args.adapter_dir.name}_cond_scores.json"
    v2_scores: dict[str, float] = {}
    if cache_path.exists():
        v2_scores = json.loads(cache_path.read_text(encoding="utf-8"))
    missing = [g for g in score_targets if g not in v2_scores]
    if missing:
        new_sc = score_conditional_v2(missing, "Qwen/Qwen2.5-3B-Instruct", args.adapter_dir, batch_size=128)
        v2_scores.update(new_sc)
        cache_path.write_text(json.dumps(v2_scores, ensure_ascii=False), encoding="utf-8")

    scored_items = [(g, v2_scores[g]) for g in score_targets if g in v2_scores]
    scored_items.sort(key=lambda x: -x[1])
    print("[v2-cond] Top 15:", [(g, round(s, 2)) for g, s in scored_items[:15]], flush=True)
    print("[v2-cond] Bottom 10:", [(g, round(s, 2)) for g, s in scored_items[-10:]], flush=True)

    # 5. 神经条件概率平滑重塑权重（无拍脑袋死权重、保留底座全覆盖）
    # 用分位排名 r ∈ [0, 1]（1 = 最地道流畅，0 = 最生硬）来连续调节客语搭配权重：
    # - 流畅度排名前 50%：自然提升，最高落在 ~6800（绝不超主语料 12000，无特权溢出）
    # - 流畅度排名后 30%：显著衰减（0.15x ~ 0.45x），自动压掉生硬投影噪声！
    n_sc = len(scored_items)
    cap_hakka = corpus_cap * 0.65  # 7800 max
    for rank_idx, (g, lp) in enumerate(scored_items):
        # u in [0, 1]: 1.0 = best, 0.0 = worst
        u = 1.0 - (rank_idx / max(1, n_sc - 1))
        base_w = hakka_base.get(g, 0.0)
        g_cnt = grammar_support.get(g, 0)
        # 神经条件流畅度门控系数：底部压到 0.20x，顶部放大到 2.4x
        gate = 0.20 + 2.20 * (u ** 1.8)
        # 神经自身先验伪频次（针对在公开语法例句中真实出现但主语料里缺失的纯客语搭配）
        neural_floor = 0.0
        if g_cnt > 0:
            neural_floor = (400.0 + 3800.0 * (u ** 1.6)) * (1.0 + 0.35 * math.log1p(g_cnt))
        elif u >= 0.70:
            neural_floor = 120.0 + 1800.0 * (((u - 0.70) / 0.30) ** 2.0)

        new_w = max(base_w * gate, neural_floor)
        hakka_base[g] = min(cap_hakka, new_w)

    # 6. 合并主语料与神经重塑后的全量客语层，保护高置信度客语搭配不被 200 万截断挤出
    merged: dict[str, float] = dict(corpus_scores)
    for g, w in hakka_base.items():
        if w > merged.get(g, 0.0):
            merged[g] = w

    hakka_keep = {k for k, hv in hakka_base.items() if hv >= 12.0}
    all_items = [(k, v) for k, v in merged.items() if v >= 2.0]
    if len(all_items) > args.max_grams:
        must_keep = sorted([(k, v) for k, v in all_items if k in hakka_keep], key=lambda kv: (-kv[1], kv[0]))[: args.max_grams // 4]
        must_keys = {k for k, _ in must_keep}
        rest = sorted([(k, v) for k, v in all_items if k not in must_keys], key=lambda kv: (-kv[1], kv[0]))
        final_items = must_keep + rest[: args.max_grams - len(must_keep)]
    else:
        final_items = all_items
    final_items.sort(key=lambda kv: (-kv[1], kv[0]))
    print(f"[final] {len(final_items):,} collocations (hakka_protected={len(hakka_keep):,}, top 15): {[(k, round(v, 1)) for k, v in final_items[:15]]}", flush=True)

    args.out_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", suffix=".txt", delete=False) as tf:
        for k, v in final_items:
            tf.write(f"{k}\t{max(1, int(round(v)))}\n")
        tmp_txt = Path(tf.name)

    try:
        with tmp_txt.open("rb") as fin:
            subprocess.run(
                [str(args.build_grammar.resolve()), args.lang],
                stdin=fin,
                cwd=str(args.out_dir.resolve()),
                check=True,
            )
    finally:
        tmp_txt.unlink(missing_ok=True)

    out_gram = args.out_dir / f"{args.lang}.gram"
    print(f"[done] built {out_gram} ({out_gram.stat().st_size / 1024 / 1024:.2f} MB)", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
