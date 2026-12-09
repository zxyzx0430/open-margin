# 文档索引（docs/INDEX.md）

> 盘点日期：2026-12-09；范围：仓库内全部 142 个 Markdown 文档（docs/ 122、evals/ 11、根目录与其它目录 9）。
> 分类依据不是标题，而是文档内写的版本/日期，以及对当前代码的抽查结果。
> 包名说明：2026-12 起 Android 包名已从 `com.bookkeeping.app` 改为 `com.qingheng.app`；旧文档里的 `com.bookkeeping.app` / `com/bookkeeping/app` 路径请按新包名读取。
> 维护规则：新增或大改文档时同步更新本表；`current` 之外的内容不得当作实现依据。

## 改代码前先读这三份

1. `README.md`：项目是什么、怎么跑、当前能力与测试入口。
2. `docs/PRD.md`：owner 指定的唯一产品活文档，产品边界与当前 cut 以它为准（注意它仍是 DRAFT）。
3. `docs/DESIGN_SYSTEM.md`：UI/动效/颜色/圆角的唯一视觉标准。

按领域补充：MCP 或后端写接口读 `docs/MCP_V120_COMPATIBILITY.md`；导入导出读 `docs/IMPORT_EXPORT_SHEET.md`；部署读 `docs/DEPLOY_VPS.md` / `docs/DEPLOY_WINDOWS.md`；评测读 `evals/README.md`。

## 分类统计

| 类别 | 数量 |
| --- | ---: |
| current | 32 |
| historical | 82 |
| evidence | 27 |
| unknown | 1 |
| **合计** | **142** |

## current（仍在生效的事实源）

