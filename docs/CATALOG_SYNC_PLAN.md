# 分类 / 标签目录双向同步方案

- 状态：**待 PM / owner 评审，未批准前不写实现代码**
- 日期：2026-12-06
- 分支：`zxyzx0430/plan-catalog-sync`
- 范围：Android 数据层与同步层、`sync_v2`、后端 MCP / CSV、备份载荷
- 目标：App 与 MCP 对等——任一端新建、改名、移动、隐藏、删除分类或标签，另一端在不重装、不清数据的前提下收敛

---

## 0. 结论摘要

| # | 问题 | 结论 |
|---|---|---|
| 1 | 身份 | 内置分类继续用 15 个枚举键；服务端额外的 `SUBSCRIPTION` 按 builtin 行处理。自定义分类与标签用**创建时的规范化名称**作为不可变 `key`。改名只改 `name`，`key` 永不变；交易行的 `category` 继续存 `key`。本版不引入 UUID。 |
| 2 | 权威 | 服务端是唯一串行化点，按**接受顺序 + 每行 revision** 定序；同一字段两端都改时服务端胜，客户端收到非阻塞提示。不用客户端时钟裁决。 |
| 3 | 传输 | 在 `sync_v2` 旁新增 `GET /api/v2/sync/catalog` 快照拉取与 `POST /api/v2/sync/catalog/push` 批量推送，复用设备令牌、`server_id` 校验与 mutation 幂等。旧客户端从不调用，零影响。 |
| 4 | 删除 | 墓碑是终态：隐式交易写入撞上墓碑时按 `reassign_to` 改归属，**不复活**；只有显式 create 才复活。标签同理，隐式打标签撞墓碑时丢弃并告警。 |
| 5 | 迁移 | 服务端在 `_initialize_database` 的 `BEGIN IMMEDIATE` 内在线迁移；Android 用 Room 18 + 启动后幂等 reconciler。只做可证明的归一化，歧义项只报告不合并。不要求重装。 |
| 6 | 节奏 | 五期：服务端目录通道 → Android 目录拉/推 → 删除墓碑 → 全写路径切目录 → 下线枚举假设。每期独立门槛，可用 feature flag 回退。 |

**先读这一页的三个取舍：**

1. **旧设备在改名后看到旧名，直到升级。** 这是为了不分裂分类身份而接受的代价：交易行存的是 key，key 不随改名变。≤1.49.4 设备不会因此丢账或报错，只是分类显示名仍旧；新客户端通过目录快照和 `category_name` 显示新名。
2. **不自动合并历史重复分类。** 旧版 Android 改名会改写交易行，服务端因此可能已经留下「旧名/新名」两条定义。迁移只报告并提供手动 `merge_category` 工具，不猜。
3. **分类目录同步失败不阻塞交易同步。** 目录是元数据，金额/时间/归属必须优先落库；目录失败只把状态写到同步状态页，下一轮重试。

---

## 1. 现状核对（以本分支 HEAD `89f66c20` 为准）

### 1.1 分类身份现状：两套模型

| 侧 | 自定义分类身份 | 改名行为 | 后果 |
|---|---|---|---|
| 服务端 | `categories.id` = 创建时的 trimmed 名称；`name` 可变 | `rename_category` 只改 `name`，`id` 不变（`backend/ledger_catalog.py:340-376`） | 历史交易、商户规则、MCP 都能继续指向同一行 |
| Android | `CategoryDefinition.id` = 名称；`name` 与 `id` 始终相同 | `updateCustomCategory` 把 `id` 改成新名（`CategoryCatalog.kt:301-310`），并由 UI 重写交易与预算（`CategoryManagerSheet.kt:361-368`） | 服务端看到的是「旧分类 + 新分类」两条定义；另一台设备没有新定义，只看到裸字符串 |

这不是「实现细节差异」，而是**同一份账本在两端的分类身份不一致**。本方案的核心就是把 Android 改成服务端已有的稳定 key 模型，而不是反过来。

### 1.2 同步载荷现状：目录不在协议里

- `sync_v2` 只同步 `transactions` 行；`categories` / `tags` 表没有独立的 journal、cursor 或 push 端点（`backend/sync_v2.py`、`backend/app.py:357-368`）。
- 分类定义只能通过交易间接「被创建」：`sync_v2.push` 对每条交易调用 `ensure_category`（`sync_v2.py:430-435`、`ledger_catalog.py:505-564`）。**没有交易用过的分类永远不会到服务端**；服务端/MCP 新建的分类也永远不会到 Android。
- 标签同样：`changes()` 在读取时把标签名 join 进交易记录（`ledger_catalog.py:940-993`），但标签目录本身（颜色、未使用标签、墓碑）不参与同步。Android 标签改名/删除靠把受影响交易标脏（`TagRepository.kt:179-181,292-298`）间接传播；未使用的标签永远不传播。
- 层级：`category_parent_id` 是逐交易字段（`sync_v2.py:269`），只能修正「本地已认识的分类」的父级（`CategoryCatalog.applySyncedParent`，`CategoryCatalog.kt:248-268`）。**Android 不认识的新分类，父级会被直接丢弃**。

### 1.3 只认枚举的解析点

实际核对：`android/app/src/main/java` 下 20 个文件里有 24 处 `TransactionCategory` 解析/渲染点，另有 6 处选择器只列内置分类。任务描述的「20 处」是保守说法。真正会**拒绝写入或写错**的硬闸门是 3 个：

| 硬闸门 | 位置 | 行为 |
|---|---|---|
| 编辑页分类校验 | `TransactionEditRules.kt:89-90` | `TransactionCategory.valueOf(name)` 失败即「请选择有效分类」 |
| 编辑页初始值 | `TransactionEditScreen.kt:114-118` | `valueOf` 失败回落 `OTHER`；保存时把自定义分类写成「其他」并上传 |
| 备份恢复商户规则 | `AndroidBackupStorage.kt:179,201` | 自定义分类的规则/学习计数被静默丢弃 |

另有 4 类（6 处）**写入侧静默丢弃**：`SettingsPreferences.kt:235,279`（商户规则/学习计数解码）、`BillImportMapping.kt:514`（导入只映射内置）、`CaptureReviewMapping.kt:127`（截图映射回落）、`TransactionViewModel.kt:668,836`（学习只记内置）。完整清单见附录 A。

### 1.4 备份 / CSV / MCP 现状（避免重复劳动）

| 面 | 现状 | 本方案是否重复做 |
|---|---|---|
| Android 全量备份 | `categories.json` 已导出/合并（`FullBackupManager.kt:145,468`）；`tags.json` 已在本分支 HEAD 的 `89f66c20` 修好 | 否；只补字段兼容 |
| 服务端整库备份 | SQLite 快照，目录表随库 | 否；迁移是加法 |
| Android CSV | 只输出内置标签映射，自定义分类输出裸 key，无标签列（`BillExport.kt:25-41,59`） | 是（读路径） |
| 服务端 CSV | `CATEGORY_LABELS.get(key,key)`（`app_csv_export.py:68`），改名后输出旧 key | 是（读路径） |
| MCP 分类 | `get_bookkeeping_context` 合并表 + 内置 + 交易里出现过的字符串（`mcp_service.py:95-145`）；分类 CRUD 已有 | 只补 revision/墓碑/别名与写入口 |
| MCP 标签 | `list_tags`、`tag_summary`、`create/rename/delete_tag`、`tag_record` 已有 | 只补目录同步与 key |
| MCP 上下文 | 不含标签列表 | 补 `tags`（可选） |

### 1.5 与本方案直接相关的既有缺陷

1. **已有交易行的分类更新不校验墓碑。** `sync_v2.push` 的更新分支直接 `UPDATE transactions SET category=record.category`（`sync_v2.py:407-413`），之后才 `ensure_category`；`ensure_category` 对已墓碑的行只返回 key，不复活也不拒绝（`ledger_catalog.py:547-564`）。结果是：分类删除后，旧设备推上来的交易仍然挂在墓碑 key 上。
2. **标签隐式写入会复活墓碑。** `ensure_tag` 发现同名墓碑会清掉 `deleted_at_ms`（`ledger_catalog.py:593-599`），`set_transaction_tags` 走这条路（`ledger_catalog.py:873-880`）。另一端刚删掉的标签，会被一台旧设备的交易 upsert 拉回活跃。
3. **`KEEP_PHONE` 重试可以把服务器墓碑 upsert 回活跃。** 冲突分支在用户选「保留手机」后用 `serverRevision` 重发 upsert（`BidirectionalSyncClient.kt:459-474`）；如果服务器当前是 `delete`，这条重试会重新插入交易。目录同步不能复用这个语义。
4. **服务端内置分类比 Android 多一个 `SUBSCRIPTION`。** `wallos_ledger.py:27-33` 有 16 个键，Android 枚举 15 个（`TransactionEntity.kt:102-118`）；服务端在订阅关联时会把交易改成 `SUBSCRIPTION`（`integration.py:279`）。Android 现在把它显示成裸字符串，编辑一次就变「其他」。
5. **内置分类显示名两端不一致。** 服务端 `UTILITIES=水电通信`、`EDUCATION=学习`；Android `UTILITIES=水电`、`EDUCATION=教育`（`wallos_ledger.py:28-33`、`TransactionEntity.kt:103-117`）。目录同步不能把服务端显示名直接覆盖到 Android 内置分类上。

---

## 2. 目标与非目标

### 2.1 目标

1. 任一端创建/改名/改图标颜色/移动层级/隐藏/删除分类或标签，另一端在最多两轮同步内收敛。
2. 交易行的 `category` 在改名、移动、删除重分配后仍然指向同一身份；统计、预算、商户规则、CSV、MCP 不分裂。
3. 旧客户端（≤1.49.4）读写不坏：不要求同步升级，不因新字段报错，不因目录协议缺失阻塞交易。
4. 迁移不要求重装、不清数据、失败可回滚；旧备份可恢复。
5. 所有写路径（编辑、导入、截图、商户规则、备份恢复）接受自定义分类；`SUBSCRIPTION` 等「客户端不认识的服务器内置分类」能正确显示、不被改写。

### 2.2 非目标

- 不做多用户/共享账本的分类权限。
- 不做分类的实时协同编辑（秒级）；同步周期内收敛即可。
- 不把预算本身同步到服务端（预算仍是 Android 本地数据，只跟随分类 key 重映射）。
- 不改金额、币种、方向、时间字段的任何语义。
- 不在本方案里实现 UI 重设计；只列必须改的交互点。

---

## 3. 身份模型

