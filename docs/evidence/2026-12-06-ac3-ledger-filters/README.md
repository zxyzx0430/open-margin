# 证据：账本列表的日期区间与商户筛选（AC-20261206-3）

分支：`zxyzx0430/ac3-ledger-filters`（基于 `origin/main` `832bafdd`）

## 改了什么

| 层 | 文件 | 内容 |
|---|---|---|
| DAO | `data/local/dao/TransactionDao.kt` | 现有 `observeFiltered` 增加 `merchantQuery` 条件：`(:merchantQuery = '' OR merchant LIKE '%' || :merchantQuery || '%')`。没有新增第二条查询。 |
| 查询构造 | `ui/screen/transactions/LedgerFilterQuery.kt` | `ledgerQuerySpec()` 把搜索、类型、分类、商户、月份/年份区间、自定义日期区间合成同一组 DAO 参数；日期区间与月份/年份区间取交集。 |
| 日期口径 | `ui/screen/transactions/LedgerDateRange.kt` | `LedgerDay` / `LedgerDateRange` / `LedgerDateRangePolicy`：本地时区整日边界，`[开始日 00:00, 结束日次日 00:00)`。 |
| ViewModel | `ui/screen/transactions/TransactionViewModel.kt` | 新增 `merchantFilter`、`dateRangeFilter` 两个维度；`displayedTransactions`、`periodTransactions`（汇总卡与分类汇总）、`isVisibleWithCurrentFilters`（保存后判断新账是否在列表里）统一使用同一组范围；`clearFilters()` / `showAll()` 一并清空新维度。 |
| UI | `ui/screen/transactions/TransactionListScreen.kt`、`LedgerFilterSheets.kt` | 筛选区第二行新增「日期」「商户」两个 chip；日期区间底部面板（开始/结束日期、清除、完成）；商户底部面板（输入包含匹配 + 最近商户选择 + 全部商户）。 |
| 文案 | `i18n/EnglishUiText.kt` | 新增文案均有中文展示键与英文翻译。 |

没有改后端、Room 表结构、分类层级、标签、预算、同步、`versionCode` / `versionName`。

## 操作路径（真机截图用）

准备数据：账本里至少有跨两个月的账单，且至少两个不同商户（例如「星巴克」和「瑞幸」）。

1. 打开「账单」页。
2. 点筛选区第二行「日期」→「开始日期」选一天 →「结束日期」选另一天 →「完成」。chip 显示区间（同月形如 `7月1日–15日`）。
3. 点「商户」→ 输入商户名的一部分（如「星巴克」），或点「最近商户」里的一条 →「按「星巴克」筛选」。chip 显示商户名。
4. 再点「分类」选一个分类（如「餐饮」），或点「支出 / 收入」。
   - 截图 1：区间 + 商户 + 分类同时选中。
   - 截图 2：结果列表（应只含该区间、该商户、该分类的记录）。
5. 点筛选行里的「清空」。
   - 截图 3：回到全量列表，汇总卡回到默认本月口径。

只设一端也可复现：只设开始日期（列表为「从该日起」），或只设结束日期（列表为「截至该日（含）」）。

## 时区与边界口径

- 日期按**用户本地时区**解释；开始日 00:00 起算，结束日**包含当天**，即毫秒条件为 `timestamp >= 开始日 00:00` 且 `timestamp < 结束日次日 00:00`。
- 结束边界用「本地日历加一天」计算，不用固定 86,400,000 ms；跨夏令时的 23/25 小时日仍以次日 00:00 结束（单测覆盖 `America/New_York` 2026-03-08）。
- 自定义日期区间与「月份/年份」时间筛选（统计页下钻带入）**取交集**，不是互相覆盖。
- 商户筛选用**包含匹配、忽略大小写**，与现有搜索框对商户名的规则一致；商户维度只匹配 `merchant` 字段，不会因为备注或分类里出现同字而命中。输入里的 `%` / `_` / `\` 按**字面字符**处理（SQL 侧 `LIKE ... ESCAPE '\'` 并在构造参数时转义），与带金额搜索时内存里的字面 `contains` 口径一致。
- 清空全部筛选后不附加任何条件（`LedgerQuerySpec.isUnfiltered == true`），DAO 返回全量。

## 单测

命令（Windows 本机，JDK 21，仅定向用例；在仓库的 `android/` 目录执行）：

```powershell
.\gradlew.bat --no-daemon --max-workers=2 :app:testDebugUnitTest `
  --tests "com.qingheng.app.ui.screen.transactions.LedgerFilterTest" `
  --tests "com.qingheng.app.ui.screen.transactions.LedgerDateRangeTest" `
  --tests "com.qingheng.app.ui.screen.transactions.LedgerFilterQueryTest" `
  --tests "com.qingheng.app.EnglishUiTextTest"
```

实际输出（`android/app/build/test-results/testDebugUnitTest/*.xml`）：

| 套件 | 用例 | 失败 | 跳过 |
|---|---|---|---|
| `LedgerFilterTest` | 8 | 0 | 0 |
| `LedgerDateRangeTest` | 8 | 0 | 0 |
| `LedgerFilterQueryTest` | 6 | 0 | 0 |
| `EnglishUiTextTest` | 31 | 0 | 0 |

`BUILD SUCCESSFUL`。覆盖点：

- 同一天区间、跨月区间、只设开始、只设结束、反向区间归一、夏令时结束边界、区间与周期交集；
- 商户包含匹配（只匹配商户字段）、商户输入中的 LIKE 通配符被转义为字面字符、商户与类型/分类/日期叠加；
- 清空全部维度后所有记录都可见（`matches` / `matchesDisplayed`）；
- `ledgerQuerySpec` 清空后无任何谓词、金额搜索不进入 SQL。

## 没有验证的部分

- **真机截图**：本机没有连接设备，截图 1/2/3 需要在真机验收环节补；本证据给出可复现路径与预期。
- **完整 `testDebugUnitTest`**：按任务说明，本机 Windows 有 53 条与本次无关的既有失败，因此只跑定向用例；以 Linux CI 的 `Build Android APK`（`testDebugUnitTest assembleDebug assembleRelease`）为准。
- **Compose/UI 测试**：仓库当前没有账本页的 Compose UI 测试基础设施（`androidTest` 下只有 data/diagnostics/eval/ocr），本次未新增 UI 测试；UI 行为靠编译 + 上述纯逻辑单测 + 真机验收覆盖。
- **进程死亡恢复**：筛选状态保存在 ViewModel，旋转不丢；进程被杀后与现有搜索/分类/账户筛选一样不恢复（本次没有改变页面原有的保存策略）。

## 英文文案

英文翻译随中文 key 一起提交，`EnglishUiTextTest.ledgerDateAndMerchantFilterLabelsTranslate` 断言新增 key 全部有英文且不是原样返回。
