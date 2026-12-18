# 方案与词典编写指南

本指南介绍如何添加词条、编写 `schemas/<id>.toml` 输入方案与 `dicts/*.tsv` 词典，以及词典分层权重、语言模型加载与全部支持的参数说明。

---

## 一、文件分工

- **词典（`dicts/*.tsv`）**：纯文本词条表，每行记录 `词条<Tab>读音/编码[<Tab>词频]`。
- **方案（`schemas/*.toml`）**：声明方案元数据、键盘适配、音系/双拼/码表规则及词典与语言模型。
- **自定义短语（`dicts/custom_phrase.tsv`）**：固定短语或快捷编码，匹配时优先置顶。
- **语言模型（`models/*.klm`、`models/hkrime_bilingual_lm.bin`）**：可选的 KenLM 统计语法模型与端侧神经精排模型。

---

## 二、添加词条

### 方法 A：添加常用短语 / 邮箱 / 固定句

打开 **设置 → 键盘 → 管理自定义短语** 直接增删改并自动生效；也可手动编辑 `/sdcard/hkrime/dicts/custom_phrase.tsv`（Linux 桌面为 `~/.config/ibus/hkrime/dicts/custom_phrase.tsv`），每行按 `文字<Tab>编码<Tab>权重` 填写：

```text
我的邮箱@example.com	yx	100
高峰客家话	gfkh	100
```

权重越大越靠前，手动保存后点击 **「部署」** 生效。

### 方法 B：向词典批量加词

打开对应 `.tsv` 词典（如 `dicts/hakka_words.tsv` 或 `dicts/cn_dicts/words.tsv`），按 `词条<Tab>读音[<Tab>词频]` 追加：

```text
食朝	sit zau	500
转屋家	zon vuk ga	800
```

音节之间用英文空格分隔，词频列可省略。保存后点击 **「部署」**，引擎自动增量重建 `build/*.hkdict`。

> [!NOTE]
> 多音读法直接分行写入不同读音即可；日常手动拼出并选中的新词会自动记录到 `userdb/<id>.hkudb`。

---

## 三、方案结构与键盘适配

每个方案文件（`schemas/<id>.toml`）由 **3 个区块**构成：

```toml
[schema]        # 方案 ID、名称、底字简繁、范式（phonology / double_pinyin / table）与适配键盘
[phonology]     # 核心范式区块（[phonology] / [double_pinyin] / [table] 三选一）
[lexicon]       # TSV 词典来源、用户词库、整句开关与模型配置
```

### 一语言一方案与物理键盘适配

在 `[schema]` 的 `layouts` 中列出方案支持的键盘类型，即可在同一方案内无缝切换：

```toml
[schema]
id = "hakka"
name = "高峰客语"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]
default_layout = "hakka_12key"
```

- **移动端触屏**：`layouts` 首项为默认键盘类型；可选填 `default_layout` 指定具体布局 ID（如 `hakka_12key`、`stroke_9key`）。
- **外设与 Linux 桌面（IBus）**：
  - 包含 `physic`、`qwerty`、`wubi`、`bopomofo`、`english` 任一项时，直接支持物理键盘；
  - 仅声明非 26 键（如 `9key`、`12key`、`number`）的音码方案，在桌面端会被强制禁用；
  - 仅声明非 26 键但属于 `table` 码表且键位为可打印 ASCII 字符（如笔画 `hspnz`）的方案，在桌面端标注为「勉强可用」并允许通过物理键映射输入。
- 模糊音与手误纠错直接在 **设置 → 语音与纠错** 中按需勾选，无需改写方案文件。

---

## 四、`[lexicon].sources` 词典分层与权重配比

`[lexicon].sources` 支持两种写法，可自由混用：

```toml
[lexicon]
sources = [
  "my_base.tsv",                                              # 简写：等价于 tier = "core"，使用默认 mix
  { file = "hakka_chars.tsv", tier = "core", mix = 0.50 },    # 完整对象：显式指定分层与混合权重
  { file = "hakka_words.tsv", tier = "dialect", mix = 0.32 },
  { file = "cn_dicts/words.tsv", tier = "ext", mix = 0.18 },
]
```

### 1. 路径查找规则

- `file` 为相对于 `dicts/` 目录的路径（支持子目录，如 `cn_dicts/words.tsv`）。
- 引擎按 **用户目录优先、共享目录兜底** 的顺序查找（Android 为 `/sdcard/hkrime/dicts/`，Linux 桌面为 `~/.config/ibus/hkrime/dicts/`）。
- 找不到的词典文件会记录告警并跳过，不会导致整套部署中断；若所有来源均为空，则部署失败。