| 路径 | 类别 | 一句话说明 | 取代它的文件或代码位置 |
| --- | --- | --- | --- |
| `android/README.md` | current | Android 客户端来源、构建命令与签名说明 | —（事实源） |
| `deploy/feedback-server/README.md` | current | 反馈接收服务部署与源文件一致性要求 | —（事实源） |
| `deploy/installer/README.md` | current | latest.json 更新清单与 publish_latest.py 的发布流程 | —（事实源） |
| `deploy/ops/README.md` | current | 定时任务与运维告警（清理、健康检查） | —（事实源） |
| `deploy/windows/setup/README.md` | current | Windows 一键部署引擎、CLI 与安装器入口 | —（事实源） |
| `docs/ANDROID_LANGUAGE.md` | current | App 中英文切换的存储与覆盖范围 | —（事实源） |
| `docs/ANDROID_UPDATES.md` | current | 版本号规则与 GitHub Release 更新检查；标题停在 v1.2.0-RC8，且未覆盖现行 latest.json 站点更新路径 | —（事实源；latest.json 流程见 deploy/installer/README.md） |
| `docs/AUDIO_FOCUS_AND_QR_ENTRY.md` | current | 录音音频焦点/AEC 回退与电脑配对扫码入口 | —（事实源） |
| `docs/BRAND_NAME.md` | current | 清衡/Open Margin 命名与兼容规则 | —（事实源） |
| `docs/CALENDAR_LIST_DRAWER.md` | current | 日历下方账单列表抽屉的展示与吸附规则 | —（事实源） |
| `docs/DEPLOY_VPS.md` | current | VPS/Linux Docker 部署、更新、备份恢复 | —（事实源） |
| `docs/DEPLOY_WINDOWS.md` | current | Windows 一键安装与私有 CLI 部署、升级、验收状态 | —（事实源） |
| `docs/DESIGN_SYSTEM.md` | current | 设计规范 v3.0：颜色/圆角/字体/动效 token 与迁移约束 | —（事实源） |
| `docs/DUPLICATE_AND_ACCOUNT.md` | current | 保存前疑似重复提示与账户字段 | —（事实源） |
| `docs/IMPORT_EXPORT_SHEET.md` | current | 导入/导出面板流程与 12 字段 CSV/XLSX 契约 | —（事实源） |
| `docs/LIST_ACCOUNT_FEEDBACK.md` | current | 列表副标题、保存反馈时序与新增行高亮 | —（事实源） |
| `docs/MCP_V120_COMPATIBILITY.md` | current | MCP 47 工具（18 读/29 写）、scope、查询/写入/备份语义；标题停在 v1.2.0，内容已更新到 2026-12 | —（事实源） |
| `docs/ONBOARDING.md` | current | 五页新手引导、状态持久化与权限入口；文件路径仍是旧包名 com.bookkeeping.app | —（事实源） |
| `docs/PRD.md` | current | 唯一产品活文档（DRAFT v13，2026-12-04）：产品边界、战略、动效 cut 与 AC | —（事实源，owner 指定） |
| `docs/SCANNER_LOOK.md` | current | 扫码页布局、ZXing 取景框与配对交互 | —（事实源） |
| `docs/SINGLE_SOURCE_OPERATIONS.md` | current | 单代码源维护、发布门禁与回滚规则 | —（事实源） |
| `docs/SYNC_SETTINGS_PAGE.md` | current | 独立同步设置页的信息层级与安全边界 | —（事实源） |
| `docs/V1494_LEDGER_CATALOG.md` | current | v1.49.4 标签与二级分类数据层、迁移与同步载荷 | —（事实源） |
| `docs/VOICE_ASR_ENGINE.md` | current | 本地 sherpa-onnx 流式 ASR 选型、chunk-16 与交付流程；路径旧包名 | —（事实源） |
| `docs/VOICE_ENGLISH_PARSER.md` | current | 英文口述账单解析支持的句式与边界；路径旧包名 | —（事实源） |
| `docs/VOICE_PANEL_EDIT.md` | current | 语音面板按住即录、冻结/替换与交付状态机；路径旧包名 | —（事实源） |
| `evals/GENERALIZATION_PROTOCOL.md` | current | 泛化与自动采集非回归协议、P0 门禁 | —（事实源） |
| `evals/README.md` | current | 评测套件运行方式、评分与冻结语料说明 | —（事实源） |
| `README.en.md` | current | 英文项目总览，与 README.md 对应；同样存在 MCP 工具数 46/47 的偏差 | —（事实源） |
| `README.md` | current | 项目总览、功能清单、快速开始与测试入口；MCP 工具表写 46 个，代码实际 47（漏 set_category_parent） | —（事实源） |
| `SECURITY.md` | current | 安全边界：密钥、反向代理、MCP OAuth、漏洞上报 | —（事实源） |
| `THIRD_PARTY.md` | current | 第三方许可证与署名（Wallos GPL-3.0、Seamless MIT 等） | —（事实源） |

## historical（历史方案/发布说明，已被取代）

