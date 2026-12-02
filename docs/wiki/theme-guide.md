# 零基础主题、配色与布局自定义指南（v6 JSON 规范）

> 本文面向**无编程基础**的用户。hkrime 已采用 **Classic Apple Style** 纯 Canvas 渲染引擎与统一的 **SF Symbols 风格矢量图标**，主题与键盘布局全部由 App 本地通过**强类型 JSON** 管理，彻底脱离旧版 `hakka.trime.yaml` 与 Rime 引擎。

---

## 一、主题与布局文件在哪？改完怎么生效？

| 自定义项 | 文件路径（均在 `/sdcard/hkrime/` 下） | 生效方式 |
|---|---|---|
| 全局尺寸、默认配色与自定义配色 | `theme.json`（可选） | 切一下配色或重启输入法（**无需部署引擎**） |
| 独立单套配色文件 | `themes/<名称>.json`（可选，放进去自动识别） | 切一下配色或重启输入法 |
| 自定义键盘布局（12 键/9 键/26 键等） | `keyboards/<布局ID>.json`（可选） | 重启输入法并在快捷面板 → 布局中选择 |
| 符号 / 表情 / 颜文字分类 | `symbols/<序号>_<分类名>.txt` | 重新打开符号面板即生效 |

> [!TIP]
> **零配置开箱即用**：什么文件都不建时，App 内置了 Classic Apple 浅色（`苹果浅色`）、Classic Apple 深色（`苹果深色`）、`暖纸护眼` 三套配色，以及 `客语 · 十二键`（`hakka_12key`）、`26键·标准拼音`、`9键·标准拼音`、`五笔·26键`、`笔画·五笔划`、`注音·大千键位`、`英文26键`、`数字` 全部 8 套键盘布局。  
> **支持注释与尾随逗号**：`theme.json` 和 `keyboards/*.json` 均支持 `//` 单行注释、`/* */` 块注释以及末尾多余逗号，手写容错极高！

---

## 二、5 分钟上手：调整键盘高度、圆角与字号

先看一眼键盘各区域对应的 `metrics`（尺寸）与 `palette`（语义色）参数位置：

![键盘 UI 尺寸与语义色参数速查图](../images/keyboard-ui-metrics-palette.png)

在 `/sdcard/hkrime/` 新建 `theme.json`（也可直接参考内置模板 [theme.sample.json](../../app/src/main/assets/app/theme.sample.json)），只写你想改的字段即可，其余自动沿用 Classic Apple 默认值：

```json
{
  // 修改键盘尺寸与圆角（单位：dp / sp）
  "metrics": {
    "heightPortrait": 250,   // 竖屏键盘总高度（建议 220~290）
    "heightLandscape": 200,  // 横屏键盘总高度（建议 180~230）
    "gapX": 4,               // 按键左右间距
    "gapY": 7,               // 按键上下间距
    "cornerRadius": 7,       // Classic Apple 按键圆角（7 = 经典 iOS，10 = 柔和圆角）
    "keyTextSize": 24,       // 主字符字号
    "longTextSize": 18,      // 多字标签字号
    "symbolTextSize": 10     // 角落长按小提示字号
  }
}
```

> [!NOTE]
> **空格键显示方案名**：可在 **设置 → 键盘 → 空格键显示方案名** 随时开关（默认开启，自动缩放字号、过长省略号截断，关闭后为空白极简空格键）。

---

## 三、零门槛做一套自己的配色方案

### 1. 直接写标准 `#RRGGBB` 色号（再也不用转 `0xff`！）

网上任意取色器复制出来的 `#RRGGBB`（或带透明度的 `#AARRGGBB`）都可以直接填进 JSON：

| 颜色 | 写法 | 说明 |
|---|---|---|
| 纯白 | `#FFFFFF` | 浅色普通键帽 |
| Classic Apple 浅灰底板 | `#D1D5DB` | 浅色键盘底板 |
| Classic Apple 深灰底板 | `#1C1C1E` | 深色键盘底板 |
| iOS 系统蓝 | `#007AFF` / `#0A84FF` | 浅/深色回车键与首候选高亮 |

### 2. 只需定义 10 个核心语义色，其余自动派生

在 `/sdcard/hkrime/theme.json` 的 `schemes` 里加一段，或单独存为 `/sdcard/hkrime/themes/sakura.json`：

