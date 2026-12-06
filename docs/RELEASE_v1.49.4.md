# v1.49.4 出包 Runbook

> 状态：仓库内准备完成。**本 PR 不 tag、不建 Release、不推 `latest.json`、不 purge、不改密钥。**
>
> 硬约束（owner 原话）：「你要保证更新是可以迁移的，不要另外下一个包。」这一版只能是**同一个包名、同一签名**的原地升级：
> 不许出 debug 变体、不许 `.sync3` 并存包、不许迁移工具包。装不上或签名不一致时，停下来查，不要靠卸载重装绕过。

## 0. 版本与签名基线

| 项 | 值 | 单一来源 |
| --- | --- | --- |
| `applicationId` | `com.qingheng.app` | `android/app/build.gradle.kts` |
| `versionName` | `1.49.4` | 同上 |
| `versionCode` | `74` | 同上 |
| 签名证书 SHA-256 | `0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad` | 1.49.0 起的正式密钥 |
| 签名位置 | VPS 专用密钥 | 仓库不含 keystore/p12 |

- `UpdateVersionPolicy.CURRENT_TAG` 由 `BuildConfig.VERSION_NAME` 派生，所以版本号只需要改 `build.gradle.kts` 一处。仓库没有 `pubspec.yaml` / `package.json` 之类的第二版本源。
- CI 的 `android-build.yml` 只产出**未签名** release APK；签名历来在 VPS 上做（`android/README.md`、`docs/PRD.md` 已写明）。不要试图在 CI 或本机新增签名配置。
- 更新通道只比较 `versionCode`（`SiteUpdateChecker.kt`），`versionName` 不参与。`versionCode` 不涨到 74，已装 1.49.3 的用户永远收不到更新。

## 1. 出包前检查（本地）

```bash
git fetch origin
git switch main
git pull --ff-only
git status --short --branch

grep -nE '^\s*(versionCode|versionName)\s*=' android/app/build.gradle.kts
# 期望：
#   versionCode = 74
#   versionName = "1.49.4"
```

只改这一处版本元数据。文档里的历史版本号（1.49.3、1.49.2…）是记录，不要批量替换。

打包清单检查（Windows 安装器 + Docker 镜像都必须包含 `backend/` 的全部运行时文件）：

```bash
python scripts/check_backend_packaging.py
# 期望：packaging=OK runtime=31 installer=31 dockerfile=30

python -m unittest discover -s backend -p 'test_packaging_manifest.py' -v
# 期望：Ran 11 tests ... OK

python -m unittest discover -s deploy/installer -p 'test_*.py' -v
# 期望：Ran 30 tests ... OK
```

`check_backend_packaging.py` 失败时会直接点名缺哪个文件、该加到 `OpenMargin.iss` 还是 `backend/Dockerfile`。不要用通配符或跳过检查来「修」它：清单是有意写死的，新增模块必须显式入清单。

PR 上必须绿的 workflow（与本次改动相关的）：

- `Build Android APK`
- `Test Finance Backend`
- `Open Source Readiness`
- `Windows Setup Installer`
- `Windows Setup Engine Tests`
- `Windows Install Script Syntax`
- `Open Margin Evaluation Suite`
- `Clean Install Smoke Test`

## 2. tag 与 CI 产物

### 2.1 打 tag

tag 必须指向包含 `versionCode = 74` 的合并提交：

```bash
RELEASE_COMMIT=$(git rev-parse main)
git show "${RELEASE_COMMIT}:android/app/build.gradle.kts" | grep -E 'versionCode|versionName'
# 期望：versionCode = 74 / versionName = "1.49.4"

git tag -a v1.49.4 -m "清衡 v1.49.4" "${RELEASE_COMMIT}"
git push origin v1.49.4
```

### 2.2 tag 触发的 Windows / 离线包

`windows-setup-installer.yml` 在 `v*` tag 上运行：

- `installer` job：构建 `OpenMargin-Setup.exe`，做干净安装、原地修复、卸载保留数据检查；
- `installed-payload` job：用 Docker 构建安装器实际落盘的 payload 并跑冒烟测试；
- `offline-bundle` job：构建 `OpenMargin-Offline-1.49.4.tar.gz`、`.sha256`、`.manifest.json`；
- `publish-installer` job：如果 draft release 不存在就先创建，然后上传安装器与校验和。

```bash
gh run list --workflow=windows-setup-installer.yml --limit 5 \
  --json databaseId,headSha,event,status,conclusion,createdAt
gh run watch <run-id> --exit-status
```

