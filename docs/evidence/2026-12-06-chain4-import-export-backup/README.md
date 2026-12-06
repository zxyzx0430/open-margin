# 链 4 上半 · MCP 导入 / 导出 / 备份 / WebDAV 证据

日期：2026-12-06
分支：`zxyzx0430/chain4-import-export-backup`（rebase 到 `910566b6`，含 #71 / #73）
范围：AC-20261206-8 / 9 / 10 / 11，以及 AC-17 对新工具的自动审计覆盖。

所有数据均为脚本生成的合成账本，写入临时 SQLite；没有接触生产账本、真实账单或真实 WebDAV 服务。

## 结论

| AC | 结果 | 关键证据 |
| --- | --- | --- |
| AC-8 导入预览 / 执行 | 通过 | `import-preview.json`、`import-execute.json`、`import-bill.csv` |
| AC-9 App 同格式导出 | 通过，字节一致 | `export-compare.json`、`mcp-export.csv`、`app-export.csv` |
| AC-10 备份导出 / 恢复 | 通过；无 confirm 拒绝且零写入；恢复后摘要与归档一致 | `backup-export.json`、`backup-restore.json`、`backup.zip` |
| AC-11 WebDAV | 通过；上传/列出/下载闭环；凭据零出现 | `webdav-upload.json`、`webdav-list.json`、`webdav-download.json`、`webdav-log.txt` |
| AC-17 审计 | 新增 8 个工具全部落审计行 | `audit.json` |

汇总检查：`summary.json`（`ok: true`，11 项检查全部为 `true`）。

## 复现

环境：Windows 10、Python 3.13、Java 17、Kotlin 2.0.21（Gradle 缓存内已有，不联网下载）。依赖按 `backend/requirements.txt` 安装（`fastapi 0.165.0`、`starlette 1.10.0`、`mcp 1.30.0`），与 CI 和部署一致。

```powershell
# 1. 真实 Android BillExport.kt + 证据 harness
pwsh -NoProfile -File scripts/app_export_reference/compile.ps1

# 2. 生成全部证据（临时数据库 + 本地回环 WebDAV 测试服务器）
python scripts/verify_mcp_import_export_backup.py `
  --output docs/evidence/2026-12-06-chain4-import-export-backup `
  --app-classes .tmp-appexport `
  --kotlin-stdlib <path-to-kotlin-stdlib-2.0.21.jar>
```

脚本退出码为 0 表示 `summary.json` 中全部检查通过。`--kotlin-stdlib` 省略时会跳过 App 导出对比，不影响 AC-8/10/11。

测试：

```powershell
cd backend
python -m unittest test_mcp_import_export test_mcp_backup test_mcp_webdav -v
python -m unittest discover -p 'test_*.py'
```

## AC-8：`preview_import` / `execute_import`

输入 `import-bill.csv` 共 6 行数据（归一化账本 CSV），刻意包含三类状态：

- 2 行合法新记录
- 1 行与账本中已有记录完全相同（重复）
- 2 行错误：`amount_cents` 非整数、`source` 不在允许集合
- 1 行带 `external_id` 的合法收入

`import-preview.json`：

- HTTP 200，`dry_run: true`，`operation_id: null`
- `valid: 3`、`duplicates: 1`、`invalid_rows: 2`
- 预览前后记录数均为 5，**预览没有写库**
- 错误行带具体原因：`amount_cents must be an integer`、`source must be one of ...`

`import-execute.json`：

- HTTP 200，`operation_id: imp_828c76f6035646b3af157734b7032604`
- `valid: 3`、`duplicates: 1`、`invalid_rows: 2`
- 逐行 `(row, status)` 分组与 preview 完全一致
- 执行前 5 条，执行后 8 条
- `import_operations` 记录 `written_rows: 3`、`duplicate_rows: 1`、`error_rows: 2`
- `import_operation_records` 有 3 条 `transaction` 关联，供 AC-13 撤销使用

重复判定基于 event id（`csv:<sha256(identity)>`）；带 `external_id` 的行在同一文件内重复时，只有第一行算 `valid`，后续行按 `duplicate external_id in this file` 计为 `duplicate`，预览与执行一致；没有 `external_id` 的两笔完全相同的真实消费仍按两笔处理，不做合并。墓碑记录另计入 `skipped_deleted`，不计入 `duplicates`，与旧 HTTP 响应口径一致。

## AC-9：`export_transactions_csv`

同一账本（8 条记录），MCP 导出与 App 导出各一份：

```text
$ sha256sum docs/evidence/2026-12-06-chain4-import-export-backup/mcp-export.csv \
             docs/evidence/2026-12-06-chain4-import-export-backup/app-export.csv
