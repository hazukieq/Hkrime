# PC 覆盖与真实语料测试（历史归档）

> **历史归档说明**：本文记录旧版 `librime 1.17.0`（`rime-jni/host-test`）时代的 PC 覆盖流程。当前 `hkrime-core` 的原生 C++ 回归测试（45 项 GoogleTest + ASan/UBSan + Benchmark）请查阅 `../../hkrime-core/tests/README.md` 与 [11 Native 构建与性能](11-native-build-performance.md)。

`rime-jni/host-test` 使用当前 librime 源码构建 PC Release 测试，依赖系统 boost、glog、
yaml-cpp、leveldb、marisa、OpenCC 等。Android 库不参与 PC 链接。
默认使用私有持久基线 `$XDG_DATA_HOME/hkrime-test-data/current`（未设置 XDG 时为
`~/.local/share/hkrime-test-data/current`）。其中 `data/` 为真机快照，`engine/` 为已部署的 PC 数据库，
`corpus/` 为已生成的词典与 userdb 语料，`manifest.json` 记录全部文件 SHA-256。
基线文件只读，不进 Git。测试使用基线或其可写副本，不自动拉取、同步、重建数据库或生成语料。

## 复用与显式刷新

在 `rime-jni/host-test/`：

```bash
source ./fixture-env.sh
./run-host-test.sh --probe ia8i3
./run-host-test.sh --userdb /dev/null --report /tmp/hkrime-coverage.txt
./run-host-test.sh --corpus /tmp/hkrime-corpus.jsonl
```

`--corpus` / `--corpus-userdb` 默认复用固化文件；目标存在且内容相同时直接返回。
只有显式传入 `--regenerate-corpus` 才调用当前引擎重新生成，建议写入新路径，保留原验收基线。
换测试数据时必须显式生成该数据对应的语料，不能混用另一份基线。

Host 可写库默认保存在 `~/.cache/hkrime/host-test/user`，由 `prepare-host-data.py` 首次从基线复制。
源文件没有变化时不复制、不重新部署；`coverage_test` 使用增量维护，只有 `--rebuild` 才强制维护。
`HKRIME_HOST_WORK` 可指定另一目录，工作目录带独占锁，不能并行操作同一份 LevelDB。
真实引擎流程 JVM 测试从固化的 `engine/` 创建独立可写副本，保留预编译表，不写入基线。

需要更新真机数据时，先完成设备本地同步，再显式拉取到新目录（不能写入固化目录）：

```bash
ANDROID_SERIAL=<serial> HKRIME_REAL_DATA=/tmp/hkrime-new-real ./pull-real-data.sh
HKRIME_REAL_DATA=/tmp/hkrime-new-real HKRIME_HOST_WORK=/tmp/hkrime-new-host \
  ./run-host-test.sh --rebuild --regenerate-corpus --corpus /tmp/hkrime-new-corpus.jsonl
HKRIME_REAL_DATA=/tmp/hkrime-new-real HKRIME_HOST_WORK=/tmp/hkrime-new-host \
  ./run-host-test.sh --regenerate-corpus --userdb /tmp/hkrime-new-real/hakka.userdb.txt \
  --corpus-userdb /tmp/hkrime-new-user-corpus.jsonl
python3 ./freeze-real-data.py --source /tmp/hkrime-new-real --deployed /tmp/hkrime-new-host/user \
  --corpus /tmp/hkrime-new-corpus.jsonl --corpus-userdb /tmp/hkrime-new-user-corpus.jsonl \
  --device <serial> --name <unique-snapshot-name>
```

pull 脚本选取实际方案、词典/import 表、grammar、自定义短语、OpenCC 与 sync 导出的用户词库。
冻结操作创建新版本并原子更新 current 指针，不覆盖旧版本。
OpenCC 仍需 json 与 ocd2；固化的已部署副本包含这些资源，仅缺失的 ocd2 才按需编译。

## 结果口径

