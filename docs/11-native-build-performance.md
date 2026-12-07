# Native 构建与性能

## 构建边界

`rime-jni` 独立构建 librime 1.17.0（直接合入维护）、合并插件和 JNI 胶水，App Gradle 只负责打包。
唯一当前构建入口是 `../rime-jni/script/build.sh`，必须 Release。

| 项 | 配置 |
|---|---|
| C++ | C++17 |
| NDK | `24.0.8215888` |
| CMake | SDK `3.22.1`，Ninja |
| Android | `android-21`、arm64-v8a |
| 引擎 | 已直接合入 `rime-jni/librime/` 维护的 librime `1.17.0` 本体（无外部 `00*.patch` 队列） |
| 插件 | 仅保留 `lotem/librime-octagram`（已裁剪 Lua、charcode 与 libiconv） |
| 依赖 | `third_party/`：`boost`、`capnproto`、`snappy`；`librime/deps/`：`leveldb`、`yaml-cpp`、`glog`、`opencc`（含内置 `marisa-0.2.6`） |
| 日志 | `ENABLE_LOGGING=ON`，写 userDataDir/logs |

## 准备和重建

`script/setup-deps.sh` 准备第三方依赖源码、拉取 `plugins/librime-octagram`、自动应用 `patches/octagram/*.patch` 并复制到 `librime/plugins/librime-octagram`。已有依赖目录会跳过 clone。

在 `rime-jni/` 执行：

```bash
./script/setup-deps.sh
./script/build.sh --build-type Release
```

`build.sh` 使用 `build-arm64-v8a`，strip 后默认复制到 `../hkrime/app/libs/arm64-v8a/`
并生成 sha256 文件。`--out-dir <dir>` 指定额外输出，`--no-install` 禁止默认安装。
不要在日常 App 改动中重建库。当前库指纹、实际对齐与接口见 [02](02-jni-so.md)。

## 完整验证链

改 Native 后：提交 `rime-jni` 源码（若改 octagram 插件则同步 `patches/octagram/`）→ PC 单元与覆盖测试 → Release 重建 → JNI 符号校验 → App 构建 →
安装并恢复 appops/IME → 12 键及全字母方案验收 → 性能门禁。
改 preedit/分组还须重新生成真实语料并跑 RealCorpusTest。

## 性能定位

先跑 [性能门禁](13-perf-gate.md)，区分解码、段组、分组折叠、枚举和 UI 发布成本。
Native 耗时通过 `onkey() keycode=…` 到 `process_key result=` 的日志差定位；
单键超过 150ms 作为异常线索。必要时在目标设备记录 simpleperf：

```bash
adb -s <serial> shell simpleperf record --app com.hazukieq.hkrime -f 400 -g --duration 90
```

重点区分 `Table::Query` 搜索预算、`user_dict` DFS、候选枚举、JNI 分配与 UI 等锁。
packed 枚举减少逐候选 JNI 分配，但不取消引擎搜索成本；限流 64 也不等于整条按键链已异步。
引擎内置定制与预算见 [15](15-librime-local-mods.md)。
