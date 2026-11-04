# W09-B real native → main HTTP backend integration

## W09-J actual configured entry — 2026-10-30

`run_real_transfer.py --matrix configured` loads the actual `lasvcplugin` entry from the separately built `-native-p-all.jar`,writes explicit disposable `plugins/lasvcplugin/gateway.properties`,pre-provisions its journal and uses `/laslog enter game`. No W09 fixture bootstrap flags or `RealLoginFlow` class are loaded. `verifyGatewayConfiguredEntry` runs manual/auto positive,denied,active reduction and backend unavailable:5/64 plus DB assertions pass. Plugin105,current expiry6/89,transfer18/184,recovery4/38 pass. [English](../../../LASLOG/docs/w09-configured-plugin-entry-contract.md)/[中文](../../../LASLOG/docs/zh-CN/w09-configured-plugin-entry-contract.md) owns configuration/distribution boundaries. Provider remains exact experimental P/Limbo758,not stock/modern/full production support.

## W09-I scheduled online natural expiry — 2026-10-30

`run_real_transfer.py --matrix expiry` drives six actual browser/BFF/PG/native/Limbo/Paper cases:entitlement and visitor last-source expiry,both independent-support overlaps,outage pending/recovery,and batch1 backlog. Backend task `verifyGatewayNaturalExpiry` passes6 modes/89 named checks plus DB assertions;shared transfer18/184 freshly reran. See [English](../../../LASLOG/docs/w09-natural-expiry-contract.md)/[中文](../../../LASLOG/docs/zh-CN/w09-natural-expiry-contract.md) for configuration/evidence/reproduction. Main plugin artifact unchanged;no new external plugin dependency.

The original4s source deadline expired during cold transfer;fixture source creation now uses12s/15s deadlines covering the unchanged10s transfer budget. It still requires Paper/client/native CONNECTED before the first expiry,then physical closure/ACK without manual revoke or another admission. Final natural report `paper-transfer-5f07d18c-c316-417a-9f10-f4b8e071ba17`,transfer regression `paper-transfer-fdbae2b4-d614-4151-a5a1-43d92806b2fe`. Local connected close39–202ms is not a production SLA;ADR0037 retains unbounded physical expiry delay during outage. Older keepalive mismatch remains an independent observation,not claimed fixed here.

## W09-E actual positive Paper arrival and explicit R11 gap — 2026-10-28

`run_real_transfer.py` adds the pinned Paper26.2-92/ViaVersion/ViaBackwards target and actual protocol client to the real browser/BFF/PG/native path. The isolated adapter exits original Limbo through public `LimboPlayer.disconnect(RegisteredServer)`,retains the exact pending owner permit,and completes only on actual ServerPostConnect. Main `LoginLimits` now requires explicit native transferTimeout separate from HTTP deadline;unknown claimed commit ends the exact flow and failed/unclaimed timeout fences the old permit. Plugin83 tests pass,including3 new regressions.

```powershell
# backend Java21/Docker;build current plugin/generated frontend and pinned Paper observer first
.\gradlew.bat verifyGatewayTransferNativeFlow verifyGatewayBrowserNativeFlow verifyGatewayNativeFlow --offline --no-daemon --console=plain -PlaslogNativeJavaHome=<jdk25> -PlaslogBrowserNode=<compatible-node.exe> -PlasSsoArtifactRepository=<reviewed-sdk-maven>
```

`-PlaslogTransferNativeMode=positive` is a narrow diagnostic. Full8-mode/73-check acceptance requires positive,denied,revoked-before-request,backend-unavailable,close-allow,expired-allow,superseded-allow and revoked-after-allow. The last is **gap reproduction**,not revocation success:real source reduction makes exact replay409,but delivering the original timely ALLOW still reaches Paper. Aggregate `supportedProductionCommitReady:false` must remain visible. Initial unreachable backend terminates without false arrival;the public Limbo fire-and-forget API does not provide automatic waiting recovery. Expected connection-refusal logs are retained.

