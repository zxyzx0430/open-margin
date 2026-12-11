# 分类跨库失败可见性（改名 / 删除）

- 状态：**现状记录 + 待修清单**（本 PR 只写文档，不改代码）
- 日期：2026-12-07
- 基线：`origin/main` = `535a0ce6`（Room 18）
- 范围：分类定义跨三处存储的改名与删除；**不包含** `operation_journal` 全量事务日志（排下一批）

---

## 0. 结论摘要

分类定义分布在三处，写入顺序由调用方手工编排，没有共享事务：

| # | 存储 | 内容 | 写入方式 |
|---|---|---|---|
| 1 | Room `transactions.category` | 每笔账单归属的分类 key | `TransactionDao.reassignCategory*`（可事务） |
| 2 | `CategoryCatalog`（SharedPreferences `catalog_json` + 备份） | 分类定义、待同步改动、墓碑 | `persist()`（单次 `commit`） |
| 3 | `BudgetPreferences`（DataStore） | 每月分类预算金额 | `renameCategory` / `removeCategory` |

**核心结论：改名是安全的，删除在本机模式下存在「账已转移、分类还在 / 预算还在」的中间态。**

- 改名：`CategoryDefinition.id`（即分类 key）不可变，只改 `name`。账单行、预算、统计都指向 key，所以改名**不需要也不允许**重写 Room 或 DataStore；唯一的写入是 `CategoryCatalog` 一次 `persist()`，失败时整份状态不落盘（保留旧 JSON 与备份），UI 报错，数据一致。
- 删除：`CategoryCatalog` 与 DataStore 是两次独立写入，Room 的转移是第三次。任何一步失败都可能留下另外两步已经生效的状态，而 UI 只弹一句「操作失败」，用户无法判断账到底转没转、预算还在不在。

---

## 1. 存储与失败模式的底层事实

### 1.1 `CategoryCatalog.persist` 是原子的（单键）

`CategoryCatalog.persist()`（`android/app/src/main/java/com/qingheng/app/data/category/CategoryCatalog.kt:1371`）把整份状态编码成一个 JSON 字符串，`SharedPreferences.commit()` 成功后替换内存态；失败时返回 `false`，调用方 `Result.failure(saveFailure())`，内存与磁盘都保持旧值。

因此**分类定义本身**不会出现半份状态；问题都出在「定义」与「Room / DataStore」之间。

### 1.2 `BudgetPreferences` 的两次写入不共享事务

`BudgetPreferences.renameCategory`（`.../data/budget/BudgetPreferences.kt:62`）与 `removeCategory`（同文件 `:78`）各自是一次 `DataStore.edit`，内部对「所有存过预算的月份」循环增删。

- `renameCategory`：**先写新 key，再删旧 key**，且新 key 已有值时**不覆盖**（保留新 key 原值）。
- `removeCategory`：逐个删除旧 key。

单次 `edit` 内不会中断，但**它和 Room 的转移不是同一事务**。

### 1.3 同步目录侧的墓碑重放不是原子的

`CatalogSyncClient.applyTombstones`（`.../sync/CatalogSyncClient.kt:257`）按映射循环：先 Room（`:263` 或 `:269`），再 `budget?.renameCategory`（`:274`）。循环中没有事务包裹，`budget` 为 `null` 时（未注入预算）只改 Room。

`pull()`（`:144`）与 `push()`（`:163`、`:227`）都会调用它。调用处 `BidirectionalSyncClient.syncCatalog()`（`.../sync/BidirectionalSyncClient.kt:610`）把任何异常折成同步状态 `RETRY` + 一句「分类目录同步异常，将自动重试」，**不向用户说明已经改到哪一步**。

---

## 2. 改名：用户看到什么、失败后数据在哪

### 2.1 目录同步开启（catalogSync = true）

步骤（`CategoryManagerSheet.kt:376`）：

1. （可选）`catalog.setCategoryParent(oldId, parentId)` —— 先改层级。
2. `catalog.updateCustomCategory(oldId, name, iconKey, colorArgb)` —— 只改定义里的 `name` / 图标 / 颜色，`id` 不变。
3. 若第 2 步失败且第 1 步改过层级：`catalog.setCategoryParent(oldId, oldParentId)` 尽力回滚（`:385`）。

| 失败点 | 用户看到 | 数据状态 |
|---|---|---|
| 第 1 步失败 | 错误弹窗（`setCategoryParent` 的错误文案） | 什么都没写；一致 |
| 第 2 步失败（重名/保留名/存储失败） | 错误弹窗；层级已回滚 | 名称未变；层级回滚成功则一致。**若回滚也失败（`:385` 忽略返回值），出现「名字没改、父分类却变了」** —— 罕见，且 `persist` 失败通常意味着存储整体不可用 |
| 成功 | 列表显示新名 | 定义已更新；Room 与预算无需改；一致 |

改名不写 Room、不写 DataStore，因此**不存在「账单已改、分类没改」**。

### 2.2 目录同步关闭（本地模式）

同一条 `updateCustomCategory` 路径。历史上「改名 = 改 key」的旧逻辑已被 key 不可变模型取代（见 `docs/CATALOG_SYNC_PLAN.md`），本版改名同样只动 `name`。结论同上：安全。

### 2.3 待修

- **P2**：`CategoryManagerSheet.kt:385` 层级回滚失败被静默忽略，用户只看到改名失败，不知道层级已经变了。建议回滚失败时追加提示或读取实际层级刷新 UI。

---

## 3. 删除：用户看到什么、失败后数据在哪

删除有两条分支（`CategoryManagerSheet.kt:471-503`）。

### 3.1 目录同步开启（catalogSync = true，`:475-483`）

步骤：

