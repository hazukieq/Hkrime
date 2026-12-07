# 推荐架构与候选来源总览

本文档记录当前工程**真实生效**的候选推荐整体面貌、Native 与 App 的职责边界、各模式下的全部候选来源，以及已清理的历史遗留代码。

> **核心定位**：`librime`（Native 引擎）是唯一核心大脑，负责全部解码、词频、学习、Bigram、语言模型与造句排序；端侧轻量神经精排（`NeuralLmReranker` + C++ INT8 GRU/Continuous Cache）在多键短中码上做无硬编码的统一概率插值；App 侧只做**轻量辅助与展示编排**，不得侵入或破坏引擎主序。
>
> **全方案与音码双形态原则**：本架构适配**所有 Rime 方案**（音码、双拼、形码、任意语言/方言）。音码方案按运行时 `token_atoms` 与连续指标 `keyAmbiguity`（平均每键音素数）自然分为 **26 键音码**（`keyAmbiguity = 1.0`，直出管线 `core/panel`）与 **非 26 键多键音码**（9 键 / 12 键 / 14～18 键动态多键等，`keyAmbiguity > 1.0`，通用多键管线 `core/multikey`）；客语 12 键（`core/twelvekey`）仅为多键下的一个方言扩展，通用层严禁硬编码任何具体布局或方案名。

---

## 1. 双层架构总览

```mermaid
flowchart TD
    subgraph L1["Layer 1 · Native librime 引擎（核心主脑）"]
        D1["静态词典<br/>hakka.table.bin (主词典 + hakka_zon)"]
        D2["原生用户词库<br/>hakka.userdb (0007 / 0017)"]
        D3["动态用户 Bigram<br/>hakka.bigram.tsv (0012 / 0013, 满 2 升格)"]
        D4["离线语言模型<br/>KenLM (hakka.klm / zh-hans.klm)<br/>+ 可选 .gram 自动发现"]
        D5["端侧整句神经精排<br/>NeuralSentenceRescorer (INT8 GRU + Cache)"]
        D6["ONCT 多键/模糊音解码<br/>+ 确认态 hkrime_initial"]
        D1 & D2 & D3 & D4 & D5 & D6 --> FLAT["Rime.candidatesSnapshot()<br/>统一输出 flat（全局下标 + 实际跨度 + 读音）"]
    end

    FLAT --> ROUTE{"RecommendationLayer<br/>（App 唯一推荐代理人）"}

    ROUTE -->|"关闭 App 算法<br/>appRankingEnabled = false"| P0["路径 A · engineOnly()<br/>100% 引擎原序透传"]
    ROUTE -->|"12 键常规态<br/>phonetics 为空"| P1["路径 B · normal()<br/>引擎主序 + 3 轻辅助"]
    ROUTE -->|"12 键拼音确认态<br/>左列点了音节/声母"| P2["路径 C · confirmed()<br/>librime 全图剪枝原生重算 + 三区混排"]
```

---

## 2. Layer 1：Native `librime` 引擎层（6 股信号合为 1 份 `flat`）

所有核心语言学与个性化信号均在 C++ 侧融合，最终通过 `Rime.candidatesSnapshot()` 统一产出 `flat`（每条携带全局下标 `index`、实际原码跨度 `EngineCandidateSpan` 与读音 `comment`）：