### 3.1 选型：稳定 key = 创建时的规范化名称

| 实体 | key 来源 | 是否可变 | 备注 |
|---|---|---|---|
| 内置分类 | 枚举名 `FOOD`…`OTHER`（服务端另有 `SUBSCRIPTION`） | 否 | 不可改名、不可删除，只能隐藏 |
| 自定义分类 | 首次创建时的 `NFC + trim + 折叠空白` 名称 | **否**，改名只改 `name` | 最长 45；不能与内置 key 或内置标签同 fold |
| 标签 | 首次创建时的 `NFC + trim + 折叠空白` 名称 | **否**，改名只改 `name` | 最长 24；大小写按现有 NOCASE 语义 |

**为什么不用 UUID（本版）：**

| 方案 | 优点 | 致命代价 |
|---|---|---|
| 名称派生 key（采用） | 旧客户端/CSV/MCP/DB 直接可读；既有 `transactions.category` 和 `categories.id` 已经是这个名字，迁移不需要重写交易行；两台设备离线建同名分类天然合并 | 改名与「另一端新建同名分类」会撞名，需要冲突规则；key 不透明 |
| 客户端生成 UUID | 改名/重名彻底解耦；可允许同名不同分类 | 交易行要改存 UUID；≤1.49.4 设备会把 UUID 当分类名显示；CSV/MCP 可读性下降；迁移要重写所有交易行，风险最大 |
| 混合（key=名称，另加 uuid 列） | 未来可升级 | 本版多一套身份，没有实际收益 |

结论：本版用名称派生 key；如果未来出现多用户/共享账本，再增加一个**不参与交易行存储**的 `uuid` 列作为内部身份，而不是把交易行的 `category` 换成 UUID。

### 3.2 key 生成规则

**自定义分类：**

1. 取用户输入/客户端传来的原始名称。
2. `name = NFC(trim(折叠连续空白为单个半角空格))`。
3. 拒绝空、控制字符、长度 > 45（Android 新输入仍限制 20；服务端为兼容历史保留 45）。
4. `key = name`。
5. 若同 fold 的**活动**分类已存在：
   - UI 新建：提示「已存在同名分类」，引导使用已有项，不创建。
   - 同步新建（离线创建撞车）：直接合并到已有 key，不报错；客户端采用服务端的定义（详见 §5.3）。
6. 若 key 命中内置 key 或内置显示名的 fold：拒绝，提示保留名称。

**key 命名空间永久占用：** key 一旦用过（含已改名、甚至是墓碑），不会被第二个定义复用。新建时若 key 命中已有行：活动行 → 按 `exists` 采用现有定义（提示里显示它**当前**的名字，而不是用户刚输入的名字）；墓碑行 → 走显式复活。标签侧由 `tag_aliases` 兜住「旧名重新创建」的歧义，显式 create/rename 拒绝。这是名称派生 key 的代价，换来旧客户端、CSV、MCP 的可读性。

**标签：**

1. 同样的 `NFC + trim + 折叠空白`。
2. `key = name`。
3. 大小写：沿用现有 SQLite `NOCASE`（只折叠 ASCII A-Z）；`name_fold` 额外做 NFKC + Unicode casefold，仅用于**新写入**的查重和迁移报告。`Straße` 与 `STRASSE` 不自动合并（服务端已有测试固定这一语义，`test_ledger_catalog.py:1041`）。

**内置分类：** key 固定为枚举名。服务端 `SUBSCRIPTION` 对新客户端是「不认识的 builtin」，按目录行显示，不改写、不允许当自定义分类新建。

### 3.3 名称归一化、大小写、全半角

| 维度 | 存储 | 查重 / fold | 说明 |
|---|---|---|---|
| Unicode 规范化 | NFC | NFKC | 存储不破坏用户输入；fold 把全角拉丁/半角片假名等归一 |
| 空白 | trim + 内部折叠为一个空格 | 同存储 | `"咖啡  店"` 与 `"咖啡 店"` 同 fold |
| 零宽字符 | 存储时去除 U+200B/U+200C/U+200D/U+FEFF | 同存储 | 防止肉眼相同、实际不同的分类 |
| 控制字符 | 拒绝 | — | 与标签现有规则一致 |
| 大小写（分类） | 保留用户输入 | `NFKC + casefold` | 新写入不允许 `Coffee`/`coffee` 并存；历史重复只报告 |
| 大小写（标签） | 保留首次创建拼写 | SQLite NOCASE + 新写入 `name_fold` | 非 ASCII 大小写变体不自动合并 |
| 繁体/简体 | 不转换 | 不转换 | 自动转换会误合并，明确不做 |
| 重名 | 活动行内唯一 | 见上 | 墓碑不算活动；同名重建走复活 |

**历史重复的处理原则：** 迁移**不合并**任何已存在的重复 fold。只把重复项写入迁移报告，设置页/诊断页可见；需要时用 §7.5 的手动 `merge_category`。

### 3.4 内置分类的特殊规则

- 不可改名、不可删除；「删除」在内置分类上映射为 `is_hidden=1`。Android 现有的 `deletedBuiltIns`（`CategoryCatalog.kt:337-341`）保留为本地表示，同步时映射到 `hidden`。
- `OTHER`、`TRANSFER` 永远不可隐藏/删除（两端都已有此规则）。
- 显示名以**客户端本地化**为准：Android 认识的内置 key 用自己的 `displayName`，不采用服务端 `name`；只有客户端不认识的 builtin（如 `SUBSCRIPTION`）才用服务端 `name`。这样不会因为目录同步把「水电」改成「水电通信」或破坏英文 UI。
- 服务端 MCP/CSV 继续用自己的标签表；两端显示名允许不同，**身份相同**。

### 3.5 完整身份链路（一条分类从设备新建到另一台拉取）

```
设备 A（离线）                         服务端                          设备 B
-----------                          ------                          ------
1. 新建「咖啡」
   name/key = "咖啡"
   serverRevision=0
   pending=create
2. 记一笔 category="咖啡"
3. 同步：
   GET /catalog  ───────────────▶  快照（还没有「咖啡」）
   POST /catalog/push ──────────▶  BEGIN IMMEDIATE
                                   INSERT categories(
                                     id="咖啡", name="咖啡",
                                     created_by="catalog", revision=1)
                                   catalog_revision++
                 ◀──────────────   revision=1
   serverRevision=1, pending=null
4.                                    ◀────────────── GET /catalog
                                   快照含 key="咖啡", revision=1
                                                    本地无此 key → 插入
                                                    CategoryDefinition(id="咖啡")
5.                                                    选择器出现「咖啡」
                                                      记一笔 category="咖啡"
                                    ◀────────────── POST /sync/push
                                   ensure_category 找到同一行
                 ◀──────────────  changes 含 category="咖啡"
6. A 拉取：category="咖啡"，
   本地目录认识 → 显示「咖啡」
```

**关键点：** 交易行从头到尾存的是 `"咖啡"` 这个 key；改名只改目录的 `name`，不重写交易行。因此第 4 步之后 B 用同一 key 记的账、A 的历史账、MCP 的查询都指向同一身份。

### 3.6 改名链路（不重写交易行）

```
A: 改名「咖啡」→「咖啡饮品」
   key 仍 "咖啡"；name 改；pending patch {name}
   push {key:"咖啡", base_revision:1, base:{name:"咖啡",...}, patch:{name:"咖啡饮品"}}

服务端:
   revision 1→2
   不修改任何交易行（不改 transactions.category，也不 bump tag_revision）：
   分类名只通过目录快照传播；交易 payload 里的 category_name 由
   changes() 读取时现算，下次因任何原因拉到该交易都会带新名

A/B（新客户端）:
   GET /catalog → name 更新；交易行 category 仍是 "咖啡"，显示名从目录取

≤1.49.4 设备:
   changes 的 category 仍是 "咖啡" → 显示旧名
   不报错、不丢账；编辑该笔会把分类写成 OTHER（旧客户端 valueOf 失败回落，
   见 §6.5；这是旧版自身缺陷，不是目录同步引入的）
```

### 3.7 标签链路（比分类多一步别名）

标签的旧客户端 wire identity 是**名字**，不是 key。因此：

- 改名时服务端在 `tag_aliases(name_fold -> tag_id)` 记下旧名字 fold；
- 旧客户端仍用旧名打标签时，服务端先查活动名，再查别名，解析到同一 tag；
- 新客户端在交易里带 `tag_refs: [{key,name}]`，按 key 解析，完全不依赖名字；服务端未知的 key 按 `created_by='transaction'` 隐式创建（key 原样保留），命中墓碑则丢弃并返回 `dropped_tags`；
- 显式 `create_tag`/`rename_tag` 撞到另一个活动标签的别名时拒绝，避免歧义。

---

## 4. 同步协议

### 4.1 为什么不用 transaction journal

- 交易 journal 的每条记录都会被旧客户端当成交易来应用；如果把目录变更塞进同一个 `changes()`，旧客户端会尝试插入不存在的交易或忽略成脏数据。
- 目录需要「墓碑 + 每行 revision + 字段级三方合并」，与交易的事件流语义不同。
- 目录规模很小（单用户通常几十条分类、几十条标签），**快照拉取**比 journal + cursor 更简单、更自愈：漏掉一轮也不会永久错过，下一轮快照仍然完整。

结论：**独立端点 + 快照拉取 + 每行 revision**，不新建 journal 表，不碰交易的 `sync_journal`。

### 4.2 服务端数据模型（加法）

**`categories` 新增列：**

| 列 | 类型 | 默认 | 含义 |
|---|---|---|---|
| `name_fold` | TEXT NOT NULL | `''` | NFKC + casefold + 空白折叠，用于新写入查重 |
| `created_by` | TEXT NOT NULL | `'unknown'` | `builtin` / `transaction` / `catalog` / `mcp` / `migration` |
| `revision` | INTEGER NOT NULL | `1` | 每行服务端 revision，单调递增 |
| `deleted_reassign_to` | TEXT | NULL | 墓碑的改归属目标，供晚到写入使用 |

已有列：`id`、`name`、`parent_id`、`is_builtin`、`is_hidden`、`icon_key`、`color_argb`、`updated_at_ms`、`deleted_at_ms`（`ledger_catalog.py:98-124`）。

**`tags` 新增列：**

| 列 | 类型 | 默认 | 含义 |
|---|---|---|---|
| `key` | TEXT NOT NULL | `''` | 不可变同步身份；迁移时回填 `key=name` |
| `name_fold` | TEXT NOT NULL | `''` | 查重/别名 fold |
| `revision` | INTEGER NOT NULL | `1` | 每行 revision |
| `created_by` | TEXT NOT NULL | `'unknown'` | 同分类 |

