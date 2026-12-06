# 预算与统计口径统一方案（B 路 ④）

- 任务：把账本、统计、预算、日历、日头、DAO、后端的“金额是否计入”收敛成**一套**规则；同一账本同一月份的“本月支出”在各页面必须相等。
- 状态：**只出方案**，本文不含实现代码；基线为 2026-12-06 的 `zxyzx0430/plan-receipts-csv-policy`。
- 相关代码：`ui/screen/stats/StatsViewModel.kt`、`ui/screen/transactions/TransactionViewModel.kt`、`ui/screen/transactions/TransactionListScreen.kt`、`ui/screen/budget/BudgetViewModel.kt`、`ui/components/LedgerCalendarDialog.kt`、`data/local/dao/TransactionDao.kt`、`backend/wallos_ledger.py`。
- 关联方案：CSV 的 `审核状态` 列依赖本文的状态枚举，见 `docs/CSV_OPTIONAL_COLUMNS_PLAN.md`。

## 0. 结论

1. **口径冲突的根因不是“算法不同”，而是同一条语义被复制了 6 次**：统计页、账本月合计、账本日头、预算、日历、DAO SQL 各有一套状态集合；后端还有第 7 套。复制导致日头与月合计在“转账状态”上直接打架。
2. **把统计页的实现结构作为唯一入口**：保留 `StatsTransactionPolicy` 的“单一对象 + 纯函数”形态，升级为 `LedgerAmountPolicy`，所有页面只调用它；不再保留任何内联状态集合。
3. **谓词语义需要 PM 拍板（决策门 D1）**。任务指示“以统计页口径为准”，但统计页当前是**现金流口径**：它把 `transfer` 状态、`refund`、`TRANSFER` 分类都算进“支出”。这与“支出=实际消费”的文案、预算语义、后端 `ACTUAL_LEDGER_ROW` 都冲突。本文给出两套谓词：
   - **A（字面执行统计页现状）**：全 App 变成现金流口径；
   - **B（推荐）**：全 App 变成实际消费口径，统计页自身也要改。
   两套的落地代码、替换清单、测试完全相同，只换一个 predicate 常量。
4. **删除分类的旧账不并入“其他”**：保留原分类名作为“墓碑桶”，显示为 `原名（已删除）`，给一句说明；本地删除流程本来就会先要求把旧账转移到目标分类，墓碑只会来自同步/导入/迁移失败。
5. **多标签不在总额里重复计入**：标签不参与任何“本月支出”；统计页标签卡是“每个标签各计全额”的拆分视图，本来就不可相加，现有文案已经说明，保留并加测试。
6. **验收底线**：用一份覆盖所有状态/类型/币种/分类的 fixture，断言账本、统计、预算、日历、日头、DAO、后端（如纳入）对同一月份得到同一个数；日头合计必须等于月合计。

## 1. 现状：6 个 Android 实现 + 1 个后端实现

### 1.1 实现清单

