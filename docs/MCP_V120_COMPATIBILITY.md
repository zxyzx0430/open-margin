# 清衡 v1.2.0 · MCP 兼容性和权限验收

适用范围：已有 MCP 连接、47 个已注册工具、OAuth 授权、FastAPI/Wallos 交易与订阅功能。此工作**不增加 v1.3.0 的对账、待处理中心、诊断或分类学习工具**。

## 当前 MCP 接口

- Streamable HTTP：生产反向代理下的 `/finance/mcp/`，仅经已配置的 HTTPS 入口访问。
- OAuth 资源：`/finance/mcp/`；授权服务器 `/finance/oauth`。
- 支持动态客户端注册、授权码 + PKCE S256、轮换刷新令牌和单账本所有者授权。
- 默认请求 `scope` 为空时，仅授权 `finance:read`。需要写入的客户端须明确请求 `finance:write`，并由账本所有者确认。
- 旧的、已经签发的令牌不因本次变更被自动提权、降权或重新签发。令牌到期后的权限随原授权范围续期。
- 管理员令牌的原有授权方式保持兼容（仅用于可信后端客户端）。

### 47 个工具（18 只读 / 29 写入；原有 18 个名称和参数不变，新增查询、上下文、批量写入、分类、标签与商户规则、导入导出、备份恢复、WebDAV 与撤销工具）

| finance:read | finance:write |
| --- | --- |
| get_bookkeeping_context | add_subscription |
| list_transactions | edit_subscription |
| list_recent_transactions | edit_record |
| spending_summary | register_merchant_rule |
| tag_summary | update_merchant_rule |
| get_subscription_list | delete_merchant_rule |
| get_recurring_expense_candidates | link_refund |
| personal_finance_long_term_trends | add_record |
| finance_reconciliation_queue | exclude_record |
| finance_duplicate_review | delete_record |
| get_monthly_budget | delete_subscription |
| list_merchant_rules | set_monthly_budget |
| list_tags | create_transactions |
| preview_import | update_transactions |
| export_transactions_csv | create_category |
| export_backup | rename_category |
| webdav_list_backups | delete_category |
| webdav_download_backup | hide_category |
| | restore_category |
| | set_category_parent |
| | create_tag |
| | rename_tag |
| | delete_tag |
| | tag_record |
| | tag_transactions |
| | execute_import |
| | undo_operation |
| | restore_backup |
| | webdav_upload_backup |

`edit_subscription` 早已在源码中注册并属于 `finance:write`；此前文档写成 11 个工具（漏列该工具）是文档口径错误，不是服务端未暴露。若 ChatGPT 仍只看到旧工具，先确认部署的是当前 commit，再重新连接/重新授权以刷新客户端缓存的 `tools/list`。

任何新增 MCP 工具必须先加入 `backend/mcp_access.py` 中的显式权限表，否则 OAuth 请求会被拒绝；不能将未知工具默认为只读。读取工具需要 `finance:read`；写入工具需要 `finance:write`。无效 JSON-RPC、未知工具名和批量调用一律拒绝。

**MCP 工具执行一次可导致真实持久化变更。** 不要仅凭工具注册列表认为某项写操作已经由用户确认；在聊天代理层发起写操作前仍需用户授权。此版本不会通过 MCP 执行真实支付。

### 查询工具 `list_transactions`（2026-12）

`list_transactions` 与 HTTP `GET /api/v1/transactions` 共用 `backend/transaction_query.py` 的同一套参数解析与 SQL 构造，参数名和语义完全一致：

