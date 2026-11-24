# 源码与构建

本仓是独立的 Kotlin/JVM Gradle 项目。`src/` 下按 Gradle 源码集分组，不是独立子模块；包从各源码集的 `kotlin/` 或 `java/` 开始。构建任务、依赖和产物以根目录的 [`build.gradle.kts`](../../../build.gradle.kts) 为准。

| 目录 | 责任 |
| --- | --- |
| `src/main/` | 正常插件入口、网关和登录协调器。`templates/` 存构建模板；不编辑生成的 `BuildConstants` 或 `velocity-plugin.json`。 |
| `src/test/` | 标准 JUnit 测试；会使用 W08 合成探针输出，探针不进入普通或原生配对插件 JAR。 |
| `src/stockProvider/` | 官方 Velocity + LimboAPI 提供者，仅编译依赖公开 API，不包含代理或 LimboAPI 的实现。 |
| `src/nativeProviderP/`、`src/w08LoginAdapter/` | 固定 Velocity 配对的原生提供者及适配层。`nativeProviderP` 源码集同时编译这两处，不进普通 JAR。 |
| `src/w08Probe/`、`src/w08LimboProbe/`、`src/w08PaperProbe/`、`src/w08PaperGatewayProbe/` | 可单独打包的隔离观察器和夹具。 |
| `src/w08RefTest/` | 固定引用 JAR 的专项检查，由 `verifyW08RefArtifacts` 显式执行。 |
| `config/`、`gradle/` | 可提交的配置样例和 Wrapper。部署使用外置、受保护的实际配置。 |
| `docs/`、`tools/` | 任务式文档和可执行工具分开；`tools/` 内已冻结的审阅包资料和输入留在原位。 |
| `build/`、`ref/`、`runs/`、`run/` | 生成输出、按哈希固定的外部引用、私有持久测试或本地代理状态；不随源码提交。不要对已有运行目录执行 `clean`。 |

## 标准构建

在插件根目录使用 JDK 25 和 Gradle 9.6.1 Wrapper。Velocity API、注解处理器和 `runVelocity` 共用 [`gradle.properties`](../../../gradle.properties) 的 4.1.0 基线。

```powershell
.\gradlew.bat build --no-daemon --console=plain
```

Unix 使用 `sh ./gradlew`。依赖已解析时可加 `--offline`。标准构建不启动代理，不需要原生代理或 Limbo 输入。`runVelocity` 会启动代理，不是常规构建或正式网关验收。

## 官方 Velocity 配套构建

向隔离副本的 `ref/` 提供 `limboapi-1.1.27-SNAPSHOT.jar`（SHA-256 `1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18`）。

```powershell
.\gradlew.bat stockProviderJar --offline --no-daemon --console=plain
```

把 `build/libs/LASVCPlugin-1.0-SNAPSHOT-stock-all.jar` 和上述 LimboAPI 安装到官方 Velocity **4.1.0 build 22**（SHA-256 `bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d`）。不编译、重打包或补丁 Velocity。启动步骤及限制见[官方 Velocity 联调](../operations/configuration.md#官方-velocity-联调)。

## 配套原生候选

根据[固定输入说明](../verification/protocol-probes.md#原生选服候选)准备基于 Velocity 4.1.0-SNAPSHOT build 16 的定制候选，并向隔离副本的 `ref/` 提供经核验的 `limboapi-1.1.27-SNAPSHOT.jar`。即使选用外部等候，当前打包任务也要求 LimboAPI 作为编译输入。

```powershell
.\gradlew.bat nativeProviderPJar --offline --no-daemon --console=plain -PlasNativeProxyJar=build/w08-probe/native-cutover/velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar
```

| `build/libs/` 中的产物 | 用途 |
| --- | --- |
| `LASVCPlugin-1.0-SNAPSHOT.jar` / `LASVCPlugin-1.0-SNAPSHOT-all.jar` | 普通编译／测试产物，不包含原生提供者。 |
| `LASVCPlugin-1.0-SNAPSHOT-native-cutover-all.jar` | 与固定定制 Velocity 配对的开发候选；不包含 Velocity、LimboAPI 或测试认证。 |

固定输入不匹配时停止；不要用 stock Velocity 或旧实验 P/P1 替换。运行配置见[配置和运行](../operations/configuration.md)，验证范围见[隔离后端联调](../verification/laslog-integration.md)。
