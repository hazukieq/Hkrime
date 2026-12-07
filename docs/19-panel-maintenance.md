# 面板实现与维护约定

> **架构更新说明**：旧版 6 源面板补集与 `PanelRow` 合并流水线（`mergeRows → collapsePrefixRows → tierAndSort → capRows`）及 `PanelGoldenTest` 已彻底移除。当前推荐架构与真实生效来源见 [21 推荐架构总览](21-recommendation-architecture.md)。

候选算法开启时以 `librime` 原生引擎为主、App 侧做轻量辅助；关闭时直接发布引擎源。
具体产品规则和配额见 [17](17-candidate-panel.md) 与 [21](21-recommendation-architecture.md)；本篇规定修改边界和一致性验证。

“候选算法排序”关闭时，SnapshotBuilder 直接发布引擎候选与其读音分组，跳过 App 来源和排序流水线。
推荐组保持全量引擎顺序，折叠组按引擎全局下标排列并保留重复项。
模式进入快照缓存键；切换增加 options 版本，拒绝旧候选点击，不清除 CompositionSession。
验证必须同时覆盖启用、停用、切回及部分选字后切换；不能用 `applyLearning=false` 代替关闭模式，
该参数仅关闭学习混排，不会停用完整匹配置顶、补位和字典补充。

## 文件边界（全方案通用 → 非 26 键多键通用 → 客语 12 键专属三层严格隔离）

| 目录 / 文件 | 允许承担的职责 |
|---|---|
| `core/panel/` (`PanelModels`, `PanelTuning`, `PanelSnapshotCommon`, `DirectPanelSnapshotBuilder`, `RecommendationLayer`, `NeuralLmReranker`, `CandidateRanking`, `PanelNavigation`, `CandidateBarBinder`, `CandidatePanelController`) | **全方案通用层**（26 键音码 / 双拼 / 形码 / 非 26 键多键共享）：快照模型、直出构建、推荐三路径编排、端侧神经精排、只读左栏导航与 UI 绑定；严禁反向依赖 `core/twelvekey`（由 `PipelineBoundaryTest` 强守卫） |
| `core/multikey/` (`MultiKeyController`, `MultiKeySnapshotBuilder`, `MultiKeyProfile`, `MultiKeyTokenBindings`, `CandidateInputBoundary`, `CandidateSelection`, `CompositionSession`, `PhoneticSelection`, `PreeditPresentation`) | **非 26 键多键音码通用层**（9 键 / 12 键 / 14～18 键动态多键共享）：后台异步刷新、逐段确认、原码跨度绑定、DEL 逐级撤回、preedit 具象化；严禁依赖 `core/twelvekey`（`Hakka12KeyHooks` 仅作可选扩展注入） |
| `core/twelvekey/` (`TwelveKeyPreedit`, `TwelveKeySnapshotBuilder`, `TwelveKeyTuning`, `HakkaDisplayFold`) | **客语 12 键专属方言扩展**：客语离线字表/音节集、12 键快照与展示折叠；非客语 12 键方案严禁调用（注：`OfflineDictionary` 仅存在于测试目录 `app/src/test/`） |
| `ime/text/TextInputManager` | 点击、部分选择、撤销、提交与学习 |

12 键面板左列由 `confirmGroups` 生成：当前待确认码的「码前缀完整音节 + 下一键首拼」，
点按回输入层确认/细化；右列固定推荐组（当前确认序列的候选），左右解耦，
PanelNavigation 本身仍只读。确认态由 `phoneticSnapshot` 发布引擎词（0006 保留简拼分支）
与 App 首段汉字；`PhoneticSelection` 依据记录的原码段核对剩余边界；
首段汉字 `INITIAL_CHAR_SEGMENT` 的跨度由 restCode 反推，只消费首段。

调参只改 Tuning，注释描述当前作用与上下调影响。
App 侧新增辅助能力必须定位为引擎补位，不得破坏 `librime` 主序或关闭模式（纯引擎直出）。

## 规则镜像与回归覆盖

`panel_probe.py selftest` 默认读已有本地快照并运行固定断言，其中 Linux 样例要求数据集实际含该词，当前随包词典已收录。它不自动刷新设备数据，也不穷举全词库。

Kotlin 与 `tools/panel_probe.py` 使用同一编码、音节集合与切分口径；导入表的 1 MiB 字节上限与 30,000 行扫描预算须保持一致。大词表在原生引擎中的覆盖另由 PC 测试验证。

逐段确认的回归覆盖：`InitialDisambiguationTest`（确认/细化/撤销/首段汉字/引擎词+App字）、
`NativeCompositionFlowTest`（真实引擎属性+重喂菜单+首段汉字消费 1 键）、`PipelineBoundaryTest`（三层边界守卫）、`PanelDisplayFoldTest`（客语 12 键左列折叠）；
PC 流程模拟器只验证底层单段属性探针，不镜像 Android 的字母行细化交互。

## 验收边界

1. 语义改动先写文档并向用户确认；实现和脚本一起修改。
2. `selftest`、排序/快照/边界单测通过；真实语料重新生成并确认 `RealCorpusTest` 无跳过。
   `CandidateSelectionTest` 覆盖原码跨度与同长度异码；`PanelNavigationTest` 仅覆盖只读导航模型，不能代替逐段拼音确认的交互验收；
   `NativeCompositionFlowTest` 在真实 PC 引擎上验证显示 comment 改变不影响扣码及跨界面撤销。
3. 安装后确认实际 IME，检查真实词表加载、`diag.log`、部分选词及撤销行为。
4. 性能门禁和首次开面板/连续输入验收通过，候选条开合前后前 12 项不漂移。

不要为通过测试加入另一套手写数据模型。无引擎候选仍保留字典兜底；读音分档用 token 数，不用 `syllables.size`。

## 切分组合覆盖

```bash
python3 tools/panel_probe.py --data app/src/main/assets/rime coverage --max-keys 5 > /tmp/panel-coverage.json
```

报告包含数据路径与 SHA-256、运行时/标准音节数、失败样例和分类计数。覆盖范围：
12 键全部 1～指定长度组合（默认 4、最多 5）、运行时与标准音节编码的全部合法有序对、
运行时首音节选中后的全部有序码对边界、实际已收录带读音词条的每个选词边界，
以及 `tai go ji li pu` 选太后 `go` 的最终字典行。完整性以独立正则语言对照 DP；
`r` 在非末段的词条单独计数，不作为合法完整拼音。

这是有限穷举，不覆盖任意长度所有简拼，不代替设备快照、用户词库、Android UI 和性能门禁。
修改 preedit/分组后仍须按 [16](16-librime-coverage-test.md) 重新拉设备并生成真实语料；无设备时应明确记录未验收项。
