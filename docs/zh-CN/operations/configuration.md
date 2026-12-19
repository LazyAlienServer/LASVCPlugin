# 配置和运行 LASVCPlugin

本页适用于 **v1.1.0-rc.2**。安装不需要源码或 Gradle。先[核对版本和文件](#固定制品)，再[安装并启动](#安装和启动)。已有网关请直接看[更新步骤](#更新同一网关)。

- **向导安装**：在代理机运行 [LASDeploy 0.1.0-rc.1](https://github.com/LazyAlienServer/LASDeploy/blob/lasdeploy-v0.1.0-rc.1/README.md#c--可选游戏代理)。选「下载并配置组件」（分组菜单先进入「安装与配置」），选 **LASVCPlugin**，再选含本版的预发行组合。填写 LASLOG 域名，不是 SSO 域名；选择 Limbo 或已注册的专用等候服。生成的 `plugins/` 用于新代理，不要再运行 `init`，也不要覆盖已有代理的配置或 journal。
- **独立安装**：从 [GitHub Release](https://github.com/LazyAlienServer/LASVCPlugin/releases/tag/v1.1.0-rc.2) 下载同一版本的附件。开发验证可用对应 CI 的 `LASVCPlugin-stock-delivery` 或[源码构建](../development/build.md#官方-velocity-配套构建)，二者不是 Release。历史 v1.1.0-rc.1 不含 `init` 和 `preflight`，不要在旧 JAR 上执行本页的 CLI 命令。

## 官方 Velocity 联调

### 固定制品

准备 JDK 25 和一套可访问、已启用兼容 `/api/v1/gateway/` 接口的 LASLOG。`version.json` 的 `laslogCandidateVersion` 是已联调基线（v0.1.0-rc.2），不是版本相等要求。独立更新任一组件时，先核对网关协议兼容性，再按本页验收。插件只访问 LASLOG 网关 HTTP 接口，玩家用浏览器打开 LASLOG；不在插件配置 LASSO 地址、数据库或账号。

| 制品 | SHA-256 |
| --- | --- |
| [官方 Velocity 下载](https://papermc.io/downloads/velocity)中的 **4.1.0 build 22** | `bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d` |
| 交付包中的 `LASVCPlugin-1.1.0-rc.2-stock-all.jar` | 见 `SHA256SUMS` 和 `version.json`（源码构建另有同名 `.sha256`） |
| [固定 LimboAPI `aVJOZwdS` 的 `limboapi-1.1.27-SNAPSHOT.jar`](https://cdn.modrinth.com/data/TZOteSf2/versions/aVJOZwdS/limboapi-1.1.27-SNAPSHOT.jar)（默认等候需要） | `1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18` |

核对散列后才安装。将 Release 附件下载到同一目录，执行 `sha256sum --check --strict SHA256SUMS`；源码构建或非标签 CI 包改用 `sha256sum --check LASVCPlugin-1.1.0-rc.2-stock-all.jar.sha256`。Windows 可用 `Get-FileHash -Algorithm SHA256` 核对清单，插件 JAR 的散列也见 `version.json`。Velocity 和 LimboAPI 同样要核对散列，且插件启动时会再检查两者（未安装 LimboAPI 的专用后端模式只查 Velocity）。不要用同名 `SNAPSHOT`、补丁代理或源码构建的普通 JAR／`-all.jar` 替代。

### 安装和启动

**1. 配置 Velocity。** 新代理使用向导生成的 `plugins/`，或把已核验的 `-stock-all.jar` 放入 `plugins/`。在 `velocity.toml` 中设置：

- `player-info-forwarding-mode = "MODERN"`，后端使用同一转发密钥。
- 在 `[servers]` 注册游戏后端并设置 `try`（如 `try = ["game-a", "game-b"]`）。按入口选服时设置 `[forced-hosts]`。
- `haproxy-protocol = false`，客户端直连 Velocity。不要让前置代理改写握手或 Login Start。只使用已验证不会改写身份或准入的插件，不要同时安装 LimboAuth。未经验证的代理端转译组合不在支持范围内。

**2. 登记网关。** 在 LASLOG `/admin/gateways` 完成近期密码验证后[登记空网关](https://github.com/LazyAlienServer/LASLOG/blob/v0.1.0-rc.3/docs/zh-CN/gateway/register-and-bind.md)。把一次性交付的凭据原值注入代理的 `credential-environment` 指定的环境变量，默认是 `LASLOG_GATEWAY_CREDENTIAL`。不要加 `Bearer ` 前缀，不写入命令行、属性文件或日志。

**3. 准备配置。** 向导已经生成 `gateway.properties` 时跳过创建。独立安装可复制[配置模板](../../../config/gateway.properties.example)，或在 Velocity 运行目录执行：

```sh
java -jar plugins/LASVCPlugin-1.1.0-rc.2-stock-all.jar init plugins/lasvcplugin/gateway.properties
```

核对 `backend-uri` 和 `confirmation-origin`；后者与 LASLOG 的 `laslog.sso.public-origin`（RC1 为 `laslog.bff.public-origin`）一致。先[选择等候方式](#选择等候方式)。确保每个实例独占本机 journal 目录，已提前创建，仅运行账号和授权管理员可访问，文件系统支持独占锁和原子替换。不要清空 journal 换绑。

**4. 预检并启动。** 使用代理运行账号和相同的凭据环境，在 Velocity 运行目录执行：

```sh
java -jar plugins/LASVCPlugin-1.1.0-rc.2-stock-all.jar preflight plugins/lasvcplugin/gateway.properties
```

预检只查配置、凭据格式和 journal 目录，不联网、不修改 journal、不验证真实授权、Velocity 配置或外部 JAR。返回非零时先修正问题。通过后用 JDK 25 执行 `java -jar <官方代理 JAR>`。

**5. 绑定并验证。** 日志 `LASLOG gateway started with native provider velocity-stock-4.1.0 and Velocity endpoint discovery` 只表示插件已启用。回 LASLOG 确认业务端点出现，逐个绑定到启用的服务器，不用在插件里填写目标 UUID。绑定不授予玩家权限，最后[验证实际到服](#运行与验证边界)。

### 更新同一网关

先按[固定制品](#固定制品)校验新包。停代理并备份配置和 journal，再移走旧 JAR，确保 `plugins/` 只有一个 LASVCPlugin JAR。保留原 `backend-uri`、凭据、等候方式和 journal；用新 JAR 的 `preflight` 检查原配置，不用 `init` 覆盖。预检失败先修正，不带错启动；如遇 journal 不匹配，保留记录并核对实例、网关和基址，不删除 journal。重启后核对原绑定并[验证实际到服](#运行与验证边界)；未绑定不放行。修改配置或换发凭据后也须重启，不支持热重载。

### 选择等候方式

- **Limbo 虚拟等候（默认）：**省略 `waiting-server`，另将固定 LimboAPI 安装到 `plugins/`。在 `plugins/limboapi/config.yml` 的 `main` 下设置 `pre-limbo-profile-request-plugins: ['lasvcplugin']`；缺少它时无法关联原始资料，登录被拒。用 1.18.2 客户端做配套验证时，Limbo 的 `prepare-min-version` 和 `prepare-max-version` 均可设为 `'1_18_2'`。网页确认后，原连接继续首次选服，仍须通过该目标的准入。
- **专用后端等候：**在 Velocity `[servers]` 登记专用后端，再设 `waiting-server=login`（必须精确匹配注册名，区分大小写）。提供专用地址和端口、modern forwarding、受限世界；后端只允许代理连入，不提供游戏权限，不自动转服或代玩家转服。不需要 BungeeCord 插件消息时关闭 `bungee-plugin-message-channel`。不要把该服或同地址的别名放入 `try`、`forced-hosts` 或 LASLOG 业务绑定。可不装 LimboAPI；若仍安装，必须是固定版本并保留上述 Profile 配置。待确认的连接只可首次进入此服，实际到达后才发送链接；不把它发布为业务端点，也不算游戏活动。确认后仍在原等候服，使用 Velocity 允许的 `/server <服务器>` 发起新请求；之前被拒的请求不排队。

没有 `AUTO`，两种等候方式互不回退。配置空值、非法名字或未精确注册的 `waiting-server` 时插件不会启用；已注册但不可达、在期限内未到达，或玩家被等候服踢出时，结束连接，不换用 Limbo 或游戏服。

## 配置参数

文件用 UTF-8，须为 1–65,536 字节的普通文件，不能是符号链接。以 `键=值` 填写；必填项无默认值，示例不是默认值。时长用 ISO 8601（如 `PT0.25S`、`PT5S`、`P1D`），下表范围含端点。重复、未知键或非法值都会使插件拒绝启动；从旧包迁移时移除 `provider` 与 `target.*`，由发布包选用唯一适配器，由 LASLOG 绑定发现的目标。

### 连接与等候

| 键 | 必填／默认 | 可用示例 | 用途与限制 |
| --- | --- | --- | --- |
| `format` | 必填／无 | `1` | 文件格式版本；只接受 `1`。 |
| `login-ingress` | 必填／无 | `direct` | 声明 Velocity 收到原始 Minecraft 握手和 Login Start；只接受 `direct`。 |
| `backend-uri` | 必填／无 | `https://laslog.example/api/v1/gateway/` | LASLOG 网关 HTTP 基址；路径必须精确匹配并保留尾斜线。通常用 HTTPS。 |
| `confirmation-origin` | 必填／无 | `https://laslog.example` | 确认链接允许的浏览器来源；必须为 HTTPS，只写主机及可选端口（可带根斜线），不要写站内路径。两个 URI 都不得含用户信息、查询串或片段。 |
| `allow-loopback-http` | 必填／无 | `false` | 只接受 `true` 或 `false`。`true` 只允许 `backend-uri` 在隔离环境走 `http://127.0.0.1`、`http://localhost` 或 `http://[::1]`；不影响确认来源。 |
| `credential-environment` | 必填／无 | `LASLOG_GATEWAY_CREDENTIAL` | 凭据的环境变量名（`[A-Z][A-Z0-9_]{0,127}`），不是凭据值；该变量必须存在并包含 LASLOG 签发值。 |
| `waiting-server` | 可省略／Limbo | `login` | 选择专用等待服，须精确匹配 Velocity 注册名，允许 1–64 个英文字母、数字、`_`、`-`；不能留空。 |
| `confirmation-message` | 可省略／`按 T 打开聊天，然后点击 {{[打开网页确认本次连接]}}` | `请登录 LASLOG {{验证当前连接}}` | 确认链接在聊天中的文字；恰有一个 `{{非空白标签}}`，无其他花括号、控制字符、不可见格式字符或 Unicode 行／段分隔符；上限 256 个 UTF-16 代码单元。网址由 LASLOG 生成，不在此填写。 |

### 超时、容量与轮询

| 键 | 必填／默认 | 可用示例 | 用途与限制 |
| --- | --- | --- | --- |
| `http-timeout` | 必填／无 | `PT3S` | 常规 LASLOG HTTP 请求超时，100 毫秒–30 秒。 |
| `service-timeout` | 必填／无 | `PT5S` | 登录协调器等待单次服务操作的上限，含排队；至少等于 `http-timeout`，最多 60 秒。 |
| `transfer-timeout` | 必填／无 | `PT10S` | 转服到达等待上限，也用于专用等候服到达，100 毫秒–60 秒。 |
| `maximum-waiting` | 必填／无 | `PT60S` | 连接等待确认的时限，1 秒–10 分钟。 |
| `maximum-connections` | 必填／无 | `16` | 单实例同时跟踪的连接上限（含尚在登录的连接），1–128。 |
| `service-threads` | 必填／无 | `4` | 登录服务任务的工作线程数，1–32。 |
| `service-queue` | 必填／无 | `32` | 登录服务任务排队上限，1–100,000；队列满时拒绝新任务。 |
| `confirmation-interval` | 必填／无 | `PT0.2S` | 向 LASLOG 查询等候连接的确认状态的间隔，100 毫秒–30 秒。 |
| `endpoint-interval` | 必填／无 | `PT1S` | 同步 Velocity 注册业务端点与 LASLOG 绑定信息的间隔，100 毫秒–5 分钟。 |
| `execution-wait` | 必填／无 | `PT1S` | 向 LASLOG 长轮询准入相关执行指令时的服务端等候上限，1 毫秒–20 秒。 |
| `execution-interval` | 必填／无 | `PT0.25S` | 执行指令轮询间隔，10 毫秒–30 秒。 |
| `execution-timeout` | 必填／无 | `PT5S` | 执行指令通道的请求超时，比 `execution-wait` 至少长 1 毫秒，最多 60 秒。 |
| `execution-batch` | 必填／无 | `16` | 每次轮询取执行指令的上限，1–100。 |

### 本机关闭记录（journal）

| 键 | 必填／默认 | 可用示例 | 用途与限制 |
| --- | --- | --- | --- |
| `journal-directory` | 必填／无 | `journal` | 已建的本机独占目录，不可用符号链接。相对路径从 `gateway.properties` 所在目录算起，此例为 `plugins/lasvcplugin/journal`。已有记录绑定网关标识和 `backend-uri`。 |
| `journal-maximum-records` | 必填／无 | `64` | 待确认关闭记录数上限，1–100,000，且至少等于 `maximum-connections`。 |
| `journal-maximum-bytes` | 必填／无 | `65536` | journal 快照的字节上限，1,024–16,777,216。 |
| `journal-retention` | 必填／无 | `P1D` | 未确认关闭记录的恢复时限，1 秒–90 天；到期不删除旧记录。 |
| `journal-interval` | 必填／无 | `PT0.25S` | 尝试恢复未确认关闭记录的间隔，10 毫秒–5 分钟。 |
| `journal-request-timeout` | 必填／无 | `PT3S` | 关闭查询和补报的 HTTP 请求超时，100 毫秒–30 秒。 |
| `journal-batch` | 必填／无 | `16` | 每轮处理的关闭记录数，1–`journal-maximum-records`。 |

环境中不设 `LASLOG_SCOPED_END_ENABLED` 和 `LASLOG_SOURCE_PROVENANCE`：官方 Velocity 路径不支持限定范围 END 或原始入站地址上报；前者设为 `true` 或后者出现（即使为空）都会阻止启动。活动统计默认在 LASLOG 关闭，无插件开关；见 [LASLOG 活动运行手册](https://github.com/LazyAlienServer/LASLOG/blob/v0.1.0-rc.3/docs/zh-CN/operations/runbook.md#启用-minecraft-活动统计)。

## 运行与验证边界

| 要核对什么 | 成功与失败怎么区分 |
| --- | --- |
| **启动与发现** | 代理正常启动不等于插件启动。见 `LASLOG gateway startup failed` 时，按其提示检查配置键、凭据环境、固定制品、等候方式或 journal；提示不打印配置值或凭据。插件不可用时新登录／转服被拒。若插件已启用但 LASLOG 未发现端点，再查 HTTPS、凭据和注册目标；发现后仍要绑定。 |
| **确认与超时** | 用需要确认的测试账号：Limbo 中出现聊天链接，或专用服实际到达（日志 `STOCK_WAITING_BACKEND_ARRIVED`）后才出现链接。在网页确认后查看 `SERVER_CONFIRMATION_OBSERVED` 和对应的游戏内行为；它们不证明入服。没收到有效链接可参照[玩家指南](../README.md#登录与选服)，超时或断线后重连。 |
| **准入与实际到服** | 用有权限账号进入已绑定的游戏服，确认客户端实际可玩；再从健康的 A 请求无权限的 B，普通拒绝应保留 A。`STOCK_TARGET_RESULT` 是目标决定，不是到服证明。首次自动选服只在 LASLOG 明确返回 `SERVER_BANNED` 时检查同一入口的后续候选，按 Velocity 的匹配 `forced-hosts` 或 `try` 顺序；逐个独立检查，通过后才连目标。无候选、未确认、其他拒绝、LASLOG 失联或手动 `/server` 不自动换服。 |
| **身份／LASLOG 不可用** | 客户端未提供 UUID 且 LASLOG 没有可用的既有名字路由或重试窗口时，官方资料明确存在才走正版认证，明确不存在才走离线并要求确认；查询失败不是不存在。官方适配器不把早期断开解释成认证失败，也不据此开启五分钟自动离线重试。LASLOG 失联时保留已建立的健康游戏连接，拒绝依赖 LASLOG 当前决定的新入服和转服。 |
| **异常到服与关闭** | 目标连接建立后仍校验实际到达；若当前玩家、目标或原服不符，记录 `STOCK_BACKEND_ARRIVAL_REJECTED` 并断开，不能保证退回原服，也不能隔离恶意同进程插件。早期不可关联的关闭保持未知；业务 `END`、离开等候服或发出断开指令都不等于物理关闭回执。journal 被占用、损坏或不匹配可阻止启动；容量耗尽、写入故障或未确认记录已超恢复时限可使新登录／转服被拒。保留记录并排查，不删除 journal 掩盖问题；尚未记录的关闭不得从重启推断。 |

[官方 Velocity 隔离联调](../verification/laslog-integration.md)为开发验证，不替代实际部署验收。定制代理见[历史复现](../verification/protocol-probes.md)；受保护的 [Windows 持久测试](local-management.md)不是当前安装或联调的输入。