**新表 `tag_aliases`：**

```sql
CREATE TABLE tag_aliases(
  name_fold TEXT PRIMARY KEY,
  tag_id INTEGER NOT NULL REFERENCES tags(id),
  old_name TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL
);
```

**全局计数：** `ledger_settings['catalog_revision']`，只用于观测、响应头和客户端判断「这一轮有没有变化」，不作为游标。

**revision 维护方式：**

- 应用写入路径显式 `revision = revision + 1`；同时用 SQLite 触发器兜底 Wallos/PHP/手工 SQL 等外部写入。
- `AFTER INSERT`：`revision` 默认 1，触发器只 bump `catalog_revision`。
- `AFTER UPDATE OF name,parent_id,is_hidden,icon_key,color_argb,deleted_at_ms,deleted_reassign_to`：用 `WHEN NEW.revision IS OLD.revision` 判断调用方没有显式改 `revision`，此时触发器写 `revision=OLD.revision+1`；无论哪种都 bump `catalog_revision`。
- 内置 seed 改成 `ON CONFLICT(id) DO NOTHING`，避免每次进程启动都产生 revision 噪声。
- 连接初始化显式 `PRAGMA recursive_triggers=OFF`，防止触发器内更新同一行造成递归；测试要覆盖这一点。
- **`name_fold` 不建唯一索引**：历史重复按设计不合并，唯一索引会让迁移失败。新写入的查重放在 `BEGIN IMMEDIATE` 内的应用层做（写锁已串行化，不存在并发竞态）；`tags.key` 是全新建的唯一索引，可以建。

### 4.3 拉取：`GET /api/v2/sync/catalog`

请求：`X-Device-Token`；无 cursor（快照），可选分页参数 `category_after=<key>&category_limit=500`、`tag_after=<key>&tag_limit=500`（两类各自分页，互不干扰）。

响应：

```json
{
  "protocol": 1,
  "server_id": "…",
  "catalog_revision": 42,
  "generated_at_ms": 1791756000000,
  "categories": [
    {
      "key": "咖啡",
      "name": "咖啡饮品",
      "icon_key": "cafe",
      "color_argb": 4293,
      "parent_key": null,
      "builtin": false,
      "hidden": false,
      "deleted_at_ms": null,
      "reassign_to": null,
      "revision": 7,
      "created_by": "catalog"
    }
  ],
  "tags": [
    {
      "key": "旅行",
      "name": "旅行",
      "color_argb": null,
      "deleted_at_ms": null,
      "revision": 3,
      "created_by": "catalog"
    }
  ],
  "categories_has_more": false,
  "tags_has_more": false
}
```

- **包含墓碑**。客户端据此区分「服务器删了」和「服务器还不知道」。
- 整个快照在一个 `BEGIN` 读事务里生成（WAL 快照一致）；`server_id` 必须与客户端已存的 `sync_server_id` 一致，否则拒绝应用（复用 `SyncServerIdentityPolicy`，`BidirectionalSyncClient.kt:83-115`）。
- 上限：分类/标签各 2000 行；超过用上面的两个 `after` 参数分别分页，两个 `has_more` 分别表示该实体还有下一页。单用户账本远低于此。
- 旧服务端返回 404/405；新客户端据此关闭目录同步并走兼容路径。

`CategoryRow` 额外可选字段：`implicit_like: bool`（`created_by IN ('transaction','unknown')` 且无展示字段）。客户端首次显式定义时可据此决定是否补全图标/颜色；不需要该字段的客户端可忽略。

### 4.4 推送：`POST /api/v2/sync/catalog/push`

请求：

```json
{
  "protocol": 1,
  "operations": [
    {
      "mutation_id": "uuid",
      "entity": "category",
      "key": "咖啡",
      "action": "upsert",
      "base_revision": 7,
      "base": {
        "name": "咖啡",
        "icon_key": "cafe",
        "color_argb": 4293,
        "parent_key": null,
        "hidden": false
      },
      "patch": {"name": "咖啡饮品"},
      "create": null,
      "reassign_to": null
    }
  ]
}
```

- `base` 是客户端上次看到的服务器快照字段，用于三方合并；create 时可为 null。**update 且 `base_revision > 0` 时 `base` 必填**，缺失返回 422，避免服务端在没有基线的情况下猜测覆盖。
- `patch` 只包含本地改过的字段。create 时用 `create` 带全量字段，`base_revision=0`。空的 `patch` 视为 no-op：返回 `applied` + 当前 revision，不 bump revision。
- delete 时 `action="delete"`：分类删除必须带 `reassign_to`（默认 `OTHER`），标签删除忽略该字段；`base`/`patch` 可为空。
- 每次最多 100 个 operation；单条字段长度与 MCP 现有上限一致。

响应：

```json
{
  "catalog_revision": 43,
  "results": [
    {
      "mutation_id": "uuid",
      "entity": "category",
      "key": "咖啡",
      "status": "applied",
      "revision": 8,
      "current": { "...": "合并后的整行" },
      "conflicts": [],
      "reassigned": {"transactions": 12, "splits": 0, "rules": 1},
      "dropped_tags": []
    }
  ]
}
```

`status` 取值：

| status | 含义 | 客户端动作 |
|---|---|---|
| `applied` | 已应用 | 更新 revision/base，清 pending |
| `exists` | create 的 key 已存在（另一端先建） | 采用 `current`，清 pending，提示「同名分类已合并」 |
| `conflict` | 同字段被另一端改过 | 采用 `current` 的冲突字段，保留未冲突字段，清/缩小 pending，提示 |
| `blocked` | 删除被活动子分类挡住 | 保持 pending，提示先移动/删除子分类 |
| `deleted` | 幂等：已经是墓碑 | 按墓碑应用 |
| `replayed` | 同 mutation_id 重放 | 按原 revision 确认 |

**幂等：** `catalog_mutations(mutation_id PRIMARY KEY, entity, key, revision, request_hash)`，与 `sync_mutations` 同构。重放必须返回原 revision；同 mutation_id 不同 payload → 409。

**事务：** 每个 operation 在一个 `BEGIN IMMEDIATE` 里完成「读当前 revision → 校验 → 合并/写行 → bump revision → 写 mutation 记录」。与 `sync_v2.push` 的 `BEGIN IMMEDIATE` 理由相同（`sync_v2.py:352-359`）。

### 4.5 客户端本地模型与合并规则

**`CategoryDefinition` 新增：**

| 字段 | 类型 | 说明 |
|---|---|---|
| `serverRevision` | Long = 0 | 已确认的服务器 revision |
| `pending` | PendingChange? = null | 本地未上传的 patch + mutationId + baseRevision |
| `deletedAtMs` | Long? = null | 自定义分类墓碑；内置分类仍用 `isDeleted` 表示 hidden |
| `createdBy` | String? = null | 服务端提示，仅用于展示/诊断 |

`id`（key）保持不可变；`name` 可变；`isDeleted` 对内置分类保留现有语义。

**prefs JSON 升级（向后兼容）：**

```json
{
  "version": 2,
  "custom": [ ... ],
  "deletedBuiltIns": [ ... ],
  "catalog": {"serverId": "…", "headRevision": 42}
}
```

旧 App 读新 JSON：`decodeState` 只读 `custom` / `deletedBuiltIns`，忽略 `version` / `catalog` / 新字段。
新 App 读旧 JSON：缺失字段取默认（`serverRevision=0`、`pending=null`、`deletedAtMs=null`）。

**`TagEntity`（Room 18）新增：** `key`、`serverRevision`、`pendingSync`、`createdBy`；`deletedAtMs` 已有。迁移回填 `key=name`。

**快照合并规则：**

| 本地状态 | 服务器行 | 动作 |
|---|---|---|
| 无本地行 | 活动行 | 插入 |
| 无本地行 | 墓碑 | 忽略（不需要保存墓碑） |
| 有本地行、无 pending | revision > 本地 | 整体替换字段，更新 revision |
| 有本地行、无 pending | revision == 本地 | 无操作 |
| 有本地行、无 pending | revision < 本地 | 忽略（旧快照） |
| 有本地行、pending | revision == baseRevision | 更新 base 中未被 patch 覆盖的字段，保留 patch |
| 有本地行、pending | revision > baseRevision | 更新 base，保留 patch；下一轮 push 由服务端合并/裁决 |
| 有本地行、pending | 墓碑 | 丢弃 pending，应用墓碑，重映射本地交易/预算，提示 |
| 有本地行、revision > 0 | 服务器快照缺失 | 保留并告警（有墓碑时不应发生；可能是库回滚，按身份守卫处理） |
| 有本地行、pending create、revision 0 | 服务器快照缺失 | 保留 pending |

**应用原子性：**

- 分类目录整体在内存合并 → 一次 `saveRaw`（`SharedPreferences.commit()`）→ 成功后替换 `_categories`。提交失败则保持旧状态，不记录 head，下一轮重试。
- 标签目录在 Room 事务内合并；不标脏任何交易。分类墓碑引发的本地交易/预算重映射同样**不标脏**（服务端已做权威重映射），避免回声；本地未同步的交易本来就在 dirty 集合里，会各自上传并由服务端按晚到写入重映射。
- 若目录拉取失败、交易拉取仍继续：遇到未知分类 → 插入占位定义（`id=key`、`name=category_name ?: key`、默认图标/颜色、`serverRevision=0`、`pending=null`），后续快照补全；遇到未知标签 → 按 `tag_refs.key` 插入占位，后续快照补全。占位分类可用于记账（key 是有效的），但在目录快照确认前不出现在「分类管理」的编辑/删除入口，避免把服务器内置分类误当自定义改名。

### 4.6 同步顺序与能力协商

`BidirectionalSyncClient.run()` 新顺序：

```
1. verifyServerIdentity()                      // 不变
2. catalogPull()                               // 新；失败只记状态，不中断
3. catalogPush()                               // 新；失败只记状态
4. pull() 交易                                 // 不变
5. push() 交易                                 // 不变
6. pull() 交易                                 // 不变
7. syncSubscriptions()                         // 不变
```

- 目录先拉后推：本地 pending 能拿到最新 base revision，减少冲突；推送结果直接确认 revision，无需马上再拉。
- 目录失败不阻塞第 4-7 步；`last_result` 与新增的 `catalog_sync_status` 分开写。
- 能力协商：`/changes` 响应增加可选 `capabilities: ["catalog_v1"]`（旧客户端忽略）。新客户端有该标记则直接调用；没有则试一次 `/catalog`，404/405 后缓存「该 server_id 不支持目录同步」，服务器身份变化或 App 升级后重试。
- 本版不新增 URL 版本号；`protocol: 1` 在 body 里，后续可加 `protocol: 2`。

