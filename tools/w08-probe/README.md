# W08 throwaway protocol evidence

## 原生选服候选构建

使用 JDK 25 和 [prepare_transfer_p1.py](prepare_transfer_p1.py)。`--source` 指向固定 W08-P 的派生源码（不是任意 Velocity checkout）；`--proxy` 指向已评审 P `23f613db…`，`--checker`、`--annotations` 指向原固定编译输入。脚本逐项核验 SHA-256，输出 `build/w08-probe/native-cutover/velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar`、补丁及 `manifest.json`；不要替换原代理。候选包含的私有原生接口与早期探针不同。

```powershell
python tools/w08-probe/prepare_transfer_p1.py --java-home <jdk25> --source <reviewed-P-source> --proxy <reviewed-P-jar> --checker <checker-qual-3.53.0.jar> --annotations <annotations-26.0.2-1.jar>
```

下文为历史阶段的独立探针，不能用其合成认证判断候选是否具备真人认证或兼容性。

## W09-B: actual backend HTTP/PG integration

The [real login flow guide](../w09-login/README.md) now runs main coordinator/main HTTP adapter/native physical-close end against actual LASLOG services/PostgreSQL,not an in-process Backend.10 modes/105 runtime assertions plus owning DB checks pass,including committed replies lost and same-name reconnect isolation. The P fixture below remains a separate15/210 regression;browser binding/pass/admission are still unimplemented. Ordinary main client tests now74;experimental bootstrap stays excluded.

## P follow-up: real native/Limbo wiring of the new core

