# 链 3 证据：MCP 分类与商户规则（2026-12-06）

对应 AC-20261206-6（分类 CRUD）与 AC-20261206-7（商户规则 列表 / 修改 / 删除）。所有证据由仓库内脚本在临时合成 SQLite 上生成，通过真实的 FastAPI ASGI 应用、OAuth scope 中间件与 MCP JSON-RPC 路径，不接触生产账本。

## 复现命令

```sh
python scripts/verify_mcp_category_merchant_rules.py \
  --output docs/evidence/2026-12-06-chain3-category-merchant-rules/evidence.json
```

脚本使用 `finance:read` 与 `finance:write` 两个 OAuth token。`evidence.json` 中每个 `operations[]` 都保存完整的 JSON-RPC 请求（token 脱敏为 `<finance:read token>` / `<finance:write token>`）、HTTP 状态与完整响应；`snapshots` 保存分类表与交易行的前后状态；`checks` 汇总断言。

## AC-20261206-6：分类 CRUD

| 操作 | 请求参数 | 结果 |
|---|---|---|
| 建（一级） | `create_category(name="饮品")` | `created=true`，自定义分类 |
| 建（二级，`parent_id`） | `create_category(name="咖啡", parent_id="饮品")` | `category.parent_id="饮品"` |
| 建（三级，反例） | `create_category(name="拿铁", parent_id="咖啡")` | `error` 含 `two levels`，不落库 |
| 改名 | `rename_category(category="咖啡", new_name="咖啡饮品")` | `renamed=true`；稳定键仍为 `咖啡`，显示名变为 `咖啡饮品` |
| 隐藏 | `hide_category(category="ENTERTAINMENT")` | `hidden=true` |
| 隐藏后取清单 | `get_bookkeeping_context()` | `categories` 不含 `ENTERTAINMENT` |
| 管理视图 | `get_bookkeeping_context(include_hidden=true)` | 含 `ENTERTAINMENT` 且 `hidden=true` |
| 历史账目 | `list_transactions(category="ENTERTAINMENT")` | 隐藏前的交易仍返回，`category` 仍为 `ENTERTAINMENT` |
| 恢复 | `restore_category(category="ENTERTAINMENT")` | `restored=true`，重新出现在默认清单 |
| 删除（未确认，反例） | `delete_category(category="咖啡")` | `error` 含 `confirm=true` |
| 删除（有引用） | `delete_category(category="咖啡", reassign_to="OTHER", confirm=true)` | `deleted=true`，`reassigned_transactions=1`，交易分类变为 `OTHER`，分类行写入 `deleted_at_ms` |
| 删除后取清单 | `get_bookkeeping_context()` | `categories` 不含 `咖啡` |

说明：

- 改名只改显示名，稳定键不变。链 1 的 `categories_two_levels_update` 触发器明确禁止修改 `categories.id`；同时交易、商户规则和同步日志都存这个键。改显示名后历史交易仍解析到同一分类行，客户端显示新名称。
- 隐藏写 `is_hidden=1`，不动任何交易；内置分类不能删除，所以隐藏是它们的主要移除路径，自定义分类也可以临时隐藏。隐藏有子分类的分类会被拒绝（需先移动或删除子分类），`OTHER` 与 `TRANSFER` 是保底分类，不能隐藏。
- 删除只适用于自定义分类。这正是 App 的「转移并删除」口径：有旧账时先把它们归到用户选择的分类（默认「其他」），再删除分类定义；不是拒绝删除，也不是发明「级联删除账目」。有子分类时要求先移动或删除子分类，与 App 一致。
- 删除会同时迁移 `transaction_splits.category` 和 `merchant_rules.category`，避免后台表留下指向已删除分类的悬挂引用。若受影响交易存在退款关联，迁移目标为 `TRANSFER` 会被拒绝（与 `prepare_edit` / `sync_v2.push` 的「先解绑退款再改为转账」一致）；普通分类目标不受影响。

## AC-20261206-7：商户规则

| 步骤 | 请求 | 结果 |
|---|---|---|
| 增 | `register_merchant_rule(needle="Synthetic Roastery", category="FOOD")` | `ok=true` |
| 列 | `list_merchant_rules()` | 1 条，字段与 HTTP `GET /api/v1/wallos-ledger/integration/rules` 一致 |
| 改 | `update_merchant_rule(rule_id=1, needle="Synthetic Roastery Two", category="SHOPPING")` | `updated=true`，返回更新后的规则 |
| 删 | `delete_merchant_rule(rule_id=1)` | `deleted=true`，返回被删规则 |
| 再列 | `list_merchant_rules()` | `items=[]` |

复用 `merchant_rules` 表与 `backend/integration.py` 的既有校验（needle ≥ 3 字符、拒绝泛化词、category 必须是内置分类）。没有新建规则存储。`merchant_aliases` 是对账用的商户别名表（无分类列），与本功能无关。

## 审计（AC-17）

`evidence.json.snapshots.audited_tools` 由 `mcp_audit` 表读取，包含本次调用的全部新工具名；新工具没有绕开 MCP 中间件。`checks.new_tools_audited=true`。

## 测试（实际运行）

```sh
cd backend
python -m unittest test_mcp_protocol -v
Ran 23 tests in 6.130s
OK

python -m unittest discover -p 'test_*.py'
Ran 192 tests in 64.059s
OK
```

| 证据 | 位置 |
|---|---|
| 五个分类操作的完整 MCP 流程、隐藏/恢复后的清单、删除迁移 | `backend/test_mcp_protocol.py::test_category_crud_hierarchy_hide_restore_and_delete` |
| 分类 CRUD 单元级校验：两级约束、改名保键、删除迁移/墓碑、删除后可重建 | `backend/test_ledger_catalog.py::CatalogCrudTests` |
| 删除迁移到 `TRANSFER` 时拒绝退款关联交易（与编辑/同步路径同一约束） | `backend/test_ledger_catalog.py::CatalogCrudTests::test_delete_to_transfer_rejects_refund_linked_transactions` |
| 商户规则 增 → 列 → 改 → 删 → 再列 | `backend/test_mcp_protocol.py::test_merchant_rules_list_update_delete` |
| 工具计数 30（11 只读 / 19 写入）与注解一致 | `test_list_is_stable_and_every_tool_is_scoped`、`test_tool_annotations_match_read_write_scopes` |
| 隐藏分类默认不出现、`include_hidden=true` 时出现 | `test_bookkeeping_context_reports_categories_scope_and_month` |

## 未做 / 风险

- `add_record` / `create_transactions` / `edit_record` 当时仍只接受内置分类（`NewEntry` / `prepare_edit` 的既有校验），MCP 新建的自定义分类不能立即用于 MCP 手动记账；该缺口已由 `docs/evidence/2026-12-06-mcp-custom-category-writes/` 记录的补口关闭——写入口现在接受 `categories` 表中已有的自定义分类，未删除且名字存在即可用。
- 商户规则的 category 仍只接受内置分类（沿用 `rule_add` 校验），不能指向新建的自定义分类。
- 后端分类目录没有向 Android 下发「分类定义」的新同步协议；改名只在后端显示名与 `get_bookkeeping_context` 生效，设备本地目录的同步不在本链范围。
- 未在真实生产库、真实 ChatGPT/Claude 客户端上执行；版本号 `versionCode` / `versionName` 未改。