Final `build/w09-login/paper-transfer-2829b085-276e-4057-9ee1-c3d9c974e5ff/evidence.json`;source/XML/secret/artifact capture `LASLOG/back-end/laslog-server/build/gateway-evidence/w09-e-paper-transfer-1793199927941534500/evidence.json`. Current regressions:confirmation6/68 `browser-native-06c908f3...`,B10/105 `real-native-88598d56...`,narrowP18 `native-login-p-run-7fe490ac...`. [Bilingual W09-E](../../../LASLOG/docs/w09-positive-paper-transfer-contract.md) records exact artifacts/retained failures/next persistent barrier and physical ACK work. This does not activate ordinary entry,approve the experimental provider or close R11.

## Current W09-D direct admission — 2026-10-28

ADR-0035 removes independent Join Pass. `RealLoginFlow` uses main `HttpLoginBackend` as `TargetAdmission` when the isolated backend supplies `LASLOG_W09_TARGET_ID`;otherwise B's pending-only flow remains explicit. Its `/laslog-enter game` integration chat action directly requests target admission after browser confirmation. This is a test bootstrap hook,not a normal-plugin command or production configuration.

`run_real_confirmation.py` now validates exactly three fields (`transferId`,`transferSequence`,`targetServerId`),then asserts `DENY/WHITELIST_REQUIRED` from the real backend in the four confirmation-success scenarios. Current six scenarios/68 named runtime checks plus browser/DB assertions pass,all gameplay TCP0/healthy-drained/no errors-loss-falseACK. No actual positive game arrival is claimed. Same reproduction command below;backend must be built with V40/current direct-admission slice and current plugin classes.

Final direct evidence `build/w09-login/browser-native-95ebf992-fc22-4298-b6e1-fc19538b8ccb/evidence.json`;B regression `build/w09-login/real-native-c8bc8287-77b1-494a-892d-eb6cee97cecd/evidence.json`. Backend source/XML/artifact capture `../LASLOG/back-end/laslog-server/build/gateway-evidence/w09-d-direct-admission-1793191238046204600/evidence.json`. Plugin80/full backend658/selected BFF93 zero failures/errors/skips;[bilingual W09-D](../../../LASLOG/docs/w09-direct-minecraft-admission-contract.md) records exact scope. Next positive native/Paper transfer and R11 commit/reduction protocol,no ticket recovery step.

## Historical W09-C browser/native confirmation follow-up — 2026-10-28

`run_real_confirmation.py` drives the actual clickable link received on the native1.18.2 wire into LASLOG's generated Nuxt page/Chromium,through a local HTTPS edge to the real BFF/PostgreSQL. Main `ConfirmationPoller` observes the server's result and reports once on the native owner. `RealLoginFlow` enables this only with its explicit `las.w09.binding` experiment;ordinary entry remains inactive. Fixture OIDC identities are installed through test-source-only endpoints with real local custody;this is not live SSO/official-account acceptance.

Final six modes/64 named runtime checks plus browser/DB assertions pass: `first-binding`, `existing-owner`, `close-challenge`, `late-confirmed-read`, `lost-challenge-reply`, `expired-challenge`. Gameplay TCP0,healthy/drained native delivery,no loss/false native-end ACK/proxy errors,own process cleanup. The lost-reply case explicitly sends `/laslog-link retry` with the same operation,then `/laslog-link replace`;no automatic POST retry or secret replay. These commands are isolated-bootstrap hooks,not normal plugin configuration.

Build the current plugin and `LASLOG/front-end` static artifact first. With Java21/Docker and compatible external Java25/Node,run from `LASLOG/back-end/laslog-server`:

```powershell
.\gradlew.bat verifyGatewayBrowserNativeFlow verifyGatewayNativeFlow --offline --no-daemon --console=plain -PlaslogNativeJavaHome=<jdk25> -PlaslogBrowserNode=<compatible-node.exe> -PlasSsoArtifactRepository=<reviewed-sdk-maven>
```