3a9e6a3ec737567ab3ffd0f2b4317c0b1dc1b9ffc3e7e17b938eb54f07eab9c5 *.../mcp-export.csv
3a9e6a3ec737567ab3ffd0f2b4317c0b1dc1b9ffc3e7e17b938eb54f07eab9c5 *.../app-export.csv

$ wc -l .../mcp-export.csv .../app-export.csv
   9 .../mcp-export.csv
   9 .../app-export.csv

$ cmp .../mcp-export.csv .../app-export.csv && echo "cmp: identical"
cmp: identical
```

9 行 = 1 行表头 + 8 条记录。两文件字节一致：UTF-8 BOM、CRLF、中文列名与标签、RFC 4180 引号、金额两位小数、按时间倒序都相同。本次两侧都按 `Asia/Shanghai` 渲染；如果 Android 设备时区与后端 `FINANCE_TIMEZONE` 不同，时间列文本会不同，列名、列序和行数仍一致。

`app-export.csv` 不是重新实现的“模拟 App 格式”，而是用未修改的
`android/app/src/main/java/com/qingheng/app/billexport/BillExport.kt`
加 `scripts/app_export_reference/AppExportMain.kt` 编译执行得到；输入
`app-export-input.tsv` 由账本按 `timestamp_ms DESC, id DESC` 生成，时间和金额原样传入。
编译命令见 `scripts/app_export_reference/compile.ps1`。

已知限制：后端 `transactions` 表没有 `account` / `note` 列（同步协议从不上传设备本地备注），因此这两列在两侧都为空；其余列逐字节一致。账本中如有非空账户/备注，App 导出会包含它们，而 MCP 导出无法提供。

## AC-10：`export_backup` / `restore_backup`

`backup-export.json` / `backup.zip`：

- 归档格式 `open-margin-backend-backup` v1，包含 `transactions.sqlite3`、`oauth.sqlite3`、`manifest.json`
- 账本摘要：8 条记录，SHA-256 `0abb00c3...`
- 归档 SHA-256 `8cdb6e28ef8e59e8ee91cefd9bcbcad3dcec8ee1b523d156ff16b813a415e89c`

`backup-restore.json`：

1. **无 confirm 拒绝**：传 `confirm: false`（且归档内容无效）→ `{"error": "confirm=true is required for backup restore", "restored": false}`；前后记录数均 8，账本摘要均 `0abb00c3...`，数据库未变。
2. **恢复前制造差异**：删除 1 条、插入 1 条 → 摘要变为 `9be4fd71...`。
3. **confirm=true 恢复**：`restored: true`，写库前生成 `pre-restore-*.zip` 安全备份；恢复后摘要回到 `0abb00c3...`，与归档 manifest 的账本摘要完全一致。
4. 写入 `restore_requires_new_sync_id = 1`，提示重启后端轮换同步身份。

事务性失败回滚由 `backend/test_mcp_backup.py` 覆盖：

- `test_constraint_failure_rolls_back_the_whole_restore`：构造约束失败，整库回到恢复前状态
- `test_corrupt_archive_is_rejected_before_any_write`：校验失败不写库
- `test_schema_mismatch_is_rejected_before_any_write`：表结构不匹配不写库

恢复只替换 Finance 账本；归档中的 OAuth / Wallos 库只校验、不落盘。归档中存在的表整体替换，不存在的表保持原样。

## AC-11：WebDAV

`webdav-upload.json`、`webdav-list.json`、`webdav-download.json`：

- 上传：`uploaded: true`，文件名 `open-margin-backup-20261206-064445.zip`，SHA-256 `8d893e29...`
- 列出：`count: 1`，名称、大小、修改时间与上传一致
- 下载：SHA-256 `8d893e29...`，与上传一致；manifest 中的账本摘要仍为 8 条 / `0abb00c3...`

凭据只通过环境变量 `FINANCE_WEBDAV_URL` / `FINANCE_WEBDAV_USERNAME` /
`FINANCE_WEBDAV_PASSWORD` 注入，不进入工具参数。证据脚本内定义固定 canary
（`scripts/verify_mcp_import_export_backup.py` 的 `WEBDAV_PASSWORD`），不写入任何响应或日志。
下面从脚本读取该值后对日志 grep：

```text
$ CANARY=$(sed -n 's/^WEBDAV_PASSWORD = "\(.*\)"/\1/p' \
    scripts/verify_mcp_import_export_backup.py)
