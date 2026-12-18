# 旧版 Trime YAML 主题预览器（已归档）

> **注意**：hkrime 已全面切换至 **Theme v6 JSON**（`/sdcard/hkrime/theme.json`）、**Kotlin DSL 键盘布局** 与 **hkrime-core 原生 TOML 方案**（`schemas/*.toml`）。  
> 当前推荐直接使用单文件可视化配置工坊：[`../config-studio/index.html`](../config-studio/index.html)（无需本地 HTTP 服务，浏览器双击打开即可实时预览并一键导出 `theme.json`、`KeyboardSpec` Kotlin DSL、原生 `.toml` 方案与 `.tsv` 词典模板）。

本目录保留旧版 Trime `*.trime.yaml` 主题的静态近似预览器，仅用于历史参考与迁移对照。

## 历史用法

在 `hkrime/` 仓库根目录执行 `./tools/theme-previewer/serve.sh`，通过 `http://127.0.0.1:8765/tools/theme-previewer/` 打开，然后拖入本地旧版 `.trime.yaml` 预览。

当前主题、配色与布局文档见 [08 主题与布局](../../docs/08-theme-trime-yaml.md) 与 [用户 Wiki 主题指南](../../docs/wiki/theme-guide.md)。
