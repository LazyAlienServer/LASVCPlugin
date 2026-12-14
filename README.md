# LASVCPlugin

LASVCPlugin 将 Velocity 接入 LASLOG：验证当前 Minecraft 连接的身份，为每次目标请求检查准入，并报告可核实的连接与到服状态。浏览器确认不授予游戏服访问资格。

| 你的任务 | 从哪里开始 |
| --- | --- |
| **玩家**：登录、浏览器确认、选择游戏服 | [玩家指南](docs/zh-CN/README.md#登录与选服) |
| **服务器管理员**：管理游戏服、登记网关与绑定端点 | [服务端与 LASLOG 管理入口](docs/zh-CN/README.md#登记与绑定) |
| **代理运维**：选择和安装制品、配置等候、隔离验收 | [配置和运行](docs/zh-CN/operations/configuration.md) · [固定版本和构建输入](docs/zh-CN/development/build.md#官方-velocity-配套构建) |
| **开发者**：定位源码、按规范改代码、跑针对性测试 | [开发说明](docs/zh-CN/development/build.md) · [本地验证](docs/zh-CN/verification/login-core.md) |

在插件根目录使用 JDK 25 执行 `./gradlew build --no-daemon --console=plain`（Windows：`.\gradlew.bat`）。标准构建不需要 LimboAPI，也不启动代理；普通 JAR 和 `-all.jar` 不含运行提供者。预发布候选 `v1.1.0-rc.1` 的唯一运行包是经 `verifyStockProviderJar` 检查的 `LASVCPlugin-1.1.0-rc.1-stock-all.jar`，仅适用于官方 Velocity **4.1.0 build 22**。安装前按[构建说明](docs/zh-CN/development/build.md#官方-velocity-配套构建)核对随附的 SHA-256。默认 Limbo 等候另装固定 LimboAPI，不装 LimboAuth；也可明确选择专用等候后端，不支持 `AUTO` 等候或自动回退。

[文档索引](docs/README.md)区分构建检查、[隔离组件联调](docs/zh-CN/verification/laslog-integration.md)和[历史复现](docs/zh-CN/verification/protocol-probes.md)。任何一项都不替代生产验收。
