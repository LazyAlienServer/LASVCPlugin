# LASVCPlugin

LASVCPlugin 把 Velocity 接入 LASLOG，为 Minecraft 连接核对身份，并按当次目标检查入服权限。插件只接 LASLOG，不直接接 LASSO。

| 你要做什么 | 从哪里开始 |
| --- | --- |
| **安装候选包** | [安装、配置与验收](docs/zh-CN/operations/configuration.md) · [已发布的 v1.1.0-rc.1](https://github.com/LazyAlienServer/LASVCPlugin/releases/tag/v1.1.0-rc.1) |
| **登录与选服** | [玩家指南](docs/zh-CN/README.md#登录与选服) |
| **登记网关与管理游戏服** | [管理员指南](docs/zh-CN/README.md#登记与绑定) |
| **从源码构建或修改插件** | [开发规范和构建](docs/zh-CN/development/build.md) · [本地验证](docs/zh-CN/verification/login-core.md) |

**v1.1.0-rc.2 是未发布候选。** 安装用 CI 或 `stockDelivery` 构建生成的 `LASVCPlugin-1.1.0-rc.2-stock-all.jar`，只配官方 Velocity **4.1.0 build 22**。可用此 JAR 生成和离线预检配置。默认 Limbo 等候，也可显式指定专用后端。Minecraft 活动上报仍由 LASLOG 启用。普通 JAR 和 `-all.jar` 不是安装包。

[文档索引：协议、验证与反馈](docs/README.md) · [报告问题](https://github.com/LazyAlienServer/LASVCPlugin/issues)
