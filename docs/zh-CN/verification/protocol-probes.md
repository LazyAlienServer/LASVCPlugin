# 历史 W08／W09 复现

定制代理、合成探针和原生选服验证已退出当前构建。仅在独立、保留的 Git checkout 中，按该提交中的文档准备固定制品并重放；不要把旧实现或产物复制回当前源码，不要在已有运行环境中重放。

| 历史范围 | LASVCPlugin checkout |
| --- | --- |
| W08 协议、探针、原生审阅包，以及定制选服候选 | `6c79238e668231e36ff33c4015ac22d8c6964dd0` 中的 `docs/zh-CN/verification/protocol-probes.md`；原生选服切换提交为 `9ec1b5d8716f2c4108304cdca16d3bb913cebe99`。 |
| W09 原生到期／转服矩阵 | `6d575d8b45564e294627aeefefb7bab493aafab0`，使用该提交中的 `tools/w09-login/` 与配对的 LASLOG 历史入口。 |
| W09 原生登录、浏览器确认、关闭恢复和定制入口 | 在 `6c79238e668231e36ff33c4015ac22d8c6964dd0` 查阅当时的 `docs/zh-CN/verification/laslog-integration.md`，使用该提交中保留的工具和审阅过的配对制品。 |

当前版本只构建[官方 Velocity 配套插件](../development/build.md#官方-velocity-配套构建)，使用[官方版隔离联调](laslog-integration.md)获取新证据。
