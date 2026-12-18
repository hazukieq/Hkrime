# hkrime 文档索引

## 用户 Wiki（面向无编程基础用户）

| 文档 | 内容 |
|---|---|
| [用户 Wiki 首页](wiki/README.md) | 配置文件路径、可视化配置工坊、部署生效方式、TOML & TSV 基础规则 |
| [方案与词典编写指南](wiki/schema-guide.md) | 手把手加词、hkrime-core 原生 `.toml` 音码/双拼/形码模板与极简 `.tsv` 词库、排错 |
| [主题与配色自定义指南](wiki/theme-guide.md) | 调整尺寸圆角字号、制作浅色/深色配色、自定义符号分类词库 |
| [自定义键盘布局指南（Kotlin DSL）](wiki/keyboard-guide.md) | 可视化配置工坊导出 Kotlin DSL、侧边栏与多键音素键完整示例 |

---

## 开发文档

本文档只描述当前源码、资源和构建工具。工程硬规则见工作区 `../../AGENTS.md`。
运行状态以目标设备日志为准；发布产物的大小、签名和校验值须针对实际文件验证。

| 文档 | 内容 |
|---|---|
| [00 项目概览](00-overview.md) | 工程边界、技术栈、目录、当前能力 |
| [01 架构](01-architecture.md) | 入口、数据流、线程、维护与生命周期 |
| [02 JNI 契约](02-jni-so.md) | `libhkrime_jni.so` 产物指纹、25 个 JNI 符号、ELF 对齐与 SoA 快照契约 |
| [03 构建](03-build.md) | 环境、APK、签名、安装、设备测试 |
| [04 客家话方案](04-hakka.md) | 方案、12 键编码、数据扩展 |
| [05 分支与发布](05-branches-release.md) | 分支使用、提交规范、发布检查 |
| [06 排障](06-troubleshooting.md) | 定位顺序、日志、当前限制 |
| [07 引擎数据、繁简与联想](07-opencc-and-rime-data.md) | 原生 TOML/TSV 目录、部署、`.hkdict`/`.hkudb`、原生繁简与联想表 |
| [08 主题与布局](08-theme-trime-yaml.md) | v6 JSON 配色主题、内置 8 套色板与 Kotlin DSL 键盘布局 |
| [09 候选界面](09-candidate-ui.md) | 候选条、面板、推荐、点击语义与嵌入式 preedit |
| [10 十二键输入](10-twelve-key-input-design.md) | 当前多键输入状态机与不变量 |
| [11 Native 构建与性能](11-native-build-performance.md) | `hkrime-core` 与 `rime-jni` 独立构建、测试与性能定位 |
| [12 候选排序](12-candidate-ranking.md) | 引擎顺序、端侧神经精排、面板分组与推荐编排 |
| [13 性能门禁](13-perf-gate.md) | 指标、阈值、命令与结果解释 |
| [14 preedit](14-preedit.md) | 解码、读音对齐、下划线确认态、剩余码与嵌入式显示 |
| [15 librime 本地定制（归档）](15-librime-local-mods.md) | 历史冻结基线（librime 1.17.0）定制记录，现行引擎见 `../../hkrime-core/README.md` |
| [16 真实数据测试（归档）](16-librime-coverage-test.md) | 历史 librime PC 覆盖参考，现行引擎回归见 `../../hkrime-core/tests/README.md` |
| [17 候选面板](17-candidate-panel.md) | 面板数据入口、确认态交互、配额、日志与验收 |
| [18 音节集合](18-syllables.md) | 运行时集合、标准集、校验与生成 |
| [19 面板实现约定](19-panel-maintenance.md) | 文件边界、确认态语义、调参与一致性维护 |
| [20 语法模型训练](20-gram-training.md) | 语法模型语料配比、训练脚本、评测与个人句库收集 |
| [20b 高峰客语语法体系](20-gaofeng-hakka-grammar-system.md) | 18 节构式、递归作用域、给付与比较、20 组逐例复核结果（A1–C2） |
| [21 推荐架构总览](21-recommendation-architecture.md) | Native + App 双层推荐全貌与常规态/确认态路径来源 |
| [22 训练数据与门禁](22-training-dataset-spec-and-preflight.md) | 冻结数据契约与产物级门禁 |
| [23 传统语法制导实现](23-traditional-syntax-directed-grammar.md) | Flex/Bison 文法、属性求值、规格索引及严格验收缺口 |
| [24 用户词库迁移（归档）](24-userdb-migrations.md) | 历史 BinaryUserDb 迁移说明，现行 `hkrime-core` 已切换至原子 `*.hkudb` |

常见任务：App 改动读 01/03；推荐与面板架构先读 21，细节读 12/14/17/18/19；Native 改动读 02/11 及 `../../hkrime-core/README.md`；
主题与网页工坊读 08 与 [wiki/theme-guide.md](wiki/theme-guide.md)；卡顿先跑 13，候选问题按 06 的顺序定位。
