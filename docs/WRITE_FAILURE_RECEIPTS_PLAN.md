# 写失败回执方案（B 路 ②）

- 任务：所有会改数据的操作，失败时必须有用户可见回执；任何操作不得留下半写状态。
- 状态：**只出方案**，本文不含实现代码；基线为 2026-12-06 的 `zxyzx0430/plan-receipts-csv-policy`。
- 相关代码：`android/app/src/main/java/com/qingheng/app/ui/`、`data/repository/`、`data/tag/`、`data/category/`、`data/budget/`、`data/settings/`、`backup/`。
- 关联方案：CSV 导入的标签写入依赖本文的 `insertWithTags`，见 `docs/CSV_OPTIONAL_COLUMNS_PLAN.md`。

## 0. 结论

1. **不采用“全局异常出口”作为主方案**。全局出口拿不到操作身份、表单状态和重试上下文，无法表达“账单已保存、标签失败”这类部分成功；它只能当兜底，不能当回执。
2. **主方案：每个用户触发的写操作返回一份 `WriteReceipt`**（`Success` / `Partial` / `Failure`），UI 等到终态回执后才关闭面板或弹“已保存”。这与仓库里已经正确的 `AddTransactionDialog`、`TagNameDialog`、`CategoryManagerSheet` 删除流程一致。
3. **半写保护分两类**：纯 Room 的多步写（新增账单+标签、编辑+标签）合并进一个 `database.withTransaction`，不需要 `operation_id`；跨存储的多步写（分类改名/删除、预算父子、整包恢复）用一张持久化 `operation_journal` 表按 `operation_id` 恢复。现存写路径里只有这四类真正需要 journal。
4. **45 处写路径逐条列出**（第 6 节），其中审计点名的 C1 六处是第 4/5/10/11/12/13 行。按 P0（账本与分类）→ P1（预算/设置/订阅）→ P2（备份恢复）分三期落地，每期可独立发版。
5. **验收底线**：任意一步注入异常，用户都能看到失败或部分成功；新增/编辑账单在标签步骤失败时，账单行必须回滚；分类改名/删除、预算父子写、整包恢复在任一步失败后不得留下悬空引用或“看似成功”的状态。

## 1. 现状与根因

### 1.1 三种写法

| 写法 | 典型位置 | 失败时用户看到什么 |
| --- | --- | --- |
| fire-and-forget：`viewModelScope.launch { repo.xxx() }` | `TransactionViewModel.kt:782-806`、`:828-840`、`:844-848`、`:891-941`；`BudgetViewModel.kt:107-129`；`SubscriptionsViewModel.kt:153-217`；`SettingsViewModel.kt:71-117` | 页面/对话框已经关闭；异常进入 `CrashCatcher` 或全局协程处理器，没有“这笔没保存”的回执 |
| 先关再写：Compose 回调里先 `editing = false` / `onDismiss()` | `TransactionDetailScreen.kt:243-246`、`:407-410`、`:471-480`、`:483-492`、`:454-467`、`:415-441`；`BudgetScreen.kt:326-385`；`SubscriptionsManageScreen.kt:489-492`；`EditSubscriptionSheet.kt:673-674` | 同上；用户以为保存成功，列表刷新后才发现没变 |
| 等成功再关（正确） | `AddTransactionDialog.kt:326-367`、`TagNameDialog.kt:62-89`、`CategoryManagerSheet.kt:442-471` 删除分支、`CategoryEditorDialog.kt:748-756` | 面板保留、显示错误、可重试 |

### 1.2 根因

- **UI 生命周期短于写入生命周期**。点击“保存”被当成终态，真正的持久化还在协程里；面板一关，失败就没有载体。
- **fire-and-forget 的异常没有业务出口**。`viewModelScope.launch` 里未捕获的异常会走 `CrashCatcher`/全局处理器（`CrashCatcher.kt`、`BookkeepingApplication.kt`），那是崩溃报告，不是“这笔账单没保存”的操作回执。
- **`runCatching` 把失败降级成日志**。审计点名的两处：
  - `CategoryManagerSheet.kt:361-369`：分类改名成功后，`reassignCategory` 与 `budgetPreferences.renameCategory` 各自 `runCatching`，失败后旧账单仍指向已不存在的旧分类 key，预算留在旧 key。
  - `CategoryManagerSheet.kt:442-471`：删除分类时 `budgetPreferences.removeCategory` 被 `runCatching` 吞掉，分类没了但预算可能还在。
- **多存储操作没有原子性**。分类目录在 SharedPreferences（`CategoryCatalog.kt:527` 用 `apply()`，本身没有失败返回值），账单在 Room，预算在 DataStore；一次改名跨三个存储，任何一步失败都没有回滚。
- **校验失败与写入失败混在一起**。`saveTransaction` 在 `:825-827` 对非法/无改动直接 `return`，界面没有任何提示；这不是写入失败，但同样属于“点了没反应”，方案要求用行内校验文案区分。

