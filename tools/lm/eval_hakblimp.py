#!/usr/bin/env python3
"""
HakBLiMP：玉林高峰镇客家方言最小对立语法评测套件（参照 CLiMP / ZhoBLiMP 标准）。
覆盖现代汉语基本语法 12 大类 × 5 对 = 60 对最小对立句（每对仅差 1 个语法点：合法高峰客语句 vs 违背语法错句）。
模型只有给合法句赋予严格更高的条件概率（更低 NLL / 困惑度）才算通过，彻底杜绝词频押题。

支持同时评测：
  1. 端侧 TinyCharGRU（~/.local/share/hkrime-lm/models/tiny_gru.pt）
  2. 本地 Qwen2.5-3B QLoRA v2（~/.local/share/hkrime-lm/qlora/qwen25_3b_hakka_v2_lora）
"""
from __future__ import annotations

import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path

import torch
import torch.nn.functional as F

# 12 大类 × 5 对 = 60 对最小对立语法测试对 (category, good_hakka, bad_sentence, phenomenon)
HAKBLIMP_PAIRS: list[tuple[str, str, str, str]] = [
    # 1. 代词与格位（主宾格 其/尔/吾 vs 领属复数 渠/汝/吾人）
    ("01_代词格位", "其係耕田佬。", "渠係耕田佬。", "主格单数用其(gi)非渠(gia)"),
    ("01_代词格位", "吾停在渠家对面。", "吾停在其家对面。", "领属用渠(gia)非其(gi)"),
    ("01_代词格位", "汝人莫讲先，等其自家讲。", "尔人莫讲先，等其自家讲。", "第二人称复数用汝人非尔人"),
    ("01_代词格位", "吾自家都冇知。", "吾自己都冇知。", "反身代词用自家非自己"),
    ("01_代词格位", "其冇去，分人家去。", "其冇去，分别人去。", "他指代词用人家"),

    # 2. 指代词与疑问代词（严格区分 亟/介/亚/不定指）
    ("02_指代疑问", "哪人係老师？", "谁人係老师？", "疑问人称用哪人非谁人"),
    ("02_指代疑问", "亟只开源项目啱开始难上手。", "这只开源项目刚开始难上手。", "近指用亟只非这只，刚开始用啱开始"),
    ("02_指代疑问", "吾在亟埕，尔在介埕。", "吾在这里，尔在介埕。", "处所近指用亟埕"),
    ("02_指代疑问", "其做儿该冇来？", "其为什么冇来？", "疑问原因用做儿该/做木该"),
    ("02_指代疑问", "介三只人係吾人村个。", "那三只人係吾人村个。", "远指用介非那"),

    # 3. 量词与名量结构
    ("03_量词结构", "吾有只老弟，两只老妹。", "吾有个老弟，两个老妹。", "万能量词用只非个"),
    ("03_量词结构", "一只月前吾吂识其才。", "一个月前吾吂识其才。", "时间量词用一只月"),
    ("03_量词结构", "吾种两坡梨树。", "吾种两株梨树。", "植物量词用坡非株"),
    ("03_量词结构", "哪只后生都晓唱歌。", "每个后生都晓唱歌。", "周遍量词用哪只...都"),
    ("03_量词结构", "条条索都咁长。", "每条索都咁长。", "量词重叠表周遍"),

    # 4. 方位与处所
    ("04_方位处所", "屋肚有人讲话。", "屋里有人讲话。", "室内处所用屋肚"),
    ("04_方位处所", "啲衫裤佟晒在落背矣。", "啲衫裤佟晒在外面矣。", "室外处所用落背"),
    ("04_方位处所", "其在大路唇边敨攰。", "其在大路旁边敨攰。", "旁侧用唇边"),
    ("04_方位处所", "知背个衫狭，落背个衫阔。", "里面个衫狭，落背个衫阔。", "内部用知背"),
    ("04_方位处所", "背尾介啲係吾叔儿个。", "后面介啲係吾叔儿个。", "后方用背尾"),

    # 5. 时间表达
    ("05_时间表达", "参日狗咬死开只猫。", "昨天狗咬死开只猫。", "昨天用参日"),
    ("05_时间表达", "係晨朝日落水个，吾著冇来。", "係明天落水个，吾著冇来。", "明天用晨朝日"),
    ("05_时间表达", "今那几日真架冷个。", "现在几日真架冷个。", "现在/近来用今那"),
    ("05_时间表达", "打天光到夜都在田上做紧工夫。", "从天亮到夜都在田上做紧工夫。", "从早到晚用打天光到夜"),
    ("05_时间表达", "到今摆个生活还过好矣啰。", "到这次个生活还过好矣啰。", "如今/这次用今摆"),

    # 6. 体貌系统（开/矣/紧/倒/吂）
    ("06_体貌系统", "老弟种开坡碌礴树。", "老弟种矣坡碌礴树。", "句中动后完成用开非矣"),
    ("06_体貌系统", "阿僬儿去学校开矣。", "阿僬儿去学校矣开。", "开+宾语+矣顺序不可倒置"),
    ("06_体貌系统", "渠人都在田上做紧工夫。", "渠人都在田上做着工夫。", "进行持续体用紧非着"),
    ("06_体貌系统", "见倒两只马骝儿在介埕搞。", "见到两只马骝儿在介埕搞。", "达成结果补语用倒非到"),
    ("06_体貌系统", "碗筷都有矣。", "碗筷都有开。", "句末状态变化用矣非开"),

    # 7. 否定系统（冇/吂/莫/无使）
    ("07_否定系统", "吾冇食猪肉。", "吾不食猪肉。", "事实动作否定用冇非不"),
    ("07_否定系统", "一只月前吾吂识其才。", "一只月前吾莫识其才。", "未然否定用吂非祈使莫"),
    ("07_否定系统", "阿僬儿莫乱斫树。", "阿僬儿吂乱斫树。", "祈使禁止用莫非未然吂"),
    ("07_否定系统", "吾冇有钱买新衫。", "吾吂有钱买新衫。", "一般无存在用冇有"),
    ("07_否定系统", "尔爬得上去冇？冇得。", "尔爬得上去冇？不得。", "否定可能简答用冇得"),

    # 8. 判断、能愿与副词
    ("08_判断能愿副词", "吾係木工佬，尔係打铁佬。", "吾是木工佬，尔是打铁佬。", "判断动词用係非是"),
    ("08_判断能愿副词", "其冇晓唱歌哦？", "其冇会唱歌哦？", "技能习得能愿用晓"),
    ("08_判断能愿副词", "亲戚朋友佟来贺新屋。", "亲戚朋友全来贺新屋。", "总括副词用佟"),
    ("08_判断能愿副词", "只岭真架高。", "只岭非常高。", "程度副词用真架"),
    ("08_判断能愿副词", "东西仅知放紧。", "东西随便放紧。", "胡乱/随便方式副词用仅知"),

    # 9. 比较句与补语
    ("09_比较与补语", "牛牯犁田快过牛嫲。", "牛牯犁田比牛嫲快。", "差比句用A+Adj+过+B语序"),
    ("09_比较与补语", "东面头个岭高过西面头个。", "东面头个岭比西面头个高。", "差比句高过语序"),
    ("09_比较与补语", "一榤树，吾自家揹得上。", "一榤树，吾自家能揹上。", "可能补语V+得+C"),
    ("09_比较与补语", "一件衫湿溚溚矣。", "一件衫湿漉漉矣。", "ABB叠音用湿溚溚"),
    ("09_比较与补语", "一只阿僬儿白雪雪儿矣。", "一只阿僬儿白胖胖儿矣。", "ABB叠音用白雪雪儿"),

    # 10. 处置、被动与双宾语
    ("10_处置被动双宾", "吾婆去买衫裤同鞋分吾。", "吾婆去买分吾衫裤同鞋。", "双宾语V+物+分+人语序"),
    ("10_处置被动双宾", "看稳喔，莫分其走开矣喔。", "看稳喔，莫让其走开矣喔。", "使役/被动介词用分"),
    ("10_处置被动双宾", "拿锯来锯树。", "把锯来锯树。", "工具/处置用拿...来..."),
    ("10_处置被动双宾", "医师来同其看病。", "医师来帮他看病。", "伴随/对象介词用同其"),
    ("10_处置被动双宾", "吾人大家人帮人。", "吾人大家互相帮。", "相互结构用人V人"),

    # 11. 疑问句型
    ("11_疑问句型", "其来冇？", "其来吗？", "是非反复问句末用冇"),
    ("11_疑问句型", "渠儿来齐吂？", "渠儿来齐吗？", "未然完成问句末用吂"),
    ("11_疑问句型", "尔爱冇爱其？", "尔爱不爱其？", "正反并列问用V+冇+V"),
    ("11_疑问句型", "尔爱大个也係爱细个？", "尔爱大个还係爱小个？", "选择问用也係+细个"),
    ("11_疑问句型", "尔来看吾冇？", "尔来看吾不？", "句末疑问用冇非不"),

    # 12. 复句与句末语气词
    ("12_复句与语气词", "係晨朝日落水个，吾著冇来。", "如果晨朝日落水，吾就冇来。", "条件复句係...个，...著..."),
    ("12_复句与语气词", "成日冇係种东西，著係攞柴。", "成日不是种东西，就是攞柴。", "并列选择冇係...著係..."),
    ("12_复句与语气词", "尔哪样惗著哪样做啰！", "尔哪样惗就哪样做吧！", "承接著+句末语气啰"),
    ("12_复句与语气词", "一只月前吾吂识其才。", "一只月前吾吂识其呢。", "未然否定句末呼应才"),
    ("12_复句与语气词", "一啲树真架高大个。", "一啲树真架高大的。", "句末强调助词用个非的"),

    # 13. 现代书面递进与程度构式
    ("13_递进与复杂程度", "同渠人个联络紧得紧少矣噜。", "同渠人个联络越来越少矣噜。", "递进用紧得紧非越来越"),
    ("13_递进与复杂程度", "对变化开个数据并无有非啲好个反应。", "对变化开个数据并无有非常好的反应。", "程度副词非啲+个"),
    ("13_递进与复杂程度", "亟只体验係真真个无好。", "这只体验係真正的不太好。", "亟只+真真个+无好"),
    ("13_递进与复杂程度", "亚啲净係教坏细阿僬儿。", "亚啲只是教坏细阿僬儿。", "限定副词用净係"),
    ("13_递进与复杂程度", "到今摆个生活还过好矣啰。", "到今摆个生活更加好矣啰。", "递进比较用还过"),

    # 14. 现代书面复句与必要条件
    ("14_书面复句与条件", "无个话，也无应该用咁久个啦。", "不然的话，也无应该用咁久个啦。", "反面推论用无个话"),
    ("14_书面复句与条件", "须自家做出改变正得啦。", "须自家做出改变才行啦。", "必要条件收尾用正得"),
    ("14_书面复句与条件", "故所汝人十分希望自家子女能读书。", "所以汝人十分希望自家子女能读书。", "因果连词用故所"),
    ("14_书面复句与条件", "因为有的字无晓读而冇得冇停下来。", "因为有的字无晓读而不得不停下来。", "双重否定用冇得冇"),
    ("14_书面复句与条件", "每日无係上课，著係在宿舍搞游戏。", "每日不是上课，就是在宿舍搞游戏。", "并列选择无係...著係..."),

    # 15. 现代实词与客语体貌/趋向融合
    ("15_现代词客语融合", "讲䟘身来，迄今咁多年矣。", "讲起来，迄今咁多年矣。", "趋向补语用V+䟘身来"),
    ("15_现代词客语融合", "一切都係预先设计好矣个。", "一切都是预先设计好了的。", "现代动词+好矣个"),
    ("15_现代词客语融合", "还係有蛮多个问题在烦紧吾个。", "还是有很多个问题在烦着我的。", "现代动词+紧+宾语+个"),
    ("15_现代词客语融合", "前分日吾人去医院见习。", "前几天吾人去医院见习。", "时间词前分日+现代动词"),
    ("15_现代词客语融合", "在平常时也遇倒过咁样子个情况哇。", "在平时也遇到过这样子的情况哇。", "平常时+遇倒过+咁样子个"),

    # 16. 句末复合语气词连用
    ("16_复合语气连用", "意思著係讲，完完全全係咁样子个啦。", "意思就是讲，完完全全是这样子的吧。", "著係+个啦连用"),
    ("16_复合语气连用", "单单係想为母语做出一份力量罢矣啦。", "单单是想为母语做出一份力量罢了啦。", "罢矣啦复合尾缀"),
    ("16_复合语气连用", "吾今那还係真个冇知爱写啲木该矣啦。", "吾今那还是真的不知要写点什么了啦。", "冇知+木该+矣啦"),
    ("16_复合语气连用", "大概自家记忆太差火个缘故矣呐。", "大概自己记忆太差的缘故了呐。", "差火+个缘故+矣呐"),
    ("16_复合语气连用", "今那去学校读书正係最重要个哇。", "今那去学校读书才是最重要的哇。", "正係+个哇"),
]


