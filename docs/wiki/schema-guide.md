# 零基础方案与词典编写指南（原生 TOML + 极简 TSV）

> 本文面向**无编程基础**的用户。在 **hkrime-core 原生引擎**中，彻底淘汰了老式 Rime 繁琐的 `speller`、`engine`、`translator`、正则表达式以及带 YAML 文件头的 `.dict.yaml`——  
> 你只需要像填表一样写一份极简的 **`schemas/<id>.toml`** 和纯文本 **`dicts/<词库>.tsv`**，引擎就能原生编译出高性能词典（`build/*.hkdict`），开箱支持 12 键 / 9 键 / 26 键 / 外设物理键盘、整句联想、模糊音与自动学习闭环。

---

## 一、先搞懂：方案、词典、短语分别管什么？

打个比方，输入法就像一家餐厅：

- **词典（`dicts/*.tsv`）** = **菜单库**：极简纯文本，每行记录「词条 + Tab + 读音/编码（+ 可选 Tab + 词频）」，无需任何 YAML 头部。
- **方案（`schemas/*.toml`）** = **点菜规则**：告诉引擎这门语言有哪些声母和韵母、适配 12 键/9 键/26 键/物理键盘中的哪几种、挂哪几本 `.tsv` 词典和 `.klm` 语言模型。
- **自定义短语（`dicts/custom_phrase.tsv`）** = **快捷口令**：自己加几个常用词、邮箱或固定句子，一打编码直接置顶出现。

---

## 二、最常用需求：怎么给自己加词？（不需要改方案）

### 方法 A：加少量常用词 / 邮箱 / 地址（推荐，最简单）

直接在 App 内打开 **设置 → 输入与按键 → 管理自定义短语** 即可图形化增删改并自动增量部署；也可以手动编辑 `/sdcard/hkrime/dicts/custom_phrase.tsv`：

1. 在文件末尾另起一行，按 **「文字」+「Tab 键」+「编码」+「Tab 键」+「权重数字」** 的格式添加：
   ```text
   我的邮箱@example.com	yx	100
   高峰客家话	gfkh	100
   ```
   - 权重数字越大，排得越靠前（一般写 `100` 就够了）。
2. 保存文件 → 打开 **hkrime 设置 → 点击「部署」**，完成！

### 方法 B：批量给方言/拼音词典加字加词

1. 打开对应的 `.tsv` 词典文件，比如客语核心词表 `/sdcard/hkrime/dicts/hakka_words.tsv` 或普通话词表 `/sdcard/hkrime/dicts/cn_dicts/words.tsv`。
2. 拉到文件末尾另起一行添加（**词、读音、词频之间用 Tab 键分隔**，音节之间用**英文空格**分隔；以 `#` 开头的行自动视为注释）：
   ```text
   食朝	sit zau	500
   转屋家	zon vuk ga	800
   ```
3. 保存文件 → 打开 **hkrime 设置 → 点击「部署」**，引擎会自动检测文件指纹并重新编译 `build/*.hkdict`。

> [!NOTE]
> 如果你只知道词和读音、不知道该填多少词频，**可以省略第三列**（仅写两列 `词条<Tab>读音`），或统一写 `100`。若需要给文读/白读等不同读音分别入库，直接多写一行不同读音即可；平时手动拼出并选中的新组合也会通过 `userdb/*.hkudb` 自动学习并置前。

---

## 三、认识 hkrime-core 原生 TOML 方案（像填表一样写方案）

一个标准方案文件 `schemas/<id>.toml` 只需要 **3 个区块**：

```toml
[schema]        # 1. 方案身份证、底字简繁、范式（phonology / double_pinyin / table）与兼容键盘 layouts
[phonology]     # 2. 核心范式区块（[phonology] / [double_pinyin] / [table] 三选一）
[lexicon]       # 3. TSV 词典列表、用户词库、整句开关与 KenLM 语法模型
```

### 「一语言一方案」设计（强烈推荐）

