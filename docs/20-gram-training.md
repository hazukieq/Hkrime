# 20 · 语法模型（`.gram`）训练与个人语料收集

本文档说明如何使用 `tools/build_hakka_gram.py` 结合开源中文句子语料、客语词典及本地个人数据，训练适用于 `librime-octagram` 的 `.gram` 语法模型（注：当前 APK `assets/rime/models/` 默认随包的是 KenLM 模型 `hakka.klm` / `zh-hans.klm`；`.gram` 模型仍受引擎自动发现支持，可作为可选/桌面端 ibus-rime 配套模型使用）。

> **隐私约定**：个人 `*.userdb`、`hakka.bigram.tsv`、`corpus/sentences.tsv` 以及含个人数据训练出的 `.gram` 二进制仅用于本地与个人设备，**不提交至公开仓库**。

---

## 1. 原理与权重边界

`librime-octagram` 在解码期对相邻词 `(context, word)` 查找 `2..5` 字跨词搭配（及句尾 `$` 标记），`GramDb::Build` 内部对输入权重取 `int(log(weight) * 10000)` 编入双数组 Trie，查询时返回 `ln(weight) + collocation_penalty`（默认 `-12`）。

- **为什么需要句子语料**：仅靠孤立词典或 `userdb` 缺少真实句子中的跨词边界搭配（如 `冬天的`、`的裤子`、`去线下`、`冷呀$`），导致长句退化为单词贪心拼接。
- **权重上限约束**：训练脚本将最终权重归一化并封顶在 `55,000` 以内（`ln(55000) - 12 ≈ -1.08 < 0`），确保语法奖励不会反向诱导引擎把完整双字词拆碎成单字。
- **方案参数**：声明式 `lexicon/grammar` 由编译器补入 `collocation_max_length: 5`、`collocation_min_length: 3`、`require_full_word: true` 与 `require_sentence_connections: true`。前者要求匹配左右词的查询窗口，且不再放行两个单字的最短长度特例；后者要求每条造句边都有非句尾支持。缺少支持时保留词典候选和有支持的前缀，不输出无证据的整句兜底。
- **低频搭配**：真实语料出现一次的 3..5 字跨词搭配允许进入合并；两字片段与句尾标记仍需累计至少 2 次权重。归一化使用 `2 + (cap - 2) × (weight / max_weight)^0.85`，保留低频排序差异，随后按容量截断。不能用已学习目标句的用户库单独证明模型改进。

当前随包模型使用纯公开 LCCC/CLUE/维基切片及随包客语词典，未传入个人训练参数。
包含 2,000,000 条搭配、13,193,260 字节，SHA-256 为
`516d3d355352f451a3401049ef793c24c2c5ddf2a273b24c2a9d306b4fddd974`。
本次来源共 2,589,688 个分句、22,302,779 个汉字。该统计不代表独立测试集准确率。
`--inspect-gram` 可查看搭配的分数和全局频率名次；例如真实语料中的“我敢肯定”约排第 136 万，
原先 65 万至 90 万条的容量会将它截掉。扩大容量会增加文件体积；不会凭空补足客语句法覆盖。

---

## 2. 语料构成（推荐 50% 口语 + 50% 书面）

1. **口语对话底座（50%）**：例如清华 LCCC 中文对话语料（`silver/lccc` 的 `lccc_base_train.jsonl.gz`，可用 HTTP Range 截取前 15~35 MB 压缩切片，约 50~100 MB 纯文本）。
2. **书面/新闻/百科底座（50%）**：例如 CLUECorpusSmall 纯文本切片 + 简体中文维基百科（`wikipedia-cn-20230720-filtered.json`），分词时由脚本自动挂载 `hakka.dict.yaml` 与 `hakka_zon.dict.yaml` 词汇，避免常用客语词被切碎。
3. **客语词典与本地个人层（可选，仅本地训练）**：
   - 公开客语词典：`hakka.dict.yaml`、`hakka_zon.dict.yaml`；
   - 个人 `hakka.userdb` 导出文本（`rime_dict_manager -e hakka ...`）；
   - 手机实时马氏转移表：`/sdcard/hkrime/hakka.bigram.tsv`；
   - 手机个人语句数据集：`/sdcard/hkrime/corpus/sentences.tsv`。

---

## 3. 训练与编译命令

前置依赖：`python3`、`jieba`，以及由 `rime-jni/host-test` 编译出的 `build_grammar` 可执行文件。