### 1.3 为什么“全局弹一个 Snackbar”不够

| 能力 | 全局异常出口 | 每操作回执 |
| --- | --- | --- |
| 知道是哪笔账单/哪个分类失败 | 否，只有堆栈 | 是，带 `WriteOperation` 与业务 id |
| 保留表单/对话框让用户重试 | 否，面板已关 | 是 |
| 表达部分成功（账单成功、标签失败） | 否 | 是，`Partial(committed, failed)` |
| 覆盖被 `runCatching` 吞掉的失败 | 否 | 是，吞的地方必须显式 `report` |
| 测试可断言 | 只能断言“弹了某个通用提示” | 可对每个操作做故障注入 |

## 2. 方案对比与推荐

| 维度 | A. 全局异常出口 | B. 每操作 `Result`/`WriteReceipt` | C. B + 全局兜底（推荐） |
| --- | --- | --- | --- |
| 接口改动 | 几乎为零 | 45 个调用点、约 18 个 ViewModel 方法改为返回回执；新增 3 个仓库方法（`insertWithTags`、`updateWithTags`、`renameCategory` 编排） | 同 B，另加 1 个 `WriteFailureBus` |
| Compose 改动 | 1 个全局 Host | 约 20 个面板/对话框：把关闭动作移到成功分支，增加错误槽与重试 | 同 B |
| 操作身份/重试/部分成功 | 不支持 | 支持 | 支持 |
| 可测试性 | 只能测处理器本身 | 每个操作可做故障注入，断言回执与数据库状态 | 同 B，另可测兜底不重复提示 |
| 漏网之鱼 | 只能接未捕获异常 | 新代码若忘记返回回执，编译期无法强制 | 兜底接住漏网的未捕获异常；`runCatching` 吞掉的仍需显式上报 |
| 主要风险 | 用户只看到通用崩溃/提示，问题被掩盖 | 改动面大，容易出现“等待回执导致按钮卡住” | 两套通道可能重复提示，需要去重规则 |

**推荐 C**：B 是契约，A 只做安全网。兜底规则：只有未被任何 `WriteReceipt` 包装的写异常才进入 `WriteFailureBus`；同一个 `operationId` 在 2 秒内只展示一次。

## 3. 回执契约

建议新增 `data/write/` 包（纯 Kotlin，可 JVM 单测）：

```kotlin
enum class WriteOperation {
    ADD_TRANSACTION, SAVE_TRANSACTION, UPDATE_TAGS, DELETE_TRANSACTION,
    SET_REVIEW_STATUS, UPDATE_EVENT_TIME, KEEP_BOTH, MERGE_DUPLICATE,
    APPLY_MERCHANT_ICON, SAVE_MERCHANT_RULE, UPDATE_CATEGORY,
    CREATE_TAG, RENAME_TAG, DELETE_TAG,
    CREATE_CATEGORY, RENAME_CATEGORY, DELETE_CATEGORY, RESTORE_CATEGORY,
    SET_MONTHLY_BUDGET, SET_CATEGORY_BUDGET, REMOVE_CATEGORY_BUDGET,
    SAVE_SUBSCRIPTION, DELETE_SUBSCRIPTION, TOGGLE_SUBSCRIPTION,
    CLEAR_MERCHANT_RULES, CATEGORIZE_OTHER, REFRESH_LEDGER_ICONS,
    RESTORE_FULL_BACKUP, RESTORE_WEBDAV_BACKUP, IMPORT_BILLS,
    // ... 与第 6 节表格一一对应
}

sealed interface WriteReceipt {
    data class Success(
        val operation: WriteOperation,
        val affected: Int = 1,
        /** 新增账单等需要回传主键的操作使用；其他操作为 null。 */
        val primaryId: Long? = null,
    ) : WriteReceipt

    /** 账单已落库、标签失败这类“主记录成功、附属步骤失败”。 */
    data class Partial(
        val operation: WriteOperation,
        val committed: List<String>,
        val failed: List<String>,
        val cause: Throwable?,
        val retry: (suspend () -> WriteReceipt)? = null,
    ) : WriteReceipt

    data class Failure(
        val operation: WriteOperation,
        val cause: Throwable?,
        val retryable: Boolean = true,
    ) : WriteReceipt
}
```

约定：

