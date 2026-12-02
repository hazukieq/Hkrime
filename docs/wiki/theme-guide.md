# 零基础主题与配色自定义指南

> 本文面向**无编程基础**的用户。想把键盘调高一点、字号调大一点、换一套自己喜欢的护眼配色，甚至把 12 键/9 键改成自己顺手的键位顺序，照着本文改几行数字和文字就能搞定。

---

## 一、主题文件在哪？改完怎么生效？

- **文件路径**：`/sdcard/hkrime/hakka.trime.yaml`
- **生效方式**：保存文件后，在输入法的快捷面板里重新点一下配色，或在系统设置中重启输入法，新的高度、字号、圆角、配色和键位就会立刻生效。
- **备份习惯**：改之前先复制一份 `hakka.trime.yaml.bak`，万一改错随时还原。

> [!NOTE]
> `hakka.trime.yaml` 采用了 **v5.1 极简结构**：内置的常见键盘（12 键、9 键、26 键、英文、数字、符号、编辑面板）和默认颜色回退链都由 App 自动兜底。你**只需要改你关心的那几行**，不用面对几千行天书！

---

## 二、5 分钟上手：调整键盘大小、圆角与字号

打开 `hakka.trime.yaml`，最上面就是外观参数，每一行后面的 `#` 都有中文说明，直接改数字就行：

```yaml
keyboard:
  height: 250               # 竖屏键盘总高度（数字越大键盘越高，建议 220~290）
  height_land: 200          # 横屏键盘总高度（建议 180~230）
  horizontal_gap: 4         # 按键左右间距（0 = 紧贴无留白）
  vertical_gap: 8           # 按键上下间距
  round_corner: 12          # 按键圆角弧度（0 = 直角，12 = 苹果风圆角）
  text_size: 24             # 按键主字符字号（嫌字小可以改 26 或 28）
  long_text_size: 18        # 按键多字标签字号（比如“空格”“回车”）
  symbol_text_size: 10      # 按键右上角长按小符号字号

candidate:
  height: 28                # 顶部候选栏高度
  text_size: 22             # 候选词字号
  padding: 5                # 每个候选词左右的留白
  spacing: 0.5              # 候选词之间的间距
  comment_text_size: 20     # 注音字号
  comment_height: 20        # 注音区域高度
  comment_on_top: true      # 注音是否显示在候选词上方（false 则在右侧）
```

---

## 三、零门槛做一套自己的配色方案

### 1. 先学会看颜色代码：`0xffRRGGBB`

hkrime 里的颜色写法固定是 **`0xff` + 6 位十六进制颜色码**（网上的任意在线取色器都会给你 `#RRGGBB`，只要把 `#` 换成 `0xff` 就行！）：

| 网上取色器给的色号 | 填进 `hakka.trime.yaml` 的写法 | 对应颜色 |
|---|---|---|
| `#FFFFFF` | `0xffffffff` | 纯白 |
| `#000000` | `0xff000000` | 纯黑 |
| `#1A73E8` | `0xff1a73e8` | 科技蓝 |
| `#2E7D64` | `0xff2e7d64` | 墨绿 |
| `#FAF7F0` | `0xfffaf7f0` | 暖纸米白 |
| `#1B1B1F` | `0xff1b1b1f` | 深夜灰黑 |

> [!TIP]
> 想要**完全透明**（比如隐形留白键），直接写 `0` 或 `0x00000000`。

### 2. 复制一段配色块，改名字和颜色

在 `hakka.trime.yaml` 的 `colors:` 下面，已经内置了 `default`（简约浅色）、`dark`（简约深色）、`classic`（暖纸护眼）。  
你可以直接在 `classic:` 下面**另起一段**新增自己的配色（注意缩进与 `classic:` 保持完全对齐，都是 2 个空格）：

