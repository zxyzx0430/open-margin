# AC-20261206-13 · MCP 撤销（批量写 / 导入 / 删除）证据

日期：2026-12-06
分支：`zxyzx0430/ac13-undo`（从 `57658801` 开出）
范围：`undo_operation(operation_id)` 撤销 `create_transactions` / `update_transactions`、`execute_import`、`delete_record`；幂等、归属校验、事务回滚、同步版本。

所有调用都走真实 HTTP MCP 端点（ASGI `TestClient`），使用临时 SQLite 与真实签发的 OAuth token；没有接触生产账本。批量操作的 `operation_id` 由固定 `request_id` 派生，可复现；导入和删除的 `operation_id` 由服务端每次随机生成，下文引用的是本次提交证据里的值，准确值以对应 JSON 为准。

## 结论

| 场景 | 操作前 → 操作后 → 撤销后 | 结果 | 证据 |
| --- | --- | --- | --- |
| 批量创建 | ids `[1]` / 800 分 → `[1,2,3]` / 5000 → `[1]` / 800 | id 集合与总额完全一致 | `batch-create.json` |
| 批量更新 | id 4/5：1000 分 / Old One、2000 分 / Old Two → 1500 / New One、2000 / SHOPPING → 原值 | 字段逐个恢复 | `batch-update.json` |
| 导入 | 4 行 / 4700 分 → 6 行 / 7100 分 → 4 行 / 4700 分 | 只移除本次导入的 2 行，导入前 4 行不动 | `import.json` |
| 删除 | id 9 / 4321 分 → 行删除 + 墓碑 revision 20 → 同 id 同字段恢复 + upsert revision 22 | 同 id、同字段、标签恢复，同步版本更高 | `delete.json` |

`summary.json`：`ok: true`，23 项检查全部为 `true`（另含 `all_checks_pass` 汇总位）。

## 批量创建

`create_transactions` 一次写入 2 条（1200 + 3000 分），响应新增 `operation_id`：

```json
{"ok": true, "written": 2, "operation_id": "bop_f52824e754c4dc6cbb1d71a3c730a94e",
 "items": [{"id": 2, "written": true}, {"id": 3, "written": true}]}
```

撤销后：

```json
{"ok": true, "undone": true, "already_undone": false, "kind": "batch_create",
 "removed": 2, "skipped": 0,
 "items": [{"id": 2, "removed": true}, {"id": 3, "removed": true}]}
```

操作前、操作后、撤销后的完整 id 集合与总额都在 `batch-create.json` 的 `before` / `after_create` / `after_undo` / `comparison` 中，`ids_equal` 与 `total_cents_equal` 均为 `true`。

## 批量更新

批量更新改了 2 条记录的 3 个字段；响应里的 `operation_id` 用于撤销：

```json
{"operation_id": "bop_fc631e974d06070fca679dacafc0e60d",
 "items": [{"id": 4, "changed_fields": ["amount_cents", "merchant"]},
           {"id": 5, "changed_fields": ["category"]}]}
```

撤销时按记录的旧值/新值逐字段核对，再写回旧值；`after_undo` 与 `before` 完全一致。若批量更新之后又有人改了同一字段，撤销会拒绝整次操作并列出冲突字段（`backend/test_mcp_undo.py` 的 `test_update_batch_undo_refuses_to_overwrite_a_later_edit`），不会覆盖后来的修改。撤销时还会重新检查 `prepare_edit` 的既有约束：若后来的退款金额高于操作前的金额，拒绝恢复（`test_update_batch_undo_refuses_to_break_a_later_refund_link`）；若已关联退款的交易被恢复成 `TRANSFER`，拒绝（`test_update_batch_undo_refuses_to_restore_transfer_with_a_linked_refund`）；若旧分类已被删除，也拒绝恢复（`test_update_batch_undo_refuses_to_restore_a_deleted_category`）。

## 写权限客户端的响应裁剪

只有 `finance:write`、没有 `finance:read` 的客户端，用同一 OAuth client 的写 token 撤销自己的批量更新时，撤销照常执行，但响应不返回记录内容（`write-only.json`）：

