# 自定义键盘布局指南（Kotlin DSL）

hkrime 的键盘布局采用强类型 Kotlin DSL（`KeyboardSpec`）声明，外观配色与尺寸由 `/sdcard/hkrime/theme.json` 独立控制。

> [!TIP]
> 可用浏览器直接打开项目自带的可视化配置工坊 **[`tools/config-studio/index.html`](../../tools/config-studio/index.html)**，切换到 **「键盘构建 (DSL)」** 拖拽编辑按键并一键导出 Kotlin DSL 与注册代码。

---

## 一、涉及的 3 个位置

| 步骤 | 文件路径 | 作用 |
|---|---|---|
| **1. 定义布局 DSL** | `hkrime/app/src/main/java/com/hazukieq/hkrime/ui/keyboard/BuiltinKeyboardSpecs.kt` | 用 `keyboard(...) { ... }` 声明行、按键、权重、音素集与侧边栏，并在 `byId()` 中注册 |
| **2. 注册布局目录** | `hkrime/app/src/main/java/com/hazukieq/hkrime/ime/keyboard/BuiltinKeyboards.kt` | 在 `typingCatalog` 中登记 `LayoutInfo(id, name, type)` |
| **3. 方案绑定类型** | `/sdcard/hkrime/schemas/<方案>.toml` | 在 `[schema]` 中声明 `layouts` 与 `default_layout` |

---

## 二、可视化构建流程（推荐）

1. 打开 `hkrime/tools/config-studio/index.html`，切到 **「键盘构建 (DSL)」**。
2. 选择任意内置模板作为起点，从左侧组件面板拖拽或点击添加按键。
3. 点击画布按键在右侧 **Inspector** 编辑 `label`、`weight`、`atoms`、`click`、`long`、`composing`、`hint`、`role`；非 26 键可勾选 **「左侧系统保留列（`SyllableSidebarSpec`）」** 并设置起止行与宽度占比（`10% ~ 24%`）。
4. 在下方复制或下载生成的 **KeyboardSpec DSL** 与 **接入注册代码**。

---

## 三、`KeyboardSpec` 语法速查

完整定义见 `app/src/main/java/com/hazukieq/hkrime/ui/keyboard/KeyboardSpec.kt`。

### 1. 顶层 `keyboard { ... }` 属性

| 属性 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `id` | `String` | 必填 | 键盘唯一标识（小写字母/数字/下划线，不可覆盖 `english` / `number`） |
| `name` | `String` | 必填 | 设置页显示名称 |
| `type` | `String` | 必填 | `TYPE_12KEY` / `TYPE_9KEY` / `TYPE_QWERTY` / `TYPE_WUBI` / `TYPE_STROKE` / `TYPE_BOPOMOFO`，或自定义字符串（如 `"14key"`） |
| `asciiMode` | `Int` | `0` | `0` = 中文/方案输入态，`1` = 英文直出态 |
| `resetAsciiMode` | `Boolean` | `true` | 切回该键盘时是否重置 `ascii_mode` |
| `asciiKeyboard` | `String?` | `"english"` | 中英切换对应的英文键盘 ID（`asciiMode = 1` 时为 `null`） |
| `horizontalGap` | `Int?` | `null` | 覆盖主题左右间距（dp），`null` 跟随 `theme.json` |
| `verticalGap` | `Int?` | `null` | 覆盖主题上下间距（dp） |
| `roundCorner` | `Float?` | `null` | 覆盖主题圆角（dp） |
| `syllableSidebar` | `SyllableSidebarSpec?` | `null` | 左侧系统保留列（空闲显示标点，输入态切换为音节推进列），仅非 26 键生效 |

### 2. 行与按键构建函数（`row(heightWeight = 1f) { ... }`）

同一行内按键的 `weight` 会自动归一化为 100%（开启 `syllableSidebar` 的行按 `100% - widthPercent` 归一化）。

