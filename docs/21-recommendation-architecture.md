# 推荐架构与候选来源总览

本文档记录当前工程**真实生效**的候选推荐整体面貌、Native 与 App 的职责边界以及各交互状态下的候选来源。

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

    ROUTE -->|"多键常规态<br/>phonetics 为空"| P1["路径 A · normal()<br/>引擎主序 + 3 轻辅助"]
    ROUTE -->|"多键拼音确认态<br/>左列点了音节/声母"| P2["路径 B · confirmed()<br/>librime 全图剪枝原生重算 + 三区混排"]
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

> **核心分工**：常规态排序权 100% 归属 `librime`（[TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt) 中直接透传 `flat`），App 侧不做常规态二次学习重排。

---

## 3. Layer 2：App 侧编排层（2 条互斥路径）

[TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt) 与 [MultiKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/multikey/MultiKeySnapshotBuilder.kt) 的 `build()` 入口按交互状态分出两条互斥路径：

### 路径 A：多键常规态（`phonetics.isEmpty()`）
日常盲打时走的默认路径，共 **1 主 + 3 轻辅助**（未覆盖尾码由 `PreeditPresentation.renderReadableCode()` 纯展示具象化，绝不向 `#0` 塞假词）：

| 角色 | 来源 / 函数 | 作用范围 | 说明 |
|---|---|---|---|
| **主来源** | 引擎 `flat` + `recommendWords()` | 候选条 + 展开面板 | 候选条取前 64 条，最多 48 项。展开面板使用下述共享配额 |
| **轻辅助 1** | `preferCompleteFirst` + `withFirstSegmentChars` | 仅候选条 | 将跨度覆盖全部剩余原码的首条引擎候选提至首位；多音节码且条内无单字时，仅在末尾补最多 4 个首段单字，不挤掉首候选 |
| **轻辅助 2** | `injectPrefixSentences()` + `recordPrefixBest()` | 候选条 + 推荐 `#1` 起 | 内存全记本轮已出现过的真实全码成句里程碑（含部分选字后、缓存命中与快打取消前）；注入时重绑 `inputSpan.code = remaining` 确保可点击截断。**候选条**最多插 2 项（最长截断点 + 间隔 ≥2 字跳级退路），**展开面板**最多插 4 项完整里程碑 |
| **轻辅助 3** | `dictionaryFallbackChars()` → `Fallback` | 仅引擎 0 候选时 | 引擎彻底无候选时，按第一待选段查 App 词典单字兜底；仍无则显示原字母 `Fallback` |

*(注：方案分流由三個獨立快照構建器各司其職，共用通用 UI 與 `RecommendationLayer`：客語 12 鍵走 [TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt)；普通話 9 鍵等非客語多鍵方案走 [MultiKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/multikey/MultiKeySnapshotBuilder.kt)（左列同段恆定順序，杜絕選中後重排）；26 鍵等直出方案走 [DirectPanelSnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/panel/DirectPanelSnapshotBuilder.kt)。)*

### 路径 B：非 26 键多键音码确认态（`phonetics.isNotEmpty()`）
用户在展开面板左列主动点击音节或声母（由模糊推进至确切）时，由 **Native `librime`（补丁 0020 同步剪枝 `g->indices` 与 `g->edges`）原生重算整句**（直接调动全量词典 + `.gram` + `userdb` + `bigram` + `Poet::MakeSentences`），App 侧经 [RecommendationLayer.kt](../../app/src/main/java/com/hazukieq/hkrime/core/panel/RecommendationLayer.kt) 的 `confirmed()` 做清晰混排，**绝不自造假词**：

### 两种状态共用的展开推荐区

JNI packed 行第 10 列（下标 9）为解包后的原始候选类型。第 9 列仍为用户词标志。仅 `phrase` 与 `user_phrase` 计入词典短词。缺列的旧快照保留兼容路径。
按绑定的剩余原码跨度取全码拼句，最多两条，其中五字及以上最多一条。真实长句可附带按原码截断的阶梯前缀。确认态排除半截拼句。二、三、四字词分别最多 8、4、2 个，合计最多 10 个，随后展示至多 120 个首段单字。完整单音节确认仍优先展示单字。候选条不使用这些面板配额。
多键（平均每键音素数大于 1）仅对完成神经评分的全码拼句执行字均对数概率、综合分差与近重复过滤，保留第一名。无模型、未评分、部分跨度和单键输入不参与淘汰。主机对照可设置 `HKRIME_NEURAL_PRUNE_OFF=1`，标定可设置 `HKRIME_NEURAL_PRUNE_AVG_DELTA` 和 `HKRIME_NEURAL_PRUNE_BEAM`。

### 端侧轻量神经精排（`NeuralLmReranker` · 全音码通用）
- **方案隔离**：只有声明 `phonology` 或 `double_pinyin`、具备 `lexicon` 且未关闭 `sentence` 的方案参与候选条重排、上屏学习和选词纠错。码表即使允许造句也不写入神经上下文或记忆，原生用户词库仍由方案控制。切换方案或神经底座时清空短期前缀和撤销跟踪，保留已持久化的分区记录。
- **实现**：`rime-jni/glue/neural_lm.*`（零外部依赖纯 C++ INT8 2 层 GRU + ARM64 NEON 加速 + 9→16→1 Fusion MLP + 128 槽 Neural Continuous Cache）。
- **统一概率插值**：融合 GRU 上下文概率、Continuous Cache 隐状态相似度插值（即时适应新词/人名/热梗）、持久化 `user_phrase` 偏置（重启有效、强语境仍可自然覆盖）与运行时连续 `keyAmbiguity`，零硬编码特判。
- **隐私与降级**：个人模型本地热加载自 `<userDataDir>/models/hkrime_bilingual_lm.bin`（约 1.36 MB），绝不进入 Git 或公开 APK；无模型文件或关闭开关时零开销自动降级回纯 `librime`。