| # | 实现 | 位置 | 谓词 |
| --- | --- | --- | --- |
| 1 | 统计页 | `StatsViewModel.kt:124-150`；钻取弹窗 `StatsScreen.kt:2585-2595`、`:2755-2767`；`StatsAggregation`、`CategoryAggregation`、`AccountAggregation`、`TagSummaryPolicy` 调用 | `type` 匹配、`CNY`、`duplicateOfId == null`、状态 ∉ {`excluded`,`possible_duplicate`,`duplicate`} |
| 2 | 账本月合计 | `TransactionViewModel.kt:55-59`、`:401-420`；调用点 `TransactionListScreen.kt:489-512`、`:527-533`、`:536-545` | `CNY`、`!syncDeleted`、`duplicateOfId == null`、状态 ∉ {`excluded`,`refund`,`possible_duplicate`}；支出另排除分类 `TRANSFER` |
| 3 | 账本日头 | `TransactionListScreen.kt:974-999` | `CNY`、`duplicateOfId == null`、状态 ∉ {`excluded`,`transfer`,`refund`,`possible_duplicate`}；支出另排除分类 `TRANSFER` |
| 4 | 预算 | `BudgetViewModel.kt:63-84`、`:87-101`、`:162-167` | 支出、`CNY`、`duplicateOfId == null`、状态 ∉ {`excluded`,`transfer`,`refund`,`possible_duplicate`}、分类 ≠ `TRANSFER` |
| 5 | 日历 | `LedgerCalendarDialog.kt:171-175`、`:369-372`、`:456-464` | 与预算相同 |
| 6 | DAO SQL | `TransactionDao.kt:93-108`；仓库包装 `TransactionRepository.kt:271-275` | 支出：`CNY`、`syncDeleted = 0`、状态 ∉ {`excluded`,`transfer`,`refund`,`possible_duplicate`}、分类 ≠ `TRANSFER`；收入：状态 ∉ {`excluded`,`refund`,`possible_duplicate`,`duplicate`}、**不排除** `transfer`/`TRANSFER` |
| 7 | 后端 | `backend/wallos_ledger.py:22-25` 的 `ACTUAL_LEDGER_ROW`；`app.py:393-405`、`mcp_service.py:165-190`、`:475-486` 使用 | 状态 ∉ {`excluded`,`refund`,`possible_duplicate`,`duplicate`}，且（收入 或（分类 ≠ `TRANSFER` 且状态 ≠ `transfer`）） |

> DAO 的两个合计查询目前**没有 Android UI 调用方**，只有 `TransactionRepository.kt:271-275` 的透传包装（已用 grep 确认）。它仍是第 6 套规则，留着就会在下次被误用。建议直接删除这两个查询和包装；如果确实需要 SQL 合计，必须与 `LedgerAmountPolicy` 做一致性测试。

### 1.2 状态/分类/币种矩阵

**支出（CNY、未软删、`duplicateOfId == null`）**

| 行 | 统计 | 账本月 | 日头 | 预算 | 日历 | DAO 支出 | 后端支出 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `unverified` / `confirmed`，普通分类 | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `excluded` | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `possible_duplicate` | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `duplicate` | ✗ | ✓ | ✓ | ✓ | ✓ | ✓ | ✗ |
| `transfer` 状态，普通分类 | ✓ | ✓ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `refund` 状态，普通分类 | ✓ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| 分类 `TRANSFER` | ✓ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| 外币（USD 等） | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | 按币种分组，不跨币种相加 |

**收入（CNY、未软删、`duplicateOfId == null`）**

| 行 | 统计 | 账本月 | 日头 | 日历 | DAO 收入 | 后端收入 |
| --- | --- | --- | --- | --- | --- | --- |
| `unverified` / `confirmed`，普通分类 | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `excluded` / `possible_duplicate` | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `duplicate` | ✗ | ✓ | ✓ | ✓ | ✗ | ✗ |
| `transfer` 状态 | ✓ | ✓ | ✗ | ✗ | ✓ | ✓ |
| `refund` | ✓ | ✗ | ✗ | ✗ | ✗ | ✗ |
| 分类 `TRANSFER` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| 外币 | ✗ | ✗ | ✗ | ✗ | ✗ | 按币种分组 |

矩阵直接暴露了四套规则：

- **S1 统计**：排除 `{excluded, possible_duplicate, duplicate}`。
- **S2 账本月**：排除 `{excluded, refund, possible_duplicate}`；支出另排 `TRANSFER` 分类。
- **S3 日头/预算/日历/DAO 支出**：排除 `{excluded, transfer, refund, possible_duplicate}`；支出另排 `TRANSFER` 分类。
- **S4 DAO 收入/后端**：收入口径又不一样；后端支出额外排除 `duplicate`，收入包含 `transfer` 和 `TRANSFER`。

审计说的“日头与月合计在转账状态上打架”就是 S2 与 S3 的差：月合计把 `transfer` 状态算进支出，日头不算。

## 2. 权威口径：实现入口与语义决策

### 2.1 权威 = 一个实现入口，不是六份拷贝

保留统计页的形态：