```json
{"ok": true, "undone": true, "kind": "batch_update", "restored": 1,
 "items": [{"id": 11, "changed_fields": ["amount_cents", "merchant"]}]}
```

`items` 里没有 `old`/`new`，响应体中也不出现操作前后的金额和商户；冲突响应同样只保留 `id`/`field`/`reason`，`already_undone` 重放按同一规则裁剪。读+写 token 仍能看到完整旧值，用于审计与人工核对。

## 导入

先导入 1 行作为“导入前已有数据”，再导入 2 行：

```json
{"operation_id": "imp_42fe046dfa5c417b872e9a3f32aac9bd", "valid": 2}
```

撤销只删除 `import_operation_records` 中本次写入的 id 7、8；`import.json` 中 `before` 与 `after_undo` 的 id 集合（1、4、5、6）和总额（4700 分）完全一致，导入前的 `Import Seed` 行仍在。预览用的 `preview_import` 不在撤销范围（只读）。

## 删除与同步

删除 `test:ac13:delete`（id 9，4321 分）后：

```json
{"deleted": true, "tx_id": 9, "event_id": "test:ac13:delete",
 "operation_id": "del_2e7806f3659e453e982124da9aa22cf0",
 "tombstone_revision": 20, "tombstone_action": "delete", "splits_removed": 1}
```

撤销后：

```json
{"ok": true, "restored": true, "tx_id": 9, "event_id": "test:ac13:delete",
 "sync": {"revision": 22, "action": "upsert"}}
```

`delete.json` 的 `journal_after_delete` 与 `journal_after_undo` 是设备同步端点 `/api/v2/sync/changes` 的真实返回：先 revision 20 的 `delete`，撤销后新增 revision 22 的 `upsert`，记录内容与删除前一致；拆分明细也恢复为 1 条。`tags_before` / `tags_after_delete` / `tags_after_undo` 与 `tag_rows_after_*` 显示删除时标签链接一并移除、撤销后恢复为 `ac13-delete`；恢复通过 `ledger_catalog.find_tag` 的 ASCII NOCASE 身份匹配，与 `tag_identity()` 一致，已删除的标签跳过并列入 `tags_skipped`。

`client_replay` 按现有客户端的处理方式重放这两条变更：先 `syncDeleted=true`，再收到更高版本的 `upsert` 后变回 `syncDeleted=false`，且 `event_id` 不变。普通客户端看到的仍然是删除墓碑，只有拉取到新版本的客户端才恢复该记录；老客户端不需要改代码即可收敛。

若删除后同一 `event_id` 已被新记录占用，撤销拒绝而不是覆盖：

```json
{"ok": false, "error": "an active transaction already uses this event_id; ..."}
```

## 幂等

同一 `operation_id` 再撤销一次：

```json
{"ok": true, "undone": false, "already_undone": true, "kind": "import",
 "removed": 2, "skipped": 0}
```

第二次调用返回首次撤销的结果摘要并标记 `already_undone`，不再写库；`after_second_undo` 与第一次撤销后的 id 集合、总额完全一致。

## 归属与账本

用 client A 创建操作，client B 撤销：

```json
{"ok": false, "undone": false, "kind": "batch_create",
 "error": "operation belongs to a different MCP client"}
```

账本未发生任何变化；随后 client A 自己撤销成功。归属按 OAuth `client_id` 记录（同一客户端刷新 token 后仍可撤销自己的操作），不是按单个 access token。操作同时记录创建时的 `sync_v2_server_id`；账本身份变化后撤销返回 `operation belongs to a different ledger`（`ledger-identity.json`）。升级前创建的导入/批量操作没有归属记录，只有本地管理员（或本地 stdio）能撤销。

## 注册表与审计

`undo_operation` 已注册为 `finance:write`，`readOnlyHint=false`、`idempotentHint=true`；工具总数 46（18 读 + 28 写，含 AC-14 的 7 个标签工具），与 `mcp_access.TOOL_SCOPES` 完全一致（`registry.json`）。

