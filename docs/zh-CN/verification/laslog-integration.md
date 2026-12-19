# 官方 Velocity 隔离联调

这条联调路径用候选运行包 `LASVCPlugin-1.1.0-rc.2-stock-all.jar`、官方 Velocity 4.1.0 build 22、固定 LimboAPI 和独立的 Paper 后端，连接真实 LASLOG HTTP／BFF、一次性 PostgreSQL 及真实浏览器。身份由隔离夹具提供，不代表真实 SSO 或官方 Minecraft 账号。运行只用新回环目录，不用既有运行目录、世界或生产凭据。

## 准备固定输入

在独立插件根目录用 JDK 25、Python 3 和 npm。按[构建说明](../development/build.md#官方-velocity-配套构建)准备 LimboAPI，再向 `ref/` 提供以下两项；不要按同名 `SNAPSHOT` 替换：

| 制品 | SHA-256 |
| --- | --- |
| `ref/ViaVersion-5.11.1-SNAPSHOT.jar` | `c40e43397d83de8a715e5763556cad7377b9efd94a1b2ea8ffce0fb46de4e15a` |
| `ref/ViaBackwards-5.11.1-SNAPSHOT.jar` | `ad45b4cca1c246a489a9c38fe7cb39f9718af17149b3bfd0468051d9a2404951` |

```powershell
python tools/stock-flow/prepare_paper_api.py
python tools/stock-flow/prepare_paper_client.py
.\gradlew.bat verifyStockProviderJar paperObserverJar --no-daemon --console=plain
```

Paper API 准备脚本下载或核对 `build/stock-flow/paper-api/paper-api-26.2.build.92-stable.jar`。客户端脚本要求 PATH 中有 npm，按 `tools/stock-flow/paper-client/package-lock.json` 安装至 `build/stock-flow/paper-client/node_modules`。`paperObserverJar` 生成 `build/libs/LASVCPlugin-1.1.0-rc.2-paper-observer.jar`，只装在此次隔离运行的 Paper 中；它记录 `LASLOG_STOCK_PAPER_JOIN`，向已到服的客户端发送 `LASLOG_STOCK_PAPER_READY`，不授予准入。代理包是另一个产物 `build/libs/LASVCPlugin-1.1.0-rc.2-stock-all.jar`。

## 从 LASLOG 执行

从配对的 LASLOG 检出执行 [LASLOG 服务端验证入口](https://github.com/LazyAlienServer/LASLOG/blob/develop/back-end/laslog-server/README.md)的 `verifyGatewayStockFlow`，不要在此插件仓库执行该 Gradle 任务。记录所测的两仓提交和制品散列，不把其他版本的结果移作本次证据。

这条夹具使用 Windows（调用 `keytool.exe` 和 `taskkill`）。先在隔离 LASLOG 检出的 `front-end/` 用项目指定的 Node 和 Yarn 执行 `yarn install --immutable`、`yarn build`，并安装 Chromium（`yarn playwright install chromium`）。再从 `back-end/laslog-server/` 使用 JDK 21、运行中的 Docker 和 PATH 中的 `python`，提供 Node 可执行文件、已审阅的 SDK Maven 仓库、隔离插件绝对路径、JDK 25 路径及所测 `-stock-all.jar` 的 SHA-256。先按下面的表准备固定输入，再执行：

```powershell
.\gradlew.bat verifyGatewayStockFlow -PlaslogStockPluginRoot=<abs> -PlaslogStockJavaHome=<jdk25> -PlaslogBrowserNode=<node> -PlaslogStockPluginSha256=<hash> -PlasSsoArtifactRepository=<sdk repo>
```

启动前为 `tools/stock-flow/run_flow.py` 所在的测试进程提供：

| 环境变量 | 固定输入 |
| --- | --- |
| `LASLOG_STOCK_VELOCITY_JAR` | 官方 Velocity 4.1.0 build 22，SHA-256 `bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d`。 |
| `LASLOG_STOCK_PAPER_JAR` | 官方 Paper 26.2 build 92，SHA-256 `059d00bbce0fa1707739618b3276f5c80b9655dc0f964306fa799a9c7cb01cc2`。 |
| `LASLOG_STOCK_PAPER_CACHE_MANIFEST` | 指向已审阅公开 Paper bootstrap 缓存的 JSON 清单：`files` 数组中的每项含 `sourcePath`（建议绝对路径）、`destinationRelativePath`（限 `cache/`、`libraries/` 或 `versions/` 下）及 `sha256`。不含现有配置、世界或凭据。 |
| `LASLOG_STOCK_PAPER_CACHE_MANIFEST_SHA256` | 上述清单的 SHA-256。 |
| `LASLOG_STOCK_ACCEPT_PAPER_EULA` | 阅读并接受 [Minecraft EULA](https://aka.ms/MinecraftEULA) 后，显式设为 `true`；仅用于此次一次性 Paper 运行。 |

## 核对结果

任务通过时测试输出包含 `STOCK_FLOW_EVIDENCE`，其指向的 `stock-flow-result.json` 中 `passed` 为 `true`。分别核对：Chromium 明确确认前无准入；A 服确实到达、客户端可移动；拒绝进 B 时 A 仍可用；授权后在同一连接上实际到达 B；退出后有该连接的物理关闭回执。任务失败时看测试报告给出的证据目录和 `runner.log`；若前置输入未通过检查，结果文件可能尚未生成。

脚本只验证默认 Limbo 路径。验证专用后端时，在独立回环环境按[运维手册](../operations/configuration.md#选择等候方式)增加专用后端。分别检查：配置名不匹配时插件不启用；已注册但不可达或被踢时不回退；实际到等候服才收到链接，等候服不出现在业务端点或游戏活动中；确认前 `/server` 不进游戏服，确认后原连接不自动转服，新请求单独准入；断线后迟到确认不能入服。

两条路径都不替代实际部署验收。历史定制代理和旧矩阵见 [Git 历史复现](protocol-probes.md)。