| 函数 | 默认 `KeyRole` | 用途与参数 |
|---|---|---|
| `atoms(label, atoms, long, weight, role)` | `PRIMARY` | 多键音素键：`atoms` 为逗号分隔音素集，如 `atoms("abc", "a,b,c", long = "2", weight = 17.5f)` |
| `key(click, long, composing, hint, weight, role, textSize, sendBindings)` | `PRIMARY` | 普通字符键、预设键或标点键，如 `key("q", long = "1")` |
| `func(click, long, composing, hint, weight, sendBindings)` | `FUNCTIONAL` | 功能键灰底帽，如 `func("BackSpace", weight = 15f)` |
| `accent(click, long, composing, weight)` | `ACCENT` | 主强调动作键，如 `accent("Return", weight = 15f)` |
| `ghost(click, long, weight)` | `GHOST` | 无底色透明按键（仅显文字/图标，可点击） |
| `space(weight = 2f)` | `PRIMARY` | 空格键简写 |
| `spacer(weight = 0.5f)` | `SPACER` | 纯横向留白占位（不绘制、不响应点击） |

![键盘按键解剖与 5 种角色示意图](../images/keyboard-key-anatomy-roles.png)

### 3. 常用内置预设键 ID

| 分类 | 可用标识 |
|---|---|
| **核心输入** | `space`、`BackSpace`、`Return`、`Shift_L`、`Escape`、`delimiter`（分词 `'`） |
| **键盘与面板** | `Keyboard_symbols`、`Keyboard_emoji`、`Keyboard_kaomoji`、`Keyboard_number`、`Keyboard_en`、`Keyboard_cn`、`Keyboard_default`、`Keyboard_edit`、`Keyboard_clipboard`、`Menu`、`IME_switch` |
| **光标与编辑** | `Left`、`Right`、`Up`、`Down`、`Home`、`End`、`select_all`、`copy`、`cut`、`paste`、`undo`、`redo` |
| **多键 / 笔画 / 数字** | `t9_1`..`t9_9`、`stroke_h` / `stroke_s` / `stroke_p` / `stroke_n` / `stroke_z` / `stroke_wild`、`num_0`..`num_9`、`bopo_*` |
| **成对符号宏** | `[]{Left}`、`(){Left}`、`{}{Left}`、`【】{Left}` |

---

## 四、完整示例

### 示例 1：自定义 14 键方言多键键盘

**第 1 步**：在 `BuiltinKeyboardSpecs.kt` 中定义并登记到 `byId`：

