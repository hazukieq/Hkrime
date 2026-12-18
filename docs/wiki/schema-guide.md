# 方案与词典编写指南

本指南介绍如何添加词条、编写 `schemas/<id>.toml` 输入方案与 `dicts/*.tsv` 词典。

---

## 一、文件分工

- **词典（`dicts/*.tsv`）**：纯文本词条表，每行记录 `词条<Tab>读音/编码[<Tab>词频]`。
- **方案（`schemas/*.toml`）**：声明方案信息、键盘适配、音系/双拼/码表规则及词典与语言模型。
- **自定义短语（`dicts/custom_phrase.tsv`）**：固定短语或快捷编码，匹配时优先置顶。

---

## 二、添加词条

### 方法 A：添加常用短语 / 邮箱 / 固定句

打开 **设置 → 输入与按键 → 管理自定义短语** 直接增删改并自动生效；也可手动编辑 `/sdcard/hkrime/dicts/custom_phrase.tsv`，每行按 `文字<Tab>编码<Tab>权重` 填写：

```text
我的邮箱@example.com	yx	100
高峰客家话	gfkh	100
```

权重越大越靠前，保存后在设置中点击 **「部署」**。

### 方法 B：向词典批量加词

打开对应 `.tsv` 词典（如 `/sdcard/hkrime/dicts/hakka_words.tsv` 或 `dicts/cn_dicts/words.tsv`），按 `词条<Tab>读音[<Tab>词频]` 追加：

```text
食朝	sit zau	500
转屋家	zon vuk ga	800
```

音节之间用英文空格分隔，词频列可省略。保存后点击 **「部署」**，引擎自动增量重建 `build/*.hkdict`。

> [!NOTE]
> 多音读法直接分行写入不同读音即可；日常手动拼出并选中的新词会自动记录到 `userdb/*.hkudb`。

---

## 三、方案结构（`schemas/<id>.toml`）

每个方案由 **3 个区块**构成：

```toml
[schema]        # 方案 ID、名称、底字简繁、范式（phonology / double_pinyin / table）与兼容键盘
[phonology]     # 核心范式区块（[phonology] / [double_pinyin] / [table] 三选一）
[lexicon]       # TSV 词典来源、用户词库、整句开关与 KenLM 语法模型
```

### 一语言一方案与外设物理键盘

在 `[schema]` 的 `layouts` 中列出支持的全部键盘类型，即可在同一方案内自由切换：

```toml
[schema]
id = "hakka"
name = "高峰客语"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]
default_layout = "hakka_12key"
```

- `layouts` 首项为默认触屏键盘类型。
- 包含 `physic` 或任意 26 键类型（`qwerty`、`wubi`、`bopomofo`、`english`）即支持外设物理键盘。
- 模糊音与手误纠错直接在 **设置 → 语音与纠错** 中按需勾选，无需改写方案文件。

---

## 四、方案与词典模板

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
abbrev_mode = "initial"              # "initial" 开启声母简拼，"none" 关闭
abbrev_include_zero_vowels = false
ignore_unused_alpha = true
# display_map = { "v" = "ü" }        # 可选展示映射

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
neural_lang_id = 1                   # 0 = 普通话/通用，1 = 方言/客语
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

### 模板 3：形码 / 五笔 / 笔画方案

```toml
[schema]
id = "my_wubi"
name = "我的五笔"
version = "2.0.0"
description = "形码方案"
script = "hans"
paradigm = "table"
layouts = ["wubi", "physic"]         # 笔画方案填 ["stroke"]，可加 default_layout = "stroke_9key"

[table]
alphabet = "abcdefghijklmnopqrstuvwxy"   # 笔画填 "hspnz"
max_code_length = 4                      # 0 表示不限码长
auto_select = true
completion = true
ignore_unused_alpha = true
# display_map = { "h" = "⼀", "s" = "⼁", "p" = "⼃", "n" = "⼂", "z" = "⼄" }

[lexicon]
sources = [{ file = "my_wubi.tsv", tier = "core" }]
user_dict = true
sentence = false
max_homophones = 16
```

### 模板 4：TSV 词典文件（`dicts/my_hakka.tsv`）

```text
# 格式：词条<Tab>读音/编码[<Tab>权重]
你	ngi	1000
好	ho	1000
你好	ngi ho	1200
客家话	hak ga fa	900
```

---

## 五、启用新方案

1. 将 `<id>.toml` 放入 `/sdcard/hkrime/schemas/`，将 `.tsv` 词典放入 `/sdcard/hkrime/dicts/`。
2. 打开 **hkrime 设置 → 输入方案**（或键盘快捷面板「管理方案」）。
3. 勾选新方案并保存，等待自动校验与部署完成。
4. 在键盘或快捷面板切换到新方案即可使用。

---

## 六、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 勾选提示「拒绝加载不合规方案」 | 缺少 `[schema]` / `[lexicon]`，或 `[phonology]` / `[double_pinyin]` / `[table]` 未三选一 | 按本文模板检查，或用 `tools/config-studio/index.html` 校验导出 |
| 方案列表找不到新方案 | 文件名与 `[schema].id` 不一致，或后缀不是 `.toml` | 确认 `id = "abc"` 对应 `schemas/abc.toml` |
| 打字无候选 | `[lexicon].sources` 路径错误，或列间用了空格而非 Tab | 核对 `dicts/` 下的路径与 Tab 分隔符 |
| 多字母声母（如 `th`、`ng`）被拆分 | 未写入 `multigraph_initials` | 在 `[phonology]` 的 `multigraph_initials = [...]` 中补全 |
| 方案解析失败 | 漏写英文双引号、误用中文引号或括号未闭合 | 确认所有字符串均使用英文 `""` 且括号成对闭合 |