```kotlin
// data/amount/LedgerAmountPolicy.kt（纯 Kotlin，无 Android 依赖）
enum class LedgerAmountKind { EXPENSE, INCOME }

object LedgerAmountPolicy {
    fun counts(transaction: TransactionEntity, kind: LedgerAmountKind): Boolean
    fun filter(transactions: List<TransactionEntity>, kind: LedgerAmountKind): List<TransactionEntity>
    fun sum(transactions: List<TransactionEntity>, kind: LedgerAmountKind): Long
}
```

所有页面、钻取、标签卡、账户聚合、预算、日历、日头只调用它；DAO 合计删除或与它做一致性测试；后端常量与它保持同一套语义。**不要在设置里加“口径开关”**——那会重新制造两套数字。

### 2.2 决策门 D1：A 还是 B

任务指示“以统计页口径为准”。字面执行是 A；但第一性原理审查后，本文推荐 B。两者只能选一个，PM 拍板后再开工。

**A. 现金流口径（统计页现状）**

```
CNY && duplicateOfId == null && syncDeleted == false
&& remoteReviewStatus !in {"excluded", "possible_duplicate", "duplicate"}
&& type == kind
```

- 计入：`unverified`、`confirmed`、`transfer`、`refund`、分类 `TRANSFER`。
- 不计入：`excluded`、`possible_duplicate`、`duplicate`、外币、`duplicateOfId != null`。
- 语义：所有人民币“资金移动”都算支出/收入，包括自己账户互转、信用卡还款、退款。
- 后果：账本首页和预算的“支出”会变大；预算不再代表“消费”；后端/MCP 的“实际支出”与 App 不一致；统计页文案“统计仅计入实际消费支出”必须改成“含转账与退款”。

**B. 实际消费口径（推荐）**

```
CNY && !syncDeleted && duplicateOfId == null
&& remoteReviewStatus !in {"excluded", "possible_duplicate", "duplicate", "refund", "transfer"}
&& category != "TRANSFER"
&& type == kind
```

- 计入：`unverified`、`confirmed`，普通分类。
- 不计入：`excluded`、`possible_duplicate`、`duplicate`、`refund`、`transfer`、分类 `TRANSFER`、外币、`duplicateOfId != null`。
- 语义：支出是“对外实际消费”，收入是“对外实际收入”；账户互转、还款、提现、退款都不改变净支出。
- 退款处理：**排除退款行，不做净额抵扣**（当前模型没有“退款关联原消费”的字段；若要净额，需要单独设计退款关联，不在本方案内）。如果用户希望净额，可把原消费也标记为 `refund`/`excluded`。
- 后果：统计页的支出/收入会变小；账本/预算/日历基本不变（只少了 `duplicate` 状态和收入里的转账/TRANSFER 分类）；与后端 `ACTUAL_LEDGER_ROW` 基本一致。

**推荐 B 的理由**：

1. “本月支出”是预算和消费分析的基准，不能把账户互转算进去；否则用户转账 5000 元会让预算直接爆掉。
2. 统计页自己的文案（`UI_UX_AUDIT.md` P1-04）写的是“不包含转账和退款，统计仅计入实际消费支出”，说明产品意图本来就是 B；代码与文案不一致是 bug，不是新需求。
3. 后端 `ACTUAL_LEDGER_ROW` 和 MCP 的 `spending_summary` 已经是 B 的方向；选 A 会让 App 与服务端长期分裂。
4. B 的改动更小：日头/预算/日历/DAO 支出只需要补 `duplicate` 排除；A 需要把四个页面全部改成“含转账/退款”，并改预算语义。

如果 PM 确认“支出=现金流”，选 A；此时必须同步改预算页文案和后端，否则会出现“App 说支出 1100、网页说 900”的新裂缝。

**执行默认值**：若 PM 不另做决定，按任务指示执行 **A**；本文推荐 **B**，两者实现成本相同，只换 predicate 常量。建议在开工前用一句话确认，避免实现完再返工。

## 3. 单一实现设计

### 3.1 API 与调用约定

