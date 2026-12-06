# 清衡 v1.2.0 · MCP 兼容性和权限验收

适用范围：已有 MCP 连接、30 个已注册工具、OAuth 授权、FastAPI/Wallos 交易与订阅功能。此工作**不增加 v1.3.0 的对账、待处理中心、诊断或分类学习工具**。

## 当前 MCP 接口

- Streamable HTTP：生产反向代理下的 `/finance/mcp/`，仅经已配置的 HTTPS 入口访问。
- OAuth 资源：`/finance/mcp/`；授权服务器 `/finance/oauth`。
- 支持动态客户端注册、授权码 + PKCE S256、轮换刷新令牌和单账本所有者授权。
- 默认请求 `scope` 为空时，仅授权 `finance:read`。需要写入的客户端须明确请求 `finance:write`，并由账本所有者确认。
- 旧的、已经签发的令牌不因本次变更被自动提权、降权或重新签发。令牌到期后的权限随原授权范围续期。
- 管理员令牌的原有授权方式保持兼容（仅用于可信后端客户端）。

### 30 个工具（11 只读 / 19 写入；原有 18 个名称和参数不变，新增查询工具 `list_transactions`、上下文工具 `get_bookkeeping_context`、批量写入工具 `create_transactions` / `update_transactions`，以及分类与商户规则工具）

| finance:read | finance:write |
| --- | --- |
| get_bookkeeping_context | add_subscription |
| list_transactions | edit_subscription |
| list_recent_transactions | edit_record |
| spending_summary | register_merchant_rule |
| get_subscription_list | update_merchant_rule |
| get_recurring_expense_candidates | delete_merchant_rule |
| personal_finance_long_term_trends | link_refund |
| finance_reconciliation_queue | add_record |
| finance_duplicate_review | exclude_record |
| get_monthly_budget | delete_record |
| list_merchant_rules | delete_subscription |
| | set_monthly_budget |
| | create_transactions |
| | update_transactions |
| | create_category |
| | rename_category |
| | delete_category |
| | hide_category |
| | restore_category |

`edit_subscription` 早已在源码中注册并属于 `finance:write`；此前文档写成 11 个工具（漏列该工具）是文档口径错误，不是服务端未暴露。若 ChatGPT 仍只看到旧工具，先确认部署的是当前 commit，再重新连接/重新授权以刷新客户端缓存的 `tools/list`。

任何新增 MCP 工具必须先加入 `backend/mcp_access.py` 中的显式权限表，否则 OAuth 请求会被拒绝；不能将未知工具默认为只读。读取工具需要 `finance:read`；写入工具需要 `finance:write`。无效 JSON-RPC、未知工具名和批量调用一律拒绝。

**MCP 工具执行一次可导致真实持久化变更。** 不要仅凭工具注册列表认为某项写操作已经由用户确认；在聊天代理层发起写操作前仍需用户授权。此版本不会通过 MCP 执行真实支付。

### 查询工具 `list_transactions`（2026-12）

`list_transactions` 与 HTTP `GET /api/v1/transactions` 共用 `backend/transaction_query.py` 的同一套参数解析与 SQL 构造，参数名和语义完全一致：

| 参数 | 语义 |
| --- | --- |
| `date_from` / `date_to` | 闭区间日历日期 `YYYY-MM-DD`，按账本时区（`FINANCE_TIMEZONE`，默认 Asia/Shanghai）；`date_to` 含当天 23:59:59.999 |
| `category` | 分类名精确匹配，ASCII 大小写不敏感 |
| `merchant` | 商户名子串匹配，大小写不敏感；`%` / `_` 按字面量处理，不是通配符 |
| `direction` | `EXPENSE` 或 `INCOME`，大小写不敏感 |
| `amount_min` / `amount_max` | 闭区间，整数分 |
| `limit` | 1..500，默认 50 |
| `cursor` | 上一页响应里的 `next_cursor`，不透明值 |

