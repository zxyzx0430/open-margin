# 清衡 · Open Margin — 产品 PRD（活文档）

> **本文件是唯一活文档**（owner 2026-12-04 指定）。`docs/ROADMAP.md` 与 `docs/PRODUCT_ITERATION_ROADMAP.md` 降级为背景资料，不再作为开发依据。
> **PM review 段落优先**：当本文件其他部分与 `## PM review` 冲突时，以 PM review 为准。
> 状态：DRAFT（v13，2026-12-04 修订），等待 owner 批准 ship。
> v4 相比 v3：**产品边界按 owner 2026-12-04 决定改写——不再限制内置 AI**；新增「构想池」并纳入本地 VLM OCR，构想合并进本文件，不再单独建文档。
> v5 相比 v4：OCR 构想记录 owner「坐标走重写」的决定（量级升级为换核心架构）；**新增 §3.2 内置 AI 管账构想**，核实出后端已有 30 个 MCP 工具可直接复用。
> v6 相比 v5：owner 拍定内置 AI 两条岔路——**手机本地 AI** + **软删除撤销**；据此改写 §3.2.3/§3.2.5/§3.2.6，并给出「先做只读第一档」的切法建议。
> v7 相比 v6：模型来源定为**用户自备 API Key**；新增 §3.2.8，列出内置免费额度的四项代价（尤其会推翻 README:78 的数据承诺），建议先不做。
> v8 相比 v7：owner 拍定**不做内置免费额度**，以后有赞助商再走赞助商路线；§3.2.8 据此改写，四项代价保留作为将来谈赞助商时的检查清单。
> v9 相比 v8：新增 **§4b Cut 20261204b 动效统一与铺满**（owner 2026-12-04 定「先收再铺」，真机验收由 owner 本人执行）。status 仍为 DRAFT，等 owner 批准 ship。
> v10 相比 v9：按 QA 提出的职责分离，**重划 §4b 的 AC 判定人**——AC-1/2/3/6 归 Start QA（实现方不得自验），AC-4/5 拆为「结构性存在性（QA）」+「手感（owner）」。同时加严 AC-2（须判基线差异逐条处理，不只判最后一致）与 AC-6（两个 run 链接缺一不可）。
> v11 相比 v10：AC-MOTION-3 按 Start QA 的三档改法重写——代码层（必判）/ 模拟器截图（可选补充）/ 真机行为（并入 AC-7），明确三档不得合并成一个「已验收」。
> v12 相比 v11：**新增 §4b.1 每区清单**（AC-4 原本只写「九个区各有指定动效」却没定义是哪些，EL 因此无法推进——这是 cut 的缺陷，已补 23 条可核对项）。**AC-3 范围按四类形态重写**：A 裸字面量 / B 默认 spec 组件 / C 滚动动画 / D 手势修饰符，四类各判各的，只做 A 类判未通过；原「17 个文件」口径作废。**AC-6 同步加严**：守门检查只挡 A 类判覆盖不足。**版本口径更正**：本 cut 随 `v1.49.1` 走，且正式发版 `versionCode` 必须 71→72（主通道只认 code）。
> v13 相比 v12：**AC-3 加两条附注**。① reduceMotion 不得以删除信息为代价——`VoiceFab` 按压进度环在动画缩放为 0 时不能瞬间满格、也不能整块去掉，必须是离散步进或替代提示，并新增行为验收「长按不足 0.75 秒不触发、满 0.75 秒触发」。② **D 类口径从「按辅助函数名枚举」改为「按输出形态枚举」**（`withFrameNanos` / `Animatable.snapTo` / 顶层 `animate(` / `rememberInfiniteTransition`）——原口径只认 `qingPressFeedback(`，导致 `VoiceFab.kt:117-147` 从未进入扫描。同类漏记 2026-12-04 已出现两次（另一次是 `DailyBarChart.kt:156` 的 `animateTo` 参数里嵌 `tween`）。**基线随之更正为 D=1、并集 16 点 / 10 文件。**

---

## PM review

- **内置 AI 管账的两条岔路已定（owner 2026-12-04）**：路线 = **手机本地 AI**（全覆盖，接受重做工具层）；不可逆操作 = **软删除 + 撤销**。详见 §3.2.3、§3.2.5。
- **模型来源已定：用户自备 API Key，不做内置免费额度**（owner 2026-12-04）。以后若有赞助商，再走赞助商路线。参考蜜蜂记账——它的 AI 接的是第三方模型（智谱 GLM-4 + 赞助方 CrazyToken），成本不由自己扛，正是赞助商模式的现成样本。见 §3.2.8。
- **建议切法**：先只切第 1 档（只读 8 个工具）做一个 cut，验证交互与模型调用通了，再上写能力和软删除。见 §3.2.7。
- **本地 VLM OCR 仍是构想**：owner 已定「坐标走重写」，这使它从「加个引擎」变成「换核心解析架构」，季级工程。**真机 PoC 出结果前不建议排期**，见 §3.1。
- **产品边界已按 owner 决定放开**：原「不内置 LLM」约束**作废**。新口径见 §1。已同步修改 `PRODUCT_ITERATION_ROADMAP.md` 与 `ANDROID_CLASSIFICATION_AND_LEARNING_SPEC.md` 中与之冲突的四处表述。
- **生产后端追平**（Cut 20261204）仍在等 owner 决定是否部署，内容见 §4。
- **动效统一已立 cut（§4b，owner 2026-12-04 决定「先收再铺」）**。核出四套并行参数、文档与代码已不一致（standard 文档 1.0/400 vs 代码 0.92/400）。**真机验收由 owner 本人执行**（AC-MOTION-7），这是唯一能判手感的一条。

---

## 1. 产品边界（owner 2026-12-04 修订）

**清衡不限制内置 AI。** 是否内置、内置什么、什么时候内置，由产品需要和用户选择决定，不设禁令。

仍然成立的三条（这是承诺，不是限制）：

- **本地优先**：能本地做的事不上云。
- **不经清衡服务器**：用户的账本数据不经过开发者服务器。
- **可关闭**：任何 AI 能力默认关闭，用户可自行开启或退回。

> **变更记录**：此前 `PRODUCT_ITERATION_ROADMAP.md:11` 与 `ANDROID_CLASSIFICATION_AND_LEARNING_SPEC.md:26/45/340/530` 写有「不内置 LLM」的约束，owner 于 2026-12-04 明确该约束不保留，已改写。

---

## 2. 长期战略（保持不变）

让用户拥有、掌握并能利用自己的财务数据。A 采集与 B 记录可靠性是可信底座，C 的价值可由**外部 AI 客户端通过清衡 MCP** 实现，也可由**内置能力**实现——两条路都开着。

---

## 3. 构想池

> 构想的定义：**记下来但不代表答应做。** 本文件不收未成型的想法到别处，避免文档分裂。

### 3.1 本地大模型 OCR（Xiaomi-OCR-0）

**状态：构想，未立项。** 提出人：Owner（2026-12-04）。

#### 3.1.1 一句话

把小米开源的 **Xiaomi-OCR-0（0.8B 视觉语言模型）** 做成**可选配置**：用户自己决定下不下这个模型；装了用它识别，没装走现有的 Paddle OCR / ML Kit。

#### 3.1.2 模型事实（已核实）

| 项 | 事实 |
|---|---|
| 参数量 | 0.8B，基座 Qwen3.5-0.8B |
| 类型 | **VLM**（视觉语言模型），不是传统 OCR |
| 输出 | Markdown / LaTeX / **JSON**（发票、收据、卡证、表单字段抽取） |
| 许可 | **Apache-2.0**（与 GPL-3.0 的清衡兼容，不构成障碍） |
| 权重格式 | HF 原始 / 社区 GGUF（Q3_K_L 到 Q6_K、BF16）/ NInfer |
| 体积 | BF16 GGUF 约 **1.8 GB**（含视觉投影器）；量化版未核实到准确数字 |
| 推理框架 | SGLang / vLLM / Ollama（实验性）/ 社区 llama.cpp GGUF |
| Android 部署路径 | **官方未提供** |
| ONNX 导出 | **无**（现有 Paddle 链路是 ONNX Runtime） |
| 逐行坐标 | **无**（VLM 输出全文，不给 bounding box） |