无需把同一种语言拆成「XX 12 键」「XX 26 键」两个方案。只需在 `[schema]` 的 `layouts` 中列出该方案支持的全部键盘类型，用户即可在键盘上随时一键切换：

```toml
[schema]
id = "hakka"
name = "高峰客语"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]   # 首项为默认触屏类型；包含 qwerty/physic 即支持外设物理键盘
default_layout = "hakka_12key"            # （可选）默认布局 ID
```

> [!TIP]
> **外设物理键盘规范（`physic` 与全 26 键支持）**：
> - `layouts` 中包含 **`physic`** 或任意 26 键全键盘类型（`qwerty`、`wubi`、`bopomofo`、`english`）的方案，在连接蓝牙/磁吸键盘时自动进入桌面级外设悬浮候选窗模式；
> - 仅纯触屏多键方案（如单独声明 `["12key"]` / `["9key"]` / `["stroke"]`）不会接管外设物理键盘。
> **运行时模糊音与纠错**：无需手改方案文件，直接在 **设置 → 语音与纠错** 中勾选声母/韵尾模糊音（如 `z/zh`、`c/ch`、`s/sh`、`n/l`、`in/ing` 等）与常见手误纠错，引擎会实时编译规则生效。

---

## 四、4 套可直接复制套用的完整模板

也可以直接用浏览器打开可视化配置工坊 `tools/config-studio/index.html` → **「输入方案 (TOML)」** 填表一键生成。

### 模板 1：音码 / 方言方案（客语、粤语、闽南语、普通话通用）

参考内置 [hakka.toml](../../app/src/main/assets/rime/schemas/hakka.toml) 与 [rime_ice.toml](../../app/src/main/assets/rime/schemas/rime_ice.toml)：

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
# 多字母声母：按整体处理，不会拆成两个单字母（客语 th/nz/ng，普通话 zh/ch/sh）
multigraph_initials = ["th", "nz", "ng"]
# 仅作声母的单元（不会出现在韵尾）
initial_only_tokens = ["th", "nz", "ng"]
# 单字母声母
single_initials = ["b", "c", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "s", "t", "v", "z"]
# 允许零声母开头的元音
zero_vowels = ["a", "e", "i", "o", "u"]
# 所有元音字母
vowels = ["a", "e", "i", "o", "u"]
# 可独立成音节的鼻音（没有就写 []）
syllabic_consonants = ["m", "ng"]
# 韵尾字母（入声 -p/-t/-k、鼻尾 -m/-n/-ng 等）
codas = ["m", "n", "ng", "p", "t", "k"]
# 只能出现在词尾的后缀音（如儿化 r，没有就写 []）
suffix_only = ["r"]
delimiter = "'"
abbrev_mode = "initial"              # "initial" 开启声母简拼，"none" 关闭
abbrev_include_zero_vowels = false   # 零声母是否参与单字母简拼
ignore_unused_alpha = true
# display_map = { "v" = "ü" }        # （可选）展示映射，如普通话把 v 显示为 ü

[lexicon]
sources = [
  { file = "my_hakka_chars.tsv", tier = "core", mix = 0.50 },
  { file = "my_hakka_words.tsv", tier = "dialect", mix = 0.32 },
  { file = "my_hakka_general.tsv", tier = "ext", mix = 0.18 },
]
user_dict = true
sentence = true
max_homophones = 24
grammar_models = ["zh-hans.klm", "hakka.klm"]
neural_lang_id = 1                   # 0 = 普通话/通用槽位，1 = 客语/方言槽位
```

---

### 模板 2：双拼方案（以小鹤双拼为例）

无需写推导正则，用 `[double_pinyin]` 声明映射表，并通过 `base_phonology = "rime_ice"` 直接复用雾凇词库与语言模型：

```toml
[schema]
id = "double_pinyin_flypy"
name = "小鹤双拼"
version = "2.0.0"
description = "原生声明式小鹤双拼方案"
script = "hans"
paradigm = "double_pinyin"
layouts = ["qwerty", "physic"]

