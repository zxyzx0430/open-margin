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
- `checks`：scope 为 `finance:read`、隐藏分类被标注、工具列表与 `READ_TOOLS` 一致、本月 CNY/USD 收支与排除规则一致（excluded 与上月记录未计入）。

合成数据：分类表含一个内置分类 + 一个自定义隐藏分类（`CUSTOM_PET`）；本月 CNY 支出 1200 分、CNY 收入 5000 分、USD 支出 900 分；另有 1 条 `excluded` 与 1 条上月记录，均不计入 `month_summary`。

说明：当前主线尚无分类表（分类层级属于链 1）。工具在分类表不存在时回退为「内置分类 + 交易中已出现的分类」，`hidden` 均为 `false`；分类表存在时读取 `is_hidden` / `parent_id` / `is_builtin`。两种路径都由 `test_mcp_protocol` 覆盖。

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
