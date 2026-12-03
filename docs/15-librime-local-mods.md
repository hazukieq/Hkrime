# librime 内置定制与引擎架构

`rime-jni/librime/` 基于 librime 1.17.0 并已**直接合入 `rime-jni` 仓库维护**（脱离上游关联，不再以 `patches/00*.patch` 补丁序列维护）；`librime/deps/` 与 `plugins/librime-octagram` 仍由 `rime-jni/script/setup-deps.sh` 管理。

## 核心内置改造（原 0001~0026 已全部合入并统一精简）

- **统一 `Poet::MakeSentences`（单一职责）**：彻底移除早期手写 POS 规则表（`sentence_pos_prior.h`）、运行时词典解析（`NativeDialectLexicon`）、`smart_fallback` 与 `require_sentence_connections_` 双轨分支。全部音码方案共用唯一 Viterbi/Beam N-best 解码公式（`0.35 * entry->weight + edge_score`、未连通边禁止借用句尾 `rear` 加分、DP 顶点末词多样性限额 `kMaxPerLastWord = 3` 及确定性前缀句）；语言/方言风格与语义精排交由各自 `.gram`、`UserBigramGrammar` 与端侧双语神经精排（`neural_lm.cc`）负责。
- **全音码 `.gram` 自动发现与运行时开关**：按 `<schema_id>-zh-<script>.gram` → `<schema_id>.gram` → `zh-<script>.gram` → `zh-hans.gram` 自动绑定隔离，并支持运行时 `hkrime_grammar_off` 开关免重部署切换。
- **Host C++ 真实回归套件**：`multischema_engine_test`（真实部署 `rime_ice` 26/9 键 + `hakka` 12/26 键）、`sentence_quality_test`、`octagram_evidence_test`、`onct_decoder_test`、`user_db_value_test`。

## 历史特性索引（均已直接合并至 `rime-jni/librime/src/`）

