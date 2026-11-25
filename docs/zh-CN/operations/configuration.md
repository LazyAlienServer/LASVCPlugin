# 配置和运行 LASVCPlugin

先核实[构建与配套制品](../development/build.md)。普通 JAR 不含可运行提供者；当前仅构建官方 Velocity 提供者，不替换已有运行环境。

## 官方 Velocity 联调

1. 使用官方 Velocity 4.1.0 build 22。`plugins/` 只安装 `LASVCPlugin-1.0-SNAPSHOT-stock-all.jar` 和固定 LimboAPI；不装 LimboAuth 或其他代理插件。`velocity.toml` 指定角色身份不改写的 modern forwarding、实际 `try` 目标，禁用 HAProxy PROXY；客户端直连，不在入站加 Minecraft 转译。Paper 端 Via 不在这个入站边界。
2. 在 `plugins/limboapi/config.yml` 的 `main` 下配置 `pre-limbo-profile-request-plugins: ['lasvcplugin']`，让插件取得 Limbo 创建玩家前的官方 Profile 事件。缺少此设置时关联失败，新登录拒绝，而不是按名字猜关联。联调客户端用 1.18.2；配置对应的 Limbo 准备范围。
3. 在 LASLOG 登记网关，凭据用子进程环境变量交付；复制[配置样例](../../../config/gateway.properties.example)并填写具体值，设 `provider=velocity-stock-4.1.0`、`login-ingress=direct`，不设置 `waiting-server`。预建受保护的 journal。用 JDK 25 `java -jar <官方代理 JAR>`；不使用实验 JVM 开关。启动后在 LASLOG 对发现的游戏端点明确绑定。
4. 玩家需要确认时，在 Limbo 中打开网页链接；确认后不重连，选择的目标仍逐次查 LASLOG。已有权威名字路由继续有效；没发 UUID、没有既有路由时，官方资料明确存在才尝试正版认证，明确不存在才走离线并做网页确认。查询失败不等于不存在。原版提供者不根据早期断开推断失败原因，不开启五分钟自动离线重试。
5. `ServerPreConnectEvent` 检查当次目标，拒 B 保留健康的 A。公开事件返回后没有 socket 前内部关口；仅允许上面的受控代理插件组合。记录精确关联的公开到服和代理断开观察，早期不可关联的关闭仍为未知；不把数据库 END、等待服退出或已发断开命令当回执。专用 Paper 等候、限定范围 END 和原始入站地址上报不在原版路径；不要设置 `LASLOG_SCOPED_END_ENABLED=true` 或 `LASLOG_SOURCE_PROVENANCE`。

## 运行与验证边界

浏览器确认只验证当前连接，不授入服权限。使用 Velocity 允许的 `/server` 发起转服；身份命令仍为 `/laslog link retry` 和 `/laslog link replace`。LASLOG 失联时保留已建立的健康游戏连接，拒绝依赖当前权威的新入服和转服。配置不支持热重载。

新联调入口见[官方 Velocity 隔离联调](../verification/laslog-integration.md)。定制代理及其等候方式只在[历史提交](../verification/protocol-probes.md)中复现；现有受保护的 [Windows 持久测试](local-management.md)不是当前隔离联调的输入。
