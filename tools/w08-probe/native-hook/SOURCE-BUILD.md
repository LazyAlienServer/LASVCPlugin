# W08-G THROWAWAY complete Java-source build

Question: do the F lifecycle/registration observations still work when the whole upstream API/native-Java/proxy tree is compiled, and can invalid HTTP200 session profiles be rejected before any verified native result or mutable Profile/Player event?

This is a **complete Java-source experiment** at Velocity revision `00759e52790e85e148efc08adb7e7dd29e6c5110`, tree `9a88b11fe7fbaa9811ce2c49760b50839b6dba9b`. It is not an overlay onto the official executable. It also is not a rebuild of the bundled C/shared-library resources, a supported upstream SPI, production provider, official build16 binary or release-quality build. Upstream sources/notices remain in two ignored checkouts; no implementation sources or dependency changes enter the ordinary LASVCPlugin build.

## Prepare and run

One-time source fetch, from `LASVCPlugin/` (network/cache/JDK settings are externally supplied):

```powershell
git init build/w08-probe/velocity-source-snapshot16
git -C build/w08-probe/velocity-source-snapshot16 remote add origin https://github.com/PaperMC/Velocity.git
git -C build/w08-probe/velocity-source-snapshot16 fetch --depth=1 origin 00759e52790e85e148efc08adb7e7dd29e6c5110
git -C build/w08-probe/velocity-source-snapshot16 checkout --detach FETCH_HEAD
python tools/w08-probe/prepare_native_source.py --java-home "$env:JAVA_HOME" --strict-validation --rerun-tasks --tests --verify-rebuild
```

The generator requires that baseline checkout to remain clean and at the exact commit. It creates `build/w08-probe/velocity-native-source-snapshot16/`, rejects unrelated tracked/untracked inputs, patches only the reviewed files, retains new source hashes and `source.patch`, and invokes the upstream wrapper/build logic. The build init script adds dependency locking, reproducible archive metadata, explicit experiment identity, dependency-artifact inventory and test-only native prototype properties; it changes no repository or upstream dependency version. Full Gradle formatting/checkstyle/release tasks are **not** claimed by `shadowJar` plus the explicitly requested tests.

`GRADLE_USER_HOME` must name an existing writable cache. Optional `W08_GRADLE_PROXY=host:port` configures session-local Gradle HTTP/HTTPS proxy arguments; no workstation path/port is persisted. Once dependencies are resolved, add `--offline`. Do not copy local network settings into project configuration. `--prepare-only` generates sources without building; omitting `--strict-validation` reproduces F-equivalent native auth behavior for the retained red cases.

Prepared artifact runtime command:

```powershell
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --native-source-build --strict-responses --require-native-shutdown-delivery
```

Additional source-built controls:

```powershell
python tools/w08-probe/run_native_security.py --java-home "$env:JAVA_HOME"
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --native-source-build
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --native-source-build --pre-limbo-profile
python tools/w08-probe/run_native_failure.py --java-home "$env:JAVA_HOME" --mode timeout --native-source-build
python tools/w08-probe/run_native_failure.py --java-home "$env:JAVA_HOME" --mode overflow --native-source-build
```

`load()` checks both generated JAR hashes against `native-source-snapshot16/manifest.json`. Runtime reports retain the source-build marker; the old `velocity` reference entry identifies the starting commit/artifact provenance, while `runtimeSha256`/native manifest identify the actual experimental runtime. Flags off still use the original reference path. Every runtime has its own loopback fixture/run directory and stops its own processes.

## Actual validation changes

Unlike E/F's observation-only auth edits, `--strict-validation` **changes the experimental native response-validation branches**:

- HTTP200 must parse as an object with a32-hex-character string UUID, a1–16-character ASCII Minecraft name and a properties array. Name matching is case-insensitive against the login request; the returned exact spelling is preserved as original official-profile evidence. Offline identity calculation remains case-sensitive and is not changed.
- Each property requires string `name`/`value`; an optional signature must also be a string. This is structural validation, not texture/property signature verification or a complete official-service compatibility specification. Unknown extra fields are not rejected.
- Invalid JSON/null/schema/name/UUID is explicitly `SESSION_RESPONSE_INVALID`, disconnects safely and returns before success/Profile/Player. A key-holder failure in the HTTP200 path now returns after its rejection rather than continuing into AuthSessionHandler; that specific post-HTTP valid-key race is not synthesized as a successful signed official account in this slice.
- Expired/invalid/missing secure-profile branches record a native crypto/protocol rejection before PreLogin and then keep the original disconnect. A bad profile never becomes a normal public attempt merely to give it a result.

The unvalidated source-built control actually went red: JSON `null` left the client waiting until its socket timeout; a different returned name reached a native `SESSION_VERIFIED`/Profile path. The strengthened regression tracks the **native handle**, not the requested name, so a renamed response cannot escape its assertion. The strict run checks six invalid responses plus a canonical-case positive control.

## Provenance and limits

The complete-source build re-executes API/native Java/proxy compile/archive tasks. The `native` module copies the12 native shared-library resources already in upstream Git; those resources are hashed but **not recompiled or Linux-tested here**. Windows runtime uses Java fallback paths. The final upstream suites report17 API passes,204 proxy passes, and native8 cases with4 passed/4 Linux-only skipped: **225 passed,4 skipped,0 failures/errors**. Two full task rebuilds produce the same local proxy/observer/dependency-inventory hashes. Those suites are separate from LASVCPlugin's earlier26+6 evidence and from synthetic runtime scenario counts.

The resolved-input JSON has492 project configuration/artifact entries representing127 unique artifacts and records SHA-256. Generated locks include settings/buildscript/build-logic/project resolution. One upstream dependency is `velocity-brigadier:1.0.0-SNAPSHOT`; version locking alone cannot pin changing contents. Its actual SHA is retained, but this is not a complete Gradle-plugin supply-chain archive or a fresh-online/cross-toolchain reproducibility promise. The official JAR and clean-source baseline JAR differ from the experiment; no production-binary identity claim follows.

F's local completion/timeout limitations still apply: event completion is not durable/remote acknowledgement; timed-out observer code can have partial/later effects; no crash/restart replay or business evidence-acknowledgement barrier is implemented. No valid Mojang-signed client-key/account path, complete property/body-size/duplicate-field handling, registry exhaustion, multi-version/Paper native matrix, supported ABI, production deployment or R02/R03 retry predicate is accepted. The six invalid HTTP200 fixtures, three invalid secure-profile fixtures, physical timeout and retained F cases are the actual tested scope.

Exact accepted hashes/reports and failure evidence are owned by the bilingual [W08 §12](../../../../LASLOG/docs/w08-gateway-evidence.md#12-w08-g--complete-java-source-build-and-strict-response-experiments).