The [P adapter guide](native-hook/login-p/README.md) describes the separate `src/w08LoginAdapter` provider bridge,exact-physical-access K derivative and explicit service fixture. `run_login_adapter.py` passes15 real-proxy modes/210 assertions through the unchanged main coordinator and original Limbo after native registration;negative targets remain TCP0. Source copies,identity/close/late-registration/owner-loop evidence and actual wire presentation are retained. Normal JARs remain isolated;real backend/browser/Paper and positive native-commit acceptance remain open. [W08-P §21](../../../LASLOG/docs/w08-gateway-evidence.md#21-w08-p--real-native-event-and-limbo-wiring-of-the-new-coordinator).

## O follow-up: new requirement-flow core is in main sources

The [new login coordinator](../../../LASLOG/docs/minecraft-login-coordinator-contract.md) now implements routing/identity/server registration/waiting-challenge/confirmation/target orchestration under `src/main/.../gateway/login/`. This is separate from the fixtures below:41 new tests/full67 pass,including owner/service executor isolation and actual JSON admission loopback. [Verification](../login-core/README.md) retains five real red regressions,source/XML snapshots and normal/bundled current core equivalence. Real backend/native/waiting adapters and runtime entry activation remain pending;internal DTOs are not new accepted wire endpoints. [W08-O §20](../../../LASLOG/docs/w08-gateway-evidence.md#20-w08-o--main-source-new-login-coordination-core) owns dated scope.

Question: what does Velocity 4.1.0 build 22 actually expose through public events for UUID fields, unfinished official-mode attempts, profile rewriting and inbound-to-Player correlation?

From the plugin root, with Java 25 selected for Gradle:

```powershell
.\gradlew.bat build w08ProbeJar --no-daemon --console=plain
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME"
```

Python 3 standard library and a full Java 25 JDK suffice. The first run downloads the upstream reference proxy and validates its fixed SHA-256. Each invocation generates a fresh `build/w08-probe/run-<UUID>/`, binds only loopback, loads only `velocity` and `las-w08-probe`, starts a loopback hasJoined **fixture**, runs synthetic wire packets, checks both ordinary JARs for probe exclusion, then shuts everything down. bStats is disabled in that disposable run. The existing `run/` directory is not involved.

Artifacts:

- `build/libs/LASVCPlugin-1.0-SNAPSHOT-w08-probe.jar`: separate synthetic-only plugin; refuses to initialize without `-Dlas.w08.probe=true`, accepts only `W08...` names, and denies every Player login before backend entry.
- `build/w08-probe/run-<UUID>/evidence.json`: artifact/source hashes, inventory, 17 checked scenarios and structured observations. A failed run leaves `proxy-output.log` for inspection and still shuts down its own processes.
- `build/reports/tests/test/`: 21 JUnit tests, including four bounded/identity-keyed observation-state tests and the prior 17 HTTP/transfer cases.

`WireClient.java` speaks only the small login subset required by the spike. It is not a vanilla launcher, never calls `join`, and carries no account credential. HTTP 200/204/500 and delayed 200 come from our fixture; online-mode profile progress is therefore not proof of official authentication. Synthetic name-based mode selection, optional key checks disabled, no forwarding, capacity 128 and a three-second observation lifetime are test controls, not proposed production settings. Observation expiry does not close an active handshake; a delayed profile can still arrive, deliberately without resurrecting its expired attempt ID.

The probe makes no route/window/link/whitelist writes or LASLOG calls. Reviewed results, exact evidence scope and remaining W08 gates are in [the bilingual LASLOG report](../../../LASLOG/docs/w08-gateway-evidence.md). This source set remains a clearly marked disposable evidence artifact; no provider decision or deployment action follows from a green run.

## W08-B1 supplied artifact / Limbo evidence

The B1 inputs are LimboAPI `git-013034d` and Rememberme1.1; B2 adds the three supplied login-server plugins described below. The proxy and Paper remain downloaded official references, not user-supplied JARs. Inspect B1 without loading it:

```powershell
python tools/w08-probe/inspect_artifacts.py ref/limboapi-1.1.27-SNAPSHOT.jar ref/Rememberme-1.1.jar --output build/w08-ref-inventory.json
```

The version labels/hash-checked references and screenshot proxy/Paper versions are recorded in the report §5. The actual LimboAPI revision differs from today's upstream snapshot despite the identical filename.

```powershell
.\gradlew.bat build w08ProbeJar w08LimboProbeJar verifyW08RefArtifacts --offline --no-daemon --console=plain
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME"
```

- `verifyW08RefArtifacts`: six tests execute the hash-pinned **original Rememberme JAR** with disposable event/scheduler/Player fixtures and temporary UUID files. This is not an implementation copy, real login or live event-order test. The optional source set/test task is outside normal runtime and normal21-test execution.
- `w08LimboProbeJar`: separate public-Limbo-API observer, compile-only against the supplied hash-pinned reference; no bundled LimboAPI classes and no main-runtime dependency. The normal main artifacts remain reference/probe-free.
- `run.py --velocity-reference`: defaults to the earlier stable build22; explicit `4.1.0-SNAPSHOT-16` downloads/checks the official artifact matching the user's filename. Neither download is a hash comparison to a user-provided proxy JAR.
- `run_ref_combination.py`: loads the two supplied originals plus the two disposable probes, prepares **only1.18.2** for this bounded experiment, then exercises three synthetic clients. The actual virtual world sends a waiting message, the driver sends `w08-release`, `LimboPlayer.disconnect()` advances the queue, and the base probe refuses Login. Ten checked assertions include clean startup/shutdown, exact inventory, delegate change and no backend attempt. Report `passed` must be true; merely starting a proxy is insufficient.

The first combination driver did not understand LimboAPI's early login-success packet; the next driver still applied the old64KiB field bound to legitimate chunk packets. Separate2MiB frame framing fixed the synthetic client; no plugin binary/configuration retry workaround was applied. The final run is error-free. The64KiB bound for individual login fields remains. A no-waiting synthetic client intentionally closes immediately after the early login-success packet, so its path is not claimed to have reached LoginEvent.

This small Limbo enter/message/release probe does not test official authentication, browser challenges, Paper, gameplay transfers, all supported protocols, complete waiting restrictions, duplicates/displacement or the full retained plugin set. `LIMBO_EXIT` may occur again during final teardown; do not infer a single-use business receipt from callback count. Names in reports are scenario labels, never a production connection-correlation mechanism. All new work remains inside generated `build/` runs; `ref/` binaries are read-only inputs and are not committed by this task.

## W08-B2 Paper / Via / original DeluxeHub action

Inputs are the actual supplied DeluxeHub3.8.2, ViaVersion5.11.1-SNAPSHOT (`c124b30`) and ViaBackwards5.11.1-SNAPSHOT (`8fb4660`) JARs, fixed by SHA-256 in the runners. The matching official Paper26.2-92 artifact is downloaded and checksum-checked; its original JAR is never patched. Every run is loopback-only, synthetic/offline and uses new generated directories/worlds/secrets. `ref/` and any existing proxy/server directory stay read-only.

Prepare a fixed client dependency tree under `build/` and the fixed API used only by the separate observer:

```powershell
python tools/w08-probe/prepare_paper_client.py
python tools/w08-probe/prepare_paper_api.py
.\gradlew.bat build w08ProbeJar w08LimboProbeJar w08PaperProbeJar w08PaperGatewayProbeJar verifyW08RefArtifacts --offline --no-daemon --console=plain
python tools/w08-probe/run_paper_ref.py --java-home "$env:JAVA_HOME"
python tools/w08-probe/run_paper_gateway.py --java-home "$env:JAVA_HOME"
```

Requirements: Java25, Python3, Node/npm. Client versions `minecraft-protocol1.66.2` and `minecraft-data3.97.0` plus transitive hashes are in the checked-in private `paper-client/package-lock.json`; preparation uses `npm ci --ignore-scripts --no-audit`. API26.2.build.92-stable is checksum-pinned and compile-only; none of the Paper/Via/reference APIs or four probe namespaces belongs in normal artifacts.

- `run_paper_ref.py`: starts Paper with all three supplied plugins and the bundled DeluxeHub defaults, update checks off. Three actual JoinGame/position cases:1.18.2,1.19.2 with explicit absent UUID,1.19.2 with explicit synthetic UUID. The client confirms teleport, the server reports each join and every resulting UUID must match its exact-name offline identity. Eleven checks pass. This deliberately does **not** treat this library's old-protocol `playerJoin` event as actual JoinGame; that event is emitted at login-success.
- `run_paper_gateway.py`: starts official snapshot16 with only a separate fixture coordinator, and Paper with the three original plugins plus a separate observer. Modern forwarding uses a generated secret omitted from reports. The original DeluxeHub PROXY action runs from a synthetic `/w08target` configuration, emits `ConnectOther` to `w08-forbidden`, and is refused in ServerPreConnect. Three sequential1.18.2 clients must receive denial, independently query that they remain on `w08-waiting`, preserve matching forwarded UUIDs and report Via758/server776. A TCP listener bound as the forbidden backend must receive **zero** connections. Eleven checks pass.
- `src/w08PaperProbe` and `src/w08PaperGatewayProbe`: separately packaged, explicit opt-in guards, no main-runtime wiring. The coordinator is a **hard-coded test refusal**, not a fake implemented LASLOG API or production permission. It permits only the synthetic waiting server; no business backend is started.

Final B2 evidence: direct `paper-reference-dd1385e9-f230-44de-a312-1f93c75114d9/evidence.json`; proxy flow `paper-gateway-bf6562ff-41b6-4138-b2e8-f6fb9720f8cb/evidence.json`, both under `build/w08-probe/`. The final proxy report supersedes the earlier single-flow and three-flow preliminary reports and explicitly checks identity against client/proxy/Paper and forbidden TCP count. Reports record binaries, scripts and lockfile hashes.

Known unresolved observation: the first cold integrated connection was kicked for an unmatched keepalive (`paper-gateway-04ac3c3a-9191-49ad-986d-0a9612e13d61`), while later traced connections and final3/3 runs passed without any protocol fix. Do not call this resolved or suppress/drop keepalive. The diagnostic trace records bounded128 synthetic keepalive entries; no automatic client retry exists. A separate harness issue sent two distinct commands inside Velocity's unchanged50ms command limit; spacing the second command150ms later makes status verification valid without changing server settings. A failed early lookup/partial-login assertion is not an accepted runtime result.

W08-B3 separates mechanism evidence from natural-failure attribution. With actual hash-pinned Paper26.2-92 and DeluxeHub omitted, direct transparent observation passes; holding the first backend response until after JoinGame deterministically reproduces `without matching challenge`. The matched Velocity build16 three-client transparent control also passes, and a held response deterministically reproduces the same Paper mismatch. One single-client transparent proxy run recurred without configured delay, consistent with a scheduling race; the tap's separate relay threads perturb scheduling, so packet timestamps do not establish when Paper dispatched the response. Actual Paper bytecode shows `copyForListenerHandoff()` copies the last-transmit timestamp and ping calculators but constructs a new empty pending-challenge queue; `handleKeepAlive` rejects a response ID absent from that new queue. This establishes the phase-handoff mechanism, not the exact timing of the original cold run. Reports remain under `build/w08-probe/`; use `--expect-keepalive-mismatch` for the intentional fault case, where a pass means the mismatch was reproduced rather than that the client flow succeeded.

Focused controls:

```powershell
python tools/w08-probe/run_paper_ref.py --java-home "$env:JAVA_HOME" --observe-backend --keepalive-only
python tools/w08-probe/run_paper_ref.py --java-home "$env:JAVA_HOME" --observe-backend --hold-first-config-response --keepalive-only --expect-keepalive-mismatch
python tools/w08-probe/run_paper_gateway.py --java-home "$env:JAVA_HOME" --observe-backend --keepalive-only --client-count 3
python tools/w08-probe/run_paper_gateway.py --java-home "$env:JAVA_HOME" --observe-backend --hold-first-config-response --keepalive-only --client-count 1 --handoff-delay-ms 250 --expect-keepalive-mismatch
```

Current diagnostic reports: direct transparent `paper-reference-266b472e-17cd-4780-aa4e-4221f8ba4caf`; direct expected mismatch `paper-reference-6a0d36ec-678c-4600-b994-ef7ed228d8a4`; proxy transparent three-client `paper-gateway-0674b4f2-75a9-4c03-be37-cdf2262481d7`; proxy expected mismatch `paper-gateway-823d5011-7112-4a47-a7f1-b4e34ecc9ef5`; proxy no-hold recurrence `paper-gateway-1639249d-c848-480d-9191-efcf94bef97a`.

Remaining: correlate the original cold-start evidence with precise attempt/profile/Player outcomes, inspect production waiting/DeluxeHub/forwarding settings, actual menu clicks, official authentication/browser flows, the production legacy/JSON listener integration, original-evidence-to-Player correlation, optional client translators, full version and transfer/collision/fallback/revocation matrix. These probes establish mechanics, not complete W08/provider or production acceptance. No local dev/production service is left running after the scripts finish.

## W08-C public profile identity experiment

`--correlation` enables a bounded observer inside the disposable base probe. It links a known inbound attempt to public `GameProfile` references and then an exact Player reference; it never matches name, address/port or UUID values, never inserts a profile property, and never supplies authentication or LASLOG registration. The existing3s observation deadline is unchanged. After expiry, a late profile/Player cannot restore an attempt. Five negative JVM cases cover equal-value/different-object profiles, explicit aliases, expired Player/reference removal, shared-profile conflict and bounded aliases.

```powershell
.\gradlew.bat build w08ProbeJar w08LimboProbeJar w08PaperProbeJar w08PaperGatewayProbeJar verifyW08RefArtifacts --offline --no-daemon --console=plain
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --correlation
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --pre-limbo-profile
```

Bare snapshot16/stable22 pass21 checks each (original17 plus four correlation groups). With original LimboAPI/Rememberme on snapshot16, both default and explicit pre-Limbo profile ordering pass11 clients/22 checks: original→re-fired profile→registration/Permissions/Login, controlled clone versus unknown pre-registration clone, already-bound Player surviving a properties clone, client close, asynchronous delayed release with heartbeats and two overlapping same-name/same-offline-UUID sockets preserving distinct attempt IDs. Every Login is denied; these are not registered same-name coexistence or displacement tests. Normal tests are now26/zero failures-errors-skips; unchanged original Rememberme six retain their prior passing report.

The Limbo observer compile classpath references `w08Probe.output`, but its JAR does not include those classes; both probes are explicitly loaded together in this isolated fixture. Normal main JARs stay probe-free. A profile replaced before first exact Player binding remains `UNLINKED`; later listeners can invalidate a profile-only bridge, and explicit pre-Limbo extraction changes handler placement. This is a **conditional fixed-combination observation**, not an immutable supported attempt→Player handle or selected production provider. Early204/500/abort/reset remain `INCOMPLETE_UNKNOWN`; no unknown/expired observation opens a retry window. See [W08 §8](../../../LASLOG/docs/w08-gateway-evidence.md#8-w08-c--conditional-public-profile-to-player-identity-bridge) for reports and retained failed harness runs.

## W08-D early-outcome differential

```powershell
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --correlation --early-outcomes
```

Both references pass29 checks: the original17, C's four correlation groups and eight additional cases (HTTP429/503, no HTTP response, truncated declared body, incorrect verify token, invalid encrypted shared secret, and client close while HTTP200/204 are independently held). Each new case has one public attempt/END, no profile or Player disconnect, and honest `INCOMPLETE_UNKNOWN`. Two fixture gates prove request entry→public closure→response release; neither late200 nor204 revives Profile/Login through shutdown. Wrong crypto is rejected before any fixture request; the driver waits for server EOF rather than causing that close itself.

The no-response case produces two HTTP GETs from the native Java stack but only one public login attempt. Reports retain request counts and bounded synthetic fixture status/timeline facts without full URLs/query hashes/keys/tokens. There is no added application retry or production service override. Native logs intentionally show injected HTTP/transport failures; no zero-error-log compatibility claim is made for these fault cases. Source/JAR signatures still show no precise pre-Player public result API. A narrow native hook is **proposed**, not added or selected, in [takeover §5.1](../../../LASLOG/docs/minecraft-authentication-takeover.md#51-provider-comparison-and-narrow-observation-hook--w08-d-proposal).

Accepted final evidence is `run-6ec5246b-6e0f-4485-990b-175bd3a669fc/evidence.json` (snapshot16) and `run-357a8e1f-0ad4-4827-8c4a-4b60eb09a3d4/evidence.json` (stable22), under `build/w08-probe/`. Both additionally assert one public attempt/END per new case. [W08 §9](../../../LASLOG/docs/w08-gateway-evidence.md#9-w08-d--early-outcome-differential-and-provider-comparison) owns scope and interpretation. D modifies only this runner and disposable wire driver; existing26 normal + prior unchanged six reference JVM evidence stays separate. A204 response means no confirmed joined session, not proof of an invalid password; unknown closure and explicit204-only window rules remain product R02/R03 decisions. No route/window/backend/provider activation follows.

## W08-E experimental native source overlay

E is a modified **experimental snapshot16 proxy**, not the unmodified official runtime used by A–D. The six upstream source files and two source-only annotation JARs are SHA-pinned; compilation overlays12 generated class entries into a separately named/marked JAR under `build/`. Sources retain upstream notices and generated diffs/manifests. No Gradle source set, main-runtime code/dependency, official/supplied reference artifact or production directory is changed. See [native prototype README](native-hook/README.md) and [W08 §10](../../../LASLOG/docs/w08-gateway-evidence.md#10-w08-e--experimental-native-observation-source-overlay).

```powershell
python tools/w08-probe/prepare_native_hook.py --java-home "$env:JAVA_HOME" --verify-rebuild
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --pre-limbo-profile
```

The bare command prepares/compiles/runs in one invocation. Accepted same-artifact reports: `run-ee1de357-eb17-44a7-b3fd-87f26be1b2b6` (31 groups), `ref-combination-657d91c6-924c-49ce-be4d-c8b8525eda33` and `ref-combination-f9e7f0ab-0c5b-49c7-9aad-fbcdc1c4cbe4` (each11 clients/27 checks). Native connection-owned handles survive wrapper/profile replacement and distinguish actual native HTTP/crypto results from separate closure; the old public unknown/reference-expiry results remain unchanged. A separate full-width invalid RSA case reaches auth, whereas D's one-byte secret field is rejected by the decoder before auth. Same-input local rebuilds produce identical experimental proxy/observer hashes; normal JARs are checked for exclusion.

**Not a supported hook/provider:** `fireAndForget` delivery is not drained at shutdown (accepted bare report has zero close notifications for its pending shutdown connection, separately snapshots pending state). Complete queue bounds/backpressure/recovery/secure-profile coverage and final identity mismatch enforcement are absent. Native sequence, not asynchronous log order, orders facts. This establishes a fixed-combination feasibility boundary, not production authentication/admission or a decision on R02/R03 window behavior. Existing26+6 JVM evidence is unchanged; these results exercise the disposable compiler/protocol runners.

## W08-F bounded local completion and registration integrity

The [separate lifecycle prototype](native-hook/lifecycle/README.md) recompiles one additional pinned upstream source (`VelocityServer`) into a visibly marked W08-F artifact. It adds a finite event queue/worker and a shutdown registry for early login connections, then checks original native identity at the real `registerConnection` boundary. E remains selectable without `--native-lifecycle`; the original reference remains selectable without `--native-hook`.

```powershell
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --require-native-shutdown-delivery
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --require-native-shutdown-delivery --observer-mode slow
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --pre-limbo-profile
python tools/w08-probe/run_native_failure.py --java-home "$env:JAVA_HOME" --mode timeout
python tools/w08-probe/run_native_failure.py --java-home "$env:JAVA_HOME" --mode overflow
```

Normal/100ms-slow bare controls each32 groups:52 local events completed, pending shutdown connection has one native close, no drops/failures, backend TCP0. Original Limbo/Rememberme default/pre ordering each14 clients/30 checks; same-field clone reaches only target refusal, identity changes cannot register, TCP0. Timeout/overflow deliberate-failure runs each10 checks: unhealthy latch, bounded resources, new tracking refused, explicit failed-versus-dropped counts and no residual pending/tracked work. A failed event may have partially run and is not automatically replayed. Local event-future completion is not a durable or remote receipt. See [W08 §11](../../../LASLOG/docs/w08-gateway-evidence.md#11-w08-f--bounded-local-delivery-and-native-registration-integrity) for accepted hashes/reports, E red control and remaining limitations. No production runtime, credentials, schema, route/window or permission change follows.

## W08-G complete Java-source build / response validation

The [G source-build guide](native-hook/SOURCE-BUILD.md) builds the pinned complete API/native-Java/proxy source tree through upstream Gradle instead of overlaying the official executable. Native shared-library resources remain upstream prebuilt bytes, with recorded hashes. `--strict-validation` also adds **actual experimental validation changes**, not just observations: malformed/wrong-identity HTTP200 profiles are rejected before accepted native success/Profile/Player; returned canonical name case is preserved. Secure-profile rejection facts are recorded before normal PreLogin without inventing a normal attempt.

```powershell
python tools/w08-probe/prepare_native_source.py --java-home "$env:JAVA_HOME" --offline --strict-validation --rerun-tasks --tests --verify-rebuild
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --native-source-build --strict-responses --require-native-shutdown-delivery
python tools/w08-probe/run_native_security.py --java-home "$env:JAVA_HOME"
```

Final source-built runtime matrices pass39 bare groups (normal and100ms slow),8 secure-profile/physical-timeout checks,14 clients/30 checks for each original Limbo ordering, and10 checks each for timeout/overflow; all target controls remain TCP0. Upstream Java suites:225 passed,4 Linux-only native cases skipped,0 failures/errors. Two full reruns retain identical local artifact/dependency hashes. The generated492 configuration/artifact entries/127 unique artifacts and lockfiles document actual resolved inputs; the changing Brigadier snapshot is additionally content-hashed, not magically pinned by a version lock. This is an experimental source-built proxy, not an official artifact, supported production hook or retry-policy decision. [W08 §12](../../../LASLOG/docs/w08-gateway-evidence.md#12-w08-g--complete-java-source-build-and-strict-response-experiments) records accepted evidence and remaining limits.

## W08-H frozen review bundle / independent reconstruction

The [bundle guide](native-hook/REVIEW-BUNDLE.md) describes `native_bundle.py` and the generated `native-review-v3.zip`: all seven edits/five additions, standalone standard-library Python tool, observer source, both init scripts, seven locks,492 content records and original source licenses. `review-bundle-anchor.json` separately pins the whole manifest; a self-consistent payload/manifest rewrite is refused. This is reviewed-input compatibility, not signed author identity, a stable ABI or a supported provider/release.

```powershell
python tools/w08-probe/native_bundle.py verify
python build/w08-probe/native-review-v3/tools/native_bundle.py build --baseline build/w08-probe/velocity-source-snapshot16 --work-base build/w08-probe --java-home "$env:JAVA_HOME" --manifest-sha256 301849342d591638ad6665165540fc9fff5ddf94545b0718748e502bec6ecfcb
python tools/w08-probe/verify_native_bundle.py --java-home "$env:JAVA_HOME"
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --native-source-build --native-review-build --strict-responses --require-native-shutdown-delivery
```

The fresh standalone build reproduces exact G proxy/observer digests without executing either source-rewrite generator. It matches G's `--offline --write-locks --rerun-tasks` mode and rechecks all resulting locks/content; consuming locks without G's write mode actually changed two duplicate Shadow resources and was rejected. Original duplicate notice/service completeness is preserved, not a distribution fix.39 rebuilt-runtime groups (66/66 local completions, shutdown close1, backend TCP0) and13 real incompatible-input probes pass. New probes do not reclassify prior G upstream/Limbo/security/fault suites as rerun H tests. [W08 §13](../../../LASLOG/docs/w08-gateway-evidence.md#13-w08-h--review-bundle-clean-reconstruction-and-incompatible-input-refusal) records hashes, red controls, bootstrap/platform/security/recovery limitations and explicit R02/R03/provider gates.

For the separate single-variable packaging control, run `python tools/w08-probe/verify_native_lock_mode.py --java-home "$env:JAVA_HOME"`. With both full task reruns/offline/content checker held fixed, only `--write-locks` changes: read-only mode reproduces the rejected two-resource `3e757cd3...`, write mode restores exact G `b2aede8b...` and observer. The timestamped JSON retains both logs/comparison; it preserves the accepted runtime-evidence pointer.

## W08-I observer failures / late effects / registry capacity

```powershell
python tools/w08-probe/run_native_lifecycle_i.py --java-home "$env:JAVA_HOME"
```

The [I fixture guide](native-hook/lifecycle-i/README.md) uses H's exact verified proxy plus a separately compiled fixture only. Synchronous/async observer exceptions each pass11 boundary checks but expose a real gap: EventManager logs the exception, invokes later handlers and completes its future normally, so native`delivered`/healthy do not prove successful consumer processing. Late completion passes12 checks: an explicitly released callback still acts after timeout, but cannot clear the latch or restore registration. Registry capacity passes15 checks:128 held/129th closed, existing work retained, slot reused, subsequent target independently refused; the refused connection still emits PreLogin, an uncorrected admission-callback gap. All modes drain with TCP0. These are empirical boundary verdicts, not provider acceptance or fixes. [W08 §14](../../../LASLOG/docs/w08-gateway-evidence.md#14-w08-i--observer-exceptions-late-effects-and-native-registry-capacity) preserves the original failed assertion/cleanup confound and next required-consumer/native-admission work. G/H artifacts and earlier test counts retain their scope.

## W08-J native track refusal before PreLogin

The [J build/regression guide](native-hook/admission-j/README.md) reconstructs frozen H and applies a two-Java-file early-return delta plus an explicit J marker. `W08NativeObservation.login()` returns admission status and the original login packet handler stops on false before PreLogin/crypto/profile work. Exact J proxy/delta hashes have their own local review profile; H v3 remains unchanged and still refuses J as a different artifact.

```powershell
python tools/w08-probe/prepare_native_admission.py --java-home "$env:JAVA_HOME" --tests
python tools/w08-probe/run_native_lifecycle_i.py --java-home "$env:JAVA_HOME" --native-admission-build --expect-prelogin-abort
```

The strict control is actually red on H, then green on J for online/offline full-capacity and fault-latched refusal. Existing128 sockets survive, capacity recovers, no fake result is invented. J normal39 groups and original Limbo default/pre-order14 clients/30 checks each pass; upstream225 pass/4 Linux-only skips. Listener exceptions/late side effects remain independently demonstrated: J does not add mandatory-consumer acknowledgement or claim provider/production/R02/R03 acceptance. See [W08 §15](../../../LASLOG/docs/w08-gateway-evidence.md#15-w08-j--stop-rejected-native-tracking-before-prelogin).

## W08-K required local receipts / shared Login barrier

The [K guide](native-hook/consumer-k/README.md) adds a single preconfigured local consumer, exact handle/kind/sequence receipts, bounded invocation+future handling and a native result receipt barrier. Its first Auth-only barrier actually regressed original Limbo; the final common LoginEvent completion boundary covers both native and Limbo paths without changing the reference JARs. H/J remain distinct frozen baselines.

```powershell
python tools/w08-probe/prepare_native_consumer.py --java-home "$env:JAVA_HOME" --tests
python tools/w08-probe/run_native_consumer.py --java-home "$env:JAVA_HOME"
```

Accepted18-mode matrix plus overflow control cover declared success,held confirmation,throws/failed/null/wrong/replayed receipts,late/blocking/hung invocation,close-before-receipt,registration ownership,missing consumer,broadcast errors/stalls,shutdown/capacity/queue loss. A hung invocation is honestly reported not drained, while the test process exits finitely. Normal39 and both original Limbo14/30 regressions pass;225 upstream Java pass/four Linux-only skips. A matching local receipt is not remote/durable/business acceptance or gameplay permission; real LASLOG service/connection/binding wiring remains pending. [W08 §16](../../../LASLOG/docs/w08-gateway-evidence.md#16-w08-k--required-local-consumer-receipts-and-shared-login-barrier) records exact candidate hashes,retained red runs and remaining gates.

## W08-L HTTP fact bridge / ambiguous commit reconciliation

```powershell
python tools/w08-probe/run_native_fact_bridge.py --java-home "$env:JAVA_HOME"
```

The [L guide](native-hook/fact-bridge-l/README.md) uses unchanged K,one separate bridge plugin and a loopback SQLite/WAL collector with ephemeral fixture credentials.10 modes/96 assertions cover exact/concurrent replay/conflict,authorization-before-replay,sequence/reference/terminal checks,commit-then-drop at registration/fact writes,collector restart,late/invalid/oversized ACKs,no redirects and fresh proxy generations. GET diagnostics never complete failed native stages. Collector RESULT without CLOSED is explicitly not live;client inventory is bounded/in-memory,not a crash-safe outbox. No `/api/v1` endpoint or production credential/storage choice is added. [Evidence §17](../../../LASLOG/docs/w08-gateway-evidence.md#17-w08-l--http-fact-bridge-commit-ambiguity-and-read-only-reconciliation) and the [bilingual candidate contract](../../../LASLOG/docs/minecraft-native-fact-delivery-proposal.md) keep real LASLOG registration/service/recovery gates visible.

## W08-M client journal / actual proxy kill / historical recovery

```powershell
python tools/w08-probe/run_native_journal.py --java-home "$env:JAVA_HOME"
```

The [M guide](native-hook/journal-m/README.md) derives a separate journal bridge from L and keeps K unchanged.11 modes/103 assertions exercise forced frames before I/O,exclusive writer/recovery locks,five actual proxy-process kill gates,read-only recovery by default,explicit same-key/exact-body historical resubmit,commit-ACK loss,revoked caller,journal capacity/corruption/torn tail and endpoint/credential binding. An actually captured/prepared CLOSED can be recovered;missing closure is never invented and historical recovery never completes native stages. Tested process-crash ordering is not power-loss/latestness or production outbox acceptance. [W08 §18](../../../LASLOG/docs/w08-gateway-evidence.md#18-w08-m--client-journal-forced-proxy-crash-and-historical-recovery) records final hashes,retained failures and unresolved capture/liveness/retention/service gates.

## W08-N recent observation / producer generation

```powershell
python tools/w08-probe/run_native_liveness.py --java-home "$env:JAVA_HOME"
```

The [N guide](native-hook/liveness-n/README.md) separates immutable L fact history from recent owner-event-loop channel samples.10 modes/63 assertions cover exact replay/no deadline extension,expiry/inactive/close/collector-boot loss,real proxy crash,replacement/in-flight old-generation fencing,concurrent generation CAS and current caller isolation. Evidence expiry can coexist with a physically active local channel;recent evidence never claims physical liveness/business authority. K unchanged;SQLite and lease/generation rules are fixture-only. [W08 §19](../../../LASLOG/docs/w08-gateway-evidence.md#19-w08-n--recent-observation-leases-and-producer-generation-fencing) records actual hashes,the timed-out-client/server-fence distinction and remaining native-capture/real-service gates.
