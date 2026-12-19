# LASVCPlugin

LASVCPlugin 将 Velocity 接入 LASLOG，核对 Minecraft 玩家身份和目标服务器的入服权限。插件只连接 LASLOG，不直接连接身份服务。

| 你要做什么 | 从哪里开始 |
| --- | --- |
| **安装或升级插件** | [安装与启动](docs/zh-CN/operations/configuration.md#安装和启动) · [更新同一网关](docs/zh-CN/operations/configuration.md#更新同一网关) · [配置参数](docs/zh-CN/operations/configuration.md#配置参数) · [运行验证](docs/zh-CN/operations/configuration.md#运行与验证边界) |
| **登录与选服** | [玩家指南](docs/zh-CN/README.md#登录与选服) |
| **登记网关与管理游戏服** | [管理员指南](docs/zh-CN/README.md#登记与绑定) |
| **从源码构建或修改插件** | [开发规范和构建](docs/zh-CN/development/build.md) · [本地验证](docs/zh-CN/verification/login-core.md) · [真实组件隔离联调](docs/zh-CN/verification/laslog-integration.md) |

本指南对应预发行版 [v1.1.0-rc.2](https://github.com/LazyAlienServer/LASVCPlugin/releases/tag/v1.1.0-rc.2)，使用 Java 25 和官方 Velocity **4.1.0 build 22**。安装时从 GitHub Release 下载并校验 `-stock-all.jar`，也可按[配置指南](docs/zh-CN/operations/configuration.md)用 LASDeploy 生成配置；无需自行构建。源码构建的普通 JAR 和 `-all.jar` 都不是安装包。预发行与隔离联调不等于生产批准。

[文档索引：协议、验证与反馈](docs/README.md) · [报告问题](https://github.com/LazyAlienServer/LASVCPlugin/issues)
