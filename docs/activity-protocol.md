# Minecraft activity reporting / Minecraft 活跃上报

## 中文

LASVCPlugin `1.0.0-activity.1` 的 `stock-all` 包使用现有 LASLOG 网关地址和机器 Bearer；无需新增插件配置。LASLOG 的活动统计默认关闭。不支持或未启用上报时，插件会退避，不阻塞登录、确认、转服或关闭连接。上报使用独立的 HTTP 客户端和后台任务，不使用 WebSocket。

| 请求 | 请求体 | 成功响应数据 |
| --- | --- | --- |
| `POST /api/v1/gateway/activity/session` | `{}` | `generation`（UUID）、`heartbeatSeconds`（30–60）、`freshnessToken`（UUID） |
| `POST /api/v1/gateway/activity/heartbeat` | `generation`、`sequence`、`freshnessToken`、`active` | 下一次上报使用的 `freshnessToken` |

`sequence` 从 `"1"` 起，允许出现缺口。`active` 是完整快照，每项包含 `connectionId`、`serverId`、`transferId`（UUID）和 `arrivalSequence`。两个序号都用正整数十进制字符串，不用 JSON 数字。单次最多 512 项、128 KiB。插件按服务端给出的间隔上报，观测到已确认的转服或断开变化时可提前上报。

插件在各连接的所属执行器上确认实际游戏后端与已完成的转服一致；Limbo 和专用后端等候均不算到服。无人在游戏后端时上报 `[]`；如果后端无法验证、转服尚未稳定或快照已变化，则丢弃该次观测，不将未知当作空列表。上报只证明插件观察到的到服情况；资格和计时由 LASLOG 判定，到服不等于有统计资格。

应答不明确时，只有重新观测到相同状态才会原样重发；已识别的原样重放不会续鲜或重复计时。部分接纳并排除条目时，LASLOG 不保留整包摘要，以免被删除的来源仍可追留。如果第一次应答丢失，即使原样重发也会收到 HTTP `409`。插件遇到 `409` 会丢弃旧会话，退避后重新协商代次；旧会话仍新鲜时不得强制接管。断档不补算。

启用、停采与验收见 [LASLOG 活动运行手册](https://github.com/LazyAlienServer/LASLOG/blob/develop/docs/zh-CN/operations/runbook.md#启用-minecraft-活动统计)。

## English

The LASVCPlugin `1.0.0-activity.1` `stock-all` JAR uses the existing LASLOG gateway address and machine bearer. No new plugin setting is required. LASLOG activity statistics are disabled by default. If reporting is unavailable or disabled, the plugin backs off without blocking login, confirmation, transfer or connection closure. Reporting uses a separate HTTP client and background task, not WebSocket.

| Request | JSON body | Successful response data |
| --- | --- | --- |
| `POST /api/v1/gateway/activity/session` | `{}` | `generation` (UUID), `heartbeatSeconds` (30–60), `freshnessToken` (UUID) |
| `POST /api/v1/gateway/activity/heartbeat` | `generation`, `sequence`, `freshnessToken`, `active` | `freshnessToken` for the next report |

`sequence` starts at `"1"` and may have gaps. `active` is a complete snapshot. Each entry contains `connectionId`, `serverId`, `transferId` (UUIDs) and `arrivalSequence`. Both sequence fields are positive decimal strings, not JSON numbers. A heartbeat is limited to 512 entries and 128 KiB. The plugin follows the server-provided interval and may report earlier when a completed transfer or disconnect changes the observed state.

The plugin checks on each connection's owning executor that the actual gameplay backend matches its completed transfer. Neither Limbo nor the dedicated waiting backend counts as an arrival. `[]` means no player was observed on a gameplay backend; an unverifiable backend, unsettled transfer or superseded snapshot causes the observation to be discarded rather than reported as empty. Reports attest only observed arrival; LASLOG determines eligibility and credited time. Being on a backend does not by itself confer eligibility.

After an ambiguous response, the plugin retries the exact payload only if it observes the same state again. A recognized replay neither renews freshness nor counts time twice. When LASLOG partially accepts a heartbeat and excludes entries, it does not retain a digest of the entire payload, so deleted sources cannot remain traceable through it. If the first response is lost, even a byte-identical retry then returns HTTP `409`. On `409`, the plugin discards its old session and backs off before negotiating a new generation. It cannot force a takeover while the previous session is still fresh. Missing intervals are not backfilled.

See the [LASLOG activity runbook (Chinese)](https://github.com/LazyAlienServer/LASLOG/blob/develop/docs/zh-CN/operations/runbook.md#启用-minecraft-活动统计) for enabling, stopping and verifying collection.
