# 开发：源码、工程规范与构建

本页用于源码开发；安装现成发布包无需 Gradle，见[运维手册](../operations/configuration.md)。本仓是单一 Kotlin/JVM Gradle 项目。`main`、`stockProvider`、`test` 和 `paperObserver` 是源码集，不是子项目；任务、依赖和产物以 [`build.gradle.kts`](../../../build.gradle.kts) 为准。

| 入口 | 职责与依赖 |
| --- | --- |
| `src/main/` | Velocity 插件入口、网关 HTTP、登录协调器及提供者接口。Velocity API 只用于编译和注解处理；不得依赖运行提供者、LimboAPI 或 Paper 实现。`templates/` 是生成源；不要手改生成的 `BuildConstants` 或 `velocity-plugin.json`。 |
| `src/stockProvider/` | 官方 Velocity 适配，通过 `ServiceLoader` 提供唯一实现；允许依赖 `main` 与公开的 Velocity／固定 LimboAPI。平台和 LimboAPI 均不打进 JAR。 |
| `src/test/` | 标准 JUnit 5 行为测试，测试夹具和依赖留在测试源码集；不需要 stock 或 Paper 制品。 |
| `tools/stock-flow/` | 隔离联调、锁定客户端、独立 `paperObserver` 源码；Paper API 与 Via 只进入隔离验证。观察器不装到代理。 |
| `config/`、`gradle/` | 可提交的配置样例与 Wrapper。实际配置、凭据、世界、运行和构建输出，以及 `ref/` 外部 JAR 都不随源码提交。 |

## 开发速查

在插件仓库根目录使用 JDK 25 和提交的 Gradle 9.6.1 Wrapper（见 [Wrapper 配置](../../../gradle/wrapper/gradle-wrapper.properties)）；不要换用本机 Gradle。下方命令使用 PowerShell；Linux/macOS 用 `./gradlew`。

