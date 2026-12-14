# 配置和运行 LASVCPlugin

先核实[构建与配套制品](../development/build.md)。普通 JAR 不含可运行提供者；当前仅构建官方 Velocity 提供者，不替换已有运行环境。

## 官方 Velocity 联调

1. 使用官方 Velocity 4.1.0 build 22。在 `plugins/` 安装 `LASVCPlugin-1.1.0-rc.1-stock-all.jar`。只部署可信且已验证不会改写身份或准入决定的组合，不安装接管同一登录流程的 LimboAuth。`velocity.toml` 指定 modern forwarding 和实际游戏 `try` 目标，禁用 HAProxy PROXY；客户端直连，不在 Velocity 前加 Minecraft 转译。未经验证的代理端 Via 组合不视为已支持。
2. 在 LASLOG 登记网关，凭据用子进程环境变量交付；复制[配置样例](../../../config/gateway.properties.example)并填写具体值，设 `login-ingress=direct`。从旧包升级时删掉旧的 `provider` 行；新版直接使用包内唯一适配器。预建受保护的 journal。用 JDK 25 `java -jar <官方代理 JAR>`；不使用实验 JVM 开关。启动后在 LASLOG 对发现的游戏端点明确绑定。
3. **默认虚拟等候：**不设置 `waiting-server`，安装固定 LimboAPI。在 `plugins/limboapi/config.yml` 的 `main` 下配置 `pre-limbo-profile-request-plugins: ['lasvcplugin']`，让插件取得 Limbo 创建玩家前的官方 Profile 事件；缺少此设置时拒绝新登录，不按名字猜关联。联调客户端用 1.18.2；配置对应的 Limbo 准备范围。网页确认后在同一连接恢复 Velocity 首次选择，仍须查 LASLOG。
4. **专用后端等候：**用 `waiting-server=login` 选择 `[servers]` 中的已注册专用后端 `login`（区分大小写；1–64 个英文字母、数字、`_` 或 `-`）。不要把它或同一地址的别名放进 `try`、`forced-hosts` 或业务绑定。后端使用 modern forwarding、专用地址及端口和受限世界；网络只允许代理连入，不提供游戏权限、自动进服或替玩家执行转服的菜单。不需要 BungeeCord 插件消息时关闭 `bungee-plugin-message-channel`。此模式运行时可不装 LimboAPI；如果仍安装，须用同一固定版本及上一步的 Profile 配置。空值、非法值和不精确的注册名拒绝启动；后端不可达或未到服则拒绝需要确认的登录，不改用 Limbo 或游戏后端。只有已登录但待确认的连接才能首次进入；到服经核对后才发确认链接，不发布为游戏端点，不计入游戏活动，也不授予游戏权限。
5. 在专用后端完成网页确认后仍留在原服、原连接；通过 `/server <服务器>` 重新选择目标。确认前的请求不排队，确认后的实际目标每次均须独立获准。已有权威名字路由继续有效；没发 UUID、没有既有路由时，官方资料明确存在才尝试正版认证，明确不存在才走离线并做网页确认。查询失败不等于不存在。原版提供者不根据早期断开推断失败原因，不开启五分钟自动离线重试。
6. `ServerPreConnectEvent` 检查当次目标，正常拒 B 保留健康的 A。`ServerConnectedEvent` 核对当前玩家连接、放行目标和原服关联，缺失或不符即断开；`ServerPostConnectEvent` 只将同一次已核对的到服记为成功。这是兜底，不是 socket 前关口：此时目标服已连接，原服可能已离开，不能承诺回到 A，也不能隔离恶意的同进程插件。早期不可关联的关闭仍为未知；不把数据库 END、等待服退出或已发断开命令当回执。限定范围 END 和原始入站地址上报不在原版路径；不要设置 `LASLOG_SCOPED_END_ENABLED=true` 或 `LASLOG_SOURCE_PROVENANCE`。

首次自动选服时，只在 LASLOG 明确返回 `SERVER_BANNED` 后检查同一入口的后续候选。候选顺序来自 Velocity 的公开配置接口：匹配的 `[forced-hosts]` 优先，否则使用 `[servers]` 的 `try`，例如 `try = ["test-a", "test-b"]`。仅在候选独立获准后替换本次目标，未获准的服务器不会收到后端连接。查不到可用候选、身份未确认、其他拒绝或 LASLOG 不可用时仍拒绝入服。不要在 `gateway.properties` 重复配置候选，也不要依赖手动 `/server` 触发回退。

## 运行与验证边界

本候选只针对上列固定官方 Velocity 配套和客户端直连拓扑；不支持 `AUTO` 等候，不在专用后端与 Limbo 之间自动选择或回退。构建、制品检查和隔离联调不代表真实账号、目标部署组合或生产放行。

浏览器确认只验证当前连接，不授入服权限。使用 Velocity 允许的 `/server` 发起转服；身份命令仍为 `/laslog link retry` 和 `/laslog link replace`。LASLOG 失联时保留已建立的健康游戏连接，拒绝依赖当前权威的新入服和转服。配置不支持热重载。

新联调入口见[官方 Velocity 隔离联调](../verification/laslog-integration.md)。定制代理只在[历史提交](../verification/protocol-probes.md)中复现；现有受保护的 [Windows 持久测试](local-management.md)不是当前隔离联调的输入。