| 内容 | 位置 | 当前行为 |
|---|---|---|
| 0001 性能 | `patches/0001-12key-abbrev-perf.patch` | Table::Query 预算/桶配额、分支选择；简拼跳过用户词典 DFS，限制句子装配 |
| 0002 方案扫描守卫 | `patches/0002-switcher-empty-dir-guard.patch` | 空目录返回，文件系统异常不穿出 JNI |
| 0003 路径覆盖 | `patches/0003-table-query-full-path-fallback.patch` | 终点桶放宽、简拼预算按需增加、完整路径补查（限制在三音节索引深度内） |
| 0006 确认态简拼 | `patches/0006-confirm-abbrev-paths.patch` | `hkrime_initial` 非空时保留简拼分支 |
| 0007 原生学习 | `patches/0007-12key-native-userdb-and-primitives.patch` | 12 键用户词库直写、单音节查字与 26 键简拼优化 |
| 0008 OpenCC 缓存 | `patches/0008-opencc-process-cache.patch` | 进程级 OpenCC 转换器缓存，消除切方案首键重建开销 |
| 0009 单码简拼 | `patches/0009-single-key-keep-abbrev.patch` | 单码输入保留简拼分支，避免单字母精确音节剪空同键常用字 |
| 0010 精确注释 | `patches/0010-preserve-exact-candidate-comments.patch` | 引擎侧完整保留码表与声调方案候选注释 |
| 0011 多键 Prism | `patches/0011-native-multikey-token-prism.patch` | 原生多键 token prism 切分与确认态选词 |
| 0012 长句与马尔可夫 | `patches/0012-12key-long-sentence-and-markov-bigram.patch` | 12 键完整路径长句解码（≤20 音节/64 键）+ 动态用户/方言 Bigram Grammar（与静态 `.gram` 双层叠加） |
| 0013 Bigram 计数查询 | `patches/0013-bigram-transition-count-query.patch` | 暴露 `QueryBigramCount` / `query_bigram_count`，支持相邻短词满 2 次自动升格整词 |
| 0014 声明式语音与方案 | `patches/0014-phonology-spec-and-initial-only-tokens.patch` | phonology 规格与声母约束、ONCT 解码器、移动 v2 方案编译与全局候选增强选项 |
| 0015 完整路径可达性 | `patches/0015-full-path-reachability-pruning.patch` | 0003 补查前计算到末尾的最少音节数，仅跳过三音节索引深度内无法到达终点的子树，保留原遍历顺序与预算 |
| 0016 ONCT 槽状态与复用 | `patches/0016-onct-slots-mixed-input-and-cache.patch` | 按字符与 O/N/C/T 槽分开状态，保留真实键边界；完整/简拼混合图、原排序优先的惰性补充层与会话前缀缓存 |
| 0017 学习权重下溢 | `patches/0017-userdb-decay-underflow.patch` | 保留合法极小/下溢为零的学习权重，拒绝溢出与非数值，避免跳过用户词及首键异常日志风暴 |
| 0018 运行时音位选项 | `patches/0018-onct-runtime-options-slot-filter-and-spans.patch` | 模糊音/纠错与自定义槽规则、真实音节跨度、前缀造句记录 |
| 0019 造句连接证据 | `patches/0019-sentence-transition-evidence.patch` | 声明式语法方案按相邻词检查连接，句尾频率不证明连接；不支持的路径在 beam 截断前剔除，有支持的单字成分允许记入前缀 |
| 0020 确认态图剪枝 | `patches/0020-prune-edges-on-confirm.patch` | 确认态建图剪枝同步裁剪 `g->edges`，让 `Poet::MakeSentences` + `.gram` 针对已确认确切音节原生重算整句 |
| 0021 双拼与码表编译 | `patches/0021-v2-double-pinyin-and-table-display-xlit.patch` | v2 声明式 `double_pinyin:` 范式编译（含零声母/声韵拼合律 preedit 展开与部署期 prism 编译）及 `table/display_xlit` |
| 0022 26 键首音节剪枝 | `patches/0022-native-first-syllable-graph-pruning-and-options.patch` | 26 键音码原生首音节建图剪枝（`hkrime_first_syllable`）与首音节候选音节导出（`hkrime_first_syllable_options`） |
| 0023 26 键与多键自动区分 | `patches/0023-runtime-multikey-direct-schema-unification.patch` | 运行时按 `token_atoms` 自动区分 26 键与非 26 键多键（多键禁拆复合声母、26 键放行首字母简拼及原生组句） |
| 0024 长句前缀最佳句 | `patches/0024-deterministic-prefix-sentences.patch` | 直接从 `Poet::MakeSentences` DP 状态表确定性萃取最多 2 条洁净多词边界前缀句，不依赖 App 历史缓存 |
| 0025 全多键长句性能 | `patches/0025-multikey-sentence-perf-and-wordgraph-cache.patch` | 全非 26 键多键音码通用优化（`!token_atoms.empty()` 跳过简拼边造句、造句紧预算查询、无 `.gram` 单路径 DP、增量 `word_graph_cache_` 缓存与长串内存用户词库查询），41 键长句延迟压至 O(1) |
| 0026 全音码双 `.gram` 与引擎加固 | `patches/0026-universal-phonetic-grammar-and-runtime-toggle.patch` | 全音码 `.gram` 自动发现与隔离（方言专属 `.gram` 与通用 `zh-hans.gram` 分离）、运行时 `hkrime_grammar_off` 开关、通用平滑模式 `0.35 * entry->weight + edge_score` + 保留 N-best 整句、DP 顶点末词多样性限额（`kMaxPerLastWord = 3`）及 `word_graph_cache_` 退格越界边界过滤；配套真数据多方案回归套件 `multischema_engine_test` |
| Octagram 完整词查询 | `patches/octagram/0001-complete-word-transition-evidence.patch` | 可选完整左右词查询，严格最短搭配长度；禁止借用邻词片段或双单字特例作为整句支持 |
| glog | CMake 与 JNI setup | ENABLE_LOGGING=ON，日志写 userDataDir/logs；部署汇总本次增量 |

补丁 0001 的基准为每 end 桶 48、总展开 12000；当前 0003 检测简拼后桶/展开预算各乘 8，
终点桶额外放宽。完整路径补查不以终点桶为空为前提，按当前路径上限精确 QueryPhrases 补候选。
这套预算直接决定能否枚举到词条，查缺词时必须检查实际 table.cc 与补丁一致性。
具体上限应以源码和补丁同步修改，不从过时执行报告复用数值。

0019 在声明式 `lexicon/grammar` 下默认启用 `grammar/require_sentence_connections`
与 `grammar/require_full_word`，最短搭配为 3 字。造句只查询相邻的两个词，逐边要求非句尾
分数高于配置的 `non_collocation_penalty`；不能把末词的 `$` 频率当作前后文证据。
无支持的整句不再强留 #0；此时从本次词图取最长的、有至少两个词且逐边支持的前缀，
其 end 保持真实原码边界，不消费后续码。此回退不依赖逐键历史，部分选词后退格/整体重喂也能恢复。
词典词、用户词及部分选词路径照常保留。未启用连接门槛的传统方案
保留其兜底行为。Octagram 每侧查询仍受 `collocation_max_length - 1` 的窗口限制。
连接证据不等于完整语义理解；稀疏客语语料可能只能给出可选择的前半句。

