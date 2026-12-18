# 候选面板实现

> 当前多键面板采用**左右解耦确认架构**（左列 `confirmGroups`、右列 `RecommendationLayer` 推荐编排）。完整双层推荐架构请结合 [21 推荐架构总览](21-recommendation-architecture.md) 阅读。

## 数据与入口

`TextInputManager` → `MultiKeyController.refresh` → `TwelveKeySnapshotBuilder` / `MultiKeySnapshotBuilder`（26 键直出走 `DirectPanelSnapshotBuilder`）→ 不可变 `PanelSnapshot` → `CandidateBarBinder` / `CandidatePanelController`。面板只画快照并回调选择，不独立访问引擎。
`CandidateItem.index` 是全局引擎下标，`segment/restCode` 参与 App 候选构造。
条目在快照发布前绑定剩余原码的 `InputCodeSpan`；候选条、推荐、折叠组与右列保留同一跨度，
选字不按显示拼音或左栏标题重新算消费长度。缺失或与当前剩余原码不符的跨度不能选择。
引擎候选优先使用 Native 返回的实际 `start/end`；表情/OpenCC 的 `[加油]` 等说明不是拼音，不能参与扣码。

`PanelModels.kt` 当前实际段标记：
- 普通引擎项：`index >= 0`、`segment = -1`
- 词典单字兜底项：`index = -1`、`segment = 0`
- `SYNTHETIC_SEGMENT = -2`（预留合成段标记；过长编码绝不伪造逐键假词）
- `RECOMMEND_SEGMENT = -3`（左列首项推荐组）
- `INITIAL_LETTER_SEGMENT = -7`（左列字母首拼确认/切换行）
- `INITIAL_CHAR_SEGMENT = -8`（确认态首段常用汉字）
- `CONFIRM_COMBO_SEGMENT = -9`（确认态多音节可组合推荐）

面板关闭时 `groups` 为空；可选性通过 `hasCandidates = barEntries 非空或 groups 非空` 判断。
引擎空时可计算字典段组给候选条兜底，但发布 `groups` 仍遵守面板状态。
固定候选条原料固定前 64 条、横向滚动最多 `PanelTuning.BAR_ITEMS = 48` 项（首屏参考 12 项）；第一待选段单字补位也只取这个窗口，不能受面板窗口外单字影响。
面板最多枚举 600 条。全量快照的前 12 项须与限流快照一致。
首位优先取已绑定跨度覆盖全部剩余原码的候选，匹配候选内部仍沿用引擎（+ 可选端侧神经精排）顺序。
只移动这一项，其余保序，再按文字去重；无完整匹配时保持原首选。
判断用 `InputCodeSpan.code/end`，不用显示拼音、音节数或文字长度，也不能从 64 项窗口外补首选。

## 推荐编排与字表来源

- 常规态经 `RecommendationLayer.normal()` 编排：引擎主序 + 完整匹配置顶 + 缺单字尾补 + 前缀成句保底 + 字典兜底。
- 确认态经 `RecommendationLayer.confirmed()` 编排：Native 全图剪枝原生重算，展开区与常规态共用来源过滤和配额（见 docs/21）。
- 字表来自主词典和 `hakka` 的 `import_tables` 中标准集允许的单字读音；标准音节集（838 个）唯一真源为 `assets/app/hakka_syllables.txt`。

## 单字组与音节

`splitParts` 枚举首段切法。段码是完整音节时只取 exact：`4i → mh/mi/nh/ni`、`ea → da/fa`、`74 → po/so`；只有前缀或 exact 为空才展开。
完整性直接查询原始编码表的键，不从显示解码结果、字符数或同长度推断。
每码位普通上限 16 个音节，丰富键上限 24，备选切法配额减半；段组单字上限 1000（配额集中于 `TwelveKeyTuning` / `PanelTuning`）。
`r` 只允许在无剩余码的词尾，不能成为第一段或中间段简拼。
简拼候选在面板必须具体化，不显示带星号或单字母通配读音。

## 左列确认行（引擎侧保留简拼分支）

非 26 键多键展开面板的左右**彻底分离**：左列只负责把模糊码确认成确切音节/首字母，右列固定显示「当前确认序列的候选」（推荐组），不随左列点选切换。

左列只列**当前待确认码**的组合（`confirmGroups`）：
- **完整音节**：码前缀命中的音节，主序按**消费键长由长到短倒序（4→3→2→1）**（如 `fui fuk` 先列 3 键 `fui/dui`，再列 2 键 `fu/du`），同键长支持在设置「音节推进列同键长音节排序」（`keyboard__left_rail_syllable_sort`）中于全多键方案间统一切换**按常用度（单字词典总权重 `sum_weight` 降序，默认，不关联首位联想词）**或**按字母顺序**；声明了 `initial_only_tokens` 的专属组合声母（如客语 `th`/`nz`/`ng`）严禁由单字母跨键拼入。`5we` 没有任何音节能完整命中，所以只列字母，不灌入只共享首键的音节。
- **字母（首拼单元）**：下一个码键的合法首拼单元，如 `5a → k/l`、`we → th`；`th/ng/nz` 是组合声母，整段显示/确认/过滤（`~th`），严禁拆成 `t/h`。
- 点完整音节 = 确认该音节（消费其实际码跨度）；点字母 = 确认一个简拼段（消费 1 键），左列立即从下一段原码重新列组合；待确认码已到尾时，同一字母行改为可切换的首拼（`b ↔ c` 只改声母，不另消费）。DEL 按操作顺序撤回。