```yaml
colors:
  # ... 原有的 default / dark / classic ...

  sakura:                           # 配色英文代号（不能和上面的重复）
    name: 樱花浅粉                   # 在配色列表里显示的中文名字
    light_scheme: sakura            # 系统处于浅色模式时用哪套
    dark_scheme: dark               # 系统切到深色模式时自动跟随哪套
    keyboard_back_color: 0xfffceef2 # 整个键盘底板背景色
    back_color: 0xffffffff          # 候选栏 / 浮窗背景色
    border_color: 0xfff0cfd9        # 边框与分隔线颜色
    key_back_color: 0xffffffff      # 普通字母按键背景色
    key_text_color: 0xff3a242b      # 普通字母按键文字色
    key_symbol_color: 0xff9e7482    # 按键角落长按小字颜色
    off_key_back_color: 0xfff7dce4  # 功能键（退格/回车/切数字等）背景色
    off_key_text_color: 0xff3a242b  # 功能键文字色
    hilited_key_back_color: 0xffd85c84      # 按键按下时的高亮底色（同时也是主强调色）
    hilited_key_text_color: 0xffffffff      # 按键按下时的文字色
    candidate_text_color: 0xff3a242b        # 候选词普通文字色
    hilited_candidate_text_color: 0xffc23b68 # 首位/高亮候选词文字色
    comment_text_color: 0xff9e7482          # 候选词注音颜色
```

保存后打开输入法快捷面板 → **配色**，就能看到你刚做的「樱花浅粉」并一键切换！（外设物理键盘的悬浮候选窗和光标「中/英」胶囊也会**自动同步**你的新配色。）

---

## 四、进阶玩法：自定义键盘布局（12 键 / 9 键 / 26 键）

如果你想把某些按键换个位置，或者设计自己的方言多键布局，可以在 `hakka.trime.yaml` 底部取消注释并添加 `keyboards:` 区块。

### 1. 先记住 3 个关键词（别混淆！）

每个按键写在 `- { ... }` 里，最核心的属性只有 3 个：

| 属性 | 作用 | 示例 |
|---|---|---|
| `label` | **按钮表面画给用户看的字**（只管显示，不管输入什么） | `label: abc`、`label: ng` |
| `atoms` | **按下后真正发给引擎的拼音/音素列表**（多键布局核心） | `atoms: [a, b, c]`、`atoms: [ng]` |
| `click` | **按下后执行的功能键或直接上屏的标点** | `click: BackSpace`、`click: "，"` |

此外还有两个常用可选属性：
- `long_click`：长按触发什么（比如 `long_click: "！"`、`long_click: paste`）
- `width`：这个按键占整行宽度的**百分比**（一整行所有按键的 `width` 加起来应该正好等于 **`100`**！）

> [!CAUTION]
> **严禁使用老式写法！**  
> 在老版 Trime 主题里常见 `send: "2"`、`click: "5"` 这种拿数字冒充字母的写法。hkrime 已经全面升级为**原生 Token-Set（`atoms`）规范**，旧式数字占位键会被直接拦截拒绝。多键输入键请一律写 `atoms: [...]`！

### 2. 一眼看懂：一行按键是怎么排版的

假设你要排 12 键的第一行（6 个键：左侧标点 + 4 个拼音键 + 右侧退格键）：

- 左侧标点键：`width: 16`
- 中间 4 个拼音键：继承键盘默认 `width: 17`（`17 × 4 = 68`）
- 右侧退格键：`width: 16`
- 合计：`16 + 68 + 16 = 100` → 刚好铺满一整行！

对应写成 YAML 就是：

```yaml
keyboards:
  my_custom_12key:
    name: 我的自定义12键
    type: 12key                 # 必须与方案的 keyboard/type 或 compatible_types 匹配
    ascii_mode: 0
    reset_ascii_mode: true
    ascii_keyboard: english
    full_shape: 0
    width: 17                   # 每个按键的默认宽度百分比
    height: 55                  # 每行按键高度
    horizontal_gap: 5
    vertical_gap: 0
    keys:
      # 顶部留白行（透明占位，width: 100 独占一行）
      - { key_back_color: 0, width: 100, height: 7 }
      # 第 1 行：， | nz | qt | abc | def | 退格
      - { click: "，", long_click: "-", key_back_color: 0, width: 16 }
      - { label: nz, atoms: [nz], long_click: "@" }
      - { label: qt, atoms: [q, t], long_click: "`" }
      - { label: abc, atoms: [a, b, c], long_click: Keyboard_edit }
      - { label: def, atoms: [d, e, f], long_click: "~" }
      - { click: BackSpace, width: 16, key_back_color: off_key_back_color, key_text_color: off_key_text_color }
      # ... 其余行同理（完整 12 键和 9 键模板见 hakka.trime.yaml 底部注释）