- 会改数据的 `suspend` 方法返回 `WriteReceipt`，不再向上抛业务异常；`CancellationException` 必须原样抛出（沿用 `AddTransactionDialog.kt:345-350` 的写法）。
- 仓库层不生成用户文案；ViewModel 把 `cause` 映射成中文/英文文案，便于测试。
- `retry` 只在操作幂等时提供：标签替换、历史规则重放、预算清理、分类迁移可重试；新增账单不可自动重试，必须由用户确认（避免重复插入）。
- `WriteOperation` 用穷举 `when` 做文案映射；新增操作不写文案会编译失败，这是覆盖率保险。
- 兜底：`WriteFailureBus` 接收 `CoroutineExceptionHandler` 里的未捕获异常；`runCatching` 保留的地方必须调用 `WriteFailureBus.report(operation, cause)`，禁止无声吞掉。

## 4. UI 表达规范

### 4.1 三条原则

1. **主记录成功之前不关闭承载表单的面板**。成功回执到达后才 `onDismiss`；失败保留用户输入。
2. **列表/开关类操作不关页面**。它们没有“面板”可留，失败用带“重试”的 Snackbar；列表来自 Room Flow，失败时行不变本身就是状态，不做乐观更新。
3. **部分成功必须说清楚哪一部分成功**。禁止把 `Partial` 渲染成普通成功，也禁止只说“失败”而让用户重复提交已经成功的部分。

### 4.2 按界面选择

| 界面 | 失败表现 | 重试 |
| --- | --- | --- |
| 新增/编辑账单、标签、商户规则、预算、订阅编辑、分类编辑 | 面板不关；底部按钮上方一行红色错误文案；主按钮变“重试” | 保留表单，原地重试 |
| 分类删除确认框 | 确认框不关（本次实现是关掉后弹错误框，见 6.2 第 23 行）；错误框关闭后回到分类页，可再次删除 | 重新点删除 |
| 账单列表的审核状态/删除/时间快捷操作 | Snackbar + “重试” | 按 `operationId` 重试 |
| 分类改名（已改名、旧账迁移失败） | 面板可关，但列表顶部出现一条可关闭的“未完成”条：`分类已改名，%d 笔旧账仍挂在旧分类 [重试迁移]` | 后台重试，不阻塞浏览 |
| 整包恢复 | 结果页逐步列出 ✓/✗，失败步骤可“继续恢复” | 从 journal 断点续跑 |

### 4.3 部分成功的文案

| 场景 | 文案 | 动作 |
| --- | --- | --- |
| 新增账单成功、标签失败 | `账单已保存，标签未保存` | `[重试标签]` `[完成]`；禁止再次插入账单 |
| 编辑账单成功、标签失败 | `账单已更新，标签未保存` | 同上 |
| 商户规则保存成功、历史账单更新失败 | `规则已保存，%d 笔历史账单未更新` | `[重试历史]`；规则写入幂等 |
| 分类改名成功、旧账迁移失败 | `分类已改名，%d 笔旧账仍挂在旧分类` | `[重试迁移]` |
| 分类删除成功、预算清理失败 | `分类已删除，预算清理未完成` | `[重试清理]` |
| 预算父分类保存成功、子分类清理失败 | `预算已保存，子分类旧预算未清理` | `[重试清理]`（建议直接改成一次 `DataStore.edit`，见 5.3） |
| 整包恢复部分完成 | `已恢复：账单/标签/预算；失败：订阅/分类` | `[继续恢复]` `[查看详情]` |

### 4.4 校验失败不是写入失败

`saveTransaction` 当前的非法/无改动 `return` 要改成行内校验：金额、时间、分类的 `TransactionEditRules.errorsOf` 结果直接显示在对应字段下；“没有改动”时保存按钮置灰或提示“没有需要保存的改动”，不再静默返回。

### 4.5 防重复提交

- 每个面板维护 `saving: Boolean`；回执到达前主按钮禁用并显示“保存中…”。
- 新增账单的重试只允许“重试标签”，不允许重新调用 `addTransactionWithKey`。
- Snackbar 的“重试”在点击后立即禁用，直到新回执到达。

## 5. 半写保护

### 5.1 现有写路径的原子性盘点