所有条件取交集；无命中返回 `{"items": []}` 而不是错误；非法参数返回 `{"error": "<原因>"}`（HTTP 对应 422 + `detail`）。排序为 `timestamp_ms DESC, id DESC`，同一毫秒的多笔记录也不会在翻页时重复或遗漏。响应含 `items`、`has_more`、`next_cursor`。

`list_recent_transactions` 保留为兼容别名（仅 `limit`，仍只返回 `items`），内部调用同一查询构造器。`GET /api/v1/transactions` 的旧 `before_ms` 参数继续接受，等价于 `timestamp_ms < before_ms`。

### 上下文工具 `get_bookkeeping_context`（2026-12）

只读，`finance:read`。一次调用返回记账前需要的上下文：

- `categories`：可用分类清单，每项含 `id`、`name`、`parent_id`、`builtin`、`hidden`。默认排除隐藏分类（隐藏的内置分类不提供给新记账，但历史交易仍保留其分类键与名称）；传 `include_hidden=true` 时包含隐藏分类并标注 `hidden=true`，用于管理/恢复。存在分类表时读取分类表；旧库回退到内置分类 + 交易中已出现的分类，此时 `hidden` 均为 `false`。
- `currencies`：账本中出现过的币种；`supported_currencies`：可写入的币种集合。
- `scope` / `granted_scopes`：本次请求 token 的授权范围（管理员令牌为 `admin`）。
- `month` / `month_summary`：本月的 `by_currency` 按币种 + 收支方向分别汇总（`count`、`total_cents`），与 `/api/v1/wallos-ledger/month` 使用同一 `ACTUAL_LEDGER_ROW` 排除规则（excluded、转账、退款、疑似重复不计入），不做汇率换算、不跨币种相加。
- `tools`：当前 token 可调用的工具名。

### 批量写入工具 `create_transactions` / `update_transactions`（2026-12）

两者都接受 `request_id` 与 1..100 条 `items`，需要 `finance:write`：

- **整批原子**：任一条校验或写入失败，整批回滚，一条都不写；响应 `applied=false`、`written=0`，`items` 逐条给出 `ok` / `written` / `error`。
- **复用既有校验**：创建走 `NewEntry` + `check_new` + `add_manual_in`（与 `POST /api/v1/wallos-ledger/manual` 同一函数）；更新走 `Edit` + `prepare_edit` / `apply_edit`（与 `PATCH /api/v1/wallos-ledger/integration/transaction/{id}` 同一函数），不另造分类或商户规则。分类字段按下一节的统一语义解析。
- `create_transactions` 的 item 字段与 `add_record` 相同（不含 `request_id`）：`timestamp_ms`、`amount_cents`、`direction`、`currency`、`category`、`merchant`。每条记录的事件 ID 由 `request_id + 序号` 确定性生成。
- `update_transactions` 的 item 必须含 `id`，其余字段与 `edit_record` 相同，可带 `event_id` 做乐观并发校验。
- **按 request_id 幂等**：同一 `request_id` 重放返回首次存储的响应（`idempotent_replay=true`），不会产生第二份记录；同一 `request_id` 配不同 items 会被拒绝。`mcp_batch_operations` 只存请求指纹（SHA-256）与响应摘要（记录 id、字段名），不存金额或商户原文。

### 分类写入语义 `add_record` / `edit_record` / `create_transactions` / `update_transactions`（2026-12）

四个写工具共用 `ledger_catalog.writable_category_key`，与 App「分类选择器里有的就能记」对齐：

- **接受**内置键（`FOOD`）与内置标签（`餐饮`）、`categories` 表中所有未删除的自定义分类，按稳定键或显示名均可；子分类名同样接受。落库统一写稳定键（改名后传入新显示名也会归到原键）。
- **父分类**按 App 行为原样存父分类键，不改写到子分类、不做求和；父分类的汇总语义属于读取/展示层。
- **隐藏分类**仍可写入：隐藏只把它从 `get_bookkeeping_context` 的默认可用清单移除，编辑已有行时回传原分类不应失败。
- **拒绝**账本中不存在或已删除（墓碑）的分类名，错误为 422 `unknown category: <name>`；批量写入逐条报错且整批不写。写入**不会**像设备同步那样自动创建分类定义，拼错的名字不会被静默注册。
- **幂等重放优先**：同一 `request_id` 的重放先返回已存记录，即使分类之后被改名或删除；响应中的 `category` 是当前存储值。批量写入的重放同样优先返回首次存储的响应。
- 该语义同时适用于 HTTP `POST /api/v1/wallos-ledger/manual` 与 `PATCH /api/v1/wallos-ledger/integration/transaction/{id}`，因为 MCP 与 HTTP 共用同一校验函数。

