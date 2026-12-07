# 十二键输入流程

## 处理阶段

1. 主题发送 12 键码，Rime 在 ENGINE_LOCK 内处理并更新上下文。
2. TextInputManager 先处理 commit buffer，再更新 composition，通知统一候选刷新入口。
3. `MultiKeyController`（`core/multikey/`）在后台读取 local 状态、命中缓存或构建快照，Main 线程发布。
4. 候选条、面板与输入法 preedit 消费同一份快照；旧 generation 结果被丢弃。
5. 点击按候选的 index/segment 分发，保留全局引擎下标并更新本地学习。

## 状态与上屏

`CompositionSession` 保存剩余码、选择日志（文字/读音/选择前原码/实际消费码/来源）
与一次性提交许可；引擎自身仍可能保存已选未提交的前缀（`getCompositionPrefix`）。
两者与引擎输入共同构成当前组合。

候选条、展开面板、空格与回车都走同一个 `chooseTwelveKey`：先用快照 contextKey 排除过期点击，
再由 `CandidateSelection.consumedEnd` 校验条目绑定的 `InputCodeSpan`，然后记入选择日志。
原码边界在快照构建时由 `CandidateInputBoundary` 计算，绑定剩余原码及原始读音；
点击不再解析显示 comment 或 preedit。未选完时清组合并重喂剩余码，已选文字只留在 preedit；
不能按显示拼音长度扣码，不能按候选读音重新编码后做字符串前缀匹配。
全部码位消耗后状态机才发放一次提交许可，`commitThrough` 写入编辑器成功后才清空日志。
`express_editor` 可能在候选 end 等于输入长度时自动提交，因此部分选择不能直接调 select_candidate；
引擎意外 commit 由 `consumeTwelveKeyEngineCommit` 拦截并恢复待选码。
DEL 在任意界面撤回最后一次选择并恢复该次选择前的完整原码，可逐次回退重选。
切换输入框或退出取消未完成组合；回车只选择一次首候选。
嵌入式 preedit（`InlineModeType`：`INLINE_PREVIEW` 首选词 / `INLINE_COMPOSITION` 拼音 / `INLINE_NONE` 不显示，已移除 `INLINE_INPUT`）现已支持全方案（含 12 键与笔画）；仅在 `INLINE_NONE` 时不向宿主写入 composing 文本。

## 候选与学习

候选条与面板候选按引擎原生顺序（+ 可选端侧 `NeuralLmReranker`）生成；常规态 App 侧不再维护独立的 `SelectionMemory` / `PhraseMemory` / `SegmentMemory`，用户造词、邻字转移与常用词频率统一归属 librime 原生 `userdb`、`UserBigramGrammar`（`*.bigram.tsv`）与端侧神经精排 Continuous Cache（`userdb/neural_cache.bin`），详见 [21](21-recommendation-architecture.md)。

固定候选条从前 64 条引擎窗口产生最多 `PanelTuning.BAR_ITEMS = 48` 项（首屏参考 12 项，支持横向滚动）；展开面板最多枚举 600 项，采用左右解耦架构（左列确认行 + 右列 `RecommendationLayer` 推荐编排）。
面板关闭时 groups 为空，判断可选项必须用 hasCandidates。引擎空时先用字典段组兜底，
字典也空才显示原字母。fallback/空快照不写入缓存。

## 必须维持的不变量

- 快照不可变，候选条/预览/面板同源；打开面板不改变候选条前 12 项顺序。
- 部分选择不上屏、退格整段撤回，最终提交不得重复或遗漏前缀。
- 面板左列只列当前待确认码的合法音节与首拼单元；悬浮 preedit 中已确认音节带下划线。
- 全量枚举和分组不加入主线程热路径，session 访问共用 ENGINE_LOCK。
- 改规则同步脚本、真实语料测试和文档，再做真机与性能验证。

代码定位见 [01](01-architecture.md)，preedit 细节见 [14](14-preedit.md)，
面板规则见 [17](17-candidate-panel.md)，验证见 [16](16-librime-coverage-test.md)。

左栏字母行与音节组同列，逐段确认拼音：字母确认/细化首拼，普通音节行确认完整音节；
CompositionSession 记录确认段及原码跨度，推进待确认尾码但保留整串原码用于选字校验。
非空 `hkrime_initial` 让引擎保留简拼分支（0006），JNI 在窗口前过滤；首段汉字由 App 字表补。
确认拼音不获得提交许可，DEL 按操作顺序撤销。
