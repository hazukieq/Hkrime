# 用户词库的版本迁移与回滚（历史归档）

> **历史归档说明**：本文记录旧版 `BinaryUserDb`（`*.userdb.bin` + `hakka.migrations.yaml`）的迁移与回滚机制。当前 `hkrime-core` 已切换至原子持久化 **`userdb/<schema_id>.hkudb`**（`hkrime-core/src/dict/user_lexicon.*`），详见 [07 引擎数据、繁简与联想](07-opencc-and-rime-data.md) 与 `../../hkrime-core/README.md`。

## 使用范围

每个 BinaryUserDb 以用户库名查找 `dicts/<库名>.migrations.yaml`，优先使用用户目录，再查共享目录。迁移按库生效，同一词典的多个键盘共用规则。没有规则的普通库保留原有键。部署表必须位于用户目录的 `build/<库名>.table.bin`。单独命名的用户库不能直接套用其他库的规则。

词典作者根据已确认的修订追加版本。第 1 版规则来自词典提交 `428660d7`，见 [hakka.migrations.yaml](../app/src/main/assets/rime/dicts/hakka.migrations.yaml)。

```yaml
migrations:
  - version: 1
    replace:
      - from: [系, he]
        to: [係, he]
```

* 从 1 开始连续编号。保留历史规则，禁止复用同一来源、引入循环或原地改写已发布版本。多次修订会沿替换链找到最终目标。
* 每项由一个 Unicode 码点和一个精确拼写组成。只有部署表已撤销来源且收录最终目标，整份清单才可用。不要用缺失读音自动推导替代字。
* 从真实用户库键的拼写列按位置匹配文本。只有音节数、码点数一致且键格式有效才执行转换。单独的 `系/hai`、未声明的自造词及不等长键均保留。
* 新装和跨版本复制随内置词典发布。同版本覆盖安装时补齐缺失或空的清单。已有清单仅在其内容与内置清单的前缀逐字节相同且恰好截止于下一版本之前时自动升级。保留本地修改及更新的版本。同版本覆盖安装不会自动替换已有词典文件。手工更新已有清单时，应连同相应词典一起更新并部署，之后重启引擎。

## 第 2 版读音修订

第 2 版追加 88 组旧音映射，来源见清单中的修订记录。包括「哭」的旧训读 `giau → kuk`，单字与复合词中对应位置一并处理。保留「吾人」「屏幕」「萝卜」等词组特读和 `md` 的 `ma de`。按字规则适用于每个对齐位置，若同一个旧音仍用于合法的词组特读，不应将其列入按字替换清单。

「安瓿」按译词收录 `qon bu`、`qon peu`，不更改「瓿」单字，不迁移原有的 `qon bu`。部署时一并更新 `hakka_zon.dict.yaml` 并重编词典。音码词典可在 `columns: [text, code, weight, code_policy]` 中声明第四列。有效的多音节注音行标注 `explicit` 后，编译器保留同词面的全部显式读音，跳过导入表中该词面无注音行的自动组音。未标注的其他词及码表编码器保持原行为。此选项只影响词表编译，不限制用户造词。

## 生效与合并

在首次可写打开时，BinaryUserDb 先读取快照、重放 WAL，再检查 `/migration_version`。已有数据库会先写入经过 CRC 和逐项回读校验的独立备份 `userdb/<库名>.userdb.bin.pre-v<目标版本>.<编号>`。若存在 WAL，先把原始状态写成完整快照再清理 WAL，避免旧键在重启后重现。转换结果与版本在同一快照内原子替换。迁移失败时不自动重建空库。检查 glog 中的 `[UserDbMigration]` 和可用空间。

无冲突的值原样搬移。目标已存在时，保留显式删除标记，否则取较大使用次数，把两个动态权重衰减到较新的记录时间后取较大值。全库 `/tick` 保持不变。重新打开同一版本不会再扫描全表。迁移不改写 Bigram、神经缓存、个人模型或远端设备的原始同步文件。

新学习、旧设备同步合并和文本导入均在查询目标键前做同样的转换。迁移、回滚和批量导入会更新本地 `/index_revision`。FastIndex v2 同时核验该标识、学习时钟、词典校验和与音节数。无需手动清索引。若已迁移库的清单丢失、版本落后或不匹配部署表，暂停同步与文本导入，先修复清单和部署表。

## 回滚到迁移前

回滚恢复整份快照。备份之后的学习记录会保存在另一个 `.pre-rollback.<编号>` 文件中，不自动叠加。保持回滚请求文件期间暂停迁移和同步，重启不会反复覆盖后续新学习。备份与正式库含有个人数据，不加入 Git 或 APK。

1. 在无正在输入的会话时选定设备，确认用户目录、库名及备份文件。以下命令适用于默认目录。将 `SERIAL` 和 `BACKUP` 设为实际设备序列号和同目录备份文件名，不填完整路径。
2. 停止输入法后写入回滚请求，再选择输入法并打开输入框。引擎会核对文件名、CRC、库名与类型，备份现状后恢复。检查日志中的 `restored` 和 `undo`。

```bash
adb -s "$SERIAL" shell ls -l '/sdcard/hkrime/userdb/hakka.userdb.bin.pre-*'
adb -s "$SERIAL" shell am force-stop com.hazukieq.hkrime
printf '%s\n' "${BACKUP:?请选择备份文件名}" | adb -s "$SERIAL" shell 'cat > /sdcard/hkrime/userdb/hakka.userdb.bin.migration-paused'
adb -s "$SERIAL" shell ime set com.hazukieq.hkrime/.TrimeImeService
```

3. 如要撤销回滚，可将请求文件内容改为日志中 `undo` 指向的文件名，按上一步重新打开。若请求文件无效，改正文件名或将请求文件移走。恢复正常迁移前确认已保留需要的备份。

```bash
adb -s "$SERIAL" shell am force-stop com.hazukieq.hkrime
adb -s "$SERIAL" shell 'cd /sdcard/hkrime/userdb && mv hakka.userdb.bin.migration-paused hakka.userdb.bin.migration-paused.done'
adb -s "$SERIAL" shell ime set com.hazukieq.hkrime/.TrimeImeService
```

下次打开会根据恢复后快照的版本决定是否重新迁移。主机回归入口位于 `rime-jni/host-test`。

```bash
cmake -S . -B build-host -DCMAKE_BUILD_TYPE=Release
cmake --build build-host --target user_db_migration_test -j4
./build-host/user_db_migration_test
```
