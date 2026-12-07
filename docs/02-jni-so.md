# JNI 库与符号契约

## 当前库

| 项 | 值 |
|---|---|
| App 库 | `app/libs/arm64-v8a/librime_jni.so` |
| 构建入口 | `../rime-jni/script/build.sh`，默认 Release |
| 引擎 | librime 1.17.0，仅保留 octagram 合并插件（已裁剪 Lua/charcode/libiconv 与桌面端冷门 Gear），内置 ONCT 音位槽解码器、v2 方案编译器、KenLM 语法包装（`kenlm_grammar.*`）与零依赖 C++ INT8 神经精排引擎（`neural_lm.*` / `neural_sentence_rescorer.*`，ARM64 NEON + Continuous Cache） |
| 大小 | 5,570,720 字节 |
| SHA-256 | `7124b35ef1578dc83da1be4dfda2f02a17a75cbbcf9e9e426de656cda12d6827` |
| JNI 契约 | 源码声明 59，导出 59，缺失/额外/`Java_com_osfans_trime_` 残留均为 0（含 3 个通用 `neural_lm_*` 接口） |
| ELF LOAD 对齐 | 三个 LOAD 段均为 `0x4000`（16 KB），由 `-Wl,-z,max-page-size=16384` 生成 |

当前 ELF LOAD 对齐与本轮 Debug APK 的 `zipalign -c -P 16 4` 检查均已通过。
APK 的 zipalign 检查与 ELF 的 LOAD 对齐是不同检查，Release 发版时须对实际产物同时核验。

## 接口

Java 门面为 `core/Rime.java`；Native 使用 `Java_com_hazukieq_hkrime_*` 名字绑定。
JNI 胶水在 `../rime-jni/glue/`，`rime_api_compat.h` 将全局包装函数转发到 RimeApi，
`rime_compat.cc` 提供 composition segments 兼容实现。

`candidatesSnapshot` 优先使用 packed 枚举，每项以 `\u0002` 结束，字段以 `\u0001` 分隔：
`text / comment / start / end / sourceComment / index / openccModified / syllableSpans / isUserPhrase`。
其中 `start/end` 是引擎候选在原始输入中的真实范围，`sourceComment` 来自穿透 Shadow/Uniquified 包装后的候选，`syllableSpans` 透传 ONCT 逐音节真实按键顶点，`isUserPhrase` 透传 librime 原生持久化 `user_phrase` 标记（供端侧神经精排做统一概率插值，无硬编码特判）。

端侧轻量神经精排接口（`rime-jni/glue/neural_lm.*`）提供 `neural_lm_load` / `neural_lm_record_commit` / `neural_lm_score_candidates`，以连续参数 `keyAmbiguity`（平均每键音素数）与语言槽位通用适配全部音码方案（26 键与任意非 26 键多键），个人权重本地热加载，不进入 APK。
index 是筛选前 menu 的全局下标；`hkrime_initial` 属性保存已确认拼音序列：`~l ~h =man` 中 `~` 按首拼**单元**匹配（`~th` 整段；th/ng/nz 不拆 t/h）、`=` 按完整音节匹配；
单字母值兼容底层单段探针；非空属性同时让 librime 保留简拼分支，因此它既是过滤器
也是「确认态」开关。先匹配再截取窗口，
仍按原 menu 下标选择；部分选字可以覆盖确认序列的前几段，App 再校验原码边界。空属性解除约束。两字段、五字段记录继续兼容。
旧库的两字段记录仍可解析；没有元数据时只允许原有的可证明读音边界，不把未知说明当成全码选择。
该协议增加字段但不增加 JNI 符号。
调用方必须持引擎锁。debug 枚举信息入口不能视为词典级诊断探针。

## 检查

在 App 仓库执行：

```bash
./script/verify-jni-symbols.sh --so app/libs/arm64-v8a/librime_jni.so
stat -c '%s' app/libs/arm64-v8a/librime_jni.so
sha256sum app/libs/arm64-v8a/librime_jni.so
readelf -lW app/libs/arm64-v8a/librime_jni.so
readelf -dW app/libs/arm64-v8a/librime_jni.so
```

校验脚本从源码提取声明，符号数量随真实接口变化更新；必须全部导出且无多余或错误包名。
改 JNI 接口要同步源码、胶水与符号验证；改 `rime-jni/librime/` 直接提交至 `rime-jni` 仓库（仅 octagram 插件改动同步 `patches/octagram/`），并走 PC 覆盖与真机验收。
只改 App/主题时使用现有库。构建步骤见 [11](11-native-build-performance.md)。