### 4.7 交易载荷的兼容扩展

只加可选字段，旧服务端忽略、旧客户端忽略：

| 字段 | 方向 | 含义 | 缺席语义 |
|---|---|---|---|
| `category_name` | 服务端 → 客户端 | 分类当前显示名；未知分类可省略 | 客户端用本地目录名，再退 key |
| `category_builtin` | 服务端 → 客户端 | 该 key 是否为服务器内置分类 | 客户端按自定义处理（仅占位，后续快照纠正） |
| `tag_refs` | 双向 | `[{key,name}]`；新客户端按 key 解析 | 旧行为：按 `tags` 名字解析 |
| `category_reassigned_to` | 服务端 → 客户端（push 结果） | 晚到交易撞上分类墓碑时，服务端实际落库的分类 key | 缺席 = 未发生重映射 |
| `dropped_tags` | 服务端 → 客户端（push 结果） | 隐式打标签撞上标签墓碑时被丢弃的名字列表 | 缺席 = 无丢弃 |

- 客户端 → 服务端仍发 `tags: ["名字"]`，保证旧服务端可用；新服务端优先 `tag_refs`。
- `category` 字段不变，始终是 key。
- `category_parent_id` 保留给旧服务端；新服务端支持目录后，新客户端可不再逐笔发送（减少无谓 revision），但**本版建议继续发送**，直到目录协议稳定一轮。
- mutation hash：新字段只在出现时参与哈希，缺席时与旧公式完全一致（沿用 `sync_v2.mutation_hash` 的 `model_fields_set` 规则，`sync_v2.py:329-342`）。

### 4.8 幂等与重复同步

- 同一 `mutation_id` + 同 payload → `replayed`，返回原 revision。
- 同一 `mutation_id` + 不同 payload → 409。
- 快照重复应用 → revision 不变，无写入。
- 目录应用不标脏交易；只有本地用户操作才产生 pending。
- 每轮同步结束后 `pendingCount == 0` 且 `catalog_revision` 不变，则下一轮不应产生任何目录写入（测试断言）。

---

## 5. 冲突裁决

### 5.1 权威与全序

- **服务端是唯一串行化点。** 每个 operation 在 `BEGIN IMMEDIATE` 内读取当前 revision 并决定接受/合并/拒绝。
- **全序 = 服务端接受顺序。** 不用客户端 `updated_at_ms`、不用设备时钟、不用「谁先改」。理由：离线设备的时间不可信；用时间戳会让时钟超前的设备永远赢。
- **每行 revision 是唯一版本号。** 客户端只应用 `revision > serverRevision` 的行；push 带 `base_revision`，不等即进入三方合并。
- **同一字段两端都改 → 服务端当前值胜。** 客户端收到 `conflict` + `current`，采用服务端字段，保留自己未冲突的字段，并显示一次非阻塞提示（同步状态页 + 分类管理页角标）。
- **用户要坚持自己的改名**：看到提示后再次改名即可；第二次会以新的 base revision 接受。这样「服务端胜」不会让用户永久失去操作能力。

### 5.2 字段级三方合并

对 `upsert`：

1. 若 `base_revision == current_revision`：直接应用 `patch`。
2. 否则逐字段比较 `base` / `current` / `patch`：
   - 只有客户端改了 → 取客户端；
   - 只有服务端改了 → 取服务端；
   - 两端都改且值不同 → 取服务端，记入 `conflicts`；
   - 两端都改且值相同 → 取该值，不算冲突。
3. `hidden`、`parent_key` 同样参与合并。
4. 删除不是字段：只要 operation 是 delete，且没有活动子分类，就按删除处理；另一端对展示字段的修改被丢弃。删除方本身不需要字段冲突提示；另一端下次拉取看到墓碑时提示「分类已被删除」。

### 5.3 场景裁决表

| 场景 | 前置 | 裁决 | 两端最终状态 |
|---|---|---|---|
| 两端并发改名（X→A / X→B） | 同一 key，base revision 相同 | 先接受者胜；后到者返回 `conflict(name)` + `current` | 都显示先接受的名字；后到者提示「你的改名未应用」 |
| 两端改名到同一名字 | 同上 | 第二次幂等，无冲突 | 同名 |
| 改名 vs 改图标/颜色/父级 | 不同字段 | 三方合并 | 两类修改都生效 |
| 改名 vs 隐藏 | 不同字段 | 合并 | 新名 + 隐藏 |
| 两端同时隐藏/恢复 | 同字段 | 服务端胜 | 以服务端为准 + 提示 |
| 两端离线建同名分类 | 两个 key 相同、revision 0 | 先到者插入；后到者 `exists`，采用先到者定义 | 一个分类；两端交易都归它 |
| 删除 vs 另一端正在用（交易晚到） | 墓碑 revision 已存在 | 删除胜；晚到交易 `category` 重映射到 `deleted_reassign_to` | 交易归 OTHER；目录墓碑；无复活 |
| 删除 vs 另一端改名 | 删除不是字段冲突 | 删除胜 | 墓碑；改名丢弃并提示 |
| 删除 vs 另一端删除（不同 reassign） | 两次 delete | 先接受者胜 | 都归先接受的目标；后到者收到 `current.reassign_to` |
| 父分类删除 vs 子分类存在/新建 | 活动子分类 | 有活动子 → `blocked`，不删；晚到的子分类若父已墓碑 → 提升为一级（`parent_key=null`） | 父保留并提示；或子变一级 |
| 标签删除 vs 另一端打标签 | 标签墓碑 | 删除胜；晚到 attach 丢弃，返回 `dropped_tags` | 交易保存但无该标签；客户端提示 |
| 标签改名 vs 旧名打标签 | 旧名在 `tag_aliases` | 新客户端按 key 解析；旧客户端按别名解析 | 链接到同一标签 |
| 标签改名 vs 新建同名标签 | 旧名是活动标签的别名 | 显式 create/rename 拒绝（歧义） | 用户需换名或先删旧标签 |
| 迁移遇到歧义/重复 | 历史数据 | 不自动合并 | 数据不动，报告可见，手动 merge |

### 5.4 收敛性说明（为什么最终一致）

1. 服务端对每个被接受的行维护单调 revision；快照包含墓碑；客户端只接受更高 revision。
2. 客户端 pending 不会被拉取覆盖，只会在 push 结果里被确认、合并或收缩；push 是幂等的。
3. 墓碑是终态，隐式写入不会产生更高 revision 的活跃行；显式 create 才会产生新的活跃 revision。
4. 因此任意有限次「pull → push → pull」后，所有目录同步开启且没有 `blocked` 待办（如父分类删除被子分类挡住）的客户端状态等于服务端行状态；再次同步无写入（revision 不变、pending 为空）。
5. `blocked` 不是发散：它是显式的「等待用户处理」状态，分类仍保持服务端状态，状态页可见；处理完子分类后重试即收敛。
6. 不满足收敛的只有两种情况，均在设计上排除：
   - 旧客户端不拉目录（只收敛交易，不收敛目录元数据）；
   - 目录 push 永久失败（状态页可见，pending 保留，不影响交易）。

---

## 6. 老客户端兼容

### 6.1 版本矩阵

| 客户端 | 能力 | 对目录同步的行为 |
|---|---|---|
| ≤1.49.3 | 无标签、无层级、无目录协议 | 不调用 `/catalog`；交易载荷里的新字段被忽略；push 只带 `category`/`tags` 旧字段 |
| 1.49.4（当前 HEAD） | 有标签/层级/`category_parent_id`，无目录协议 | 同上；改名仍会改写交易行（这是它自身的旧行为） |
| 1.50+（本方案） | 目录拉/推、墓碑、`category_name`、`tag_refs` | 正常参与；对旧服务端 404 降级 |

### 6.2 旧客户端上传

- **旧客户端新建分类**：只体现在交易 `category` 字符串上。服务端 `ensure_category` 在首次接纳时**补出 key**：以规范化名称为 `id` 插入 `created_by='transaction'`、revision=1 的行；下一轮新客户端快照就能看到它（默认图标/颜色）。这就是「老数据被接纳并补 key」的具体路径。
- **旧客户端改名**：它会把交易行改写成新名字并上传。服务端看到的是「新 key 的交易」，会创建第二条定义；旧定义可能变成零交易。服务端**无法可靠区分**这是改名还是用户有意拆分。处理：
  - 不自动删除/合并旧定义；
  - 诊断报告「疑似旧版改名产生的重复分类」；
  - 提供显式 `merge_category(source,target,confirm=true)`（见 §7.5）。
- **旧客户端编辑自定义分类的交易**：`TransactionCategory.valueOf` 失败 → 保存为 `OTHER`。这是旧版固有限制，服务端无法安全纠正（用户也可能真的改成「其他」）。处理：发布说明提示所有设备升级；新客户端永不这样做；诊断可选地记录「同一设备短时间内把多笔自定义分类改成 OTHER」的异常模式，只报告不自动回滚。
- **旧客户端打标签**：按名字；服务端先查活动名、再查 `tag_aliases`，能跟随改名。若名字完全未知 → 创建新标签（`created_by='transaction'`）；若名字命中**墓碑** → 按删除胜处理，丢弃该标签并在 push 结果里返回 `dropped_tags`（旧客户端忽略该字段，下次 pull 会看到标签已移除）。
  - 已知代价：≤1.49.4 无法重新启用「已被其他设备删除」的标签；升级后可通过标签管理重新创建。这是删除胜语义的必然结果，写进发布说明。

### 6.3 旧客户端下载

- `changes()` 继续返回 `category`（key）、`tags`（名字）、`category_parent_id`；新字段是额外的，旧客户端忽略。
- 旧客户端不会调用 `/catalog`，所以：
  - 新建分类在旧设备上表现为「交易里出现的裸字符串」，列表能看到，选择器没有，编辑会变 OTHER；
  - 改名后旧设备显示旧 key（旧名）；
  - 删除后旧设备如果还有本地交易引用旧 key，拉取会收到重映射后的交易；本地目录里的旧分类仍在，直到升级后的 reconciler 清理。
- 这些是**降级但不破坏**：金额、时间、归属不丢。

### 6.4 新客户端连旧服务端