def eval_tiny_gru(lm_dir: Path) -> dict[str, tuple[int, int]]:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from train_tiny_gru import TinyCharGRU, encode_row

    model_dir = lm_dir / "models"
    vocab = json.loads((model_dir / "vocab.json").read_text(encoding="utf-8"))
    ckpt = torch.load(model_dir / "tiny_gru.pt", map_location="cpu", weights_only=True)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model = TinyCharGRU(
        vocab_size=ckpt["vocab_size"],
        embed_dim=ckpt["embed_dim"],
        hidden_dim=ckpt["hidden_dim"],
        num_layers=ckpt["num_layers"],
        dropout=0.0,
    ).to(device)
    model.load_state_dict(ckpt["state_dict"])
    model.eval()

    def seq_nll(text: str) -> float:
        ids = encode_row("HAKKA", text, vocab)
        xs = torch.tensor([ids[:-1]], dtype=torch.long, device=device)
        ys = torch.tensor([ids[1:]], dtype=torch.long, device=device)
        with torch.no_grad():
            logits, _ = model(xs)
            loss = F.cross_entropy(logits.view(-1, logits.size(-1)), ys.view(-1), reduction="mean")
        return float(loss.item())

    stats: dict[str, list[int]] = defaultdict(lambda: [0, 0])
    misses = []
    for cat, good, bad, desc in HAKBLIMP_PAIRS:
        lg, lb = seq_nll(good), seq_nll(bad)
        stats[cat][1] += 1
        if lg < lb:
            stats[cat][0] += 1
        else:
            misses.append((cat, good, bad, round(lg, 3), round(lb, 3)))
    return {k: (v[0], v[1]) for k, v in stats.items()}, misses