- `LedgerAmountPolicy.counts(tx, kind)` 是唯一判定；调用方不得再写状态集合字面量。
- `filter`/`sum` 只是便利方法，内部仍走 `counts`，避免第二套实现。
- 页面层只做“取数 + 调 policy + 格式化”；预算把 `filter` 结果按 `CategoryHierarchy.topLevelKeyOf` 分组；日头直接 `sum`。
- 统计页的 `StatsTransactionPolicy` 删除或改成 `typealias`/薄包装，只保留一个名字，避免两个入口。
- `isLedgerTotalsCandidate` 删除；所有调用点改为 `LedgerAmountPolicy.counts(..., EXPENSE/INCOME)`。
- `BudgetViewModel.countsAsBudgetExpense`、`LedgerCalendarDialog.isCountedExpense/Income`、`TransactionListScreen` 日头内联 filter 全部删除。
- `SubscriptionProjection.matchesTransaction` 不是合计，但它的状态集合与 S3 相同；为了一致性，改为调用同一个 `LedgerAmountPolicy` 的排除集合（或至少引用同一个常量），并加注释说明它是“匹配候选账单”，不是总额。

### 3.2 DAO 与后端

- **DAO**：删除 `observeTotalExpenseBetween` / `observeTotalIncomeBetween` 及 `TransactionRepository` 的透传包装（无调用方）。如果保留，SQL 必须与 policy 一致，并新增“SQL 合计 == policy 合计”的 Room 测试；否则它就是第 6 套规则的定时炸弹。
- **后端**：`ACTUAL_LEDGER_ROW` 是服务端唯一入口，按 D1 的选择改：
  - A：`review_status NOT IN ('excluded','possible_duplicate','duplicate')`（收入/支出同一套，不再区分方向/分类）。
  - B：`review_status NOT IN ('excluded','refund','possible_duplicate','duplicate','transfer') AND category <> 'TRANSFER'`（收入/支出同一套）。
  - 不要在常量里加 `currency='CNY'`：后端 summary 按币种分组，`spending_summary` 明确“never combine currencies”；保持分组即可，不要跨币种相加。
- `/api/v1/summary`、MCP `month_summary`、`spending_summary` 只使用常量，不另写谓词；改常量即全站生效。
- `app_csv_export.py` 不做金额过滤，不参与口径统一；导出仍是全量。

### 3.3 文案

- 选 B：统计页说明改为“人民币支出，排除已排除、疑似重复、重复、退款、转账和外币账目；转账分类不计入。”；账本/预算不需要加“含转账”字样。
- 选 A：统计页说明改为“人民币收支，含转账与退款；仅排除已排除、疑似重复、重复和外币账目。”；账本首页“本月支出”和预算“已用”旁必须加同样的限定，否则就是误导。
- 标签卡文案保持“一笔账有多个标签时分别计入”，不要改成“合计等于总额”。

## 4. 替换清单（file:line + 统一后行为）

下表的“A 后”“B 后”都是相对当前行为的变化；数字示例见第 5 节。