| 操作 | 现状 | 是否原子 |
| --- | --- | --- |
| `repository.insert` / `update` / `delete` 单行 | 单条 DAO 语句 | 是 |
| `TagRepository.setTags` | `database.withTransaction`（`TagRepository.kt:187-198`） | 是 |
| `mergeDuplicate` | `dao.importBatch`（Room `@Transaction`） | 是 |
| `importBillBatch` | `dao.importBatch`，全有或全无（`TransactionRepository.kt:1483-1546`） | 是 |
| 通知/短信入账 | claim + ledger 在同一个 `withTransaction`（`TransactionRepository.kt:913-1003`） | 是 |
| `reassignCategory` / `categorizeOther` / `applyMerchantRuleToHistory` | `database.withTransaction` | 是 |
| 新增账单 + 标签 | `insert` 与 `setTags` 两个独立事务（`TransactionViewModel.kt:663-666`） | **否** |
| 编辑账单 + 标签 | `update` 与 `setTags` 两个独立事务（`TransactionViewModel.kt:830-835`） | **否** |
| 商户规则 + 历史账单 | DataStore 写规则，再 Room 批量更新（`TransactionViewModel.kt:860-865`） | **否** |
| 分类改名 | SharedPreferences `apply()` + Room 迁移 + DataStore 预算迁移（`CategoryManagerSheet.kt:361-369`） | **否** |
| 分类删除 | Room 迁移 + SharedPreferences 删除 + DataStore 预算清理（`CategoryManagerSheet.kt:447-455`） | **否** |
| 预算父分类设置 | 先逐个清子分类，再写父分类，多次 `DataStore.edit`（`BudgetViewModel.kt:114-121`、`:136-140`） | **否** |
| 整包恢复 | 账单 → 标签 → 订阅 → 预算 → 商户规则 → 分类/设置，顺序执行（`FullBackupManager.kt:300-480`） | **否** |
| 商户图标 | 先写 `CustomMerchantIconStore`，再更新账本行（`TransactionDetailScreen.kt:415-441`） | **否** |

### 5.2 纯 Room：一个事务，不需要 `operation_id`

- 新增 `TransactionRepository.insertWithTags(entity, tagNames, diagnosticInput): LedgerInsertResult`：在 `database.withTransaction { dao.insert(...); tagRepository.setTags(id, tagNames) }` 内完成（Room 嵌套事务会使用 savepoint，`setTags` 现有实现不变）。标签名先按 `TagNames.normalize` 校验，非法则整笔失败、不插入账单。
- 新增 `updateWithTags(entity, tagNames, diagnosticInput): WriteReceipt`：同样一个事务；字段更新与标签替换要么都成功，要么都不写。`TransactionRepository.updateInternal` 里已有同步标记逻辑，直接复用，不另写一套。
- `AddTransactionDialog` 的重试语义随之改变：失败即整笔未插入，重试是安全的；不会再出现“账单已插入、标签失败、重试变两笔”。
- 编辑保存同样走 `updateWithTags`；`settings.recordCategoryLearning` 仍是事务外的 best-effort，失败只记诊断，不影响回执（它不改变用户账单数据）。

这一层不需要 `operation_id`：Room 事务本身就是原子边界，事务失败即回滚。

### 5.3 跨存储：`operation_journal`

只有四类操作需要持久化 journal：

| 操作 | 步骤 | 失败后的可恢复性 |
| --- | --- | --- |
| 分类改名 | 1. 目录改名（SharedPreferences）2. 旧 key → 新 key 的账单迁移（Room）3. 旧 key → 新 key 的预算迁移（DataStore） | 每步都幂等；journal 记录 `steps_done`，下次启动或用户点“重试”继续 |
| 分类删除 | 1. 账单迁移到目标分类（Room）2. 目录删除（SharedPreferences）3. 预算清理（DataStore） | 步骤 1 成功、2 失败时分类仍在，可重试；2 成功、3 失败时预算成为孤儿，必须补清理 |
| 预算父/子 | 建议直接改成**一次** `DataStore.edit { }`：在同一个 edit 里移除所有子 key、写入父 key。DataStore 的单次 edit 是原子的，这样就不需要 journal | 改完后无半写 |
| 整包恢复 | 账单 → 标签 → 订阅 → 预算 → 商户规则 → 分类/设置 | 每步记录完成标记；失败后显示“部分恢复”，可继续 |

`operation_journal` 建议字段：`operation_id TEXT PRIMARY KEY`、`kind TEXT`、`payload_json TEXT`、`steps_done TEXT`（或 `step INTEGER`）、`state TEXT`（`PENDING`/`PARTIAL`/`DONE`/`FAILED`）、`created_at_ms`、`updated_at_ms`。恢复入口放在 `BookkeepingApplication` 启动时的 `applicationScope`，与现有启动修复（`runCatching`）并列；恢复完成后通过 `WriteFailureBus` 发一条“上次操作未完成”的回执。

**分类目录的 `apply()` 问题**：`CategoryCatalog.kt:527` 用 `SharedPreferences.apply()`，写入是异步的且没有失败返回值。改名/删除要给出确定回执，建议把这两条路径改为 `commit()` 并在 `Dispatchers.IO` 执行（一次只写一个 JSON 字符串，成本可接受）；普通新建/编辑仍可用 `apply()`，但回执只能承诺“内存目录已更新”，文案不得说“已永久保存”。这是方案里唯一需要碰存储实现的地方，需在实现评审时确认。

### 5.4 顺序与补偿

