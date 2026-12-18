# 零基础主题、配色与符号自定义指南（v6 JSON 规范）

> 本文面向**无编程基础**的用户。hkrime 采用 **Classic Apple Style** 纯 Canvas 渲染引擎与统一的 **SF Symbols 风格矢量图标**，主题与配色由 App 本地通过**强类型 JSON** 管理，彻底脱离旧版 `hakka.trime.yaml` 与 Rime 引擎；内置键盘布局则由 App Kotlin DSL 统一维护。

---

## 一、主题与面板文件在哪？改完怎么生效？

| 自定义项 | 文件路径（均在 `/sdcard/hkrime/` 下） | 生效方式 |
|---|---|---|
| 全局尺寸、默认配色与自定义配色 | `theme.json`（可选） | 切一下配色或重启输入法（**无需部署引擎**） |
| 独立单套配色文件 | `themes/<名称>.json`（可选，放进去自动识别） | 切一下配色或重启输入法 |
| 符号 / 表情 / 颜文字分类 | `symbols/<序号>_<分类名>.txt` | 重新打开符号面板即生效 |

> [!TIP]
> **零配置开箱即用**：什么文件都不建时，App 内置 **8 套配色**（`default` 苹果浅色、`dark` 苹果深色、`classic` 暖纸护眼、`sakura` 樱花浅粉、`matcha` 抹茶青绿、`classic_blue` 经典白蓝、`github` GitHub、`md3` Material 3，浅色方案在系统深色模式下均会自动派生高对比度深色色板），以及 `客语 · 十二键`（`hakka_12key`）、`26键·标准拼音`、`9键·标准拼音`、`五笔·26键`、`笔画·五笔划`、`注音·大千键位`、`英文26键`、`数字` 全部 8 套内置键盘布局。  
> **支持注释与尾随逗号**：`theme.json` 和 `themes/*.json` 均支持 `//` 单行注释、`/* */` 块注释以及末尾多余逗号，手写容错极高！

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
> **空格键显示方案名**：可在 **设置 → 输入与按键 → 空格键显示方案名** 随时开关（默认开启，自动缩放字号、过长省略号截断，关闭后为空白极简空格键）。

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

在 `/sdcard/hkrime/theme.json` 的 `schemes` 里加一段，或单独存为 `/sdcard/hkrime/themes/ocean.json`：

```json
{
  "id": "ocean",
  "name": "海洋浅蓝",
  "lightScheme": "ocean",
  "darkScheme": "dark",
  "palette": {
    "canvas": "#DCE7F5",       // 键盘底板背景色
    "bar": "#EBF2FA",          // 顶部候选栏 / 工具栏底色
    "preedit": "#FFFFFF",      // 左下角悬浮编码条底色
    "border": "#C5D6EC",       // 极细分割线颜色
    "key": "#FFFFFF",          // 普通字符/音素键帽底色
    "functional": "#CFDDF0",   // 功能键（退格/符号/123/标点列）底色
    "accent": "#0066CC",       // 主强调色（回车键、首位候选、选中态）
    "accentInk": "#FFFFFF",    // 强调键上的文字/图标色
    "ink": "#162A42",          // 主文字与 SF 图标颜色
    "secondaryInk": "#5C7596"  // 候选读音注释与长按小字颜色
  }
}
```

保存后打开输入法快捷面板 → **配色**（或 **设置 → 外观与配色**），就能看到「海洋浅蓝」并一键切换！按键的按压反馈色、1dp 底部键帽立体投影、0.5dp 顶部高光以及展开面板/编辑/符号/剪切板/快捷面板配色都会**全部自动派生同步**。

---

## 四、内置键盘布局与自定义符号词库

### 1. 内置键盘布局类型（`[schema].layouts` 匹配表）

在方案的 `schemas/*.toml` 中通过 `[schema]` 的 `layouts` 与 `default_layout` 声明键盘类型，系统会自动匹配对应的内置布局（严禁跨类型混选）：

| `layouts` 取值 | 内置布局 ID | 说明 |
|---|---|---|
| `12key` | `hakka_12key`（旧别名 `jiugong_simp`） | 12 键多键音码（左侧固定标点/音节推进侧边栏） |
| `9key` | `pinyin_9key` | 9 键 T9 多键拼音（左侧固定标点/音节推进侧边栏） |
| `qwerty` | `letter` | 26 键全键盘（全拼、双拼、通用方案默认类型） |
| `wubi` | `wubi_qwerty` | 五笔 26 键形码键盘 |
| `stroke` | `stroke_9key` | 五笔画键盘（横竖撇捺折 + 通配） |
| `bopomofo` | `bopomofo_kbd` | 注音大千键位 |
| `english` / `number` | `english` / `number` | 内置工具键盘（自动锁定英文/数字直出模式） |

> [!TIP]
> 需要自定义新键位（如 14 键方言多键或 5 行带数字行 26 键）？请阅读 [自定义键盘布局指南（Kotlin DSL）](keyboard-guide.md)，并使用可视化配置工坊 `tools/config-studio/index.html` 拖拽构建并一键导出 Kotlin DSL。

### 2. 自定义符号 / 表情 / 颜文字分类

在 `/sdcard/hkrime/symbols/` 目录新建 `<序号>_<分类名>.txt`（例如 `09_常用短语.txt`），每行写一个符号或短语，重新打开键盘符号面板就会自动出现新标签页；也可以在 **设置 → 符号表情** 中管理符号分类。

---

## 五、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 改完 `theme.json` 没变化 | 放错目录或 JSON 括号未闭合 | 确认路径为 `/sdcard/hkrime/theme.json`，保存后重选配色或重启输入法 |
| 配色列表里没出现新配色 | 色号格式不对或放在 `themes/` 下但后缀不是 `.json` | 确认色号为 `#RRGGBB` / `#AARRGGBB`，文件后缀为 `.json` |
| 老版本里的 `hakka.trime.yaml` 改了无效 | v6 已彻底迁移到 JSON 主题与内置 Kotlin DSL 布局 | 请改用 `/sdcard/hkrime/theme.json` 或 `/sdcard/hkrime/themes/*.json` |
