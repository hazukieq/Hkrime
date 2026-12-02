# 主题、键盘布局与资产隔离架构（v6）

## 架构概览（纯 UI 管线，彻底脱离 librime）

自 v6 起，键盘主题、配色与布局**完全由 App 侧独立管理**，不再经由 `librime` C++ 的 `Rime.deploy_config_file` / `Rime.config_get_map` 解析（原 `hakka.trime.yaml` 与 `fallback_colors.yaml` 已退役）。

### 职责与资产物理隔离

| 位置 / 模块 | 职责与约束 |
|---|---|
| `assets/rime/` | **100% 纯 Rime 引擎资产**（`default*.yaml`、`*.schema.yaml`、`*.dict.yaml`、`cn_dicts/`、`*.gram`、`custom_phrase.txt`、`opencc/`），由 librime 独立部署与 `mmap` 加载 |
| `assets/app/` | **100% 纯 App 资产**（`symbols/*.txt`、`hakka_syllables.txt`、`theme.sample.json`、`keyboard.sample.json`），Engine 完全不可见 |
| `ui/theme/ThemeTokens.kt` | 不可变强类型语义色板（`ThemePalette` 10 色）与 `ThemeMetrics`，编译派生按压色、1dp 键帽投影、0.5dp 顶部高光与全套子面板色表；内置 Classic Apple 浅色（`default`）、深色（`dark`）、暖纸护眼（`classic`） |
| `ui/theme/ThemeJsonLoader.kt` | 纯本地读取可选 `<userDir>/theme.json` 与 `<userDir>/themes/<name>.json`（支持 `//`、`/* */` 注释与尾随逗号），零 JNI 调用 |
| `ui/keyboard/KeyboardSpec.kt` | 显式行式 `rows` 模型与语义角色 `KeyRole`（`PRIMARY` / `FUNCTIONAL` / `ACCENT` / `GHOST` / `SPACER`），行内权重自动归一化为 100% |
| `ui/keyboard/BuiltinKeyboardSpecs.kt` | 全部 8 套内置键盘的 Kotlin DSL 定义（主打 `hakka_12key`「客语 · 十二键」Apple Classic 方案 B；`jiugong_simp` 作为透明别名兼容旧配置） |
| `ui/keyboard/KeyboardJsonLoader.kt` | 读取可选 `<userDir>/keyboards/<id>.json` 行式自定义布局，强制走 `KeyboardLayoutResolver` Token-Set `atoms` 校验 |
| `KeyboardView.java` + `Candidate.java` | 纯硬件加速 `Canvas.drawRoundRect` 渲染（零逐键 `StateListDrawable`/`GradientDrawable` 状态机变异、零 `setShadowLayer`），全套统一 `1.85dp` 线宽 SF Symbols 风格矢量图标 |
| `SymbolPanelController` / `EditPanelController` / `ClipboardPanelController` / `QuickSheetPanelController` | 原生子面板统一读取 `ThemeTokens` 派生色表与 SF Symbols 矢量图标 |

## 强类型键盘与多键位 Token-Set 规范

- 方案 `.schema.yaml` 声明 `keyboard: { type: 12key | qwerty | 9key | wubi | stroke | bopomofo | <自定义type>, default: <可选布局ID> }`。
- `KeyboardLayoutResolver` 按 `用户设置 → 方案推荐 → 默认表 → 同类型首项` 强类型解析默认布局，严禁跨类型混选。
- 多键位布局（`12key`/`9key`）必须用 `atoms` 声明音素集合（多字母组合声母作为整体原子，如 `["th"]`、`["ng"]`、`["nz"]`），严禁旧版数字占位 `send: "2"`。
- 空格键支持在设置中开关「空格键显示方案名」（`keyboard__space_schema_label`，默认开启，自适应缩放字号、过长省略号截断）。

## 推送自定义 JSON 主题/布局到设备

```bash
adb -s <serial> push theme.json /sdcard/hkrime/theme.json
adb -s <serial> push custom_12key.json /sdcard/hkrime/keyboards/custom_12key.json
adb -s <serial> shell am force-stop com.hazukieq.hkrime
adb -s <serial> shell ime set com.hazukieq.hkrime/.TrimeImeService
```
