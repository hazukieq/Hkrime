# 零基础方案与词典编写指南

> 本文面向**无编程基础**的用户。如果你以前听说过 Rime 的「正则表达式」「speller」「translator」「engine」觉得头大——好消息是：**在 hkrime v2 方案规范里，这些全部不用你写！**  
> 你只需要像填一份表格一样，填好「方案名、键盘类型、声母韵母、词典名」，引擎会自动帮你编译好全部规则。

---

## 一、先搞懂：方案、词典、短语分别管什么？

打个比方，输入法就像一家餐厅：

- **词典（`*.dict.yaml`）** = **菜单库**：里面记录了所有「字/词」和它对应的「拼音」（例如 `客家话	hak ga fa`）。
- **方案（`*.schema.yaml`）** = **点菜规则**：告诉输入法这门语言有哪些声母和韵母、支持 12 键/9 键/26 键里的哪几种键盘、要不要开启简拼和整句联想。
- **自定义短语（`custom_phrase.txt`）** = **快捷口令**：自己加几个常用词或固定句子，一打编码直接置顶出现。

---

## 二、最常用需求：怎么给自己加词？（不需要改方案）

### 方法 A：加少量常用词 / 邮箱 / 地址（推荐，最简单）

1. 用文本编辑器打开 `/sdcard/hkrime/dicts/custom_phrase.txt`。
2. 在文件末尾另起一行，按 **「文字」+「Tab 键」+「编码」+「Tab 键」+「权重数字」** 的格式添加：
   ```text
   我的邮箱@example.com	yx	100
   高峰客家话	gfkh	100
   ```
   - 权重数字越大，排得越靠前（一般写 `100` 就够了）。
3. 保存文件 → 打开 **hkrime 设置 → 点击「部署」**，完成！

### 方法 B：批量给方言/拼音词典加字加词

1. 打开对应的词典文件，比如客语主词典 `/sdcard/hkrime/dicts/hakka.dict.yaml`。
2. 拉到文件末尾，照着上面的格式另起一行添加（注意**词、读音、词频之间用 Tab 键分隔**，音节之间用**空格**分隔）：
   ```text
   食朝	sit zau	500
   转屋家	zon vuk ga	800
   ```
3. 保存文件 → 打开 **hkrime 设置 → 点击「部署」**，引擎会自动重新建表。

> [!NOTE]
> 如果你只知道词、不知道该写多少词频，可以省略第三列，或者统一写 `100`。

---

## 三、认识 hkrime v2 声明式方案（像填表一样写方案）

在 hkrime 里，一个方案文件（例如 `my_dialect.schema.yaml`）只需要填 **4 个区块**：

```yaml
schema:        # 1. 方案身份证（英文 ID、中文显示名、作者、简介）
keyboard:      # 2. 适配什么键盘（12键 / 9键 / 26键 / 五笔 / 笔画）
phonology:     # 3. 语音规则（这门语言有哪些声母、韵母、声调、简拼）
lexicon:       # 4. 词典与智能功能（挂哪本词典、简繁、整句、用户学习）
```

### 「一语言一方案」设计（强烈推荐）

在老输入法里，同一个语言往往要拆成「XX 12 键」「XX 26 键」两个方案，切键盘还要切方案。  
在 hkrime 里，**只需要写一个方案**，在 `keyboard:` 里把兼容的键盘类型都写进 `compatible_types` 即可：

```yaml
keyboard:
  type: 12key                               # 默认打开哪种触屏键盘
  default: hakka_12key                      # （可选）默认键盘布局名
  compatible_types: [12key, qwerty, physic] # 允许自由切换 12 键 / 26 键，并显式声明外设物理键盘支持
```

> [!TIP]
> **外设物理键盘规范（`physic` 与全 26 键支持）**：
> - 所有 26 键/全键盘类型（`qwerty`、`wubi`、`bopomofo`、`english`——涵盖音码、双拼、五笔、仓颉、拆字、注音、英文等）在连接蓝牙/磁吸物理键盘时**全部自动支持**桌面级外设悬浮候选窗；
> - 也可在 `compatible_types` 中显式写入 **`physic`**（兼容 `physical`）明确标记该方案支持外设物理键盘接手模式；
> - 仅纯触屏多键方案（`12key`、`9key`、`stroke`、`number` 且未声明 `qwerty`/`physic`）不会进入外设接手模式。

