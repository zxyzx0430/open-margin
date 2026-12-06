# AC-20261206-12 · MCP 只读 scope 拒绝矩阵证据

日期：2026-12-06
分支：`zxyzx0430/ac12-scope-matrix`（rebase 到 `d0463af2`，含 #74 自定义分类修复）
范围：用只读 token（`finance:read`）逐个调用全部 22 个写工具，验证全部被 403 拒绝且零副作用；并对照注册表，确认没有写工具被错误注册为只读。

所有请求都走真实 HTTP MCP 端点（ASGI `TestClient`，`POST /mcp/`），使用临时 SQLite 与真实签发的 OAuth token；没有接触生产账本。

## 结论

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| 22 个写工具全部拒绝 | 通过：22/22 HTTP 403，错误体均为 `{"detail": "finance:write scope required"}` | `scope-matrix.json` |
| 账本与配置表零变化 | 通过：10 张表调用前后计数完全一致 | `counts.json` |
| 被拒请求不写审计（AC-17） | 通过：403 调用 `mcp_audit` 新增 0 行 | `audit.json` |
| 同一 token 的读能力不受影响 | 通过：6/6 读工具 HTTP 200，含 `preview_import` 预览零写库 | `read-tools.json` |
| 注册表无越权 | 通过：38 个工具 = 16 读 + 22 写，`TOOL_SCOPES` 与 `readOnlyHint` 全部一致，0 处错注册 | `registry.json` |
| 写 token 对照 | 通过：同样的分类/商户规则写入在写 token 下 200，证明 403 来自 scope 而非无效参数 | `control-writes.json` |

`summary.json`：`ok: true`，10 项检查全部为 `true`。

## 注册表对照

`tools/list` 返回 38 个工具，与 `mcp_access.TOOL_SCOPES` 完全一致：

- `finance:read`（16）：`list_transactions`、`list_recent_transactions`、`get_bookkeeping_context`、`spending_summary`、`get_subscription_list`、`get_recurring_expense_candidates`、`personal_finance_long_term_trends`、`list_merchant_rules`、`finance_reconciliation_queue`、`finance_duplicate_review`、`get_monthly_budget`、`preview_import`、`export_transactions_csv`、`export_backup`、`webdav_list_backups`、`webdav_download_backup`
- `finance:write`（22）：`create_transactions`、`update_transactions`、`add_record`、`edit_record`、`exclude_record`、`delete_record`、`link_refund`、`register_merchant_rule`、`update_merchant_rule`、`delete_merchant_rule`、`add_subscription`、`edit_subscription`、`delete_subscription`、`set_monthly_budget`、`create_category`、`rename_category`、`delete_category`、`hide_category`、`restore_category`、`execute_import`、`restore_backup`、`webdav_upload_backup`

判据写在 `scripts/verify_mcp_scope_matrix.py`：注册表里缺 scope、`readOnlyHint=true` 却要求 `finance:write`、或 `readOnlyHint=false` 却只要求 `finance:read`，任一条命中即记为错注册。本次 `misregistered: []`、`fixes_applied: []`——**未发现越权，没有需要修正的注册**。

`preview_import` 保持 `finance:read` 是设计意图：它只做逐行校验和去重预览，`dry_run: true`，不写 `import_operations` / `transactions`；`execute_import` 才是写工具。本次分别验证了前者放行、后者拒绝。

## 逐个工具的响应

`scope-matrix.json` 里每个工具都保存了请求参数、所需 scope、HTTP 状态与完整错误体。22 项全部为：

```json
{"status": 403, "body": {"detail": "finance:write scope required"}}
```

按任务要求的分组：

| 分组 | 工具 | 结果 |
| --- | --- | --- |
| 批量写 | `create_transactions`、`update_transactions` | 403 / 403 |
| 单条写 | `add_record`、`edit_record`、`exclude_record`、`delete_record`、`link_refund` | 403 × 5 |
| 分类写 | `create_category`、`rename_category`、`delete_category`、`hide_category`、`restore_category` | 403 × 5 |
| 商户规则写 | `register_merchant_rule`、`update_merchant_rule`、`delete_merchant_rule` | 403 × 3 |
| 订阅写 | `add_subscription`、`edit_subscription`、`delete_subscription` | 403 × 3 |
| 预算写 | `set_monthly_budget` | 403 |
| 导入 | `execute_import`（`preview_import` 为只读，放行） | 403 |
| 备份恢复 | `restore_backup` | 403 |
| WebDAV | `webdav_upload_backup` | 403 |

`restore_backup` 的归档来自同一 token 调用 `export_backup` 的真实输出（含 `archive_sha256`），`execute_import` 的 CSV 与 `preview_import` 放行时使用的完全相同——两者都不是因为参数无效才被拒。

## 前后计数

`counts.json`，矩阵执行前后各取一次：

| 表 | 前 | 后 |
| --- | --- | --- |
| `transactions` | 2 | 2 |
| `categories` | 19 | 19 |
| `merchant_rules` | 1 | 1 |
| `refund_links` | 0 | 0 |
| `expense_budgets` | 0 | 0 |
| `import_operations` | 0 | 0 |
| `import_operation_records` | 0 | 0 |
| `transaction_splits` | 0 | 0 |
| `sync_journal` | 2 | 2 |
| `mcp_audit` | 11 | 11 |

`mcp_audit` 的 11 行来自矩阵之前的对照写入与 6 次读调用；矩阵的 22 次 403 没有新增任何行。`audit.json` 以 `MAX(rowid)` 为基线，矩阵后新增行数为 0。

## 复现

依赖按 `backend/requirements.txt` 安装（`fastapi 0.165.0`、`starlette 1.10.0`、`mcp 1.30.0`）。在仓库根目录：

```powershell
python scripts/verify_mcp_scope_matrix.py `
  --output docs/evidence/2026-12-06-ac12-scope-matrix
```

退出码 0 表示 `summary.json` 全部检查通过。脚本自建临时数据库、临时 OAuth 库和临时备份目录，不读取任何环境凭据。

对应回归测试在 `backend/test_mcp_protocol.py`：

```text
test_read_only_scope_is_denied_for_every_write_tool_with_zero_side_effects
```

它断言 22 个写工具与 `mcp_access.WRITE_TOOLS` 集合相等、逐个 403、错误体一致、10 张表计数不变、被拒调用零审计行、5 个读工具仍放行、`preview_import` 为 `dry_run`，并复核对 `tools/list` 的注册表校验。

测试结果：

```text
python -m unittest discover -p 'test_*.py'
Ran 223 tests in 77.468s
OK

python ../scripts/check-public-ready.py
PUBLICATION_STATIC_CHECK_OK (1282 candidate files).
```

## 未验证 / 风险

1. 只验证了 `/mcp/` 这一条入口；若反向代理或部署层额外放宽 scope，不在本次证据范围内。
2. 写 token 的正向对照只覆盖分类与商户规则写入（`control-writes.json`），其余写工具的正向路径由既有测试覆盖，本次没有逐一重跑全部 22 个成功写入。
3. 403 在工具分发前返回，因此这些请求也不会触发工具内部校验；这正是不写审计、不产生副作用的原因。
4. `webdav_upload_backup` 被拒时未读取 WebDAV 环境变量，也未发起网络请求；未连真实 WebDAV 服务。
5. 证据使用合成账本与临时数据库，未在生产数据或 Android 客户端上验收。