| # | 位置 | 当前 | A 后 | B 后 |
| --- | --- | --- | --- | --- |
| 1 | `StatsViewModel.kt:124-150` | S1 | 不变（它就是 A） | 排除 `refund`、`transfer`、`TRANSFER` 分类；支出/收入都变 |
| 2 | `StatsScreen.kt:2585-2595` | 复制 S1 | 改为调用 policy | 同 1 |
| 3 | `StatsScreen.kt:2755-2767` | 复制 S1 | 改为调用 policy | 同 1 |
| 4 | `TransactionViewModel.kt:55-59` | S2 | 状态集合改为 S1；支出不再排除 `TRANSFER` | 状态集合改为 S-B（含 `refund`/`transfer`/`duplicate`） |
| 5 | `TransactionViewModel.kt:401-420` | 支出额外排 `TRANSFER` | 删除该行，改调 policy | 保留 `TRANSFER` 排除，改调 policy |
| 6 | `TransactionListScreen.kt:489-512` | 调 #4 + 排 `TRANSFER` | 删除 `TRANSFER` 排除 | 改调 policy |
| 7 | `TransactionListScreen.kt:527-533` | 调 #4 + 排 `TRANSFER` | 同上 | 同上 |
| 8 | `TransactionListScreen.kt:536-545` | 调 #4 + 排 `TRANSFER` | 同上 | 同上 |
| 9 | `TransactionListScreen.kt:974-999` | S3 | 删除内联 filter，改调 policy（A） | 删除内联 filter，改调 policy（B） |
| 10 | `BudgetViewModel.kt:63-84` | S3 | 改调 policy（A） | 改调 policy（B） |
| 11 | `BudgetViewModel.kt:87-101` | S3 | 同上 | 同上 |
| 12 | `BudgetViewModel.kt:162-167` | S3 | 删除私有函数 | 删除私有函数 |
| 13 | `LedgerCalendarDialog.kt:171-175` | S3 | 改调 policy（A） | 改调 policy（B） |
| 14 | `LedgerCalendarDialog.kt:369-372` | S3 | 同上 | 同上 |
| 15 | `LedgerCalendarDialog.kt:456-464` | S3 | 删除私有函数 | 删除私有函数 |
| 16 | `TransactionDao.kt:93-108` | S4（支出/收入不对称） | 删除查询（推荐）或改 SQL 为 A | 删除查询（推荐）或改 SQL 为 B |
| 17 | `TransactionRepository.kt:271-275` | 透传 DAO | 删除包装 | 删除包装 |
| 18 | `SubscriptionProjection.kt:228` | S3 | 引用 policy 的排除集合（A） | 引用 policy 的排除集合（B） |
| 19 | `backend/wallos_ledger.py:22-25` | S4 | 改为 S1（不再区分方向/分类） | 改为 S-B（方向/分类同一套） |
| 20 | `backend/app.py:393-405` | 使用常量 | 跟随 19 | 跟随 19 |
| 21 | `backend/mcp_service.py:165-190`、`:475-486` | 使用常量 | 跟随 19 | 跟随 19 |
| 21b | `backend/features.py`、`backend/integration.py` 等其余 `ACTUAL_LEDGER_ROW` 使用点 | 使用常量 | 跟随 19 | 跟随 19 |
| 22 | `StatsV146Test.kt:47` | 断言 `transfer` 计入 | 保持 | 改为断言 `transfer` 不计入 |
| 23 | `UI_UX_AUDIT.md` P1-04 | 文案与代码不一致 | 改成“含转账与退款” | 文案变真，补退款/转账说明 |

> 第 4-8 行在 B 下都要补 `duplicate` 排除；在 A 下都要去掉 `refund` 排除并去掉 `TRANSFER` 分类排除。统一后不再有任何内联 `setOf(...)`。

## 5. 数字影响示例

构造一个月，全部 CNY、未软删、`duplicateOfId == null`：

**支出**

| 行 | 类型 | 状态 | 分类 | 金额 |
| --- | --- | --- | --- | --- |
| V | EXPENSE | `confirmed` | FOOD | 500 |
| W | EXPENSE | `duplicate` | FOOD | 400 |
| X | EXPENSE | `transfer` | FOOD | 100 |
| Y | EXPENSE | `refund` | FOOD | 200 |
| Z | EXPENSE | `unverified` | TRANSFER | 300 |

**收入**

| 行 | 类型 | 状态 | 分类 | 金额 |
| --- | --- | --- | --- | --- |
| I1 | INCOME | `confirmed` | FOOD | 1000 |
| I2 | INCOME | `transfer` | FOOD | 200 |
| I3 | INCOME | `refund` | FOOD | 50 |
| I4 | INCOME | `unverified` | TRANSFER | 300 |

### 5.1 支出：各页面当前值 vs A vs B

