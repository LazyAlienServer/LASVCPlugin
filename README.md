# LASVCPlugin

LASVCPlugin 将 Velocity 接入 LAS LOG，负责 Minecraft 登录、当前连接的浏览器身份确认、目标准入和连接关闭。插件从 `plugins/lasvcplugin/gateway.properties` 读取配置；旧 `PlayerAuthURL` 不再支持。

## 构建

在插件根目录使用 JDK 25 和仓库自带的 Gradle Wrapper：

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

标准构建不启动代理。当前配套插件仅用于官方 Velocity 4.1.0 build 22：用 `stockProviderJar` 生成 `-stock-all.jar`。默认等候方式另装固定 LimboAPI，不装 LimboAuth；显式设置 `waiting-server` 则使用专用后端。普通 JAR 不含提供者。

## 文档

- [中文指南](docs/README.md)
- [源码目录与官方 Velocity 配套构建](docs/zh-CN/development/build.md)
- [配置和运行](docs/zh-CN/operations/configuration.md)及[配置样例](config/gateway.properties.example)
- [官方 Velocity／LASLOG 隔离联调](docs/zh-CN/verification/laslog-integration.md)

本地联调不等于生产放行。见[运行说明](docs/zh-CN/operations/configuration.md)；定制代理和旧探针只在 [Git 历史](docs/zh-CN/verification/protocol-probes.md)中复现。
