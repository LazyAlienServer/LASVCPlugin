# 配置和运行 LASVCPlugin

以下适用于固定原生选服**开发候选**，不批准替换已有运行环境。先核实[配套制品](../development/build.md#配套原生候选)及部署拓扑；普通 JAR 不包含所需提供者。

## 启动前

1. 在 LASLOG 登记网关。用 `credential-environment` 指定承载网关凭据的环境变量名，不把凭据写进属性文件。独立准备受保护的关闭 journal，保留已有 journal 的网关所有者及数据。
2. 将[配置样例](../../../config/gateway.properties.example)复制为 Velocity 运行目录内的 `plugins/lasvcplugin/gateway.properties`。使用 `provider=velocity-native-cutover-snapshot16`、`login-ingress=direct` 和显式的 `endpoint-interval`，逐项审查占位、HTTPS 后端及确认来源。移除 `target.*`、`initial-target`、`auto-enter`，配置不支持热重载。
3. 只安装配对的 `-native-cutover-all.jar`，不要并装普通包或探针。代理需显式使用 `-Dlas.w08.native=true -Dlas.w08.native.lifecycle=true -Dlas.w08.consumer.owner=lasvcplugin` 和已审阅的投递设置，不启用 W09 夹具参数。省略外部等候服时另安装固定 LimboAPI。
4. 让 Velocity 直接收到客户端原始握手和 Login Start。不支持入站 Via、HAProxy PROXY 或上游 Minecraft 翻译；后端 Paper 上的 Via 不等于在代理入站翻译。配置或原生证据无效时拒绝，不回退到旧接口。
5. 启动后在 LASLOG 明确绑定已发现的端点（服务器名称、地址、端口）。发现不等于绑定、授权或到服；限定范围 END 和来源上报须分别显式配置。LASLOG 仓库中参见 `docs/zh-CN/gateway/register-and-bind.md` 和 `specs/zh-CN/minecraft-gateway/configured-plugin-entry-contract.md`。

## 等候与转服

| 配置 | 网页确认后的动作 |
| --- | --- |
| `waiting-server` 指定有效的专用等候服 | 留在等候服，由玩家通过 Velocity 原生选服；等候服不参加游戏端点发现、绑定或普通转服。指定项无效、不可达或被改写时拒绝，不回退。 |
| 省略 `waiting-server` | 进入固定 Limbo；确认后恢复同一连接原先选中的原生首次路由，再申请实际目标准入。 |

浏览器确认只验证当前连接，不授入服权限。首次游戏服由 `velocity.toml` 和 `PlayerChooseInitialServerEvent` 的最终结果决定；转服使用受 Velocity 权限约束的 `/server` 或代理／插件路由。插件在最终 `ServerPreConnectEvent` 目标上申请准入，在真正建连前核对同一连接、申请代次、目标实例和单次许可。初次策略拒绝不触发候补；只有已获准、已尝试的普通游戏后端安全连接失败才允许 Velocity 另选目标，每个候补独立做准入。拒绝转往 B 不影响健康的 A；LASLOG 失联时保留已建立的游戏连接，拒绝依赖当前权威的新入服和转服。

身份命令仍为 `/laslog link retry` 和 `/laslog link replace`，`/laslog enter` 已移除。Windows 持久测试仅按授权执行，见[本地管理](local-management.md)。

## 验证边界

固定入口对 757、758、763、764 的已有探针只覆盖原 UUID 字段和登录分流；UUID 不是正版认证证明。固定 Paper/Via 组合曾发生 keepalive 不匹配，不能据此宣称修复、现代客户端可玩、真实 SSO 或物理断连回执通过。证据和启动隔离验证的入口见[后端联调](../verification/laslog-integration.md)。