CI 完成后应存在一个 **draft** release，先有 5 个资产：

```bash
gh release view v1.49.4 --json isDraft,assets \
  --jq '{isDraft, assets: [.assets[].name]}'
# 期望：isDraft=true
#   OpenMargin-Setup.exe
#   OpenMargin-Setup.exe.sha256
#   OpenMargin-Offline-1.49.4.tar.gz
#   OpenMargin-Offline-1.49.4.tar.gz.sha256
#   OpenMargin-Offline-1.49.4.manifest.json
```

### 2.3 Android 未签名 release 包

**`android-build.yml` 不在 tag 上触发。** 未签名 release APK 要从 main 的推送 run 取，或对 tag 手动 dispatch：

```bash
RELEASE_COMMIT=$(git rev-parse v1.49.4^{commit})
gh run list --workflow=android-build.yml --branch main --limit 10 \
  --json databaseId,headSha,conclusion,createdAt
# 选 headSha == ${RELEASE_COMMIT} 且 conclusion == success 的 databaseId

gh run download <run-id> --name finance-collector-unsigned-release --dir release-unsigned
# release-unsigned/app-release-unsigned.apk
```

artifact 保留 7 天；过期或没有对应 run 时，对 tag 手动跑一次：

```bash
gh workflow run android-build.yml --ref v1.49.4
gh run list --workflow=android-build.yml --limit 5 --json databaseId,headSha,event,status
```

该 workflow 对 debug 与 release 都显式传了 `-PopenMarginScreenshotWatcher=true`，release 包的截图监听能力与正式版一致；`BUILD_STAMP` 是 `${GITHUB_SHA::7}`，只用于人眼对号。

## 3. 在 VPS 上用既有密钥签名

这一步沿用 VPS 上既有的密钥和既有签名流程；仓库不记录密钥路径、口令或别名，本 PR 也没有新增/切换任何签名配置。

必须满足：

- 输入是 2.3 取到的、来自 release commit 的 `app-release-unsigned.apk`；
- 使用 1.49.0 起的同一枚正式证书，不新建密钥、不使用 debug key；
- 输出命名为 `open-margin-1.49.4-<commit8>.apk`（与 1.49.3 的 `open-margin-1.49.3-9875f9c2.apk` 同约定）。

签名后立刻做第 4 节校验。校验不过，不上传、不写 manifest。

## 4. 校验签名 APK（必须全过）

### 4.1 一条命令

```bash
python3 deploy/installer/verify_release_apk.py \
  --apk "open-margin-1.49.4-<commit8>.apk" \
  --build-tools "${ANDROID_HOME:?set ANDROID_HOME}/build-tools/35.0.0"
```

脚本的期望 package/version 直接读 `android/app/build.gradle.kts`，证书默认就是上面那枚正式证书，因此 APK 不可能和源码版本悄悄错开。期望输出：

```text
package=com.qingheng.app versionCode=74 versionName=1.49.4 minSdk=24 targetSdk=35
signer_dn=...
zipalign=checked
verify=OK versionCode=74 versionName=1.49.4 cert_sha256=0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad
```

### 4.2 原始命令与期望值

```bash
BT="${ANDROID_HOME}/build-tools/35.0.0"

"$BT/aapt" dump badging "open-margin-1.49.4-<commit8>.apk" | head -1
# package: name='com.qingheng.app' versionCode='74' versionName='1.49.4' ...

"$BT/apksigner" verify --print-certs "open-margin-1.49.4-<commit8>.apk"
# Signer #1 certificate SHA-256 digest: 0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad

"$BT/apksigner" verify --verbose "open-margin-1.49.4-<commit8>.apk" | grep 'Verified using'
# 至少 v2 scheme: true（minSdk 24 起可安装）；v1 由签名参数决定

"$BT/zipalign" -c -v 4 "open-margin-1.49.4-<commit8>.apk"
# exit code 0
```

| 检查项 | 期望值 |
| --- | --- |
| package | `com.qingheng.app` |
| versionCode | `74` |
| versionName | `1.49.4` |
| signer 数量 | 1 |
| 证书 SHA-256 | `0029505dc7dde6eff220b37e9db8cbe467235dfc9d3a948519f3f5b722c354ad` |
| `application-debuggable` | 不出现 |
| zipalign | exit 0 |

任何一项不符就停下。尤其是签名不一致：设备上会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，唯一「修复」方式是卸载重装，等于清空本地账本——这正是这一版要避免的事故。

## 5. 完成 GitHub Release

上传已签名的 APK，并核对资产摘要：

