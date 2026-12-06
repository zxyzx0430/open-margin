# 补口证据：MCP 手动与批量写接受自定义分类（2026-12-06）

对应缺口：链 3 交付时 `add_record` / `edit_record` / `create_transactions` / `update_transactions` 仍只接受内置分类，违反「App 能做的，AI 也要能做」。本目录记录修复后的真实 ASGI 行为。

## 复现命令

```sh
python scripts/verify_mcp_custom_category_writes.py \
  --output docs/evidence/2026-12-06-mcp-custom-category-writes/evidence.json
```

脚本使用真实 FastAPI ASGI、设备令牌、OAuth `finance:read` / `finance:write` 与 FastMCP，数据只写入临时合成 SQLite。`evidence.json` 保存每个步骤的完整请求（token 已脱敏为 `<finance:read token>` / `<finance:write token>` / `<device token>`）与响应、分类与交易快照、断言汇总。

## 根因

写入校验在三个地方各自假设分类只能是静态内置枚举：

1. `backend/wallos_ledger.py::check_new`：`t.category not in CATEGORIES` 即拒绝。这是 `add_record` / `create_transactions` 的共同前置校验。
2. `backend/integration.py::prepare_edit`：`changes["category"] not in CATEGORIES` 即拒绝。这是 `edit_record` / `update_transactions` 的共同编辑校验。
3. 两条路径都直接存调用方传入的字符串，没有经过链 1 的 `ledger_catalog` 分类身份解析。

链 1 已经把自定义分类写进 `categories` 表（设备同步 `sync_v2.push` 会调用 `ensure_category`），但上述校验只认 `CATEGORIES` 字典，所以 App 建好并同步过来的分类在 MCP 写入口一律被拒。

## 改动

- `ledger_catalog.py::writable_category_key`：新增唯一写入口解析。按稳定键或显示名查找 `categories` 表中未删除的行，返回稳定键；找不到就报 `unknown category: <name>`。它**不创建**定义（区别于 `ensure_category`），所以拼错的名字不会静默变成新分类。
- `wallos_ledger.py::require_writable_category`：把 `CatalogError` 转成 HTTP 422，供 HTTP 与 MCP 共用；`check_new` 不再承担分类白名单校验；`add_manual_in` 用解析后的稳定键落库，并在响应中回传 `category`，保证 `add_record` 幂等重放比较的是同一个键。
- `integration.py::prepare_edit`：显式写入 `category` 时先解析为稳定键，再进入变更比较与落库。
- `mcp_batch.py::create_transactions`：在整批预校验阶段逐条解析分类，未知分类沿用「整批不写、逐条报错」的既有语义。
- 未改 Android、schema、依赖、`versionCode` / `versionName`，未新增 MCP 工具；原有工具仍在 `mcp_access` 权限表与审计中间件内。

## 写入语义（MCP 与 App 对齐）

| 输入 | 结果 |
|---|---|
| 内置键 `FOOD` 或内置标签 `餐饮` | 存 `FOOD` |
| 自定义分类稳定键 `咖啡` | 存 `咖啡` |
| 改名后的显示名 `咖啡饮品` | 存稳定键 `咖啡` |
| 子分类名 | 同上，按该子分类的稳定键存 |
| 父分类名 `饮品` | 存 `饮品`，与 App 选择父分类时的行为一致；不做「改写到子分类」或求和 |
| 隐藏分类 | 允许写入：隐藏只影响 `get_bookkeeping_context` 默认清单，编辑已有行时回传原分类不应失败 |
| 同一 `request_id` 重放 | 先返回已存记录；分类之后改名或删除也不会让重放失败（响应里的 `category` 是当前存储值） |
| 未删除但不存在的名字 | 422 `unknown category: <name>`；批量逐条报错、整批回滚 |
| 已删除（墓碑）的自定义分类 | 同上，视为不存在 |

## App 与 MCP 行为对照（同一分类两边各记一笔）

`evidence.json` 中：

| 侧 | 请求 | 落库结果 |
|---|---|---|
| App（设备 `POST /api/v2/sync/push`） | `category=夜宵`，商户 `Synthetic Night Market` | `transactions[1].category=夜宵`；`categories` 表新增 `夜宵` |
| MCP（`add_record`） | `category=夜宵`，商户 `MCP Night Market` | `transactions[2].category=夜宵` |

两笔交易使用同一个分类键，且 `夜宵` 是在 App 推送之前服务端完全不知道的分类（`checks.app_push_category_was_new=true`）。其余步骤覆盖：显示名 `咖啡饮品` → 存 `咖啡`；父分类 `饮品` 原样存；`edit_record` 改为自定义分类；`create_transactions` / `update_transactions` 批量写自定义分类；未知分类 `NO_SUCH_CATEGORY` 被拒且批量零写入；`list_transactions category=咖啡` 能读回 4 笔。

## 测试（实际运行）

```sh
cd backend
python -m unittest discover -p 'test_*.py'
Ran 195 tests in 69.901s
OK
```

新增/更新：

| 证据 | 位置 |
|---|---|
| 解析器单元测试：键 / 标签 / 显示名 / 父分类 / 隐藏 / 墓碑 / 未知 | `backend/test_ledger_catalog.py::CatalogCrudTests::test_writable_category_key_resolves_only_existing_definitions` |
| 四个写工具的端到端用例：自定义分类成功、未知分类拒绝、批量原子回滚 | `backend/test_mcp_protocol.py::MCPProtocolTest::test_custom_categories_are_writable_through_manual_and_batch_tools` |
| 分类再次改名或删除后，同一 `request_id` 重放仍返回已存记录 | `backend/test_mcp_protocol.py::MCPProtocolTest::test_add_record_replay_survives_category_rename_and_delete` |
| 批量错误文本同步为 `unknown category: ...` | `backend/test_mcp_batch.py::test_one_invalid_item_means_nothing_is_written` |

## 未做 / 风险

- 分类定义仍没有独立的同步协议：App 新建但尚未记过账的分类不会出现在后端 `categories` 表，此时 MCP 无法使用；App 第一次用该分类记账（或编辑一笔到该分类）后即可用。链 1 之前只在旧交易字符串里出现、之后从未再同步过的分类同理，需要设备再推一次才会注册。这是同步协议层的边界，不在本补口范围。
- 写入接受「隐藏分类」是有意为之（编辑已有行回传原分类不应失败）；`get_bookkeeping_context` 默认清单仍不提供隐藏分类。
- 父分类写入按 App 行为原样存键，不做子分类求和或改写；父分类的汇总语义由读取/展示层负责。
- 商户规则的 `category` 仍只接受内置分类（`rule_add` 校验），本补口未改。
- 未在真实生产库或真实 ChatGPT/Claude 客户端上验证。