```bash
# 1) 纯开源语料 + 客语词典（适合公开分发，零个人数据）
python3 hkrime/tools/build_hakka_gram.py \
  --build-grammar rime-jni/host-test/build-host/librime/plugins/librime-octagram/bin/build_grammar \
  --assets-dir hkrime/app/src/main/assets/rime \
  --lccc-gz /tmp/corpora/lccc_slice.jsonl.gz \
  --clue-txt /tmp/corpora/clue_slice.txt \
  --wiki-json /tmp/corpora/wiki_slice.json \
  --max-grams 2000000 \
  --out-dir /tmp/gram-out

# 2) 本地个性化重训（额外叠加个人 userdb / bigram / 句子集，仅推送个人设备）
python3 hkrime/tools/build_hakka_gram.py \
  --build-grammar rime-jni/host-test/build-host/librime/plugins/librime-octagram/bin/build_grammar \
  --assets-dir hkrime/app/src/main/assets/rime \
  --lccc-gz /tmp/corpora/lccc_slice.jsonl.gz \
  --clue-txt /tmp/corpora/clue_slice.txt \
  --wiki-json /tmp/corpora/wiki_slice.json \
  --userdb-txt /tmp/personal/hakka_userdb.txt \
  --bigram-tsv /tmp/personal/hakka.bigram.tsv \
  --personal-sentences /tmp/personal/sentences.tsv \
  --max-grams 2000000 \
  --out-dir /tmp/gram-out
```

- 默认容量为 2,000,000，本轮产物为 12.58 MiB。减小容量会截掉低频真实搭配，需重新检查关注的句子。

推送到手机并生效：

```bash
adb -s <serial> push /tmp/gram-out/hakka-zh-hans.gram /sdcard/hkrime/hakka-zh-hans.gram
adb -s <serial> shell am broadcast -a com.hazukieq.hkrime.deploy -p com.hazukieq.hkrime
adb -s <serial> shell am force-stop com.hazukieq.hkrime
adb -s <serial> shell ime set com.hazukieq.hkrime/.TrimeImeService
```

---

## 4. PC 端冷启动评测

`rime-jni/host-test` 的 `coverage_test` 已链接 `octagram` 模块，可直接用 `--probe` 对比新旧 `.gram` 在零 userdb 下的整句解码效果：

```bash
rime-jni/host-test/build-host/coverage_test \
  --shared <dir> --user <dir> --probe <12key_compact_code>
```

本轮在手机 `5f08bc20` 的实际用户库副本及独立未学习副本上重现旧噪音，再用当前公开模型对照：
`1aia45e49i4iiie` 首位为“我敢肯定”，end=11，保留四键；词图内生成此前缀，
重喂与退格后仍可恢复。真机候选条/面板、选前缀及 DEL 已确认，宿主搜索框没有提前上屏。
未学习时尚不能可靠地给出“我敢肯定其系”整句首选；已学整词仍保留，不能将后者算作冷启动准确率。

当前 librime 在固化真机词典基线上，全码单字/2字/3字/4字以上/ASCII 共 12,503/12,503 命中。
简拼为 707/849，完整音节遮蔽简拼类为 503/567，不能称为全部候选覆盖 100%。
受控造句/Octagram 测试共 6 项、ONCT 11 项通过，RealCorpusTest 5 项通过且无跳过；
面板脚本 selftest 为 0 失败。真机本轮 adb 触屏样本性能门禁通过，按键延迟 p90=32.0 ms，
最大 182.4 ms；这些检查不代表独立语料集的整句质量达标。

---

## 5. App 端个人语句数据集收集

`SentenceCorpusRecorder` 在「设置 → 数据与同步 → 记录个人语句数据集」（`keyboard__record_sentences`，默认开启）启用时，将日常提交的中文/客语句子异步写入 `<userDataDir>/corpus/sentences.tsv`：

- **格式**：`<ISO时间戳>\t<方案ID>\t<完整句子>`，单文件满 10 MB 自动轮转为 `sentences.1.tsv`。
- **成句与纠错**：同输入框 20 秒内多次分段提交自动拼成整句；非组字态退格同步删去缓冲末尾字元；遇句末标点、回车/发送、换框或键盘收起时刷盘。
- **隐私过滤**：自动跳过密码、数字、电话、邮箱、网址及 `IME_FLAG_NO_PERSONALIZED_LEARNING` 输入框；丢弃含 6 位及以上连续数字的内容、纯非汉字或单字片段。
