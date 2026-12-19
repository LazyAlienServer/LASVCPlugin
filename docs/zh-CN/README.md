# LASVCPlugin 中文指南

## 登录与选服

1. 连接管理员提供的 Velocity 地址。如果游戏内要求确认，保持当前连接，点击聊天中的链接，在 LASLOG 网页完成确认。不要转发确认链接。
2. 未收到有效链接，可在等候状态用 `/laslog link retry` 重新接收，或用 `/laslog link replace` 更换。连接已断开或等候超时，须重连后按新连接的提示操作，旧链接不能确认新连接。
3. 使用 Limbo 等候时，确认后原连接继续首次选服；使用专用等候服时，确认后游戏会提示用 `/server <服务器>`，原连接不会自动转服。只有实际进入可用的游戏服才算到服。网页确认不是入服许可；如被拒绝，请在 LASLOG [核对目标服访问资格](https://github.com/LazyAlienServer/LASLOG/blob/v0.1.0-rc.3/docs/zh-CN/servers/player-access.md)。

## 登记与绑定

在 LASLOG 管理服务器、规则、白名单和封禁。由有相应权限的管理员[登记网关并绑定发现的端点](https://github.com/LazyAlienServer/LASLOG/blob/v0.1.0-rc.3/docs/zh-CN/gateway/register-and-bind.md)，代理运维负责保管凭据和配置 Velocity。发现不等于绑定；绑定不部署后端，也不给玩家授权。验收时分别核对端点已绑定、当次请求获准、玩家实际到服。

## 安装与验收

按[运维手册](operations/configuration.md)下载和校验发布包、选择等候方式、配置网关并验收，无需构建源码。需要 Minecraft 在线和游玩时长统计时，按 [LASLOG 运行手册](https://github.com/LazyAlienServer/LASLOG/blob/v0.1.0-rc.3/docs/zh-CN/operations/runbook.md#启用-minecraft-活动统计)启用和验收。此功能默认关闭，插件无独立开关；具体见[上报协议](../activity-protocol.md#中文)。

## 修改与验证

[开发说明](development/build.md)列出源码集、Kotlin 规范、依赖边界和 Gradle 任务。用[本地验证](verification/login-core.md)检查改动的行为和 HTTP 兼容性，发布候选另跑制品检查；需要到服、实际代理或浏览器证据时，再使用[官方 Velocity 隔离联调](verification/laslog-integration.md)。构建、回环夹具和组件联调都不是生产放行。

## 历史与保留环境

[定制代理和旧探针 W08／W09](verification/protocol-probes.md)只在固定 Git 历史中复现。[Windows 持久测试](operations/local-management.md)是受保护的历史环境，不能作为新构建或新隔离验证的输入。