```kotlin
val hakka14Key: KeyboardSpec by lazy {
    keyboard(id = "hakka_14key", name = "客语 · 十四键", type = "14key") {
        horizontalGap = 5
        verticalGap = 8
        syllableSidebar = SyllableSidebarSpec(enabled = true, startRow = 0, endRow = 2, widthPercent = 14f)
        row {
            atoms("nz", "nz", long = "@", weight = 14.5f)
            atoms("q", "q", long = "`", weight = 14.5f)
            atoms("t", "t", long = "~", weight = 14.5f)
            atoms("abc", "a,b,c", long = "Keyboard_edit", weight = 14.5f)
            atoms("def", "d,e,f", long = "#", weight = 14.5f)
            func("BackSpace", weight = 13.5f)
        }
        row {
            atoms("ng", "ng", long = "'", weight = 14.5f)
            atoms("ghi", "g,h,i", long = "=", weight = 14.5f)
            atoms("k", "k", long = "_", weight = 14.5f)
            atoms("l", "l", long = "+", weight = 14.5f)
            atoms("mno", "m,n,o", long = "*", weight = 14.5f)
            func("！", long = "/", weight = 13.5f)
        }
        row {
            atoms("th", "th", long = "copy", weight = 17.5f)
            atoms("ps", "p,s", long = "paste", weight = 17.5f)
            atoms("vur", "v,u,r", long = "cut", weight = 17.5f)
            atoms("zj", "z,j", long = "[]{Left}", weight = 17.5f)
            func("、", long = "Escape", weight = 16f)
        }
        row {
            func("Keyboard_symbols", long = "Menu", weight = 14f)
            func("Keyboard_number", weight = 16f)
            space(weight = 38f)
            func("Keyboard_en", composing = "delimiter", long = "IME_switch", weight = 16f)
            accent("Return", weight = 16f)
        }
    }
}
```

在 `byId(canonicalId: String)` 中补充 `"hakka_14key" -> hakka14Key`。

**第 2 步**：在 `BuiltinKeyboards.kt` 的 `typingCatalog` 中登记：

```kotlin
KeyboardLayoutResolver.LayoutInfo("hakka_14key", "客语 · 十四键", "14key"),
```

**第 3 步**：在 `/sdcard/hkrime/schemas/hakka.toml` 的 `[schema]` 中绑定类型：

```toml
[schema]
layouts = ["14key", "12key", "qwerty", "physic"]
default_layout = "hakka_14key"
```

> [!TIP]
> 凡是通过 `atoms(...)` 声明多音素集合的布局，通用多键管线与核心解码器会自动按运行时 `token_atoms` 适配逐段确认、侧边栏推进与 DEL 逐级撤回，无需修改解码代码。

### 示例 2：带独立数字行的 26 键键盘

```kotlin
val qwertyWithNumbers: KeyboardSpec by lazy {
    keyboard(id = "qwerty_numrow", name = "26键·带数字行", type = KeyboardLayoutResolver.TYPE_QWERTY) {
        horizontalGap = 4
        verticalGap = 6
        row(heightWeight = 0.82f) {
            for (d in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")) {
                func("num_$d")
            }
        }
        row {
            key("q", long = "`"); key("w", long = "@"); key("e", long = "#")
            key("r", long = "$"); key("t", long = "%"); key("y", long = "^")
            key("u", long = "&"); key("i", long = "*"); key("o", long = "(){Left}")
            key("p", long = "|")
        }
        row {
            spacer(0.5f)
            key("a", long = "!"); key("s", long = "~"); key("d", long = "-")
            key("f", long = "_"); key("g", long = "\\"); key("h", long = "[]{Left}")
            key("j", long = "{}{Left}"); key("k", long = ":"); key("l", long = ";")
            spacer(0.5f)
        }
        row {
            func("Shift_L", weight = 13f, sendBindings = false)
            key("z", long = "?", weight = 10f); key("x", long = "cut", weight = 10f)
            key("c", long = "copy", weight = 10f); key("v", long = "paste", weight = 10f)
            key("b", long = "/", weight = 10f); key("n", long = "\"", weight = 10f)
            key("m", long = "'", weight = 10f)
            func("BackSpace", weight = 17f)
        }
        row {
            func("Keyboard_number", long = "Keyboard_symbols", weight = 14f)
            key(",", long = "Keyboard_edit", weight = 10f)
            space(weight = 35f)
            key(".", long = ">", weight = 10f)
            func("Keyboard_en", long = "Menu", weight = 14f)
            accent("Return", weight = 17f)
        }
    }
}
```

同样在 `BuiltinKeyboardSpecs.byId` 与 `BuiltinKeyboards.typingCatalog` 注册即可。

---

## 五、编译与装机

```bash
cd hkrime
JAVA_HOME=$HOME/openjdk/openjdk17 ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/trime-3.2.7-debug.apk
```

---

## 六、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 设置页看不到新键盘 | 未登记到 `typingCatalog`，或方案 `[schema].layouts` 未包含该 `type` | 确认 `BuiltinKeyboards.kt` 的 `type` 与方案 TOML `layouts` 一致（全小写） |
| 多键按下不出音节 | 未用 `atoms` 声明音素集 | 多键音素键必须使用 `atoms("标签", "a,b,c")` |
| 侧边栏挤压第一列按键 | 开启 `syllableSidebar` 后仍在 `row` 里放了左侧标点键 | `startRow..endRow` 内不要手写左侧标点键，系统会自动预留槽位 |
| 数字行过高 | 未调整单行高度权重 | 使用 `row(heightWeight = 0.82f) { ... }` 微调 |
