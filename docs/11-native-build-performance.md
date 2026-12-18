# Native 构建与性能

## 构建边界

`../hkrime-core` 为零外部依赖纯 C++17 核心引擎，`../rime-jni` 将其封装为 Android JNI 动态库 `libhkrime_jni.so`，App Gradle 只负责打包。
唯一当前构建入口是 `../rime-jni/script/build.sh`，必须 Release。

| 项 | 配置 |
|---|---|
| C++ | C++17 |
| NDK | Android NDK 28+（默认支持 16 KB 页对齐 `-Wl,-z,max-page-size=16384`） |
| CMake | CMake 3.18+，Ninja |
| Android ABI | `arm64-v8a`、`x86_64`（建议 `--abi all` 同步更新双 ABI） |
| 引擎 | `../hkrime-core`（内置 `toml.hpp` 与精简 KenLM，零 Boost / OpenCC / LevelDB / yaml-cpp / glog 依赖） |
| 产物 | `../hkrime/app/libs/<abi>/libhkrime_jni.so`（`arm64-v8a` 约 2.06 MB） |

> 旧版 `librime 1.17.0` JNI 工程已冻结于 `rime-jni` 分支 `freeze/librime-1.17-jni` 与标签 `snapshot/pre-hkrime-core-20261218`。

## 构建与回归

```bash
# 1. 在主机端运行 hkrime-core C++ 回归测试（45/45）
cd ../hkrime-core
cmake -S . -B build-release -DCMAKE_BUILD_TYPE=Release
cmake --build build-release --parallel 4
(cd build-release && ctest --parallel 4 --output-on-failure)

# 2. 构建并安装 Android 双 ABI Release 动态库（自动校验 25/25 JNI 符号与 16 KB ELF LOAD 对齐）
cd ../rime-jni
./script/build.sh --abi all
```

`build.sh` 支持 `--abi arm64-v8a|x86_64|all` 与 `--no-install`。不要在日常纯 App/主题改动中重建库。当前库指纹、ELF 对齐与 25 个接口见 [02](02-jni-so.md)。

## 完整验证链

改 Native 后：`hkrime-core` CTest（45/45）→ `rime-jni/script/build.sh --abi all` Release 重建与符号/对齐校验 → App JVM 单测（288/288）与 `assembleDebug` → 安装并恢复 appops/IME → 12 键/9 键/26 键/双拼/形码实机验收 → 性能门禁。

## 性能定位

先跑 [性能门禁](13-perf-gate.md)，区分解码、段组、分组折叠、快照生成与 UI 发布成本。必要时在目标设备记录 simpleperf：

```bash
adb -s <serial> shell simpleperf record --app com.hazukieq.hkrime -f 400 -g --duration 90
```

重点关注 `SyllableSegmenter` 建图、`DecodeSyllableGraph` 束搜索、`HkCoreEngineAdapter.refreshSnapshot` 耗时与 `Hkrime.ENGINE_LOCK` 锁竞争。