### 2. 三类分层（`tier`）与默认值

| `tier` 取值 | 适用词库 | 省略词频列时的默认词频 | 未指定 `mix` 时的默认权重 |
|---|---|---|---|
| `"core"` | 核心单字表、基础常用词表（默认） | `10` | `0.55` |
| `"dialect"` | 方言专有词、领域核心词表 | `10` | `0.30` |
| `"ext"` | 通用大词库、补充扩展词表 | `2` | `0.15` |

### 3. 多源概率融合原理（Linear Opinion Pool）

不同来源词典的词频量级往往相差很大（例如通用词库词频动辄百万，自建方言词表只有几百）。为避免大词库直接淹没小词库，编译 `.hkdict` 时执行两步归一化：

1. **单文件内部平滑归一化**：对每个词典文件 `s` 独立计算词条概率
   `P_s(词, 读音) = (词频 + 0.5) / (该文件总词频 + 0.5 × 该文件词条数)`。
2. **跨文件按 `mix` 加权融合**：将所有非空来源的 `mix` 按总和归一化为权重 `w_s`（因此 `mix` 只需填写相对比例，不强制总和严格等于 `1.0`），最终概率为 `P = Σ w_s × P_s`。
   - 同一词条 + 读音同时出现在多个词典文件时，概率以 `LogSumExp` 叠加，越被多库共同收录越靠前；
   - 同一词典文件内的重复行保留较高概率的一条。

> [!TIP]
> 调优建议：单字基础表通常放 `core`（`mix` 约 `0.45~0.55`），方言/专有词放 `dialect`（约 `0.30~0.35`），通用百科大词库放 `ext`（约 `0.15~0.25`）。

### 4. 音系过滤与指纹增量编译

- **音节合法性校验**：音码方案编译 `.hkdict` 时，会依据 `[phonology]` 的声母、韵母、韵尾与成音节辅音规则校验每一条词的读音，不符合方案音系的词条自动过滤。
- **零拷贝增量重建**：引擎对「音系配置 + `sources` 列表（含 `tier`/`mix`）+ 各 `.tsv` 文件内容」计算 64 位指纹并写入 `build/<id>.hkdict`。下次部署若指纹未变则直接 `mmap` 复用，改动任意词典或 `mix` 配比后自动增量重建。

---

## 五、语言模型与端侧神经精排加载

整句解码支持 **KenLM 统计语法模型** 与 **端侧 INT8 GRU 神经精排模型** 两层协同，均存放于数据目录下的 `models/`：

- **Android**：`/sdcard/hkrime/models/`
- **Linux 桌面（IBus）**：`~/.config/ibus/hkrime/models/`

### 1. KenLM 统计语法模型（`grammar_models`）

在 `[lexicon]` 中通过 `grammar_models` 声明 `.klm` 文件名列表：

```toml
[lexicon]
grammar_models = ["zh-hans.klm", "hakka.klm"]
```

- **顺序含义**：最多同时挂载 2 个模型——**第 1 个为基础通用模型（base）**，**第 2 个为方言/领域模型（domain）**。单语方案只写 1 个即可（如 `["zh-hans.klm"]`）。
- **按需加载与自动降级**：模型使用 `LAZY mmap` 按需映射，启动快、内存占用低；若 `models/` 下未安装对应 `.klm` 文件，引擎自动跳过并降级为纯词典 + 用户词库解码，不影响正常打字。
- **双拼继承**：`[double_pinyin]` 方案若未单独设置 `grammar_models` 或 `neural_lang_id`，会自动继承 `base_phonology` 所指向音码方案的对应配置。
- **运行时开关**：可在设置中随时关闭「整句语法模型」，或对双模型方言方案开启「使用普通话底座」（临时停用第 2 个领域模型）。

### 2. 端侧神经精排模型（`hkrime_bilingual_lm.bin`）

- **自动热加载**：引擎部署时会自动探测 `models/hkrime_bilingual_lm.bin`，**无需在方案 `.toml` 中写路径**；不存在时零开销自动降级。
- **多语言分桶（`neural_lang_id`）**：在 `[lexicon]` 中用 `neural_lang_id` 区分不同语言/方言的学习分桶：
  - `0`（默认）：普通话 / 通用中文；
  - `1`：方言 / 客语；
  - 支持 `0~255` 整数，为自定义方言方案隔离独立的神经学习记忆。
