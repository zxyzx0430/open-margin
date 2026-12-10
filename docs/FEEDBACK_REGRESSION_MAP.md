# 内测反馈五类问题 · 回归测试映射

对象：`android/app/src/test` 下的 JVM 单元测试。判定以测试方法体实际断言的行为为准，不以测试名为准。

- 场景总数：31
- covered：26
- partial：2（有规则单测，但生产链路未接线或缺少可测 seam）
- missing：3（需要产品改动才能覆盖，本 PR 未改产品逻辑）

复现命令与结果见文末「验证」。

## 一、同一笔交易被重复记录 / 待确认堆积

| 场景 | 现有测试 文件:方法 | 判定 | 备注 |
| --- | --- | --- | --- |
| 同额、同向、同币种且在 3 分钟窗口内 → 标记疑似重复；金额/方向/币种任一不同 → 不标记 | `DuplicateReviewPolicyTest.kt: sameAmountDirectionCurrencyWithinWindowIsFlagged`、`differentAmountDirectionOrCurrencyIsNotFlagged` | covered | 只标记，不自动删除；窗口边界在 `outsideWindowOrMissingExistingIsNotFlagged` |
| 同一笔支付在 8 分 25 秒内被采集 4 次，复核后只保留 1 行，后续采集都指向同一组根而不是链式追加 | `DuplicateReviewGroupTest.kt: onePaymentCapturedFourTimesAcrossEightMinutesLeavesOneRowAfterReview`、`laterCapturesPointAtTheSameGroupRootInsteadOfAChain` | covered | 组窗口、订单号阻断、已合并行不复用分别有独立用例 |
| 同一候选反复保存 11 次、8 线程并发保存 → 待确认队列每个候选只留 1 张 | `UserFeedbackRegressionTest.kt: repeated saveForReview for same pending transfer keeps only one pending card`、`PaymentCardReviewQueueTest.kt: concurrent repeated review batches save each candidate only once` | covered | 断言的是 `store.pending().size`，不是 mock 调用次数 |
| 候选命中账本里 2 分钟内同额同商户 → 不入队；同额但订单号不同 → 两笔都保留 | `UserFeedbackRegressionTest.kt: pending review queue suppresses duplicate already recorded in ledger within 2 minutes`、`PaymentCardReviewQueueTest.kt: same amount genuine transactions with different order IDs stay separate` | covered | 另有用例保证不同商户或 5 分钟前的同商户不会被吞 |
| 同一张图重复分享、同页同额同商户两笔 → 只标记疑似并等待确认，不写第二笔；截图时间兜底不会把独立页面误判成重复 | `ScreenshotImportDuplicateHintTest.kt: same image repeat is marked separately and still asks instead of booking twice`、`ScreenshotImportPipelineTest.kt: re sharing the same image does not book again`、`PaymentCardReviewQueueTest.kt: capture time fallback does not merge independent same amount pages` | covered | 同图重复走 imageFingerprint，与账本模糊匹配是两条路径 |
| 同源 15 秒内同额同商户且无订单号的快速重复 → 抑制 | `V1476RegressionTest.kt: isSameSourceBurstDuplicate suppresses rapid identical no-orderId repeats` | partial | 规则本身有单测，但 grep 生产代码只有定义、没有调用点；规则未接线，端到端不会生效 |
| 待确认队列堆积 200+ 仍能取到最早一条；索引满只拒绝新行，过期后可重试 | `CaptureCandidateStoreSafetyTest.kt: oldest pending card remains stored and reachable after two hundred newer cards`、`candidate index capacity rejects only new rows and retry succeeds after expiry` | covered | 覆盖容量与保留期，不覆盖 UI 列表分页 |

## 二、同一笔转账同时生成「-支出」和「+收入」