| 参数 | 语义 |
| --- | --- |
| `date_from` / `date_to` | 闭区间日历日期 `YYYY-MM-DD`，按账本时区（`FINANCE_TIMEZONE`，默认 Asia/Shanghai）；`date_to` 含当天 23:59:59.999 |
| `category` | 分类键或显示名，ASCII 大小写不敏感。与 App `CategoryHierarchy.filterKeysFor` 对齐：选一级分类时命中「该分类 + 全部未删除子分类」，选子分类时只命中该子分类。分类目录不认识的 key（旧数据里的字符串或已删除分类）不展开，只按原字符串精确匹配，通常返回空 |
| `merchant` | 商户名子串匹配，大小写不敏感；`%` / `_` 按字面量处理，不是通配符 |
| `direction` | `EXPENSE` 或 `INCOME`，大小写不敏感 |
| `amount_min` / `amount_max` | 闭区间，整数分 |
| `tags` | 标签名数组；账目必须**同时具有全部**给定标签（AND，大小写不敏感，SQLite `NOCASE` 仅折叠 ASCII）。HTTP 用重复参数 `?tags=旅行&tags=出差`；空数组等价于不过滤；已删除或不存在的标签不命中 |
| `limit` | 1..500，默认 50 |
| `cursor` | 上一页响应里的 `next_cursor`，不透明值 |

所有条件取交集；无命中返回 `{"items": []}` 而不是错误；非法参数返回 `{"error": "<原因>"}`（HTTP 对应 422 + `detail`）。排序为 `timestamp_ms DESC, id DESC`，同一毫秒的多笔记录也不会在翻页时重复或遗漏。响应含 `items`、`has_more`、`next_cursor`；每个 item 额外带 `tags`（当前可见标签名，按名称排序）。

多标签选 **AND** 而不是 OR：与既有“所有筛选条件取交集”的契约一致，增加一个标签只会收窄结果，不会意外把别的账目扩进来；需要“任一标签”时可以分多次查询后合并。

`list_recent_transactions` 保留为兼容别名（仅 `limit`，仍只返回 `items`），内部调用同一查询构造器。`GET /api/v1/transactions` 的旧 `before_ms` 参数继续接受，等价于 `timestamp_ms < before_ms`。

### 上下文工具 `get_bookkeeping_context`（2026-12）

只读，`finance:read`。一次调用返回记账前需要的上下文：

- `categories`：可用分类清单，每项含 `id`、`name`、`parent_id`、`builtin`、`hidden`。默认排除隐藏分类（隐藏的内置分类不提供给新记账，但历史交易仍保留其分类键与名称）；传 `include_hidden=true` 时包含隐藏分类并标注 `hidden=true`，用于管理/恢复。存在分类表时读取分类表；旧库回退到内置分类 + 交易中已出现的分类，此时 `hidden` 均为 `false`。
- `currencies`：账本中出现过的币种；`supported_currencies`：可写入的币种集合。
- `scope` / `granted_scopes`：本次请求 token 的授权范围（管理员令牌为 `admin`）。
- `month` / `month_summary`：本月的 `by_currency` 按币种 + 收支方向分别汇总（`count`、`total_cents`），与 `/api/v1/wallos-ledger/month` 使用同一 `ACTUAL_LEDGER_ROW` 排除规则（excluded、转账、退款、疑似重复不计入），不做汇率换算、不跨币种相加。
- `tools`：与 `tools/list` 一致的可调用工具名。OAuth 只认令牌明确授予的 scope，例如 `finance:delete` 不附带 `finance:write`，`finance:admin` 只覆盖管理员操作。部署时配置的本地管理员令牌仍可调用全部工具。stdio 显示该进程实际开放的只读工具，包括本地备份导出和 WebDAV 备份下载。
- `capabilities.rules.writes` 指向每个工具描述里的 `Retry guidance`。仅支持 `request_id` 的写工具可以凭原请求键重放。撤销使用原 `operation_id`，同一文件导入按交易事件 ID 去重。Wallos 新建订阅、备份恢复和 WebDAV 上传在结果未知时，应先核对当前状态。
- 工具的失败通过 `error.code` 表达。Wallos 或 WebDAV 写入失去确认时，响应提供 `UPSTREAM_UNAVAILABLE`、`retryable=false` 和 `error.details` 内的核对提示。WebDAV 还返回应核对的文件名。已收到写入确认但回读失败的响应会标记该操作未经验证。

