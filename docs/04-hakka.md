# 客家话方案与数据

## 方案

`assets/rime/default.yaml` 的 `schema_list` 默认启用两套 v2 声明式方案（源码位于 `assets/rime/schemas/`）：

| ID | 名称 | 用途 |
|---|---|---|
| `hakka` | 客语拼音 | 统一客语方案，支持 12 键 / 26 键与物理键盘自由切换 |
| `rime_ice` | 雾凇拼音 | 普通话拼音方案，支持 26 键 / 9 键与物理键盘自由切换 |

运行时可以在用户目录添加并启用其它 v2 声明式方案；所有方案的 `translator/spelling_hints`、`always_show_comments` 等能力均由引擎内置的 v2 方案编译器（`schema_compiler.h`）自动编译生成，不再使用遗留 `*.custom.yaml` patch。

## 客语 v2 声明式编码

`assets/rime/schemas/hakka.schema.yaml` 采用 v2 声明式规范（`keyboard:` + `phonology:` + `lexicon:`），直接将按键语义音素集（`atoms`）送入 ONCT 音位槽解码器与 prism 切分，不手写旧式 `speller`/`translator` 或 `xlit`/`xform` hack：

- 音系字母表严格限定为客语实际字母表 `abcdefghijklmnopqrstuvz`（不含 `w/x/y`）；
- 简拼覆盖客语 20 个标准声母（3 个双字母 `th/nz/ng` + 17 个单字母 `b c d f g h j k l m n p q s t v z`，`r` 为末段儿化后缀）；
- `lexicon:` 配置 `max_homophones: 24`，全拼长句由完整音节子图组句（最长 20 音节 / 64 键），并由内置 KenLM 语法模型（`assets/rime/models/hakka.klm` / `zh-hans.klm`，亦兼容 `.gram` 自动发现）与动态 `UserBigramGrammar`（`hakka.bigram.tsv`，满 2 次自动升格整词进 `hakka.userdb`）引导排序；
- `custom_phrase` 通过 tabledb 提供自定义编码短语；`ywz`、`emoji` 开关对应 OpenCC 扩展。

## 词典

`assets/rime/dicts/hakka.dict.yaml` 是主词典（`w` 韵母已全部并入 `u`，不再区分 `cw/zw` 与 `cu/zu`），扩展词表（如 `hakka_zon.dict.yaml`、`cn_dicts/rime_ice_words.dict.yaml`）按其 `import_tables` 递归读取。
标准音节集（838 个）唯一真源位于 `assets/app/hakka_syllables.txt`；App 运行时单字表仅并入主词典与 `import_tables` 中属于标准集的合法音节。

添加词条：在实际使用的词典或 import 表写 `文字<TAB>音节序列<TAB>可选权重`，确认音节合法，再静态校验、同步设备、部署并重启输入法加载 App 索引。
不要预置个人 userdb；用户造词与频率学习完全归属 librime 原生 `userdb`、`UserBigramGrammar` 与端侧神经精排 Continuous Cache。userdb sync 导出仅用于测试语料，不作为运行时面板的额外数据源。

音节约束见 [18](18-syllables.md)，部署见 [07](07-opencc-and-rime-data.md)。