- **分类改名**：先目录改名，再账单迁移，最后预算迁移。这样失败时旧账单指向“已删除分类”墓碑桶（见 ④ 方案），仍然可见、可统计，不会丢账；反过来先迁账单会让账单指向尚未存在的分类，同样落墓碑桶，但用户更难理解。两种顺序都需要 journal，选择前者是为了让“分类名已变”这个事实先成立。
- **分类删除**：先账单迁移，再目录删除，最后预算清理（保持现状）。迁移失败时什么都没删；目录删除失败时账单已安全落到目标分类；预算清理失败只影响预算，不影响账单。
- **商户规则 + 历史**：先写规则（DataStore），再批量更新历史（Room）。规则是幂等的，历史更新也是按 merchant 的幂等 UPDATE；失败时回执 `Partial`，只重试历史。
- **整包恢复**：不做跨存储回滚（无法保证），改为“可重放的步骤 + 明确的 partial 结果”。每个步骤写入前先在 journal 标记 `IN_PROGRESS`，完成后标记 `DONE`；重复执行必须幂等（现有 `insertRestoredBatch`/`restoreFromBackup` 需要逐项确认幂等性）。

### 5.5 不纳入 journal 的写

- 单行 insert/update/delete。
- 标签替换、审核状态、时间修改（单事务或单语句）。
- 订阅单行写。
- 设置项（保活、成功通知、学习开关）。
- 同步入队失败：`requestSyncForTransactions`（`TransactionRepository.kt:1651-1727`）只记诊断是合理的；同步是最终一致，重试由同步器负责，不应给用户“保存失败”的错觉。若连续失败超过阈值，再由设置页的诊断入口展示。

## 6. 45 处写路径清单

### 6.1 编号说明

- 本表来自本轮对 `ui/` 下 `viewModelScope.launch`、`runCatching`、Compose 关闭回调的逐点扫描；审计点名的 **C1 六处** 对应第 **4、5、10、11、12、13** 行。
- 审计里的 C5 条目按 `file:line` 合并进同表，不再另起编号；如果协调方的编号不同，以 `file:line` 为准。
- “改动量”：S = 加回执包装 + 一个错误状态；M = 调整 UI 等待时序或合并事务；L = 跨存储 journal/恢复。

### 6.2 清单