```

> [!TIP]
> 在 [hakka.trime.yaml](../../app/src/main/assets/rime/hakka.trime.yaml#L133-L247) 的文件下半部分，已经为你准备好了**完整的 12 键布局模板**和**完整的 9 键布局模板**，把行首的 `# ` 删掉就能直接改！

### 3. 全部内置功能键名速查表（填在 `click:` 或 `long_click:` 后）

#### A. 核心打字与翻页键

| 键名 | 默认标签 | 功能说明 |
|---|---|---|
| `space` | 空格 | 上屏首选词或输入空格 |
| `BackSpace` | 退格 | 删除前一个字符或编码（支持长按连删） |
| `Return` | 回车 | 换行、搜索、确认或发送 |
| `Shift_L` | 锁定 | 大小写切换 / 锁定 |
| `Escape` | 取消 | 清空当前未上屏的编码（常改 `label: 重输`） |
| `delimiter` | 分词 | 插入分词符 `'`（也可写在普通键的 `composing: delimiter` 中，仅输入中生效） |
| `Page_Up` | 上页 | 候选翻上一页 |
| `Page_Down` | 下页 | 候选翻下一页 |
| `Tab1` | Tab | 发送制表符（Tab） |
| `num_0` ～ `num_9` | `0` ～ `9` | 数字键盘专用直出数字键（绕过引擎直接上屏，验证码框必用） |

#### B. 光标与剪贴板编辑键

| 键名 | 默认标签 | 功能说明 |
|---|---|---|
| `Left` | ← | 光标左移（支持长按连移） |
| `Right` | → | 光标右移（支持长按连移） |
| `Up` | ↑ | 光标上移 |
| `Down` | ↓ | 光标下移 |
| `Home` | 行首 | 跳到行首 |
| `End` | 行尾 | 跳到行尾 |
| `select_all` | 全选 | 全选输入框文字（`Ctrl+A`） |
| `copy` | 复制 | 复制选中文字（`Ctrl+C`） |
| `cut` | 剪切 | 剪切选中文字（`Ctrl+X`） |
| `paste` | 粘贴 | 粘贴剪贴板文字（`Ctrl+V`） |
| `undo` | 撤销 | 撤销上一步编辑（`Ctrl+Z`） |
| `redo` | 重做 | 重做编辑（`Ctrl+Y`） |

#### C. 键盘、面板与模式切换键

| 键名 | 默认标签 | 功能说明 |
|---|---|---|
| `Keyboard_default` | 返回 | 返回当前方案的默认主键盘 |
| `Keyboard_last` | 后退 | 返回上一个使用过的键盘 |
| `Keyboard_cn_en` | 中文 / 英文 | **中英双态切换键**（主键盘 ↔ 英文键盘来回切换，自动显示另一个标签；只允许修改 `label1`/`label2`，最多 4 字） |
| `Keyboard_en` | 英文 | 中英切换键（同 `Keyboard_cn_en`，只允许修改 `label`，最多 4 字） |
| `Keyboard_cn` | 中文 | 中英切换键（同 `Keyboard_cn_en`，只允许修改 `label`，最多 4 字） |
| `Keyboard_number` | 123 | 切换到内置九宫格数字键盘 |
| `Keyboard_edit` | 编辑 | 打开内置文字编辑面板（方向键、全选、复制粘贴） |
| `Keyboard_clipboard` | 剪贴板 | 打开剪贴板历史面板 |
| `Keyboard_<xxx>` | 自动取键盘名 | **调用任意用户自建键盘**（在 `keyboards:` 新建 `xxx` 后自动生成 `Keyboard_xxx`） |
| `Mode_switch` | 中文/英文 | 切换引擎 `ascii_mode` 中英文状态 |
| `IME_switch` | ime | 弹出系统输入法切换器 |
| `Menu` | 菜单 | 打开内置快捷菜单（方案、布局、开关、配色） |
| `Color_switch` | 配色 | 直接弹出配色切换面板 |

