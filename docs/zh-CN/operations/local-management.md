# Windows 本地管理测试（历史）

这是既有定制 Velocity 的运维手册，不是当前官方 Velocity 隔离联调。保留 `tools/local-management/environment.py` 和既有 `runs/management-test/` 原状；不迁移、不升级、不替换凭据、forwarding 配置、journal 或世界。此次清理不准备、不启动也不操作该环境。下列端口仅是该受保护的运维环境所用端口。

| 组件 | 现有回环端口 |
| --- | --- |
| SSO（其 owner 启动） | 9000 |
| LAS LOG HTTPS / BFF | 3443 / 8090 |
| Velocity / Paper `test-a` / `test-b` | 25565 / 25566 / 25567 |

## 历史制品准备（仅单独获批后）

在独立保留的 `6c79238e668231e36ff33c4015ac22d8c6964dd0` checkout 按[历史固定制品说明](../verification/protocol-probes.md)准备或取用已审阅的原生选服代理和配对插件。若使用保留的制品，按 `environment.py` 的 `PINS` 核对固定 SHA-256 和路径，并单独核对 `--plugin-sha256`；LimboAPI、Paper 26.2 build 92 及 Via 属于固定输入，缓存也只用已审阅的公开 bootstrap 文件。当前 checkout 不再构建这些原生制品，不得以 stock JAR 或同名未知文件替代。历史命令如下，当前不执行：

```powershell
python tools/local-management/environment.py prepare --java "<jdk25>\bin\java.exe" --plugin-sha256 "<reviewed-native-cutover-plugin-sha256>"
python tools/local-management/environment.py start
python tools/local-management/environment.py status
python tools/local-management/environment.py probe
```

Supervisor 后台启动两个 Paper，为 Velocity 等待凭据；控制 socket 仅回环并受保护。访问 HTTPS 网关页，以已初始化的管理员完成近期密码验证，注册网关并用 `python tools/local-management/environment.py credential` 在隐藏提示输入一次性交付的凭据。工具通过真实 `/api/v1/gateway/service` 验证，然后写当前用户 DPAPI；只向代理环境提供明文，不加入命令行、聊天或属性文件。旋转同一网关凭据需要明确重启；journal 仍只属于原 owner，不通过删除换绑。

在 `/admin/gateways` 确认发现 `test-a`、`test-b`，通过 `/manage/servers` 创建对应业务记录后，以管理页明确绑定。发现不是业务授权。用具备资格的测试玩家，明确确认当前连接后核对所选原生路由；在游戏中用 Velocity 权限受控的 `/server`。测试封禁、解除与角色隔离应使用第二个获邀账号，禁止对自己操作。端点契约见 LASLOG 仓库的 `specs/zh-CN/minecraft-gateway/gateway-endpoints-contract.md`。

## 操作与确认边界

```powershell
python tools/local-management/environment.py console proxy "velocity plugins"
python tools/local-management/environment.py console paper-a "list"
python tools/local-management/environment.py console paper-b "list"
python tools/local-management/environment.py restart proxy
python tools/local-management/environment.py restart paper-a
python tools/local-management/environment.py stop
node tools/local-management/smoke.cjs
```

关闭使用原进程 `shutdown`/`stop`，超时不强杀；不是 Windows 服务，不会开机自启。日志在 `runs/management-test/<组件>/console.log` 与服务自己的 `logs/latest.log`。私有控制和凭据不得从受保护目录导出。不要对真实运行目录执行 Gradle clean。

`probe` 仅验证状态握手。当前 checkout 保留的可选 `smoke.cjs` 先用 `python tools/stock-flow/prepare_paper_client.py` 安装锁定的 `build/stock-flow/paper-client/node_modules`；若重放历史 checkout，则按历史文档准备其锁定客户端。脚本经协议 758 验证真实 Limbo 和第一方确认链接，然后关闭，不打印／跟随链接，也不建立浏览器确认或准入。真实名字查询必须在原安全期限内可达，不用仿造的 ABSENT 代替，不放宽认证或超时。

其他环境从[配置和运行](configuration.md)开始，不复用本页的持久测试目录和凭据。