```json
{
  "id": "sakura",
  "name": "樱花浅粉",
  "lightScheme": "sakura",
  "darkScheme": "dark",
  "palette": {
    "canvas": "#FCEEF2",       // 键盘底板背景色
    "bar": "#FDF5F7",          // 顶部候选栏 / 工具栏底色
    "preedit": "#FFFFFF",      // 左下角直角悬浮编码条底色
    "border": "#F0CFD9",       // 极细分割线颜色
    "key": "#FFFFFF",          // 普通字符/音素键帽底色
    "functional": "#F5D9E2",   // 功能键（退格/符号/123/标点列）底色
    "accent": "#D85C84",       // 主强调色（回车键、首位候选、选中态）
    "accentInk": "#FFFFFF",    // 强调键上的文字/图标色
    "ink": "#3A242B",          // 主文字与 SF 图标颜色
    "secondaryInk": "#9E7482"  // 候选读音注释与长按小字颜色
  }
}
```

保存后打开输入法快捷面板 → **配色**，就能看到「樱花浅粉」并一键切换！按键的按压反馈色、1dp 底部键帽立体投影、0.5dp 顶部高光以及展开面板/编辑/符号/剪切板/快捷面板配色都会**全部自动派生同步**。

---

## 四、进阶玩法：行式 JSON 自定义键盘布局

告别旧版 Trime 一维数组手算 `width` 凑 100% 和插假 `spacer` 撑行距！  
现在只需在 `/sdcard/hkrime/keyboards/<布局ID>.json` 按 **`rows`（行）** 写按键，**每行权重自动归一化为 100%**（完整模板见 [keyboard.sample.json](../../app/src/main/assets/app/keyboard.sample.json)）：

### 1. 全部支持的键盘类型（`type` 完整清单）

每个自定义布局都必须声明 `type`，系统按 `type` 严格匹配对应方案（严禁跨类型混选）：

| `type` 取值 | 类别 | 默认内置 ID | 说明与规范 |
|---|---|---|---|
| `12key` | 打字键盘 | `hakka_12key`（旧别名 `jiugong_simp`） | 12 键多键音码（如客语），按键必须写 `atoms`，配套方案须 `multi_key: true` |
| `9key` | 打字键盘 | `pinyin_9key` | 9 键 T9 多键拼音，按键必须写 `atoms`，配套方案须 `multi_key: true` |
| `qwerty` | 打字键盘 | `letter` | 26 键全键盘（全拼、双拼、通用方案默认类型） |
| `wubi` | 打字键盘 | `wubi_qwerty` | 五笔 26 键形码键盘 |
| `stroke` | 打字键盘 | `stroke_9key` | 五笔画键盘（横竖撇捺折 + 通配） |
| `bopomofo` | 打字键盘 | `bopomofo_kbd` | 注音大千键位（41 键 + 底行） |
| `english` | 工具键盘 | `english`（保护不可覆写） | 自建英文键盘须新起 ID（如 `my_en`），系统自动锁定 `asciiMode: 1` 与 `resetAsciiMode: true` |
| `number` | 工具键盘 | `number`（保护不可覆写） | 自建数字键盘须新起 ID（如 `my_num`），系统自动锁定 `asciiMode: 1` 与 `resetAsciiMode: true` |
| `<自定义type>` | 自定义 | 无（如 `chord`、`cangjie`） | 可自由发明新类型名，只需与配套 `*.schema.yaml` 的 `keyboard/type` 一致即可自动匹配 |

### 2. 布局文件顶层字段完整参考

| 字段 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `id` | 是 | — | 布局唯一英文 ID（不可与内置 `english`/`number` 重名），注册后自动生成切换键 `Keyboard_<id>` |
| `name` | 否 | 同 `id` | 在快捷面板「键盘布局」里显示的中文名称 |
| `type` | 是 | — | 见上表 9 类 `type` 取值 |
| `rows` | 是 | — | 二维数组（每项为一行按键数组，或 `{ "heightWeight": 1, "keys": [...] }`） |
| `asciiMode` | 否 | `0` | `0` = 中文组字模式，`1` = 英文/数字直出模式 |
| `resetAsciiMode` | 否 | `true` | 切到此键盘时是否重置中英文状态 |
| `asciiKeyboard` | 否 | `"english"` | 中文盘按中英切换键时跳往的英文键盘 ID |
| `fullShape` | 否 | `0` | `0` = 半角，`1` = 全角 |
| `horizontalGap` | 否 | 跟随主题 | 覆盖当前键盘按键左右间距（dp） |
| `verticalGap` | 否 | 跟随主题 | 覆盖当前键盘按键上下间距（dp） |
| `roundCorner` | 否 | 跟随主题 | 覆盖当前键盘按键圆角半径（dp） |

### 3. 单个按键字段完整参考

