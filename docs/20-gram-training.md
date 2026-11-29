# 20 · 语法模型（`.gram`）训练与个人语料收集

本文档说明如何使用 `tools/build_hakka_gram.py` 结合开源中文句子语料、客语词典及本地个人数据，训练适用于 `librime-octagram` 的 `.gram` 语法模型。

> **隐私约定**：个人 `*.userdb`、`hakka.bigram.tsv`、`corpus/sentences.tsv` 以及含个人数据训练出的 `.gram` 二进制仅用于本地与个人设备，**不提交至公开仓库**。

---

## 1. 原理与权重边界

`librime-octagram` 在解码期对相邻词 `(context, word)` 查找 `2..5` 字跨词搭配（及句尾 `$` 标记），`GramDb::Build` 内部对输入权重取 `int(log(weight) * 10000)` 编入双数组 Trie，查询时返回 `ln(weight) + collocation_penalty`（默认 `-12`）。

- **为什么需要句子语料**：仅靠孤立词典或 `userdb` 缺少真实句子中的跨词边界搭配（如 `冬天的`、`的裤子`、`去线下`、`冷呀$`），导致长句退化为单词贪心拼接。
- **权重上限约束**：训练脚本将最终权重归一化并封顶在 `55,000` 以内（`ln(55000) - 12 ≈ -1.08 < 0`），确保语法奖励不会反向诱导引擎把完整双字词拆碎成单字。
- **方案参数**：`hakka_jiugong.schema.yaml` 与 `hakka_qwerty.schema.yaml` 配置 `collocation_max_length: 5`、`collocation_min_length: 2`。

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
  --max-grams 680000 \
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
  --max-grams 680000 \
  --out-dir /tmp/gram-out
```

- `--max-grams 680000` 产出约 **4.5 MB** 轻量模型；需要更高覆盖面可调至 `1500000~2000000`（约 10~15 MB）。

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
  --shared <dir> --user <dir> --probe <hakka_pinyin_string>
```

---

## 5. App 端个人语句数据集收集

`SentenceCorpusRecorder` 在「设置 → 键盘设置 → 记录个人语句数据集」（`keyboard__record_sentences`，默认开启）启用时，将日常提交的中文/客语句子异步写入 `<userDataDir>/corpus/sentences.tsv`：

- **格式**：`<ISO时间戳>\t<方案ID>\t<完整句子>`，单文件满 10 MB 自动轮转为 `sentences.1.tsv`。
- **成句与纠错**：同输入框 20 秒内多次分段提交自动拼成整句；非组字态退格同步删去缓冲末尾字元；遇句末标点、回车/发送、换框或键盘收起时刷盘。
- **隐私过滤**：自动跳过密码、数字、电话、邮箱、网址及 `IME_FLAG_NO_PERSONALIZED_LEARNING` 输入框；丢弃含 6 位及以上连续数字的内容、纯非汉字或单字片段。