- `/catalog` 返回 404/405 → 关闭目录同步，缓存 `catalog_supported=false`。
- 交易同步继续用旧字段；分类与标签的改名/删除不可用（UI 禁用并说明「服务器版本不支持分类目录同步」），避免本地产生无法上传的 pending 永久堆积，也避免旧服务端按名字新建出重复标签。
- 本地仍可新建分类、改图标/颜色（只影响本机）；升级服务器后，reconciler 把本地定义作为 create 推上去（revision 0）。冲突按 §5 处理。

### 6.5 无法修复的旧行为（明确写进发布说明）

1. ≤1.49.4 编辑自定义分类会写回 `OTHER`。
2. ≤1.49.4 改名会改写交易行，可能造成服务端重复分类。
3. ≤1.49.4 看不到新分类的图标/颜色/层级（只能看到裸字符串）。
4. ≤1.49.4 不会隐藏服务器隐藏的分类。
5. ≤1.49.4 看不到标签颜色与「从未被交易用过」的新标签（标签只在交易载荷里出现）。

---

## 7. 迁移

### 7.1 原则

- **不要求重装**：Android 用 Room migration + 启动后 reconciler；服务端在现有初始化事务内。
- **不删除、不重写金额/时间**：只增列/增表；交易行只在「可证明的标签名归一化」时改写。
- **可回滚**：服务端迁移失败整体回滚；Android migration 失败保留旧库；reconciler 失败不写任何东西。
- **幂等**：用 `ledger_settings` / prefs 版本标记；重复执行无副作用。
- **歧义只报告**：重复 fold、标签名与自定义分类冲突等，不自动合并。

### 7.2 服务端在线迁移

在 `_initialize_database` 的初始化事务内、`sync_v2.schema` 之后、`db.commit()` 之前执行（`app.py:150-160`；归一化依赖 journal 触发器已安装），顺序：

1. **加列**：`categories.name_fold/created_by/revision/deleted_reassign_to`；`tags.key/name_fold/revision/created_by`；`tag_aliases` 表。
2. **回填**：`revision=1`（0 值）；`name_fold` 逐行计算；`tags.key=name`；`created_by`：内置 seed=`builtin`，已有自定义=`unknown`（不猜）。**已有 `categories.id` / `tags.key` 一律不重写**：历史 id 即使不满足新的规范化规则（例如内部双空格），也保留原样并继续是合法 key；查重走 `name_fold`，新旧写法仍会被识别为同名，进报告或走手动合并，而不是产生第二个分类。
3. **可证明的归一化**：见 §7.4 的映射表。只对「没有同名活动自定义分类」的行执行；改 `transactions/splits/merchant_rules` 的 `category`。`category` 本身在 `sync_journal_update` 的触发列里，UPDATE 会自动写 journal，设备下一轮 pull 即可见——**所以这一步必须排在 `sync_v2.schema(db)` 之后**（`app.py:150-151`），否则触发器尚未安装，归一化不会传播。**归一化必须先于下一步的「补定义」执行**：否则 `餐饮`、`学习` 这类内置标签会先被补成自定义定义，「没有同名活动自定义分类」的条件就永远不成立，迁移反而把标签固化成了自定义分类。
4. **补定义**：对 `transactions.category`、`transaction_splits.category`、`merchant_rules.category` 中出现但 `categories` 没有的 key，插入 `created_by='migration'`、`revision=1` 的行。内置 key 标 `is_builtin=1`。
   - 为了不让「历史上由交易隐式创建、没有图标/颜色」的行挡住设备的首次显式定义，合并规则把 `created_by IN ('transaction','unknown')` 且 `icon_key IS NULL AND color_argb IS NULL` 视为 implicit-like：第一次显式 catalog create 可以补全展示字段，不算冲突。标签同理：隐式标签（`created_by='transaction'`）第一次显式 create 可补 color/name，不算冲突。
5. **重复报告**：统计活动行里 `name_fold` 重复的分组、与内置标签同 fold 的自定义分类、长度 > 客户端的名称，写入 `ledger_settings['catalog_migration_report_v1']`（JSON）。不修改这些行。
6. **时钟**：`catalog_revision = MAX(categories.revision, tags.revision)` 或 1。
7. **标记**：`ledger_settings['catalog_identity_v1']='1'`。重复启动检查该标记 + 列存在，直接跳过。

失败：整个 `_initialize_database` 事务回滚，数据库字节不变；服务端启动报可读错误。不会出现「一半迁移」。

### 7.3 Android 迁移

**Room 17 → 18（加法）：**

- `tags` 加 `key TEXT NOT NULL DEFAULT ''`、`serverRevision INTEGER NOT NULL DEFAULT 0`、`pendingSync INTEGER NOT NULL DEFAULT 0`、`createdBy TEXT NOT NULL DEFAULT 'local'`。
- 回填 `key = name`；建唯一索引 `index_tags_key`（现有 name 已 NOCASE 唯一，key=name 不会冲突）。
- `transactions` **零改动**（现有 v17 的「交易表不动」原则延续）。
- `CategoryCatalog` prefs JSON 由 `decodeState` 容错读取，不需要 Room migration。

**启动后 catalog reconciler（幂等，后台 IO）：**

1. 读 prefs；对每条 custom：确保 `id` 非空、`name` 非空、`parentId` 合法；缺 `serverRevision` → 0；缺 `deletedAtMs` → null。
2. 扫 `transactions.category` 里不在目录中的字符串：
   - 内置 key → 确保内置项存在；
   - 其他 → 插入占位自定义分类（`id=name=字符串`，默认图标/颜色，`serverRevision=0`，`createdBy="migration"`）。
   - 这样「另一台设备同步过来的裸分类」首次出现在选择器里。
3. 可证明的内置标签归一化（同 §7.4），只在该名字没有活动自定义分类时做；改交易行并标脏。
4. 把 `deletedBuiltIns` 中除 OTHER/TRANSFER 外的项保留为 hidden；确保 OTHER/TRANSFER 不在集合里。
5. 一次性 `commit()` 写回；失败不写版本标记，下次启动重试。
6. 迁移报告写入诊断/设置页：adopted N、normalized M、ambiguous K、duplicate groups。

**不重装：** prefs 和 Room 都在原位升级；失败时现有 `openChecked` 守卫保留旧库并显示可读文案（`BookkeepingDatabase.kt` 现有机制）。

### 7.4 内置分类标签归一化映射（仅在无同名自定义分类时）

| 目标 key | 可归一化的名字 |
|---|---|
| FOOD | 餐饮 |
| TRANSPORT | 交通 |
| SHOPPING | 购物 |
| ENTERTAINMENT | 娱乐 |
| HOUSING | 住房 |
| UTILITIES | 水电、水电通信 |
| HEALTH | 医疗 |
| EDUCATION | 教育、学习 |
| SUBSCRIPTION | 会员订阅 |
| SALARY | 工资 |
| BONUS | 奖金 |
| INVESTMENT | 理财 |
| INSURANCE | 保险 |
| GIFT | 红包 |
| TRANSFER | 转账 |
| OTHER | 其他、其它 |

- 只匹配完整字符串（fold 后），不做子串/模糊匹配。
- **不做同义词扩展**（例如不把「水电费」「会员」「订阅」自动归一）；如果迁移报告显示真实数据里存在，再由 owner 确认后加入映射表。
- 英文标签（Food/Transport…）本版不自动归一化；如果迁移报告显示存在，再由 owner 决定是否加入映射。
- 归一化后，`accounts`/`merchant`/金额/时间不变；只改 `category` 字符串。
- 归一化到 `TRANSFER` 时，跳过出现在 `refund_links` 里的交易（保持原值并写进报告）：把退款关联交易改成转账会绕过 `delete_category` / `sync_v2.push` 已有的退款不变量。

### 7.5 重复与歧义处理

| 情况 | 处理 |
|---|---|
| 两个活动分类 `name_fold` 相同（历史遗留） | 报告分组；不合并。提供 `merge_category(source,target,confirm=true)`：把交易/splits/rules 改到 target，tombstone source（`reassign_to=target`），revision++。MCP + 设置页入口（后续 UI） |
| 自定义分类名等于内置标签 | 报告；该自定义分类仍可读；新写入禁止再用保留名。`find` 必须先按 id 精确匹配，再按 name，避免被内置项遮挡 |
| 旧版改名留下的旧/新两条定义 | 报告「疑似重复」；用 `merge_category` 手动合并 |
| 标签名与另一个标签的别名冲突 | 显式 create/rename 拒绝；报告 |
| 分类名 > 20 字符（Android 限制） | 目录可读可显示；编辑时要求缩短；不自动截断 |
| 服务端 `SUBSCRIPTION` 在 Android 不存在 | 作为 builtin 目录行显示；建议后续加进 Android 内置枚举（见 §13） |

### 7.6 回滚与「不重装」

- 服务端：迁移在一个事务内；失败回滚。成功后旧服务端二进制仍能打开数据库（新列/新表对显式列查询透明），可作为回滚路径。
- Android：Room migration 失败保留旧库；旧 APK 无法打开新版本 Room（Android 固有限制），发布说明写明「不要降级安装」。目录 JSON 旧 App 可读。
- 备份：迁移前建议用户在设置里导出一次全量备份；迁移本身不改 `transactions.id`，旧备份仍可恢复。
- 不需要清除应用数据，不需要重新配对设备。

---

## 8. 失败与用户可见状态

| 失败 | 用户看到 | 系统状态 | 恢复 |
|---|---|---|---|
| 目录拉取网络失败 | 「分类目录暂未同步，将自动重试」 | 目录保持上一次状态；交易同步继续 | 下一轮 |
| 目录端点 404/405（旧服务端） | 「当前服务器不支持分类目录同步」一次性提示 | 目录同步关闭，交易正常 | 升级服务器后自动重试 |
| 目录 push 失败（5xx/超时） | 同一提示；同步状态页「N 个分类修改待上传」 | pending 保留；交易同步继续 | 下一轮 |
| push 返回 conflict | 「分类「X」的改名未应用：另一台设备已改为「Y」」 | 采用服务端字段，pending 清空 | 用户可再次改名 |
| 删除被活动子分类挡住 | 「请先移动或删除子分类」+ 子分类列表 | 墓碑 pending 保留，分类仍可见 | 用户处理后重试 |
| 分类被另一端删除，本机有交易 | 「分类已被删除，相关账单已归到「其他」」 | 本地交易/预算重映射；目录墓碑 | 无需操作 |
| 标签被另一端删除，本机正在打 | 「标签「X」已被其他设备删除」 | 该标签从这笔移除；其他交易同步移除 | 需要时重新创建 |
| 目录 prefs 写入失败 | 「分类目录保存失败，将重试」 | 内存状态不前进；pending 不丢 | 释放空间/重试 |
| 迁移有歧义 | 设置页「分类迁移报告：N 项需确认」 | 数据不动 | 手动 merge/改名 |
| 服务端迁移失败 | 启动失败，可读错误 | 数据库字节不变 | 修复后重启 |
| 交易 push 撞上已删除分类 | 交易保存成功；同步状态「分类已重新归属」 | 交易 category=reassign_to | 无需操作 |