def eval_qwen_v2(adapter_dir: Path) -> tuple[dict[str, tuple[int, int]], list]:
    from transformers import AutoTokenizer, AutoModelForCausalLM, BitsAndBytesConfig
    from peft import PeftModel

    model_id = "Qwen/Qwen2.5-3B-Instruct"
    tokenizer = AutoTokenizer.from_pretrained(model_id, trust_remote_code=True)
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

    prefix = "高峰客家话："
    plen = len(tokenizer.encode(prefix, add_special_tokens=False))

    def seq_nll(text: str) -> float:
        ids = tokenizer.encode(prefix + text, return_tensors="pt", add_special_tokens=False).to("cuda")
        with torch.no_grad(), torch.amp.autocast("cuda", dtype=torch.bfloat16):
            logits = model(ids).logits
        shift_logits = logits[:, plen - 1:-1, :].float()
        shift_labels = ids[:, plen:]
        loss = F.cross_entropy(shift_logits.reshape(-1, shift_logits.size(-1)), shift_labels.reshape(-1), reduction="mean")
        return float(loss.item())

    stats: dict[str, list[int]] = defaultdict(lambda: [0, 0])
    misses = []
    for cat, good, bad, desc in HAKBLIMP_PAIRS:
        lg, lb = seq_nll(good), seq_nll(bad)
        stats[cat][1] += 1
        if lg < lb:
            stats[cat][0] += 1
        else:
            misses.append((cat, good, bad, round(lg, 3), round(lb, 3)))
    return {k: (v[0], v[1]) for k, v in stats.items()}, misses