---

## 四、4 套可直接复制套用的完整模板

### 模板 1：音码/方言方案（客语、粤语、闽南语、普通话通用）

下面是一个真实可用的客语方案示例（参考内置 [hakka.schema.yaml](../../app/src/main/assets/rime/schemas/hakka.schema.yaml)）：

```yaml
# encoding: utf-8

schema:
  schema_id: my_hakka          # 必须和文件名 my_hakka.schema.yaml 一致，只能用英文/数字/下划线
  name: 我的客语               # 方案菜单里显示给用户看的中文名
  version: "2.0.0"
  author:
    - 你的名字
  description: 自定义客语音码方案（支持 12 键与 26 键）

keyboard:
  type: 12key                  # 默认键盘：12key / 9key / qwerty
  default: hakka_12key         # 默认布局：12键用 hakka_12key，9键用 pinyin_9key，26键用 letter
  compatible_types: [12key, qwerty]

phonology:
  initials:
    # 多字母声母：按整体处理，不会拆成两个单字母（如客语 th/nz/ng，普通话 zh/ch/sh）
    multigraphs: [th, nz, ng]
    # 单字母声母
    singles: [b, c, d, f, g, h, j, k, l, m, n, p, q, s, t, v, z]
    # 允许零声母开头的元音（没有声母直接以元音拼写的音节）
    zero_vowels: [a, e, i, o, u]
  finals:
    # 所有元音字母
    vowels: [a, e, i, o, u]
    # 可以独立成音节的鼻音（如客语的 m、ng，没有就写 []）
    syllabic_consonants: [m, ng]
    # 只能出现在词尾的后缀音（如儿化 r，没有就写 []）
    suffix_only: [r]
    # 韵尾字母（入声 -p/-t/-k、鼻尾 -m/-n/-ng 等）
    codas: [m, n, ng, p, t, k]
  tones:
    mode: none                 # none=不打声调；optional=声调可选；required=必须打声调
    representation: suffix     # 声调写在音节末尾
    symbols: []                # 不打声调就留空 []
  abbrev:
    enabled: true              # 是否允许只打声母（简拼）
    mode: initial              # 按声母简拼
    include_zero_vowels: false # 零声母音节是否参与单字母简拼
    exclude: [r]               # 不参与简拼的特殊后缀
  constraints:
    initial_only_tokens: auto  # 自动约束只作声母的单元（如 th/nz）不出现在韵尾

lexicon:
  dictionary: my_hakka         # 对应词典文件名 my_hakka.dict.yaml（不写 .dict.yaml 后缀）
  script: hans                 # 词典底字是简体填 hans，繁体填 hant（简繁转换会自动适配）
  user_dict: true              # 开启个人用词习惯学习
  sentence: true               # 开启整句联想
  max_homophones: 24           # 单个音节参与造句的同音字数上限（建议 12~24）
  # 语法模型由引擎自动发现 models/*.klm（KenLM）或 *.gram（Octagram）
```

#### 如果你的方言需要「可选声调」或「拼写别名」怎么填？

1. **可选声调**（比如打 `ma` 或 `ma1` 都能出字）：
   ```yaml
   tones:
     mode: optional
     representation: suffix
     symbols:
       - { id: tone1, mark: "1", input: "1" }
       - { id: tone2, mark: "2", input: "2" }
       - { id: tone3, mark: "3", input: "3" }
       - { id: tone4, mark: "4", input: "4" }
   ```
2. **拼写别名**（比如普通话里 `lv` 自动等价于 `lü`、`nve` 等价于 `nue`）：
   ```yaml
   aliases:
     - { from: ve, to: ue, after: [n, l], bidirectional: true, display: from }
     - { from: u, to: v, after: [j, q, x, y], match: prefix, bidirectional: true, display: from }
   ```

---

### 模板 2：双拼方案（如自然码 / 小鹤双拼）

不需要写复杂的双拼推导正则，只需把 `phonology:` 换成 `double_pinyin:` 键位表即可：