**引擎侧触发**：会话属性 `hkrime_initial` 非空（确认模式）时，librime 保留 `kAbbreviation` 分支并同步剪枝 `g->edges`；JNI 再按已确认序列在 64/600 窗口**截取前**过滤，返回原始全局下标与真实跨度。属性为空时引擎行为完全不变。

**过长编码保护**：当引擎窗口里没有覆盖全部剩余码的候选时，**严禁**伪造逐键假词（`SYNTHETIC_SEGMENT`）；防 preedit 裸码由 `PreeditPresentation.renderReadableCode()` 纯展示承担，候选层由 `injectPrefixSentences()` 注入真实前缀成句保底（单测 `LongCodeSynthTest`）。

**右列候选**：确认序列的引擎词（整串上屏、保留引擎学习）在前；首段汉字由 App 的「音节→字」表补（引擎菜单没有只覆盖首段的单字），只消费首段，剩余已确认段继续。选字走 `CompositionSession`，整词走引擎下标。

## 左列折叠（展示层）

- 仅客语 12 键（`PanelMode.HAKKA_12KEY`）走 `core/twelvekey/HakkaDisplayFold.kt` 的 `foldGroupsForDisplay()`（单测 `PanelDisplayFoldTest`）：多音节词行折进第一个音节的组，组内**本音节单字排在折进来的词之前**（`segment == 0` 优先）；推荐组（`RECOMMEND_SEGMENT`）与单 token 确认行不折叠。
- 26 键直出与非客语多键方案走 1:1 直出，不触发客语 12 键折叠（由 `PipelineBoundaryTest` 强守卫）。
- 推荐组固定在左列首位：默认「全部」模式下严格保持 **词在前、单字在后**（绝不出现「词→单字→词」三明治）；当 Tier-1 全拼已有词（如 `fui fuk` 回复/恢复）时，词区只保留 Tier-1 全拼词并按引擎+神经原序排列，不将 Tier-2 简拼词灌入词区，随后紧接连续单字；仅当 Tier-1 无多字词（纯简拼输入）时展示 Tier-2 简拼词。
- 展开面板底部退格键右侧提供一键 **「单字」筛选开关**（与左列音节确认正交叠加，右侧保持 4 列舒适网格不加密度）：开启后右列瞬间仅展示按字频降序的纯单字；选中单字推进剩余码或关闭面板后自动复位回「全部」模式。
- 确认态单字编排：单音节已覆盖全部剩余码（如 `IB` 点 `zu`、`GBA` 点 `dun`）时，右列直接连续按字频展示全部单字；多音节确认（`exactCount >= 2`）时保持半组合多字词优先，需要找单字可一键点「单字」直达。
- `QuerySyllableChars` 排序：`userdb` 仅保留高置信常用单字（`commit_count >= 2`，最多占前 4 席）置顶，其余单字严格按系统词典烘焙字频降序；单字母声母确认跨音节合并单字时结合通用字频（`generalScore`）排序，避免冷门音节首字按 Unicode 码位乱排。

## 点击、性能与验收

候选条与面板的点击都先校验条目的 `contextKey`，再交给同一个 `chooseTwelveKey`：
`CompositionSession` 记录文字、读音与选择前码，未选完只留在 preedit 并重喂剩余码，全部选完才发放一次性提交许可；DEL 撤回最后一次选择并恢复原码，可逐次重选。
全量构建走后台；`ENGINE_LOCK` 保证与按键互斥。开面板不在主线程同步构建，快照到达后才展示。

修改规则前先更新文档并确认语义；改后运行 `panel_probe.py selftest`、JVM 单测、固化真实语料、装机与性能门禁。基线默认复用，显式刷新流程见 [16](16-librime-coverage-test.md)。诊断读 `<userDataDir>/logs/diag.log`。

## 已选读音与切分边界

扣除已选的 N 个音节前，先在实际输入的词典音节跨度中寻找与候选读音相符的前 N 段。
有相符路径时按该路径扣码；无相符路径（例如输入 `tung`、读音为 `dung`）时，回退到实际输入的最少音节、同音节数最高频切分。不能仅将 reading 重编码后直接删除前缀。
`9aii48i5i73` 选择 `tai` 的「太」必须消耗 `9ai`，剩余 `i48i5i73`，面板包含 `go`。

完整性判定对运行时集合与标准集合的并集做全串可达性检查，标准音节也可参与多段切分，`r` 仅能在末段。同长度不足以证明完整，必须实际匹配编码并覆盖全部码位。
