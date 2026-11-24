# 隔离 LASLOG 后端联调（W09）

这些工具用真实 LAS LOG HTTP / BFF 和一次性 PostgreSQL 测试插件登录、确认、准入与关闭；页面测试用生成的真实前端及浏览器。身份是显式合成 fixture，不是官方账号/真实 SSO；代理运行在 `build/w09-login/` 新回环目录，进程自行停止。不要使用既有运行目录、世界或生产凭据。

## 当前配置入口

使用 JDK 25 准备[配套原生候选](../development/build.md#配套原生候选)和固定 [Paper/API/观察器/客户端](protocol-probes.md)。从隔离 LASLOG 的 `back-end/laslog-server/` 使用 JDK 21 和 Docker 执行下列命令。指定兼容 Node、固定 SDK Maven 库、当前插件根，并通过 `LASLOG_W09_BROWSER_WORKER` 和哈希固定 `LASLOG_W09_PAPER_CACHE_MANIFEST` / `LASLOG_W09_PAPER_CACHE_MANIFEST_SHA256` 提供浏览器及公开 Paper bootstrap 缓存；缺失不自动换版本。

```powershell
.\gradlew.bat verifyGatewayConfiguredEntry --offline --no-daemon --console=plain -PlaslogConfiguredEntryMode=positive -PlaslogNativePluginRoot=<isolated-plugin> -PlaslogNativeJavaHome=<jdk25> -PlaslogBrowserNode=<node.exe> -PlasSsoArtifactRepository=<reviewed-sdk-maven>
```

对应 `tools/w09-login/run_real_transfer.py --matrix configured --mode positive`：通过真实 `-native-cutover-all.jar` 和新 journal，而非 W09 bootstrap。配置专用外部等待时，明确确认当前连接仍不打开游戏 socket；随后用 Velocity `/server game` 发起该目标的当前准入。全矩阵还包括独立的 `limbo-initial-positive`、拒绝、后端不可达、撤权及端点解绑。单项不替代矩阵。已有浏览器／PG 正向记录到达目标 Paper 后因 keepalive 失败，未证明客户端可用；不要把较早成功演练或合成路由检查视为当前修复。

## 其他夹具与历史重放

| LAS LOG 任务 | 入口/范围 |
| --- | --- |
| `verifyGatewayNativeFlow` | `run_real_login.py`，独立 P/Limbo bootstrap + 真实 HTTP/PostgreSQL 登录、关闭。 |
| `verifyGatewayBrowserNativeFlow` | `run_real_confirmation.py`，独立 bootstrap + 真实 BFF 浏览器确认；指定 `LASLOG_W09_BROWSER_WORKER`。 |
| `verifyGatewayClosureRecovery` | `run_closure_recovery.py`，抓取后进程故障及历史精确关闭恢复。 |
| `verifyGatewayTransferNativeFlow` | 用保留的旧基线 `6d575d8b45564e294627aeefefb7bab493aafab0` 的插件根运行旧 Paper/转服矩阵，不是新 `--matrix configured`。 |
| `verifyGatewayNaturalExpiry` | 同一保留基线插件根，旧 `run_real_transfer.py --matrix expiry`，到期与中断恢复。 |
| `verifyGatewayConfiguredEntry` | 当前原生选服入口、新 `--matrix configured`，既有历史配置不作迁移兼容。 |

按任务显式提供 `-PlaslogNativePluginRoot` 和制品，不混用历史、新候选和运营进程。参见[配置和运行](../operations/configuration.md)及 LASLOG 仓库的 `specs/zh-CN/minecraft-gateway/configured-plugin-entry-contract.md`。物理关闭、端点准入、浏览器身份及游戏可用分别取证。
