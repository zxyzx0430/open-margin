# AC-20261206-14 证据：MCP 标签工具（2026-12-06）

对应任务 AC-20261206-14 的后端部分：标签管理、单条/批量打标与去标、按标签筛选、按标签汇总，以及“分类总额不变”的反证。所有证据由仓库内脚本在临时合成 SQLite 上生成，通过真实的 FastAPI ASGI 应用、OAuth scope 中间件与 MCP JSON-RPC 路径，不接触生产账本。

## 复现命令

```sh
python scripts/verify_mcp_tags.py \
  --output docs/evidence/2026-12-06-ac14-tags-mcp/evidence.json
```

脚本使用 `finance:read` 与 `finance:write` 两个 OAuth token。`evidence.json` 中每个 `operations[]` 都保存完整的 JSON-RPC 请求（token 脱敏为 `<finance:read token>` / `<finance:write token>`）、HTTP 状态与完整响应；`snapshots` 保存标签写入前后的账目业务列、分类汇总、`tags` / `transaction_tags` 表状态；`checks` 汇总 37 项断言，本次运行 `failed: []`。

## 工具清单（45 个 = 18 只读 + 27 写入）

本次新增 7 个工具。写工具注册 `finance:write`，读工具注册 `finance:read`；`mcp_audit` 由既有 HTTP 中间件自动覆盖（`checks.new_tools_audited=true`）。

| 工具 | scope | 请求参数 | 响应要点 |
| --- | --- | --- | --- |
| `list_tags` | finance:read | 无 | `items[]`：`id`、`name`、`color_argb`、`created_at_ms`、`updated_at_ms`、`transaction_count`；`count` |
| `tag_summary` | finance:read | `start_ms`、`end_ms` | `groups[]`：`tag`、`currency`、`direction`、`count`、`total_cents`；`untagged[]`；`note` |
| `create_tag` | finance:write | `name`、可选 `color_argb` | `created`、`revived`、`tag`；同名存活标签拒绝 |
| `rename_tag` | finance:write | `tag`、`new_name` | `renamed`、`tag`、`transactions_updated`；链接保留 |
| `delete_tag` | finance:write | `tag`、`confirm=true` | `deleted`、`tag_id`、`detached_transactions`、`links_removed` |
| `tag_record` | finance:write | `tx_id`、`add_tags?`、`remove_tags?` | `ok`、`tags`（最终集合）、`added`、`removed`、`changed`、`tag_count` |
| `tag_transactions` | finance:write | `request_id`、1..100 条 `{id, add_tags?, remove_tags?}` | `applied`、`written`、逐条 `tags`/`added`/`removed`；整批原子、按 `request_id` 幂等 |

`list_transactions` 增加 `tags` 参数（不是新工具），与 HTTP `GET /api/v1/transactions` 共用 `backend/transaction_query.py`；每个返回 item 额外带 `tags`。

## 操作与证据位置

`evidence.json.operations[].step` 即下表“证据 step”：

