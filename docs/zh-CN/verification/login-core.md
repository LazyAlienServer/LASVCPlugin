# 登录协调器验证

登录协调器、路由规则和接口位于 `src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/login/`。在插件根目录使用 JDK 25 和已解析的 Gradle 缓存运行：

```powershell
.\gradlew.bat test --tests "*gateway.login.*" --offline --no-daemon --console=plain
```

若要验证普通 JAR 并记录测试和精确源码快照，先按[隔离协议工具](protocol-probes.md#原版-api-与引用探针)准备经哈希核验的 LimboAPI 和 Rememberme 引用输入，再运行：

```powershell
.\gradlew.bat build w08ProbeJar w08LimboProbeJar verifyW08RefArtifacts --offline --no-daemon --console=plain
python tools/login-core/verify_login_core.py --label green-coordinator
```

脚本将带时间戳的结果写入 `build/login-core-evidence/`，核对两种普通 JAR 的核心类一致、且不含实验类。`--expect-failures` 只用于故意失败的对照场景。协调器测试使用显式后端和原生夹具，不证明真实登录或准入。

登录结果的处理不能等待原生 Player 注册；进入等候后才显示确认链接。不要在原生 PostLogin 上阻塞等待依赖该事件结束的首次连接。使用真实 HTTP 后端的验证另见[隔离后端联调](laslog-integration.md)。