- **在线自适应与隐私隔离**：个人在线偏移权重与上下文纠错缓存持久化在 `userdb/neural_cache.bin`。仅当方案开启整句（`sentence = true`）且允许神经精排时启用；切换至隐私/无痕模式时暂停读取与写入，不留痕迹。

---

## 六、方案全部支持参数一览表

以下表格覆盖引擎与前端解析的全部 TOML 参数（未列出的自定义键会被忽略）。

### 1. `[schema]` 基础元数据与键盘适配

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `id` | `string`（**必填**） | 方案唯一标识，须与文件名 `schemas/<id>.toml` 一致 |
| `name` | `string`（默认 `id`） | 方案显示名称 |
| `version` | `string`（默认 `"1.0"`） | 方案版本号，展示在方案列表与详情页 |
| `author` | `string[]`（可选） | 作者列表，展示在方案详情页 |
| `description` | `string`（可选） | 方案简介，展示在方案详情页 |
| `script` | `"hans"` / `"hant"`（默认 `"hans"`） | 词库底字简繁标识 |
| `paradigm` | `"phonology"` / `"double_pinyin"` / `"table"`（默认 `"phonology"`） | 解码范式：音码、双拼或形码码表 |
| `layouts` | `string[]`（可选） | 兼容键盘类型列表，首项为默认触屏布局；常用值：`12key`、`9key`、`qwerty`、`wubi`、`stroke`、`bopomofo`、`english`、`physic` |
| `default_layout` | `string`（可选，Android） | 指定移动端默认加载的具体布局 ID（如 `hakka_12key`、`stroke_9key`） |

### 2. `[phonology]` 音码音系规则

仅当 `paradigm = "phonology"` 时配置，引擎会自动据此推导可输入字母表、切分音节并校验词典。

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `multigraph_initials` | `string[]`（默认 `[]`） | 多字母组合声母（如 `["zh", "ch", "sh"]` 或 `["th", "nz", "ng"]`），切分与侧边栏保持整体不拆分 |
| `initial_only_tokens` | `string[]`（默认 `[]`） | 仅可作声母、不可单独成音节的组合单元（多键面板与简拼判定使用） |
| `single_initials` | `string[]`（默认 `[]`） | 单字母声母列表 |
| `zero_vowels` | `string[]`（默认 `[]`） | 允许零声母开头的元音字母列表（如 `["a", "e", "o"]`） |
| `vowels` | `string[]`（默认 `[]`） | 韵母/元音组成字母全集（用于校验词典音节合法性） |
| `syllabic_consonants` | `string[]`（默认 `[]`） | 可独立成音节的辅音（如客语 `["m", "ng"]`） |
| `codas` | `string[]`（默认 `[]`） | 合法韵尾列表（如 `["n", "ng"]` 或客语 `["m", "n", "ng", "p", "t", "k"]`） |
| `suffix_only` | `string[]`（默认 `[]`） | 仅允许出现在末尾的后缀音节（如儿化 `["r"]`），不参与首/中段简拼 |
| `delimiter` | `string`（默认 `"'"`） | 手动音节分隔符（取首字符） |
| `abbrev_mode` | `"initial"` / `"none"`（默认 `"initial"`） | 简拼模式：`"initial"` 开启声母简拼，`"none"` 仅允许全拼 |
| `abbrev_include_zero_vowels` | `bool`（引擎默认 `true`，建议显式填写） | 是否允许零声母元音单字母作为简拼（普通话通常 `true`，客语通常 `false`） |
| `ignore_unused_alpha` | `bool`（默认 `true`） | 编码中按键若不在音系字母表内（如客语里的 `w/x/y`），是否吸收忽略而非中断上屏 |

### 3. `[double_pinyin]` 双拼规则

仅当 `paradigm = "double_pinyin"` 时配置，字母表自动设为 `a~z`（若映射表含 `;` 则自动加入 `;`）。

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `base_phonology` | `string`（可选） | 复用指定音码方案的词典（`.hkdict`）、`grammar_models` 与 `neural_lang_id`（如 `"rime_ice"`） |
| `zero_initial_rule` | `"repeat_or_o"` / `"self"` / `"o"`（默认 `"repeat_or_o"`） | 零声母规则：`"self"` 首字母引导（小鹤/自然码）、`"o"` 固定 `o` 引导（微软/搜狗）、`"repeat_or_o"` 两者兼认 |
| `[double_pinyin.initials]` | 键值表（`"声母" = "键"`） | 多字母声母到单键的映射（如 `"zh" = "v"`、`"ch" = "i"`、`"sh" = "u"`） |
| `[double_pinyin.finals]` | 键值表（`"韵母" = "键"`） | 韵母到单键的映射（如 `"iu" = "q"`、`"ang" = "h"`、`"ing" = "k"`） |