#### E. 自定义双态键盘切换键（`keyboard1` ↔ `keyboard2`）

如果你想做一个按钮在**两个键盘布局之间来回切换**（例如「12 键 ↔ 26 键」或「主键盘 ↔ 自建数字键盘」），可以在 `preset_keys:` 中定义：

```yaml
preset_keys:
  # 示例 1：在 12 键客语与 26 键之间来回切换
  my_layout_toggle:
    keyboard1: jiugong_simp   # 键盘 1（也可写 ".default" 代表当前方案主键盘）
    keyboard2: letter         # 键盘 2（任意内置或自建键盘 ID）
    label1: "12键"            # 切回键盘 1 时显示的标签（最多 4 个字，超长自动截断）
    label2: "26键"            # 切到键盘 2 时显示的标签（最多 4 个字，超长自动截断）

  # 示例 2：修改中英切换键的显示文字（中英切换是双态键的特殊形式，仅允许改标签，不可改目标）
  Keyboard_cn_en:
    label1: "客语"
    label2: "EN"
```

- **自动反向显示**：当前在 `keyboard1` 时，按键自动显示 `label2`（提示点一下切去 `keyboard2`）；切到 `keyboard2` 后，按键自动变成 `label1`。
- **字数与字号**：标签最多支持 **4 个字**（超出自动截断），按键绘制时会按按键宽度自动缩小字号，绝不溢出边框。
- **内置英文/数字键盘保护与 `type` 规范**：
  - 内置 `english` 与 `number` 键盘**不接受在 `keyboards:` 中覆写布局**（只支持 `preset_keys` 按键重置与主题色覆盖）。
  - 如果你想完全重排数字或英文键盘，请在 `keyboards:` 下起一个新名字（例如 `my_num`、`my_en`），并且**必须写明 `type: number` 或 `type: english`**（系统会自动锁定 `ascii_mode: 1` 与 `reset_ascii_mode: true`，防止数字/英文按键被 Rime 引擎误拦截组字），然后用 `click: Keyboard_my_num` / `click: Keyboard_my_en` 调用即可。
  - 符号表情面板为原生内置组件，**不开放**自定义键盘布局，直接用 `Keyboard_bcfh`（或别名 `Keyboard_bqfh`）呼出即可。

#### D. 符号 / 表情 / 颜文字面板键

| 键名 | 默认标签 | 功能说明 |
|---|---|---|
| `Keyboard_bcfh` | 符 | **标准符号表情键**：打开内置符号表情面板 |
| `Keyboard_bqfh` | 符 | **`Keyboard_bcfh` 别名**：打开内置符号表情面板 |
| `Keyboard_symbols` | 符 | 打开内置符号表情面板（英文语义名） |
| `Keyboard_symbolsnum` | 符号 | 打开内置符号表情面板（数字键盘用“符号”标签） |
| `Keyboard_emoji` | 🙂 | 直接打开符号面板并定位到 **Emoji 表情**页签 |
| `Keyboard_kaomoji` | `^_^` | 直接打开符号面板并定位到 **颜文字**页签 |
| `Keyboard_bqrw` | 符 | 历史兼容键名（同 `Keyboard_bcfh`） |

---

## 五、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 改完 `hakka.trime.yaml` 键盘没任何变化 | 没有刷新主题，或改错目录（改了安装包外别的文件夹） | 确认改的是 `/sdcard/hkrime/hakka.trime.yaml`，保存后重新切换配色或重启输入法 |
| 配色列表里没出现新配色 | 缩进不对，或者颜色代码漏了 `0xff`（写成了 `#ffffff`） | 确保配色块在 `colors:` 下缩进 2 格，所有色号都是 `0xff` 开头 |
| 自定义键盘按键挤成一团或掉到下一行 | 这一行所有按键的 `width` 加起来超过了 `100` | 把每行按键的 `width` 算一遍，加起来等于 `100` 即可 |
| 自己新建的布局没有生效 | 布局的 `type` 与方案不匹配，或没在快捷面板选中 | 确认布局 `type`（如 `12key`）与方案兼容，并在快捷面板 → 布局里选中它 |