| 路径 | 类别 | 一句话说明 | 取代它的文件或代码位置 |
| --- | --- | --- | --- |
| `docs/ANDROID_CLASSIFICATION_AND_LEARNING_SPEC.md` | historical | 2026-11-16 分类与学习设计规格（v1.2.0-rc.10 基线） | android/app/src/main/java/com/qingheng/app/capture/；分类目录代码 |
| `docs/ANDROID_SCAN_EVIDENCE_AND_BATCH_IMPORT_SPEC.md` | historical | 扫描原图归档、截图批量导入与时间待确认设计 | android/app/src/main/java/com/qingheng/app/capture/screenshot/ |
| `docs/ANDROID_UI_REFRESH_AND_WECHAT_IMPORT_PLAN.md` | historical | 2026-11-14 UI 重构与微信账单/商户图标提取调研报告 | android/app/src/main/java/com/qingheng/app/ui/；billimport/ |
| `docs/CALENDAR_ALIGNMENT.md` | historical | 日历标题与日历网格对齐修复记录 | ui/screen/calendar/CalendarScreen.kt；ui/theme/Type.kt |
| `docs/CATALOG_SYNC_PLAN.md` | historical | 分类/标签目录双向同步方案（2026-12-06 待评审） | backend/catalog_sync.py；android/.../sync/CatalogSyncClient.kt |
| `docs/COMPACT_ADD_DIALOG.md` | historical | 旧 AlertDialog 紧凑单屏布局说明 | android/.../ui/screen/transactions/AddTransactionDialog.kt（现为底部面板） |
| `docs/CSV_OPTIONAL_COLUMNS_PLAN.md` | historical | 8+4 可选列 CSV 方案（只出方案） | docs/IMPORT_EXPORT_SHEET.md；billexport/BillExportFields.kt；backend/app_csv_export.py |
| `docs/daily-chart-height-native-nav-20261012.md` | historical | Wallos 日消费图表高度与导航一致性修复记录 | deploy/wallos-extension/expenses.php；daily-spend-chart-v2.js |
| `docs/daily-chart-live-interaction-fix-20261011.md` | historical | 日消费图表交互回归修复记录 | deploy/wallos-extension/daily-spend-chart-v2.js；service-worker.php |
| `docs/daily-exclusion-reconciliation-20261012.md` | historical | 日支出排除与对账透明化修复记录 | deploy/wallos-extension/expenses.php；ledger-common.php |
| `docs/daily-spend-chart-20261011.md` | historical | 日消费图表替换方案（2026-10-11） | deploy/wallos-extension/daily-spend-chart-v2.js |
| `docs/EN_ADD_DIALOG_OVERFLOW.md` | historical | 英文新建账单对话框溢出修复记录 | i18n/EnglishUiText.kt；AddTransactionDialog.kt |
| `docs/EN_BILLS_OVERFLOW.md` | historical | 英文账单/导入导出溢出修复记录 | i18n/EnglishUiText.kt；账单与导入导出界面 |
| `docs/EN_BUDGET_OVERFLOW.md` | historical | 英文预算页溢出修复记录 | i18n/EnglishUiText.kt；预算页 |
| `docs/EN_I18N_SWEEP.md` | historical | 英文 UI 残留翻译清扫记录 | i18n/EnglishUiText.kt |
| `docs/EN_OVERFLOW_AUDIT.md` | historical | 英文 UI 溢出审计（日历/列表） | 当前日历与账单页面代码 |
| `docs/EN_STATS_VOICE.md` | historical | 英文统计页与语音面板排版修复记录 | 当前统计页与语音面板代码 |
| `docs/fix-live-ledger-promotions-2026-10.md` | historical | 未领取促销与空账本页面修复记录 | Android 解析器；deploy/wallos-extension/ |
| `docs/FRONTEND_V3_CLEAR_CHROME.md` | historical | V3 浮动导航材质调整记录 | docs/DESIGN_SYSTEM.md；ui/theme/ |
| `docs/FRONTEND_V3_MOTION_PERFORMANCE.md` | historical | V3 P6 动效性能记录 | docs/DESIGN_SYSTEM.md；QingMotionTokens.kt |
| `docs/FRONTEND_V3_P2_P4_PREVIEW.md` | historical | V3 P2–P4 前端预览迁移说明 | docs/DESIGN_SYSTEM.md；当前页面实现 |
| `docs/FRONTEND_V3_P7_PERFORMANCE.md` | historical | V3 P7 性能通过记录 | docs/DESIGN_SYSTEM.md；当前页面实现 |
| `docs/FRONTEND_V3_P8_NAV_SCROLL.md` | historical | V3 P8 浮动导航与账本滚动修复记录 | docs/DESIGN_SYSTEM.md；当前页面实现 |
| `docs/FRONTEND_V4_PERFORMANCE.md` | historical | V4 性能测量方法（未合入 main） | feat/frontend-v4 分支；当前事实源为 docs/DESIGN_SYSTEM.md |
| `docs/FRONTEND_V4_PLAN.md` | historical | V4 设计契约（未合入 main） | feat/frontend-v4 分支；当前事实源为 docs/DESIGN_SYSTEM.md |
| `docs/HUAYOUPU_LEDGER_BENCHMARK_AND_PORTING_SPEC.md` | historical | huayoupu-ledger 对标拆解与移植规格（未采纳） | android/app/src/main/java/com/qingheng/app/capture/ |
| `docs/income-dynamic-fx-subscriptions-20261012.md` | historical | 收入方向与 Wallos 动态汇率订阅修复记录 | backend/wallos_ledger.py；deploy/wallos-extension/ |
| `docs/LEDGER_AMOUNT_POLICY_PLAN.md` | historical | 预算与统计金额口径统一方案（只出方案） | data/ledger/LedgerTotals.kt；ui/screen/stats/StatsViewModel.kt |
| `docs/MOTION_JOURNEYS_PREVIEW.md` | historical | 用户旅程动效测试包说明（旧预览包） | docs/DESIGN_SYSTEM.md；QingMotionTokens.kt |
| `docs/P0_FRONTEND_BASELINE.md` | historical | P0 前端基线审计（颜色/形状字面量盘点） | docs/DESIGN_SYSTEM.md；ui/theme/ |
| `docs/P1_FRONTEND_PREVIEW.md` | historical | P1 预览迁移说明 | docs/DESIGN_SYSTEM.md；ui/theme/ |
| `docs/PRODUCT_ITERATION_ROADMAP.md` | historical | 逐版本产品迭代路线图讨论稿（v0.3） | docs/PRD.md（owner 2026-12-04 指定唯一活文档） |
| `docs/RELEASE_V1.2.0_CANDIDATE.md` | historical | v1.2.0 集成验收与发布门禁（文档自身已标注历史） | README.md；当前版本代码 |
| `docs/RELEASE_v1.49.4.md` | historical | v1.49.4 出包 Runbook（版本/签名基线） | deploy/installer/README.md；.github/workflows/windows-setup-installer.yml |
| `docs/ROADMAP.md` | historical | 长期路线图（v1.42–v1.46 回顾与 v1.47 计划） | docs/PRD.md |
| `docs/single-repository-consolidation-20261012.md` | historical | 双仓库合并为唯一公开代码源的实施清单 | docs/SINGLE_SOURCE_OPERATIONS.md |
| `docs/sqlite-wal-backup-hardening.md` | historical | WAL 模式 SQLite 备份硬化修复记录 | deploy/backup.py；backend/test_backup_regression.py |
| `docs/STABLE_BASELINE.md` | historical | 2026-11-05 稳定使用与开发基线（Android 1.2.0 / versionCode 11） | README.md；.github/workflows/；当前代码（1.49.7） |
| `docs/superpowers/specs/2026-11-19-windows-ledger-auto-login-design.md` | historical | Windows 账本自动打开与登录设计（已实现） | deploy/windows/setup/lib/CredentialManager.ps1 |
| `docs/ui-highlight-remove-reconciliation-20261011.md` | historical | 日图表选中高亮与对账功能下线记录 | deploy/wallos-extension/expenses.php；daily-spend-chart-v2.js |
| `docs/ui-polish-v15.md` | historical | Wallos V1.5 UI 打磨（文档自身已标注退役） | deploy/wallos-extension/ |
| `docs/ui-refinement-v152.md` | historical | V1.5.2 UI 细化记录 | 当前 Android UI 代码 |
| `docs/UI_UX_AUDIT.md` | historical | 2026-11-14 Android UI/UX 与视觉质量审计 | docs/DESIGN_SYSTEM.md；当前 UI 代码 |
| `docs/v1.46-dev-plan-20261124.md` | historical | V1.46 开发文档（已定稿并发布） | 订阅/统计/备份的当前实现代码 |
| `docs/V1_2_0_RC10_RELEASE_NOTES.md` | historical | v1.2.0-rc.10 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_0_RC11_RELEASE_NOTES.md` | historical | v1.2.0-rc.11 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_0_RC12_RELEASE_NOTES.md` | historical | v1.2.0-rc.12 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_0_RELEASE_NOTES.md` | historical | v1.2.0 正式版发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_1_RELEASE_NOTES.md` | historical | v1.2.1 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_2_RELEASE_NOTES.md` | historical | v1.2.2 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_3_RELEASE_NOTES.md` | historical | v1.2.3 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_4_RELEASE_NOTES.md` | historical | v1.2.4 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_2_5_RELEASE_NOTES.md` | historical | v1.2.5 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_33_NOTES.md` | historical | v1.33 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_34_NOTES.md` | historical | v1.34 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_35_NOTES.md` | historical | v1.35 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_36_NOTES.md` | historical | v1.36 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_37_NOTES.md` | historical | v1.37 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_38_NOTES.md` | historical | v1.38 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_39_NOTES.md` | historical | v1.39 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_0_WINDOWS_SETUP_RELEASE_NOTES.md` | historical | v1.3.0 Windows 一键部署预发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_1_RC3_NOTES.md` | historical | v1.3.1-rc.3 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_1_RC4_NOTES.md` | historical | v1.3.1-rc.4 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_1_RC5_NOTES.md` | historical | v1.3.1-rc.5 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_1_RC6_NOTES.md` | historical | v1.3.1-rc.6 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_1_RELEASE_NOTES.md` | historical | v1.3.1 发布说明（语音记账主线） | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_1_WINDOWS_SETUP_RELEASE_NOTES.md` | historical | v1.3.1 Windows 一键部署验证状态 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_3_2_NOTES.md` | historical | v1.32 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_40_NOTES.md` | historical | v1.40 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_41_NOTES.md` | historical | v1.41 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_42_NOTES.md` | historical | v1.42 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_43_NOTES.md` | historical | v1.43 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_44_NOTES.md` | historical | v1.44 发布说明 | README.md；后续版本发布说明；当前版本代码 1.49.7 |
| `docs/V1_47_8_CAPTURE_PLAN.md` | historical | v1.47.8 被动采集证据与反馈修复计划（已实现） | android/app/src/main/java/com/qingheng/app/capture/screenshot/ |
| `docs/V1_48_4_RELEASE_NOTES.md` | historical | v1.48.4 Android 更新说明 | README.md；后续版本发布说明（当前 1.49.7） |
| `docs/wallos-forecast-labels-20261012.md` | historical | Wallos 预测标签口径校正记录 | deploy/wallos-extension/stats.php |
| `docs/wallos-integration-v14.md` | historical | Wallos v1.4 Daily Ledger 集成（文档自身已标注退役） | deploy/wallos-extension/ |
| `docs/wallos-mobile-modal-fix-20261012.md` | historical | Wallos 移动端弹窗与日历视觉修复记录 | deploy/wallos-extension/calendar.php；ui-unified.css |
| `docs/wallos-native-finance-v2-20261012.md` | historical | Wallos 原生财务融合 v2 实现记录 | backend/wallos_ledger.py；deploy/wallos-extension/ |
| `docs/WINDOWS_MCP_ARCHITECTURE.md` | historical | Windows MCP 接入架构 RFC（云端隧道未实现） | backend/mcp_stdio.py；docs/MCP_V120_COMPATIBILITY.md |
| `docs/WINDOWS_ONE_CLICK_DEPLOYMENT_PLAN.md` | historical | Windows 一键部署详细实施计划（已实现） | docs/DEPLOY_WINDOWS.md；deploy/windows/setup/ |
| `docs/WINDOWS_PRIVATE_FIRST_CONNECTION.md` | historical | v1.3.0 Windows 首次连接（远程/私有同步）说明 | docs/DEPLOY_WINDOWS.md |