| 页面 | 当前 | A 后 | B 后 | 说明 |
| --- | --- | --- | --- | --- |
| 统计页“本月支出” | 1100 | 1100 | 500 | A 不变；B 排除 X/Y/Z |
| 账本首页“本月支出” | 1000 | 1100 | 500 | A 加 Y/Z、减 W；B 减 W/X |
| 账本日头合计 | 900 | 1100 | 500 | A 加 X/Y/Z、减 W；B 减 W |
| 预算“已用” | 900 | 1100 | 500 | 同日记 |
| 日历月合计 | 900 | 1100 | 500 | 同日记 |
| DAO 支出合计（如有调用） | 900 | 1100 | 500 | 同日记 |
| 后端 `/api/v1/summary` 支出 | 900 | 1100 | 500 | 同日记 |

一句话：**A 让账本/预算从 1000/900 涨到 1100；B 让统计从 1100 降到 500，账本/预算也降到 500。**

### 5.2 收入：各页面当前值 vs A vs B

| 页面 | 当前 | A 后 | B 后 | 说明 |
| --- | --- | --- | --- | --- |
| 统计页“本月收入” | 1550 | 1550 | 1000 | A 不变；B 排除 I2/I3/I4 |
| 账本首页“本月收入” | 1500 | 1550 | 1000 | A 加 I3；B 减 I2/I4 |
| 账本日头合计 | 1300 | 1550 | 1000 | A 加 I2/I3；B 减 I4 |
| 日历月合计 | 1300 | 1550 | 1000 | 同上 |
| DAO 收入合计（如有调用） | 1500 | 1550 | 1000 | A 加 I3；B 减 I2/I4 |
| 后端 summary 收入 | 1500 | 1550 | 1000 | A 加 I3；B 减 I2/I4 |

> 实际用户的数字取决于他有多少转账/退款/重复标记；上表只是把方向讲清楚。发布说明必须写“统计口径统一后，历史月份的支出/收入可能变化”，不要写“数据修复”。

### 5.3 同一月份必须相等

无论选 A 还是 B，验收时以下断言必须同时成立：

```
statsMonthExpense == ledgerMonthExpense == budgetMonthSpent == calendarMonthExpense == dayHeaderMonthSum
statsMonthIncome  == ledgerMonthIncome  == calendarMonthIncome  == dayHeaderIncomeSum
```

预算没有收入，不参与收入断言。日头是“按天分组后的合计”，必须等于月合计；这正是当前 `transfer` 状态造成的回归。

## 6. 已删除分类的旧账

### 6.1 现状

- 本地删除分类时，`CategoryManagerSheet` 会先要求选择目标分类并调用 `reassignCategory`，所以**本地正常删除不会留下旧账**；墓碑主要来自：
  - 另一台设备删除/改名了分类，本机同步下来的账单仍指向旧 key；
  - CSV 导入的自定义分类在本机不存在；
  - 分类改名/删除的迁移步骤失败（见 ② 方案的半写）。
- `CategoryHierarchy.topLevelKeyOf`（`CategoryHierarchy.kt:40-48`）对未知/已删除 key 返回它自己，注释明确说“历史行必须仍然出现”；`CategoryCatalog.displayName`（`:144-148`）找不到时返回 key 本身。
- 结果：旧账仍计入总额，但分类标签没有“已删除”提示，用户可能以为分类还在。

### 6.2 决策：保留墓碑桶，不并入“其他”

| 选项 | 结论 | 理由 |
| --- | --- | --- |
| 并入“其他” | 不推荐 | 不可逆地丢失原分类信息；“其他”金额被历史数据污染；用户无法再按原分类找回 |
| 新增“未分类”桶 | 不推荐 | 模型里没有“未分类”概念（`OTHER` 是真实分类）；预算、筛选、CSV 都要新增一套语义 |
| **保留原分类名（墓碑桶）** | **推荐** | 不改历史数据、不丢信息、总额不变；显示时加“（已删除）”即可 |

实现建议：

- 新增一个纯函数 `CategoryDisplay.label(catalog, key)`：目录中存在且未删除 → 原名；存在但 `isDeleted`（内置分类被删）或不存在（自定义分类被删/来自其他设备）→ `原名（已删除）`。
- 统计分类卡、预算分类行、账本分类筛选、CSV 导出的 `分类` 列都用它；CSV 导出是否带“（已删除）”后缀需要谨慎：带上会改变往返名称，建议 CSV 仍输出原名，UI 才加后缀。
- 墓碑桶的旧账继续计入总额；预算页可能出现“有支出、无预算”的分类行，这是正确状态，不要隐藏。
- 一句说明（放在统计分类卡底部或预算页提示，不弹窗）：
  > `有 3 笔账单的分类已删除或来自其他设备，仍按原分类统计；可在账单中改为其他分类。`