### 批量写入工具 `create_transactions` / `update_transactions`（2026-12）

两者都接受 `request_id` 与 1..100 条 `items`，需要 `finance:write`：

- **整批原子**。任一条校验或写入失败，整批零写入。业务校验失败返回 `INVALID_ARGUMENT`，存储故障返回 `INTERNAL_ERROR`。 `error.details` 保留 `applied=false`、`written=0` 和逐条 `items`，每项包含 `ok`、`written` 和适用的 `error`。`tag_transactions` 使用同一契约。
- **复用既有校验**：创建走 `NewEntry` + `check_new` + `add_manual_in`（与 `POST /api/v1/wallos-ledger/manual` 同一函数）；更新走 `Edit` + `prepare_edit` / `apply_edit`（与 `PATCH /api/v1/wallos-ledger/integration/transaction/{id}` 同一函数），不另造分类或商户规则。分类字段按下一节的统一语义解析。
- `create_transactions` 的 item 字段与 `add_record` 相同（不含 `request_id`）：`timestamp_ms`、`amount_cents`、`direction`、`currency`、`category`、`merchant`。每条记录的事件 ID 由 `request_id + 序号` 确定性生成。
- `update_transactions` 的 item 必须含 `id`，其余字段与 `edit_record` 相同，可带 `event_id` 做乐观并发校验。
- **按 request_id 幂等**。同一工具、同一 `request_id` 和同一批 `items` 返回首次存储的响应（`idempotent_replay=true`），账本只写一次。已有键搭配不同 `items` 或用于另一批量工具时，返回 `CONFLICT`、`retryable=false`，并在 `error.details.request_id` 保留原键。`mcp_batch_operations` 保存请求指纹（SHA-256）与响应摘要（记录 ID、字段名），`tag_transactions` 的摘要还包含最终标签名。

### 分类写入语义 `add_record` / `edit_record` / `create_transactions` / `update_transactions`（2026-12）

四个写工具共用 `ledger_catalog.writable_category_key`，与 App「分类选择器里有的就能记」对齐：

- **接受**内置键（`FOOD`）与内置标签（`餐饮`）、`categories` 表中所有未删除的自定义分类，按稳定键或显示名均可；子分类名同样接受。落库统一写稳定键（改名后传入新显示名也会归到原键）。
- **父分类**按 App 行为原样存父分类键，不改写到子分类、不做求和；父分类的汇总语义属于读取/展示层。
- **隐藏分类**仍可写入：隐藏只把它从 `get_bookkeeping_context` 的默认可用清单移除，编辑已有行时回传原分类不应失败。
- **拒绝**账本中不存在或已删除（墓碑）的分类名，错误为 422 `unknown category: <name>`；批量写入逐条报错且整批不写。写入**不会**像设备同步那样自动创建分类定义，拼错的名字不会被静默注册。
- **幂等重放优先**：同一 `request_id` 的重放先返回已存记录，即使分类之后被改名或删除；响应中的 `category` 是当前存储值。批量写入的重放同样优先返回首次存储的响应。
- 该语义同时适用于 HTTP `POST /api/v1/wallos-ledger/manual` 与 `PATCH /api/v1/wallos-ledger/integration/transaction/{id}`，因为 MCP 与 HTTP 共用同一校验函数。

### 分类工具 `create_category` / `rename_category` / `delete_category` / `hide_category` / `restore_category` / `set_category_parent`（2026-12）

六个工具都需要 `finance:write`，直接复用 `backend/ledger_catalog.py` 的两级分类校验与 `categories` 表，不另建存储：