| 场景 | 现有测试 文件:方法 | 判定 | 备注 |
| --- | --- | --- | --- |
| 微信聊天里 0.02 的「已被接收」+「已收款」两个气泡 → 检测器只出 1 条 INCOME | `UserFeedbackRegressionTest.kt: wechat transfer chat pair with 已被接收 and 已收款 consolidates to single income` | covered | 输入是 `BillTextLine` 真实几何，断言方向、状态、金额 |
| 带 `HH:mm` 时间分隔和不带时间分隔（靠「按住说话」聊天壳）的 0.01/0.02 对 → 解释器只出 1 条草稿；pipeline 决策层同样只有 1 条收入转账、没有支出 | `UserFeedbackRegressionTest.kt: same-day chat transfer pair with HH_mm clock consolidates to single income`、`tiny transfer pairs never produce both an expense and an income decision`（本次新增）、`ScreenshotFieldRegression1474Test.kt: oppositeComplementaryChatWithoutTimeIsOneReview` | covered | 新增用例同时断言 `bookings` 为空、`needsConfirmation` 为 1，防止「合并了却直接入账」 |
| 同页两个同额转账气泡堆叠 → 单页只保留 1 条候选 | `ScreenshotAuditMerchantTransferTest.kt: two stacked transfer bubbles are capped to one page candidate` | covered | 是页面上限，不是去重；断言 drafts 数量 |
| 付款方页面（对方已收款）方向判为支出，不记成收入 | `ScreenshotDirectionCounterpartyTest.kt: payment page where the counterparty received the money is an expense` | covered | 相邻但直接决定 -/+ 方向，故列入 |
| 方向无法判定 → 先让用户选择，未选择前保持阻塞、不写入 | `ScreenshotAuditDirectionReviewTest.kt: unknown direction asks for a selection and stays blocked without one` | covered | 另有「已选后仍不能改写已知方向」用例 |
| 同一笔转账被截图通道记成 EXPENSE、被通知/另一通道记成 INCOME → 不会互相去重，最终两行 | `CrossSourceDuplicateTest.kt`、`ScreenshotImportPipelineTest.kt` 中跨通道用例 | missing | 方向是硬条件：见「受阻场景 1」 |

## 三、商户名被界面文字污染

| 场景 | 现有测试 文件:方法 | 判定 | 备注 |
| --- | --- | --- | --- |
| 共享规则拒绝「更多」「转入」「交纳确认」「刚刚」「3 分钟前」等界面文字，同时保留真实商户（含「确认科技」「小龚」这类含关键词的店名） | `MerchantTextRulesTest.kt: interfaceTextIsNeverAMerchant`、`realMerchantsAreKept` | covered | 规则被 `PaymentCardDetector` 与 `AccessibilityPaymentPageDetector` 共用 |
| OCR 卡片路径：按钮文字/相对时间与真商户同页 → 只留真商户；整页只有两条 UI 文字 → 商户候选为空 | `PaymentCardDetectorTest.kt: merchantCandidatesIgnoreButtonAndRelativeTimeLabelsButKeepRealMerchant`、`merchantCandidatesAreEmptyWhenOnlyTwoUiTextRowsCouldBeMerchants` | covered | 输入是真实行顺序与几何 |
| 节点路径：「更多」「转入」夹在成功页和真商户之间 → 只留真商户 | `AccessibilityPaymentPageDetectorTest.kt: uiActionLabelsNextToTheShopAreNotMerchantNames`（本次新增） | covered | 通过 `ScreenSnapshot` 构造真实节点树 |
| 节点路径：英文支付方式行「Paid by Balance」→ 不当商户 | `AccessibilityPaymentPageDetectorTest.kt: englishPaidByBalanceRowIsNotAMerchantName`（本次新增） | covered | 节点路径有独立 `PAYMENT_METHOD` 列表 |
| 截图解释器路径：「更多」「刚刚」「转入」位于真商户上方 → 只留真商户 | `ScreenshotAuditMerchantTransferTest.kt: screen furniture rows above the shop never become the merchant`（本次新增） | covered | 依赖 `selectBestHeaderMerchant` 取最靠近金额的一行 |
| 截图解释器路径整页只有按钮文字；或 OCR 卡片路径出现「Paid by Balance」→ 仍可能写进商户字段 | 无 | missing | 见「受阻场景 2」 |
| 营销区块（支付有礼、已开启极速模式等）不成为商户 | `MerchantMarketingChromeTest.kt: payment success page marketing blocks are not merchant names`、`AlipaySuccessPageRealDataTest.kt: alipayMarketingBlockMustNotBecomeMerchant` | covered | 真实支付宝成功页样本 |

## 四、权限页显示「已开启」但首页/实际采集断开