[double_pinyin]
base_phonology = "rime_ice"          # 直接继承 rime_ice 的词库与模型
zero_initial_rule = "self"           # 小鹤/自然码填 "self"，微软/搜狗填 "o"
ignore_unused_alpha = true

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
max_homophones = 10
grammar_models = ["zh-hans.klm"]
```

---

### 模板 3：形码 / 五笔 / 笔画方案

改用 `[table]` 区块声明字母表、最大码长、自动上屏与补全提示（可在 App 方案详情页实时微调）：

```toml
[schema]
id = "my_wubi"
name = "我的五笔"
version = "2.0.0"
description = "原生声明式形码方案"
script = "hans"
paradigm = "table"
layouts = ["wubi", "physic"]         # 笔画方案填 ["stroke"]，并可加 default_layout = "stroke_9key"

[table]
alphabet = "abcdefghijklmnopqrstuvwxy"   # 笔画方案填 "hspnz"
max_code_length = 4                      # 0 表示不限码长
auto_select = true                       # 满码唯一或顶功时是否自动上屏
completion = true                        # 是否开启编码补全提示
ignore_unused_alpha = true
# 笔画方案可加上展示映射：
# display_map = { "h" = "⼀", "s" = "⼁", "p" = "⼃", "n" = "⼂", "z" = "⼄" }

[lexicon]
sources = [{ file = "my_wubi.tsv", tier = "core" }]
user_dict = true
sentence = false
max_homophones = 16
```

---

### 模板 4：极简纯文本词典（`dicts/my_hakka.tsv`）

没有任何 YAML 文件头，直接写词条即可（UTF-8 编码，`#` 开头为注释）：

```text
# 格式：词条<Tab>读音/编码[<Tab>权重]
你	ngi	1000
好	ho	1000
你好	ngi ho	1200
客家话	hak ga fa	900
```

---

## 五、把新方案放进输入法并启用（4 步搞定）

1. 把写好的 `my_hakka.toml` 放进 `/sdcard/hkrime/schemas/`，把配套 `.tsv` 词典放进 `/sdcard/hkrime/dicts/`。
2. 打开 **hkrime 设置 → 输入方案**（或在键盘快捷面板点「管理方案」）。
3. 勾选你刚放进去的新方案并保存（App 会自动执行 TOML 规范预检并触发引擎编译 `build/*.hkdict`）。
4. 在键盘或快捷面板切换到你的新方案即可开始打字！

---

## 六、新手常见踩坑与排查

| 现象 | 常见原因 | 解决办法 |
|---|---|---|
| 勾选方案时提示「拒绝加载不合规方案」 | 缺少 `[schema]` / `[lexicon]`，或未在 `[phonology]` / `[double_pinyin]` / `[table]` 中三选一 | 对照本文模板或用 `tools/config-studio/index.html` 实时校验导出 |
| 放进去 `.schema.yaml` 看不到 | 已全面收敛至原生 `.toml` 方案，不再兼容旧版 `.schema.yaml` | 将方案改写为 `schemas/<id>.toml`，词典改为极简 `dicts/*.tsv` |
| 部署后方案列表里找不到新方案 | 文件名与 `[schema].id` 不一致，或后缀不是 `.toml` | 确认 `id = "abc"` 对应的文件名严格叫 `schemas/abc.toml` |
| 打字完全不出候选字 | `[lexicon].sources` 里的 `.tsv` 路径不对，或用了空格代替 Tab | 确认文件在 `/sdcard/hkrime/dicts/` 下，且词条与读音之间用 **Tab 键**隔开 |
| 多字母声母（如 `th`、`ng`）被拆错 | 漏写进 `[phonology].multigraph_initials` | 把所有多字母声母统一写进 `multigraph_initials = [...]` |
| 方案无法解析 | TOML 漏写英文双引号、用了中文引号或数组括号未闭合 | 确认所有字符串均用英文双引号 `""`，括号成对闭合 |