```bash
sha256sum "open-margin-1.49.4-<commit8>.apk"
gh release upload v1.49.4 "open-margin-1.49.4-<commit8>.apk" --clobber

gh release view v1.49.4 --json isDraft,assets \
  --jq '{isDraft, assets: [.assets[] | {name, size, digest}]}'
# 期望 6 个资产（5 个 CI 产物 + 已签名 APK），APK digest 与 sha256sum 一致
```

Release 正文必须**单独一行**写组件范围；1.49.4 同时包含 Android 与 backend/Windows 变更，所以是：

```text
<!-- open-margin-components: android,server -->
```

不要写两行范围标记。正文其余内容按合并的 PR 写用户可见变化，不要复制 tag message 当正文。

```bash
gh release edit v1.49.4 --draft=false --latest --notes-file release-notes.md
gh release view v1.49.4 --json isDraft,tagName,publishedAt,assets --jq '.'
# 期望：isDraft=false
```

## 6. 发布 `latest.json`（Cloudflare purge + 公网回读）

前提：第 4 节全部通过，且第 5 节上传的 APK 与这里要发布的文件是同一个字节。

`notes.json` 里 `notes` / `notesEn` 各 1–5 行、不能有空行：

```json
{
  "notes": ["……", "……"],
  "notesEn": ["...", "..."]
}
```

```bash
export CLOUDFLARE_API_TOKEN='<从密码管理器读取，不写进仓库/命令行历史>'
export CLOUDFLARE_ZONE_ID='<从密码管理器读取>'

APK_NAME="open-margin-1.49.4-$(git rev-parse --short=8 HEAD).apk"
python3 deploy/installer/publish_latest.py \
  --apk "/root/open-margin-release/${APK_NAME}" \
  --apk-name "${APK_NAME}" \
  --installer-dir /var/www/open-margin/installer \
  --version-name 1.49.4 \
  --version-code 74 \
  --notes-file notes.json \
  --base-url https://zxyzx.me/open-margin/installer \
  --purge
```

期望输出（关键行）：

```text
alias=open-margin-latest.apk -> open-margin-1.49.4-<commit8>.apk
versionCode=74 versionName=1.49.4 size=<APK 字节数>
sha256=<APK 的 sha256>
purged=3 urls
verify=OK (manifest, HEAD size, downloaded sha256)
```

`--purge` 会用 Cloudflare 清掉 manifest、版本化 APK、`open-margin-latest.apk` 三个 URL；缺少 `CLOUDFLARE_API_TOKEN` / `CLOUDFLARE_ZONE_ID` 时脚本直接失败，不会留下「本地已写、公网还是旧版」的状态。不要用 `--skip-verify` 发正式版。

发布后独立复核：

```bash
python3 deploy/installer/publish_latest.py --verify-only \
  --installer-dir /var/www/open-margin/installer \
  --base-url https://zxyzx.me/open-margin/installer
# 期望：verify=OK versionCode=74 versionName=1.49.4

curl -fsSL https://zxyzx.me/open-margin/installer/latest.json
curl -fsSI "https://zxyzx.me/open-margin/installer/${APK_NAME}" | grep -i content-length
curl -fsSL https://zxyzx.me/open-margin/installer/open-margin-latest.apk | sha256sum
```

`latest.json` 的 `size`、`sha256`、`apkUrl` 必须与下载到的字节一致；`Content-Length` 必须等于 `size`。不一致按第 8 节回滚。

## 7. v1.49.3 → v1.49.4 覆盖安装验证

前置：一台已安装 v1.49.3（同一正式签名）且带有真实账本数据的手机。**不要卸载旧版。**

```powershell
adb install -r .\open-margin-1.49.4-<commit8>.apk
# 期望：Success

adb shell dumpsys package com.qingheng.app | Select-String 'versionCode=|versionName='
# 期望：versionCode=74  versionName=1.49.4
```

升级前后逐项截图或记录，确认数据保留：

| 模块 | 检查 | 通过标准 |
| --- | --- | --- |
| 账本 | 首页本月支出/收入、账单条数、最近一笔时间 | 升级前后一致 |
| 账单详情 | 打开一笔升级前就有的老账单 | 金额、商户、分类、时间、截图都在 |
| 预算 | 每个预算的金额、周期、分类 | 一致 |
| 订阅 | 订阅条数、下次扣费日、停用/提醒状态 | 一致 |
| 设置 | 同步服务器地址、账本 ID、语言、截图监听、自动记账开关 | 一致 |
| WebDAV | 设置 → 「WebDAV 网盘自动备份」里的地址、用户名、远程目录、上次备份时间 | 一致 |
| 1.49.4 数据迁移 | 标签、二级分类 | 迁移后可见；老交易的分类不变 |

