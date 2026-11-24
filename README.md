# LASVCPlugin

LASVCPlugin 将 Velocity 接入 LAS LOG，负责 Minecraft 登录、当前连接的浏览器身份确认、目标准入和连接关闭。正常入口读取 `plugins/lasvcplugin/gateway.properties`；不读取 `PlayerAuthURL`，不注册旧布尔鉴权监听器。

## 构建

在插件根目录使用 JDK 25 和仓库自带的 Gradle Wrapper：

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

标准构建不启动代理。普通 JAR 不含原生提供者；要运行开发候选，须使用指定的原生插件 JAR 和配套定制 Velocity，不能换成 stock Velocity。

## 文档

- [中文指南](docs/README.md)
- [源码目录、标准构建与原生候选](docs/zh-CN/development/build.md)
- [配置和运行](docs/zh-CN/operations/configuration.md)及[配置样例](config/gateway.properties.example)
- [LASLOG 后端隔离联调](docs/zh-CN/verification/laslog-integration.md)

当前原生配对是开发候选。已验证的路由边界不等于完整游戏链路、真实 SSO、物理断连回执或生产放行。