来源：[GitHub](https://github.com/xiaomi-research/Xiaomi-OCR-0) · [模型卡](https://huggingface.co/xiaomi-research/Xiaomi-OCR-0/blob/main/README_zh.md) · [IT之家](https://www.ithome.com/1/020/346.htm)

#### 3.1.3 四个硬约束（代码事实核对基准 `96c643c7`）

1. **它不给逐行坐标——这条决定成败。**
   `ScreenshotPageInterpreter.kt` 有 **2332 行、38 处**读 `.top / .left / .right / .bottom`，`hasGeometry()`（`:1458`）直接拿坐标判断「是不是同一张卡」。
   换上 VLM，坐标全丢。后果二选一：**只换识别** → 退化成「无几何」分支，准确率可能下降；**连解析一起换** → 让它直接吐结构化 JSON，绕过 2332 行解释器，那是**重写核心**。
   补充：`ScreenshotImportPipeline.kt` 坐标依赖 **0 处**，`TextBlock.hasBounds`（`ScreenshotImportModels.kt:36`）已为「无坐标」留了降级设计——但**该降级路径的准确率从未被验证**。

2. **1.8 GB 只能运行时下载，而现在没有这套基础设施。**
   当前 APK **124 MB**，`abiFilters` 只打 `arm64-v8a`（`build.gradle.kts:46-47`）。现有 71 MB ASR 模型是**构建时**由 `download-asr-model.sh` 拉进 `assets/`，不是运行时下载。app 内没有下载器、配额管理、版本升级/卸载链路。
   可复用：`UpdateInstallFlow.kt:34-57` 已有 **Range 断点续传**实现。

3. **延迟不在一个量级。**
   现有实测（**API 30 x86_64 模拟器，非真机**）：首次 OCR 719 ms，暖态中位数/P95 464/559 ms（`HUAYOUPU_LEDGER_BENCHMARK_AND_PORTING_SPEC.md:86-87`）。0.8B VLM 在手机上是**秒级**且吃内存。

4. **官方没有 Android 路径。**
   只有 SGLang / vLLM / Ollama。要上 Android 须自行移植 llama.cpp、选量化、封装 JNI、管内存。**这是最大且最不确定的工作量。**

#### 3.1.4 要挑战的前提

Owner 的说法是「有了这个，识别就变得简单很多」。但按现有文档，**OCR 不是当前瓶颈**：

> 商户精确匹配只有 4/9，说明 **OCR 不能单独承担商户名准确性**；商户名应优先用页面文本/现有通知字段，OCR 补金额/订单号/时间。
> —— `HUAYOUPU_LEDGER_BENCHMARK_AND_PORTING_SPEC.md:91`

`evals/known_defects.json` 里唯一登记的缺陷也是**冲突判定**（两份金额没检出冲突），属解释层，不是识别层。

**所以真问题可能是：换引擎提的是「字认得准」，而清衡卡的是「页读得懂」。**
若价值在后者（直接出结构化 JSON），值得做，但要按**换架构**立项；若只是前者，收益可能不如预期。

#### 3.1.5 若要往下走，先答六个问题

每一个都可能是「不值得做」的理由：

1. **坐标怎么办？** —— **owner 2026-12-04 已答：走重写。** 即接受「连解析层一起换」的路线（让它直接输出结构化 JSON，绕过 2332 行的 `ScreenshotPageInterpreter`），不做「只换识别、坐标丢失降级」这条。**注意：这使本构想的量级从「加个引擎」变成「换核心解析架构」**，工作量与风险都按后者估。
2. **Android 上到底能不能跑？** 需要真机 PoC，查文档回答不了。
3. **多慢不能接受？** 用户等结果的容忍上限，需 Owner 定数。
4. **1.8 GB 谁出存储？** 低端机、下载失败、换机怎么办？
5. **装了之后准确率真的更高吗？** 用 `evals/datasets/02_screenshot_import_routing.jsonl`（**116 例**，截图导入路由）跑对照，全量 612 例见 `evals/datasets/`。不能只看榜单。
6. **产品卖点是什么？** 纯本地、不联网、不上传——这是它相对云端 OCR 的唯一结构性优势。

#### 3.1.6 如果做，大概长什么样（讨论用，非设计）

```
设置 → 识别引擎
  ○ 标准（默认，随包内置，快）
  ○ 增强（需下载 1.8 GB，更准但更慢）
      [ 下载 ]  未安装 / 下载中 43% / 已安装 1.8 GB  [ 删除 ]
```

默认关闭、纯本地、可随时退回、不破坏历史数据。现有 `OcrEngine` 接口（`OcrEngine.kt:30-34`）是插拔式的，加第三个引擎**架构上不用动**。

#### 3.1.7 我的判断

**值得记下来，现在不值得做。**
模型本身是第一梯队、Apache-2.0、方向没错；但它撞了「不给坐标」、没有 Android 路径、体积是现有 APK 的 15 倍、速度慢一个数量级，而「OCR 不准」并不是当前最痛的点。
**它更像「等 Android 端 VLM 推理成熟了再说」的技术储备。**

> **owner 已选「重写」之后，本节结论要重新读**：既然走重写解析层，那 §3.1.7 里「工作量小」这个隐含前提就不成立了。重写 2332 行解释器 + 移植 VLM 运行时，是一个季度级的工程，不是一次迭代。**建议在真机 PoC 出结果之前，不把它排进任何版本。**

#### 3.1.8 什么条件下重新评估

满足任意一条即值得重新看：

- 出现成熟的 Android VLM 推理方案（ONNX Runtime GenAI 支持，或 llama.cpp Android 官方示例）
- 真机跑通 0.8B 级 VLM 且首字延迟 < 2 秒
- 清衡瓶颈被证实确实在识别层（现证据指向解释层）
- 量化版压到 300 MB 以内且精度不明显下降

---

### 3.2 内置 AI 管账（Owner 2026-12-04 提出）

**状态：构想，未立项。** 但**可行性已核实**，结论与 OCR 那个完全不同——这个的基础设施已经存在了。

#### 3.2.1 一句话

在 app 内置一个 AI 助手，用户用自然语言说「把断舍离那个订阅删了」「这个月超支了吗」「这笔帮我改成分期」，AI **直接调用工具**帮他管账——增删改订阅、记账、改预算、对账。

#### 3.2.2 关键发现：这件事一大半已经做完了

清衡后端**已经有 38 个 MCP 工具**（`backend/mcp_service.py`），而且设计得相当克制：

| 类别 | 工具 | 数量 |
|---|---|---:|
| **读** | `get_bookkeeping_context`、`list_transactions`、`list_recent_transactions`、`spending_summary`、`get_subscription_list`、`get_recurring_expense_candidates`、`personal_finance_long_term_trends`、`finance_reconciliation_queue`、`finance_duplicate_review`、`get_monthly_budget`、`list_merchant_rules`、`preview_import`、`export_transactions_csv`、`export_backup`、`webdav_list_backups`、`webdav_download_backup` | 16 |
| **写** | `create_transactions`、`update_transactions`、`add_subscription`、`edit_subscription`、`delete_subscription`、`edit_record`、`add_record`、`exclude_record`、`delete_record`、`register_merchant_rule`、`update_merchant_rule`、`delete_merchant_rule`、`link_refund`、`set_monthly_budget`、`create_category`、`rename_category`、`delete_category`、`hide_category`、`restore_category`、`execute_import`、`restore_backup`、`webdav_upload_backup` | 22 |

**所以「给 AI 暴露 tool 让它管账」不是从零开始——已经有了一套，而且是按生产标准写的。**

三个已经做对的地方（直接可复用，不用重造）：

1. **权限分读写两级**：`mcp_access.py:16-50` 定义 `finance:read` / `finance:write` 两个 scope（`READ_TOOLS` `:16`、`WRITE_TOOLS` `:33`、`TOOL_SCOPES` `:50`）；**未登记的工具直接 fail closed**（`required_scope` `:73-94`）。这是白名单，不是黑名单。
2. **危险操作强制二次确认**：`delete_subscription` / `delete_record` 都要 `confirm=true`（`mcp_service.py:228`、`:365`），默认 `False`。
3. **删除有保护条件**：`delete_record` 拒绝删「有关联退款」或「已匹配银行流水」的记录（`mcp_service.py:372`、`:374`）——**先解绑才能删**，不是一键抹掉。
4. **写操作幂等**：`add_record` 走 `request_id` 幂等（`MUTATES_IDEMPOTENT`），重试不会记两笔。

#### 3.2.3 但这三件事必须先想清楚

**① 账本在哪，决定了 AI 能管到哪 —— 这是最大的结构问题**

清衡有两套账：
- **手机本地**（Room，`SubscriptionEntity` / `TransactionEntity`）——单机用户的全部数据
- **服务器**（Wallos + `finance.db`）——开了同步的用户才有

而 30 个 MCP 工具**全部操作服务器那一套**。手机单机用户**一个工具都用不了**。

所以「内置 AI 管账」有两条完全不同的路：

| 路线 | 工具从哪来 | 覆盖谁 | 代价 |
|---|---|---|---|
| **A. 服务器 AI** | 复用现有 30 个 MCP 工具 | **只有部署了服务器的用户** | 几乎零后端改动；但单机用户享受不到，且要联网 |
| **B. 手机本地 AI** | 在 app 内实现一套等价工具，直接读写 Room | **全部用户** | 要重做一遍工具层 + 用手机本地模型或用户自带 API Key |

**这两条路的工程量差一个数量级，必须先选。**

> **owner 2026-12-04 已选：B 手机本地 AI。** 明确接受「重做整套工具层」的代价，换取全部用户可用。
> 由此确定的三条：
> 1. **工具层要在 app 内重做一套**，直接读写 Room，不依赖服务器。后端那 30 个工具**作为设计参考与语义基准**，不是直接复用——两套的入参、返回、边界条件应当对齐，避免同一个操作在手机和服务器上语义不同。
> 2. **单机用户是主战场。** 功能不能以「必须先部署服务器」为前提。
> 3. **服务器那套保持原样**，供 MCP 客户端（ChatGPT / Claude）使用；手机这套是另一条独立实现，不互相依赖。

**② 手机端完全没有 AI 入口**

查过了：`data/` 下没有任何 API Key、模型、对话相关代码；没有 AI 界面文件。手机端要从零建：入口、对话 UI、工具调用协议、结果渲染。

**③ 删东西是不可逆的，而 AI 会犯错**

现有的 `confirm=true` 机制是**给程序调用设计的**，不是给自然语言对话设计的。AI 理解错一句「把那个删了」，`confirm=true` 拦不住——因为 AI 自己就会填 `true`。

这一条必须单独设计，见 §3.2.5。

#### 3.2.4 我建议的分层（不是必须）

**不要一步做到「AI 能删东西」。** 按风险从低到高分三档：

```
第 1 档：只读 AI（建议先做）
    能回答「这个月花了多少」「订阅有哪些快到期的」
    零风险：AI 只能看，改不了任何东西
    工具：8 个读工具

第 2 档：可逆写（第二步）
    能「加一笔」「改分类」「设预算」
    风险可控：改错了能改回来
    工具：add_record / edit_record / register_merchant_rule / set_monthly_budget

第 3 档：不可逆写（最后，且要单独评审）
    能「删订阅」「删记录」
    风险高：删了就没了
    需要 §3.2.5 那套机制才能开
```

#### 3.2.5 不可逆操作必须解决的一个问题

现有 `confirm=true` 挡不住 AI，因为它是个**参数**，不是**人**。

我建议的三种做法（要 owner 选，或者要 EL 评估）：

- **A. 对话内确认**：AI 说要删之前，把「要删什么」摆出来，等用户点「确认」才执行。**问题**：多一步交互，且用户可能看都不看就点。
- **B. 软删除 + 可撤销**：删除只是标记，给 7 天撤销期。**问题**：要改数据模型，`delete_record` 现在是真的 `DELETE`。
- **C. 删除权不下放**：AI 永远不能删，只能「建议删除」，用户手动去列表里删。**最安全，但「帮 AI 管账」的价值砍掉一半。**

> **我的倾向是 B**：软删除对用户是纯收益（误删可救），不只服务于 AI。但它要改 schema 和同步协议，是一个独立的小项目。

> **owner 2026-12-04 已定：B 软删除 + 撤销。**
> 由此确定的三条：
> 1. **删除变成标记，不是 `DELETE`。** 现有 `delete_record` 是真的删行（`mcp_service.py:378`）——手机端这套必须从设计上就是软删除。
> 2. **撤销期由 owner 定**（我建议 7 天，与诊断数据保留期一致；owner 未明确前按 7 天）。
> 3. **同步协议要一起改。** 现在删除会发 `sync_v2` 墓碑（tombstone，`mcp_service.py:384`）。软删除若只标记不删行，墓碑语义要重新定义——**这是本构想里最容易出数据一致性事故的地方，必须单独评审**。

#### 3.2.6 已经定了的与还剩的

**已定（owner 2026-12-04）：**
- 路线 = **手机本地 AI**（全覆盖，接受重做工具层）
- 不可逆操作 = **软删除 + 撤销**
- 模型来源 = **用户自备 API Key**；**不做内置免费额度**（见 §3.2.8）

**还剩：**

1. **撤销期多长？** 建议 7 天，owner 未明确前按 7 天。
2. **第一档做哪些工具？** 建议只读 8 个先上。

#### 3.2.8 模型来源：自备 Key（已定），不做内置额度

> **owner 2026-12-04 决定：只支持用户自备 API Key，不做内置免费额度。以后如果有赞助商，再走赞助商那条路。**

这个决定的好处是 **`README.md:78`「没有任何数据会经过清衡开发者的服务器」继续成立**，不需要为用户 AI 流量开一条中转通道。

**参考蜜蜂记账（BeeCount）的做法**：它宣传「完全免费（包括 AI / OCR / 语音记账）」，助手基于**智谱 GLM-4**，OCR 是「本地 TFLite + GLM 云端」双引擎；另有一个赞助方 CrazyToken 提供各家模型 API 并协助接入。也就是说——**BeeCount 的 AI 成本不是它自己扛的**，而是接第三方模型。**这正是 owner 说的「以后有赞助商再用赞助商」那条路的现成样本。**

以下四项代价是**当初评估内置额度时记下的**，保留在这儿，因为将来若真有赞助商要谈，这四项仍然要谈——赞助商模式能解决「成本谁出」，但**不能自动解决前两项**（数据是否经过我们服务器、谁运维中转）。

**内置额度看起来是「送用户福利」，实际是把清衡从「软件」变成「服务」。** 四个代价：

| 代价 | 说明 |
|---|---|
| **违背现有承诺** | `README.md:78` 白纸黑字写着「**没有任何数据会经过清衡开发者的服务器**」。做中转，这句话立刻不成立——用户的账本内容会经过我们的服务器。这是产品最硬的一条承诺，改动它比改功能严重得多。 |
| **要开始运营一台服务器** | 中转服务必须 7×24 在线、要防刷、要限流、要监控、要处理故障。这不是「写个代理」，是长期运维责任。 |
| **防滥用是个无底洞** | 按设备？可重装。按账号？要建账号体系。按 IP？手机网络共用出口会被误伤。真正的防线几乎必然是「先登录 + 实名/手机号 + 每用户配额」，等于做一套账号与计费体系。 |
| **成本不可控** | 用户越多亏得越多，且无法预估。YNAB 之类能扛是因为收订阅费；清衡核心免费。 |

**如果将来真有赞助商愿意出模型成本**，那仍然是独立的、需要单独评审的项目。赞助商能解决「钱谁出」，但下面四件事**一件都不会自动解决**：

- 要不要建用户账号体系（现在没有）
- `README.md:78` 那条承诺怎么改写，或者怎么在赞助商中转场景下仍然成立（例如端到端加密、或只中转不落盘并公开说明）
- 额度用完怎么办：降级到自备 Key，还是直接停用
- 中转服务谁来运维、故障谁处理

**在赞助商出现之前不排期，不预留接口。**

#### 3.2.7 我的判断

**比 OCR 那个构想值得做得多，但「重做工具层」这个代价要算清楚。**

后端那 30 个工具是**按生产标准建的**——读写分离、白名单 fail-closed、危险操作二次确认、写操作幂等。它们的价值不是「能直接复用」，而是**给出了语义基准**：手机端重写时要对齐同一套入参和返回，否则同一个操作在手机和服务器上行为不同，将来同步一定出问题。

所以手机本地 AI 的真实工作量是：

- 重写一套工具实现（读写 Room）— 中
- 建对话 UI + 工具调用协议 — 中
- 定模型来源与调用方式 — **未知，取决于 owner 选哪条**
- 软删除 + 撤销 + 同步协议改造 — **最容易出事故的一块**
- 本地模型推理或 API Key 管理 — 中

**这已经不是「一次性迭代」的量级。** 我建议按第 1 档（只读）单独切一个 cut 先落地，验证交互和模型调用是通的，再往上加写能力和软删除。

---

## 4. Cut 20261204 — 后端追平生产与运维债清理（v3）

Decision needed: 授权清单内的一次性删除（共 2,995 MiB，全部可重建或已另有副本），以通过 `finance-healthcheck` 的两条磁盘判据。

### In

- **清理一次性产物，使 `finance-healthcheck` 退出码恢复 0** — AC-20261204-1a
- **把真实生产拓扑固化成仓库内可复现的部署定义** — AC-20261204-2
- **部署 10 个未上线后端提交** — AC-20261204-3
- **部署前完成快照恢复演练** — AC-20261204-4
- **部署后授权边界未被放宽** — AC-20261204-5
- **部署版本可追溯** — AC-20261204-6
- **依赖钉版变更具备即时回滚路径** — AC-20261204-7

### Out

- **Android 客户端新一轮功能** — why: APK 由 GitHub Releases 分发，与 VPS 部署无关
- **Wallos 扩展层与公开仓库对齐（合并文档 M1/M2）** — why: 实测不同源，差 57/319 行；需独立立项与独立验收，混入会让「后端追平」变成架构迁移
- **v1.47 WebDAV 自动备份、桌面小组件** — why: 旧 ROADMAP 计划，代码未实现，未经评审
- **v1.48 分类预算、轻量标签** — why: 同上
- **清理 `/root/.hermes/state.db`（2.0 GiB 活库）与 `/root/workspace/agents`（37 个 worktree）** — why: **实测不需要**：授权清单已超额 656 MiB，不碰活库即可达标
- **调整 `healthcheck.py` 的 10% 磁盘阈值** — why: 该阈值是否合理是需要 owner 签字的产品决定，不得为了让 AC 变绿去改判据
- **`cc10-hermes-bridge` 修复** — why: Hermes 工具链，与清衡产品无关

### Acceptance criteria

| id | criterion | proof type | 取证环境 | 判定人 | proof |
|----|-----------|------------|----------|--------|-------|
| AC-20261204-1a | 删除下表清单后，`finance-healthcheck` 两条磁盘判据同时通过、退出码 0 | 命令 + 输出原文 | 生产 `my-vps` | Engineering Lead | 清理前后各一份 `df -h /` 与 `healthcheck.py` 完整输出；实际删除路径与释放量清单 |
| AC-20261204-2 | 仓库内存在可复现**真实拓扑**的部署定义：systemd unit + 全部 drop-in 链（末位 `99zz-v146-subscriptions.conf`）+ 生产环境变量目录的**脱敏模板**（只列变量名与占位值，不含任何真实值，也不在文档里写出该目录的绝对路径）+ 宿主机 venv 构建方式 + `finance-wallos` 的完整 `docker run` 参数。在隔离端口起一套 staging 后 `healthcheck.py` 通过且 DB schema 与生产一致 | SHA + 命令 + 输出原文 | staging（18767/18083） | Engineering Lead | 部署定义文件路径 + SHA；staging `healthcheck.py` 输出；schema 对比结果。启用前须先停掉占用 18767 的残留容器，且 **staging 不得复用 `pfs-bidirectional-cleanroom_finance-data` / `_wallos-db` 两个命名卷**（旧数据会让对标失效） |
| AC-20261204-3 | 已部署源码 SHA 等于本次合并提交 SHA；`/health` 返回 `ok:true` | API JSON + SHA | 生产 `my-vps` | Engineering Lead | `/health` 原文 + `systemctl show finance-api -p Environment` 中 `OPEN_MARGIN_SOURCE_SHA` |
| AC-20261204-4 | 用部署前快照在隔离库完成一次恢复，交易数与订阅数一致，`manifest.json` 标记批次完整 | fixture id | 隔离库 | Engineering Lead | 演练脚本名 + 快照批次号 + 恢复前后计数对照 |
| AC-20261204-5 | 无凭据调用受保护接口返回 401/403；已配对设备完成一次双向同步（新增 + 删除墓碑） | API JSON | 生产 `my-vps` | Engineering Lead | 拒绝响应原文 + 同步请求/响应 JSON（脱敏） |
| AC-20261204-6 | 任一条未取证的 AC 不得以「基本完成」放行；未在生产验证的证据须显式标注 | — | — | owner | 由 owner 判定是否接受标注「未在生产验证」的证据 |
| AC-20261204-7 | 生产 venv 实测 33 包：`fastapi==0.143.0`→`0.165.0`、`starlette==1.7.0`→`1.10.0`、`python-multipart==0.0.32`→`0.0.34`；`mcp==1.30.0` 与 `uvicorn==0.54.0` 不动。保留旧 venv 整目录（71M），回滚为切回旧 `WorkingDirectory` + 旧 venv 一条命令 | SHA + 命令 + 输出原文 | 生产 `my-vps` | Engineering Lead | 新旧两套 `pip freeze` 完整输出（旧 33 行）；旧 venv 在新 venv 启用后仍可启动的实际结果；回滚命令原文 |

> 证明类型说明：截图仅作辅助。主证据为 API JSON / SHA / 命令加输出原文 / 可点开链接 / fixture id；判定通过须附取证时间与取证环境。

#### AC-1a 授权删除清单（合计 2,870 MiB；判据需 2,339 MiB，余量 531 MiB）

| 路径 | 大小 | 性质 | 说明 |
|---|---:|---|---|
| `/tmp/rel9` | 666M | **git worktree**（非产物目录） | 分支 `tmpmain` = `origin/main` HEAD `7f054a4`；未跟踪内容仅 `apk/` 与 APK，该 APK 与 `/var/www/open-margin/installer/open-margin-1.48.9-5bfdfb66.apk` sha256 相同。**必须 `git worktree remove --force`**，不可 `rm -rf`，否则留下坏 worktree 记录 |
| `/tmp/tr6`、`/tmp/tr7`、`/tmp/omtest` | 786M | 构建与单测产物 | android-unit-test-reports、finance-collector-debug-apk、unsigned-release，可重建 |
| `/tmp/chk.apk` | 125M | APK 副本 | sha256 `5bfdfb66…` 与线上安装包完全一致，无唯一性 |
| `/tmp/taste-skill` | 70M | 临时目录 | — |
| `/tmp/mg4`、`mg5`、`mg6`、`mg9`、`mgw`、`/tmp/zxyzx-audit` | 167M | 临时目录 | — |
| `/root/.gradle` | 317M | 构建缓存 | caches/daemon/native/wrapper，可重建 |
| `/root/.cache` | 84M | 用户缓存 | — |
| `/var/cache` | 30M | 包缓存 | — |
| `/root/.hermes/cache/scratch` 下 **5 个 APK 文件** | 625M | Hermes 缓存内的 APK | **只删这 5 个文件**。根目录有活 socket `hermes_rpc_*.sock` 与 `hermes_kernel_lsh5m4ff`、`hermes-dm-0` 活目录，整目录删会断 hermes-gateway / orca-bridge。`apk69/app-release-unsigned.apk`（sha256 `80af5146`，130.7 MB）**不删**，实测无任何副本 |
| journald 轮转 | 138M | 日志 | 额外余量，不计入合计 |

### Unlock order

1. **AC-1a 删除** 先做。清单已去重、已验证副本存在。`/tmp/rel9` 用 `git worktree remove --force`。
2. **AC-2 部署定义固化** 在 AC-1a 之后。必须先停 `pfs-bidirectional-cleanroom-finance-api-1`（占 18767）再起 staging，且 staging 使用全新卷、不复用该容器原有命名卷。没有这份定义就不部署——否则升级后无回滚路径。
3. **AC-7 依赖回滚路径** 与 AC-2 同批准备，先验证旧 venv 仍可启动。
4. **AC-4 快照恢复演练** 在 AC-2/AC-7 之后、部署之前。演练不过则不部署。
5. **AC-3 部署 + 版本可追溯** 同一次动作，部署后立即取证。
6. **AC-5 授权边界** 部署后 24 小时内取证；不通过则回滚，不在生产上带病排查。

### Proof Eng must attach

- 每条 AC 一份证据，带取证时间与取证环境；缺证明的 AC 记为未通过。
- 部署前后各一份 `/health` 与源码 SHA 对照。
- 回滚点：旧 venv 路径 + `finance-wallos-extension:d24b5379a0d638dc` 镜像 tag + 数据库快照批次号。
- 删除清单的实际释放量，与预估 2,995 MiB 的差额。

---

## 4b. Cut 20261204b — 动效统一与铺满（v1）

Decision needed: 过冲（`springBouncy`，阻尼 0.55，约 10% 过冲）只保留给 KPI 数字与趋势徽章，其余全部改为不过冲（`springSoft` 0.75 / `springSnappy` 0.8）。这会改变统计页现有手感——**统计页里裸 `tween(160/320/900)` 共 5 处也要一并改**，不再是「原样照搬统计页」。

> 事实基准：`e3921bde`（main HEAD）。行号会变，引用前重新确认。

### In

- **把四套并行的动效参数并成一套，作为唯一真源** — AC-MOTION-1
- **设计系统文档与代码对齐**（现文档 standard 1.0/400、gesture 0.82/360；代码 0.92/400、0.90/380） — AC-MOTION-2
- **`reduceMotion` 覆盖全部动画，按四类形态各判各的（不合并成一个数字）** — AC-MOTION-3
- **九个页面区铺满动效，每区一张指定清单** — AC-MOTION-4
- **导航转场并入 token**（`RootNavigation.kt:313-360` 现为 tween 200/180/160 + `iosDecel` + 位移 0.08/0.06/0.28） — AC-MOTION-5
- **CI 钉住「动画必须走 token」** — AC-MOTION-6

### Out

- **改变业务数据流、页面结构、信息架构** — why: 动效统一不得夹带重构；Critiquito 刚合完 settings 抽屉（`e3921bde`），再动结构会把两个变更搅在一起，出问题无法归因
- **新增运行时依赖**（Lottie、Reanimated、Motion 库） — why: `DESIGN_SYSTEM.md:44` 明写「No new runtime dependencies」；现有 Compose animation 已够用
- **改变五个底部 tab、VoiceFab 状态机、UI test tag、文案** — why: 属于交互与文案变更，需要独立评审
- **补 `billimport` / `diagnostics` 的骨架屏或加载动画** — why: 这两个区现在 0/7、0/8 完全无动效，但它们的「无动效」部分是刻意（诊断页要稳、导入要准）。铺满只补**状态切换与列表进出**，不加装饰性动画（`DESIGN_SYSTEM.md:44`「No decorative animation on high-frequency actions」）
- **性能与掉帧结论** — why: PM 无真机，模拟器判不了掉帧。见 AC-MOTION-7 由 owner 验

### 4b.1 每区清单（AC-MOTION-4 的判定对象）

**这一节就是 AC-4 的判据。清单外的动画一律不做、不判。** 每行给出：区 / 动效 / 触发条件 / 该类走哪个 token / 现存代码位置。

token 归类按 `DESIGN_SYSTEM.md` 的 Motion 表，代码合并后以合并结果为准。**只有 `springBouncy` 允许过冲，且只给 KPI 数字与趋势徽章。**

| # | 区 | 动效 | 触发 | 归类 | 现存 |
|---|---|---|---|---|---|
| 1.1 | 账单 | 列表行按下缩放 0.985 | 手指按下 | `motionPress` | `LedgerTransactionRow.kt:155` 已有 |
| 1.2 | 账单 | 新入账行高亮一次后归位 | 新增一笔后回到列表 | `motionStandard` | `LedgerTransactionRow.kt:135` 现为裸 `tween(250)`，需并入 |
| 1.3 | 账单 | 列表项插入/移除位移 | 增删一笔 | `motionStandard` | **无**（Compose 2024.10 有 `animateItem()`，需新增） |
| 2.1 | 日历 | 切月时网格横向滑入 | 点上一月/下一月 | `motionStandard` | `CalendarScreen.kt:467` 已有，需并入 |
| 2.2 | 日历 | 拖拽选区间时高度跟随 | 拖动日期范围 | `motionGesture` | `CalendarScreen.kt:1687` 已有 |
| 3.1 | 统计 | KPI 数字滚动 | 进入页面 / 切月 | `springBouncy` 或 `kpiTween` | 已有，保持 |
| 3.2 | 统计 | 趋势徽章弹入 | 进入页面 | `springBouncy` | `AnimatedTrendBadge.kt:90` 已有 |
| 3.3 | 统计 | 条形生长 | 进入页面 | `barTween`（**不得用弹簧**：条形夹在 0..1，过冲会「长满又抽回」） | 已有 |
| 3.4 | 统计 | 分组行错峰入场 | 进入页面 | `staggerDelayMillis` | 已有 |
| 3.5 | 统计 | 切月内容过渡并入 token | 切月 | `motionStandard` | `StatsScreen.kt:347-350` 现为裸 `tween(160/130)`，需并入 |
| 4.1 | 预算 | 进度条增长 | 进入页面 / 记账后 | `motionStandard` | `BudgetScreen.kt:427` 已有，需并入 |
| 4.2 | 预算 | 超额时进度条变色 | 超过预算 | `motionStandard` | `BudgetScreen.kt:629` 已有，需并入 |
| 5.1 | 订阅 | 卡片牌堆高度展开 | 点开某张卡 | `motionGesture` | `WalletCardDeck.kt:160` 已有 |
| 5.2 | 订阅 | 卡牌跟随手指位移 | 拖动卡片 | `motionGesture` | `WalletCardDeck.kt:184` 已有 |
| 5.3 | 订阅 | 拖动时卡片放大 1.03 | 拖动中 | `motionSnappy` | `WalletCardDeck.kt:194` 已有 |
| 5.4 | 订阅 | 展开后底部信息淡入 | 卡片展开 | `motionStandard` | `WalletCardDeck.kt:403` 现为默认 spec，需补守卫 |
| 6.1 | 采集 | 待确认卡片移除时淡出+收起 | 确认或忽略一笔 | `motionStandard` | `CaptureReviewDialog.kt:373-376` 现为裸 `tween`，需并入 |
| 6.2 | 采集 | 商户名候选栏展开 | 输入商户名时候选出现 | `motionStandard` | `MerchantSuggestionBar.kt:75/111` 现为默认 spec，需补守卫 |
| 6.3 | 采集 | 长按录音时进度弧 | 长按录音 | `motionPress` | `VoiceFab.kt:106` 已有 |
| 7.1 | 设置 | FAQ 条目展开 | 点开一条 FAQ | `motionStandard` | `HelpFeedbackDrawer.kt:419` 现为默认 spec，需补守卫 |
| 7.2 | 设置 | 按压缩放 | 按下 | `motionPress` | 已有 |
| 8.1 | 账单导入 | 解析中 → 预览列表的状态切换 | 文件解析完成 | `motionStandard` | **无**（该区 0 处动效，需新增；只做状态切换，**不做骨架屏**） |
| 8.2 | 账单导入 | 预览列表项插入 | 逐行入列 | `motionStandard` | **无**（同上） |
| 9.1 | 诊断 | 加载中 → 有数据的状态切换 | 进入页面 / 刷新 | `motionStandard` | **无**（该区 0 处动效，需新增；**只做状态切换**） |

**明确不做的**：

- 滚动惯性、内容层弹簧回弹——`DESIGN_SYSTEM.md:44`「No decorative animation on high-frequency actions」。
- `billimport` / `diagnostics` 的骨架屏、进度环、loading 装饰——这两个区的「稳」和「准」是刻意设计，只补状态切换与列表进出。
- 任何过冲用在列表行、表单控件、分组卡上。

### Acceptance criteria

| id | criterion | proof type | 取证环境 | 判定人 | proof |
|----|-----------|------------|----------|--------|-------|
| AC-MOTION-1 | 全仓动画参数只剩一处定义来源。`ui/theme/QingMotionTokens.kt` 与 `ui/motion/QingMotion.kt` 合并为一，或明确分层且互不重复。**判据：token 定义源之外，`tween(` / `spring(` 的调用点为 0**——不是「没有字面量数字」为 0，是调用点本身为 0（口径见下方「AC-1 的三条硬规定」） | 脚本路径 + SHA + 输出原文 | CI（云端） | **Start QA**（自己跑脚本，不读实现方结论） | 脚本完整内容与 SHA；脚本输出；合并后 token 文件的完整内容与 SHA |
| AC-MOTION-2 | `DESIGN_SYSTEM.md` 的 Motion 表与代码 token 逐项一致；**且基线差异被逐条处理**——每处不一致必须记录「以谁为准、为什么」 | SHA + 逐项对照表（含处理决定） | CI（云端） | **Start QA** | 文档 SHA；逐项对照表须含三列：基线值 / 最终值 / 处理理由。**只判「最后一致」不算通过——改文档去凑代码也能凑出一致。** |
| AC-MOTION-3 | 系统动画缩放设为 0 时，全应用无任何过渡帧。**范围按四类形态分别成立，不得合成一个数字、也不得只做 A 类**。A 类：裸渐变值（`tween(`/`spring(` 直写字面量）。B 类：默认 spec 的 `AnimatedVisibility` / `animate*AsState` / `animateContentSize`（不写 spec 也照样动）。C 类：滚动动画（`animateScrollToItem` / `animateTo`）。D 类：按下反馈与手势跟随（`qingPressFeedback` 一类）。**每一类都必须给出「全仓已无未守卫调用点」的扫描证据；只做完 A 类判为未通过。**<br>**类别之间会重叠，这是正常的**：`animateFloatAsState(..., animationSpec = tween(...))` 同一处既算 A 又算 B。**计数按「每类各自扫」，不要求四类相加等于总数**；判定看的是每类各自是否已清零，不是总数对不对得上。<br>另分三档证据等级，不得合并：① **代码层（必判）**：所有动画调用点都经 `spec(reduceMotion)` 或 `if (reduceMotion)` 分支<br>② **模拟器补充证据（可选）**：x86 包，「移除动画」下截图，证明代码路径确实进了 `snap()`。**模拟器不掉帧，证明不了真机行为**<br>③ **真机行为（本 cut 无独立证据）**：真机上开移除动画是否真的立刻停、无残影——归入 AC-MOTION-7 由 owner 顺带确认 | ①四类各一份命令 + 输出原文<br>②截图（可选）<br>③无 | ①CI（云端）<br>②`[sim:api33]`<br>③`[device]` | **①Start QA（必判，四类逐类）**<br>**②Start QA（可选补充）**<br>**③owner（并入 AC-7）** | ①**四份独立扫描**：A 类扫直写字面量、B 类扫组件调用点、C 类扫滚动调用、D 类扫手势修饰符。每份须给出「扫描命令 + 命中清单 + 未守卫为 0」三样。<**只交 A 类不算通过**><br>②可选截图，标注「补充证据，非验收」<br>③**本 cut 不单独取证；不得因 ① 通过就写成「已验证运行时行为」** |
| AC-MOTION-4 | 九个页面区**按下方「§4b.1 每区清单」逐行实现**，一行一条可核对的动效；且**过冲只出现在 KPI 数字与趋势徽章**，列表行、表单控件、分组卡等高频元素不得过冲。**清单外的装饰性动画不得新增** | 截图 + 代码行号，逐条对照 | `[sim:api33]`（云端 x86 包） | **Start QA**（结构性存在性，逐条）｜**owner**（手感） | 每区每个清单项一张截图 + 对应代码行号；`grep springBouncy` 输出只应命中数字/徽章类组件。**未列入清单的区不判、也不补**。两类证据分开记录 |
| AC-MOTION-5 | 导航转场走 token；切 tab、进出详情、返回三种路径的手感一致；切换 tab 时无闪白、无抖动 | 截图 + 代码行号 | `[sim:api33]`（云端 x86 包） | **Start QA**（转场已接上 token）｜**owner**（手感） | 三条路径各一组截图；`RootNavigation.kt` 中转场参数的 token 引用行号。两类证据分开记录 |
| AC-MOTION-6 | CI 中存在检查，会在新增**绕过 token 的动画**时失败。**该检查的覆盖面必须与 AC-3 的四类对齐**：A 类（字面量）、B 类（默认 spec 组件）、C 类（滚动动画）。D 类（手势修饰符）如果无法静态检查，必须写明「检查不到、靠 review 兜底」，不得沉默略过。**只挡住 A 类的检查判为覆盖不足**——它绿了 B/C 仍在新增 | 命令 + 输出原文 + 覆盖清单 | CI（云端） | **Start QA** | **两个 run 链接缺一不可**（改动前跑红、改动后跑绿）。只有绿的那次，判定为「没证据证明它挡得住」，不判过。**另需一份「守门测试覆盖不到的类型」清单**，与四类范围逐条对照 |
| AC-MOTION-7 | **真机验收（owner 执行）**：在真机上逐区看动效，确认不晕、不卡、手感一致；重点看列表滚动与高频操作 | 截图 + owner 判定 | **`[device]`，owner 的设备** | **owner** | owner 实际使用截图；owner 明确说「手感可以」。**缺此条不得判通过** |

> `[sim:api33]` 明确不能替代 `[device]` 判触控手感与掉帧（工作流纪律 §4）。AC-MOTION-7 是唯一能判「手感」的一条，由 owner 执行。
>
> **判定人按职责分离重划（2026-12-04，QA 建议，owner 未反对）**：实现方（Engineering Lead 派出的 worker）不得同时是唯一验收方。AC-1/2/3/6 的代码层判定归 Start QA；AC-4/5 拆成「结构性存在性（QA，`[sim:api33]`）」与「手感（owner，`[device]`）」两半，证据分开记。这样「实现 + 唯一验收 + 合并」不再由同一方承担。

### AC-1 的三条硬规定（2026-12-04，Start QA 实测后定）

**一、「裸值」指调用点为 0，不是「字面量数字为 0」。**
判据是：token 定义源之外，任何 `tween(` / `spring(` **调用点**都为 0，即所有动画一律走 `QingMotion.*.spec(reduceMotion)`。`tween(JourneyResponse)` 这种「参数引用 token 但调用点自己写了」**不算通过**——它仍然把「这条动画用 tween 还是 spring」这个决定散在每个调用点，到不了「一处定义来源」。当前 38 个真实调用点全部要改。

**二、判定用脚本，不用裸 `grep`。**
`grep` 分不清注释、字符串和真调用，也排除不了定义文件——原样跑是 54 条命中，扣掉 14 条定义文件和 2 条注释才是 38 条真调用，判据写「0」会让这条 AC 永远过不了。所以：

- CI 里放一个**脚本**（不是 grep 一行），它必须做三件事：剥掉行注释 / 块注释 / 字符串字面量；排除标了 token 标记的文件；输出剩余命中的 `file:line`。
- 原始 `grep` 命令保留作**交叉校验**，只用来确认脚本的命中集是它的子集，不作为判据。
- 脚本本身进 review，SHA 随证据一起交。

**三、定义文件的排除要锚在结构上，不能钉死文件名。**
AC-1 本身就要合并/分层 token 文件，文件名会变；硬编码四个文件名，重构后要么失效（定义文件自己被当裸值报红），要么有人为了让它绿把排除放宽成更大一条，把真命中一起盖掉。

做法：token 定义源文件头部写标记注释 `// qing:motion-token-source`，脚本按标记排除。**并且脚本要断言带标记的文件不超过 2 个**——想靠「多打几个标记」放宽排除，本身就让检查变红。

**另外两条扫描范围约定**（原「两个坑」，已并入命令）：

- 判据一律写 `[^A-Za-z_]tween\(`：裸 `tween(` 会命中 `observeBetween(` / `observeTotalExpenseBetween(`，`data/dao` 必然假红。
- 扫描根目录写 `android/app/src/main/java/com/qingheng/app/`：旧命令写死 `ui/`，扫不到 `onboarding/OnboardingWelcome.kt`。

### 基线快照（不是判据）

下面是 2026-12-04 @ `origin/main` 的实测基线，**只用来判断「有没有变多」，判据仍是各类各自清零**。三个 bot 扫出过 56 / 44 / 46 / 50 四个数，差异全部来自扫描范围与排除规则，不是有人读错代码——所以这里只登记一条可复现命令的结果。

| 类 | 扫描命令 | 命中总数 | 已守卫 | **未守卫** |
|---|---|---|---|---|
| A 裸字面量 | 按上条脚本（剥注释/字符串 + 按标记排除定义文件）；交叉校验用 `grep -rnE '(^|[^A-Za-z_])tween\(\|(^|[^A-Za-z_])spring\(' <root> --include=*.kt` | 38 个调用点 / 12 文件 | 29 | **9 个调用点 / 12 行 / 4 文件**：`OnboardingWelcome.kt:162/167`、`RootNavigation.kt:745/746`、`CaptureReviewDialog.kt:375/376`、`StatsScreen.kt:347-350` + `:1187/1437/1530` |
| B 默认 spec 组件 | 扫 `AnimatedVisibility` / `AnimatedContent` / `animate*AsState` / `animateContentSize` 中**未写 spec 或未接 reduceMotion** 的调用点 | 12 点 / 7 文件（5 纯 B + 7 与 A 重叠） | — | **12 点 / 7 文件** |
| C 滚动 / animateTo | 扫 `animateScrollToItem` / `animateTo` | 4 点 | 2 | **2 点 / 2 文件**：`DailyBarChart.kt:156`、`SettingsScreen.kt:275` |
| D 手写时间循环 / 手势 | **按输出形态扫**：`withFrameNanos` / `Animatable.snapTo` / 顶层 `animate(` / `rememberInfiniteTransition` / `qingPressFeedback` 及 `detect*Gesture` 动画。**不按辅助函数名枚举** | 4 点 | 3 | **1 点**：`ui/components/VoiceFab.kt:117-147`（按压进度环，`withFrameNanos` 手写循环推 `sweepAngle`）。2026-12-04 更正：原口径只认 `qingPressFeedback(`，此点从未进入扫描，原记「0」有误 |

**计数单位是「调用点」，不是「行」。** 一次调用表达式算一个点，哪怕它跨 4 行：`StatsScreen.kt:342` 的 `AnimatedContent(` 和它 `transitionSpec` 里的 `:347-350` 四条 `tween` 是**同一个调用点**，并集只算一次。行数与点数两个都记，因为行号便于定位、点数便于判定。

**判据用并集，不用分类求和。** 一个调用点同时是「裸字面量」和「默认 spec 组件」时，两类各记一次，并集只记一次。**AC-3 的通过标准是「并集清单里未守卫为 0」**，不是任何一类的数字对得上。分类数字只服务于 AC-6——守门测试的覆盖面要能覆盖四类形态，所以需要按类各扫一次，看哪类漏了。

这条口径是 2026-12-04 反复踩坑后定的：56 / 44 / 46 / 50 / 15 / 18 六个数字都出现过，每一次差异都来自「先按类去重再相加」还是「各类独立扫」。**只要判据是并集，这类争论就不会再发生。** 基线并集清单以 Start QA 的条目 45 为准。

**基线更正（2026-12-04，QA 复判后）**：D 类原有 0 是**口径错**，不是数错——原口径按辅助函数名枚举（只认 `qingPressFeedback(`），`VoiceFab` 的手写帧循环不在任何规则里。更正后 **D=1、并集 16 点 / 10 文件**。同类漏记这是第二次：前一次是 `DailyBarChart.kt:156`，`tween` 藏在 `animateTo` 的参数里，形态不像组件参数，所以按「长什么样」扫比按「叫什么名字」扫更靠得住。

### AC-3 附注：reduceMotion 不得以删除信息为代价（2026-12-04）

AC-3 的原文只管「有没有过渡帧」，没管「删掉帧之后这个交互还成不成立」。补两条，**与 AC-3 同等有效**：

**一、减弱运动 ≠ 删除信息。** 当一个动画同时承担「告诉用户现在处于什么状态」的作用时（按压进度、录制中、处理中），动画缩放为 0 时必须换成**不连续运动但仍可读**的形态，不得瞬间跳到终态、也不得整块去掉。`VoiceFab` 按压进度环是第一个适用对象：

- **不得按下即满格**（信息会消失）；**松手后不得有过渡帧，应直接归零**。前者会让用户以为「可以松手了」，而实际要压满 0.75 秒才触发采集；后者保留 `RING_RELEASE_MS` 那 140ms 回收扫回本身就违反 AC-3 的「无过渡帧」。
- 允许的做法：离散步进，或退成静态文字提示（如「继续按住」）。离散步进的**档位按触控坐标量化，不按等分时长**：`visualRingProgress` 在按下后 100ms 起算（`HOLD_VISUAL_DELAY_MS`），量程是 100→750ms（`HOLD_TO_RECORD_MS`），四档落点约为 **262 / 425 / 588 / 750ms**。这样最后一档与真正触发时刻同帧，不会出现「环满了但还没触发」。**具体形态由 Critiquito 定，实现方不得自行拍定。**
- **行为验收（与 AC-3 一并判）**：reduceMotion 开启时，长按不足 0.75 秒松手**不触发采集**，满 0.75 秒**照常触发**，行为与关闭 reduceMotion 时一致。没有这条，「环不转了」会被误判为达标。

**二、D 类按输出形态枚举，不按辅助函数名枚举。** 见基线表。任何「只有 helper 名才是我要扫的东西」的写法都会漏——漏的形态已经出现两次。

**三、跟手不算 D 类。** 手指位移直接驱动重绘（抽屉跟手、列表跟手）不产生过渡帧，不要求 reduceMotion 介入。但如果实现里另起了帧循环（`withFrameNanos` / `Choreographer` / `ValueAnimator`）去插值，那就回到 D 类，要判。`CalendarScreen.kt:1685` 的 `snapTo(dragFraction)` 是松手瞬间钉位、随后接 `qingAnimateTo`，不算。

**四、守门测试要维护「原始动画 API 名单」本身。** 现在的守门只认 `tween/spring/Animated*/animate*AsState/animateScrollToItem/animateTo`，`withFrameNanos`、`Choreographer`、`ValueAnimator`、`ObjectAnimator`、顶层 `animate(` 都不在规则里——`VoiceFab` 就是这么漏过去的。**因此 AC-6 加一条：名单本身写在测试里，命中即红；确需豁免的逐条列在豁免清单并写明理由。** 名单挡不住「名字全新的写法」，这部分只能靠 review，必须在测试 KDoc 里写明，不得沉默略过。

**五、证据分档不合并。** 上面第一条的行为验收，代码层（分支存在、时长常量不变、`elapsed` 与触发判定未被改动）可由 Start QA 判；**真机行为（短按不触发、满 0.75 秒触发）不可判**——QA 无 ARM64 设备，APK 只有 arm64 包。真机那一半**并入 AC-7 但只作可选旁证，不作判据**：owner 顺手做则记 `[device]`，不做不扣，**任何情况下不得因为代码层通过就写成「已验收」**。

### 版本切分（2026-12-04 owner 现场定）

**v1.49.1 = AC-1 / AC-2 / AC-3 / AC-6 + 页面识别掉线三件（ZXY-13 / ZXY-16 / ZXY-14）+ 隐私文案修补。**

- **AC-4（九区铺满）与 AC-5（导航转场）不在 v1.49.1。** owner 原话「现在先暂时不做其他的动画」。§4b.1 的 23 条清单不删，留作后续版本依据。
- **AC-6 仍然有效、仍然要判**：守门测试是这一版交付的一部分，不因为它挡的是未来的新增就豁免。
- **AC-7（真机手感）不构成 v1.49.1 的发布条件**：这一版不铺动效，手感验收留给铺满那一版。owner 对 rc 包的确认只覆盖「掉线三件 + 文案」的可见行为。

### Unlock order

1. **AC-1 / AC-2 先做**（收 token + 对齐文档）。不收就铺，等于把四种手感播到九个区，之后返工。
2. **AC-3 同批做**。铺满会放大「关动画后有的区停有的区动」九倍，不能留到下版。
3. **AC-6 在 AC-1 之后立刻加**，让后续所有改动都被 CI 挡住。
4. **AC-4 / AC-5 按区推进**，每区一个可独立验收的提交。
5. **打到测试 APK 后交 owner（AC-7）**。owner 说手感不行的那一区，只回退那一区，不动其他。

### Proof Eng must attach

- 每条 AC 一份证据，带取证时间与取证环境。
- `[sim:api33]` 与 `[device]` 证据分开标注，不得混用。
- **测试 APK 必须由云端 CI 构建**，并给出可下载链接（见下方「测试 APK 交付」）。

### 测试 APK 交付

Owner 要能直接下载安装验手感。约束与做法：

- **必须是 `release` 变体，不能用 `debug` 包。** `build.gradle.kts:57` 给 debug 变体加了 `applicationIdSuffix`（`.sync3` / `.motionpreview2`），debug 包是**另一个独立应用**：盖不了正式版，也读不到老用户账本。**动效测试包只能走 `assembleRelease` → VPS 用 p12 签 → 放到下载目录**；CI 的 `android-build.yml` 产出的是**未签名** release 包，签名历来在 VPS 上做，这条链路不要弄混。
- **同包名 `com.qingheng.app`、同正式签名**，这样能覆盖装在现有正式版上，**老用户账本数据还在**，验动效才有真实内容可用。
- **交付给 owner 时按包名区分，不要按 `versionCode` 区分**：前面提到的 `com.qingheng.app.sync3`（debug、抽屉验收用）和本条的 `com.qingheng.app`（release 签名、动效验收用）`versionCode` 都是 71，靠版本号分不出谁是谁。
- **`versionCode` 保持 71（与线上 1.49.0 相同），不要往上加。** 这是为了留退路：Android 只拒「降级」（新 code < 旧 code），等于时允许重装。owner 验完不满意，直接把 1.49.0 再装回去即可，不需要卸载、不丢数据。**若把测试包 code 设成 72，装完就再也装不回 71，只能卸载重装，本地账本全丢。**
- **`versionName` 必须是可解析的语义化版本**（本 cut 随 `1.49.1` 走），不能带 `-motion` 之类后缀——`ReleaseVersion.parse` 解析失败会让更新比较全部失效（`build.gradle.kts:19-21` 已记过这个坑）。
- **正式发版时 `versionCode` 必须从 71 涨到 72。** 主更新通道（`zxyzx.me/installer/latest.json`）只判 `versionCode > 当前值`（`SiteUpdateChecker.kt:35`），`versionName` 不参与。只把 1.49.0 改成 1.49.1 而不涨 code，已装用户永远收不到更新。GitHub 回退通道另有一套：tag 必须精确等于 `v1.49.1`，且资产名以 `-signed.apk` 结尾（`ReleaseVersion.kt:113`）。**两条通道是独立条件，都得满足。**

### 版本命名规则（2026-12-04 owner 定）

**以后按 `v1.49.1`、`v1.49.2` 这样的小版本迭代，不跳大版本。** 具体到代码：

| 发布 | `versionName` | `versionCode` | 说明 |
|---|---|---|---|
| 已发 | `1.49.0` | 71 | 线上版本，回退基准 |
| 本 cut | `1.49.1` | **72** | 文案批 + 动效 |
| 下一个补丁 | `1.49.2` | 73 | 依此类推 |

三条推论，别搞混：

1. **`versionName` 走补丁号，`versionCode` 每次发布无条件 +1。** 两者不是同一个数，也不要求对应关系（`1.49.1` 对 72）。
2. **测试 APK 不在这个序列里**：它不进更新通道，`versionCode` 固定在 71 以便回退，`versionName` 借用目标版本号（本 cut 是 `1.49.1`）。
3. **不要为了「一次解决更多」跳到大版本**（例如 1.50.0）。跳大版本会让 `versionCode` 与补丁号脱钩，下一个补丁就没法再从 1.49.N 接着数。
- **不得进正式更新通道**：`/var/www/open-margin/installer/latest.json` 不动。测试包放独立路径 `/var/www/open-margin/test/`，页面与清单都独立，App 的自动更新永远看不到它。
- **交付物**：一个可直接点开下载的 URL + SHA-256 + 构建它的 Action run 链接。owner 扫一眼就能确认下的是哪个包。


---

---

## 5. 待 owner 单独决定（不属于任何 cut）

1. **`/root/workspace/agents` 37 个 agent worktree（1.1 GiB）**：本 cut 已证明不需要删它即可达标，是否仍有保留价值。
2. **`/root/.hermes/state.db` 2.0 GiB 活库**：本 cut 不需要动它；但磁盘长期趋势仍在恶化，这是根本原因，建议另立一条。
3. **`healthcheck.py` 的 10% 磁盘阈值**：这个盘 30 GiB，10% 硬门槛意味着必须长期保持 3 GiB 空闲。是否合理。
4. **`cc10-hermes-bridge` 崩溃循环**：今日 7,500+ 行日志，缺 `/opt/hermes-v0.22.6/.venv/bin/uvicorn`。停还是补。
5. **Wallos 扩展层对齐**：单源合并 M0–M3 未走完 M2，是否排期、排在哪一版。
6. **竞品调研启动**：Stalk 备好七家候选与定价 v0，等 owner 拍名单与频率（建议周一/三/五 09:00）。
7. **本地 VLM OCR 是否立项**：见 §3.1。（**已答：坐标走重写**）
8. **内置 AI 管账走哪条路**：见 §3.2.3。（**已答：手机本地 AI**）
9. **不可逆操作策略**：见 §3.2.5。（**已答：软删除 + 撤销**）
10. **内置 AI 的模型来源**：用户自配 API Key 还是清衡提供额度？（**已答：自备 Key，不做内置额度；以后有赞助商再走赞助商**）见 §3.2.8。
11. **软删除撤销期多长**：建议 7 天，等 owner 确认。

---

## 6. 本文档的维护规则

- **不再新开产品文档。** 新构想进 §3，新 cut 进 §4 的同一结构，待决事项进 §5。
- 构想与 cut 必须分开标注状态：**构想 ≠ 已排期 ≠ 已授权。**
- 代码事实引用须带**行号 + 核对基准 commit**；行号会变，引用前重新确认。
