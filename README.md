# LASVCPlugin

LASVCPlugin 将 Velocity 接入 LAS LOG，负责 Minecraft 登录、当前连接的浏览器身份确认、目标准入和连接关闭。正常入口读取 `plugins/lasvcplugin/gateway.properties`；不读取 `PlayerAuthURL`，不注册旧布尔鉴权监听器。

## 构建

在插件根目录使用 JDK 25 和仓库自带的 Gradle Wrapper：

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

标准构建不启动代理。官方 Velocity 联调使用 `stockProviderJar` 生成的 `-stock-all.jar`，另装固定 LimboAPI，不装 LimboAuth。普通 JAR 不含提供者；定制 Velocity 的历史开发候选有独立产物。

## 文档

- [中文指南](docs/README.md)
- [源码目录与官方 Velocity 配套构建](docs/zh-CN/development/build.md)
- [配置和运行](docs/zh-CN/operations/configuration.md)及[配置样例](config/gateway.properties.example)
- [LASLOG 后端隔离联调](docs/zh-CN/verification/laslog-integration.md)

官方版和定制版的能力边界不同；本地联调不等于生产放行。见[运行说明](docs/zh-CN/operations/configuration.md)。