| 验证点 | 证据 step | 结果 |
| --- | --- | --- |
| 读 token 不能写标签 | `create_tag with finance:read (denied)` | HTTP 403，无副作用 |
| 写 token 不能读标签 | `list_tags with finance:write (denied)` | HTTP 403 |
| 建标签 | `create_tag 旅行`、`create_tag 出差 color_argb` | `created=true`，颜色保留 |
| 重名拒绝 | `create_tag 旅行 again (rejected)` | `error` 含 `already exists` |
| 单条打标 | `tag_record tx1 add 旅行+出差` | `tags=["出差","旅行"]`，`added` 两项 |
| 重复打标 no-op | `tag_record tx1 add 旅行 again (no-op)` | `changed=false`、`added=[]` |
| 去标 | `tag_transactions tx2 add 出差, tx1 remove 出差` 的 tx1 结果 | `removed=["出差"]` |
| 不存在的账目 | `tag_record missing tx (rejected)` | `error` 含 `not found` |
| 同一标签既加又删 | `tag_record add+remove same tag (rejected)` | `error` 含 `same request` |
| 标签清单与计数 | `list_tags` | `{"出差": 2, "旅行": 4}` |
| 单标签筛选 | `list_transactions tags=[旅行]` | 4 条（含排除行；列表不按审核状态过滤） |
| 多标签 AND | `list_transactions tags=[旅行,出差] (AND)` | 仅同时带两个标签的 tx1 |
| 与分类/方向/金额叠加 | `list_transactions tags=[旅行]+category+amount` | 仅 tx1 |
| 批量原子成功 | `tag_transactions tx2 add 出差, tx1 remove 出差` | `applied=true`、`written=2` |
| 批量幂等重放 | `tag_transactions replay same request_id` | `idempotent_replay=true`，链接数仍为 6 |
| 批量原子失败 | `tag_transactions one bad id (whole batch rejected)` | `applied=false`、`written=0`，tx3 未被打上“临时” |
| 改名保留链接 | `rename_tag 旅行 -> 旅行出差` | `transactions_updated=4`，筛选仍返回 4 条 |
| 改名冲突 | `rename_tag 旅行出差 -> 出差 (rejected)` | `error` 含 `already exists` |
| 按标签汇总 | `tag_summary range` | 见下 |
| 删除需确认 | `delete_tag 旅行出差 without confirm (rejected)` | `error` 含 `confirm=true` |
| 删除影响行数 | `delete_tag 旅行出差 confirm=true` | `detached_transactions=4`、`links_removed=4` |
| 删除后清单/筛选 | `list_tags after delete`、`list_transactions tags=[旅行出差] after delete` | 仅剩“出差”；已删标签不命中 |
| 同名重建只复活定义 | `create_tag 旅行出差 again (revived, no old links)` | `revived=true`，旧链接不复活 |

## 按标签汇总的口径

`tag_summary` 本次证据（`operations[step="tag_summary range"]`）：

| tag | currency | direction | count | total_cents |
| --- | --- | --- | --- | --- |
| 旅行出差 | CNY | EXPENSE | 2 | 2000 |
| 旅行出差 | USD | EXPENSE | 1 | 500 |
| 出差 | CNY | EXPENSE | 1 | 800 |
| 出差 | CNY | INCOME | 1 | 5000 |

- **币种口径**：按币种分别成组，永不合并、不做汇率换算；同一标签的 CNY 与 USD 是两行。
- **排除项**：与 `/api/v1/summary`、`spending_summary`、`get_bookkeeping_context.month_summary` 相同的 `ACTUAL_LEDGER_ROW`；被排除的 `ac14:tx:excluded`（9999 分、EXPENSE、FOOD、`review_status=excluded`）没有进入任何标签组（`checks.summary_excludes_non_actual_rows=true`）。
- **多标签不跨组相加**：一笔账目带 N 个标签会出现在 N 个标签组；要得到总额必须先选定一个标签。`untagged` 是不带任何存活标签的账目，与标签组不重叠。

## AND 还是 OR

多标签筛选选择 **AND（交集）**：

1. `list_transactions` 既有契约是“所有筛选条件取交集”，`tags` 只是又一个筛选条件；选 OR 会让加第二个标签反而扩大结果，与日期/分类/金额的行为不一致。
2. 标签是账目的附加分类，问“既属于旅行又属于出差”是最常见的收窄查询；需要“任一标签”时可以分多次查询再合并，语义清晰且不会误扩。
3. HTTP 与 MCP 共用同一个解析器和 SQL 构造器，AND 只需为每个标签加一个 `EXISTS`，不存在两套语义。

## 分类总额不变的反证

四层证据，均为实际运行：

1. `evidence.json.snapshots.before_tag_writes` 与 `after_tag_writes` 逐列对比：`business_rows` 包含 `timestamp_ms`、`amount_cents`、`currency`、`direction`、`category`、`merchant`、`review_status`、`event_time_needs_confirmation`，`checks.business_columns_unchanged=true`；`category_totals`（`GROUP BY currency,direction,category` 的 `COUNT`/`SUM`）完全相等，`checks.category_totals_unchanged=true`。
2. `backend/test_mcp_protocol.py::test_tag_crud_tagging_filtering_and_category_totals`：通过真实 MCP 完成建标签、打标、去标、改标签汇总、删标签后，业务列与分类汇总仍与操作前逐项相等。
3. `backend/test_ledger_catalog.py::test_tag_lifecycle_never_changes_business_columns`：数据层做同样的列级对比，并覆盖 20 标签上限、既加又删、改名冲突、删除计数与墓碑复活。
4. `backend/test_ledger_catalog.py::test_tags_do_not_change_category_totals`：既有的同步写入路径测试继续通过。

