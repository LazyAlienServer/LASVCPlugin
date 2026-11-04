# New login-core verification

The new flow core is in **main sources**, not another native-proxy fixture:

- `src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/login/RoutingRules.kt`
- `LoginCoordinator.kt` and `LoginContracts.kt` in the same package
- existing `LasLogAdmissionClient` now implements the explicit `TargetAdmission` port

With JDK25 and an already resolved Gradle cache,from `LASVCPlugin/`:

```powershell
.\gradlew.bat build w08ProbeJar w08LimboProbeJar verifyW08RefArtifacts --offline --no-daemon --console=plain
python tools/login-core/verify_login_core.py --label green-coordinator
```

Focused tests: `.\gradlew.bat test --tests "*gateway.login.*" --offline --no-daemon --console=plain`.

Final main test task has **67 passed/0 failures/errors/skips**,including **34 coordinator +7 routing tests**. Tests use actual owner/bounded service executors,delayed/completing futures,a synchronously blocking service method,clock boundaries and one real loopback HTTP admission via the existing JSON client. Backend routing/outcome/registration/challenge/state/session ports and native/waiting effects are explicit fixtures;no real service endpoint or human/browser authentication is implied. Original Rememberme6 task was UP-TO-DATE with its prior result,not added as newly rerun67 tests.

`verify_login_core.py` snapshots source/test XML hashes and copies the relevant source/XML into a timestamped ignored `build/login-core-evidence/` directory. A red capture uses `--expect-failures 4` only for the intentional red suite. Green additionally checks normal and bundled JARs contain the new core,49 identical current core class bytes,correct plugin metadata and no W08/reference/native-experiment namespaces.

Retained actual red: `red-transitions-1792983756099259400/evidence.json` (4/4 failures). Fixed cases are late old challenge error overriding replacement,same-version contradictory confirmation,cached old final-profile view and adapter success without consuming a permit. `red-expired-native-replay-1792985432426449600/evidence.json` (1/1 failure) captures attempt expiry incorrectly rejecting an exact already-accepted native replay. It now reuses the original stage without new effects/deadline extension or kicking the established connection. Final green: `green-service-isolated-1792986483938788000/evidence.json`;the earlier65/66-test greens remain dated intermediate evidence. Service invocation is separately dispatched and bounded so a method blocking before returning its future cannot stall the owner executor;runtime must provide an appropriately bounded service executor.

Core native timing is important:outcome processing must not wait for Player/Login registration;`finishIdentity` waits for the independent outcome receipt and server registration,then returns. Paper waiting/challenge presentation happens only after native formal registration. Do not block a native PostLogin event on a default initial connection that itself awaits completion of that event. Real provider/initial-target/arrival hooks remain to be implemented.

This adds neither a new runtime entry nor real backend/native/waiting adapters. Limits/origin/target mappings are injected;R02/R03 and service/association/pass/commit policies are not replaced by test data. See bilingual [coordinator contract](../../../LASLOG/docs/minecraft-login-coordinator-contract.md) and [W08-O §20](../../../LASLOG/docs/w08-gateway-evidence.md#20-w08-o--main-source-new-login-coordination-core).
