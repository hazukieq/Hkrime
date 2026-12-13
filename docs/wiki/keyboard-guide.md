# 自定义键盘布局指南（Kotlin DSL 规范）

> hkrime 的键盘布局采用**强类型 Kotlin DSL**（`KeyboardSpec`）在工程内编译声明，单遍直排渲染、零运行时解析开销；外观配色与尺寸则继续由 `/sdcard/hkrime/theme.json` 管理，两者彻底解耦。
>
> **不想手写代码？** 可直接用浏览器打开项目自带的可视化配置工坊 **[`tools/config-studio/index.html`](../../tools/config-studio/index.html)**，切换到 **「键盘构建 (DSL)」** 标签页，通过拖拽按键、调整权重与侧边栏参数，一键导出可直接编译的 Kotlin DSL 与注册代码。

---

## 一、快速了解：自定义键盘的 3 个核心文件

在 hkrime 中新增或定制一套键盘布局，只需要关注以下 3 处：

| 步骤 | 文件位置 | 作用 |
|---|---|---|
| **1. 定义布局 DSL** | `hkrime/app/src/main/java/com/hazukieq/hkrime/ui/keyboard/BuiltinKeyboardSpecs.kt` | 用 `keyboard(...) { ... }` 声明行、按键、权重、音素集与侧边栏，并在 `byId()` 中注册映射 |
| **2. 注册布局目录** | `hkrime/app/src/main/java/com/hazukieq/hkrime/ime/keyboard/BuiltinKeyboards.kt` | 在 `typingCatalog` 中登记 `LayoutInfo(id, name, type)`，让设置页与方案自动发现 |
| **3. 方案绑定类型** | `/sdcard/hkrime/schemas/<你的方案>.schema.yaml` | 在 `keyboard:` 节点声明 `type` 与 `default_layout`，即可自动匹配该键盘 |

---

## 二、可视化构建工作流（推荐：配置工坊）

1. 用任意现代浏览器打开 **`hkrime/tools/config-studio/index.html`**，点击顶部 **「键盘构建 (DSL)」**。
2. 在画布上方任选一套内置模板作为起点（客语 12 键 / 9 键拼音 / 26 键拼音 / 五笔 / 五笔画 / 注音 / 英文 / 数字）。
3. **可视化编辑**：
   - 从左侧 **组件面板 (Palette)** 点击或直接拖拽按键到任意行；
   - 在手机等比画布中直接拖拽排序、跨行移动，点击任意键在右侧 **Inspector** 编辑 `label`、`weight`、`atoms`、`click`、`long`、`composing`、`hint`、`role`；
   - 非 26 键布局可在右侧 **布局属性** 中勾选 **「左侧系统保留列（`SyllableSidebarSpec`）」**，自定义起始行、结束行与宽度占比（`10% ~ 24%`）。
4. 画布下方实时输出通过规范校验的 **Kotlin DSL**，点击 **「接入注册代码」** 即可查看对应的 `byId`、`typingCatalog` 与 `*.schema.yaml` 绑定片段，支持一键复制或下载 `.kt` 文件。

---

## 三、`KeyboardSpec` Kotlin DSL 语法速查

完整 DSL 定义位于 `app/src/main/java/com/hazukieq/hkrime/ui/keyboard/KeyboardSpec.kt`。

### 1. 顶层 `keyboard { ... }` 属性

