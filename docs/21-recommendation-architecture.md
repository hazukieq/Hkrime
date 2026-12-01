# 推荐架构与候选来源总览

本文档记录当前工程**真实生效**的候选推荐整体面貌、Native 与 App 的职责边界、各模式下的全部候选来源，以及已清理的历史遗留代码。

> **核心定位**：`librime`（Native 引擎）是唯一核心大脑，负责全部解码、词频、学习、Bigram、语言模型与造句排序；App 侧只做**轻量辅助与展示编排**，不得侵入或破坏引擎主序。

---

## 1. 双层架构总览

```mermaid
flowchart TD
    subgraph L1["Layer 1 · Native librime 引擎（核心主脑）"]
        D1["静态词典<br/>hakka.table.bin (主词典 + hakka_zon)"]
        D2["原生用户词库<br/>hakka.userdb (0007 / 0017)"]
        D3["动态用户 Bigram<br/>hakka.bigram.tsv (0012 / 0013, 满 2 升格)"]
        D4["离线 N-gram 模型<br/>hakka-zh-hans.gram (200 万跨词语法)"]
        D5["文件驱动方言先验<br/>hakka_sentence_prior.yaml (0019)"]
        D6["ONCT 12 键/模糊音解码<br/>+ 0006 确认态 hkrime_initial"]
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
4. **静态 N-gram 语言模型**（`hakka-zh-hans.gram`，Octagram）：200 万条跨词语法搭配，驱动长句上下文预测。
5. **文件驱动方言先验**（`hakka_sentence_prior.yaml` + `NativeDialectLexicon`，补丁 0019）：声明式客语高频词/虚词先验，配合双层 `Poet::MakeSentences`（Pass 1 严格连通 Beam + Pass 2 1-best 全覆盖零噪音重排）。
6. **ONCT 12 键/模糊音解码器与确认态过滤**（补丁 0006 / 0014 / 0016 / 0018）：原生支持 12 键多字母键位、自定义模糊音规则，以及确认态 `hkrime_initial` 在窗口前收窄并保留简拼分支。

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

*(注：方案分流由三個獨立快照構建器各司其職，共用通用 UI 與 `RecommendationLayer`：客語 12 鍵走 [TwelveKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/TwelveKeySnapshotBuilder.kt)；普通話 9 鍵等非客語多鍵方案走 [MultiKeySnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/MultiKeySnapshotBuilder.kt)（左列同段恆定順序，杜絕選中後重排）；26 鍵等直出方案走 [DirectPanelSnapshotBuilder.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/DirectPanelSnapshotBuilder.kt)。)*

### 路径 C：12 键拼音确认态（`phonetics.isNotEmpty()`）
用户在展开面板左列主动点击音节或声母（由模糊推进至确切）时，由 **Native `librime`（补丁 0020 同步剪枝 `g->indices` 与 `g->edges`）原生重算整句**（直接调动 45 MB 全量词典 + 200 万 `.gram` + `userdb` + `bigram` + `Poet::MakeSentences`），App 侧经 [RecommendationLayer.kt](../../app/src/main/java/com/hazukieq/hkrime/core/twelvekey/RecommendationLayer.kt) 的 `confirmed()` 做三区清晰混排，**绝不自造假词**：

**确认态三区明确混排顺序（候选条与展开面板共用）**：
1. **第一区 · 引擎多字真词区（最多 12 个，全在单字之前；仅收 `!openccModified && isWordLike` 真词）**：
   - **≥2 确切音节**：引擎全码/超长（≤2）→ 引擎精确全确认真词 → 引擎前缀多字真词（按跨度降序，如 `特殊`、`夜间`）；
   - **1 确切音节**：引擎多字真词原序。
2. **第二区 · 常用单字区（最多 16 个）**：紧跟在第一区多字真词之后，放首段常用单字（`firstSegmentChars`）前 16 个。
3. **第三区 · 长尾区**：超出第一区的其余多字词、OpenCC 颜文字/带释义单字与其余生僻单字。

---

## 4. 已退场并清除的历史代码

以下旧版代码已从代码库彻底清除，不再参与任何路径：

- **旧 6 源构造**：`assocRows`、`initialComboRows`、`wholeWordRows`、`isolatedRows`、`engineRows`、`buildPanelRows`、`computePanel`、`debugPanelSources`、`debugSegmentGroups`。
- **旧合并流水线**：`RowSource`、`PanelRow`、`mergeRows`、`collapsePrefixRows`、`tierAndSort`、`capRows`（`PanelRow.kt` 现仅保留展示层 `PanelDisplayGroup` 与 `foldGroupsForDisplay`）。
- **旧逐键假词合成**：`synthesizeLongCode`、`synthesizePrefixTailCompletion`（防 preedit 裸码职责已解耦至 `PreeditPresentation.renderReadableCode()`）。
- **旧 App 侧确认态 Beam DP**：`confirmedComboRecommendations`、`singleConfirmedFreshWords`（补丁 0020 修复 `librime` `g->edges` 剪枝后，确认态整句重算已完全收归 Native 引擎 + 200 万 `.gram`）。
- **旧 App 学习重排**：`SelectionMemory`、`PhraseMemory`（均已收归 `librime` 原生 `userdb` + `hakka.bigram.tsv`）。
- **旧面板测试**：`ComboWordTest`、`IsolatedComboTest`、`PanelCapTest`、`PanelGoldenTest` 及 `AssociatedWordsTest` / `TwelveKeyCoverageTest` / `RealCorpusTest` 中针对旧 6 源流水线的用例。