1. **静态词典**（`hakka.table.bin` ← `hakka.dict.yaml` + `hakka_zon.dict.yaml` 等 `import_tables`）：基础单字与客语词条及烘焙字频。
2. **原生用户词库**（`hakka.userdb`，补丁 0007 / 0017）：用户历史选词、自造词与时间衰减权重。
3. **动态用户 Bigram**（`hakka.bigram.tsv`，补丁 0012 / 0013）：实时记录连续选词转移频次与近因加分，同一搭配满 2 次自动升格为整词写入 `userdb`。
4. **静态 N-gram 语言模型**（`assets/rime/models/hakka.klm` / `zh-hans.klm` KenLM，亦兼容 `.gram` Octagram 自动发现）：驱动长句上下文预测。
5. **统一 `Poet::MakeSentences` + 引擎级神经精排**（`NeuralSentenceRescorer`）：全方案单一职责纯 Viterbi/Beam N-best 解码器（`1.0 * entry->weight + edge_score`、未连通边禁止借用句尾加分、末词多样性限额 `kMaxPerLastWord = 3`）；加载本地个人 GRU 模型时扩展 N-best 至 12 并按 `poet_weight + alpha * neural_sum_lp` 融合精排（8ms 预算保护）。
6. **ONCT 多键/模糊音解码器与确认态过滤**：原生支持多键音素集、自定义模糊音规则，以及确认态 `hkrime_initial` 在窗口前收窄并保留简拼分支。

> **关键现状**：App 侧已完全移除历史上的 `SelectionMemory` / `PhraseMemory` 常规态二次重排（[TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt) 中直接 `val ordered = flat`），常规态排序权 100% 归属 `librime`。

---

## 3. Layer 2：App 侧编排层（3 条互斥路径）

[TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt) 的 `build()` 入口按设置与交互状态分出三条互斥路径：

### 路径 A：纯引擎模式（`appRankingEnabled == false`）

- **入口**：`engineOnlySnapshot()`
- **生效来源（1 个）**：
  1. `librime` 原始 `flat`：候选条取前 12 项，展开面板推荐取前 600 项，保留原序、全局下标与重复项，零 App 辅助介入。

### 路径 B：12 键常规态（`phonetics.isEmpty()` 且 `appRankingEnabled == true`）
日常盲打时走的默认路径，共 **1 主 + 3 轻辅助**（已废除逐键假词合成，未覆盖尾码改由 `PreeditPresentation.renderReadableCode()` 纯展示具象化，绝不向 `#0` 塞假词）：

| 角色 | 来源 / 函数 | 作用范围 | 说明 |
|---|---|---|---|
| **主来源** | 引擎 `flat` + `recommendWords()` | 候选条 + 展开面板 | 候选条从前 64 引擎窗口计算（最多 12 项）；展开面板推荐按 `2字×10 / 3字×10 / 4+字×10 + 单字×10` 抽 40 项（某档不足由其余档补满），保持引擎顺序 |
| **轻辅助 1** | `preferCompleteFirst` + `withFirstSegmentChars` | 仅候选条 | 将跨度覆盖全部剩余原码的首条引擎候选提至首位；多音节码且条内无单字时，仅在末尾补最多 4 个首段单字，不挤掉首候选 |
| **轻辅助 2** | `injectPrefixSentences()` + `recordPrefixBest()` | 候选条 + 推荐 `#1` 起 | 内存全记本轮已出现过的真实全码成句里程碑（含部分选字后、缓存命中与快打取消前）；注入时重绑 `inputSpan.code = remaining` 确保可点击截断。**候选条**最多插 2 项（最长截断点 + 间隔 ≥2 字跳级退路），**展开面板**最多插 4 项完整里程碑 |
| **轻辅助 3** | `dictionaryFallbackChars()` → `Fallback` | 仅引擎 0 候选时 | 引擎彻底无候选时，按第一待选段查 App 词典单字兜底；仍无则显示原字母 `Fallback` |

*(注：方案分流由三個獨立快照構建器各司其職，共用通用 UI 與 `RecommendationLayer`：客語 12 鍵走 [TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt)；普通話 9 鍵等非客語多鍵方案走 [MultiKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/multikey/MultiKeySnapshotBuilder.kt)（左列同段恆定順序，杜絕選中後重排）；26 鍵等直出方案走 [DirectPanelSnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/panel/DirectPanelSnapshotBuilder.kt)。)*

