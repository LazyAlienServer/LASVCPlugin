# 登录协调器验证

登录协调器、路由规则和接口位于 `src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/login/`。在插件根目录使用 JDK 25 和已解析的 Gradle 缓存运行：

```powershell
.\gradlew.bat test --tests "*gateway.login.*" --offline --no-daemon --console=plain
```

测试使用显式后端和协议适配夹具，不证明真实登录或准入。旧的 JAR 字节码取证脚本只在历史 checkpoint 查阅；当前以标准构建及共享契约测试为准。

登录结果的处理不能等待原生 Player 注册；进入等候后才显示确认链接。不要在原生 PostLogin 上阻塞等待依赖该事件结束的首次连接。使用真实 HTTP 后端的验证另见[隔离后端联调](laslog-integration.md)。