`-PlaslogBrowserNativeMode=first-binding` is a narrow diagnostic;full acceptance uses all six modes. The explicit browser/native task fails if Docker is unavailable and does not reuse previous skips. It launches only disposable loopback services and closes its own browser/edge/proxies. Secret-bearing URLs stay in wire/browser memory,not reports/traces/screenshots. Normal artifacts are checked to exclude test login endpoints/native bootstrap.

Evidence: `build/w09-login/browser-native-b5b4aed7-541f-49a8-89cc-c91e029a3e64/evidence.json`;current-plugin W09-B regression `build/w09-login/real-native-7f2033e0-7c65-418b-b3c7-75f3932f4229/evidence.json` (10/105). [Bilingual W09-C contract](../../../LASLOG/docs/w09-minecraft-browser-confirmation-contract.md) records78 plugin tests,frontend157unit/5 generated-page tests,source/XML/static hashes and the actual same-tab fragment bug's red→green regression. Next is offline session/pass,current per-target admission and positive transfer,then broader Paper/provider/live accounts. The W09-B snapshot below describes its earlier pending-only delivery.

## Historical W09-B scope

This runs the real `LoginCoordinator` and main `HttpLoginBackend` against LASLOG's actual authenticated HTTP/MyBatis/PostgreSQL login service. It reuses the exact P proxy (SHA `23f613db...`) and original LimboAPI (`013034d`),compiled separately from the ordinary plugin entry. The name-profile endpoint is an explicit loopback fixture;no real official account/browser binding or gameplay ALLOW is claimed.

`RealLoginFlow.java` supplies only native-provider/bootstrap/waiting presentation,not a fake `LoginBackend`. `run_real_login.py` uses a timing/lost-reply relay that forwards actual authenticated application requests without recording credentials/bodies. Backend URI/ephemeral service key arrive through environment,never command-line arguments or generated proxy configuration. All proxies bind loopback/new ignored `build/w09-login/...` directories and stop their own processes.

## Reproduce

Build the plugin's current main HTTP adapter with Java25 first:

```powershell
.\gradlew.bat build --offline --no-daemon --console=plain
python tools/login-core/verify_login_core.py --label real-http-backend
```

Then from `LASLOG/back-end/laslog-server/`,with Java21/Docker and the previously reviewed P artifact available:

```powershell
.\gradlew.bat verifyGatewayNativeFlow --offline --no-daemon --console=plain -PlaslogNativeJavaHome=<jdk25>
```

The isolated task starts the real main application on a random port and PostgreSQL Testcontainer,issues an explicit fixture service identity,launches Python/native proxy,then verifies database attempt/connection/end ownership per physical handle. `-PlaslogNativeMode=normal` selects a narrow diagnostic;the final acceptance must use all10 modes. This task is not part of normal tests or production artifacts and requires a full Java25 JDK in addition to backend Java21.

W09-B snapshot: `build/w09-login/real-native-7c9a942a-d97a-49ce-8743-574a4441bb73/evidence.json`,10 modes/105 runtime assertions plus owning DB checks. Covers normal registration/wire waiting,close before application/during route/outcome/registration delivery,final UUID tamper,same-name reconnect,profile unavailable,and committed outcome/registration with lost reply. All gameplay TCP0/no proxy errors/native loss/unknown end ACK;ordinary entry remains inactive. At B delivery the waiting message stated confirmation service was pending and challenge/pass preparation was unavailable;C above now supplies actual challenge delivery while admission preparation remains unavailable.

Client/native end submission is bounded but memory-only. Exact physical-close tombstones solve observed late registration/lost reply cleanup while the process can report;they do not supply a crash-durable outbox,current gameplay lease,positive transfer commit or production provider acceptance. See bilingual [W09-B contract](../../../LASLOG/docs/w09-login-attempt-connection-contract.md).