插件补丁先应用于独立的 `rime-jni/plugins/librime-octagram`，再同步至实际构建的
`librime/plugins/librime-octagram`；`setup-deps.sh` 在复制前检查并应用此补丁。
`sentence_quality_test` 覆盖两词/句尾误判、断尾、beam 与配置门槛；
`octagram_evidence_test` 验证完整左右词、短搭配特例与句尾分离。

0015 不缩减简拼预算、不关闭完整路径补查或造句。反向可达性只影响补查 DFS，
BFS、TailIndex 及有效路径的顺序不变。`host-test/long_input_bench DATA_DIR MENU_OUTPUT`
逐键测量 64/600 窗口，并导出文字、注释、全局下标、原生跨度和原始读音用于构建前后逐项比较；
它不选词、不提交，不能替代完整词典覆盖或 Android 按键验收。

0016 的 trie 边同时区分字符与音位槽，避免同字符在声母/韵尾等不同角色间合并。
声母专用 token 不会进入韵尾；`r` 后缀仅可处于输入末尾。别名、模糊音和纠错扩展复制源槽后再追加，
避免 vector 扩容使源引用失效。每条图边保存 O/N/C/T 槽的实际按键终点，未输入的槽保持未知；
`th` 单键与 `t+h` 两键具有不同跨度。当前 JNI 的选词扣码仍使用候选实际 start/end，未将槽边界暴露给 App。

`phonology/abbrev/enabled` 开启时，ONCT 可保留与完整音节解释重叠的合法简拼路径。
运行时先使用原有优先拼写图，保留其学习词、单字和组句顺序；首层覆盖全码时，耗尽后才惰性查询完整混合图，
并按原生候选去重。已确认读音直接使用混合图。图路径存在不代表词条一定进入 64/600 窗口，
完整候选覆盖仍受字典预算、排序与窗口限制。客语当前 `tones: none`，没有改变为带调输入。

每个 ScriptTranslator 持有独立输入缓存：追加仅遍历新增后缀，退格/细化截断至共同前缀，
同输入不再遍历 trie；超过 64 token 回退正常无缓存解码，不截断输入。重建解码器会使旧缓存失效。
`onct_decoder_test` 校验槽、声母约束、后缀、别名/模糊/纠错、可选调与缓存边界；
`onct_audit DATA_DIR` 从真实词典和用户词库读音检查全拼/简拼/混合图路径，并逐项比较缓存与无缓存图。
审计结果属于路径覆盖，不可当作候选或首选覆盖。

0017 修复真实用户词库中 `d=3.26953e-319` 等衰减权重的解析。
`std::stod` 对 subnormal 返回 ERANGE 并抛异常，原逻辑因此跳过整条用户词，首次构建内存索引时大量写错误日志。
现在保留有限的 subnormal 与下溢到零的值，commits/tick 不受影响；溢出、NaN、Infinity 与非法字符串仍拒绝。
只修复读入，不改写固化数据库或导出词库。`user_db_value_test` 覆盖正常、上限、极小值与非法值。

简拼会扩大音节图分支，完全放开预算可能增加按键延迟；补丁修改必须同时评价覆盖与耗时。
候选缺失的定位顺序是 App → 本地补丁 → 数据与部署 → 上游逻辑。

## 按需诊断补丁

`0004-librime-debug-probes.patch` 和 `0005-rime-jni-debug-probes.patch` 默认不应用。
0004 作用于 librime，提供 ProbeDictEntry/ProbeSyllable 与 Session::engine；
0005 作用于 rime-jni，提供相应 probe_dict/probe_syllable JNI 入口。
二者应用后必须重建库，并同步需要调用它们的 Java 声明；单独加入补丁不等于 App 已有触发入口。
当前生产 App 不包含 CandidateProbe 文件请求协议，不能直接靠写请求文件调用这些探针。

```bash
git -C librime am ../patches/0004-librime-debug-probes.patch
git am patches/0005-rime-jni-debug-probes.patch
```

仅在补丁尚未应用且适用于当前树时执行，诊断完成移除诊断改动并重新验证生产符号契约。

## 现成 PC 诊断

在 `rime-jni/host-test` 使用真实数据运行：

```bash
./run-host-test.sh --probe 5i4a57i
./run-host-test.sh --dump 547
./run-host-test.sh --queryd "li nak si"
./run-host-test.sh --syll 5i4a57i
./run-host-test.sh --prism w
./run-host-test.sh --probe 5i4ii8i9934i54iei9 --select 1
```

查表回答条目是否存在；syll/prism 回答路径是否存在；逐键 feed 与枚举回答翻译器是否给出。
全量覆盖与对照测试见 [16](16-librime-coverage-test.md)。
部署判断使用 `hkrime-deploy.log` 中实际源文件、REBUILT 项以及本次 glog 的
collecting entries / dropping entry / invalid syllable 等输出，不能从 UI 没候选倒推建表失败。