| 场景 | 现有测试 文件:方法 | 判定 | 备注 |
| --- | --- | --- | --- |
| 权限关闭但 SharedPreferences 里残留旧的 connected 标志 → 仍判 PERMISSION_OFF，不显示运行中 | `CaptureHealthPolicyTest.kt: permissionOffWinsEvenIfAnOldProcessFlagSaysConnected`、`AccessibilityConnectionStateTest.kt: permissionOffNeverReportsRunning` | covered | 覆盖进程重启后的陈旧标志 |
| 已授权但从未收到连接回调 → 启动宽限期内 UNKNOWN，宽限期后 DISCONNECTED；权限开启本身不等于已连接 | `CaptureHealthPolicyTest.kt: authorizedWithoutCallbackIsUnknownDuringStartupGrace`、`authorizedWithoutCallbackTurnsDisconnectedAfterGrace`、`AccessibilityConnectionStateTest.kt: permissionOnDoesNotGuaranteeAConnection` | covered | 15 秒边界另有精确用例 |
| 三态（已开启/未开启/确认中）每个状态唯一文案，设置页、诊断页、导出页共用同一解析与渲染 | `PageRecognitionStateSurfaceTest.kt: eachStateHasExactlyOneRendering`、`everySurfaceUsesTheSameResolutionAndRenderer` | covered | 防止一个页面说已开启、另一个说断开 |
| 状态读取失败不清空上次状态、不伪造状态切换 | `PageRecognitionStatusMonitorTest.kt: a read failure leaves lastState, lastOffAt and offNotified unchanged`、`a read failure between two good reads does not fake a transition` | covered | 另有空值/抛异常按未开启处理的用例 |
| 首页状态条「采集断开」与设置页「已授权 · 未连接」的最终文案映射 | 无（`TransactionListScreen.readLedgerStatus`、`SettingsScreen` 内联 Compose） | partial | 状态策略已测，但两个页面各自 inline 读取；没有纯函数 seam，JVM 测不到页面实际显示 |

## 五、截图识别把截图时刻当成交易发生时间

| 场景 | 现有测试 文件:方法 | 判定 | 备注 |
| --- | --- | --- | --- |
| 页面钟点 10:25、截图时间 10:31 → 交易时间取 10:25，`eventTimeSource=ACTUAL`，不要求确认 | `ScreenshotImportPipelineTest.kt: a page clock six minutes before the screenshot still wins`（本次新增） | covered | 同时断言候选的 `capturedAtMs` 保留 10:31，仅作来源证据 |
| 页面「11月19日 20:10」、截图在次日 → 取页面日期，不被截图日期覆盖 | `ScreenshotImportPipelineTest.kt: a plain month day beats capture day inference` | covered | 跨年、中文月日、时区固定各有用例 |
| 页面没有可读时间 → 暂用截图时间，但 `TIME_SOURCE_CAPTURE` 且 `eventTimeNeedsConfirmation=true` | `ScreenshotImportPipelineTest.kt: missing real transaction time falls back to capture time and stays marked` | covered | 兜底与「页面时间」在类型上可区分 |
| 转账详情页打印了三天前的日期 → 取页面日期；页面没有打印时间 → 不猜，置 `TRANSFER_TIME_UNCONFIRMED` | `ScreenshotAuditTransferDetailTest.kt: the page date wins over the capture date`、`a page without a printed time is held for review instead of using the capture time` | covered | 转账详情页与账单列表页走不同分支 |
| 不可能日期或未来日期 → 保持暂定并标记，不静默采用 | `ScreenshotImportPipelineTest.kt: impossible or future month day stays provisional instead of using capture time` | covered | 另有相对时间（昨天/前天）无效时不发明时间的用例 |
| 用户确认/自动入账写账本时保留页面交易时间 | 无（现有 `CaptureReviewMappingTest` 只覆盖 `eventTimeMs==capturedAtMs` 的回退路径） | missing | 见「受阻场景 3」 |

## 本次新增测试（5 个方法，4 个文件）

| 文件 | 方法 | 重建的输入形态 | 断言 |
| --- | --- | --- | --- |
| `ScreenshotImportPipelineTest.kt` | `a page clock six minutes before the screenshot still wins` | 支付宝收款成功页 5 个 OCR 文本块（含 `10:25`），截图时间 10:31 | draft/candidate 取 10:25；capturedAtMs 不变；来源 ACTUAL；无需确认 |
| `UserFeedbackRegressionTest.kt` | `tiny transfer pairs never produce both an expense and an income decision` | 微信聊天截图：0.02 带 `20:21` 分隔、0.01 仅有「按住说话」聊天壳 | 每张图 1 条决策、INCOME、ASK_USER、无 booking、无 EXPENSE 决策 |
| `ScreenshotAuditMerchantTransferTest.kt` | `screen furniture rows above the shop never become the merchant` | 微信支付页：更多/刚刚/转入 在「杭州游卡」上方 | `merchantCandidates == ["杭州游卡"]`，金额 13.00 |
| `AccessibilityPaymentPageDetectorTest.kt` | `uiActionLabelsNextToTheShopAreNotMerchantNames` | 节点树：支付成功/更多/转入/赵一鸣/¥15.24 | 成功页成立，商户只有「赵一鸣」 |
| `AccessibilityPaymentPageDetectorTest.kt` | `englishPaidByBalanceRowIsNotAMerchantName` | 节点树：Payment successful/Paid by Balance/Starbucks/¥15.24 | 成功页成立，商户只有「Starbucks」 |

## 受阻场景（需要产品改动，本 PR 未改）

