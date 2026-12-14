# 开发：源码、工程规范与构建

本仓是单一 Kotlin/JVM Gradle 项目。`main`、`stockProvider`、`test` 和 `paperObserver` 是源码集，不是子项目；任务、依赖和产物以 [`build.gradle.kts`](../../../build.gradle.kts) 为准。

| 入口 | 职责与依赖 |
| --- | --- |
| `src/main/` | Velocity 插件入口、网关 HTTP、登录协调器及提供者接口。Velocity API 只用于编译和注解处理；不得依赖运行提供者、LimboAPI 或 Paper 实现。`templates/` 是生成源；不要手改生成的 `BuildConstants` 或 `velocity-plugin.json`。 |
| `src/stockProvider/` | 官方 Velocity 适配，通过 `ServiceLoader` 提供唯一实现；允许依赖 `main` 与公开的 Velocity／固定 LimboAPI。平台和 LimboAPI 均不打进 JAR。 |
| `src/test/` | 标准 JUnit 5 行为测试，测试夹具和依赖留在测试源码集；不需要 stock 或 Paper 制品。 |
| `tools/stock-flow/` | 隔离联调、锁定客户端、独立 `paperObserver` 源码；Paper API 与 Via 只进入隔离验证。观察器不装到代理。 |
| `config/`、`gradle/` | 可提交的配置样例与 Wrapper。实际配置、凭据、世界、运行和构建输出，以及 `ref/` 外部 JAR 都不随源码提交。 |

## 工程规范

- 遵守 [Kotlin 官方编码约定](https://kotlinlang.org/docs/coding-conventions.html)和[`.editorconfig`](../../../.editorconfig)：UTF-8、LF、文件末尾换行、删除尾随空格（Markdown 保留硬换行）；Kotlin/KTS 用 4 个空格、行宽 120。不因局部修改全仓重排。
- 在现有源码集和包职责内组织文件，保持既有 `com.LZAlien.lASVCPlugin` 命名空间；新包段使用小写，主要类型用 `UpperCamelCase` 且文件与主要类型同名，成员用 `lowerCamelCase`。预留现有 Gradle 源码集名称，不把工具或夹具放入运行模块。
- JUnit 类以 `Test` 结尾，按目标组件命名（例如 `HttpLoginBackendTest`）；测试名写外部条件与可观察结果。HTTP 行为用独立回环端口和受控时序，关闭所用资源；不使用固定端口、真实账号、反射或睡眠来等待异步状态。
- 平台 API 用 `compileOnly`（入口需要时另加 `kapt`），夹具依赖用 `testImplementation`／`testRuntimeOnly`。仅将实际所需运行库放入 `implementation`；新库使用明确版本，核对来源、传递依赖、许可证和制品内容，不用动态版本或可变 `SNAPSHOT` 来源。固定的外部参考由明确任务校验散列，不能加到源码或换用同名包。

## 标准构建

在插件根目录使用 JDK 25 和 Gradle 9.6.1 Wrapper。Velocity API、注解处理器和 `runVelocity` 使用 [`gradle.properties`](../../../gradle.properties) 的 4.1.0 基线。

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

Unix 使用 `./gradlew`。已解析依赖时可加 `--offline`。标准构建不启动代理、不需要 `ref/` 输入，生成普通 JAR 和 `-all.jar`；两者都不含运行提供者，都不是部署包。`runVelocity` 会启动代理，不属于标准验证。

## 官方 Velocity 配套构建

在隔离副本的 `ref/` 中放置唯一允许的 stock 外部编译参考：LimboAPI `limboapi-1.1.27-SNAPSHOT.jar`。取 [Modrinth 固定版本 `aVJOZwdS`](https://modrinth.com/plugin/limboapi/version/aVJOZwdS)（上游 [`013034d`](https://github.com/Elytrium/LimboAPI/commit/013034de70f41f611f388e9c73e1a677e41b7870)）的[固定文件](https://cdn.modrinth.com/data/TZOteSf2/versions/aVJOZwdS/limboapi-1.1.27-SNAPSHOT.jar)，或使用同字节的已审参考。SHA-256：`1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18`。文件名虽含 `SNAPSHOT`，不能从浮动的开发发布、同名 Maven 坐标或未审镜像取替代品。缺失或散列不符会在 `verifyStockProviderInput` 失败。

```powershell
.\gradlew.bat verifyStockProviderJar --no-daemon --console=plain
```

`stockProviderJar` 生成 `build/libs/LASVCPlugin-1.1.0-rc.1-stock-all.jar`；`verifyStockProviderJar` 构建并检查唯一的 Velocity 入口、描述符版本、唯一的 stock 提供者和服务描述符，拒绝额外平台 API、测试类和 Paper 观察器。[插件 CI](../../../.github/workflows/build.yml)在独立作业从固定地址取参考，从干净输出目录构建两次并比较 JAR 的 SHA-256；通过后仅上传该 JAR 和 `LASVCPlugin-1.1.0-rc.1-stock-all.jar.sha256`，供维护者手动发布，不自动创建预发布。把两个文件放在同一目录后执行 `sha256sum --check --strict LASVCPlugin-1.1.0-rc.1-stock-all.jar.sha256` 核对。只在隔离检出中执行两次 `clean verifyStockProviderJar --no-build-cache` 以复现比较；不要清理已有运行树。

该制品仅对应官方 Velocity **4.1.0 build 22**（SHA-256 `bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d`）。默认虚拟等候需在运行时另装同一固定 LimboAPI；专用后端等候运行时可不安装 LimboAPI，构建仍需这份参考。不要编译、重打包或补丁 Velocity。启动与限制见[配置和运行](../operations/configuration.md)。

## 验证边界

[本地验证](../verification/login-core.md)列出针对性的 JUnit 入口。制品检查只证明当前 JAR 内容和同输入重复构建，不启动代理。需要 Paper 到服与客户端可用证据时，按[官方 Velocity 隔离联调](../verification/laslog-integration.md)核对额外固定输入并单独构建 `paperObserverJar`。定制代理与旧探针仅在[固定 Git 历史](../verification/protocol-probes.md)复现；隔离联调不替代真人或生产验收。