- `create_category(name, parent_id=None)`：创建自定义分类；`parent_id` 指向现有的、未隐藏的一级分类，否则按两级约束拒绝。分类名同时是稳定键，不能与现有分类的键或名称重复，也不能占用内置键。
- `rename_category(category, new_name)`：只改自定义分类的显示名，**稳定键不变**（历史交易的 `transactions.category`、商户规则和同步日志都存键）；内置分类不能改名。
- `delete_category(category, reassign_to="OTHER", confirm=false)`：仅自定义分类；必须显式传 `confirm=true`。有子分类时拒绝，需先移动或删除子分类。该分类引用的交易、拆分明细和商户规则先迁移到 `reassign_to`（默认「其他」），再把分类行写 `deleted_at_ms` 墓碑，与 App 删除分类时的「转移并删除」一致；内置分类不能删除，改用隐藏。若受影响交易存在退款关联，则拒绝迁移到 `TRANSFER`，与编辑/同步路径「先解绑退款再改为转账」的既有约束一致；迁移到普通分类不受影响。
- `hide_category(category)`：写 `is_hidden=1`，从可用清单移除但保留全部历史；内置分类不能删除，隐藏是它们的主要移除路径，自定义分类也可临时隐藏。有子分类时要求先移动或删除子分类。`OTHER` / `TRANSFER` 是保底分类，不能隐藏。隐藏后不出现在 `get_bookkeeping_context` 的默认可用清单里，历史交易仍保留分类键并按名称显示。
- `restore_category(category)`：清除 `is_hidden`，把隐藏分类恢复到可用清单；重复调用返回 `already_available=true`。
- `set_category_parent(category, parent_id=None)`：把分类移到一级父分类下，`parent_id=None` 提升为一级。`category` / `parent_id` 均接受稳定键或显示名；父分类必须存在、未隐藏且本身是一级分类。校验复用 `ensure_category`：不能自指、不能形成三级（父不能是子分类）、有未删除子分类的分类不能变子、内置分类不能有父。无变化（已经是该父分类、或一级分类再提升为一级）返回 `{"category": <稳定键>, "parent_id": <父键或 null>, "updated": false}`，不报错；真实变更返回 `updated=true`，并按既有机制递增受影响交易行的 `tag_revision`，让已同步设备拉到新的层级。

### 标签工具 `list_tags` / `create_tag` / `rename_tag` / `delete_tag` / `tag_record` / `tag_transactions` / `tag_summary`（2026-12）

全部复用链 1 已合并的 `backend/ledger_catalog.py` 标签实现与 `tags` / `transaction_tags` 表，不另建存储。标签名就是同步标识（大小写不敏感，SQLite `NOCASE` 仅折叠 ASCII；单标签最多 24 字符、单笔最多 20 个，去重与“既加又删”判定使用同一 ASCII 折叠，避免把 `Straße` 与 `STRASSE` 这类实际不同的标签误合并）；所有标签写操作**只写链接表**，不修改 `amount_cents`、`currency`、`direction`、`category`、`merchant` 或 `timestamp_ms`，因此分类统计不受影响。

| 工具 | scope | 语义 |
| --- | --- | --- |
| `list_tags` | finance:read | 当前可见标签清单，含 `id`、`name`、`color_argb`、`transaction_count`；已删除标签是墓碑，不出现 |
| `create_tag(name, color_argb?)` | finance:write | 创建标签；同名（大小写不敏感）存活标签拒绝；同名墓碑会被复活（`revived=true`），不会出现两个同名定义 |
| `rename_tag(tag, new_name)` | finance:write | 只改显示名，全部历史链接保留；与其他标签重名拒绝；每个受影响账目递增 `tag_revision`，已同步设备下次拉取即可看到新名称 |
| `delete_tag(tag, confirm=false)` | finance:write | 必须 `confirm=true`；把标签写 `deleted_at_ms` 墓碑并删除全部 `transaction_tags` 链接，与 App `TagRepository.deleteTag` 一致；响应含 `detached_transactions`（受影响账目数）与 `links_removed`（删除的链接行数） |
| `tag_record(tx_id, add_tags?, remove_tags?)` | finance:write | 单条打标/去标；两列表都做规范化与按 SQLite `NOCASE`（仅 ASCII）去重，同一标签不能同时出现在两边；重复调用是 no-op（`changed=false`），返回最终 `tags`、真实 `added`/`removed` 与 `tag_count` |
| `tag_transactions(request_id, items)` | finance:write | 批量打标/去标，1..100 条 `{id, add_tags?, remove_tags?}`；**整批原子**（任一条失败全部回滚，响应 `applied=false`、`written=0`），按 `request_id` 幂等重放；未知字段直接拒绝 |
| `tag_summary(start_ms, end_ms)` | finance:read | 标签维度的支出/收入合计，按 `tag + currency + direction` 分组返回 `count` / `total_cents`；另给 `untagged` 分组 |