| 改动或目标 | 从哪里验证 |
| --- | --- |
| 只改指南 | `python tools/check_docs.py`（Linux/macOS 可用 `python3`），无需 Java、Gradle、网络或启动服务。 |
| 改登录、准入、关闭或端点 | [本地 JUnit 入口](../verification/login-core.md)；完整标准构建见下文。 |
| 改适配器、CLI 或安装包 | [配套构建与制品检查](#官方-velocity-配套构建)，需固定 LimboAPI 编译参考。 |
| 需要实际代理、浏览器、拒绝和到服证据 | [官方 Velocity 隔离联调](../verification/laslog-integration.md)，使用独立 LASLOG、PostgreSQL、Paper、客户端和目录。 |
| 需要公开发布 | [独立发布](#独立发布)；CI 制品和本地构建不能替代 GitHub Release。 |

固定编译输入：Velocity API 4.1.0 同时用于编译和注解处理；运行配套是独立的官方 Velocity 4.1.0 build 22。Kotlin 及 kapt 2.4.20、Shadow 9.4.3、Gson 2.14.0、JUnit BOM 5.13.4 等由 [`build.gradle.kts`](../../../build.gradle.kts) 固定。运行 JAR 与联调外部输入分别按[安装指南](../operations/configuration.md#固定制品)和[联调指南](../verification/laslog-integration.md#准备固定输入)核对散列。

## 工程规范

- 遵守 [Kotlin 官方编码约定](https://kotlinlang.org/docs/coding-conventions.html)和[`.editorconfig`](../../../.editorconfig)：UTF-8、LF、文件末尾换行、删除尾随空格（Markdown 保留硬换行）；Kotlin/KTS 用 4 个空格、行宽 120。不因局部修改全仓重排。
- 在现有源码集和包职责内组织文件，保持既有 `com.LZAlien.lASVCPlugin` 命名空间；新包段使用小写，主要类型用 `UpperCamelCase` 且文件与主要类型同名，成员用 `lowerCamelCase`。预留现有 Gradle 源码集名称，不把工具或夹具放入运行模块。
- JUnit 类以 `Test` 结尾，按目标组件命名（例如 `HttpLoginBackendTest`）；测试名写外部条件与可观察结果。HTTP 行为用独立回环端口和受控时序，关闭所用资源；不使用固定端口、真实账号、反射或睡眠来等待异步状态。
- 平台 API 用 `compileOnly`（入口需要时另加 `kapt`），夹具依赖用 `testImplementation`／`testRuntimeOnly`。仅将实际所需运行库放入 `implementation`；新库使用明确版本，核对来源、传递依赖、许可证和制品内容，不用动态版本或可变 `SNAPSHOT` 来源。固定的外部参考由明确任务校验散列，不能加到源码或换用同名包。

- 修改网关交互时先对照 [LASLOG Gateway API](https://github.com/LazyAlienServer/LASLOG/blob/develop/docs/zh-CN/integration/gateway-api.md) 及所测版本的契约，不把插件写成准入规则的业务来源。调整运行依赖、配置格式或等候行为时，同步审阅模板、安装更新说明和验收入口；保留发布散列与历史证据，不用新的验证结果替换旧版本的记录。
- 文档使用大小写准确的仓库内相对链接，保留外部已链接的标题。链接检查只查指南中的本地 Markdown 行内链接与 ATX 标题锚点（`#` 标题），不访问外站；改外链时另按对应版本核对。

## 标准构建

在插件根目录使用 JDK 25 和 Gradle 9.6.1 Wrapper。Velocity API、注解处理器和 `runVelocity` 使用 [`gradle.properties`](../../../gradle.properties) 的 4.1.0 基线。

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

Unix 使用 `./gradlew`。已解析依赖时可加 `--offline`。标准构建不启动代理、不需要 `ref/` 输入，生成普通 JAR 和 `-all.jar`；两者都不含运行提供者，都不是部署包。`runVelocity` 会启动代理，不属于标准验证。

## 官方 Velocity 配套构建

在隔离副本的 `ref/` 中放置[运维手册指定的固定 LimboAPI](../operations/configuration.md#固定制品)，文件名必须为 `limboapi-1.1.27-SNAPSHOT.jar`（上游 [`013034d`](https://github.com/Elytrium/LimboAPI/commit/013034de70f41f611f388e9c73e1a677e41b7870)）。即便只计划运行专用后端等候，源码构建也需要这份编译参考；缺失或散列不符会在 `verifyStockProviderInput` 失败。

```powershell
.\gradlew.bat verifyStockProviderJar --no-daemon --console=plain
```

`stockProviderJar` 生成 `build/libs/LASVCPlugin-1.1.0-rc.2-stock-all.jar`。`verifyStockProviderJar` 检查插件入口、描述符版本、唯一的适配实现、服务描述符及内置配置模板，拒绝混入平台 API、测试类和 Paper 观察器。

```powershell
.\gradlew.bat stockDelivery --no-daemon --console=plain
```

`build/stock-delivery/` 包含经过验证的 stock JAR、`gateway.properties.example`、JAR 的 `.sha256`、`version.json` 和中文安装更新说明。[插件 CI](../../../.github/workflows/build.yml)在普通分支推送运行文档检查和标准构建；PR、`master`、手动运行和发布标签另比较两次 `clean stockDelivery --no-build-cache` 的 JAR 散列，一致后才上传交付包。可在隔离检出复查（第一次的散列存到 `build/` 外）；不要清理已有运行树。

仅面向[指定字节的官方 Velocity](../operations/configuration.md#固定制品)，不编译、重打包或补丁 Velocity。原版提供者只支持客户端直连，不能启用限定范围 END 或原始入站地址上报。早期断开不能证明认证失败或已观察到物理关闭，不能据此打开自动离线重试；回环夹具、后端 Via 或历史定制代理证据都不能扩大原版声明。

## 独立发布

1. 仓库维护者先限制发布标签 `v*` 的创建权限，并禁止更新或删除已发布的标签。为稳定版创建 `production-release` 环境，配置必需审核人，禁止自审和管理员绕过，并允许发布标签部署。环境或审核规则缺失，或没有非触发者的人工批准记录时，不发布稳定版。
2. 在单独获准发布后，将 `build.gradle.kts` 的版本设为 `X.Y.Z-rc.N` 或 `X.Y.Z`，合并并验证后，为同一提交创建并推送对应 `v` 标签。标签必须用尚未发布的新版本，数字不可有多余前导零；不要重打历史标签。RC 发布为 GitHub 预发布；稳定版须通过环境批准。
3. 标签 CI 只上传一次经过验证的候选。`verify` 先离线检查文档，再运行标准构建；`verify-stock` 独立验证交付包。两项都是受保护分支的必需检查，纯文档 PR 也保留。发布任务不重建，先上传到草稿并核对 GitHub 记录的 SHA-256，再公开发布。若已经存在同标签草稿或发布，任务拒绝覆盖；先检查现有记录，不要盲目重跑或移动标签。

Release 附件为 `LASVCPlugin-<版本>-stock-all.jar`、`version.json`、`gateway.properties.example`、`INSTALL.md`、`release.json` 和 `SHA256SUMS`。下载至同一目录后执行 `sha256sum --check --strict SHA256SUMS`。`release.json` 记录版本与构建提交，`version.json` 记录运行依赖和已联调的 LASLOG 基线，不要求两个仓库同步发版。

## 验证边界

[本地验证](../verification/login-core.md)列出针对性的 JUnit 入口。制品检查只证明当前 JAR 内容和同输入重复构建，不启动代理。需要 Paper 到服与客户端可用证据时，按[官方 Velocity 隔离联调](../verification/laslog-integration.md)核对额外固定输入并单独构建 `paperObserverJar`。定制代理与旧探针仅在[固定 Git 历史](../verification/protocol-probes.md)复现；隔离联调不替代真人或生产验收。