| 属性 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `id` | `String` | 必填 | 键盘唯一标识（小写字母/数字/下划线，禁止覆写 `english` / `number`） |
| `name` | `String` | 必填 | 设置页显示的中文名称 |
| `type` | `String` | 必填 | 键盘类型：内置常量 `TYPE_12KEY` / `TYPE_9KEY` / `TYPE_QWERTY` / `TYPE_WUBI` / `TYPE_STROKE` / `TYPE_BOPOMOFO` / `TYPE_PHYSIC`（显式外设物理键盘标识，仅用于方案 `compatible_types` 声明），或任意自定义字符串（如 `"14key"`） |
| `asciiMode` | `Int` | `0` | `0` = 中文/Rime 输入态，`1` = 英文/直出态 |
| `resetAsciiMode` | `Boolean` | `true` | 切回该键盘时是否重置 `ascii_mode` |
| `asciiKeyboard` | `String?` | `"english"` | 中英切换时对应的英文键盘 ID（`asciiMode = 1` 时设为 `null`） |
| `horizontalGap` | `Int?` | `null` | 覆盖主题的按键左右间距（dp），`null` 表示跟随 `theme.json` |
| `verticalGap` | `Int?` | `null` | 覆盖主题的按键上下间距（dp） |
| `roundCorner` | `Float?` | `null` | 覆盖主题的按键圆角（dp） |
| `syllableSidebar` | `SyllableSidebarSpec?` | `null` | 左侧系统保留列（空闲显示滚动标点，输入态自动切换为音节/首拼推进列），仅非 26 键生效 |

### 2. 行与按键构建函数（`row(heightWeight = 1f) { ... }`）

同一行内所有按键的 `weight` 会**自动归一化为 100%**（开启 `syllableSidebar` 的行则自动按 `100% - widthPercent` 归一化），无需手算凑整数。

| 函数 | 默认 `KeyRole` | 典型用途与参数 |
|---|---|---|
| `atoms(label, atoms, long, weight, role)` | `PRIMARY` | **多键音素键（推荐）**：`atoms` 为逗号分隔的音素集合，如 `atoms("abc", "a,b,c", long = "2", weight = 17.5f)` |
| `key(click, long, composing, hint, weight, role, textSize, sendBindings)` | `PRIMARY` | 普通字符键、预设键或标点键，如 `key("q", long = "1")`、`key("t9_2", long = "2", weight = 23f)` |
| `func(click, long, composing, hint, weight, sendBindings)` | `FUNCTIONAL` | 功能键灰底帽，如 `func("BackSpace", weight = 15f)`、`func("Shift_L", weight = 13f, sendBindings = false)` |
| `accent(click, long, composing, weight)` | `ACCENT` | 主强调动作键（iOS 蓝底白字），如 `accent("Return", weight = 15f)` |
| `ghost(click, long, weight)` | `GHOST` | 透明无底色按键（仅显文字/图标，可点击） |
| `space(weight = 2f)` | `PRIMARY` | 空格键简写，等价于 `key(click = "space", weight = weight)` |
| `spacer(weight = 0.5f)` | `SPACER` | 纯横向留白占位（不绘制、不响应点击，用于 26 键第二行缩进） |

![键盘按键解剖与 5 种角色示意图](../images/keyboard-key-anatomy-roles.png)

### 3. 常用内置预设键 ID 速查

以下预设键已在 `BuiltinKeyboards.registerPresetKeys()` 中自动注册，可直接传给 `key(...)` / `func(...)` / `accent(...)`：

| 分类 | 可用 `click` / `long` / `composing` 标识 |
|---|---|
| **核心输入** | `space`、`BackSpace`、`Return`、`Shift_L`、`Escape`（重输）、`delimiter`（分词 `'`） |
| **键盘与面板切换** | `Keyboard_symbols` / `Keyboard_bqrw`（符号面板）、`Keyboard_emoji`、`Keyboard_kaomoji`、`Keyboard_number`（123 数字）、`Keyboard_en` / `Keyboard_cn` / `Keyboard_cn_en`（中英切换）、`Keyboard_default`（返回主键盘）、`Keyboard_edit`（编辑面板）、`Keyboard_clipboard`（剪贴板）、`Menu`（方案菜单）、`IME_switch`（切换输入法） |
| **光标与剪贴板** | `Left`、`Right`、`Up`、`Down`、`Home`、`End`、`select_all`、`copy`、`cut`、`paste`、`undo`、`redo` |
| **内置多键 / 笔画 / 数字** | `t9_1`..`t9_9`（T9 9 键）、`stroke_h` / `stroke_s` / `stroke_p` / `stroke_n` / `stroke_z` / `stroke_wild`（五笔画）、`num_0`..`num_9`（直出数字）、`bopo_*`（大千注音） |
| **组合宏写法** | `[]{Left}`、`(){Left}`、`{}{Left}`、`【】{Left}`（输入成对括号并自动左移光标） |