| # | 位置 | 操作 | 当前行为 | 目标行为 | 改动量 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `TransactionViewModel.kt:639-674` | `addTransactionWithKey` 新增账单+标签 | 先 `insert`，再 `setTags`，两个事务；标签失败时账单已存在，对话框提示重试，重试会插入第二笔 | 走 `insertWithTags` 单事务；失败整笔回滚；回执 `Success/Failure`，不提供整笔重试 | M | P0 |
| 2 | `TransactionViewModel.kt:682-708` | `addTransaction` 新增账单+学习 | `insert` 后写学习；学习失败会连带抛给调用方 | `insert` 成功即 `Success`；学习失败只记诊断，不影响回执 | S | P0 |
| 3 | `TransactionViewModel.kt:782-806` | `updateTransaction` 编辑字段 | fire-and-forget；学习失败也无人知道 | suspend 返回回执；`update` 成功即 `Success`，学习 best-effort | M | P0 |
| 4 | `TransactionViewModel.kt:818-841` | `saveTransaction` 全字段保存（C1-1） | fire-and-forget；先 `update` 再 `setTags`；界面已关；非法/无改动静默 return | `updateWithTags` 单事务；UI 等回执；校验错误行内展示 | M | P0 |
| 5 | `TransactionViewModel.kt:844-848` | `updateTags`（C1-2） | fire-and-forget | suspend 返回回执；详情页标签面板等成功再关 | S | P0 |
| 6 | `TransactionViewModel.kt:854-856` | `createTag` | suspend，但异常直接抛给调用方 | 返回回执；`TagNameDialog` 已有错误展示，改为消费回执 | S | P1 |
| 7 | `TransactionViewModel.kt:858-866` | `saveMerchantRule`（详情页） | fire-and-forget；先规则后历史，历史失败被吞 | suspend；`Partial`（规则已存、历史未更新）；历史可重试 | M | P1 |
| 8 | `TransactionViewModel.kt:868-876` | `updateCategory` 快速改分类 | fire-and-forget | 回执 + Snackbar 重试 | S | P1 |
| 9 | `TransactionViewModel.kt:878-889` | `setReviewStatus` | fire-and-forget | 回执 + Snackbar 重试 | S | P0 |
| 10 | `TransactionViewModel.kt:891-893` | `delete`（C1-3） | fire-and-forget；详情页先关闭 | suspend；删除确认框等成功再关；失败保留确认框 | S | P0 |
| 11 | `TransactionViewModel.kt:895-913` | `confirmEventTime` / `updateEventTime`（C1-4） | fire-and-forget；时间选择器先关 | 回执；选择器等成功再关；失败保留选中时间 | S | P0 |
| 12 | `TransactionViewModel.kt:915-921` | `keepBoth` / `mergeDuplicate`（C1-5） | fire-and-forget | 回执；合并本身已是单事务，失败可安全重试 | S | P0 |
| 13 | `TransactionViewModel.kt:923-941` | `applyMerchantIcon`（C1-6） | fire-and-forget；图标选择器先关；`CustomMerchantIconStore` 已先写 | 先更新账本行，成功后再写自定义 store；失败回执，面板不关 | M | P1 |
| 14 | `TransactionDetailScreen.kt:243-246` | 编辑保存后关闭编辑页 | `onSave(...)` 后立即 `editing = false` | 改为 `onSave` 返回回执，`Success` 才 `editing = false`；`Partial/Failure` 留在编辑页 | M | P0 |
| 15 | `TransactionDetailScreen.kt:407-410` | 标签面板关闭 | `onSaveTags(...)` 后立即 `editingTags = false` | 等回执；失败保留草稿标签 | S | P0 |
| 16 | `TransactionDetailScreen.kt:471-480` | 删除账单 | `onDelete(current)` 后关闭详情/确认框 | 等回执；失败保留确认框 | S | P0 |
| 17 | `TransactionDetailScreen.kt:483-492` | 时间选择 | `onUpdateEventTime(...)` 后立即关闭 | 等回执；失败保留选择器 | S | P0 |
| 18 | `TransactionDetailScreen.kt:454-467` | 商户规则面板 | 保存后立即 `addingRule = false` | 等回执；失败保留表单 | S | P1 |
| 19 | `TransactionDetailScreen.kt:415-441` | 商户图标选择 | 先写 `customStore`，再 `onApplyMerchantIcon`，然后关闭 | 账本更新成功后再写 store；失败回执并保留选择器 | M | P1 |
| 20 | `AddTransactionDialog.kt:326-367` | 新增账单提交 | **正确参考**：等 `onConfirm` 成功才关闭，失败显示“保存失败，请重试” | 保持；把 `onConfirm` 换成 `insertWithTags` 回执，消除“重试变两笔” | S | P0 |
| 21 | `CategoryManagerSheet.kt:343-349` | 新建分类 | `addCustomCategory` 的 `onSuccess` 才关；失败由 `CategoryEditorDialog` 展示 | 保持；回执化 | S | P1 |
| 22 | `CategoryManagerSheet.kt:361-369` | 分类改名 + 旧账/预算迁移 | 目录改名成功后关闭编辑器；两个迁移各自 `runCatching` 吞掉 | journal + `Partial` 回执；列表顶部“未完成”条可重试迁移 | L | P0 |
| 23 | `CategoryManagerSheet.kt:442-471` | 删除分类 + 账单迁移 + 预算清理 | 迁移/目录删除失败弹错误框，但确认框已关；预算清理被 `runCatching` 吞 | journal + `Partial`；预算清理失败可重试；确认框失败时不关 | L | P0 |
| 24 | `CategoryManagerSheet.kt:295` | `restoreBuiltIn` | 忽略 `Boolean` 返回值 | 返回 `Boolean` 映射成回执；失败提示“恢复失败” | S | P1 |
| 25 | `CategoryCatalog.kt:285-344`、`:527` | 目录写 + `apply()` | `apply()` 异步无返回值；改名/删除在返回成功时尚未落盘 | 改名/删除改 `commit()` + `Dispatchers.IO`；回执区分“内存已更新/已落盘” | M | P0 |
| 26 | `CategoryEditorDialog.kt:748-756` | 分类编辑错误展示 | **正确参考**：`Result.failure` 显示在对话框 | 保持 | 0 | — |
| 27 | `BudgetViewModel.kt:107-112` | 设置月预算 | fire-and-forget；对话框立即关 | suspend 回执；失败保留对话框 | S | P0 |
| 28 | `BudgetViewModel.kt:114-121`、`:136-140` | 设置分类预算（先清子再设父） | 多次 `DataStore.edit`，可能只清子未设父 | 合并成一次 `DataStore.edit`；回执 | M | P0 |
| 29 | `BudgetViewModel.kt:123-129` | 删除分类预算 | 同上，多次 edit | 一次 edit；回执 | M | P0 |
| 30 | `BudgetScreen.kt:326-385`、`EditBudgetDialog.kt:207-220` | 预算删除/编辑对话框 | 确认即关闭，写入在后台 | 等回执再关；失败保留对话框 | S | P0 |
| 31 | `SubscriptionsViewModel.kt:153-159` | 保存订阅 | fire-and-forget；编辑面板先关 | suspend 回执；失败保留面板 | S | P1 |
| 32 | `SubscriptionsViewModel.kt:160-179` | 标记已付/自动续费/待取消 | fire-and-forget | 回执 + Snackbar 重试 | S | P1 |
| 33 | `SubscriptionsViewModel.kt:180-213` | 通知设置/停用 | fire-and-forget | 同上 | S | P1 |
| 34 | `SubscriptionsViewModel.kt:214-217` | 软删除订阅 | fire-and-forget | 回执；失败恢复行状态（行本身未变） | S | P1 |
| 35 | `SubscriptionsManageScreen.kt:489-492`、`EditSubscriptionSheet.kt:673-674` | 订阅面板关闭 | `onSave` 后立即 `onDismiss` | 等回执再关 | S | P1 |
| 36 | `SettingsViewModel.kt:71-82` | `categorizeOther` 批量归类 | fire-and-forget | suspend 回执；批量结果 `affected` | S | P1 |
| 37 | `SettingsViewModel.kt:84-86` | 清除全部商户规则 | fire-and-forget；UI 立即提示“已清除” | 回执后再提示；失败提示保留 | S | P1 |
| 38 | `SettingsViewModel.kt:92-109` | 商户规则保存 + 历史 | fire-and-forget；回调只在成功时触发 | 复用详情页的 `Partial` 回执 | M | P1 |
| 39 | `SettingsViewModel.kt:111-117` | 删除规则/暂停学习 | fire-and-forget | 回执 + Snackbar | S | P1 |
| 40 | `SettingsViewModel.kt:127-137` | 标签新建/改名/删除 | suspend，异常抛给调用方；`TagManagerSheet` 已有部分错误处理 | 统一返回回执；`TagNameDialog` 消费 | S | P1 |
| 41 | `SettingsViewModel.kt:194-217` | 刷新全部图标/应用自定义图标 | 回调只在成功时触发；异常无提示 | 回执；失败提示并可重试 | S | P1 |
| 42 | `MerchantRulesScreen.kt:254-258`、`:275-289`、`:310-328` | 清除/保存/删除规则 | 先关面板或先提示“已保存/已清除”，写入在后台 | 等回执再关/提示；失败保留面板 | S | P1 |
| 43 | `FullBackupViewModel.kt:64-221`、`FullBackupManager.kt:300-480`、`AndroidBackupStorage.kt:49-149` | 整包恢复 | 顶层错误状态；跨 6 个存储顺序写，失败后状态混合 | journal + 分步结果 + “继续恢复”；恢复前备份当前数据 | L | P1 |
| 44 | `WebDavBackupViewModel.kt:170-285` | WebDAV 备份/恢复 | 已有 `error` 状态；恢复步骤与本地整包相同 | 复用 43 的 journal/partial 结果 | M | P2 |
| 45 | `BillImportViewModel.kt:114-200`、`CaptureReviewViewModel.kt:159-259` | 批量导入/采集确认 | **正确参考**：导入单事务、失败保留预览；采集已处理“账本成功、候选状态失败” | 保持；标签列导入时复用 `insertWithTags`（见 ③） | 0 | — |

