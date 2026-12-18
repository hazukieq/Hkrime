# 项目概览

hkrime 是基于 Trime v3.2.7 UI 深度演进、底层由零外部依赖 C++17 核心引擎 **`hkrime-core`** 驱动的通用 Android 输入法（原生支持所有输入方案：音码、双拼、形码及方言方案；音码方案按运行时按键映射自然分为 **26 键**与**非 26 键多键**如 9 键/12 键/14～18 键动态多键）。包名 `com.hazukieq.hkrime`，版本名 `3.2.7`、versionCode `20220701`；关于页显示本次编译信息与实际安装包信息。

## 工程边界

| 位置 | 职责 |
|---|---|
| `hkrime/` | Android App、原生 `.toml` 方案、极简 `.tsv` 词典/繁简/联想、v6 JSON 主题、Kotlin DSL 键盘、JVM 测试与可视化配置工坊（`tools/config-studio/index.html`） |
| `hkrime-core/` | 零外部依赖纯 C++17 核心解码引擎（TOML 方案、`.hkdict` mmap 词典、`*.hkudb` 用户词库、Viterbi + KenLM + INT8 GRU 神经精排、运行时模糊音/纠错、原生繁简与联想），与 Linux IBus 桌面端共享 |
| `rime-jni/` | Android JNI 桥接工程，直接嵌入 `../hkrime-core` 构建 `libhkrime_jni.so`（旧版 librime 1.17.0 已冻结于 `freeze/librime-1.17-jni`） |
| `hkrime-wiki/` | GitHub Wiki 同步仓库（与 `hkrime/docs/wiki/*.md` 同源） |
| `jni-build/`、`backups/` | 只读构建参考与备份，不作为当前产物来源 |
| `artifacts/`、`dist/` | 本地证据与交付文件；需逐件核验，不代表当前代码已通过验收 |

工作区根不是 Git 仓库；`hkrime/`、`hkrime-core/`、`rime-jni/`、`hkrime-wiki/` 各自管理版本。进入对应目录后查看 `git status --short --branch` 与 `git log -1`，不要把不同仓库的提交混为一体。

## 技术栈

| 项 | 当前配置 |
|---|---|
| UI | Kotlin/Java，Android View，ViewBinding，RecyclerView，纯 Canvas 渲染 |
| 工具链 | JDK 17、Gradle 7.5、AGP 7.4.2、Kotlin Gradle 插件 1.8.20 |
| Android | compile/target 33，min 21，Release 打包 `arm64-v8a`（Debug 含 `arm64-v8a` + `x86_64`） |
| Native | C++17、`hkrime-core`、Android NDK 28+、CMake、Release（16 KB 页对齐） |
| 数据目录 | shared/user 默认均为 `/sdcard/hkrime`，以实际偏好为准 |
| 方案与词典 | 原生 `schemas/*.toml` + 极简 `dicts/*.tsv`（内置 `hakka.toml`、`rime_ice.toml`；不再兼容 `.schema.yaml` / `default.yaml`） |

所有方案均以不可变快照（`PanelSnapshot`）连接引擎、候选条、面板和预览。引擎 session 不支持并发访问，所有访问共用 `Hkrime.ENGINE_LOCK`。候选条使用前 64 条引擎候选，展开面板首屏拉取 120 条（底部「全部」按需懒加载至 1000 条）。
排序和面板语义见 [12](12-candidate-ranking.md)、[17](17-candidate-panel.md)、[21](21-recommendation-architecture.md)。

当前库事实见 [02](02-jni-so.md)，构建与安装见 [03](03-build.md)。