8 次 `undo_operation` 调用全部落入 `mcp_audit`（1 次 `finance:write`、7 次 `finance:read finance:write`），其中 1 次是 client B 的拒绝（`success=0`），其余成功（`audit.json`）。被 403 拒绝的请求仍不写审计（AC-12 证据保持不变）。

## 复现

依赖按 `backend/requirements.txt` 安装（`fastapi 0.165.0`、`starlette 1.10.0`、`mcp 1.30.0`）。在仓库根目录：

```powershell
python scripts/verify_mcp_undo.py `
  --output docs/evidence/2026-12-06-ac13-undo
```

退出码 0 表示 `summary.json` 全部检查通过。脚本自建临时数据库、临时 OAuth 库，不读取任何环境凭据。

回归测试：

```text
python -m unittest test_mcp_undo          # Ran 21 tests, OK
python -m unittest discover -p 'test_*.py'  # Ran 264 tests, OK
```

`test_mcp_undo` 覆盖：创建/更新/导入/删除四类撤销、幂等重放、事务回滚（一条已关联退款时整批不删）、后续编辑冲突、退款金额约束、恢复 `TRANSFER` 与已删除分类的拒绝、同一行在批次内被更新两次、事件 id 复用拒绝、跨客户端拒绝、跨账本拒绝、升级前 create 批量可撤销、升级前 update 批量明确拒绝、未知操作与 `backup_restore` 拒绝、写权限客户端的响应裁剪（成功、冲突、重放、删除标签）、注册表 scope。

## 设计要点（为什么不会误伤）

- 每个可撤销操作在 `undo_operations` 中记录它**实际触碰的 id**：批量创建/导入记录写入的 id，批量更新记录每个字段的旧值与新值，删除记录整行快照、拆分明细、订阅关联和标签。撤销只读这些记录，不按当前账本状态推断目标。
- 批量更新撤销先核对“操作后的值”仍是当前值；任一字段被后续修改过就整次拒绝，避免覆盖后来的编辑。恢复值还须满足 `prepare_edit` 的约束：退款金额、`TRANSFER` 分类和分类存在性。
- 只有写权限的客户端撤销时，响应经 `include_read_details` 裁剪后才返回（包括冲突与重放），不会把记录的旧值或当前值泄露给没有 `finance:read` 的 token。
- 标签按名称快照恢复，并统一走 `ledger_catalog.find_tag`（与 `tag_identity()` 相同的 ASCII NOCASE 身份），没有在 undo 路径里另写一套大小写规则。
- 删除撤销在同一事务内以原 `id` 重新插入；`transactions` 的 insert 触发器产生新的 `sync_journal` upsert 版本，高于墓碑的 delete 版本。
- 所有撤销在单个 `BEGIN IMMEDIATE` 内完成；任一条冲突或 SQL 失败都会回滚。
- 归属（`client:<client_id>`）与账本身份（`sync_v2_server_id`）在创建时写死，撤销时校验。

## 未验证 / 风险

1. 升级前创建的批量**更新**操作没有旧值快照，无法在不猜测的前提下撤销；工具会明确拒绝并提示，不会部分恢复。升级前的批量创建和导入仍可撤销（id 已在旧记录中）。
2. 撤销导入/批量创建时，如果记录已关联退款或已匹配银行流水，需先解绑；这是与 `delete_record` 一致的约束。
3. 批量更新撤销不恢复被既有触发器清掉的银行流水匹配（触发器只解绑、不重绑）；金额、分类、商户、时间等业务字段会恢复。
4. 删除撤销时若标签已被删除，只恢复仍存在的标签并在 `tags_skipped` 中列出；订阅周期若已被新记录占用则整次拒绝。
5. `tag_transactions` 是独立的标签批次，不属于 `undo_operation` 的撤销范围；标签批次本身仍按 `request_id` 幂等重放。
5. 未在真实 Android 客户端上做撤销后的同步回放；`delete.json` 的 `client_replay` 是按现有 `BidirectionalSyncClient` 语义对真实同步载荷的模拟，不是设备实测。
6. 未在生产账本上执行撤销；证据全部使用合成数据与临时 SQLite。