- 如果 PM 坚持二选一：选“其他”，并在导入/同步时把未知 key 映射为 `OTHER`，同时保留原 key 到备注；不要新增“未分类”。

### 6.3 验收

- 删除一个自定义分类（旧账先转移到目标分类）→ 总额不变，没有墓碑桶。
- 构造一条指向不存在 key 的账单（或从另一台设备同步）→ 统计/预算/账本总额都包含它，标签显示“原名（已删除）”，说明文案出现一次。
- CSV 导出→导入：墓碑分类的账单仍按原名导出，导入时按 ③ 的规则回退，不崩溃。

## 7. 多标签是否重复计入

- **总额不重复**：`LedgerAmountPolicy` 只看账单行，不看标签；一笔账单无论有 0 个还是 20 个标签，对“本月支出”只贡献一次金额。
- **标签卡重复是设计**：`TagSummaryPolicy`（`TagSummaryPolicy.kt:36-63`）让一笔多标签账单对每个标签都计全额；卡片是“按标签拆分”的视图，不是对总额的划分。现有文案 `StatsScreen.kt:745-747` 已说明“一笔账有多个标签时分别计入”，保留。
- **测试**：构造一笔 100 元、两个标签的账单，断言 `sum(tag rows) == 200` 而 `total == 100`；并断言文案存在。若产品希望标签行可相加，需要定义分摊规则（均分/首标签/权重），属于新需求，不在本方案内。

## 8. 验收：可执行的断言

### 8.1 纯 JVM（policy + 各页面取数函数）

1. 构造覆盖矩阵所有组合的 fixture（7 种状态 × 支出/收入 × 普通/TRANSFER 分类 × CNY/USD × 有/无 `duplicateOfId`）。
2. `LedgerAmountPolicy.sum(rows, EXPENSE)` 等于手算期望值（A 或 B 各一套期望）。
3. `StatsAggregation.totalCents`、预算 `spent`、日历 `expense`、日头 `expense`、账本 `periodExpenseCents` 全部等于 policy 的 `sum`。
4. 收入同理；预算不参与收入。
5. 日头按月分组求和 == 月合计（fixture 必须包含 `transfer` 状态行，这是当前回归点）。
6. `duplicate` 状态行在所有页面都不计入（B）或按 A 的 S1 规则处理；用参数化测试区分 A/B。
7. `refund`/`transfer`/`TRANSFER` 分类按 A/B 的期望值断言。
8. 外币不计入任何人民币合计；`duplicateOfId != null` 不计入。
9. 墓碑分类的账单计入总额，标签函数返回“原名（已删除）”。
10. 多标签：`sum(tag rows) != total` 且等于“每标签全额”的期望值。

### 8.2 ViewModel / Compose 状态测试

11. 账本 `LedgerUiState` 的 `periodExpenseCents`、`periodIncomeCents` 与 policy 一致。
12. 预算 `MonthSnapshot.summary.spentCents` 与 policy 一致；`previousMonthExpenseReference` 同。
13. 统计 `StatsUiState` 的月/年/日合计与 policy 一致；分类钻取、账户钻取、标签卡都一致。
14. 日历 `MonthTotalsRow`/`PeriodSummary` 与 policy 一致。
15. 日头 `TransactionDayHeader` 的 expense/income 与 policy 一致。

### 8.3 后端（如纳入本期）

16. `/api/v1/summary`、MCP `month_summary`、`spending_summary` 对同一 fixture 的 CNY 分组等于 Android policy 的结果。
17. 多币种分组：USD 组存在，但不会被加到 CNY 组。
18. A/B 两套 predicate 各自的后端测试；切换常量后测试同步切换。

