# LASVCPlugin 中文指南

## 登录与选服

连接管理员提供的 Velocity 地址；如果游戏内要求确认，请保持当前连接，用游戏内链接在站点完成浏览器确认。不要转发确认链接。未收到有效链接时可在等待状态使用 `/laslog link retry`（重试递送）或 `/laslog link replace`（更换）；重连需要为新连接完成所要求的确认。

在默认 Limbo 等候中确认后，原连接恢复首次选服；在专用等候服确认后，留在原等候服，按代理权限使用 `/server <服务器>` 发起新的目标请求。确认只验证当前连接；如游戏拒绝进入，在 LASLOG [核对该服当前访问资格](https://github.com/LazyAlienServer/LASLOG/blob/develop/docs/zh-CN/servers/player-access.md)，不要把等待状态、在线记录或浏览器确认当成准入。

## 登记与绑定

在 LASLOG 管理服务器、规则、白名单与封禁。需要接入代理时，请有相应 LASLOG 权限的管理员[登记网关、发现并绑定端点](https://github.com/LazyAlienServer/LASLOG/blob/develop/docs/zh-CN/gateway/register-and-bind.md)，由代理运维保管凭据并配置运行。分别核对端点存在及绑定、目标准入、玩家实际到服；发现和绑定不部署游戏后端，也不授予玩家访问资格。

## 安装与验收

1. 在[构建说明](development/build.md#官方-velocity-配套构建)核对官方 Velocity 版本、候选 `LASVCPlugin-1.1.0-rc.1-stock-all.jar` 的 SHA-256 和固定 LimboAPI；默认使用虚拟等候，要用独立后端则显式设置 `waiting-server`。不支持 `AUTO` 等候。
2. 根据[运行手册](operations/configuration.md)和[配置样例](../../config/gateway.properties.example)设置网关 HTTPS、凭据环境变量、受保护的 journal 和等候模式。应用前阅读拒绝、失联和关闭证据边界。
3. 需要观测在线及游玩时长时，按 [LASLOG 活动运行手册](https://github.com/LazyAlienServer/LASLOG/blob/develop/docs/zh-CN/operations/runbook.md#启用-minecraft-活动统计)配置和验收；默认关闭，插件无独立开关。见[上报协议](../activity-protocol.md#中文)。

## 修改与验证

[开发说明](development/build.md)列出源码集、Kotlin 规范、依赖边界和 Gradle 任务。用[本地验证](verification/login-core.md)检查改动的行为和 HTTP 兼容性，发布候选另跑制品检查；需要到服、实际代理或浏览器证据时，再使用[官方 Velocity 隔离联调](verification/laslog-integration.md)。构建、回环夹具和组件联调都不是生产放行。

## 历史与保留环境

[定制代理和旧探针 W08／W09](verification/protocol-probes.md)只在固定 Git 历史中复现。[Windows 持久测试](operations/local-management.md)是受保护的历史环境，不能作为新构建或新隔离验证的输入。
