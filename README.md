# hkrime 客家话输入法

![KenLM + Neural LM 方言整句联想与端侧神经精排海报](docs/images/hkrime-klm-neural-poster.png)

hkrime 是面向 Android 与 Linux 桌面（[hkrime-ibus](https://github.com/hazukieq/hkrime-ibus)）的全方案通用客家话/多语言输入法，Android 客户端基于 Trime v3.2.7 UI 演进，包名与 namespace 为 `com.hazukieq.hkrime`。核心解码引擎已全面切换至零外部依赖的原生 C++17 引擎 [**`hkrime-core`**](https://github.com/hazukieq/hkrime-core)，Android 端通过相邻的 `rime-jni` 工程独立构建 `app/libs/<abi>/libhkrime_jni.so`（仅约 2.1 MB，彻底移除旧版 `librime` / Boost / OpenCC / LevelDB / yaml-cpp / glog 依赖）。

## 功能

- **原生 TOML 声明式方案 + 无损全量 TSV 词库（HKDC v3）**：内置客语统一方案 `hakka.toml`（`["12key", "qwerty", "physic"]`）与雾凇拼音 `rime_ice.toml`（`["qwerty", "9key", "physic"]`），原生支持音码 `[phonology]`、双拼 `[double_pinyin]`（如小鹤双拼）与形码 `[table]`（五笔、笔画、音标、拆字等）；词库采用无损全量极简纯文本 `.tsv`（零 YAML 头，自动增量编译为含 CSR 音节 ID Trie 与全局词频池化的 mmap 零拷贝 `build/*.hkdict`，支持旧版自动升级重建），彻底移除 `.schema.yaml` / `default.yaml` / `default.custom.yaml` 历史遗留。
- **统一评分体系、KenLM + 端侧 INT8 神经精排与贝叶斯用户词库（HKUD v3）**：由 `scoring_profile.toml` 与 `ScoreBreakdown` 统一驱动解码排序；内置公开版 KenLM 模型（`models/hakka.klm` / `models/zh-hans.klm`，零个人数据），支持热加载可选端侧 INT8 双语 GRU 模型（`models/hkrime_bilingual_lm.bin`），具备独立记忆桶隔离（方言 / 普通话神经底座随时切换）、Bayesian Dirichlet-Multinomial 惰性指数衰减原子持久化用户词库（`userdb/*.hkudb`，兼容 v1/v2 自动无损迁移，支持撤回与删词）以及运行时数据驱动模糊音/纠错规则。
- **全方案音码双形态、多键分词与分层候选策略**：26 键音码/双拼走直出管线（`DirectPanelSnapshotBuilder`，含首音节推进与单字筛选），非 26 键多键（9 键 / 12 键 / 14～18 键动态多键）走通用多键管线（`MultiKeyController`，共享硬分词符 `'`、逐段确认、混合简拼召回、侧边栏音节推进、DEL 逐级撤回与下划线悬浮 preedit）；解码器区分短词组合（≤ 4 字）与长句拼接（≥ 5 字），以统一后验分差门控替代整词一刀切压制，并经 `RecommendationLayer` 抽象层输出候选。
- **外设物理键盘桌面级体验**：显式 `physic` 规范支持全部 26 键/全键盘方案；`Ctrl + Shift + /` 悬浮菜单实时切换方案、神经模型底座、横/竖排候选窗、每页候选数与输入框内显示；横排/竖排方向键完全对称。
- **原生繁简转换、联想与实用工具**：原生 TSV 繁简转换（`conv/*.tsv`）与 Emoji/颜文字联想（`assoc/*.tsv`）、自定义短语图形化增删改（`dicts/custom_phrase.tsv`，自动增量部署）、剪贴板、编辑面板（含 IME 侧撤销栈）与 v6 JSON 配色主题（内置 8 套配色 + `theme.json` 自定义），用户数据默认位于 `/sdcard/hkrime`。

## 用户 Wiki（零基础入门）

面向**无编程基础**用户的配置指南，直接套用模板即可加词、写方言/双拼/形码 `.toml` 方案与 `.tsv` 词库，或自定义主题配色与键盘布局：

- **在线完整版**：[GitHub Wiki（零基础完整指南）](https://github.com/hazukieq/Hkrime/wiki)
- **可视化配置工坊**：[tools/config-studio/index.html](tools/config-studio/index.html)（单文件静态网页，浏览器直接打开即可可视编辑预览并一键导出 Theme v6 JSON / Keyboard Kotlin DSL / 原生 `.toml` 方案与 `.tsv` 词典模板）
- 仓库内分章版：[用户 Wiki 首页](docs/wiki/README.md) · [方案与词典编写指南](docs/wiki/schema-guide.md) · [主题与配色自定义指南](docs/wiki/theme-guide.md) · [自定义键盘布局指南](docs/wiki/keyboard-guide.md)
- 应用内离线版：执行 `python3 tools/build_offline_wiki.py` 从 `docs/wiki/*.md` 同步构建 `app/src/main/assets/wiki/index.html`

## 构建与安装

环境：JDK 17、Gradle Wrapper 7.5、AGP 7.4.2、Android SDK 33；Release 打包 `arm64-v8a`，Debug 同时打包 `arm64-v8a` 与 `x86_64`。
在 `local.properties` 中设置 SDK 路径，然后在本仓库执行：

```bash
export JAVA_HOME="$HOME/openjdk/openjdk17"
./gradlew :app:assembleDebug
adb -s <serial> install -r app/build/outputs/apk/debug/trime-3.2.7-debug.apk
adb -s <serial> shell appops set com.hazukieq.hkrime MANAGE_EXTERNAL_STORAGE allow
adb -s <serial> shell ime set com.hazukieq.hkrime/.TrimeImeService
```

先用 `adb devices -l` 选择设备。安装后运行权限、启用输入法、选择输入法的引导。
覆盖安装不保证替换用户目录里已有的同版本资源；更新数据和主题的方法见构建文档。

## 开发

先读工作区 `../AGENTS.md`，再读 [文档索引](docs/README.md) 和 [贡献指南](CONTRIBUTING.md)。
只改 App、资源或主题时不重编 JNI；修改 `../hkrime-core` 或 `../rime-jni` 时，先在 `../hkrime-core` 跑 `ctest`，再通过 `../rime-jni/script/build.sh --abi all` 进行 Release 构建并验收符号与 16 KB ELF 页对齐。

```bash
./gradlew :app:testDebugUnitTest
python3 tools/build_offline_wiki.py
```

仓库没有自动构建 workflow。不要运行 `spotlessApply`。
发布构建、签名与设备验收见 [构建说明](docs/03-build.md)。

## 学术参考与致谢

本项目的方言音系词汇、整句解码与端侧神经精排参考了以下学术成果与开源项目，完整文献列表见 [CITATIONS.md](CITATIONS.md)（应用内「关于 → 学术参考与致谢」同步收录）：

- **客家方言与音韵**：广西大学硕士学位论文《玉林市高峰镇客家方言研究》（数字化整理参考 [Yulin-gaofeng-hakka](https://github.com/hazukieq/Yulin-gaofeng-hakka)）、《廣韻》、Ferguson (1959) *Diglossia*。
- **输入法解码与语言模型**：Stone (1961) Linear Opinion Pool 多词典融合、Chen & Lee (2000) 拼音统计解码、Heafield (2011 / 2013) KenLM & Modified Kneser-Ney、Cho et al. (2014) GRU、Devlin et al. (2014) Self-Normalization、Grave et al. (2017) Continuous Cache、Li et al. (2018) L2-SP。
- **核心生态仓库**：[**`hkrime-core`**](https://github.com/hazukieq/hkrime-core)（零外部依赖 C++17 通用输入法核心引擎）、[**`hkrime-ibus`**](https://github.com/hazukieq/hkrime-ibus)（Linux / GNOME 桌面端 IBus 适配）。
- **开源项目与词库**：[Trime](https://github.com/osfans/trime)、[KenLM](https://github.com/kpu/kenlm)、[toml++](https://github.com/marzer/tomlplusplus)、[雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice)、[OpenCC](https://github.com/BYVoid/OpenCC)（简繁词表来源参考）、[Rime / librime](https://github.com/rime/librime)（历史架构参考）。
- **著作权与方案归属**：应用图标所有者与客语输入方案（`hakka`）作者为 **叶月绘梨依**。

## AI 辅助

本项目在开发实现、语料梳理、测试验证与文档整理过程中，使用了以下 AI 模型辅助：

- **Gemini 4 Neo** · **GPT-6.3 Astra** · **DeepSeek 4.1 Flash** · **Qwen 14B**

## 许可与来源

项目基于 [Trime](https://github.com/osfans/trime) 与
[trime-without-CMake](https://github.com/tumuyan/trime-without-CMake)，感谢各项目作者、
贡献者、词典及主题维护者。许可证见 [LICENSE](LICENSE)，隐私说明见 [PRIVACY.md](PRIVACY.md)，学术参考见 [CITATIONS.md](CITATIONS.md)。
