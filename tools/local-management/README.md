# Persistent local management test environment

This operator-facing Windows environment connects the normal LASVCPlugin entry to the existing LASLOG database and real SSO. Its files are under ignored `runs/management-test/`,not the historical `run/` or disposable native-test directories. It contains no synthetic authentication route,fixture bootstrap,probe plugin or copied player/world data.

## Components

| Component | Address / role |
| --- | --- |
| Real SSO,started by its owner | `http://127.0.0.1:9000` |
| LASLOG HTTPS | `https://127.0.0.1:3443` |
| LASLOG BFF | `http://127.0.0.1:8090` |
| Velocity entry | `127.0.0.1:25565`; the status smoke uses protocol 758 only as a fixture |
| `test-a` | Paper A,loopback25566 |
| `test-b` | Paper B,loopback25567 |

新建管理测试配置只使用固定原生选服候选、原始 LimboAPI 和 `LASVCPlugin-native-cutover-all.jar`。候选通过 Velocity 首选路由和 `/server` 看最终目标，LAS LOG 仍须绑定端点／判定玩家资格。Paper26.2-92 与 Via 制品不变。已有旧运行目录不会被重置或替换；切换实际环境需另行安排。

## Prepare and start

From `LASVCPlugin/`,with an externally supplied Java25 executable:

```powershell
python tools/local-management/environment.py prepare --java "<jdk25>\bin\java.exe" --plugin-sha256 "<reviewed-native-cutover-plugin-sha256>"
python tools/local-management/environment.py start
python tools/local-management/environment.py status
python tools/local-management/environment.py probe
```

Preparation verifies fixed artifact hashes,creates fresh local worlds/configuration and protects the environment directory for the current operator,SYSTEM and Administrators. It copies only existing Paper library/version caches,not old configuration/worlds/player data. Existing marked environments are retained without reset. Rebuild/update decisions require separately reviewing hashes;the script does not silently replace artifacts or erase journal state.

The supervisor starts Paper A/B and remains running after the terminal exits. It waits for an installed gateway credential before starting Velocity. `probe` is a real Minecraft protocol758 status exchange,not login/admission verification. The local control socket binds loopback and uses a random token stored inside the restricted directory. Java stdin is owned by the supervisor,so clean shutdown and console commands remain available.

## Supply the real gateway credential

1. Start SSO through its original owner;the environment never starts or edits SSO.
2. Open the HTTPS LASLOG gateway page,sign in as the already initialized administrator and complete recent-password verification.
3. Explicitly register a gateway named,for example,`Local management VC`,and retain the one-delivery credential.
4. Run:

```powershell
python tools/local-management/environment.py credential
```

Paste the credential into the hidden interactive prompt. It is verified against real `/api/v1/gateway/service`,then encrypted with Windows current-user DPAPI and stored as `gateway-credential.dpapi`. The proxy receives its plaintext only in its environment. Do not paste credentials into chat,command arguments or plugin properties. The pending supervisor starts Velocity automatically after this step. Credential rotation of the same gateway requires this command plus an explicit proxy restart;switching gateway identity refuses an existing owner-bound journal rather than deleting it.

```powershell
python tools/local-management/environment.py status
python tools/local-management/environment.py probe
```

Read the gateway/endpoints at `/admin/gateways`. The expected automatically discovered names are `test-a` and `test-b`. Create two business server records via `/manage/servers`,then bind each endpoint to its matching business server in the gateway page. Discovery alone neither binds business identity nor grants player access.

## Operate

```powershell
python tools/local-management/environment.py console proxy "velocity plugins"
python tools/local-management/environment.py console paper-a "list"
python tools/local-management/environment.py console paper-b "list"
python tools/local-management/environment.py restart proxy
python tools/local-management/environment.py restart paper-a
python tools/local-management/environment.py stop
```

Shutdown writes `shutdown`/`stop` to the actual process and waits;it does not force-kill on a timeout. The supervisor is not a Windows service and does not automatically start after reboot. Start it again explicitly. Worlds,forwarding configuration and the close journal survive normal restarts. Do not run Gradle clean against private LASLOG runtime configuration;this environment's files are under `runs/`.

Per-component append logs are `runs/management-test/<component>/console.log`,with ordinary server `logs/latest.log` as well. Private control/credential/forwarding files stay in the ignored protected environment. Fixed runtime paths,Java selection,ports and bounds are local testing choices,not production defaults.

Optional handshake smoke check,using the already pinned protocol-client dependency under `build/w08-probe/paper-client/node_modules`:

```powershell
node tools/local-management/smoke.cjs
```

It opens one ephemeral real protocol758 connection,waits for the actual Limbo and private first-party confirmation link,then closes without printing/following the URL or accepting identity. It changes only real attempt/connection/end evidence;it does not grant a human identity or whitelist. External official-name lookup must be reachable within the existing configured deadline;do not replace it with fake ABSENT responses.

## Manual feature acceptance

Use the paired LASLOG [management acceptance guide](../../../LASLOG/docs/zh-CN/local-vc-management-test.md) for exact website steps,expected game effects and currently missing management features. Testing self-ban/self-lift is deliberately prohibited;use a second real invited account to exercise moderation/role isolation. SSO ownership remains external. The historical Paper/Via cold keepalive failure is not repaired by this deployment;record actual symptoms rather than weakening authorization/timeout rules.