`tag_summary` 的口径：

- 排除规则与 `/api/v1/summary`、`spending_summary`、`get_bookkeeping_context.month_summary` 完全相同（`ACTUAL_LEDGER_ROW`：excluded、转账、退款、疑似重复不计入）。
- 币种永不合并、不做汇率换算；每个币种单独成组。
- 一笔账目带 N 个标签会出现在 N 个标签组里，因此**不能跨标签相加**；要得到总额必须先选定一个标签。`untagged` 与标签组不重叠。
- 时间范围与 `spending_summary` 相同：`end_ms > start_ms` 且不超过 366 天。

### 分类汇总的 `parent_id`（2026-12）

四个按分类分组的汇总响应保持**原有分组与数值完全不变**，只在每行追加 `parent_id`：

- MCP `spending_summary.groups`；
- HTTP `GET /api/v1/summary.groups`；
- HTTP `GET /api/v1/wallos-ledger/month.totals`；
- 已停用路由背后的 `integration.snapshot().category_totals`（仍供内部调用）。

`parent_id` 是该行 `category` 在分类表中的父分类键；一级分类和分类表不认识的旧字符串为 `null`。服务端**不折叠**子分类：父分类行只包含直接记在父键上的账目，父分类合计 = 父行 + 各子行，由调用方按需相加。这样现有调用方和 App 的对账口径不变，新增字段对旧客户端向后兼容；`list_transactions` / `GET /api/v1/transactions` 的 `category` 筛选则按上一节展开父分类。

### Wallos 月视图的分类筛选（2026-12）

`GET /api/v1/wallos-ledger/month` 的 `category` 与账本写入走同一条解析（`writable_category_key`）：内置键/中文标签、自定义分类（含子分类）的稳定键或显示名都接受；未知、已删除或格式非法的分类仍返回 422 `Invalid category`。一级分类筛选展开为该分类加全部未删除子分类，子分类只匹配自身；`totals` 仍是整月汇总，不受 `category` / `day` / `q` 筛选影响。

**分类总额不变的反证**：`backend/test_mcp_protocol.py::test_tag_crud_tagging_filtering_and_category_totals` 在全部标签写操作前后对比每一条账目的业务列（金额、币种、方向、分类、商户、时间、审核状态）以及 `GROUP BY currency,direction,category` 的 `COUNT`/`SUM`，两者逐字节相等；`backend/test_ledger_catalog.py::test_tag_lifecycle_never_changes_business_columns` 在数据层做同样对比；`test_tags_do_not_change_category_totals` 覆盖同步写入路径。

**设备同步**：新增/删除链接由既有的 `transaction_tags_touch_*` 触发器递增 `tag_revision`，同步日志随之为每个受影响账目生成新 revision；改名不改链接，因此由 `rename_tag` 显式递增同一列。`backend/test_ledger_catalog.py::test_tag_rename_and_delete_reach_devices_that_already_synced` 验证已同步设备能拉到改名和删除结果。标签删除是墓碑而非物理删除，之后重新创建同名标签不会复活旧链接。

