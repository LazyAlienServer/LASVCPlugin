# 源码与构建

本仓是独立的 Kotlin/JVM Gradle 项目。`src/` 下按 Gradle 源码集分组，不是独立子模块；包从各源码集的 `kotlin/` 或 `java/` 开始。构建任务、依赖和产物以根目录的 [`build.gradle.kts`](../../../build.gradle.kts) 为准。

| 目录 | 责任 |
| --- | --- |
| `src/main/` | 正常插件入口、网关和登录协调器。`templates/` 存构建模板；不编辑生成的 `BuildConstants` 或 `velocity-plugin.json`。 |
| `src/test/` | 登录、准入和运行契约的标准 JUnit 测试，不依赖隔离观察器。 |
| `src/stockProvider/` | 官方 Velocity 提供者及可选的 LimboAPI 适配，仅编译依赖公开 API，不包含代理或 LimboAPI 的实现。 |
| `config/`、`gradle/` | 可提交的配置样例和 Wrapper。部署使用外置、受保护的实际配置。 |
| `docs/`、`tools/` | 任务式文档与独立工具；`tools/stock-flow/` 放置 Paper 观察器、锁定客户端及隔离联调。 |
| `build/`、`ref/`、`runs/`、`run/` | 生成输出、按哈希固定的外部引用、私有持久测试或本地代理状态；不随源码提交。不要对已有运行目录执行 `clean`。 |

## 标准构建

在插件根目录使用 JDK 25 和 Gradle 9.6.1 Wrapper。Velocity API、注解处理器和 `runVelocity` 共用 [`gradle.properties`](../../../gradle.properties) 的 4.1.0 基线。

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

Unix 使用 `sh ./gradlew`。依赖已解析时可加 `--offline`。标准构建不启动代理、不需要 Limbo 输入，生成普通 `LASVCPlugin-1.0.0-activity.1.jar` 和 `LASVCPlugin-1.0.0-activity.1-all.jar`，两者均不含运行提供者。`runVelocity` 会启动代理，不是常规构建或正式网关验收。

## 官方 Velocity 配套构建

向隔离副本的 `ref/` 提供 `limboapi-1.1.27-SNAPSHOT.jar`（SHA-256 `1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18`）。

```powershell
.\gradlew.bat stockProviderJar --offline --no-daemon --console=plain
```

把 `build/libs/LASVCPlugin-1.0.0-activity.1-stock-all.jar` 安装到官方 Velocity **4.1.0 build 22**（SHA-256 `bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d`）。默认虚拟等候需要同时安装上述 LimboAPI；专用后端等候在运行时不需要 LimboAPI，构建仍需固定参考 JAR。不编译、重打包或补丁 Velocity。启动步骤及限制见[官方 Velocity 联调](../operations/configuration.md#官方-velocity-联调)。

## 隔离验证

需要 Paper 到服和客户端可用证据时，按[官方 Velocity 隔离联调](../verification/laslog-integration.md)准备固定输入并单独构建 `paperObserverJar`。Paper 观察器不能装到代理。定制代理与旧探针只从[保留的 Git 提交](../verification/protocol-probes.md)复现。
