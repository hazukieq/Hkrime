# 架构与线程

## 入口与职责

源码包根为 `app/src/main/java/com/hazukieq/hkrime/`。

| 入口 | 职责 |
|---|---|
| `TrimeApplication` | 偏好、日志、崩溃处理和进程初始化 |
| `TrimeImeService` | 系统绑定的 IME 壳类，实际行为在 `ime/core/Trime.java` |
| `setup/`、`settings/` | 首次权限引导、输入法启用、设置页（含语音与模糊音纠错、自定义短语、离线 Wiki）、方案配置与关于页 |
| `ime/keyboard/`、`ui/keyboard/` | Kotlin DSL 键盘布局、纯 Canvas 渲染、触摸、按键事件与主题色板 |
| `ime/text/TextInputManager.kt` | 输入状态、候选点击、部分选词、提交、主动学习与外设键盘协调 |
| `core/Hkrime.kt` + `core/nativeengine/` | JNI 门面（`Hkrime`）、适配器（`HkCoreEngineAdapter`）、25 个原子 JNI 接口（`HkCoreNative`）与 SoA 快照（`HkSnapshotData`） |
| `core/AppSchemaConfig.kt` + `core/HkrimeSchemaMeta.kt` | 原生 `schemas/*.toml` 元数据解析与内存缓存（移动端布局/方案元数据与纯解码引擎解耦） |
| `core/panel/` | **全方案通用层**：统一快照模型（`PanelSnapshot`）、直出构建器（`DirectPanelSnapshotBuilder`，含全拼/双拼/形码策略）、`RecommendationLayer`、候选条与展开面板控制器 |
| `core/multikey/` | **非 26 键多键音码通用层**（9 键 / 12 键 / 14～18 键动态多键）：`MultiKeyController`、`MultiKeySnapshotBuilder`、`MultiKeyProfile`、`PreeditPresentation`、逐段确认与跨度绑定 |
| `core/twelvekey/` | **客语 12 键专属方言扩展**：`TwelveKeyPreedit`、客语离线音节/字频表、`TwelveKeySnapshotBuilder`、`HakkaDisplayFold`；非客语 12 键严禁依赖（`PipelineBoundaryTest` 强守卫） |
| `data/`、`util/` | 配置、目录、TOML 校验（`SchemaSpecValidator`）、部署、日志与语料记录 |

## 按键与候选流（适配所有方案：音码 26 键 / 双拼 / 非 26 键多键 / 形码）

```text
KeyboardView / Event → Trime / TextInputManager → Hkrime.onKey / pushTokenKey
→ HkCoreEngineAdapter → HkCoreNative (libhkrime_jni.so / hkrime-core)
→ 原子 HkSnapshotData（commits / preedit / candidates SoA）
→ TextInputManager.onCandidatesRefreshed
→ 按方案形态分流：
   - 26 键音码 / 双拼 / 形码 → DirectPanelSnapshotBuilder（PinyinDirect / DoublePinyin / Table）→ RecommendationLayer → PanelSnapshot
   - 非 26 键多键音码（9 键 / 14~18 键等）→ MultiKeyController → MultiKeySnapshotBuilder → RecommendationLayer → PanelSnapshot
   - 客语 12 键（多键方言扩展）→ MultiKeyController (+ Hakka12KeyHooks) → TwelveKeySnapshotBuilder → RecommendationLayer → PanelSnapshot
→ CandidateBarBinder / CandidatePanelController / KeyboardSyllableSidebarController / 输入法 preedit
```

`CandidateItem.index` 保留引擎全局下标；排序后的界面位置不能当作引擎下标。
面板只消费快照并回调点击，提交与学习统一在 `TextInputManager` 处理。
26 键与非 26 键多键方案严格解耦：非客语 12 键方案绝不加载或等待 `TwelveKeyPreedit` 词典，也不引入任何客语专属逻辑。

## 线程与缓存

- 按键、选词、部署与后台候选枚举共用 `Hkrime.ENGINE_LOCK`；不得并发访问同一 session。
- `refresh` 在 `Dispatchers.Default` 构建，Main 发布；generation 检查丢弃过期结果。
- 展开面板首屏拉取 120 条候选（`CONFIRM_RECOMMEND_LIMIT`），滚动到底部点击「全部」或开启「单字」模式时后台懒加载至 1000 条（`CONFIRM_ALL_LIMIT`）。
- 全量分组与枚举应留在后台，UI 线程不得承担重构建。

## 初始化、维护与部署

`Config.prepareRime` 以 `schemas/hakka.toml` 为哨兵检查并按需复制 `assets/rime/`（版本变化或检测到缺少新版 TSV 词库时清理旧 librime 产物并覆盖复制），不再生成 `default.yaml` / `default.custom.yaml`，也不再从旧 `/sdcard/rime` 回拷 LevelDB `*.userdb`。shared/user 默认同为 `/sdcard/hkrime`，可分别配置。
App 侧辅助词表从 `HkrimeDictSource` 读用户目录，缺失时回退 `assets/app/` 与 `assets/rime/`。

主线程调用 `Hkrime.check` 不得阻塞等待部署；维护待完成期间引擎未就绪，按键保护直接返回。
后台完成部署后建立 session、恢复运行时开关（模糊音、神经底座等）并更新界面。部署默认增量（按源词典指纹重建 `.hkdict`）；`com.hazukieq.hkrime.deploy` 广播触发全量重建。

`TrimeImeService` 的组件名是系统 IME 标识，不随意改动。退出与重建必须使缓存失效并执行 `engineFlush` 持久化 `*.hkudb` 与 `neural_cache.bin`，提交缓冲先落地，preedit 刷新异常只记日志，避免丢字或中断后续刷新。
