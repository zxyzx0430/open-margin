# v1.49.4 数据层：标签与二级分类

范围：只包含数据模型、迁移、DAO、同步载荷与迁移测试。UI（分类管理/记账选择器/环图筛选）、MCP 工具和版本号由其他链负责。

## 1. 模型

### 后端（`backend/ledger_catalog.py`）

| 表 | 关键列 | 说明 |
| --- | --- | --- |
| `categories` | `id TEXT PK`, `name`, `parent_id`, `is_builtin`, `is_hidden`, `icon_key`, `color_argb`, `updated_at_ms`, `deleted_at_ms` | 分类键与 `transactions.category` 同一命名空间：内置分类用 `FOOD`/`TRANSPORT` 等枚举名，自定义分类用去空格后的名字。`parent_id` 指向同表的 `id`。 |
| `tags` | `id INTEGER PK`, `name TEXT UNIQUE COLLATE NOCASE`, `color_argb`, `created_at_ms`, `updated_at_ms`, `deleted_at_ms` | 标签名就是同步身份，跨设备不依赖自增 id。删除是墓碑。 |
| `transaction_tags` | `tx_id`, `tag_id`, `PK(tx_id, tag_id)` | 多对多。两侧 `ON DELETE CASCADE`，并有 `transaction_tags(tag_id, tx_id)` 反向索引。 |

约束由 SQL 触发器兜底（Wallos/PHP 也直接写库）：

- 最多两级：不能自指、父必须存在且未被删除、父本身不能再有父、已有子分类的分类不能再变成子分类。
- 标签变动只更新 `transactions.tag_revision`，从不写金额、币种、方向、分类或时间。

`ensure_category` / `set_transaction_tags` 是 push 的写入路径；两处都区分「字段未提供」与「显式 null / 空数组」：

- `category_parent_id` 未提供：保留已有父子关系。
- `category_parent_id: null`：把该分类提升为一级。
- `tags` 未提供：保留已有标签。
- `tags: []`：清空标签。

### Android（Room v17）

新增 `TagEntity`、`TransactionTagEntity`、`TagDao`、`TagRepository`（`data/tag/`）。`transactions` 表**零改动**：v17 只新增两张表，历史行的 id/金额/分类/时间/同步列原样保留。

`CategoryCatalogStore` 增加 `CategoryDefinition.parentId`：

- `addCustomCategory(..., parentId)`、`setCategoryParent`、`childrenOf`、`parentOf`、`allParentLinks`。
- 删除有子分类的父分类会被拒绝；父分类改名会同步改写子分类的 `parentId`。
- 旧版本导出的 JSON 没有 `parentId`，解码后保持一级；导入越级/自指/父不存在的脏数据会被压平，而不是让整个分类目录不可用。

## 2. 同步兼容（AC-20261206-16）

`sync_v2` 的 `Record` 新增两个可选字段：`tags: list[str] | None`、`category_parent_id: str | None`。

- 老客户端 push 时省略这两个字段：`model_fields_set` 判定为未提供，服务端不触碰已有标签/父子关系；`mutation_hash` 也把省略字段剔除，重试哈希与 1.49.3 完全一致。
- 新客户端 pull 老数据：`changes()` 在读取时关联当前 `tags`/`categories`，所以老 journal 也能得到标签与父级；旧客户端忽略新增键。
- 分类行在服务端尚不存在时（v1.49.3 老交易里的自定义分类），`changes()` **省略** `category_parent_id`，不下发 `null`。`null` 的语义是「明确一级」，否则新客户端首次拉取会清掉它在本地设置、尚未 push 的层级。
- 新客户端总是发送当前标签集合（含空数组），保证「移除最后一个标签」是显式清空；父级只在本地分类目录认识该分类时发送，避免用未知状态覆盖服务端。
- 父级变化会为该分类下所有交易递增 `tag_revision`，让已经消费到当前 head 的设备也能在下一次 pull 拿到新层级；父级没变则不产生多余 revision。
- 本地层级编辑（新增子分类、改父、父类改名、导入分类目录）会把这些分类下的交易标脏，进入现有推送队列；同步下发得到的父级不标脏，避免回声。
- 客户端在生成每条上传 payload 时读取**当前**分类目录，而不是同步开始前的快照：先 pull 后 push 时，刚学到的父级不会被旧快照覆盖。

## 3. 迁移与失败安全（AC-20261206-20）

- 后端 `_initialize_database` 在原有 `BEGIN IMMEDIATE` 内、`sync_v2.schema` 之前调用 `ledger_catalog.schema`；任一语句失败整体回滚，文件字节不变。
- Android `MIGRATION_16_17` 自己再包一层 `beginTransaction / setTransactionSuccessful / endTransaction`，即使脱离 `SQLiteOpenHelper` 直接调用也是原子的。
- `BookkeepingDatabase.openChecked` 在后台路径强制打开数据库，把任何打开/迁移异常包成 `DatabaseMigrationException`（中文可读文案：原账目仍在、请勿清除应用数据）。`BookkeepingApplication` 冷启动在 IO 线程做一次 `verifyDatabaseOpens()`，失败时写入现有状态页读取的 `last_result`。
- 构建器没有 `fallbackToDestructiveMigration`；失败迁移不会删除文件、不会把 `user_version` 提升，旧版本 App 仍可打开。