## 测试（实际运行）

环境：Windows，Python 3.13.13，隔离 venv 按 `backend/requirements.txt` 安装（mcp==1.30.0、fastapi==0.165.0、starlette==1.10.0）。

```sh
cd backend
python -m unittest test_transaction_query test_ledger_catalog test_mcp_protocol
                                               # Ran 67 tests in 18.825s ... OK
FINANCE_PUBLIC_URL=https://finance.example.com/finance \
  python -m unittest discover -p 'test_*.py'   # Ran 243 tests in 110.623s ... OK
```

| 证据 | 位置 |
| --- | --- |
| 工具计数 45（18 读 / 27 写）、注解与 scope 一致 | `backend/test_mcp_protocol.py::test_list_is_stable_and_every_tool_is_scoped`、`test_tool_annotations_match_read_write_scopes` |
| 读 token 拒绝全部 27 个写工具且零副作用 | `backend/test_mcp_protocol.py::test_read_only_scope_is_denied_for_every_write_tool_with_zero_side_effects` |
| 标签 CRUD、单条打标/去标、AND 筛选、汇总、分类总额不变 | `backend/test_mcp_protocol.py::test_tag_crud_tagging_filtering_and_category_totals` |
| 汇总币种分离与排除行 | `backend/test_mcp_protocol.py::test_tag_summary_keeps_currencies_separate_and_excludes_review_rows` |
| 批量原子/幂等/重放/未知字段 | `backend/test_mcp_protocol.py::test_tag_batch_is_atomic_idempotent_and_replay_safe` |
| 标签筛选与 HTTP/MCP 双端一致 | `backend/test_transaction_query.py::test_tag_filter_is_and_case_insensitive_and_matches_http` |
| 数据层标签生命周期与列级不变 | `backend/test_ledger_catalog.py::test_tag_lifecycle_never_changes_business_columns` |
| 标签标识与 SQLite NOCASE 一致（`Straße` / `STRASSE`） | `backend/test_ledger_catalog.py::test_tag_identity_is_sqlite_nocase_not_python_casefold`、`backend/test_transaction_query.py::test_tag_filter_uses_sqlite_nocase_identity` |
| 改名/删除到达已同步设备 | `backend/test_ledger_catalog.py::test_tag_rename_and_delete_reach_devices_that_already_synced` |
| 只读 scope 矩阵（含新增写工具） | `python scripts/verify_mcp_scope_matrix.py --output <tmp>`，本次运行 `all_checks_pass: true` |
| 查询双端一致回归 | `python scripts/verify_transaction_query_parity.py`，本次运行 `ok: true` |

## 未做 / 风险

- **只做后端 MCP**：未改 Android。App 端的标签管理界面、本地 `tags` / `transaction_tags` 与服务器标签目录的增量同步属于另一个 worker；本次只保证服务端标签名与链接表语义正确，并通过既有 `tag_revision` 触发器和显式递增让已同步设备能拉到改名/删除结果。
- **改名/删除在设备本地的表现**：Android 当前按“标签名”同步；服务端改名后，设备下一次拉取会新增新名称并解除旧名称链接，但旧名称在设备本地目录里可能仍是“存活但无链接”。这是客户端目录同步的问题，后端不伪造删除通知；删除标签同理（服务端墓碑不会自动变成设备本地墓碑）。
- **SQLite `NOCASE` 只折叠 ASCII**：标签唯一性、筛选比较、去重与“既加又删”判定都使用同一 ASCII 折叠（`tag_identity`），因此 `Travel`/`travel` 视为同一标签，而 `Straße` 与 `STRASSE` 是两个不同的标签——Python `casefold()` 会把后者错误合并，导致 AND 筛选少一个谓词或 `changed` 误报，已用回归测试覆盖。这与链 1 的 `tags.name ... COLLATE NOCASE` 定义一致。
- **批量重放记录包含标签名**：`mcp_batch_operations` 为原样重放会保存 `tag_transactions` 响应中的最终标签名（不含金额或商户原文）；`create_transactions` / `update_transactions` 仍只存 id 与字段名。
- **多标签汇总不可相加**：一笔账目带多个标签会在多个组重复计数；响应 `note` 与本文档都写明了，调用方必须先选定标签。
- 未在真实生产账本或真实 ChatGPT/Claude 客户端上执行；`versionCode` / `versionName` 未改；未合并 PR。