### 8.4 手工验收

19. 同一个月，在账本首页、统计页、预算页、日历弹窗分别截图，断言“本月支出”一致（预算看“已用”）。
20. 构造一笔转账、一笔退款、一笔 `duplicate`、一笔 TRANSFER 分类，重复 19，确认页面之间的差异消失。
21. 删除一个分类、同步一条未知分类账单，确认墓碑显示和说明文案。

## 9. 会影响什么 + 怎么验

### 9.1 会影响什么

- **用户可见数字变化**：按第 5 节的方向。A 让账本/预算的支出变大（含转账/退款），B 让统计的支出变小（排除转账/退款/TRANSFER）。历史月份是读取时重算，不需要数据迁移；用户会立刻看到不同的数。
- **文案变化**：统计页说明、账本/预算的“本月支出/已用”限定语（选 A 时）、标签卡说明；`UI_UX_AUDIT.md` P1-04 一并修正。
- **预算语义**：选 A 后预算对比的是现金流，“转账 5000 元”会把预算打爆；这是选 A 的最大产品风险。选 B 则预算回到消费语义。
- **后端/MCP**：改 `ACTUAL_LEDGER_ROW` 会让网页 summary、MCP `spending_summary`、月摘要的数字变化；如果本期不改后端，必须在文档/发布说明里明确“App 与网页暂不一致”，并列入下一期。
- **DAO**：删除两个无调用方的合计查询，不影响任何页面；如果保留，必须加一致性测试。
- **测试**：`StatsV146Test.kt:47` 在 B 下要改断言；`StatsV146Test` 的账户聚合 fixture 里 `transfer` 行会从“计入”变“不计入”，期望值要重算。
- **性能**：policy 是纯函数，和现有 filter 同级；不会引入额外查询。日头/预算原本就遍历列表，行为不变。

### 9.2 怎么验

**实现前**

- 先固化一份“当前行为”的 golden 测试：同一 fixture 在当前 6 个实现下的输出，作为对照；这样改完后能逐项解释差异，而不是“测试改了所以过了”。
- PM 在 D1 上签字（A 或 B）；签字前不进入实现。

**实现后**

- 跑第 8 节全部 JVM/ViewModel 测试；`StatsV146Test` 按选择更新。
- Room 测试：如果保留 DAO 查询，断言 SQL 与 policy 一致；如果删除，断言没有调用方（编译期即可）。
- 后端 pytest：`/api/v1/summary`、MCP 月摘要、`spending_summary` 的 CNY 组与 App policy 一致；多币种不跨加。
- 手工：第 8.4 节的截图对比；至少覆盖“有转账/退款/重复/墓碑”的账号。
- 发布说明：写清“统计口径统一，历史月份数字可能变化”，不要写“修复了数据错误”。

**验收断言（可勾选）**

- [ ] 同一账本同一月份，账本/统计/预算/日历/日头的“本月支出”完全相等。
- [ ] 日头按天求和等于月合计（含 `transfer` 状态行）。
- [ ] `duplicate` 状态按选定口径在所有页面一致。
- [ ] `refund`/`transfer`/`TRANSFER` 分类按选定口径在所有页面一致。
- [ ] 外币不计入人民币合计；`duplicateOfId != null` 不计入。
- [ ] 墓碑分类的旧账计入总额，标签显示“（已删除）”，说明文案出现。
- [ ] 多标签不改变总额；标签卡文案仍在。
- [ ] 后端（如纳入）CNY 分组与 App 一致，多币种不跨加。
- [ ] 没有任何页面再出现内联的 `setOf("excluded", ...)` 状态集合。

### 9.3 边界与不做

- 不做数据迁移：历史账单不重写，所有合计读取时重算。
- 不做“退款净额抵扣”：当前模型没有退款关联原消费的字段；B 只排除退款行。
- 不做用户级口径开关：只允许一个口径，避免再次分裂。
- 不改变同步协议、CSV 导出过滤（导出仍是全量）。
- 本文没有运行 Gradle/单测/后端测试；以上是待实现后的验收项。
