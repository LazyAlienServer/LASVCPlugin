# LASVCPlugin 文档 / Documentation

[简体中文任务指南](zh-CN/README.md)是当前使用入口。插件文档讲配置、构建和观察边界；权限、准入和回执契约由 [LASLOG](https://github.com/LazyAlienServer/LASLOG/tree/develop/specs) 维护。

| 要做什么 | 阅读 |
| --- | --- |
| 玩家确认连接、进入已获准的游戏服 | [登录与选服](zh-CN/README.md#登录与选服) |
| 管理游戏服、登记网关、检查发现和绑定 | [管理员入口](zh-CN/README.md#登记与绑定) |
| 核对制品、启动配置、等候方式与故障边界 | [配置和运行](zh-CN/operations/configuration.md) · [配置样例](../config/gateway.properties.example) |
| 修改插件，构建并检查官方 Velocity 配套包 | [源码、工程规范与构建](zh-CN/development/build.md) |
| 查阅插件的活动上报协议 | [Minecraft 活跃上报（中文）／Minecraft activity reporting (English)](activity-protocol.md) |

## 验证与历史

- [本地行为与制品验证](zh-CN/verification/login-core.md)：JUnit、回环 HTTP 夹具与静态 JAR 检查，不启动代理。
- [官方 Velocity／LASLOG 隔离联调](zh-CN/verification/laslog-integration.md)：配对组件与独立环境，不使用现网身份或数据，不等于生产放行。
- [定制代理与旧探针](zh-CN/verification/protocol-probes.md)、[Windows 持久测试](zh-CN/operations/local-management.md)：历史或受保护环境的参考，不是当前开发输入。