### 商户规则工具 `register_merchant_rule` / `list_merchant_rules` / `update_merchant_rule` / `delete_merchant_rule`（2026-12）

`register_merchant_rule` 保持不变；新增列表、修改、删除。`list_merchant_rules` 属于 `finance:read`，其余为 `finance:write`：

- 复用 `merchant_rules` 表与 `backend/integration.py` 的现有校验（needle 至少 3 个字符、拒绝「微信支付/支付宝/付款成功」等泛化词、category 必须是内置分类、可选的 Wallos 订阅校验）。
- `list_merchant_rules()` 按 id 倒序返回 `items`，字段与原 HTTP `GET /api/v1/wallos-ledger/integration/rules` 完全一致。
- `update_merchant_rule(rule_id, needle=None, category=None)`：只修改提供的字段；新 needle 与其他规则大小写不敏感重复时拒绝（409），未知分类拒绝（422）。
- `delete_merchant_rule(rule_id)`：删除规则本身，不改写任何历史交易。
- 规则只在写入 `OTHER` 交易时参与自动分类（`resolve_category`），不会回改已有账目。`merchant_aliases` 是对账用的商户别名表（无分类列），与这里的商户分类规则不是同一张表。

### 导入预览 / 执行 `preview_import` / `execute_import`（2026-12）

两者都接受 `content_base64`（文件字节的 base64，CSV 或 XLSX）与 `filename`，使用与 HTTP `POST /api/v1/import/standard-csv` 完全相同的归一化列：`timestamp_ms`、`amount_cents`、`currency`、`direction`、`source`、`merchant` 必填，`category`、`external_id` 可选。

- `preview_import` 只读：逐行返回 `valid` / `duplicate` / `error`，错误行带具体原因（如 `amount_cents must be an integer`），并给出 `valid`、`duplicates`、`skipped_deleted`、`invalid_rows` 计数。**任何情况下都不写库**。
- `execute_import` 在 `BEGIN IMMEDIATE` 内重新走同一套分类并只写入 `valid` 行，返回 `operation_id`；插入的 `transaction_id` 逐条记录到 `import_operation_records`，供后续撤销使用。同一文件重试不会重复入账（相同 event id 被忽略）。
- `duplicate` 的口径是“账本里已有相同 event id”，包括被 `sync_v2` 删除墓碑保护、不会再次导入的行（后者另计入 `skipped_deleted`）；带 `external_id` 的行在同一文件内重复时，只有第一行算 `valid`，后续行按 `duplicate external_id in this file` 计为 `duplicate`，预览与执行结果一致。没有 `external_id` 的两笔完全相同的真实消费仍按原有语义视为两笔，不做合并。
- `skipped_deleted` 不计入 `duplicates`，与旧 HTTP 响应保持兼容；三态总数用 `valid + duplicates + skipped_deleted + invalid_rows`。
- XLSX 由 `backend/xlsx_reader.py` 用标准库读取（首个工作表、共享字符串、内联字符串、公式缓存值），不接受宏或外部链接；单文件上限 3 MB、10,000 行。
- 这是**归一化账本 CSV/XLSX** 导入，不是微信/支付宝原始账单解析器；原始账单仍需 App 的 `BillImportParser` 解析。

### 撤销 `undo_operation`（2026-12）

`undo_operation(operation_id)` 需要 `finance:write`，可撤销 `create_transactions`、`update_transactions`、`execute_import` 与 `delete_record` 产生的操作：

