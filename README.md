# hkrime 客家话输入法

![hakka-zh-hans.gram 方言整句联想与智能预测海报](docs/images/hakka-zh-hans-gram-poster.png)

hkrime 是基于 Trime v3.2.7 的 Android 客家话输入法，包名与 namespace 为
`com.hazukieq.hkrime`。App 使用 Kotlin/Java 和 Android View；Rime 引擎由相邻的
`rime-jni` 工程独立构建，Gradle 直接打包 `app/libs/arm64-v8a/librime_jni.so`。

## 功能

- 客语统一方案 `hakka`（支持 12 键 / 26 键与物理键盘自由切换）、雾凇拼音 `rime_ice`（支持 26 键 / 9 键与物理键盘自由切换），均采用 v2 声明式方案规范。
- 内置 KenLM 语法模型（`hakka.klm` / `zh-hans.klm`，亦兼容 `.gram` 自动发现）、动态 `UserBigramGrammar` 与可选端侧 INT8 轻量神经精排（`NeuralLmReranker` + 引擎级 `NeuralSentenceRescorer`），实现低延迟客语与普通话整句联想与预测。
- 多键（12 键 / 9 键）与 26 键候选条、左右解耦确认面板、悬浮 preedit（已确认音节带下划线）、全方案嵌入式 preedit、半音节前缀续接与逐段选词。
- 物理键盘桌面级悬浮候选窗（横排/竖排限宽与跑马灯）、光标旁「中 / 英」状态胶囊、统一内嵌快捷面板（方案/布局/开关/配色）、编辑面板（含 IME 侧撤销栈）。
- 简繁转换、颜文字、词语扩展、剪贴板和草稿。
- 主题采用 v6 JSON 配色（`ThemeTokens` 内置 8 套配色 + `theme.json` 自定义）与 Kotlin DSL 内置键盘布局；方案、词典、主题和日志默认在 `/sdcard/hkrime`。

## 用户 Wiki（零基础入门）

面向**无编程基础**用户的配置指南，直接套用模板即可加词、写方言/双拼/形码方案或自定义主题配色：

- **在线完整版**：[GitHub Wiki（零基础完整指南）](https://github.com/hazukieq/Hkrime/wiki)
- **可视化配置工坊**：[tools/config-studio/index.html](tools/config-studio/index.html)（单文件静态网页，浏览器直接打开即可可视编辑预览并一键导出 Theme v5.1 / Schema v2 YAML）
- 仓库内分章版：[用户 Wiki 首页](docs/wiki/README.md) · [方案与词典编写指南](docs/wiki/schema-guide.md) · [主题与配色自定义指南](docs/wiki/theme-guide.md)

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

## 许可与来源

项目基于 [Trime](https://github.com/osfans/trime) 与
[trime-without-CMake](https://github.com/tumuyan/trime-without-CMake)，感谢各项目作者、
贡献者、词典及主题维护者。许可证见 [LICENSE](LICENSE)，隐私说明见 [PRIVACY.md](PRIVACY.md)。