### 6.3 汇总

| 改动量 | 数量 | 说明 |
| --- | --- | --- |
| S | 28 | 主要是 ViewModel 回执包装 + UI 错误槽 |
| M | 12 | 合并事务、调整关闭时序、跨存储 partial |
| L | 3 | 分类改名、分类删除、整包恢复 |
| 0（参考/不改） | 2 | `CategoryEditorDialog`、导入/采集；`AddTransactionDialog` 计入 S（改接 `insertWithTags`） |

## 7. 实施顺序

1. **Phase 0：契约与安全网**（不改用户可见行为）
   - `WriteReceipt`、`WriteOperation`、`WriteFailureBus`、`CoroutineExceptionHandler` 兜底。
   - Debug-only `WriteFaultInjector`（`BuildConfig.DEBUG` 下通过 `adb shell setprop` 或调试页开关启用），用于在仓库边界注入异常。
   - 测试替身与故障注入测试框架。
2. **Phase 1：账本 P0**（第 1-5、9-20 行）
   - `insertWithTags` / `updateWithTags` 单事务。
   - 详情页六个关闭回调改为等回执。
   - 新增账单对话框接入新方法，消除“重试变两笔”。
3. **Phase 2：分类与预算 P0**（第 22-30 行）
   - `operation_journal` + 启动恢复。
   - 分类改名/删除 journal 化；预算父子一次 `DataStore.edit`。
4. **Phase 3：设置与订阅 P1**（第 6-8、13、18-19、24-25、31-42 行）
   - 商户规则 partial、标签 CRUD、订阅面板、规则页提示时序。
5. **Phase 4：备份 P1/P2**（第 43-44 行）
   - 整包恢复 journal/分步结果；WebDAV 复用。

每期结束都跑第 8 节的验收；Phase 1 完成即可让“账本写入失败不可见”归零。

## 8. 会影响什么 + 怎么验

### 8.1 会影响什么