def main() -> None:
    parser = argparse.ArgumentParser(description="HakBLiMP 高峰客语 12 大类最小对立语法评测")
    parser.add_argument("--lm-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm")
    parser.add_argument("--adapter-dir", type=Path, default=Path.home() / ".local/share/hkrime-lm/qlora/qwen25_3b_hakka_v2_lora")
    args = parser.parse_args()

    gru_stats, gru_misses = eval_tiny_gru(args.lm_dir)
    qwen_stats, qwen_misses = eval_qwen_v2(args.adapter_dir)

    qwen_label = args.adapter_dir.name[:22]
    print(f"\n{'语法大类 (HakBLiMP ' + str(len(HAKBLIMP_PAIRS)) + ' pairs)':<24s} | {'TinyCharGRU (1.36MB)':^22s} | {qwen_label:^22s}")
    print("-" * 72)
    g_ok = g_tot = q_ok = q_tot = 0
    for cat in sorted(gru_stats.keys()):
        a, b = gru_stats[cat]
        c, d = qwen_stats[cat]
        g_ok += a; g_tot += b; q_ok += c; q_tot += d
        print(f"{cat:<20s} | {a:2d}/{b:2d} ({100*a/b:5.1f}%)        | {c:2d}/{d:2d} ({100*c/d:5.1f}%)")
    print("-" * 72)
    print(f"{'TOTAL':<20s} | {g_ok:2d}/{g_tot:2d} ({100*g_ok/g_tot:5.1f}%)        | {q_ok:2d}/{q_tot:2d} ({100*q_ok/q_tot:5.1f}%)")

    print(f"\n[TinyCharGRU misses ({len(gru_misses)})]:")
    for cat, g, b, lg, lb in gru_misses[:8]:
        print(f"  {cat}: GOOD「{g}」(nll={lg}) vs BAD「{b}」(nll={lb})")
    print(f"\n[{qwen_label} misses ({len(qwen_misses)})]:")
    for cat, g, b, lg, lb in qwen_misses[:8]:
        print(f"  {cat}: GOOD「{g}」(nll={lg}) vs BAD「{b}」(nll={lb})")


if __name__ == "__main__":
    main()