### 4. `[table]` 码表 / 形码规则

仅当 `paradigm = "table"` 时配置。

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `alphabet` | `string`（**必填**） | 允许输入的编码字符集（五笔为 `"abcdefghijklmnopqrstuvwxy"`，笔画为 `"hspnz"`） |
| `max_code_length` | `int`（默认 `0`） | 最大码长；`0` 表示不限，大于 `0` 时满码再击下一键自动顶屏 |
| `auto_select` | `bool`（默认 `false`） | 满码且仅唯一匹配时是否自动上屏（顶功） |
| `completion` | `bool`（默认 `true`） | 是否显示更长编码的补全候选 |
| `ignore_unused_alpha` | `bool`（默认 `true`） | 不在 `alphabet` 中的小写字母是否吸收忽略（如五笔的 `z` 键） |
| `display_map` | 键值表（`"码" = "显示串"`） | 预编辑编码展示映射（如笔画 `{ "h" = "一", "s" = "丨", "p" = "丿", "n" = "丶", "z" = "乙" }`） |
| `rail_mode` | `"completion"` / `"component"` / `"auto"`（可选，Android） | 移动端展开面板左列导航模式：按补全后缀、按字根部首或自动推导 |

### 5. `[lexicon]` 词库与模型配置

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `sources` | `(string \| { file, tier?, mix? })[]`（**必填**） | `.tsv` 词典来源列表；双拼若设置了 `base_phonology` 可共享基础方案编译产物 |
| `user_dict` | `bool`（音码/双拼默认 `true`，码表默认 `false`） | 是否启用个人动态词频与造词库（`userdb/<id>.hkudb`） |
| `sentence` | `bool`（音码/双拼默认 `true`，码表默认 `false`） | 是否启用整句维特比解码（码表方案设为 `false`） |
| `grammar_models` | `string[]`（默认 `[]`） | `models/` 下的 KenLM `.klm` 文件名列表，最多 2 个：`[基础模型, 领域模型]` |
| `neural_lang_id` | `int`（`0~255`，默认 `0`） | 端侧神经模型分桶 ID：`0` 普通话/通用，`1` 方言/客语 |

---

## 七、方案与词典模板

也可通过可视化配置工坊 `tools/config-studio/index.html` → **「输入方案 (TOML)」** 填表生成。

### 模板 1：音码 / 方言方案

参考 [hakka.toml](../../app/src/main/assets/rime/schemas/hakka.toml) 与 [rime_ice.toml](../../app/src/main/assets/rime/schemas/rime_ice.toml)：

```toml
[schema]
id = "my_hakka"
name = "我的客语"
version = "2.0.0"
author = ["你的名字"]
description = "自定义客语音码方案（支持 12 键与 26 键）"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]
default_layout = "hakka_12key"

[phonology]
multigraph_initials = ["th", "nz", "ng"]
initial_only_tokens = ["th", "nz", "ng"]
single_initials = ["b", "c", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "s", "t", "v", "z"]
zero_vowels = ["a", "e", "i", "o", "u"]
vowels = ["a", "e", "i", "o", "u"]
syllabic_consonants = ["m", "ng"]
codas = ["m", "n", "ng", "p", "t", "k"]
suffix_only = ["r"]
delimiter = "'"
abbrev_mode = "initial"
abbrev_include_zero_vowels = false
ignore_unused_alpha = true

[lexicon]
sources = [
  { file = "my_hakka_chars.tsv", tier = "core", mix = 0.50 },
  { file = "my_hakka_words.tsv", tier = "dialect", mix = 0.32 },
  { file = "my_hakka_general.tsv", tier = "ext", mix = 0.18 },
]
user_dict = true
sentence = true
grammar_models = ["zh-hans.klm", "hakka.klm"]
neural_lang_id = 1
```

### 模板 2：双拼方案（以小鹤双拼为例）

通过 `base_phonology` 直接复用已有音码词库与模型：

