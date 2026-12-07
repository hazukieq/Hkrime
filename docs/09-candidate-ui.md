# 候选界面与交互

## 候选条

候选条通过 `CandidateBarBinder` 绑定 `PanelSnapshot.barEntries`，横向滚动最多显示 `PanelTuning.BAR_ITEMS = 48` 项（首屏参考 12 项）。
候选条使用前 64 条引擎窗口排序；面板开关不能改变前 12 项及预览首选。
更多候选与左列确认导航通过展开面板查看。

点选始终携带 `CandidateItem` 的引擎全局 `index`，不能用显示位置直接选引擎项。
空格使用当前快照首选，保持与候选条和悬浮 preedit 一致。嵌入式 preedit（`InlineModeType`：`INLINE_PREVIEW` 首选词 / `INLINE_COMPOSITION` 拼音 / `INLINE_NONE` 不显示）适用于全部方案（含 12 键与笔画）。
12 键长按删除候选被禁用，不能声称已支持安全删除全局候选。

## 展开面板

`CandidatePanelController` 控制开合与快照提交；左列 `CandidateGroupAdapter` 显示确认行（具体音节与首拼单元），
右侧 `CandidatePanelAdapter`/`FlowLayoutManager` 显示对应候选网格，按实际布局左对齐。
面板右下退格走与键盘相同的输入链路；连续选词后剩余码继续呈现，保持面板刷新状态。

左列推荐组固定在前；右列推荐由 `RecommendationLayer` 编排（最多 30 词 + 10 单字）。面板不因候选条首选变化自动滚动定位。

## 点击行为

| 候选 | 行为 |
|---|---|
| 引擎候选（`index ≥ 0`） | 同一 `chooseTwelveKey`：证实在当前码串的消费边界；未选完暂存并重喂剩余码 |
| App 字典单字 / 确认态首段字 / 组合推荐 | 由 `CompositionSession` 记日志，部分选择只留 preedit，全选完才提交 |
| 无候选原文兜底 | 清组合并提交本地字母，不记入学习词库 |

未选完时字停留在 preedit；部分选择的退格按选择日志整段撤回并恢复原码。
非 12 键方案复用面板视图，候选仍来自该方案的引擎顺序。
规则与配额见 [17](17-candidate-panel.md)，输入状态见 [10](10-twelve-key-input-design.md)。