**状态分离：** `last_result` 继续描述交易同步；新增 `catalog_sync_status`（`ok` / `retry` / `unsupported` / `conflict` / `pending`）。两者互不覆盖，避免「分类目录失败」被误读成「账单没同步」。

---

## 9. 影响面

| 模块 | 文件（主要） | 改动 | 兼容策略 | 用户可见变化 |
|---|---|---|---|---|
| Android 分类目录 | `data/category/CategoryCatalog.kt` | key 不可变；新增 revision/pending/墓碑；JSON v2；`find` 先 id 后 name | 旧 JSON 容错；旧 App 忽略新键 | 改名不再改写历史 |
| Android DB | `BookkeepingDatabase.kt`、`TagEntity.kt`、`TagDao.kt` | Room 18：标签 key/revision/pending | 加法；无 destructive fallback | 无 |
| Android 同步 | `sync/BidirectionalSyncClient.kt`、`SyncPayloadPolicy.kt`、`TransactionSyncWorker.kt` | 目录拉/推、能力协商、`category_name`/`tag_refs`、状态分离 | 旧服务端 404 降级；旧客户端忽略新字段 | 冲突/同步提示更细 |
| Android 编辑/展示 | `TransactionEditScreen/Rules.kt`、`TransactionDetailScreen.kt`、`LedgerTransactionRow.kt`、`CategoryVisuals.kt`、`CategoryColors.kt`、`SyncStatusModel.kt` | 分类选择/校验/显示改为目录优先 | 内置枚举仍作 fallback | 自定义分类可正常编辑 |
| Android 导入/截图 | `BillImport*`、`CaptureReview*`、`ScreenshotImportActivity.kt` | 映射到目录 key；未知源分类给预览提示 | 旧映射保留 | 导入可选择自定义分类 |
| Android 设置/规则 | `SettingsPreferences.kt`、`MerchantRule*`、`CategoryManagerSheet.kt`、`TagManagerSheet.kt` | 商户规则/学习按 key；改名只改目录；删除走墓碑 | 旧 prefs 解析容错 | 商户规则支持自定义分类 |
| Android 备份/CSV | `FullBackupManager.kt`、`BackupTransactionRecords.kt`、`BillExport.kt` | 目录字段可选；CSV 显示名；标签列（可选） | 旧归档可恢复；旧 App 忽略新字段 | CSV 显示新名；可含标签 |
| 后端 schema | `ledger_catalog.py`、`app.py` | 新列/新表/触发器/回填/report | 加法；旧二进制可打开 | 无 |
| 后端同步 | `catalog_sync.py`（新）、`sync_v2.py` | 目录端点；push 分类解析修墓碑；`category_name`/`tag_refs` | 旧客户端不调用；mutation hash 不变 | 无（对旧客户端） |
| 后端 MCP | `mcp_service.py`、`mcp_batch.py`、`wallos_ledger.py` | revision/墓碑/别名；商户规则接受自定义 key；上下文加 tags；query 按名字解析 | 工具参数只增不改 | AI 能用 App 建的分类/标签 |
| 后端导出 | `app_csv_export.py`、`transaction_query.py` | 分类显示名 join；filter 解析 key/name | CSV 列不变 | 改名后显示新名 |
| 文档/测试 | 本文、后端单测、Android JVM 测试 | 见 §10 | — | — |

**会改变用户可见行为的点（需要 release note）：**

1. 自定义分类编辑不再变成「其他」。
2. 改名不再改写历史；旧设备显示旧名直到升级。
3. 分类（含未使用过的）会出现在所有设备上。
4. 删除分类会传播到所有设备并重分配账单。
5. 标签目录/颜色/未使用标签会同步。
6. CSV 导出使用当前显示名（而不是旧 key）。
7. 迁移可能把交易里的内置中文标签归一为枚举 key（显示不变，统计合并）。
8. 旧版改名留下的重复分类会出现在迁移报告里。

---

## 10. 验收场景

> 每个场景都按「前置状态 → 操作 → 期望」写；「两端」指设备 A/B，均安装新客户端，除非特别说明。测试要求真实 SQLite/真实 prefs，不用 mock 替代持久层。

### 10.1 两端并发改名

| 项 | 内容 |
|---|---|
| 前置 | A/B 都已同步分类 K，name=`咖啡`，revision=1；都离线 |
| 操作 | A 改名 `咖啡饮品` 并同步；B 改名 `咖啡店` 后同步 |
| 期望 | 先同步者胜；后同步者收到 `conflict(name)`，本地采用先到名并显示一次提示；两端最终同一名字、同一 revision；交易 category 始终是 K；无重复分类 |

### 10.2 离线新建后同步

| 项 | 内容 |
|---|---|
| 前置 | A/B 都离线，目录都没有 `夜宵` |
| 操作 | A 新建 `夜宵`（红、夜宵图标）并记一笔；B 新建 `夜宵`（蓝、默认图标）并记一笔；A 先同步，B 后同步 |
| 期望 | 服务端只有一条 key=`夜宵`；B 收到 `exists`，采用 A 的图标/颜色；两笔交易 category 都是 `夜宵`；统计合计正确；B 显示「同名分类已合并」提示 |

### 10.3 老客户端同步

| 项 | 内容 |
|---|---|
| 前置 | A 是新客户端；B 是 1.49.3（无标签/层级/目录）；服务端升级到新版本 |
| 操作 | A 新建分类 `咖啡` 并记一笔；B 同步；B 用自己旧目录里的自定义分类 `奶茶` 记一笔；A 同步；A 改名 `咖啡`→`咖啡饮品`；B 再同步 |
| 期望 | B 不调用 `/catalog`、不报错；B 的交易 `奶茶` 在服务端生成 `created_by=transaction` 定义；A 能看到 `奶茶`（默认图标）；B 看到 `咖啡` 的旧名（key），金额/时间/归属不变；A 改名不影响 B 的账 |

### 10.4 目录删除后历史账目归属

| 项 | 内容 |
|---|---|
| 前置 | K 有 3 笔交易（A/B 各若干）；A/B 已同步 |
| 操作 | A 删除 K，reassign_to=`OTHER`；B 在删除同步前离线新增一笔 K，然后同步 |
| 期望 | 服务端把 3 笔改成 OTHER，K 墓碑 revision++；B 的晚到交易被解析为 OTHER（返回 warning）；B 拉取后本地 K 的交易/预算全部改 OTHER；K 从两端选择器消失；无交易挂在墓碑 K 上；A 收到 reassigned 计数 |

### 10.5 父分类删除但子分类还在

| 项 | 内容 |
|---|---|
| 前置 | P 下有子 C；A/B 已同步 |
| 操作 | A 删除 P；B 离线把新分类 D 挂到 P 下并同步；A 处理 |
| 期望 | A 删除返回 `blocked` + 子列表（C、D），P 不删；A 先把 C/D 移走或删除后重试成功；若 D 在 P 墓碑后才到，D 的 `parent_key` 变 null（一级），返回提示；无三级层级、无悬挂 parent |

### 10.6 标签删除 vs 正在打标签

| 项 | 内容 |
|---|---|
| 前置 | 标签 T 在 A/B 都存在；T 挂在 2 笔交易上 |
| 操作 | A 删除 T；B 离线给一笔交易加 T 并同步 |
| 期望 | 服务端 T 墓碑、所有链接删除；B 的晚到 attach 被丢弃，返回 `dropped_tags:["T"]`；B 提示「标签已被删除」；T 从两端列表消失；交易金额/分类不变 |

### 10.7 标签改名 + 旧名写入

| 项 | 内容 |
|---|---|
| 前置 | 标签 T（key=`旅行`）在 A/B/服务端存在 |
| 操作 | A 改名 `旅行`→`出差` 并同步；B（离线，尚未拉目录）用旧名 `旅行` 给一笔交易打标签并同步 |
| 期望 | 服务端通过 `tag_aliases` 解析到同一 tag；交易链接到改名后的标签；B 拉取后显示 `出差`；不产生第二个 `旅行` 标签 |

### 10.8 迁移：枚举名 + 中文标签 + 未知字符串 + 重复

| 项 | 内容 |
|---|---|
| 前置 | 旧库交易里有 `FOOD`、`餐饮`、`咖啡`（无定义）、`奶茶`（有自定义定义）；有两条 fold 相同的自定义分类（历史遗留） |
| 操作 | 服务端启动迁移；Android 首次启动 reconciler |
| 期望 | `餐饮`→`FOOD`（仅当无同名自定义）；`咖啡` 补成自定义定义；`奶茶` 保留；重复组只进报告不合并；金额/时间/笔数不变；分类合计只按预期合并；迁移二次执行无变化 |

### 10.9 迁移失败回滚

| 项 | 内容 |
|---|---|
| 前置 | 复制一份真实旧库；注入一条会失败的迁移语句（或只读文件） |
| 操作 | 启动服务端 / 打开 Android |
| 期望 | 服务端整个事务回滚，库文件字节不变，报可读错误；Android 保留旧库，`openChecked` 显示可读文案，不清数据；移除注入后重跑成功且幂等 |

### 10.10 同步半途失败 / 重试幂等

| 项 | 内容 |
|---|---|
| 前置 | A 有 5 条 pending 分类修改 |
| 操作 | 在第 3 条 push 后断网/返回 500；恢复后重试；重复发送同一批 mutation_id |
| 期望 | 已应用的 2 条不会重复 bump revision；重放返回 `replayed` 与原 revision；剩余 3 条继续；最终全部 applied；交易同步不受影响；无重复行、无 revision 跳变 |

### 10.11 备份恢复（旧/新归档）

| 项 | 内容 |
|---|---|
| 前置 | 旧归档（无 tags.json、categories.json 无 revision）；新归档（含 tags.json、categories.json v2） |
| 操作 | 分别恢复到空库和有目录的库 |
| 期望 | 旧归档照常恢复，不覆盖服务器已有目录；新归档保留 icon/color/parent/tag 链接；恢复后第一轮同步按 revision 合并，不把旧备份强推回服务器；交易 id/金额不变 |

