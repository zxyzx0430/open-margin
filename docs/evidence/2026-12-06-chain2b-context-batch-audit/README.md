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