## 4. 测试与证据位置

后端（实际运行）：

```
cd backend
python -m unittest discover -p 'test_*.py'
Ran 188 tests in 78.301s
OK
```

| 证据 | 位置 |
| --- | --- |
| v1.49.3 库升级后账本摘要/文件 sha 不变、二次执行幂等 | `backend/test_ledger_catalog.py::test_v1493_ledger_survives_migration_and_second_run_is_idempotent` |
| 注入冲突对象后整体回滚、文件字节一致、修复后重跑成功 | `backend/test_ledger_catalog.py::test_failed_migration_rolls_back_earlier_tables_and_keeps_file_bytes`、`test_direct_migration_is_atomic_outside_the_initializer` |
| 老客户端载荷读回、可选字段、重试哈希不变 | `test_old_client_payload_reads_back_with_optional_fields`、`test_old_mutation_hash_formula_is_unchanged` |
| 标签增删、老客户端更新保留标签、标签不改变分类总额 | `test_tags_round_trip_and_old_client_update_preserves_them`、`test_tags_do_not_change_category_totals` |
| 两级分类往返、三级/内置子类 422 | `test_two_level_category_parent_round_trip_and_grandchild_rejected` |
| 未知分类不下发 parent（避免清掉本地层级） | `test_unknown_category_parent_is_omitted_until_this_ledger_knows_it` |
| 父级变化为分类下每笔交易产生新的 journal revision；重复同一父级不重复产生 | `test_category_parent_change_reaches_devices_that_already_synced` |
| v1 上传/墓碑与标签链接一致 | `test_v1_upload_and_tombstone_keep_tag_links_consistent` |

Android（JVM，CI 执行）：

| 证据 | 位置 |
| --- | --- |
| 真实 SQLite 上跑 v16→v17：账本字段/sha/分类汇总不变、标签往返、二次执行幂等 | `android/app/src/test/.../LedgerMigration16To17Test.kt` |
| 注入 `transaction_tags` 视图使迁移失败：`tags` 一并回滚、文件 sha 不变 | 同上 `a failing statement rolls the whole migration back...` |
| 迁移只含 4 条 additive 语句，无 DROP/DELETE/UPDATE/ALTER/RENAME | 同上 `migration statements are additive...` |
| v17 注册、`MIGRATION_16_17` 在迁移链中、无 destructive fallback | `DiagnosticMigrationTest.kt` |
| 标签名归一化/上限/大小写去重 | `TagNamesTest.kt` |
| JSON 备份包含标签目录与逐笔关联；空库往返恢复后 id、目录、链接逐条一致 | `FullBackupManagerTest.kt::newBackupRoundTripsTagCatalogAndEveryTransactionTag` |
| 旧版无标签备份照常恢复，且不清空既有标签/链接与其他本地数据 | `FullBackupManagerTest.kt::restoringAnOldBackupWithoutTagsSucceedsAndKeepsExistingTags` |
| 账目 id 被占用时标签链接跟随新 id，不误挂到冲突行；同名标签复用本地 id | `FullBackupManagerTest.kt::tagLinksFollowRemappedIdsWhenABackupTransactionIdIsAlreadyTaken`、`TagRepositoryTest.kt` 的备份恢复用例 |
| 可选字段「缺失=保留、空=清空」 | `SyncPayloadPolicyTest.kt` |
| 两级分类增删改、旧 JSON、导入压平、本地层级编辑入队且同步下发不入队 | `CategoryHierarchyTest.kt` |
| 可读迁移错误与不删库守卫 | `DatabaseOpenGuardTest.kt` |
| 真实 Room 打开路径（设备） | `android/app/src/androidTest/.../LedgerCatalogRoomMigrationTest.kt` |

## 5. 未完成 / 未验证

- 本机没有 Android SDK 与 ASR 资产，`testDebugUnitTest` / `assembleDebug` 未在本地执行；Android JVM 测试与编译由 GitHub Actions `android-build.yml` 实际运行，结果以 PR 检查为准。
- `LedgerCatalogRoomMigrationTest` 是 instrumentation 测试，只在带设备的 emulator workflow 运行；本 PR 的常规 CI 不执行 `connectedAndroidTest`，属于补充证据。
- JSON 备份/恢复（`FullBackupManager`）已包含标签：归档新增可选 `tags.json`（标签目录 + 账目-标签关联），恢复按 id 关联，原 id 被占用时把链接重映射到新行；旧版无标签备份照常恢复且不清空现有标签。分类层级仍通过 `categories.json` 合并。整库文件级备份（`export_backup` / WebDAV / `deploy/backup.py`）本来就是完整 SQLite 快照，标签表随库一起备份和恢复；无标签表的老归档恢复时会剪掉指向已消失账目的关联，其余标签目录与有效链接保留。
- MCP 的标签增删/按标签汇总由后续链实现；分类 CRUD 与 `parent_id` 入参已由链 3（`AC-20261206-6`）在 `ledger_catalog.py` + `mcp_service.py` 实现，见 `docs/MCP_V120_COMPATIBILITY.md` 与 `docs/evidence/2026-12-06-chain3-category-merchant-rules/`。
- `versionName` / `versionCode` 未改动，按分工由出包链统一改为 1.49.4 / 74。