### 10.12 三客户端交错收敛

| 项 | 内容 |
|---|---|
| 前置 | A/B/C 同一账本，目录同步开启 |
| 操作 | 用测试 harness 枚举交错：A 建 X → B 建 X → C 改名 X → A 删除 X → B 晚到写 X → C 拉取；每步后各端 pull/push |
| 期望 | 所有端最终状态一致；无复活；无重复 key；每端 `pending` 为空；重复跑同一交错无新 revision |

### 10.13 统计 / 预算不变量

| 项 | 内容 |
|---|---|
| 前置 | 迁移前记录按分类、按月的金额合计与预算映射 |
| 操作 | 迁移 + 改名 + 删除重分配 |
| 期望 | 只有「预期的标签归一化/删除重分配」改变归属；总金额、笔数、时间范围不变；预算跟随 key 重映射，不丢不重复；MCP `spending_summary` 与 App 统计一致 |

### 10.14 旧客户端改名造成重复分类

| 项 | 内容 |
|---|---|
| 前置 | 旧客户端把 `咖啡` 改名为 `咖啡饮品`，服务端有两条定义 |
| 操作 | 升级后运行诊断；调用 `merge_category("咖啡","咖啡饮品",confirm=true)` |
| 期望 | 交易/splits/rules 全部归到 `咖啡饮品`；`咖啡` 墓碑 `reassign_to=咖啡饮品`；两端目录只剩一条；统计不变；重复执行无副作用 |

---

## 11. 分期与验证门槛

> 原则：每期都能独立上线、独立回滚；目录同步用 feature flag（本地开关 + 服务端能力）控制，默认值由 owner 决定。

### 第 1 期：服务端目录通道 + 身份加固（只读 + 写安全）

**范围：**

- 新列/新表/触发器/回填/迁移报告；`tag_aliases`。
- `GET /api/v2/sync/catalog` 快照。
- `POST /api/v2/sync/catalog/push`（可以先只接受 create/update，不接 delete）。
- 修 `sync_v2.push` 的分类解析：已有行也走墓碑感知的 `resolve_sync_category`；墓碑 key 改归属。
- 修标签隐式复活：`set_transaction_tags` 不再复活墓碑；`create_tag` 才复活。
- `/changes` 加 `capabilities`。
- 不碰 Android。

**验证门槛：**

- 后端全量单测通过；新增快照/回填/墓碑/重放/旧载荷哈希测试。
- 用真实旧库副本跑迁移：笔数、金额、时间、分类合计（除预期归一化）不变；二次执行幂等；注入失败整体回滚。
- 1.49.3 / 1.49.4 客户端的现有同步用例全部通过；旧 mutation hash 字节不变。
- 旧服务端二进制能打开迁移后的库（回滚验证）。

**风险：** 低。**回滚：** 回退镜像；加法 schema 无害。

### 第 2 期：Android 目录拉取 + 推送（create/update/hide/parent/delete 基本路径）

**范围：**

- Room 18；CategoryCatalog prefs v2；Tag key/revision。
- 目录快照拉取、合并、占位分类、启动 reconciler。
- 本地 create/rename/icon/color/parent/hide/delete 产生 pending 并 push。
- 改名改为**只改目录 name**，不再重写交易行/预算。
- 删除必须同时做，不能留到下一期：一旦开了目录拉取，本地只删定义不推墓碑，下一轮快照会把分类拉回来。本期实现「本地墓碑 + delete push + 服务端重分配 + 客户端应用墓碑」的基本路径。
- 交易载荷 `category_name`、`tag_refs`；目录失败不阻塞交易。

**验证门槛：**

- 场景 10.1、10.2、10.3、10.10、10.11（新归档部分）通过。
- 基本删除路径：A 删除无子分类的 K，B 拉取后 K 消失、交易归 OTHER；重复删除幂等；再同步无新 revision。
- 改名后交易行 `category` 不变；统计/预算不变。
- 旧服务端 404 降级路径通过；旧客户端下载不报错。
- 两轮同步后无新 revision（无回声）。
- Android JVM 测试 + instrumentation（真实 Room）。

**风险：** 中高。**回滚：** 在**尚未发生过删除同步**时可以关闭 feature flag；一旦有设备推送过 delete，关闭 flag 会让本地旧行为（直接删除定义）与服务端墓碑分叉，此时只能代码回滚，不能靠开关回滚。改名是 metadata-only，关闭开关后只影响本机、不改写历史，属于安全方向。

### 第 3 期：删除/墓碑的边界语义

**范围：**

- 父分类删除被活动子分类挡住（`blocked`）与晚到子分类提升为一级。
- 晚到交易写墓碑 key 的重映射与告警。
- 标签删除/`dropped_tags`；`tag_aliases` 解析；标签墓碑不被隐式复活。
- `merge_category` 工具与重复分类报告入口。
- 预算/商户规则在墓碑应用时的清理与重映射。

**验证门槛：**

- 场景 10.4、10.5、10.6、10.7、10.12、10.14 通过。
- 三客户端交错测试无复活、无悬挂引用。
- 删除后再次同步无新 revision；重复删除幂等；`blocked` 处理后收敛。

**风险：** 中。**回滚：** 关闭删除传播 flag 只对尚未删除的数据安全；已产生的墓碑保留，不会复活（这是设计目标）。

### 第 4 期：全部枚举读/写点切目录

**范围：**

- 编辑页/详情页/列表/统计/预算/商户规则/导入/截图/备份恢复全部改为目录优先。
- `TransactionEditRules.categoryError` 接受目录 key；编辑页选中项是 `CategoryDefinition.id`。
- 服务端 MCP `rule_add`、`transaction_query` 的 category 过滤接受 key/name；CSV 显示名 join；`get_bookkeeping_context` 加 tags。
- `SUBSCRIPTION`：建议加入 Android 内置枚举（或按 unknown builtin 处理），修掉「订阅交易显示裸字符串/编辑变 OTHER」。
- CI 守卫：新增 `TransactionCategory.valueOf` 必须命中 allowlist（只允许内置预设/迁移），否则失败。

**验证门槛：**

- 每个写路径都能选/保存自定义分类：编辑、导入、截图、商户规则、备份恢复。
- 场景 10.13 通过；MCP 与 App 对同一分类的读写一致。
- 旧客户端仍能读新载荷；新旧混合矩阵通过。
- 全仓 `valueOf` 只剩 allowlist。

**风险：** 中。**回滚：** 按文件回退；目录数据不受影响。

### 第 5 期：下线枚举假设

**范围：**

- `TransactionCategory` 只保留「内置预设元数据」职责（图标/颜色/默认标签），不再是合法性判据。
- 删除/替换所有枚举解析点；`CategoryCatalog` 成为唯一分类来源。
- 文档/开发者指南更新；CI 守卫固化。

**验证门槛：**

- grep/CI 无新增枚举解析；全量回归；真实设备验收。
- 统计、MCP、CSV、备份、同步全绿。

**风险：** 低（纯收尾）。**回滚：** 代码回退。

---

## 12. 最坏情况下会破坏什么、怎么避免

1. **分类身份被改写 → 历史账目分裂，统计/预算静默错误。**
   - 避免：key 不可变；改名只改 `name`；服务端触发器/写入路径禁止 `UPDATE categories SET id=...`；迁移不合并歧义；每日/每次迁移后跑 `catalog_health`：交易里出现的 key 必须能在目录找到（或明确是墓碑）。
2. **目录拉取覆盖本地未上传的修改 → 用户刚改的名字/图标丢失。**
   - 避免：pending 优先；快照只更新 base 和未 patch 字段；pending 只在 push 结果里确认/收缩；prefs 单次原子写。
3. **删除重分配写错目标 → 账单归错分类，甚至归到「转账」。**
   - 避免：`reassign_to` 在服务端单事务内解析并校验（不能是自身、不能是隐藏、TRANSFER 要检查退款链接，沿用 `delete_category` 现有规则）；返回实际笔数；迁移前备份；`catalog_health` 检查墓碑引用。
4. **迁移把两个不同分类误合并 → 无法自动还原。**
   - 避免：只在「没有同名活动自定义分类」时归一化标签；重复 fold 只报告不合并；迁移在一个事务里，失败字节不变；迁移前建议导出全量备份；报告保留在 `ledger_settings`。
5. **旧客户端继续把自定义分类写成 OTHER → 数据丢失。**
   - 无法在服务端可靠修复；避免：发布说明 + 应用内「请升级所有设备」提示；新客户端永不这样做；诊断报告异常模式；不在服务端猜测回滚（可能覆盖用户真实修改）。
6. **标签墓碑被隐式写入复活 → 删除永远删不干净。**
   - 避免：`set_transaction_tags`/`ensure_tag` 对墓碑只解析不复活；显式 create 才复活；客户端收到 `dropped_tags` 提示。
7. **同步回声/死循环 → 每轮都产生新 revision，耗电/流量。**
   - 避免：远端应用不标脏；push 确认后清 pending；重复 mutation 幂等；两轮同步无新 revision 作为测试门禁。
8. **SharedPreferences 目录损坏/写入失败 → 分类消失。**
   - 避免：`commit()` 失败不替换内存状态；保留 `catalog_json_backup` 上一份；启动 reconciler 能从交易字符串重建最小目录；全量备份包含 `categories.json`；服务端快照可重新下发。
9. **服务端迁移失败导致服务不可用。**
   - 避免：整个 `_initialize_database` 一个事务；失败回滚并报可读错误；迁移前自动/手动快照；旧二进制可打开新库作为回滚。
10. **两端同时写同一分类，后到者覆盖先到者但用户没看到。**
    - 避免：同字段冲突返回 `conflict` + 提示；不同字段三方合并；客户端可再次操作；不做静默覆盖。

---

## 13. 待 owner / PM 决定的问题

