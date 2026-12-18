# JNI 库与符号契约

## 当前库

| 项 | 值 |
|---|---|
| App 库（arm64-v8a） | `app/libs/arm64-v8a/libhkrime_jni.so` |
| App 库（x86_64） | `app/libs/x86_64/libhkrime_jni.so` |
| 构建入口 | `../rime-jni/script/build.sh --abi all`，默认 Release |
| 核心引擎 | `../hkrime-core`（零外部依赖纯 C++17，内置 TOML 解析、mmap `.hkdict`、Viterbi + KenLM + INT8 GRU 神经精排、`*.hkudb` 用户词库、运行时模糊音/纠错、原生繁简与联想；彻底移除旧版 `librime` / Boost / OpenCC / LevelDB / yaml-cpp / glog） |
| 大小 | `arm64-v8a`: **2,061,928 B**；`x86_64`: **2,155,544 B** |
| SHA-256（arm64-v8a） | `18134f043e04b9feb71acf91d61650782b6d395790abf242363cb5abe5ef6ec5` |
| SHA-256（x86_64） | `f72cf328846b0f530a976b238a84294e57c4f5cca80524642ca33e648de764c9` |
| JNI 契约 | 源码声明 **25**，导出 **25**，缺失/额外/`Java_com_osfans_trime_` 残留均为 **0** |
| ELF LOAD 对齐 | 三个 LOAD 段均为 `0x4000`（16 KB），由 `-Wl,-z,max-page-size=16384` 生成 |

当前 ELF LOAD 对齐与 APK 的 `zipalign -c -P 16 4` 检查均已通过。
APK 的 zipalign 检查与 ELF 的 LOAD 对齐是不同检查，Release 发版时须对实际产物同时核验。

## 接口与原子快照协议

Kotlin JNI 声明位于 `core/nativeengine/HkCoreNative.kt`，适配器为 `core/nativeengine/HkCoreEngineAdapter.kt`，对外门面为 `core/Hkrime.kt`；Native 导出符号统一使用 `Java_com_hazukieq_hkrime_core_nativeengine_HkCoreNative_*` 命名。

25 个无全局单例、强句柄（`Long`）原子接口分为 3 类：

1. **引擎生命周期（5 个）**：`engineCreate`、`engineDestroy`、`engineDeploy`、`engineFlush`、`engineListSchemas`
2. **会话与输入控制（11 个）**：`sessionCreate`、`sessionDestroy`、`sessionSelectSchema`、`sessionKeyEvent`、`sessionPushTokens`、`sessionConfirmSpan`、`sessionSelectCandidate`、`sessionReset`、`sessionEditorBoundary`、`sessionSetFlags`、`sessionGetFlags`
3. **查询、动态配置与主动学习（9 个）**：`sessionSnapshot`、`sessionSupportsSentences`、`sessionQuerySyllableChars`、`sessionRecordCommit`、`sessionLearnPhrase`、`sessionRecordCorrection`、`sessionSetTableOptions`、`sessionSetFuzzyRules`、`convertScript`

`sessionSnapshot(sessionPtr, maxCandidates)` 单次 JNI 往返即返回完整 `HkSnapshotData`（SoA 结构体）：
- 会话元信息：`schemaId`、`schemaName`、`isComposing`、`isAsciiMode`、`rawInput`、`preedit`、`caretPos`、`confirmedEnd`、`commitText`、`hasMore`
- 平铺候选列：`displayTexts[]`、`rawTexts[]`、`readings[]`、`comments[]`、`consumedEnds[]`、`kinds[]`

字符串转换统一经 `rime-jni/jni/jni_utf8.h`（UTF-16 编解码），规避 JNI Modified-UTF8 对 4 字节 Emoji 与 CJK 扩展区汉字的编码损坏。所有调用方必须持有 `Hkrime.ENGINE_LOCK`。

## 检查

在 `hkrime/` 或 `rime-jni/` 执行：

```bash
stat -c '%n: %s bytes' app/libs/arm64-v8a/libhkrime_jni.so app/libs/x86_64/libhkrime_jni.so
sha256sum app/libs/arm64-v8a/libhkrime_jni.so app/libs/x86_64/libhkrime_jni.so
readelf -lW app/libs/arm64-v8a/libhkrime_jni.so | grep LOAD
nm -D --defined-only app/libs/arm64-v8a/libhkrime_jni.so | grep Java_com_hazukieq_hkrime | wc -l
```

`../rime-jni/script/build.sh` 在每次 Release 构建后会自动校验 25/25 符号数与 16 KB ELF LOAD 对齐。只改 App/主题时不重编 `.so`。构建步骤见 [11](11-native-build-performance.md)。
