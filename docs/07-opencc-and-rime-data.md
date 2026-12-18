# 引擎数据、部署、繁简转换与联想

## 目录与资源

`AppPrefs.conf.sharedDataDir` 与 `userDataDir` 默认都是 `/sdcard/hkrime`，可以分别设置。
以运行时偏好和日志为准，不假定设备使用 APK 的 assets 或某个私有目录。

| 内容 | 位置与用途 |
|---|---|
| 随包引擎资产 | `app/src/main/assets/rime/`：`schemas/*.toml`、`dicts/*.tsv`、`dicts/cn_dicts/*.tsv`、`dicts/custom_phrase.tsv`、`conv/*.tsv`、`assoc/*.tsv`、`models/*.klm`（纯 `hkrime-core` 资产，无 YAML / OpenCC / Lua / `default.yaml`） |
| 随包 App 资产 | `app/src/main/assets/app/`：`hakka_syllables.txt`、`symbols/*.txt`、`theme.sample.json`（与引擎物理隔离） |
| 离线 Wiki | `app/src/main/assets/wiki/index.html`（由 `tools/build_offline_wiki.py` 从 `docs/wiki/*.md` 构建） |
| 编译词典 | `<userDataDir>/build/*.hkdict`（由 `HkDictBuilder` 从 `.tsv` 编译，带源指纹自动增量重建，`mmap` 零拷贝加载） |
| 个人学习 | `<userDataDir>/userdb/<schema_id>.hkudb`（原子持久化用户词库与动态 Bigram）与 `userdb/neural_cache.bin`（端侧神经精排在线记忆桶） |
| 个人句库 | `<userDataDir>/corpus/sentences.tsv`（可选本地提交句子收集） |
| 日志 | `<userDataDir>/logs/`（`hkrime-YYYYMMDD.log`、`diag.log`、`hkrime-deploy.log`） |

`HkrimeDictSource` 的字典、辅助文本读取优先查询 `userDataDir`，缺失时回退 `assets/app/` 与 `assets/rime/`。
`DataManager.getDataDir` 用于其它资源定位，按 shared 目录优先再回退 user 目录。

## 复制与部署

- `Config.prepareRime`：版本变化覆盖复制 `assets/rime/`；目录不存在时完整复制；同版本已有目录时校验关键 `.toml` / `.tsv` 文件存在性（缺失时先调用 `purgeObsoleteLegacyFiles` 清除旧版 librime `.yaml`/`.bin` 残留并覆盖复制），以 `schemas/hakka.toml` 为初始化哨兵。不再创建 `default.yaml` 或 `default.custom.yaml`，也不再从 `/sdcard/rime` 迁移旧 LevelDB `*.userdb`。
- `RimeUtils.deploy(context, full=false)` 默认增量，由 `hkrime-core` 按各 `.tsv` 源指纹仅重建发生变更的 `build/*.hkdict`；`com.hazukieq.hkrime.deploy` 广播触发全量重建。部署异步，以 `logs/hkrime-deploy.log` 完成为准。
- 客语 12 键 App 侧辅助字表在进程启动时建索引，词典更新后需重启 IME 刷新。

## 原生繁简转换与联想（替代 OpenCC）

`hkrime-core` 已内置零外部依赖的 `ScriptConverter` 与 `AssocMap`，彻底替代旧版 `OpenCC`（`.json` / `.ocd2`）：

- **繁简转换（`conv/`）**：
  - 简转繁：`conv/s2t_chars.tsv` + `conv/s2t_phrases.tsv`（按最长词优先匹配 + 单字回退）
  - 繁转简：`conv/t2s_chars.tsv` + `conv/t2s_phrases.tsv`
- **Emoji / 颜文字联想（`assoc/`）**：
  - `assoc/emoji.tsv`、`assoc/kaomoji.tsv`（极简 `触发词<Tab>联想候选...`，由引擎按 `FLAG_EMOJI` / `FLAG_KAOMOJI` 开关动态装饰候选）
- **自定义短语（`dicts/custom_phrase.tsv`）**：
  - 格式为 `文本<Tab>编码[<Tab>权重]`，可在 App 设置页「管理自定义短语」直接可视化编辑并自动增量部署。

不要把个人 `userdb/*.hkudb`、个人神经权重 `models/hkrime_bilingual_lm.bin`、日志或诊断语料打包进 Git 或 APK assets。