### 分类工具 `create_category` / `rename_category` / `delete_category` / `hide_category` / `restore_category`（2026-12）

五个工具都需要 `finance:write`，直接复用 `backend/ledger_catalog.py` 的两级分类校验与 `categories` 表，不另建存储：

- `create_category(name, parent_id=None)`：创建自定义分类；`parent_id` 指向现有的、未隐藏的一级分类，否则按两级约束拒绝。分类名同时是稳定键，不能与现有分类的键或名称重复，也不能占用内置键。
- `rename_category(category, new_name)`：只改自定义分类的显示名，**稳定键不变**（历史交易的 `transactions.category`、商户规则和同步日志都存键）；内置分类不能改名。
- `delete_category(category, reassign_to="OTHER", confirm=false)`：仅自定义分类；必须显式传 `confirm=true`。有子分类时拒绝，需先移动或删除子分类。该分类引用的交易、拆分明细和商户规则先迁移到 `reassign_to`（默认「其他」），再把分类行写 `deleted_at_ms` 墓碑，与 App 删除分类时的「转移并删除」一致；内置分类不能删除，改用隐藏。若受影响交易存在退款关联，则拒绝迁移到 `TRANSFER`，与编辑/同步路径「先解绑退款再改为转账」的既有约束一致；迁移到普通分类不受影响。
- `hide_category(category)`：写 `is_hidden=1`，从可用清单移除但保留全部历史；内置分类不能删除，隐藏是它们的主要移除路径，自定义分类也可临时隐藏。有子分类时要求先移动或删除子分类。`OTHER` / `TRANSFER` 是保底分类，不能隐藏。隐藏后不出现在 `get_bookkeeping_context` 的默认可用清单里，历史交易仍保留分类键并按名称显示。
- `restore_category(category)`：清除 `is_hidden`，把隐藏分类恢复到可用清单；重复调用返回 `already_available=true`。

### 商户规则工具 `register_merchant_rule` / `list_merchant_rules` / `update_merchant_rule` / `delete_merchant_rule`（2026-12）

`register_merchant_rule` 保持不变；新增列表、修改、删除。`list_merchant_rules` 属于 `finance:read`，其余为 `finance:write`：

- 复用 `merchant_rules` 表与 `backend/integration.py` 的现有校验（needle 至少 3 个字符、拒绝「微信支付/支付宝/付款成功」等泛化词、category 必须是内置分类、可选的 Wallos 订阅校验）。
- `list_merchant_rules()` 按 id 倒序返回 `items`，字段与原 HTTP `GET /api/v1/wallos-ledger/integration/rules` 完全一致。
- `update_merchant_rule(rule_id, needle=None, category=None)`：只修改提供的字段；新 needle 与其他规则大小写不敏感重复时拒绝（409），未知分类拒绝（422）。
- `delete_merchant_rule(rule_id)`：删除规则本身，不改写任何历史交易。
- 规则只在写入 `OTHER` 交易时参与自动分类（`resolve_category`），不会回改已有账目。`merchant_aliases` 是对账用的商户别名表（无分类列），与这里的商户分类规则不是同一张表。

### 调用审计 `mcp_audit`（2026-12）

每个 HTTP MCP `tools/call` 在 `mcp_audit` 写一行：`at_ms`、`tool`、`scope`、`success`、`duration_ms`、`token_id`。`token_id` 是 token 的 SHA-256 前缀（`admin:` / `oauth:`），不保存原始 token。写入失败只记 warning，不影响工具调用本身。

