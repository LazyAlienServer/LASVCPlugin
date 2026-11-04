# W08-E THROWAWAY native observation experiment

Complete-Java-source follow-up: [W08-G source build](SOURCE-BUILD.md) replaces the class-overlay technique for its own runtime and adds explicit experimental session-profile validation/security fixtures. E/F remain separately selectable historical experiments.

Follow-up: [W08-F lifecycle/registration prototype](lifecycle/README.md) adds a separate seven-source overlay with bounded local completion, tracked early-connection shutdown and a native registration guard. E's limitations below remain its historical evidence; F is also experimental and supplies no durable/remote delivery or production provider acceptance.

Question: can a connection-owned native snapshot separate HTTP/crypto authentication facts from connection closure and expose the same opaque handle through original/re-fired inbound wrappers and the exact Player, even when public profile-reference tracking fails?

This is a **class-overlay feasibility prototype**, not a supported Velocity API or full upstream source build. `prepare_native_hook.py` downloads six files at the fixed snapshot16 revision, checks their recorded SHA-256 values, retains upstream copyright/license notices in the ignored `build/w08-probe/native-hook-snapshot16/upstream` and generated sources, and compiles only those files plus the three local native templates against the official executable. It packages a separate `velocity-W08-E-THROWAWAY.jar` and observer. The original reference JAR, ordinary plugin build and third-party input JARs remain unchanged. No upstream implementation source is vendored into `src/main`; the generator's literal edits retain the existing verifier and control flow. No commit, branch or upstream submission is created by this experiment.

From the plugin root, use the existing Java25/Python toolchain:

```powershell
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook
```

That one command prepares, compiles and runs the disposable bare proxy, protocol client and loopback session fixture. Other scoped controls:

```powershell
python tools/w08-probe/prepare_native_hook.py --java-home "$env:JAVA_HOME" --verify-rebuild
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --pre-limbo-profile
```

The native snapshot is immutable and connection-owned; `RESULT` and `CLOSED` have separate native sequence numbers. An observer reads the snapshot at PreLogin/Profile/Permissions/Login through an experimental `InboundConnection` default accessor overridden by the three known native implementations. It never correlates by name, IP, UUID value, profile object, token or cookie. Synthetic names are only fixture assertion labels. No business state or authentication policy is implemented here; the base probe refuses every Login before backend entry.

Compiled dependencies missing from the executable JAR (`checker-qual3.53.0`, JetBrains `annotations26.0.2-1`) are SHA-pinned and compile-only. Build output records original/overlay/template/source/class lists and hashes in `manifest.json`, plus the exact edits in `source-overlay.patch`. Overlay metadata and a startup warning explicitly identify W08-E. ZIP timestamps for changed entries are fixed; `--verify-rebuild` recompiles twice to check byte-identical outputs on this local toolchain. This does not establish cross-JDK or full-release reproducibility. Normal plugin JARs are checked for native-prototype exclusion.

## What remains deliberately incomplete

- Event delivery uses Velocity `fireAndForget`; asynchronous notifications may arrive out of log order and **shutdown is not drained**. A final pending accessor snapshot is recorded separately; missing close delivery stays an explicit limitation rather than an invented shutdown/auth result. Native sequence, not log position, orders facts.
- No bounded delivery queue/backpressure, observer loss recovery, complete shutdown classification, process-crash recovery or supported ABI is supplied. The temporary observer has128 retained inbound slots and finite fixture traffic; this is not a production resource-limit contract.
- The prototype labels the native success branch after response decoding/key checks, before mutable profile events. It is not an independent validation of every profile/schema/key/signature edge case and does not fix pre-existing verifier behavior. Secure-profile variants, malformed service200 bodies, native policy denials and physical timeout cases need additional work before a supported hook could be accepted.
- A one-byte shared-secret field is rejected by the packet-length decoder before the auth handler; it has no auth-result fact. A separate full-width invalid RSA field reaches the crypto handler. Do not call both a precise RSA rejection.
- Original evidence is observed, not enforced as a production identity-integrity gate. All fixture logins are refused regardless. Paper waiting, real official clients/service, final-target authorization and registered-player displacement remain outside this experiment.
- Six upstream files are recompiled against the original binary: this is not a complete source rebuild, proof of general binary compatibility or an official artifact. Source pins, experimental guards and metadata identify the exact local question being answered.

The owning bilingual [W08 evidence](../../../../LASLOG/docs/w08-gateway-evidence.md) records results and remaining product/provider gates. `R02`/`R03` window predicates and reopening rules remain undecided; this experiment grants no retry-window, browser-binding or target-admission authority.