1. **场景**：同一笔转账被两条通道分别记成支出和收入，现有跨通道去重不会合并，最终两行。
   **卡在哪**：`ScreenshotImportPipeline.crossSourceLedgerMatch` 与 `CrossSourceDuplicatePolicy.findMatchDetailed` 都把方向/类型作为硬匹配条件；`PaymentCardReviewQueue.isDuplicatePending` 对相反方向直接返回 false。测试无法在不改变产品判断的前提下断言「会合并」。
   **需要什么改动**：由产品确定转账对账策略——无订单号时，是否允许相反方向的转账候选进入同一人工复核组，或按转账单号/对方+金额+时间窗配对。牵涉自动入账安全边界，不能在测试里绕过。

2. **场景**：截图解释器路径整页只有「更多」等按钮文字时仍可能把它当商户；OCR 卡片路径的「Paid by Balance」仍可能进商户候选。
   **卡在哪**：`ScreenshotPageInterpreter.merchantName/isMerchantInterference` 使用自己的 `MERCHANT_STOPWORDS`/`MERCHANT_INTERFERENCE`，没有复用共享 `MerchantTextRules`；`MerchantTextRules` 自身也没有英文 `Paid by`/`Balance`。现有新增用例只覆盖了「真商户存在且 UI 文字在上方」和节点路径，无法断言纯 UI 页为空。
   **需要什么改动**：把截图路径并入共享商户规则，并在共享规则中补英文支付方式词。属于识别逻辑变更。

3. **场景**：用户在确认页确认或自动入账后，账本里仍是截图时刻，而不是页面上的 10:25。
   **卡在哪**：`android/app/src/main/java/com/qingheng/app/ui/screen/capture/CaptureReviewMapping.kt:220`：
   `timestamp = candidate.eventTimeMs?.takeIf { it in 1L..CaptureCandidate.MAX_CENTS } ?: candidate.capturedAtMs`。
   `MAX_CENTS = 100_000_000_000L`，而当前 epoch 毫秒约 `1.79e12`，任何真实页面时间都必然越界，于是静默回退到 `capturedAtMs`。现有 `CaptureReviewMappingTest` 的候选都没有传 `eventTimeMs`，也没有断言 `entity.timestamp`，所以这条映射从未被验证。
   **需要什么改动**：把金额上限换成时间合理性上限（例如 `1L..now + 允许偏差`），或直接信任解释器已标注来源的 `eventTimeMs`。这是产品逻辑修复。

## 验证

- CI 定义：`.github/workflows/android-build.yml`。测试任务之前有 `Prepare on-device ASR model`，本地需要先准备 `android/app/libs/sherpa-onnx-static-link-onnxruntime-1.13.5.aar`（本次复用另一个 checkout 的同版本文件，`sha256=508b79be1aeef3cbb92b8d4325b9b1dad0fa9a4eb1991de0d3d1826b8a09c358`、37749854 字节，与 `download-asr-model.sh` 一致）。
- 命令（在 `android/` 下，与 CI 的 `testDebugUnitTest` 任务一致）：
  `gradlew.bat --no-daemon --max-workers=2 --stacktrace -Dorg.gradle.jvmargs="-Xmx4g -Dfile.encoding=UTF-8" -PopenMarginScreenshotWatcher=true testDebugUnitTest`
  PowerShell 下需加 `--%`，否则 `-Dorg.gradle.jvmargs="-Xmx4g ..."` 会被拆成任务名。CI 另带 `-PopenMarginBuildStamp` 和 `assembleDebug`，本次未跑打包。
- 完整套件本机结果（Windows 10）：`2314 tests completed, 53 failed, 1 skipped`。
  53 个失败全部位于本次未改动的存储/队列测试（`CaptureCandidateStoreSafetyTest`、`PaymentCardReviewQueueTest`、`Screenshot*Store*`、`CaptureIgnore*` 等），失败形态统一为“写入第二条时候选只剩一条”。
  根因：`CaptureCandidateStore.replaceFileAtomically` 使用 `File.renameTo(target)`；Windows 上目标文件已存在时 `renameTo` 返回 false（Linux 会覆盖）。本机 JDK 21 实测 `renameTo returned false`、目标内容保持旧值，所以任何第二次写索引都会返回 `STORAGE_UNAVAILABLE`。基线提交 b2298e0a 的 `Build Android APK` 在 ubuntu CI 上通过，说明这是 Windows 本机 JVM 测试的既有环境问题，不是本 PR 引入。
- 本次改动的 4 个测试类单独运行：`86 tests completed, 0 failed`，含下面 5 个新增用例（XML 中已确认实际执行，不是被过滤跳过）。
- 未验证：Android 真机/模拟器上的截图取词、通知监听、权限页与首页状态展示；本 PR 只覆盖纯 JVM 逻辑。