表中不保存金额、商户、备注、请求体或响应体，列只有上述七个。只有进入工具分发的调用才写审计行；在鉴权或范围检查阶段被拒绝（400/403）的请求不写，保证被拒请求对数据库零副作用。已分发但参数非法、返回 `{"error": ...}` 的调用记为失败。表由 `_initialize_database` 以 `CREATE TABLE IF NOT EXISTS` 原地创建，已有账本升级时无需手工迁移。本地 stdio 不经过 HTTP 中间件、也没有 token，因此不写审计行。

## 可重现测试（必须使用隔离临时数据）

在 Python 3.11 和项目依赖准备完成后运行：

```sh
cd backend
python -m unittest test_mcp_protocol test_oauth -v
python -m unittest discover -p 'test_*.py' -v
```

`test_mcp_protocol` 使用独立临时 OAuth/交易 SQLite，只以合成交易与模拟 Wallos API 验证所有 30 个工具，包括十九个写工具。它验证：

1. 30 个工具全部在权限表中。
2. 匿名请求及错误令牌返回 401，读令牌调用写工具和写令牌调用读工具返回 403。
3. 未知工具、异常参数、无效 JSON 与批量请求 fail-closed。
4. 读写工具可按现有 JSON-RPC 接口执行，返回值可用，模拟账本状态正确。
5. OAuth 未指定范围时默认只读，授权界面说明实际权限。
6. 管理员令牌兼容原有协议。

## 财务管理 CRUD 扩展（2026-11）

- `add_record`：复用 `/api/v1/wallos-ledger/manual`，以 UUID `request_id` 幂等；支持 `INCOME`/`EXPENSE`。同一 ID 重放返回原记录；若记录之后被编辑，额外返回 `current_record_differs=true`，不会重复写入。
- `exclude_record`：复用 review 的 `excluded` 语义；交易保留、可继续对账，但不计入支出/收入统计。
- `delete_record`：只删除普通账目。存在退款关联或已匹配银行流水时明确拒绝；拆分记账和订阅付款关联一并清理；删除触发 `sync_journal` 的 `delete` tombstone，Android v2 客户端拉到删除。
- `delete_subscription`：调用 Wallos 原生 `set_subscriptions.php` 的 `action=delete`，与 `edit_subscription(active=false)`（停用但保留历史）明确区分；要求 `confirm=true`，删除后再次读取 Wallos 列表验证 ID 已消失。适配器只走 HTTP API，不直接写 Wallos SQLite。
- `get_monthly_budget` / `set_monthly_budget`：个人月度 CNY 日常支出预算，整数分，按月；`amount_cents=0` 清除该月预算。与 Wallos 订阅预算、Android 本地预算相互独立。
- 永久删除类工具 `delete_record` / `delete_subscription` 都要求 `confirm=true`；`finance:read` 令牌不能调用任何写工具。

Wallos 兼容性：固定镜像构建于 2026-10 初；上游 `set_subscriptions.php` 自 v5.0.0（2026-07-11）起支持 `action=delete`，v5.8.3 源码复核仍支持。上线前仍应在该固定镜像上做一次隔离环境的删除/回读验收；未在正式数据上执行删除。

线上回归（只读）可以检查 `GET /finance/health`、OAuth 元数据、未授权 MCP 返回 401。不要向生产发起模拟交易或调用写工具进行测试。

## 发布与部署边界

- 先按版本规范备份 Finance、Wallos 和 OAuth 数据库；生产代码采用明确的 Git SHA、可回滚。
- 保持 `/finance/mcp/` 的合法 HTTPS 反向代理入口；不要将管理员密钥、设备密钥、OAuth 密钥写进代码或日志。
- Windows Tailscale **API-only** 模式默认不开放 MCP，这是特意限制的攻击面；未来若设计远程 MCP，需独立授权入口和验收。
- 上线前必须验证当前 ChatGPT MCP 插件/客户端可完成 OAuth、`tools/list`、读操作以及有授权时的写操作。隔离单测不等于线上验收。
- 若用户以只读方式连接但希望使用写工具，需在客户端重新授权并明确请求写入范围；不可通过修改服务器默认权限绕过。