## evidence（证据/验收/审计，保留但不是事实源）

| 路径 | 类别 | 一句话说明 | 取代它的文件或代码位置 |
| --- | --- | --- | --- |
| `docs/ACCEPTANCE.md` | evidence | 2026-10-09 预发布验收报告（隔离 Compose 烟测与许可证核查） | —（仅证据） |
| `docs/ANDROID16_ACCESSIBILITY_VALIDATION.md` | evidence | Android 16 无障碍健康检测验收步骤与真机清单 | —（仅证据） |
| `docs/CODEX_WINDOWS_CLEANROOM_TEST.md` | evidence | Windows 零记忆陌生用户部署测试 Prompt | —（仅证据） |
| `docs/evidence/2026-12-06-ac12-scope-matrix/README.md` | evidence | AC-12 只读 scope 拒绝矩阵证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-ac13-undo/README.md` | evidence | AC-13 撤销（批量写/导入/删除）证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-ac14-tags-mcp/README.md` | evidence | AC-14 MCP 标签工具证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-ac3-ledger-filters/README.md` | evidence | AC-3 账本日期区间与商户筛选证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-chain2a-transaction-query/README.md` | evidence | 链 2A MCP/HTTP 查询同语义证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-chain2b-context-batch-audit/README.md` | evidence | 链 2B 上下文/批量写入/调用审计证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-chain3-category-merchant-rules/README.md` | evidence | 链 3 分类 CRUD 与商户规则证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-chain4-import-export-backup/README.md` | evidence | 链 4 导入/导出/备份/WebDAV 证据索引 | —（仅证据） |
| `docs/evidence/2026-12-06-mcp-custom-category-writes/README.md` | evidence | MCP 手写/批量写接受自定义分类的补口证据 | —（仅证据） |
| `docs/expense-functional-review-20261012.md` | evidence | Wallos 支出页与 Finance 汇总的功能/口径审查 | —（仅证据） |
| `docs/finance-trend-click-glow-acceptance-20261012.md` | evidence | 消费趋势图点击高亮验收与根因修复记录 | —（仅证据） |
| `docs/functional-audit-2026-10.md` | evidence | 2026-10-09 个人财务系统功能审计与修复验证 | —（仅证据） |
| `docs/OEM_ROM_ADAPTATION_CHECKLIST.md` | evidence | 国产 ROM（Android 13–16）逐项自检清单，待真机执行 | —（仅证据） |
| `docs/screenshot-acceptance-checklist.md` | evidence | 截图采集真机验收操作手册（需执行人填结果） | —（仅证据） |
| `docs/V1_2_0_CAPTURE_AND_IMPORT_REPORT_2026-11-15.md` | evidence | v1.2.0 采集与导入收尾报告（含证据等级说明） | —（仅证据） |
| `evals/BLOCKING_MONEY_AUDIT.md` | evidence | 已退役的阻塞性金额缺陷回归审计 | —（仅证据） |
| `evals/LONG_TAIL_RELIABILITY.md` | evidence | 长尾证据与重复安全跟进报告 | —（仅证据） |
| `evals/NEXT_ROI_CYCLE.md` | evidence | 下一 ROI 周期的回执/采集语义变更与约束 | —（仅证据） |
| `evals/RECEIPT_SEMANTICS_ACCEPTANCE.md` | evidence | 回执字段语义与严格回归验收 | —（仅证据） |
| `evals/reports/baseline_v1.48.1.md` | evidence | v1.48.1 评测基线报告 | —（仅证据） |
| `evals/ROI_CAPTURE_AUDIT_20261130.md` | evidence | 2026-11-30 ROI 采集审计（Dev-only） | —（仅证据） |
| `evals/STRESS_RED_TEAM_LEDGER.md` | evidence | 账本重复安全红队静态追踪 | —（仅证据） |
| `evals/STRESS_RED_TEAM_MONEY.md` | evidence | 金额与证据处理红队静态追踪 | —（仅证据） |
| `evals/STRESS_RELIABILITY_CYCLE.md` | evidence | 采集可靠性压力循环（1200 例 + 30 天模拟） | —（仅证据） |

## unknown（与当前代码对不上或无法判断）

| 路径 | 类别 | 一句话说明 | 取代它的文件或代码位置 |
| --- | --- | --- | --- |
| `docs/WRITE_FAILURE_RECEIPTS_PLAN.md` | unknown | 写失败回执方案（2026-12-06，只出方案；代码中无 WriteReceipt/journal） | 无（未实现，待 owner 决定） |