单键各字段在键帽上的对应位置、5 种 `role` 键帽角色以及行宽 `weight` 归一化示意如下：

![单键字段解剖、role 键帽角色与行宽权重对照图](../images/keyboard-key-anatomy-roles.png)

| 字段 | 作用 | 示例 |
|---|---|---|
| `label` | 按钮表面显示的文字 | `"abc"`、`"ng"` |
| `atoms` | **多键音素集合**（`12key`/`9key` 必填，严禁数字占位） | `["a", "b", "c"]` 或 `"a,b,c"` |
| `click` | 功能键名或直出标点（单字符可直接简写为字符串 `"q"`） | `"BackSpace"`、`"，"` |
| `long`（或 `longClick`） | 长按动作或符号 | `"！"`、`"paste"` |
| `composing` | 仅在输入编码中生效的动作（空闲态走 `click`） | `"delimiter"` |
| `hint` | 底部辅助提示小字 | `"1"` |
| `role` | 键帽语义外观角色（默认 `primary`，详见下表） | `"primary"` / `"functional"` / `"accent"` / `"ghost"` / `"spacer"` |
| `weight` | 同行相对宽度权重（默认 `1`，自动归一化为 100%） | `15`、`17`、`34` |
| `textSize` | 单独覆盖该按键文字字号（sp） | `20` |
| `sendBindings` | 是否向引擎发送修饰键绑定（Shift 键常用 `false`） | `false` |

#### `role` 键帽外观角色完整说明

`role` 用于将按键的语义外观与底层主题配色解耦，渲染器会自动映射到当前主题（含自动深色模式）的对应色槽：

| `role` 取值 | 别名 | 渲染样式与色槽 | 交互行为 | 典型用途 |
|---|---|---|---|---|
| `primary`（默认） | — | 主键帽底色 `key` + 主文字 `ink` + 底部投影 | 正常点击/长按 | 字母键、多键音素键、空格键 |
| `functional` | `func` | 功能键灰底 `funcKey` + 主文字 `ink` + 底部投影 | 正常点击/长按 | 退格、Shift、123、符号/地球、左右标点列 |
| `accent` | — | 强调色底 `accent` + 高对比文字 `accentInk`（如 iOS 蓝底白字） | 正常点击/长按 | 回车（`Return`）、发送、搜索 |
| `ghost` | `transparent` | **无底色、无投影**，仅显示文字或图标 | **可正常点击** | 极简透明按钮、自定义无框图标键 |
| `spacer` | — | 完全空白，不绘制背景与文字 | **不响应点击** | 26 键第二行左右缩进、对称排版留白（配合 `weight`） |

### 4. 示例：客语 · 十二键（`hakka_12key` Classic Apple 方案 B）

```json
{
  "id": "custom_hakka_12key",
  "name": "客语 · 自定义十二键",
  "type": "12key",
  "horizontalGap": 5,
  "verticalGap": 7,
  "rows": [
    [
      { "click": "，", "long": "-", "role": "functional", "weight": 15 },
      { "label": "nz", "atoms": ["nz"], "long": "@", "weight": 17 },
      { "label": "qt", "atoms": ["q", "t"], "long": "`", "weight": 17 },
      { "label": "abc", "atoms": ["a", "b", "c"], "long": "Keyboard_edit", "weight": 17 },
      { "label": "def", "atoms": ["d", "e", "f"], "long": "~", "weight": 17 },
      { "click": "BackSpace", "role": "functional", "weight": 17 }
    ],
    [
      { "click": "。", "long": "#", "role": "functional", "weight": 15 },
      { "label": "ng", "atoms": ["ng"], "long": "'", "weight": 17 },
      { "label": "ghi", "atoms": ["g", "h", "i"], "long": "=", "weight": 17 },
      { "label": "kl", "atoms": ["k", "l"], "long": "_", "weight": 17 },
      { "label": "mno", "atoms": ["m", "n", "o"], "long": "*", "weight": 17 },
      { "click": "！", "long": "/", "role": "functional", "weight": 17 }
    ],
    [
      { "click": "？", "long": "：", "role": "functional", "weight": 15 },
      { "label": "th", "atoms": ["th"], "long": "copy", "weight": 17 },
      { "label": "ps", "atoms": ["p", "s"], "long": "paste", "weight": 17 },
      { "label": "vur", "atoms": ["v", "u", "r"], "long": "cut", "weight": 17 },
      { "label": "zj", "atoms": ["z", "j"], "long": "[]{Left}", "weight": 17 },
      { "click": "、", "role": "functional", "weight": 17 }
    ],
    [
      { "click": "Keyboard_bqrw", "long": "Menu", "role": "functional", "weight": 15 },
      { "click": "Keyboard_number", "role": "functional", "weight": 17 },
      { "click": "space", "weight": 34 },
      { "click": "Keyboard_en", "composing": "delimiter", "long": "IME_switch", "role": "functional", "weight": 17 },
      { "click": "Return", "role": "accent", "weight": 17 }
    ]
  ]
}
```

> [!CAUTION]
> **内置英文 / 数字保护与 `type` 规范**：
> - `12key`/`9key` 多键布局必须使用 `atoms`，严禁旧式 `send: "2"` 数字占位写法。
> - 内置 `english` / `number` 不允许同名覆写；如需自定义，请新建 ID（如 `my_num`、`my_en`）并声明 `"type": "number"` 或 `"type": "english"`，通过 `Keyboard_my_num` 调用。

---

## 五、全部内置功能键名速查表（填在 `click` 或 `long`）

#### A. 核心打字与翻页键

| 键名 | 显示样式 | 功能说明 |
|---|---|---|
| `space` | 方案名 / 留白 | 上屏首选词或输入空格（可在设置中开关显示方案名） |
| `BackSpace` | SF 退格图标 | 删除前一个字符或编码（支持长按连删） |
| `Return` | SF 回车图标 / 动作文字 | 换行、搜索、确认或发送（`accent` 角色自动高亮蓝色） |
| `Shift_L` | SF Shift 图标（三态） | 大小写切换 / 锁定 |
| `Escape` | 重输 | 清空当前未上屏编码 |
| `delimiter` | 分词 | 插入分词符 `'`（也可写在 `composing: "delimiter"`） |
| `num_0` ～ `num_9` | `0` ～ `9` | 数字键盘专用直出数字键（绕过引擎直接上屏） |

