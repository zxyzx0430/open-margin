# AGENTS.md — 清衡 / Open Margin

本文件面向 AI agent 和新贡献者。动手前先读 `docs/INDEX.md`（142 个既有文档的分级索引）；只有 `current` 类别可作为实现依据。

## 项目结构

| 目录 | 内容 |
|---|---|
| `android/` | Kotlin + Jetpack Compose 客户端；namespace `com.qingheng.app`，debug applicationId 后缀 `.sync3` / `.motionpreview2` |
| `backend/` | FastAPI Finance API、SQLite、MCP 服务（`mcp_service.py`）、OAuth（`oauth_support.py`）、同步（`sync_v2.py`） |
| `deploy/` | Compose 部署、`wallos-extension/` PHP 扩展、`backup.py`、`feedback-server/`、`installer/`、`windows/setup/` |
| `docs/` | 产品/设计/部署文档；入口 `docs/INDEX.md`；`docs/evidence/` 是验收证据 |
| `evals/` | 评测语料（`datasets/`）、runner、报告（`reports/`）；运行说明见 `evals/README.md` |
| `scripts/` | 发布、验收、smoke 脚本 |

根目录另有 `compose.yaml`、`.env.example`、`secrets/`（不入库）。

## 构建与测试（命令取自 `.github/workflows/`）

后端：

```sh
python -m pip install -r backend/requirements.txt 'httpx>=0.27,<1'
(cd backend && python -m unittest discover -p 'test_*.py' -v)
(cd deploy/feedback-server && python -m unittest discover -p 'test_*.py' -v)
(cd deploy/installer && python -m unittest discover -p 'test_*.py' -v)
```

Android：

```sh
cd android
bash app/download-asr-model.sh && bash app/download-asr-model.sh --check
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs="-Xmx4g -Dfile.encoding=UTF-8" -PopenMarginScreenshotWatcher=true testDebugUnitTest assembleDebug
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs="-Xmx4g -Dfile.encoding=UTF-8" -PopenMarginScreenshotWatcher=true assembleRelease
```

评测：

```sh
python -m unittest discover -s evals/runner -p 'test_*.py' -v
python evals/runner/run_backend_eval.py --out evals/reports/local/backend.json
(cd android && ./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs="-Xmx4g -Dfile.encoding=UTF-8" -PopenMarginScreenshotWatcher=true -PevalReportOut=../evals/reports/local/android.json :app:testDebugUnitTest)
python evals/runner/run_multimodal_eval.py --out evals/reports/local/multimodal.json
python evals/runner/score_report.py --android evals/reports/local/android.json --backend evals/reports/local/backend.json --multimodal evals/reports/local/multimodal.json --out evals/reports/local/score
```

公开就绪与隔离清洁安装（仅 staging）：

```sh
python scripts/check-public-ready.py
python -m compileall -q backend deploy scripts
cp .env.example .env
sed -i 's/FINANCE_API_PORT=8767/FINANCE_API_PORT=18767/;s/WALLOS_PORT=18082/WALLOS_PORT=18083/' .env
python scripts/init-config.py --url https://finance.example.com/finance
docker compose -p pfs-acceptance up -d --build
for i in $(seq 1 50); do curl -fsS --max-time 3 http://127.0.0.1:18767/health >/dev/null 2>&1 && curl -fsS --max-time 3 http://127.0.0.1:18083/health.php >/dev/null 2>&1 && break; sleep 3; done
python -m pip install 'requests>=2.31,<3'
python scripts/smoke_clean_install.py
docker compose -p pfs-acceptance down -v
```

Windows 部署脚本：

```powershell
Invoke-Pester -Path deploy/windows/setup/tests -Output Detailed -PassThru
```

## 当前事实源

`docs/INDEX.md` 是总索引。最常用的 5 份：

1. `README.md` — 项目总览、能力与测试入口。
2. `docs/PRD.md` — owner 指定的唯一产品活文档（当前 DRAFT v13）。
3. `docs/DESIGN_SYSTEM.md` — UI/动效/颜色/圆角唯一标准。
4. `docs/MCP_V120_COMPATIBILITY.md` — MCP 47 工具与权限语义。
5. `docs/DEPLOY_WINDOWS.md` / `docs/DEPLOY_VPS.md` — 部署事实源。

## 代码与提交约定

- Conventional Commits：`feat|fix|docs|test|refactor|chore|release(scope): 摘要`，PR 号追加 `(#NNN)`。
- 近 100 条常见 scope：`android`、`backend`、`mcp`、`settings`、`catalog`、`csv`、`release`、`diagnostics`、`wallos`。
- 分支：`zxyzx0430/<topic>`、`feat/<topic>`、`fix/<topic>`、`docs/<topic>`、`release/<version>`；合并目标 `main`。
- 没有明确要求不 commit / push；不 force push；不覆盖别人的未提交改动。

## 硬规则

- 改代码前先读 `docs/INDEX.md`；`historical` / `evidence` / `unknown` 不是实现依据。
- 不修改生成的 release 产物：`deploy/installer/latest.json`、APK/AAB、`android/app/build/`、`evals/reports/local/`、`releases/`；更新清单走 `deploy/installer/publish_latest.py`。
- 不移动或删除现有文档；归档建议写进 PR，由 owner 决定。
- 测试按改动范围执行上面的命令；没实际跑过的测试不得写成“通过”。
- 不提交真实账单、token、密钥、数据库或 ASR 模型资产（模型由 `android/app/download-asr-model.sh` 下载）。
- MCP 新工具必须显式加入 `backend/mcp_access.py` 权限表；读写分离，未知工具 fail-closed。
- 提交前确认 `git status` 可解释；不跑 `git clean`，不覆盖本机 secrets。

## 已知文档偏差

- `README.md` / `README.en.md` 的 MCP 工具表写 46 个，当前代码 47 个（漏 `set_category_parent`）。
- `docs/ANDROID_UPDATES.md` 标题停留在 v1.2.0-RC8，当前版本 1.49.7。
- 旧文档中的 `com.bookkeeping.app` 路径应读作 `com.qingheng.app`（2026-12 已改名）。