- **按记录回退，不猜状态**：每个可撤销操作在 `undo_operations` 里保存它实际写入/修改/删除的记录 id；批量更新另存被改字段的旧值和新值，删除另存整行快照、拆分明细、订阅关联和标签。撤销只读这些记录，不按当前账本反推。
- **原子与幂等**：撤销在单个 `BEGIN IMMEDIATE` 内完成，任一记录冲突则整体回滚。同一 `operation_id` 第二次调用返回 `already_undone=true`、`undone=false`，不再写库。
- **更新冲突保护**：批量更新撤销前逐字段核对“操作后的值”是否仍是当前值；任一被后续编辑改过就拒绝整次撤销并列出冲突字段，避免覆盖后来的修改。恢复值还要满足 `prepare_edit` 的既有约束：退款关联金额不得超过恢复后的金额、已关联退款的交易不能恢复为 `TRANSFER`、旧分类必须仍然存在（已删除的分类会让整次撤销失败）。
- **读写分离**：只有 `finance:write`、没有 `finance:read` 的客户端撤销时，响应不返回记录内容：批量更新的 `items` 只保留 `id` 与 `changed_fields`，冲突只保留 `id`/`field`/`reason`，删除撤销不返回标签名；冲突响应与 `already_undone` 重放同样按此裁剪。撤销本身照常执行。
- **删除可撤销**：`delete_record` 仍立即删除行并写 `sync_v2` 墓碑，普通客户端看到的仍是删除；删除同时移除标签链接，标签计数不再包含已删记录。撤销在同一事务内以原 `id`、原字段重新插入，并按快照恢复标签（经 `ledger_catalog.find_tag`，与 `tag_identity()` 相同的 ASCII NOCASE 身份；已删除的标签跳过），`sync_journal` 产生**更高版本**的 `upsert`，先收到删除的客户端再收到恢复，最终收敛到同一记录。若删除后同一 `event_id` 已被新记录占用，撤销拒绝而不是覆盖。
- **不误伤已有行**：`execute_import` 撤销只删除 `import_operation_records` 里本次写入的 id；导入前已存在的行、重复行和错误行不受影响。
- **归属校验**：操作记录创建它的 OAuth 客户端（`client:<client_id>`）与账本身份（`sync_v2_server_id`）。OAuth 客户端只能撤销自己的操作；本地管理员可撤销当前账本上的任意操作；账本身份变化（恢复备份后轮换）后旧操作拒绝撤销。升级前创建的导入/批量操作没有归属记录，只有本地管理员能撤销它们。
- **限制**：撤销导入/批量创建时，如果目标记录已关联退款或已匹配银行流水，会拒绝整次撤销，需先解绑；批量更新的撤销不会恢复被编辑副作用清掉的银行流水匹配（既有触发器只解绑、不重绑）。`backup_restore` 不属于可撤销操作；`tag_transactions` 标签批次也不在撤销范围内（仍按 `request_id` 幂等重放）。

### App 同格式导出 `export_transactions_csv`（2026-12）

只读，返回 `csv` 文本、`row_count`、`sha256`（对 UTF-8 字节，含 BOM）、`columns` 与 `timezone`。列名、列序、中文标签、金额两位小数、RFC 4180 引号、UTF-8 BOM、CRLF 和“按时间倒序”与 Android `BillExport.kt` 一致：`时间,类型,金额（元）,分类,商户,账户,来源,备注`。

- 后端 `transactions` 没有 `account` / `note` 列（同步协议从不上传本地备注），所以这两列固定为空；其余列来自同一账本行。
- 不按审核状态、重复标记或来源过滤，与 App“导出全部账单”一致。MCP 工具没有审核状态参数，不传即返回全部状态；HTTP `GET /api/v1/export/standard-csv` 的 `review_status` 参数缺省时同样返回全部状态（该参数保留以兼容既有调用方，App 已不再传）。
- 单次最多 100,000 行；超过时返回错误，不会截断。

### 备份导出 / 恢复 `export_backup` / `restore_backup`（2026-12）

`export_backup` 只读，生成与 `deploy/backup.py` 相同布局的 zip：`transactions.sqlite3`、存在时的 `wallos.sqlite3` / `oauth.sqlite3`、`manifest.json`。快照使用 SQLite 在线备份 API，转换为独立 DELETE journal，执行 `integrity_check`，并在 manifest 中记录每个库的 SHA-256、大小和账本摘要（行数 + 规范行 SHA-256）。响应含 `archive_base64`、`sha256`、`size_bytes`、`manifest`；单次上限 64 MiB。