1. `catalog.deleteCategory(cat.id, targetReassignId, localOnly = false)` —— 只写一个「待删除」`pending` 到 `CategoryCatalog`，分类**仍可见**；`persist` 失败则整体失败。
2. 真正转移账单发生在**后续同步**：`push()` 把删除推给服务器 → 服务器确认墓碑 → `applyTombstones(..., dirty = false)` 依次改 Room（`:269`）和预算（`:274`）。

| 失败点 | 用户看到 | 数据状态 |
|---|---|---|
| 第 1 步 `persist` 失败 | 「分类目录保存失败，将重试」 | 什么都没写；一致 |
| 本地待删除已写入，但推送/拉取失败 | 删除对话框关闭；分类仍在列表（待同步），同步状态页显示 RETRY | 定义：待删除；Room：仍指向旧 key（合法，定义还在）；预算：仍在旧 key。一致，可重试 |
| 服务器确认后 `applyTombstones` 中 Room 成功、`budget.renameCategory` 抛异常 | **同步状态页只显示「分类目录同步异常，将自动重试」** | **账单已转到新 key，预算仍留在旧 key** —— 用户看到「删除失败」类提示，但账其实已经转移。下一轮同步会重放同一映射（幂等），预算最终会跟上；但中间态对用户不可见 |

### 3.2 目录同步关闭（本地模式，`:485-493`）

步骤，依次：

1. `reassignCategory(cat.id, targetReassignId)` —— `TransactionRepository.reassignCategory`（`.../data/repository/TransactionRepository.kt:174`）在**一个 Room 事务**里把该分类的账单改到目标分类，并在提交后 `requestSyncForTransactions` 入队。
2. `catalog.deleteCategory(cat.id)` —— 从 `CategoryCatalog` 移除定义（`localOnly = true`，`:712`）。
3. `runCatching { budgetPreferences.removeCategory(cat.id) }` —— 删预算，**失败被完全吞掉**（`:492`）。

| 失败点 | 用户看到 | 数据状态 |
|---|---|---|
| 第 1 步失败 | 「操作失败」+ `e.message ?: "Failed to move transactions"` | 什么都没写；一致 |
| 第 1 步成功、第 2 步 `persist` 失败 | 「分类目录保存失败，将重试」 | **账单已全部转移到目标分类，但旧分类定义还在**。用户重试删除会再次转移（此时已无账单，`reassignCategory` 返回 0）再删定义 —— 最终一致，但提示语只说「保存失败」，没说明账已经转走 |
| 第 2 步成功、第 3 步 `removeCategory` 失败 | **删除成功，无任何提示** | **分类与账单都删/转移了，该分类的历史预算仍留在 DataStore**。用户再也看不到这个分类，但预算数据仍存在；若日后新建同名分类，`BudgetPreferences.renameCategory` 的「新 key 已存在则不覆盖」语义不会自动清理，旧预算可能被误读 |

### 3.3 关键问题（本 PR 明确标记为待修，不改代码）

- **P0 — 本地删除的「账已转、分类还在」被一句「保存失败」掩盖。** `CategoryManagerSheet.kt:499` 把所有异常折成同一句文案。第 1 步已提交时，用户以为「删除没生效、账单没动」，实际上账单已经转移。需要区分「转移失败（未改任何数据）」与「转移成功但定义删除失败（需重试删除）」。
- **P1 — 预算删除失败被 `runCatching` 静默吞掉。** `CategoryManagerSheet.kt:492`。分类删除成功但预算残留，用户无感知。至少应记录诊断，并在同步状态页/设置页提示「有 N 个已删除分类仍残留预算」。
- **P1 — 同步模式下 `applyTombstones` 的部分失败对用户不可见。** `CatalogSyncClient.kt:257-275` 的 Room 与预算两步没有共享事务，失败只写 `RETRY` 状态。应至少把「Room 已改、预算未改」这一具体步骤写进同步状态 notice。
- **P2 — 删除对话框标题「删除失败」与实际部分成功不符。** 语义层面：部分成功时应显示「账单已转移，分类未删除」之类的可操作提示。

---

## 4. 三库一致性模型（当前实际保证）

| 操作 | 定义↔Room | 定义↔预算 | Room↔预算 | 失败可见性 |
|---|---|---|---|---|
| 改名 | 无需同步（key 不变） | 无需同步（key 不变） | 无需同步 | 好（单次 `persist`） |
| 删除·同步模式 | 由服务器墓碑驱动，幂等重放 | 由同一墓碑驱动 | **不同步**，可能短暂不一致 | **差**（只显示 RETRY） |
| 删除·本地模式 | 调用方按「先 Room、后定义」顺序 | 最后单独删 | **不同步**，预算删除失败被吞 | **差**（统一文案） |

**没有任何一处把三库写入放进同一个原子边界。** Room 内部可以事务化，但 SharedPreferences 与 DataStore 不能与 Room 共享事务。因此正确的目标不是「三库原子」，而是：

1. 每一步失败都能被单独识别并**如实**告知用户当前处于哪一步；
2. 重放幂等（当前墓碑重放已幂等，`reassignCategorySilently` 与 `renameCategory` 均可重复执行）；
3. 残留状态可查询、可修复（需要 `operation_journal`，本 PR 不做）。

---

## 5. 下一步（不在本 PR 范围）

- `operation_journal`：把跨库操作写成可重放的日志条目（`planned → step1_done → step2_done → done`），启动与同步时补完未完成步骤，并把「卡在第几步」暴露到同步状态页。**需要 Room 版本升级，排下一批。**
- 删除路径的提示语按步骤区分（P0）。
- 预算残留的检测与修复入口（P1）。

本 PR 不修改 Room 版本 / schema / 迁移，不改变上述任何运行时行为；本文档只把现状与缺口固定下来，供下一批实现引用。
