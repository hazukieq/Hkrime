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
| `core/twelvekey/` (`TwelveKeyPreedit`, `TwelveKeySnapshotBuilder`, `TwelveKeyTuning`, `HakkaDisplayFold`, `OfflineDictionary`) | **客语 12 键专属方言扩展**：客语离线字表/音节集、12 键快照与展示折叠；非客语 12 键方案严禁调用 |
| `ime/text/TextInputManager` | 点击、部分选择、撤销、提交与学习 |

12 键面板左列由 `confirmGroups` 生成：当前待确认码的「码前缀完整音节 + 下一键首拼」，
点按回输入层确认/细化；右列固定推荐组（当前确认序列的候选），左右解耦，
PanelNavigation 本身仍只读。确认态由 `phoneticSnapshot` 发布引擎词（0006 保留简拼分支）
与 App 首段汉字；`PhoneticSelection` 依据记录的原码段核对剩余边界；
首段汉字 `INITIAL_CHAR_SEGMENT` 的跨度由 restCode 反推，只消费首段。

调参只改 Tuning，注释描述当前作用与上下调影响。
App 侧新增辅助能力必须定位为引擎补位，不得破坏 `librime` 主序或关闭模式（纯引擎直出）。

## 规则镜像与 golden

selftest 默认读已有本地快照并运行固定断言，其中 Linux 样例要求数据集实际含该词，当前随包词典已收录。
它不自动刷新设备数据，也不穷举全词库。PanelGoldenTest 使用 assets 生成预期，二者验证口径不同。

Kotlin 与 `tools/panel_probe.py` 使用同一编码、音节集合、首字母、分桶、组合、合并和显示规则。
导入表的 1 MiB 字节上限与 30,000 行扫描预算也须一致；大词表在原生引擎中的覆盖另由 PC 测试验证，
不能要求 App 小索引列出被预算排除的大词表条目。
脚本先合并全部合法单字读音，再加载词表，避免进口专有音节因载入顺序被过滤。
标准切分诊断通过前向/后向可达性收集所有完整路径涉及的音节，不把展平的音节列表当作切分路径。
PanelGoldenTest 读取 assets 数据生成的 41 码 golden（含太/go 各段、孤立键及标准集组合），
比较六个来源的读音、文字集合、行序与 merged 顺序。
改规则后按下列命令重生成，不手写修改预期来遮盖差异：

```bash
python3 tools/panel_probe.py --data app/src/main/assets/rime \
  json ia ia8 ia8i ia8i3 5i34i 5i34iwe 5i34iw 5i4a57 744ii we w e 4i 3a a3 855 455 74ii ee5 5e5e \
  798ea 5i 7 8 9 1 3 4 5 i y 5i34iwa 9aii48i5i73 i48i5i73 8i5i73 5i73 73 ea144 55 iia 35i \
  > app/src/test/resources/panel-golden.json
```

逐段确认的回归覆盖：`InitialDisambiguationTest`（确认/细化/撤销/首段汉字/引擎词+App字）、
`NativeCompositionFlowTest`（真实引擎属性+重喂菜单+首段汉字消费 1 键）；
PC 流程模拟器只验证底层单段属性探针，不镜像 Android 的字母行细化交互。

## 验收边界

1. 语义改动先写文档并向用户确认；实现和脚本一起修改。
2. selftest、PanelGoldenTest、排序与快照单测通过；真实语料重新生成并确认 RealCorpusTest 无跳过。
   `CandidateSelectionTest` 覆盖原码跨度与同长度异码；`PanelNavigationTest` 仅覆盖只读导航模型，不能代替逐段拼音确认的交互验收；
   `NativeCompositionFlowTest` 在真实 PC 引擎上验证显示 comment 改变不影响扣码及跨界面撤销。
3. 安装后确认实际 IME，检查真实词表加载、diag 的各源与最终行、部分选词及撤销行为。
4. 性能门禁和首次开面板/连续输入验收通过，候选条开合前后不漂移。

不要为通过测试加入另一套手写数据模型。无引擎候选仍要保留字典兜底和六源查询；
单音节行不吞词行；文字大小写去重严格按来源规则处理；读音分档用 token 数，不用 syllables.size。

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
修改 preedit/分组后仍须按 docs/16 重新拉设备并生成真实语料；无设备时应明确记录未验收项。

底层单段过滤探针（不代表新版逐段确认交互）：`panel_probe.py panel 5i5i --initial l` 或 `json … --initial l`，
匹配来源在配额之前约束首音节，不能从已截断的 UI 行中二次筛选。
`InitialDisambiguationTest` 覆盖每个运行时音节的所有输入前缀、窗口外候选召回与交错撤销；
`NativeCompositionFlowTest` 使用实际引擎验证原始全局下标选择及码串还原。

`panel-initial-golden.json` 用同一脚本 API 生成 16 组首码受限快照（k/l/g/h）；
PanelGoldenTest 比较各来源文字、行序及 merged，不能手改预期掩盖差异。

单段过滤 golden 生成命令（不读取用户词库）：

```bash
PYTHONDONTWRITEBYTECODE=1 python3 - <<'PYGOLDEN'
import json, sys
from pathlib import Path
sys.path.insert(0, "tools")
from panel_probe import Data, build_json_payload
data = Data("app/src/main/assets/rime")
cases = {key: ["5", "55", "5i", "5i5i", "5i4a57"] for key in ("k", "l")}
cases.update({key: ["i", "ia", "ia8"] for key in ("g", "h")})
out = {}
for initial, codes in cases.items():
    data.initial = initial
    out[initial] = build_json_payload(data, codes)
Path("app/src/test/resources/panel-initial-golden.json").write_text(
    json.dumps(out, ensure_ascii=False, indent=2) + "\n")
PYGOLDEN
```
