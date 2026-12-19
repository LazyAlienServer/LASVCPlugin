# 本地登录、准入与活动验证

在插件根目录使用 JDK 25（Unix 用 `./gradlew`，依赖已解析后可加 `--offline`）：

```powershell
.\gradlew.bat test --tests "*HttpLoginBackendTest" --tests "*LoginCoordinatorTest" --no-daemon --console=plain
```

- `HttpLoginBackendTest` 通过回环 HTTP 检查实际适配器的准入请求、目标及版本校验、拒绝、错误响应和关闭语义。`LoginCoordinatorTest` 验证同一连接的确认、准入和到服，并观察活动 HTTP 请求：应答不确定时只原样重发未变的快照；快照变化用新序号；`409` 后重新协商；等待不计入游戏活动。
- 改 journal 可选 `--tests "*NativeClosureJournalTest"`；改选服策略可选 `--tests "*RoutingRulesTest"`；改端点或运行生命周期可选 `--tests "*GatewayEndpointDiscoveryTest" --tests "*GatewayRuntimeTest"`。用这些筛选替换示例中的 `--tests`；不筛选的 `test` 运行全部插件单测。
- [制品检查](../development/build.md#官方-velocity-配套构建)使用 `verifyStockProviderJar`，不加载插件或启动任何服务器。
- 本页使用后端和原生通道夹具。等候验证覆盖提供者交付给协调器的可观测状态，不证明某个实际 Velocity 事件序列；真实代理、Paper、LASLOG 和浏览器另见[隔离联调](laslog-integration.md)。关闭请求、排队或数据库 `END` 不是物理关闭证据；夹具不代表真人身份或生产部署。
