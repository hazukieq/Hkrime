# 主题、配色与符号自定义指南

hkrime 使用纯 Canvas 渲染与 JSON 主题配置管理外观尺寸与色板，修改后无需部署引擎。

---

## 一、配置文件与生效方式

| 自定义项 | 路径（位于 `/sdcard/hkrime/` 下） | 生效方式 |
|---|---|---|
| 全局尺寸与配色 | `theme.json` | 重新选择配色或重启输入法 |
| 独立配色文件 | `themes/<名称>.json` | 重新选择配色或重启输入法 |
| 符号分类词库 | `symbols/<序号>_<分类名>.txt` | 重新打开符号面板 |

> [!TIP]
> 内置 **8 套配色**（`default`、`dark`、`classic`、`sakura`、`matcha`、`classic_blue`、`github`、`md3`，浅色配色开启跟随深色模式后会自动派生深色色板）及 8 套常用键盘布局，开箱即用。`theme.json` 与 `themes/*.json` 均支持 `//`、`/* */` 注释及尾随逗号。

---

## 二、调整键盘高度、圆角与字号

下图展示了各区域对应的 `metrics`（尺寸）与 `palette`（语义色）参数位置：

![键盘 UI 尺寸与语义色参数速查图](../images/keyboard-ui-metrics-palette.png)

在 `/sdcard/hkrime/` 新建 `theme.json`（参考 [theme.sample.json](../../app/src/main/assets/app/theme.sample.json)），仅填写需要修改的字段：

```json
{
  // 键盘尺寸与圆角（单位：dp / sp）
  "metrics": {
    "heightPortrait": 250,   // 竖屏总高度（建议 220~290）
    "heightLandscape": 200,  // 横屏总高度（建议 180~230）
    "gapX": 4,               // 按键左右间距
    "gapY": 7,               // 按键上下间距
    "cornerRadius": 7,       // 按键圆角
    "keyTextSize": 24,       // 主字符字号
    "longTextSize": 18,      // 多字标签字号
    "symbolTextSize": 10     // 角落长按提示字号
  }
}
```

> [!NOTE]
> 可在 **设置 → 输入与按键 → 空格键显示方案名** 开关空格键上的方案名显示。

---

## 三、自定义配色方案

### 1. 常用 `#RRGGBB` 色号示例

支持标准 `#RRGGBB` 与带透明度的 `#AARRGGBB`：

| 颜色 | 色号 | 用途 |
|---|---|---|
| 纯白 | `#FFFFFF` | 浅色普通键帽 |
| 浅灰底板 | `#D1D5DB` | 浅色键盘底板 |
| 深灰底板 | `#1C1C1E` | 深色键盘底板 |
| 强调蓝 | `#007AFF` / `#0A84FF` | 浅/深色回车键与首候选高亮 |

### 2. 定义 10 个核心语义色

在 `/sdcard/hkrime/themes/ocean.json` 中写入（或在 `theme.json` 的 `schemes` 中追加）：

```json
{
  "id": "ocean",
  "name": "海洋浅蓝",
  "lightScheme": "ocean",
  "darkScheme": "dark",
  "palette": {
    "canvas": "#DCE7F5",       // 键盘底板背景色
    "bar": "#EBF2FA",          // 顶部候选栏 / 工具栏底色
    "preedit": "#FFFFFF",      // 悬浮编码条底色
    "border": "#C5D6EC",       // 分割线颜色
    "key": "#FFFFFF",          // 普通字符/音素键帽底色
    "functional": "#CFDDF0",   // 功能键底色
    "accent": "#0066CC",       // 主强调色（回车键、首位候选、选中态）
    "accentInk": "#FFFFFF",    // 强调键文字/图标色
    "ink": "#162A42",          // 主文字与图标色
    "secondaryInk": "#5C7596"  // 候选读音注释与长按提示色
  }
}
```

保存后在快捷面板 → **配色**（或 **设置 → 外观与配色**）即可切换，按键按压态、投影、高光与所有子面板颜色会自动同步派生。

---

## 四、内置键盘类型与符号分类

### 1. 内置键盘布局类型（`[schema].layouts`）

| `layouts` 取值 | 内置布局 ID | 说明 |
|---|---|---|
| `12key` | `hakka_12key` | 12 键多键音码（左侧固定标点/音节推进列） |
| `9key` | `pinyin_9key` | 9 键多键拼音（左侧固定标点/音节推进列） |
| `qwerty` | `letter` | 26 键全键盘（全拼、双拼默认） |
| `wubi` | `wubi_qwerty` | 五笔 26 键形码键盘 |
| `stroke` | `stroke_9key` | 五笔画键盘 |
| `bopomofo` | `bopomofo_kbd` | 注音大千键位 |
| `english` / `number` | `english` / `number` | 英文 / 数字工具键盘 |

> [!TIP]
> 如需自定义新键位（如 14 键方言多键或 5 行带数字行 26 键），请查看 [键盘布局指南](keyboard-guide.md)，或直接使用 `tools/config-studio/index.html` 可视化拖拽生成。

### 2. 自定义符号分类

在 `/sdcard/hkrime/symbols/` 下新建 `<序号>_<分类名>.txt`（如 `10_常用短语.txt`），每行一个符号或短语，重新打开符号面板即自动加载；也可在 **设置 → 符号表情** 中管理。

---

## 五、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 改完 `theme.json` 未生效 | 路径不对或 JSON 括号未闭合 | 确认路径为 `/sdcard/hkrime/theme.json`，保存后重选配色或重启输入法 |
| 配色列表未出现新配色 | 色号格式有误或后缀不是 `.json` | 确认色号为 `#RRGGBB` / `#AARRGGBB`，文件位于 `themes/*.json` |