---

## 四、完整示例

### 示例 1：自定义 14 键方言多键键盘（含左侧系统保留侧边栏）

适合想在 12 键基础上多拆出 2 个独立音素键、同时保留系统左侧「标点 / 音节推进」侧边栏的方言方案。

**第 1 步**：在 `BuiltinKeyboardSpecs.kt` 中新增属性并登记到 `byId`：

```kotlin
/** 客语 · 十四键扩展（左侧 14% 保留侧边栏 + 4 行自定义音素网格） */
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

并在同文件底部的 `byId(canonicalId: String)` 中补充一行：

```kotlin
"hakka_14key" -> hakka14Key
```

**第 2 步**：在 `BuiltinKeyboards.kt` 的 `typingCatalog` 中新增一条元数据：

```kotlin
KeyboardLayoutResolver.LayoutInfo("hakka_14key", "客语 · 十四键", "14key"),
```

**第 3 步**：在方案文件 `/sdcard/hkrime/schemas/hakka.schema.yaml` 中声明兼容类型（或设为默认布局）：

```yaml
keyboard:
  type: 14key
  default_layout: hakka_14key
  compatible_types: [14key, 12key, qwerty]
```

> [!TIP]
> **全方案自动适配多键引擎**：只要按键使用 `atoms(...)` 声明了多音素集合，hkrime 的通用多键管线（`core/multikey/`）与原生 ONCT 解码器会自动按运行时 `token_atoms` 计算 `keyAmbiguity`，无需修改任何 C++ 或多键控制器代码即可开箱获得逐段确认、侧边栏音节推进、长句加速与 DEL 逐级撤回能力！

---

### 示例 2：带顶部独立数字行的 26 键键盘

适合喜欢 5 行全键盘、免切换输入数字的 26 键拼音或双拼用户：

```kotlin
/** 26 键 · 五行带数字行 */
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

同样在 `BuiltinKeyboardSpecs.byId` 注册 `"qwerty_numrow" -> qwertyWithNumbers`，并在 `BuiltinKeyboards.typingCatalog` 中登记 `LayoutInfo("qwerty_numrow", "26键·带数字行", KeyboardLayoutResolver.TYPE_QWERTY)`，编译安装后即可在 **设置 → 键盘布局** 中为任意 26 键方案一键切换！

---

## 五、编译与装机验证

修改 Kotlin DSL 后，在 `hkrime/` 目录下重新编译并安装即可立即生效：

```bash
cd hkrime
JAVA_HOME=$HOME/openjdk/openjdk17 ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/trime-3.2.7-debug.apk
```

---

## 六、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 设置页布局列表看不到新键盘 | 漏掉了 `BuiltinKeyboards.typingCatalog` 注册，或当前方案的 `keyboard/type` / `compatible_types` 未包含该 `type` | 检查 `BuiltinKeyboards.kt` 中的 `type` 与方案 YAML 中的 `keyboard/type` 是否完全一致（全小写） |
| 多键按键按下没出音节或报错 | 错把多键音素写进 `click`（如旧式数字 `1`..`9`）而不是 `atoms` | 多键音素键必须使用 `atoms("标签", "a,b,c")` 声明 |
| 左侧系统侧边栏把第一列按键挤变形 | 开启 `syllableSidebar` 后仍在 `row` 里手动放了左侧标点键 | 开启 `syllableSidebar` 时，`startRow..endRow` 的 `row { ... }` 里**不要**再放左侧标点键，系统会自动留出 `widthPercent` 槽位 |
| 某一行按键看起来太高或太矮 | 5 行键盘未适当调小数字行 `heightWeight` | 可通过 `row(heightWeight = 0.82f) { ... }` 微调单行相对高度 |