如执行「立即备份」，会新建一份 WebDAV 快照；这是可选的额外验证，不是必需步骤。验收用的截图和账本内容不要提交进仓库。

## 8. 应用内更新链路

`latest.json` 发布后，在另一台仍装 1.49.3 的手机上走真实更新路径：

1. 打开 设置 → 关于与更新 → 检查更新；
2. 应显示「发现新版本 v1.49.4」，大小与 `latest.json` 的 `size` 一致；
3. 下载并覆盖安装，装完 `versionCode=74`；
4. 再按第 7 节的表格抽查账本、预算、订阅、设置、WebDAV。

这是 `latest.json` + `open-margin-latest.apk` 别名 + Cloudflare purge 的唯一端到端证明；只跑第 4 节的 APK 校验不够。

## 9. 回滚

- `publish_latest.py` 在覆盖前会把旧 manifest 备份为 `latest.json.bak-<timestamp>`。
- 需要回滚 manifest 时，恢复该备份，然后再次 purge 三个 URL（manifest、当前 APK、`open-margin-latest.apk`）。
- 回滚 manifest 只阻止后续更新提示，**不会把已经升到 1.49.4 的手机降级**。
- `--allow-downgrade` 只用于有意回退 manifest；正常发布不要带。
- GitHub Release 是转为 draft、标记 prerelease 还是删除，由 owner 决定；本 runbook 不替你执行。

## 10. 本轮实测 / 只能出包时验证

### 本轮实际跑过

- `grep` 确认 `android/app/build.gradle.kts` 是 `versionCode = 74`、`versionName = "1.49.4"`。
- `python scripts/check_backend_packaging.py` → `packaging=OK runtime=31 installer=31 dockerfile=30`。
- `python -m unittest discover -s backend -p 'test_packaging_manifest.py' -v` → 11 tests OK。
- `python -m unittest discover -s deploy/installer -p 'test_*.py' -v` → 30 tests OK（含新增 20 个签名校验用例）。
- `verify_release_apk.py` 用本机 Android build-tools 35.0.0 对一个**历史已签名 APK**（v1.48.1，证书同为 `0029505d…`）实跑：`verify=OK`，zipalign、证书解析、版本解析都走的是真实 `aapt`/`apksigner`/`zipalign`。换成 1.49.4 的期望值时，它会正确报出 package/versionCode/versionName 三项不符。
  - 这证明的是工具调用与解析链路；**不是** 1.49.4 的签名包。
- PR 的 CI 结果在提 PR 后另行盯到全绿；本文件落盘时尚未跑完。

### 只能出包时验证

- VPS 使用既有正式密钥签 1.49.4 APK，以及第 4 节对真实包的全部期望值。
- tag 触发的 Windows 安装器、离线包、`installed-payload` 冒烟，以及它们与 `windows-release.txt` 的 revision 一致性。
- `publish_latest.py --purge` 使用真实 Cloudflare 凭据，以及公网 manifest / HEAD / 下载哈希回读。
- 真机 v1.49.3 → v1.49.4 覆盖安装后的账本、预算、订阅、设置、WebDAV 保留，和应用内更新提示。

## 11. 已知偏差（本轮没有改发布流程）

1. **v1.49.3 的 GitHub 资产名不以 `-signed.apk` 结尾。** `open-margin-1.49.3-9875f9c2.apk` 不满足 `ReleaseVersion.isSignedApkName`，所以 GitHub 回退通道不会把 1.49.3 当成可用 APK；主通道 `latest.json` 正常。本 runbook 沿用 1.49.3 的实际命名 `open-margin-1.49.4-<commit8>.apk`。是否改成 `-signed.apk` 需要 owner 决定，本次不擅自改。
2. **v1.49.3 的 Release 正文没有组件范围标记。** 按 `docs/ANDROID_UPDATES.md`，正文必须有一行 `<!-- open-margin-components: ... -->`；本版补 `android,server`。
3. **`android-build.yml` 不在 tag 上触发。** 未签名 release APK 只能从 main 的推送 run 取，或对 tag 手动 dispatch；本次没有改 workflow。
4. **`windows-setup-installer.yml` 的非 tag `workflow_dispatch` 默认版本是 `1.3.0`。** 只影响手动构建；tag 构建从 tag 取版本。本次没有改。
5. 本次没有改任何 CI workflow、业务代码、依赖或签名配置。
