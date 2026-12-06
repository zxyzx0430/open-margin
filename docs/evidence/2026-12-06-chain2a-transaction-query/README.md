# 链 2A 证据：MCP 与 HTTP 查询同语义（AC-20261206-1、-2）

本目录是 `docs/../backend/verify_transaction_query_parity.py` 的输出快照。

## 怎么跑

在 `backend/` 下执行（只使用临时合成账本，不接触真实数据）：

```sh
cd backend
python verify_transaction_query_parity.py \
  --output ../docs/evidence/2026-12-06-chain2a-transaction-query/parity.json
```

脚本自建临时 SQLite，种入 7 条合成交易，然后用真实的 ASGI 应用：

- `POST /mcp/`：JSON-RPC `tools/call`，工具名 `list_transactions`，使用管理员 token；
- `GET /api/v1/transactions`：同一组参数。

两次响应逐字段比较；任一不一致、翻页集合不等、空结果或非法参数行为不符，脚本以非零退出。

## `parity.json` 里有什么

- `dataset`：7 条合成交易的固定时间戳/金额/分类/商户/方向。
- `scenarios`：每组参数的原文请求与原文响应。
  - `single_condition_category_food` — 单条件。
  - `three_condition_intersection` — 日期区间 + 分类 + 金额下限，三条同时生效取交集（唯一命中 `id=3`）。
  - `cursor_page_one` / `cursor_page_two` — `limit=4` 翻两页。
  - `unpaginated_baseline` — `limit=500` 的全量基线。
  - `empty_result_health` — 无命中，`items: []`。
  - 每组都有 `mcp_ids`、`http_ids`、`id_sets_equal`、`responses_identical`。
- `checks.cursor_paging`：第一页 id `[6,5,4,3]`、第二页 `[2,1,7]`，并集等于全量 `[6,5,4,3,2,1,7]`，交集为空，第二页 `next_cursor` 为 `null`。
- `checks.empty_result`：HTTP 200，`{"items": [], "has_more": false, "next_cursor": null}`。
- `checks.invalid_arguments`：HTTP `date_from=2026-13-01` 返回 422 + `detail`；MCP `direction=SIDEWAYS` 返回 `{"error": "direction must be EXPENSE or INCOME"}`。
- `ok` / `failures`：本次运行的总体结论。

## 对应 AC

| AC | 证据 |
|---|---|
| AC-20261206-1 | `single_condition_category_food`、`three_condition_intersection`、`cursor_page_one` + `cursor_page_two`、`empty_result_health`、`invalid_arguments` |
| AC-20261206-2 | 每个 scenario 的 `mcp` / `http` 两份原文响应，以及 `id_sets_equal` / `responses_identical`；`checks.parity_all_scenarios` |

自动化回归：`python -m unittest test_transaction_query test_mcp_protocol -v`。