| # | 问题 | 选项 | 建议 |
|---|---|---|---|
| 1 | 并发改名同字段冲突：服务端胜 vs 最后推送者胜 | 服务端接受顺序胜（有提示）/ 后推送者强制覆盖 | **服务端胜 + 非阻塞提示**；用户可再改一次。原因是离线时钟不可信，且静默覆盖更差 |
| 2 | 删除分类时父分类有活动子分类 | 拒绝并要求先处理（现状）/ 自动把子分类提升为一级 | **拒绝**；自动提升会让用户意外丢失层级 |
| 3 | 标签删除 vs 另一端正在打标签 | 删除胜、丢弃 attach（推荐）/ attach 复活标签 | **删除胜**；复活会让删除永远不彻底。显式 create 才复活 |
| 4 | `SUBSCRIPTION` 怎么处理 | 加进 Android 内置枚举（16 个）/ 作为 unknown builtin 只读显示 / 服务端不再自动写 | **加进 Android 内置枚举**并补图标/颜色/中英文标签；它已经由订阅关联自动产生（`integration.py:279`） |
| 5 | 分类大小写/全半角重复 | fold 后新写入禁止重复、历史只报告（推荐）/ 历史自动合并 / 完全区分大小写 | **fold 查重 + 历史只报告**；自动合并不可逆 |
| 6 | 内置分类显示名以哪端为准 | 客户端本地化（推荐）/ 服务端统一 | **客户端本地化**；否则「水电」被改成「水电通信」、英文 UI 被破坏 |
| 7 | CSV 是否加标签列 | 加（可选列）/ 不加 | **加可选列**，导入按表头识别；旧导入忽略未知列。权威数据仍在全量备份与同步 |
| 8 | 旧版改名产生的重复分类 | 只报告 + 手动 merge（推荐）/ 自动启发式合并 | **只报告**；用 `merge_category` 显式合并 |
| 9 | 分类名长度 | 统一 20 / 服务端保留 45 + 客户端兼容显示 | **服务端保留 45**（MCP/历史），Android 新输入 20；目录可显示超长项，编辑时要求缩短 |
| 10 | 目录同步 feature flag 默认值 | 首版默认开 / 默认关灰度 | 建议**默认开**（这是本版核心），但保留本地关闭开关用于问题回退 |

---

## 附录 A：只认枚举的解析/渲染点清单（本分支 HEAD）

> 「写」= 会拒绝或改变写入；「读」= 只影响展示/建议；「选择器」= 只列内置分类，间接限制写入。

| # | 位置 | 类型 | 影响 | 处理期 |
|---|---|---|---|---|
| 1 | `backup/AndroidBackupStorage.kt:179` | 写 | 备份恢复商户规则时丢弃自定义分类 | 4 |
| 2 | `backup/AndroidBackupStorage.kt:201` | 写 | 备份恢复学习计数时丢弃自定义分类 | 4 |
| 3 | `capture/screenshot/ScreenshotImportActivity.kt:574` | 读/写旁路 | 编辑保存后的学习只记内置；保存本身被 #20 拦住 | 4 |
| 4 | `data/budget/BudgetMonthPolicy.kt:20` | 读 | 预算分类列表只遍历内置 | 4 |
| 5 | `data/category/CategoryCatalog.kt:146` | 读 | 内置显示名 fallback | 5（保留） |
| 6 | `data/merchant/MerchantCategorySuggestion.kt:33` | 读 | 商户建议只认内置 | 4 |
| 7 | `data/settings/SettingsPreferences.kt:235` | 读写 prefs | 学习计数解码丢弃自定义 | 4 |
| 8 | `data/settings/SettingsPreferences.kt:279` | 读写 prefs | 商户规则解码丢弃自定义 | 4 |
| 9 | `sync/SyncStatusModel.kt:136` | 读 | 同步状态显示分类名 fallback | 4 |
| 10 | `ui/components/CategoryVisuals.kt:117` | 读 | 图标/颜色只认内置或目录 | 5（保留目录优先） |
| 11 | `ui/components/CategoryVisuals.kt:143` | 读 | 显示名 fallback | 4 |
| 12 | `ui/screen/billimport/BillImportMapping.kt:514` | 读/写 | 导入映射只产出内置 | 4 |
| 13 | `ui/screen/billimport/BillImportScreen.kt:1171` | 读 | 预览标签 | 4 |
| 14 | `ui/screen/capture/CaptureReviewMapping.kt:127` | 写旁路 | 截图默认分类回落 | 4 |
| 15 | `ui/screen/stats/CategoryColors.kt:47` | 读 | 统计颜色 | 4 |
| 16 | `ui/screen/transactions/LedgerTransactionRow.kt:300` | 读 | 列表显示回落 OTHER | 4 |
| 17 | `ui/screen/transactions/TransactionDetailScreen.kt:420` | 读 | 详情显示 | 4 |
| 18 | `ui/screen/transactions/TransactionDetailScreen.kt:462` | 写 | 编辑 sheet 初始值 null → OTHER | 4 |
| 19 | `ui/screen/transactions/TransactionDetailScreen.kt:568` | 读 | 详情显示 | 4 |
| 20 | `ui/screen/transactions/TransactionEditRules.kt:89-90` | **写（硬闸门）** | 自定义分类无法保存 | 4 |
| 21 | `ui/screen/transactions/TransactionEditScreen.kt:114-118` | **写（硬闸门）** | 自定义分类初始化为 OTHER 并写回 | 4 |
| 22 | `ui/screen/transactions/TransactionViewModel.kt:668` | 写元数据 | 学习只记内置 | 4 |
| 23 | `ui/screen/transactions/TransactionViewModel.kt:836` | 写元数据 | 学习只记内置 | 4 |
| 24 | `ui/screen/transactions/TransactionAddDialog` / `AddTransactionDialog.kt` | 读（已目录优先） | 已使用 `CategoryCatalog` | 保持 |

**只列内置分类的选择器：**

| # | 位置 | 说明 |
|---|---|---|
| 1 | `ui/screen/transactions/TransactionEditScreen.kt:312` | 编辑页分类下拉 |
| 2 | `ui/screen/settings/MerchantRuleDialog.kt:144` | 商户规则 |
| 3 | `ui/screen/settings/MerchantRulesScreen.kt:651,1013` | 商户规则列表/下拉 |
| 4 | `ui/screen/capture/CaptureReviewDialog.kt:822` | 截图复核 |
| 5 | `capture/screenshot/ScreenshotImportActivity.kt:1379` | 截图导入 |
| 6 | `ui/screen/transactions/AddTransactionDialog.kt` | 已用目录（不算缺口） |

---

## 附录 B：协议字段草案

### B.1 `GET /api/v2/sync/catalog`

```
Query: category_after? / tag_after? (string, key),
       category_limit? / tag_limit? (default 500, max 2000)
Headers: X-Device-Token
Response 200:
  protocol: int
  server_id: string
  catalog_revision: int
  generated_at_ms: int
  categories: [CategoryRow]
  tags: [TagRow]
  categories_has_more: bool
  tags_has_more: bool
Response 404/405: 旧服务端（客户端关闭目录同步）
Response 401/403: 令牌问题（与交易同步一致）
```

`CategoryRow`：`key,name,icon_key,color_argb,parent_key,builtin,hidden,deleted_at_ms,reassign_to,revision,created_by`
`TagRow`：`key,name,color_argb,deleted_at_ms,revision,created_by`

### B.2 `POST /api/v2/sync/catalog/push`

```
Body:
  protocol: 1
  operations: [Operation]  // 1..100
Operation:
  mutation_id: string
  entity: "category" | "tag"
  key: string
  action: "upsert" | "delete"
  base_revision: int
  base?: {name?,icon_key?,color_argb?,parent_key?,hidden?}
  patch?: {name?,icon_key?,color_argb?,parent_key?,hidden?}
  create?: {name,icon_key?,color_argb?,parent_key?,hidden?}
  reassign_to?: string   // delete category
Response 200:
  catalog_revision: int
  results: [Result]
Result:
  mutation_id, entity, key
  status: applied|exists|conflict|blocked|deleted|replayed
  revision: int
  current?: Row
  conflicts?: [string]
  reassigned?: {transactions:int,splits:int,rules:int}
  blocked_by?: [string]
  dropped_tags?: [string]
Response 409: mutation_id 复用但 payload 不同
Response 422: 字段/层级/保留名校验失败
```

### B.3 交易记录新增可选字段

```
category_name?: string      // 服务端 → 客户端
category_builtin?: bool     // 服务端 → 客户端
tag_refs?: [{key:string,name:string}]  // 双向
```

交易 push 的每条 result 额外可选：`category_reassigned_to?: string`、`dropped_tags?: [string]`（含义见 §4.7）。

缺席语义：`category_name` 缺席 → 客户端用本地目录名或 key；`category_builtin` 缺席 → 按自定义占位；`tag_refs` 缺席 → 按 `tags` 名字旧逻辑。

---

## 附录 C：测试与证据清单（实现期）

> 本方案未写实现代码，以下为批准后必须补齐的测试，不接受「只跑单测、没跑真实库/两端」的验收。

**后端（unittest，真实临时 SQLite）：**

- `test_catalog_snapshot_is_complete_after_migration_and_idempotent`
- `test_catalog_revision_increments_once_per_accepted_mutation`
- `test_catalog_push_replay_returns_original_revision_and_rejects_hash_mismatch`
- `test_same_field_conflict_server_wins_and_disjoint_fields_merge`
- `test_offline_same_key_create_merges_into_existing_definition`
- `test_deleted_category_late_transaction_is_reassigned_not_revived`
- `test_parent_delete_blocked_by_active_child_and_late_child_promoted`
- `test_tag_tombstone_is_not_revived_by_transaction_attach`
- `test_tag_alias_resolves_old_name_after_rename`
- `test_builtin_label_normalization_only_when_unambiguous`
- `test_migration_report_lists_duplicates_without_merging`
- `test_old_client_payload_and_mutation_hash_unchanged`
- `test_server_downgrade_can_open_migrated_database`

**Android（JVM + 真实 SQLite/prefs）：**

- `CategoryCatalogStore`: key 改名不变、pending 不被快照覆盖、墓碑合并、JSON v1↔v2 互读、commit 失败不前进
- `TagRepository`: key 回填、按 key 合并占位、rename 保持链接、delete 不复活
- `SyncPayloadPolicy`: `category_name`/`tag_refs` 缺席/空值语义
- `BidirectionalSyncClient`（fake HTTP + 真实 Room）：目录拉/推顺序、能力降级、失败隔离
- `FullBackupManager`: 旧/新归档、目录 v2、标签链接
- `TransactionEditRules`: 自定义 key 通过校验
- 三客户端交错 harness（两个 fake 客户端 + 一个 ASGI 服务端）：场景 10.12

**实机/浏览器验收（与软件测试分开记录）：**

- 两台真实设备混合版本（1.49.3 / 新版本）各跑一遍场景 10.3
- 真实服务器升级 + 真实旧库副本迁移；记录迁移前后笔数/金额/分类合计
- 全量备份导出/恢复一次，确认目录与标签

**未验证即不算通过：**

- 没有真实旧库副本的迁移测试不算通过。
- 没有两端/三端交错的同步测试不算通过。
- 没有旧客户端载荷字节对比的兼容性不算通过。