$ grep -rn "$CANARY" docs/evidence/2026-12-06-chain4-import-export-backup/webdav-log.txt \
    backend/ 2>/dev/null
$ echo "grep exit=$? (1 = zero matches)"
grep exit=1 (1 = zero matches)
```

`webdav-log.txt` 只包含 MCP 请求日志；`webdav-server-requests.log` 只记录方法 + 路径，
不记录 Authorization 头。脚本还会在生成后自检所有证据 JSON / 日志 / CSV 文本文件，
确认 canary 零出现（`summary.json` 的 `ac11_no_credentials_in_evidence`）。

本次使用本地回环 HTTP WebDAV 测试服务器（`FINANCE_WEBDAV_ALLOW_HTTP` 未设置，回环地址按设计允许 HTTP）。真实第三方 WebDAV 服务与 HTTPS 链路未在本次验收中连测。

## AC-17：审计自动覆盖

`audit.json` 记录了两个快照：

- 恢复前：`preview_import`、`execute_import`、`export_transactions_csv`、`restore_backup`（失败）、`export_backup`
- 恢复后：上述备份中的行 + `restore_backup`（成功）、`webdav_upload_backup`、`webdav_list_backups`、`webdav_download_backup`

8 个新工具全部有 `tool`、`scope`、`success`、`duration_ms`、`token_id` 审计行，读写 scope 正确，表中仍不保存金额、商户、请求体或响应体。

注意：确认恢复会整体替换 Finance 数据库，因此 `mcp_audit` 也会回到归档时的状态，备份之后产生的审计行被替换。这是“整库恢复”语义的直接结果，不是审计被绕过；`audit.json` 的两个快照同时保留了恢复前后的视图。若后续要求审计跨恢复不可回退，需要把 `mcp_audit` 排除在恢复范围外，属于新的产品决策。

## 测试结果

新增测试：

```text
Ran 25 tests in 9.515s
OK
```

覆盖：

- `test_mcp_import_export`：预览零写入、三态计数、preview/execute 分组一致、重复执行幂等、XLSX（含 DTD 拒绝、列越界拒绝、行超限拒绝）、同文件 `external_id` 重复、墓碑、整文件错误、App 契约 golden、审核状态不过滤、scope 表
- `test_mcp_backup`：manifest/摘要、无 confirm 拒绝、事务恢复、损坏归档、表结构不匹配、约束失败回滚、operation 关联
- `test_mcp_webdav`：上传/列出/下载、凭据不出现在错误与日志、非法文件名、未配置、保留 10 份
- `test_mcp_protocol`：大请求体（5 MiB）能到达工具层，`/mcp/` 上限 96 MiB 足以承载 64 MiB 归档的 base64

全量后端测试（rebase 到 `origin/main` 后）：

```text
Ran 219 tests in 65.172s
OK
```

## 未验证 / 风险

1. 导入是**归一化账本 CSV/XLSX**，不是微信/支付宝原始账单解析器；原始账单仍需 App 的 `BillImportParser`。后端没有该解析能力，本次没有新增。
2. 没有 XLSX 导出（cut 明确列为 Out）。
3. 合成账本没有非空 `account` / `note`；这两列无法从后端导出。
4. 没有 Android 真机、真实 App、真实生产账本参与；App 侧证据是真实 `BillExport.kt` 编译执行的结果，不是设备截图。
5. WebDAV 只对本地回环测试服务器验收；未连真实网盘，未验证 HTTPS 证书、代理、超时和大文件。
6. 恢复是整库替换，会回退 `mcp_audit` / `import_operations` 到归档时点；撤销 AC-13 需要以最新状态为准。
7. 多实例并发恢复、恢复期间客户端写入未做压测；单实例下由 `BEGIN IMMEDIATE` 串行化。
8. 预览/执行上限 3 MB、10,000 行；导出上限 100,000 行；备份与 WebDAV 下载上限 64 MiB。这些上限未做边界压力测试。
