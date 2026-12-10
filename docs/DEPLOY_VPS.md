# 清衡 Open Margin｜VPS / Linux 部署

与 Windows 使用**同一份源代码、同一套双向同步协议**。区别只有部署主机是否长期开机及 HTTPS 访问方式。

## 新安装

需要 Linux、Docker Engine + Compose v2、自己的有效 HTTPS 域名、Nginx 或等效反向代理。安装：

    git clone https://github.com/zxyzx0430/open-margin.git
    cd open-margin
    cp .env.example .env
    python3 scripts/init-config.py --url https://your-finance-domain.example/finance --owner-id 1
    docker compose config -q
    docker compose up -d --build
    docker compose ps
    curl http://127.0.0.1:8767/health

把 deploy/nginx-locations.conf.example 的示例添加到已启用 HTTPS 的 server 块里。**不要把明文端口 8767 和 18082 暴露到公网。** 安全地注册首位 Wallos 用户后再允许外部访问登录页。

### 手机扫码配对（新版）

账本所有者登录 VPS 的清衡 Wallos 管理页面后，通过头像菜单 →「手机配对」→「生成配对二维码」显示二维码。安卓清衡 App 的「同步 → 重新配对」直接扫描；二维码使用 Windows 已有的 v1 格式（HTTPS URL、设备密钥、`server_id`）。手机先做只读身份验证，用户确认后才开始同步。

二维码仅在所有者点击后通过后端接口生成，不写入静态 HTML、日志或浏览器持久存储；页面 5 分钟后隐藏。但现有 v1 二维码携带**长期有效设备密钥**，隐藏不等于令牌过期，勿截图/分享，泄露时需安全轮换密钥并重新配对。此轮不自动轮换已有密钥以免断开已连接手机。

后台通过 Wallos 的服务器端密钥访问受保护的 Finance API；不得将密钥或配对 JSON 暴露到公开页面或 CDN 缓存。生产升级需重建 Finance API 和 Wallos 镜像，但不能重建数据库卷。

**手动备用方式：**

Android 设置 → 双向同步：
- **服务器 HTTPS 地址：** https://your-finance-domain.example/finance
- **设备密钥：** secrets/backend.env 内的 FINANCE_DEVICE_TOKEN
- 发送一笔合成测试记录，检查服务器保存；随后在网站上修改商户/金额并验证下载到手机，再测试手机删除及服务器的删除墓碑。

## 现有 VPS 升级

生产部署不能直接重建数据库。先使用 SQLite 在线备份交易库、Wallos 库和 OAuth 库，验证完整性；用隔离测试库跑回归、保留当前容器镜像和代码回滚点，再把精确版本部署上线。详见 docs/SINGLE_SOURCE_OPERATIONS.md。

更新时同时重建 Finance API 和 Wallos 扩展。更新后的订阅同步使用服务端版本，手机和网页修改同一订阅时保留待确认结果。旧版手机可以拉取和创建订阅，已有订阅遇到版本冲突时需升级 App 后裁决。

使用宿主机反向代理时，如后端日志或连接调试显示所有请求来自同一个 Docker 网关，请在 backend.env 的 FORWARDED_ALLOW_IPS 填写 Finance 容器实际看到的受信任代理地址。Nginx 示例用它观察到的来源覆盖 X-Forwarded-For。仅信任代理地址，保留 Finance 端口的回环绑定。

新备份位于 `snapshot-日期-时间-批次号/`，用 `manifest.json` 判断批次是否完整。恢复前停止 Finance API 和 Wallos。按同一批次恢复数据库文件，保留 Finance 卷上的授权状态数据库。恢复新快照会自动切换同步身份。恢复旧格式的交易快照后，在启动服务前运行 `docker compose --profile maintenance run --rm backup python /scripts/backup.py --mark-restored`。

恢复后先核对服务器和手机账本，再继续同步。手机暂停同步时仍保留本地记录。升级或从快照恢复后需要重新登录清衡网页并授权 AI 连接，可从 Wallos 菜单的「AI 连接」查看并撤销授权。日历的 iCalendar 导出使用独立只读链接，已有外部日历订阅需在升级或恢复后重新生成链接。应用新 Nginx 示例，让公网入口拒绝 Wallos 数据库目录、旧日历接口和内部桥接 API。

## 同步语义

- 手机和网站的新增、修改、删除都通过递增版本日志同步；被删除交易有墓碑，旧客户端重试无法复活。
- 冲突按修改时间和版本判断；时钟偏差或近同时发生的冲突保留待确认，不会静默覆盖。
- 电脑/VPS 离线时 Android 本地记录照常产生；网络恢复后上传和下载。
- 手机和服务器之间同步交易和订阅。服务器预算与 OAuth 配置由服务端管理。
- Windows 部署与 VPS 部署是二选一，使用相同的 Android HTTPS URL 配置界面；两台不同服务器不会自动合并成一份账本。

### 交易批量推送失败后的恢复

`POST /api/v2/sync/push` 按 `operations` 的顺序处理，每项在一个 SQLite 事务内同时提交交易变更、同步日志和幂等回执。版本冲突和受退款或对账关联保护的交易仍在逐项 `results` 中报告。遇到 HTTP 错误时，服务端回滚当前项，前面已提交的项可以拉取，剩余项留待调用方重试。

默认成功响应仍为 `{"results": [...]}`，失败沿用旧客户端的 HTTP 状态和响应。批量调用方可在请求中传 `"protocol_version": 2`，在开始处理后的失败响应中额外读取 `results`（失败前已处理的结果）、`failed.index`（从 0 开始）、`failed.mutation_id` 和 `not_attempted`（失败项之后未处理的条数）。只有 `status: "applied"` 确认对应操作已提交。请求整体未通过输入校验时，还没有逐项回执。

断线或收到不完整响应时，使用原 `mutation_id`、原内容和原顺序重试。已提交项返回原 `revision` 并标记 `replayed: true`，其余项继续处理。对已提交的键改动内容会返回 409。收到可修正的失败后，只修正确实未提交的项，再重发原批或从失败位置继续。拉取时以每页的 `cursor` 续页，前段已提交的日志在后续批次失败时仍可见。
