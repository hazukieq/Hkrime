# 候选排序规则

排序纯函数在 `core/panel/CandidateRanking.kt`（提供 `preferCompleteFirst`、`containsCjk`、`isWordLike`、`isSingleCjkChar`、`rankBar`、`fullBarOrder`、`groupCandidates`）；
推荐编排在 `core/panel/RecommendationLayer.kt`；可选端侧神经精排在 `core/panel/NeuralLmReranker.kt`；
客语 12 键左列展示折叠在 `core/twelvekey/HakkaDisplayFold.kt`；音节/字频与离线字典在 `core/twelvekey/TwelveKeyPreedit.kt`。

## 固定候选条

```text
前 64 条引擎候选，保留全局 index（常规态由 librime + KenLM/.gram + UserBigramGrammar + 引擎级 NeuralSentenceRescorer 排定）
→ 可选端侧 NeuralLmReranker 精排（本地热加载个人模型时生效）
→ 绑定实际原码跨度；有完整匹配时，仅将其中排序最前的一项移到首位（preferCompleteFirst）
→ fullBarOrder 按文字去重并保序
→ 过滤空文字，截断至 BAR_ITEMS = 48（首屏 12）
→ 多音节码且条内缺单字时，在条尾补入最多 4 个第一待选段单字（withFirstSegmentChars）
```

首位优先取已证实覆盖全部剩余原码的候选；匹配候选内部仍按引擎/精排顺序竞争。
使用绑定的 `InputCodeSpan.code/end` 判定，不从显示拼音、文字长度或音节数推断。
仅移动这个首选，其余项保序；没有完整匹配时保持原首选。
面板枚举全量 600 时，候选条仍从相同 64 条窗口单独计算，保证开关面板不改变前 12 项与预览首选。
空格首选与 `previewText` 使用同一 `barEntries`。
引擎无候选时可用字典段组填条；不能把这种兜底误认为引擎返回。

## 学习与字频

用户造词、常用字词频率与上下文转移学习均归属引擎与神经模型：

| 来源 | 用途 |
|---|---|
| librime `userdb` | 持久化用户词与选词频率（含 `is_user_phrase` 标记透传） |
| `UserBigramGrammar`（`*.bigram.tsv`） | 动态上下文 Bigram 转移，满 2 次自动升格整词进 `userdb` |
| `NeuralLmReranker` / `NeuralSentenceRescorer` | 可选端侧 INT8 GRU + 128 槽持久化 Continuous Cache（`userdb/neural_cache.bin`） |
| `hakka_char_freq` / `hakka_char_rank` | 客语离线单字表兜底与首段补字通用字频 |

## 展开面板分组与推荐

- 左列由 `confirmGroups`（待确认码前缀完整音节 + 下一键首拼单元）与固定在首位的推荐组构成；客语 12 键展示层经 `foldGroupsForDisplay()` 折叠，保证本音节单字排在折入词之前，推荐组不折叠。
- 右列推荐由 `RecommendationLayer` 统一编排，按 2/3/4+ 字均衡配额最多 30 词 + 10 单字，不改变候选条顺序。

细节见 [17](17-candidate-panel.md) 与 [21](21-recommendation-architecture.md)。修改后运行 `CandidateRankingTest`、`SnapshotDecouplingTest`、`RealCorpusTest` 与性能门禁。
