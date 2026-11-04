# W08-P: new coordinator on real native events

W09-B follow-up (2026-10-27): the adapter now requires `NativeConnectionLifecycle`/bounded submission executor and explicit end deadline. Physical close independently submits a handle-bound end;native failure/CLOSED delivery retains truthful ACK versus unconfirmed status. [Real HTTP/backend integration](../../../w09-login/README.md) passes10 modes/105 runtime assertions plus DB checks. This P fixture separately reran15/210 at `native-login-p-run-5bdb5e1e-a216-4dcc-909f-ee622d603545`;it still uses in-process service ports. Its scheduler gate has an atomic once-claim after a retained duplicate-callback red;no exact-one assertion was relaxed. The original P evidence below remains dated history.

`src/w08LoginAdapter/.../NativeLoginAdapter.java` connects the **unchanged main-source** login coordinator to real PreLogin, required RESULT/CLOSED, Login, PostLogin and selected-target events. `LoginFlowFixture.java` supplies explicit **in-process service ports** and a real waiting presentation through the original, hash-pinned LimboAPI `git-013034d`. This is an isolated provider adapter, not an activated ordinary-plugin entry or a real LASLOG/SSO service.

## Physical association and timing

K's `LoginInboundConnection` exposes a native snapshot but its physical delegate accessor is package-private. A plugin cannot use that accessor across class loaders. `prepare_login_adapter.py` reconstructs frozen H→J→K in a fresh clone and adds just a public experimental `w08PhysicalConnection()` plus a P marker. All other native behavior, K's shared returned LoginEvent barrier, dependency contents/locks and retained native binaries are preserved. No reflection or new verifier is used. P is a full Java source build; it is not the official proxy or a supported upstream SPI.

- PreLogin creates one bounded context for the exact physical channel and runs the coordinator on its Netty event loop. A physical-channel attribute provides the atomic lifetime claim.
- Established RESULT waits only for the independent outcome port. Login independently waits for outcome and business registration; neither waits for Paper/browser/virtual presentation before native formal registration.
- The actual channel close future fences the core immediately, even when K's serial consumer is waiting on a RESULT. CLOSED delivery releases the bounded adapter context. A dropped CLOSED can retain that slot; no unbounded replacement map or invented closure is used.
- A failed/closed result is locally terminally disposed. Its local K receipt is **not** an accepted backend outcome. `OUTCOME_ABANDONED` and remote-end uncertainty remain explicit; no failed registration is revived.
- PostLogin returns without waiting for the default initial connection. Owner-scheduled work enters real Limbo only after native registration, then requests/displays the challenge. The synthetic client must receive JoinGame and the confirmation message.
- Selected-target interception denies an unguarded native request and submits a coordinator intent. Guarded native requests carry the single-use target permit without recursive admission. **Only negative target paths are runtime-tested here**; ALLOW/actual backend arrival, competing same-target requests, final redirects and post-claim races still require a supported native commit contract (R11).

The selected target is captured and denied **before** asynchronous owner dispatch,so a rejected/failed continuation cannot leave the original ALLOW in place. The final15-mode matrix was rerun after this hardening. Original Limbo may do its own early protocol/profile work;the post-registration guarantee is for this coordinator's waiting port,not every packet emitted by Limbo.

The fixture's UUID provenance is verified only for its direct synthetic client with no translator. Its required-UUID764 test stops during routing; normal Limbo presentation is protocol758. This does not establish Via/client-mod provenance or modern-protocol full waiting support.

## Reproduce

From `LASVCPlugin/`, Java25 and the previously reviewed H/J/K inputs/cache are required:

```powershell
.\gradlew.bat build --offline --no-daemon --console=plain
python tools/w08-probe/prepare_login_adapter.py --java-home "$env:JAVA_HOME"
python tools/w08-probe/prepare_login_adapter.py --java-home "$env:JAVA_HOME" --verify
python tools/w08-probe/run_login_adapter.py --java-home "$env:JAVA_HOME"
python tools/login-core/verify_login_core.py --label native-p-isolation
```

The runner pins P proxy SHA `23f613dbb4264197763d3c06590f4bee2a966eddaa72f3d6ed6841f884ac45c0` and original Limbo SHA `1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18`. It compiles the adapter/fixture explicitly against P and the existing bundled core, preserving included notices. It packages core/Kotlin bytes without the ordinary plugin entry, loads only P fixture/Limbo/Velocity, binds loopback and stops its own processes. The adapter is outside Gradle's normal source sets and both ordinary artifacts. Source copies and per-mode observations/hashes remain under the new run directory.

Final evidence: `build/w08-probe/native-login-p-run-c365be97-0970-474f-873e-14c11654e570/evidence.json`, **15 modes / 210 assertions**, all pass:

| Modes | Boundary |
| --- | --- |
| `normal`, `outcome-gate` | Actual native→core→server-fixture registration→native registration→Limbo/challenge; unresolved service does not block owner loop or let registration advance |
| `confirm-denied` | Only fixture server state read confirms; fresh preparation/admission still denies, waiting remains connected, gameplay TCP0 |
| `close-route`, `close-outcome`, `close-registration` | Actual close before service release; no revival; late valid registration receives stable remote end |
| `pending-close`, `key-rejected`, `pre-denied` | Pre-Player closure/no invented identity; actual pre-PreLogin key rejection consumed without fake attempt; prior denial preserved |
| `tamper`, `waiting-fail`, `outcome-timeout` | Final UUID mutation rejected; configured waiting failure does not fall through; service timeout closes before late reply |
| `twins`, `direct-uuid`, `reconnect` | Same-name physical contexts differ; actual required UUID remains CLIENT hint; late old registration cannot attach to live same-name replacement |

All cases have healthy/drained K delivery, no unexplained fact loss, no proxy errors, owner-affine native effects, own-process exit and gameplay TCP0. Fixture limits (16 contexts, 1500ms service deadline, 2000ms existing K callback bound, short challenge/30s waiting) are explicit test inputs, not production defaults or accepted lifetime policy.

## Remaining delivery

Next is real authenticated `LoginBackend` wire/persistence mapping, browser consent, initial offline pass/current-session authority and durable unknown registration/end ownership. Paper adapter, full waiting restrictions/expiry driver, positive target arrival/fallback/revocation/collision/provider/platform/real-account matrix remain open. No gateway endpoint, permission, route/window policy, SSO configuration or W09/production activation is introduced. See bilingual [W08 §21](../../../../../LASLOG/docs/w08-gateway-evidence.md#21-w08-p--real-native-event-and-limbo-wiring-of-the-new-coordinator).
