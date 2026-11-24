# 配置和运行 LASVCPlugin

先核实[构建与配套制品](../development/build.md)。普通 JAR 不含可运行提供者，两种提供者不能并装，不替换已有运行环境。

## 官方 Velocity 联调

1. 使用官方 Velocity 4.1.0 build 22。`plugins/` 只安装 `LASVCPlugin-1.0-SNAPSHOT-stock-all.jar` 和固定 LimboAPI；不装 LimboAuth 或其他代理插件。`velocity.toml` 指定角色身份不改写的 modern forwarding、实际 `try` 目标，禁用 HAProxy PROXY；客户端直连，不在入站加 Minecraft 转译。Paper 端 Via 不在这个入站边界。
2. 在 `plugins/limboapi/config.yml` 的 `main` 下配置 `pre-limbo-profile-request-plugins: ['lasvcplugin']`，让插件取得 Limbo 创建玩家前的官方 Profile 事件。缺少此设置时关联失败，新登录拒绝，而不是按名字猜关联。联调客户端用 1.18.2；配置对应的 Limbo 准备范围。
3. 在 LASLOG 登记网关，凭据用子进程环境变量交付；复制[配置样例](../../../config/gateway.properties.example)并填写具体值，设 `provider=velocity-stock-4.1.0`、`login-ingress=direct`，不设置 `waiting-server`。预建受保护的 journal。用 JDK 25 `java -jar <官方代理 JAR>`，不加任何 `-Dlas.w08.*`。启动后在 LASLOG 对发现的游戏端点明确绑定。
4. 玩家需要确认时，在 Limbo 中打开网页链接；确认后不重连，选择的目标仍逐次查 LASLOG。已有权威名字路由继续有效；没发 UUID、没有既有路由时，官方资料明确存在才尝试正版认证，明确不存在才走离线并做网页确认。查询失败不等于不存在。原版提供者不根据早期断开推断失败原因，不开启五分钟自动离线重试。
5. `ServerPreConnectEvent` 检查当次目标，拒 B 保留健康的 A。公开事件返回后没有 socket 前内部关口；仅允许上面的受控代理插件组合。记录精确关联的公开到服和代理断开观察，早期不可关联的关闭仍为未知；不把数据库 END、等待服退出或已发断开命令当回执。专用 Paper 等候、限定范围 END 和原始入站地址上报不在原版路径；不要设置 `LASLOG_SCOPED_END_ENABLED=true` 或 `LASLOG_SOURCE_PROVENANCE`。

## 定制代理历史候选

### 启动前

1. 在 LASLOG 登记网关。用 `credential-environment` 指定承载网关凭据的环境变量名，不把凭据写进属性文件。独立准备受保护的关闭 journal，保留已有 journal 的网关所有者及数据。
2. 将[配置样例](../../../config/gateway.properties.example)复制为 Velocity 运行目录内的 `plugins/lasvcplugin/gateway.properties`。使用 `provider=velocity-native-cutover-snapshot16`、`login-ingress=direct` 和显式的 `endpoint-interval`，逐项审查占位、HTTPS 后端及确认来源。移除 `target.*`、`initial-target`、`auto-enter`，配置不支持热重载。
3. 只安装配对的 `-native-cutover-all.jar`，不要并装普通包或探针。代理需显式使用 `-Dlas.w08.native=true -Dlas.w08.native.lifecycle=true -Dlas.w08.consumer.owner=lasvcplugin` 和已审阅的投递设置，不启用 W09 夹具参数。省略外部等候服时另安装固定 LimboAPI。
4. 让 Velocity 直接收到客户端原始握手和 Login Start。不支持入站 Via、HAProxy PROXY 或上游 Minecraft 翻译；后端 Paper 上的 Via 不等于在代理入站翻译。配置或原生证据无效时拒绝，不回退到旧接口。
5. 启动后在 LASLOG 明确绑定已发现的端点（服务器名称、地址、端口）。发现不等于绑定、授权或到服；限定范围 END 和来源上报须分别显式配置。LASLOG 仓库中参见 `docs/zh-CN/gateway/register-and-bind.md` 和 `specs/zh-CN/minecraft-gateway/configured-plugin-entry-contract.md`。

### 等候与转服

| 配置 | 网页确认后的动作 |
| --- | --- |
| `waiting-server` 指定有效的专用等候服 | 留在等候服，由玩家通过 Velocity 原生选服；等候服不参加游戏端点发现、绑定或普通转服。指定项无效、不可达或被改写时拒绝，不回退。 |
| 省略 `waiting-server` | 进入固定 Limbo；确认后恢复同一连接原先选中的原生首次路由，再申请实际目标准入。 |

浏览器确认只验证当前连接，不授入服权限。首次游戏服由 `velocity.toml` 和 `PlayerChooseInitialServerEvent` 的最终结果决定；转服使用受 Velocity 权限约束的 `/server` 或代理／插件路由。插件在最终 `ServerPreConnectEvent` 目标上申请准入，在真正建连前核对同一连接、申请代次、目标实例和单次许可。初次策略拒绝不触发候补；只有已获准、已尝试的普通游戏后端安全连接失败才允许 Velocity 另选目标，每个候补独立做准入。拒绝转往 B 不影响健康的 A；LASLOG 失联时保留已建立的游戏连接，拒绝依赖当前权威的新入服和转服。

身份命令仍为 `/laslog link retry` 和 `/laslog link replace`，`/laslog enter` 已移除。Windows 持久测试仅按授权执行，见[本地管理](local-management.md)。

### 验证边界

固定入口对 757、758、763、764 的已有探针只覆盖原 UUID 字段和登录分流；UUID 不是正版认证证明。固定 Paper/Via 组合曾发生 keepalive 不匹配，不能据此宣称修复、现代客户端可玩、真实 SSO 或物理断连回执通过。证据和启动隔离验证的入口见[后端联调](../verification/laslog-integration.md)。
