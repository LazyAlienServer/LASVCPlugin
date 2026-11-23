# LASVCPlugin

## 原生选服与准入

Velocity 负责选服：首次连接使用 `velocity.toml` 的路由及 `PlayerChooseInitialServerEvent` 的最终选择。随后可使用原生 `/server <服务器>`（保留 Velocity 权限），也可由菜单、传送门或插件发起。每次游戏目标都在 `ServerPreConnectEvent` 完成后的**最终**目标上检查 LAS LOG 准入；一次性凭证仅允许同一物理连接、本次转服和当前注册实例创建后端 socket。拒绝转往 B 不会把玩家踢出仍有效的 A。LAS LOG 失联时拒绝新入服／转服，保留已建立的游戏连接。

浏览器只确认**当前**连接的身份，不授予服务器访问权。需要确认时：

- 配置 `waiting-server`：必须是 Velocity 中精确命名、专用且限制玩法和管理操作的等候后端。它不作为游戏端点发现或绑定，普通转服不可进入。配置错误、后端无法连接或原生选服事件将等候路由改往其他后端时直接拒绝，不回退至 Limbo 或游戏服。确认后仍留在等候后端，等待玩家发起原生选服。
- 不配置 `waiting-server`：使用固定 LimboAPI 的虚拟等候区。确认完成后才恢复本连接先前选中的原生初始路由，仍须独立通过最终目标准入；不会改选插件配置的目的地。

保留 `/laslog link retry` 和 `/laslog link replace`；不再提供 `/laslog enter`。移除 `initial-target`、`auto-enter` 和 `target.*`。管理员在 LAS LOG 网页将已发现的游戏端点绑定至业务服务器；未绑定端点拒绝入服。

## 配置与候选制品

填写 [`gateway.properties.example`](config/gateway.properties.example) 并保存为 `plugins/lasvcplugin/gateway.properties`。凭据只从指定环境变量读取；事先创建受保护的 journal 目录。限定范围 END 和地址来源报告仍各自显式开启。精确物理关闭与恢复仍由同一连接、操作和 journal 核对。配置失败拒绝新连接，不回退旧路径；不支持热重载。

候选要求 JDK 25、Gradle Wrapper 9.6.1 和固定的补丁版 Velocity 4.1.0-SNAPSHOT（build 16 来源）；不是上游支持的 provider。使用[固定输入与源码构建说明](tools/w08-probe/README.md)生成候选，再运行：

```powershell
.\gradlew.bat build nativeProviderPJar --offline --no-daemon --console=plain -PlasNativeProxyJar=build/w08-probe/native-cutover/velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar
```

只安装生成的 `LASVCPlugin-1.0-SNAPSHOT-native-cutover-all.jar`，不要同时安装普通插件或探针。候选插件不内置 Velocity、LimboAPI 或测试认证；未指定等候后端时另安装固定 LimboAPI。Velocity 启动仍需要 `-Dlas.w08.native=true -Dlas.w08.native.lifecycle=true -Dlas.w08.consumer.owner=lasvcplugin`。普通 `build` 仍验证 plain 和 `-all.jar`；它们不含 provider，不能放行未建立原生证据的新登录。

## 协议来源与验证边界

`login-ingress=direct` 仅用于 Velocity 直接收到原始 Minecraft 握手和登录开始包的拓扑。候选核对固定原生解码器链和同一物理 owner，不接受 PROXY 协议或入站翻译，不能推断上游转发前的数据。证据区分真正无 UUID 字段、可选字段未填、与原包明确携带 UUID；UUID 只是路由提示，不替代正版会话认证。客户端不必固定为 1.18.2：注册、登录安全检查、等候方式和下游后端仍须分别支持实际协议。未验证的组合不能视作发布兼容矩阵。

见[浏览器／原生验证](tools/w09-login/README.md)与[原生探针](tools/w08-probe/README.md)。固定版本曾发生未匹配的 Paper keepalive；本次未修复该故障。合成身份、浏览器操作和 Paper 物理到达不等于真人正版账号或真实 SSO 验收。Windows 本地管理环境见[运维工具](tools/local-management/README.md)。本次候选不替换任何既有运行环境、世界或凭据，也未部署。
