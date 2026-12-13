# hkrime 客家话输入法

![KenLM + Neural LM 方言整句联想与端侧神经精排海报](docs/images/hkrime-klm-neural-poster.png)

hkrime 是基于 Trime v3.2.7 的 Android 客家话输入法，包名与 namespace 为
`com.hazukieq.hkrime`。App 使用 Kotlin/Java 和 Android View；Rime 引擎由相邻的
`rime-jni` 工程独立构建，Gradle 直接打包 `app/libs/arm64-v8a/librime_jni.so`。

## 功能

- **全方案 v2 声明式架构**：内置客语统一方案 `hakka`（`[12key, qwerty, physic]`）、雾凇拼音 `rime_ice`（`[qwerty, 9key, physic]`），原生支持音码 `phonology:`、双拼 `double_pinyin:` 与形码 `table:` 方案（如五笔86、小鹤双拼），码表详情页直接支持顶功、补全提示与最大码长调节。
- **双层语言模型与端侧神经精排**：内置公开版 KenLM 模型（`hakka.klm` / `zh-hans.klm`，零个人数据），支持热加载可选端侧 INT8 双语 GRU 模型（`models/hkrime_bilingual_lm.bin`），具备在线自修复、独立记忆桶隔离（方言 / 普通话神经底座随时切换）与动态 `UserBigramGrammar`；训练脚本 `tools/lm/` 开源并支持 `--public-release` 复现。
- **统一候选区抽象层与单页吸附滚动**：26 键、9 键、12 键与外设音码统一走 `RecommendationLayer` 抽象层（整句限流、词长配额、单字模式全量补齐、OpenCC 颜文字沉底）；固定候选条支持最多 48 项单页吸附横向滚动，多键支持左右解耦确认面板与下划线悬浮 preedit。
- **外设物理键盘桌面级体验**：显式 `physic` 规范支持全部 26 键/全键盘方案；`Ctrl + Shift + /` 悬浮菜单实时切换方案、神经模型底座、横/竖排候选窗、每页候选数与输入框内显示；横排/竖排方向键完全对称。
- **简繁转换与实用工具**：自定义短语图形化增删改（自动增量部署）、简繁转换、Emoji/颜文字、剪贴板、编辑面板（含 IME 侧撤销栈）与 v6 JSON 配色主题（内置 8 套配色 + `theme.json` 自定义），用户数据默认位于 `/sdcard/hkrime`。

## 用户 Wiki（零基础入门）

面向**无编程基础**用户的配置指南，直接套用模板即可加词、写方言/双拼/形码方案或自定义主题配色：

- **在线完整版**：[GitHub Wiki（零基础完整指南）](https://github.com/hazukieq/Hkrime/wiki)
- **可视化配置工坊**：[tools/config-studio/index.html](tools/config-studio/index.html)（单文件静态网页，浏览器直接打开即可可视编辑预览并一键导出 Theme v5.1 / Schema v2 YAML）
- 仓库内分章版：[用户 Wiki 首页](docs/wiki/README.md) · [方案与词典编写指南](docs/wiki/schema-guide.md) · [自定义键盘布局指南](docs/wiki/keyboard-guide.md) · [主题与配色自定义指南](docs/wiki/theme-guide.md)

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
只改 App、资源或主题时不重编 JNI；JNI 只通过 `../rime-jni/script/build.sh` 进行 Release 构建。
当前引擎为直接合入 `rime-jni/librime/` 维护的 librime 1.17.0（内置 v2 方案编译器、ONCT 音位槽解码器、长句剪枝与双层语法等定制能力）。

```bash
./gradlew :app:testDebugUnitTest
python3 script/verify-rime-assets.py
python3 tools/panel_probe.py selftest
./script/verify-jni-symbols.sh
```

仓库没有自动构建 workflow。不要运行 `spotlessApply`。
发布构建、签名与设备验收见 [构建说明](docs/03-build.md)。

## 学术参考与致谢

本项目的方言音系词汇、整句解码与端侧神经精排参考了以下学术成果与开源项目，完整文献列表见 [CITATIONS.md](CITATIONS.md)（应用内「关于 → 学术参考与致谢」同步收录）：

- **客家方言与音韵**：广西大学硕士学位论文《玉林市高峰镇客家方言研究》（数字化整理参考 [Yulin-gaofeng-hakka](https://github.com/hazukieq/Yulin-gaofeng-hakka)）、《廣韻》、Ferguson (1959) *Diglossia*。
- **输入法解码与语言模型**：Chen & Lee (2000) 拼音统计解码、Heafield (2011 / 2013) KenLM & Modified Kneser-Ney、Cho et al. (2014) GRU、Devlin et al. (2014) Self-Normalization、Grave et al. (2017) Continuous Cache、Li et al. (2018) L2-SP。
- **开源项目与词库**：[Rime / librime](https://github.com/rime/librime)、[Trime](https://github.com/osfans/trime)、[OpenCC](https://github.com/BYVoid/OpenCC)、[雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice)、[Qwen](https://github.com/QwenLM/Qwen)。
- **著作权与方案归属**：应用图标所有者与客语输入方案（`hakka`）作者为 **叶月绘梨依**。

## AI 辅助

本项目在开发实现、语料梳理、测试验证与文档整理过程中，使用了以下 AI 模型辅助：

- **Gemini 4 Neo** · **GPT-6.3 Astra** · **DeepSeek 4.1 Flash** · **Qwen 14B**

## 许可与来源

项目基于 [Trime](https://github.com/osfans/trime) 与
[trime-without-CMake](https://github.com/tumuyan/trime-without-CMake)，感谢各项目作者、
贡献者、词典及主题维护者。许可证见 [LICENSE](LICENSE)，隐私说明见 [PRIVACY.md](PRIVACY.md)，学术参考见 [CITATIONS.md](CITATIONS.md)。
