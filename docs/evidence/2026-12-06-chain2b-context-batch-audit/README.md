# 链 2B 证据：MCP 上下文 / 批量写入 / 调用审计（2026-12-06）

对应 AC-20261206-4、AC-20261206-5、AC-20261206-17。所有证据均由仓库内脚本在临时合成 SQLite 上生成，通过真实的 FastAPI ASGI 应用、OAuth 中间件与 MCP JSON-RPC 路径，不接触生产账本。

## AC-20261206-4：`get_bookkeeping_context`

```sh
python scripts/verify_mcp_bookkeeping_context.py \
  --output docs/evidence/2026-12-06-chain2b-context-batch-audit/bookkeeping-context.json
```

`bookkeeping-context.json` 保存了：

- 请求：`POST /mcp/`、JSON-RPC `tools/call`、`get_bookkeeping_context`、`finance:read` OAuth token（原文脱敏为 `<finance:read token>`）。
- 响应：HTTP 200 与完整 JSON-RPC 响应体（`result.content[0].text` 是工具返回的完整 JSON）。
- `checks`：scope 为 `finance:read`、隐藏分类在 `include_hidden=true` 时被标注且默认清单不含它、工具列表与 `READ_TOOLS` 一致、本月 CNY/USD 收支与排除规则一致（excluded 与上月记录未计入）。

合成数据：分类表含一个内置分类 + 一个自定义隐藏分类（`CUSTOM_PET`）；本月 CNY 支出 1200 分、CNY 收入 5000 分、USD 支出 900 分；另有 1 条 `excluded` 与 1 条上月记录，均不计入 `month_summary`。

说明：当前主线尚无分类表（分类层级属于链 1）。工具在分类表不存在时回退为「内置分类 + 交易中已出现的分类」，`hidden` 均为 `false`；分类表存在时读取 `is_hidden` / `parent_id` / `is_builtin`。链 3（AC-20261206-6）起默认可用清单排除隐藏分类，管理/恢复场景传 `include_hidden=true`；本目录脚本与证据已按该语义更新。两种路径都由 `test_mcp_protocol` 覆盖。

## AC-20261206-5：`create_transactions` / `update_transactions`

```sh
python scripts/verify_mcp_batch_writes.py \
  --output docs/evidence/2026-12-06-chain2b-context-batch-audit/batch-writes.json
```

`batch-writes.json` 的每个 scenario 都保存完整 JSON-RPC 请求、完整响应和调用前后的 `transactions` / `transaction_edits` / `mcp_batch_operations` 行数：

| scenario | 结果 |
|---|---|
| `create_normal` | 2 条全部写入；行数 0 → 2 |
| `create_invalid` | 第 2 条金额为 0、第 3 条分类非法；`applied=false`、`written=0`，行数 2 → 2，逐条给出错误 |
| `create_replay_three_times` | 同一 `request_id` 连调 3 次；行数 4 → 4 → 4，`idempotent_replay` 为 `false/true/true`，三次返回相同 id |
| `update_normal` | 2 条更新全部生效；`transaction_edits` 0 → 3，`transactions` 6 → 6 |
| `update_invalid` | 第 2 条 id 不存在；`written=0`，目标行与 `transaction_edits` 均未变化 |
| `update_replay_three_times` | 同一 `request_id` 连调 3 次；`transaction_edits` 4 → 4 → 4 |

`checks` 汇总了上述断言，全部为 `true`。

## AC-20261206-17：调用审计

```sh
python scripts/verify_mcp_audit.py \
  --output-dir docs/evidence/2026-12-06-chain2b-context-batch-audit
```

脚本用真实的 ASGI 应用与 `finance:read` OAuth token 发起两次调用：

1. 成功：`list_transactions`，账本中种入 canary 商户 `AUDIT-CANARY-MERCHANT`、金额 `987654`，响应里确实包含这两个值。
2. 失败：`list_transactions(limit=0)`，工具返回 `{"error": ...}`。

`audit.json` 保存两次调用的完整请求/响应、`mcp_audit` 的两行记录、列定义、建表 SQL 和检查结果。`audit-rows.json` 是这两行的原始 JSON，`audit-schema.sql` 是建表语句。

用 grep 检查表结构与行内是否出现金额/商户/备注/请求/响应字段：

```sh
cd docs/evidence/2026-12-06-chain2b-context-batch-audit
grep -Ein "amount|merchant|note|request|response" audit-rows.json audit-schema.sql
echo "grep_exit=$?"
```

实际输出（无匹配）：

```
grep_exit=1
```

`audit.json` 的 `checks` 同时确认：两行分别为 `success=1` / `success=0`；`scope=finance:read`；`token_id` 是 `oauth:` + SHA-256 前缀且不含原始 token；canary 商户、金额、原始 token 均未出现在审计行中；列只有 `id, at_ms, tool, scope, success, duration_ms, token_id`。

审计写入失败时的隔离由 `test_mcp_protocol` 的 `test_audit_write_failure_does_not_affect_the_tool_call` 验证：把 `mcp_audit.record` 替换为抛 `OperationalError` 后，工具调用仍返回 200 与正常结果。