`restore_backup(archive_base64, confirm, archive_sha256?)`：

- 归档以 base64 放在 JSON-RPC 请求体里；`/mcp/` 的认证请求体上限与 FastMCP transport 的 `max_request_body_size` 同为 96 MiB（64 MiB 归档 base64 后约 85 MiB；MCP SDK 默认只有 4 MiB，已显式提高）。反向代理（Caddy / nginx）的请求体上限需要至少同样大，否则请求在到达应用前就被拒绝。

- **必须 `confirm=true`**；否则返回 `{"restored": false, "error": "confirm=true is required for backup restore"}`，不创建安全备份、不写库。
- 写库前完成全部校验：zip 路径/大小、manifest 格式、每个库 SHA-256、SQLite `integrity_check`、`transactions` 必需列、目标库表集合；任一不满足直接拒绝。
- 校验通过后先在 `FINANCE_BACKUP_DIR` 写一份 `pre-restore-*.zip` 安全备份，再在**单个 `BEGIN IMMEDIATE` 事务**里逐表删除/回灌；触发器临时移除后原样恢复，`foreign_key_check` 失败即 `ROLLBACK`。任何失败都回到操作前状态，不会出现半恢复。`FINANCE_BACKUP_DIR` 未设置时默认是账本同目录下的 `backups/`（Docker 为 `/data/finance/backups`），因此 finance-api 容器无需额外挂载即可写安全备份。
- 只恢复 Finance 账本；归档里的 Wallos / OAuth 库只校验、不落盘。恢复后写入 `restore_requires_new_sync_id` 标记，**重启后端**后轮换同步身份，客户端需要重新同步。
- 恢复不是“合并”：归档中存在的表会被整体替换；归档中不存在的表保持原样。标签表 `tags` / `transaction_tags` 随 `transactions.sqlite3` 一起备份与恢复（逐 id 原样回灌）；恢复**旧版无标签表**的归档时，只删除指向已随恢复消失的账目的标签关联（响应里的 `pruned_tag_links` 为删除条数），标签目录和仍有效链接保留，不会因外键检查而拒绝整次恢复。

### WebDAV 备份 `webdav_list_backups` / `webdav_upload_backup` / `webdav_download_backup`（2026-12）

凭据只从环境变量读取：`FINANCE_WEBDAV_URL`、`FINANCE_WEBDAV_USERNAME`、`FINANCE_WEBDAV_PASSWORD`；不接受工具参数传入，不出现在响应、错误或日志中。URL 含用户名/密码、查询串或片段会被拒绝；默认要求 HTTPS，回环地址或显式 `FINANCE_WEBDAV_ALLOW_HTTP=1` 才允许 HTTP。

- `webdav_list_backups`：`PROPFIND Depth: 1`，只列 `open-margin-backup-YYYYMMDD-HHMMSS.zip`，返回名称、大小、修改时间，最新在前。
- `webdav_upload_backup`：生成与 `export_backup` 相同的归档，先 PUT `.tmp` 再 MOVE 到最终名（服务器不支持 MOVE 时回退直接 PUT 并清理临时文件），成功后最多保留 10 份远端备份。
- `webdav_download_backup(name)`：按精确文件名下载并校验归档，返回 base64、SHA-256、大小和 manifest；单文件上限 64 MiB。
- 跨主机重定向会被拒绝，避免 Basic Authorization 头被转发到其他源。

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

`test_mcp_protocol` 使用独立临时 OAuth/交易 SQLite，只以合成交易与模拟 Wallos API 验证所有 47 个工具，包括二十九个写工具。它验证：

1. 47 个工具全部在权限表中。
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