```yaml
# encoding: utf-8

schema:
  schema_id: my_double_pinyin
  name: 我的双拼
  version: "2.0.0"
  description: 声明式双拼方案

keyboard:
  type: qwerty
  compatible_types: [qwerty, physic]

double_pinyin:
  # 零声母规则：小鹤/自然码填 self，微软/搜狗填 o
  zero_initial: self
  expand_preedit: true
  # 声母映射：真实声母 -> 按键字母
  initials:
    zh: v
    ch: i
    sh: u
  # 韵母映射：真实韵母 -> 按键字母
  finals:
    iu: q
    ei: w
    uan: r
    ue: t
    ve: t
    un: y
    uo: o
    ie: p
    ong: s
    iong: s
    ai: d
    en: f
    eng: g
    ang: h
    an: j
    ing: k
    uai: k
    iang: l
    uang: l
    ou: z
    ia: x
    ua: x
    ao: c
    ui: v
    in: b
    iao: n
    ian: m

lexicon:
  dictionary: rime_ice
  script: hans
  user_dict: true
  sentence: true
```

---

### 模板 3：形码 / 五笔 / 笔画方案

不需要 `phonology:`，改用 `table:` 区块声明编码字母表和最大码长：

```yaml
# encoding: utf-8

schema:
  schema_id: my_wubi
  name: 我的五笔
  version: "2.0.0"
  description: 声明式形码方案

keyboard:
  type: wubi                   # 五笔填 wubi，笔画填 stroke
  compatible_types: [wubi]     # 笔画填 [stroke]

table:
  alphabet: "abcdefghijklmnopqrstuvwxy"   # 允许输入的按键字母（笔画方案填 "hspnz"）
  max_code_length: 4                      # 最大码长（五笔 4 码，笔画可填 0 表示不限）
  auto_select: false                      # 满码唯一时是否自动上屏
  enable_completion: true                 # 是否显示编码补全提示
  # display_xlit:                         # （可选）把字母转成笔画符号显示在预览栏
  #   from: "hspnz"
  #   to: "一丨丿丶乙"

lexicon:
  dictionary: my_wubi
  script: hans
  user_dict: true
  sentence: false
```

---

### 模板 4：配套词典文件头部（`my_hakka.dict.yaml`）

每个新方案都需要至少一本同名（或 `lexicon.dictionary` 指定的）词典文件。新建 `my_hakka.dict.yaml`，把下面这段粘在最前面，下面接着写词条：

```yaml
# encoding: utf-8
---
name: my_hakka
version: "1.0"
sort: by_weight
use_preset_vocabulary: false
...

你	ngi	1000
好	ho	1000
你好	ngi ho	1200
客家话	hak ga fa	900
```

> [!IMPORTANT]
> `...` 那一行**绝对不能少**！它是 YAML 文件头和下方词条正文的分界线。

---

## 五、把新方案放进输入法并启用（4 步搞定）

1. 把写好的 `my_hakka.schema.yaml` 放进 `/sdcard/hkrime/schemas/`，把 `my_hakka.dict.yaml` 放进 `/sdcard/hkrime/dicts/`。
2. 打开 **hkrime 设置 → 输入方案**（或在键盘快捷面板点「管理方案」）。
3. 勾选你刚放进去的新方案，点击保存（系统会自动校验格式并部署）。
4. 在键盘左下角/快捷面板切换到你的新方案即可开始打字！

---

## 六、新手常见踩坑与排查

| 现象 | 常见原因 | 解决办法 |
|---|---|---|
| 勾选方案时提示「格式校验未通过」 | 写了老式 Rime 字段（如 `speller`、`engine`、`xlit`、`derive/[abc]/2/`） | hkrime v2 严禁混写旧版手工 `speller/engine/xlit`，按本文模板精简成 4 个区块即可 |
| 部署后方案列表里找不到新方案 | 文件名与 `schema_id` 不一致，或后缀不是 `.schema.yaml` | 确认 `schema_id: abc` 对应的文件名严格叫 `abc.schema.yaml` |
| 打字完全不出候选字 | `lexicon.dictionary` 写错，或词典里缺少 `...` 分界线，或用了空格代替 Tab | 检查词典文件名，确认词条的「字、音、频」之间用 **Tab 键**隔开 |
| 某些多字母声母（如 `th`、`ng`）老是被拆错 | 漏写进 `phonology.initials.multigraphs` | 把所有多字母声母统一写进 `multigraphs: [...]` |
| 部署报错 YAML syntax error | 用了中文冒号 `：`、冒号后漏了空格、或者混用了 Tab 缩进 | 全部换成英文冒号加空格（`: `）和 2 格英文空格缩进 |