| 类别 | 含义与验收 |
|---|---|
| single | 主词典每字每音节；要求 100% |
| word2 / word3 / word4+ | 主词典及 import 表完整编码；要求 100% |
| ascii | 含非汉字的词条；要求 100% |
| abbrev | 多节只打各节首键；单独报告覆盖及预算耗时，不与全拼混算 |
| abbrev-shadowed | 同码完整音节解释遮蔽简拼；按引擎拼写设计单列 |
| custom | 自定义短语，按实际输入表统计 |
| userdb | sync 导出的真实音节组合；不直接作为 12 键引擎覆盖率门槛 |

userdb key 是音节拼写，覆盖必须使用引擎实际 token 路径，不能把导出文本等同于当前菜单。
固化语料用于 preedit、选择/撤销和面板回归；当前引擎的候选覆盖另行运行原生测试。每次报告必须写实际分母、通过率、
数据源、源码版本、是否启用兜底与 bench 指标，不能沿用固定条数/百分比。

需要对照测试兜底逻辑时，应分别编译实际启用/禁用对应宏的 `rime-static`，并隔离数据目录。

## App 回归

在 `hkrime/`：

```bash
export JAVA_HOME="$HOME/openjdk/openjdk17"
./gradlew :app:testDebugUnitTest --tests '*RealCorpusTest*'
./gradlew :app:testDebugUnitTest
python3 tools/panel_probe.py selftest
```

RealCorpusTest 读 `HKRIME_REAL_DATA`、`HKRIME_CORPUS` 和 `HKRIME_CORPUS_USERDB`，
默认路径为持久基线的 `data/` 与 `corpus/`；环境变量可显式覆盖。它们缺失时测试会跳过；验收必须核对 XML 中 skipped 为 0。
语料覆盖真实词条全码、简拼与逐键前缀，preedit 和候选 comment 来自实际 librime，
并保留会话原始 `input`、`bindings` 及候选 `start/end`。App 显示测试必须使用这些真实句柄与 token 集，
不能把语料的键帽紧凑码当成会话句柄，或把显示读音重新编码后要求等于首选紧凑码：
`t+h` 与 `th`、`n+g` 与 `ng` 可有不同按键跨度。逐键显示守恒按实际 token 集独立匹配，
原生候选的消费与撤销按实际 start/end 验证，读音不缩短原生跨度。
不能用手写样例代替。单测通过后仍需真机确认 UI、输入框提交与性能。

## 面板脚本自检的范围

`panel_probe.py selftest` 默认使用持久基线（无基线时回退 `/tmp/hkrime-real-data`），不自动 adb 拉取。
它执行固定样例断言及首码消歧断言，并非使用该目录全部词条做穷举覆盖；多个断言依赖 Linux 固定词条。
随包词典已包含 Linux/linux，使用 `--data app/src/main/assets/rime selftest` 可验证随包数据。
报告必须注明数据目录、是否重新拉取、断言数量和失败项，不能仅写“真实数据自检通过”
并将其等同于完整语料或真机验收。0 失败只覆盖本脚本已写出的断言。

## C++ 单元与逐步流程工具

`rime-jni/host-test/CMakeLists.txt` 当前维护以下 PC 原生测试目标：
- `coverage_test`：真实词典/userdb 覆盖率与语料生成（由 `run-host-test.sh` 驱动）；
- `multischema_engine_test`：多方案（`hakka` 12/26 键、`rime_ice` 26/9 键）整句解码、KenLM 与 NeuralLM 精排基准；
- `sentence_quality_test`、`octagram_evidence_test`、`onct_decoder_test`、`user_db_value_test`：引擎算法与权重解析受控单测。

`tools/preedit_flow.py` 使用 host-test 的 `--script -` 交互模式复现选择日志、提交许可、
退格还原与剩余码处理，可输入 type、bar、pick、left、right、back、commit、clear、state 命令。
它保留原始全局候选下标与 Native 跨度，按 64/600 窗口做学习排序与混排。
模拟器 `initial k` 只探查单段筛选，不代表 Android 新版逐段确认交互；
原生 `--script` 的属性可使用 `initial ~l ~h =man` 查询整个已确认序列。
工具不渲染 Android 界面，不能替代 JVM、设备输入框提交和性能验收。