#### B. 光标与剪贴板编辑键

| 键名 | 功能说明 |
|---|---|
| `Left` / `Right` / `Up` / `Down` | 光标方向移动（左右支持长按连移） |
| `Home` / `End` | 跳到行首 / 行尾 |
| `select_all` / `copy` / `cut` / `paste` / `undo` / `redo` | 全选 / 复制 / 剪切 / 粘贴 / 撤销 / 重做 |

#### C. 键盘、面板与模式切换键

| 键名 | 显示样式 | 功能说明 |
|---|---|---|
| `Keyboard_default` / `Keyboard_last` | 返回 / 后退 | 返回主键盘 / 上一个键盘 |
| `Keyboard_cn_en` / `Keyboard_en` / `Keyboard_cn` | SF 地球图标 | 中英双态切换（输入态若设 `composing: "delimiter"` 自动切「分词」） |
| `Keyboard_number` | 123 | 切换到内置数字键盘 |
| `Keyboard_edit` | 编辑 | 打开内置文字编辑面板 |
| `Keyboard_clipboard` | 剪贴板 | 打开剪贴板历史面板 |
| `Keyboard_bcfh` / `Keyboard_symbols` / `Keyboard_bqrw` | SF 表情符号图标 | 打开内置符号/表情面板 |
| `Keyboard_emoji` / `Keyboard_kaomoji` | 🙂 / `^_^` | 打开符号面板并直达 Emoji / 颜文字页签 |
| `Keyboard_<xxx>` | 自动取布局名 | 切换到用户在 `keyboards/<xxx>.json` 新建的自定义键盘 |
| `Menu` / `Color_switch` / `IME_switch` | 菜单 / 配色 / 切输入法 | 呼出快捷面板 / 配色面板 / 系统输入法切换器 |

---

## 六、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 改完 `theme.json` 没变化 | 放错目录或 JSON 括号未闭合 | 确认路径为 `/sdcard/hkrime/theme.json`，保存后重选配色或重启输入法 |
| 配色列表里没出现新配色 | 色号格式不对或放在 `themes/` 下但后缀不是 `.json` | 确认色号为 `#RRGGBB` / `#AARRGGBB`，文件后缀为 `.json` |
| 自定义布局没有出现在布局列表 | 缺少 `id` / `type` / `rows`，或 `type` 与当前方案不匹配 | 确认 JSON 顶层含 `id`、`type`（如 `"12key"`）和 `rows` 数组，并在快捷面板 → 布局里选中 |
| 老版本里的 `hakka.trime.yaml` 改了无效 | v6 已彻底迁移到 JSON 主题与 Kotlin DSL | 请改用 `/sdcard/hkrime/theme.json` 与 `/sdcard/hkrime/keyboards/*.json` |