- **用户可见**：保存失败不再静默；面板会多停留一次写入时间；新增/编辑账单失败时可能出现“账单已保存、标签未保存”的部分成功提示；分类改名/删除后可能出现“未完成”条。成功路径的界面结构不变。
- **接口变化**：`TransactionViewModel` 的新增/编辑/标签/删除/时间/审核状态/商户规则方法从 `Unit`/`Long` 改为 `WriteReceipt`（或保留 `Long` 的 suspend 版本并新增回执版本，二选一，实现评审定）；`TransactionRepository` 新增 `insertWithTags`、`updateWithTags`；`TagRepository` 可能新增批量 `setTags` 供事务内调用。
- **数据库**：新增 `operation_journal` 表，需要 Room 版本 +1 与迁移；不修改现有表结构。
- **同步**：`updateWithTags` 必须复用现有 `syncDirty`/`syncModifiedMs`/`syncMutationId` 逻辑，协议不变；不要在标签失败时把账单标记为已同步。
- **性能**：新增账单多一次标签查询/写入，仍在同一事务；分类目录改名/删除改为 `commit()` 会阻塞 IO 线程，但只写一个 JSON 字符串，可接受。
- **风险**：等待回执期间用户重复点击（用 `saving` 防）；`Partial` 文案不准确会让用户重复操作（文案表统一评审）；journal 恢复在启动时执行，必须限流且不阻塞首屏。

### 8.2 怎么验

**单元测试（JVM）**

1. `WriteReceipt` 文案映射：每个 `WriteOperation` 都有成功/失败/部分成功文案，穷举 `when` 无遗漏。
2. `insertWithTags` 故障注入：在 `setTags` 前抛异常 → 断言账单表行数为 0（回滚）；在 `insert` 前抛异常 → 同样为 0。
3. `updateWithTags` 故障注入：在标签步骤抛异常 → 断言账单字段与标签都保持原值。
4. 新增账单“标签失败后重试”场景：断言只存在一笔账单。
5. `saveTransaction` 非法/无改动：断言没有写库、返回校验错误而不是 `Success`。
6. 分类改名 journal：在步骤 1/2/3 分别注入异常 → 断言 journal 状态、恢复后账单与预算都指向新 key、没有悬空 key。
7. 分类删除 journal：在预算清理注入异常 → 断言 journal 为 `PARTIAL`，恢复后预算 key 被清除。
8. 预算 `setCategoryBudget`：一次 `DataStore.edit` 的故障注入 → 断言子预算与父预算要么都变、要么都不变。
9. 整包恢复：在第 k 步注入异常 → 断言结果列出已完成步骤，`resume` 后全部完成。
10. 兜底 `WriteFailureBus`：未包装的异常只发一次、同一 `operationId` 去重。

**Compose UI 测试（fake repository 抛异常）**

11. 编辑账单保存失败：断言编辑页仍在、错误文案可见、输入未丢。
12. 删除失败：断言确认框仍在、列表行仍在。
13. 标签保存失败：断言标签草稿仍在。
14. 预算/订阅对话框保存失败：断言对话框仍在。
15. 列表审核状态失败：断言 Snackbar 出现且带“重试”，行状态未变。

**仪器/真机（QA）**

16. 用 debug 故障注入开关，在新增/编辑/删除/分类改名/预算/恢复各跑一遍，确认无崩溃、无重复账单、无悬空分类。
17. 进程在跨存储操作中途被杀（`adb shell am force-stop`）→ 重启后 journal 恢复并给出“上次操作未完成”提示。
18. 磁盘写满/只读存储（可用模拟器或 `adb` 限制）→ 断言失败可见，不崩。

**验收断言（可勾选）**

- [ ] 45 处每一处都有明确的回执路径（成功/失败/部分成功），没有 `viewModelScope.launch { repo.xxx() }` 直接写。
- [ ] 任一写操作失败时，用户在不看 logcat 的情况下能知道“哪一步没成功”。
- [ ] 新增/编辑账单在标签步骤失败时，账单不落库；不存在“重试变两笔”。
- [ ] 分类改名/删除、预算父子、整包恢复在任一步失败后，不出现“分类 key 不存在但账单指向它且无墓碑显示”“预算只清子未设父”“恢复一半却显示成功”。
- [ ] 所有 `runCatching` 包裹的写路径要么有回执，要么显式上报 `WriteFailureBus`，代码扫描无静默吞掉。

### 8.3 未覆盖与边界

- 系统进程被杀、设备断电发生在 journal 写入之前：无法恢复，但不会比现状更差；journal 只保证“已经开始的跨存储操作”可恢复。
- 同步器/后台 Worker 的失败仍走诊断，不给用户逐条回执；这是产品选择，避免后台噪声。
- 导出/分享文件的 IO 失败已有 `SettingsViewModel.exportBills` 的 try/catch，不在 45 处内。
- 本文没有运行任何 Gradle/单测；以上测试是待实现后的验收项。