```toml
[schema]
id = "double_pinyin_flypy"
name = "小鹤双拼"
version = "2.0.0"
description = "小鹤双拼方案"
script = "hans"
paradigm = "double_pinyin"
layouts = ["qwerty", "physic"]

[double_pinyin]
base_phonology = "rime_ice"
zero_initial_rule = "self"

[double_pinyin.initials]
"zh" = "v"
"ch" = "i"
"sh" = "u"

[double_pinyin.finals]
"iu" = "q"
"ei" = "w"
"e" = "e"
"uan" = "r"
"ue" = "t"
"ve" = "t"
"un" = "y"
"u" = "u"
"i" = "i"
"uo" = "o"
"o" = "o"
"ie" = "p"
"a" = "a"
"ong" = "s"
"iong" = "s"
"ai" = "d"
"en" = "f"
"eng" = "g"
"ang" = "h"
"an" = "j"
"ing" = "k"
"uai" = "k"
"iang" = "l"
"uang" = "l"
"ou" = "z"
"ia" = "x"
"ua" = "x"
"ao" = "c"
"ui" = "v"
"v" = "v"
"in" = "b"
"iao" = "n"
"ian" = "m"

[lexicon]
sources = [
  { file = "cn_dicts/chars.tsv", tier = "core", mix = 0.52 },
  { file = "cn_dicts/words.tsv", tier = "ext", mix = 0.48 },
]
user_dict = true
sentence = true
grammar_models = ["zh-hans.klm"]
```

### 模板 3：形码 / 五笔 / 笔画方案

```toml
[schema]
id = "my_wubi"
name = "我的五笔"
version = "2.0.0"
description = "形码方案"
script = "hans"
paradigm = "table"
layouts = ["wubi", "physic"]             # 笔画方案填 ["stroke"]，可加 default_layout = "stroke_9key"

[table]
alphabet = "abcdefghijklmnopqrstuvwxy"   # 笔画填 "hspnz"
max_code_length = 4
auto_select = true
completion = true
ignore_unused_alpha = true
# display_map = { "h" = "一", "s" = "丨", "p" = "丿", "n" = "丶", "z" = "乙" }

[lexicon]
sources = [{ file = "my_wubi.tsv", tier = "core" }]
user_dict = true
sentence = false
```

### 模板 4：TSV 词典文件（`dicts/my_hakka.tsv`）

```text
# 格式：词条<Tab>读音/编码[<Tab>词频]
你	ngi	1000
好	ho	1000
你好	ngi ho	1200
客家话	hak ga fa	900
```

---

## 八、启用新方案

1. 将 `<id>.toml` 放入 `schemas/`，将 `.tsv` 词典放入 `dicts/`，如需模型将 `.klm` 放入 `models/`。
2. **Android**：打开 **hkrime 设置 → 输入方案**（或键盘快捷面板「管理方案」），勾选新方案并保存，等待自动校验与部署完成。
3. **Linux 桌面（IBus）**：打开 **首选项 → 方案** 勾选启用并点击 **「应用」**（配置统一保存于 `~/.config/ibus/hkrime/config.toml`）。

---

## 九、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 勾选提示「拒绝加载不合规方案」 | 缺少 `[schema]` / `[lexicon]`，或 `[phonology]` / `[double_pinyin]` / `[table]` 未三选一 | 按第六节参数表核对，或用 `tools/config-studio/index.html` 校验导出 |
| 方案列表找不到新方案 | 文件名与 `[schema].id` 不一致，或后缀不是 `.toml` | 确认 `id = "abc"` 对应 `schemas/abc.toml` |
| 桌面端方案呈灰色无法启用 | `layouts` 仅含触屏非 26 键（如 `9key`/`12key`） | 若支持物理键盘输入，在 `layouts` 中补充 `"qwerty"` 或 `"physic"` |
| 打字无候选 | `[lexicon].sources` 路径错误、列间用了空格而非 Tab，或读音被 `[phonology]` 过滤 | 核对 `dicts/` 路径、Tab 分隔符及声韵母定义 |
| 通用词压过方言词 | `ext` 权重过高或未拆分 `tier` | 将方言词独立为 `tier = "dialect"` 并调高 `mix`（如 `0.32`）、调低 `ext` |
| 模型放进 `models/` 未生效 | 文件名与 `grammar_models` 不一致，或未触发部署 | 确认文件名精确匹配后点击 **「部署」**（桌面端重启 IBus） |
| 方案解析失败 | 漏写英文双引号、误用中文引号或括号未闭合 | 确认所有字符串均使用英文 `""` 且括号成对闭合 |