### 路径 C：非 26 键多键音码确认态（`phonetics.isNotEmpty()`）
用户在展开面板左列主动点击音节或声母（由模糊推进至确切）时，由 **Native `librime`（补丁 0020 同步剪枝 `g->indices` 与 `g->edges`）原生重算整句**（直接调动全量词典 + `.gram` + `userdb` + `bigram` + `Poet::MakeSentences`），App 侧经 [RecommendationLayer.kt](../../app/src/main/java/com/hazukieq/hkrime/core/panel/RecommendationLayer.kt) 的 `confirmed()` 做清晰混排，**绝不自造假词**：

1. **≥2 确切音节**：第一区（最多 12 个引擎多字真词：全码/超长≤2 → 精确全确认 → 前缀多字降序）→ 第二区（最多 16 个首段常用单字）→ 第三区（长尾与 OpenCC）。
2. **1 确切音节（如 `de` / `ge`）或纯声母**：**保留引擎原生排在首部的高频单字（如「的」「个」）**，其余引擎多字真词最多占前 4 格，紧接着立刻展示首段常用单字（含 9 键/多键引擎提取单字与 12 键词典单字），确保高频核心单字在候选条第一屏一眼可选，OpenCC 颜文字/带释义条目留在最末长尾区。

### 端侧轻量神经精排（`NeuralLmReranker` · 全音码通用）
- **实现**：`rime-jni/glue/neural_lm.*`（零外部依赖纯 C++ INT8 2 层 GRU + ARM64 NEON 加速 + 9→16→1 Fusion MLP + 128 槽 Neural Continuous Cache）。
- **统一概率插值**：融合 GRU 上下文概率、Continuous Cache 隐状态相似度插值（即时适应新词/人名/热梗）、持久化 `user_phrase` 偏置（重启有效、强语境仍可自然覆盖）与运行时连续 `keyAmbiguity`，零硬编码特判。
- **隐私与降级**：个人模型本地热加载自 `<userDataDir>/models/hkrime_bilingual_lm.bin`（约 1.36 MB），绝不进入 Git 或公开 APK；无模型文件或关闭开关时零开销自动降级回纯 `librime`。

---

## 4. 已退场并清除的历史代码

以下旧版代码已从代码库彻底清除，不再参与任何路径：

- **旧 6 源构造**：`assocRows`、`initialComboRows`、`wholeWordRows`、`isolatedRows`、`engineRows`、`buildPanelRows`、`computePanel`、`debugPanelSources`、`debugSegmentGroups`。
- **旧合并流水线与孤单联想**：`RowSource`、`PanelRow`、`mergeRows`、`collapsePrefixRows`、`tierAndSort`、`capRows` 及 `ISOLATED_SEGMENT` 孤单联想钻取链路已完全清除（展示层折叠已迁至 `core/twelvekey/HakkaDisplayFold.kt`，`PanelDisplayGroup` 在 `core/panel/PanelModels.kt`）。
- **旧逐键假词合成**：`synthesizeLongCode`、`synthesizePrefixTailCompletion`（防 preedit 裸码职责已解耦至 `PreeditPresentation.renderReadableCode()`）。
- **旧 App 侧确认态 Beam DP 与排序方法**：`confirmedComboRecommendations`、`singleConfirmedFreshWords`、`CandidateRanking` 7 个旧排序方法及 `TwelveKeyTuning` 12 个旧联想常量已清除。
- **旧 App 学习重排与自动 patch**：`SelectionMemory`、`PhraseMemory`、`SegmentMemory`、`SchemaCompat`（均已收归 `librime` 原生 `userdb`、`UserBigramGrammar` 与 v2 方案编译器）。
- **旧面板测试**：`ComboWordTest`、`IsolatedComboTest`、`PanelCapTest`、`PanelGoldenTest` 及 `AssociatedWordsTest` / `TwelveKeyCoverageTest` / `RealCorpusTest` 中针对旧 6 源流水线的用例。
