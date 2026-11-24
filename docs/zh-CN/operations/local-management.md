# Windows 本地管理测试

这是经运维人员显式启动的持久管理测试，连接真实 LAS LOG 与由其 owner 管理的 SSO，不使用合成身份、探针、历史世界副本。`runs/management-test/` 下的 credential、forwarding 配置、journal、世界必须原地保留；现有旧环境不自动升级、替换或重置。本文所列端口仅是该受保护的运维环境，并非本次隔离验证的运行端口。

| 组件 | 现有回环端口 |
| --- | --- |
| SSO（其 owner 启动） | 9000 |
| LAS LOG HTTPS / BFF | 3443 / 8090 |
| Velocity / Paper `test-a` / `test-b` | 25565 / 25566 / 25567 |

## 单独获批后准备并启动

从插件根目录执行下列命令。新环境仅用[固定原生选服候选](../development/build.md#配套原生候选)、固定 LimboAPI 和既有 Paper 26.2-92／Via 输入。两个 Paper 服启用 modern forwarding，使用为新环境生成的匹配密钥，只绑定回环。JDK 25、代理/插件和公开缓存须预审，不使用未知依赖或整树复制。首次准备创建新目录并设置当前用户、SYSTEM、Administrators ACL；不会替换已存在工件或复制旧配置/玩家/世界。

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

`probe` 仅验证状态握手。可选 `smoke.cjs` 使用已锁定的 `build/w08-probe/paper-client/node_modules` 内客户端，经协议 758 验证真实 Limbo 和第一方确认链接，然后关闭，不打印/跟随链接、不建立浏览器确认或准入。758 是探针选择，非通用客户端要求。真实名字查询必须在原安全期限内可达，不可用仿造的 ABSENT 代替。任何 Paper/Via keepalive 故障都应如实记录，不放宽认证或超时。

其他环境从[配置和运行](configuration.md)开始，不复用本页的持久测试目录和凭据。
