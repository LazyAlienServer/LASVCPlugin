# W08-J THROWAWAY native tracking refusal before PreLogin

Question: can the actual I capacity-refusal callback escape be stopped at the native handler, while preserving existing accepted connections, capacity reuse, native evidence and original Limbo/Rememberme behavior?

## Minimal native fix

`native-admission.patch` applies **on top of the frozen H v3 patch**. It edits two Java files and adds explicit J metadata:

- `W08NativeObservation.login()` now returns `boolean`: false after rejected tracking/close, true only after the first successful native track. A repeated invocation is not re-admitted (the upstream packet state assertion already requires the initial login state).
- `InitialLoginSessionHandler.handle(ServerLoginPacket)` checks that boolean and immediately returns when rejected, **before secure-key validation, PreLogin, profile or authentication work**. Its `return true` means the packet was consumed, not that login/admission succeeded.
- `META-INF/W08-J-THROWAWAY.json` names the experiment and explicitly says required-consumer acknowledgement is absent. J archives use a distinct manifest identity, retaining the inherited G marker for the unchanged baseline features.

The builder verifies/reconstructs H into a new disposable clone, applies this delta using Git's index only there, and builds the whole upstream Java tree. It does not edit H/G source trees, outputs, v3 payload or trust anchors. Existing notices are inherited from H; this delta is not a new complete supply-chain or release bundle.

## Reproduce

From `LASVCPlugin/`, with the reviewed H baseline/bundle and an existing resolved external Gradle cache/JDK25:

```powershell
python tools/w08-probe/prepare_native_admission.py --java-home "$env:JAVA_HOME" --tests
python tools/w08-probe/prepare_native_admission.py --java-home "$env:JAVA_HOME" --verify
python tools/w08-probe/run_native_lifecycle_i.py --java-home "$env:JAVA_HOME" --native-admission-build --expect-prelogin-abort
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --native-source-build --native-admission-build --strict-responses --require-native-shutdown-delivery
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --native-source-build --native-admission-build
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --native-source-build --native-admission-build --pre-limbo-profile
```

The builder uses `--offline --write-locks --rerun-tasks`, the inherited content checker and seven frozen locks. Only archive identity differs in the derived G/H build init; no repository/dependency version changes. It records all13 final source paths,12 retained native resources,492 dependency entries, logs/test skips and exact candidate hashes under `build/w08-probe/native-admission-j/`. Each build uses a new source clone/candidate; `latest.json` points to its immutable timestamped manifest. Review mismatches refuse loading rather than silently accepting or falling back to H.

`review.json` is the separate local J proxy/delta digest anchor. It is not author signing, release identity or provider acceptance. H's verifier still rejects the intentionally changed J proxy. The J loader checks the H seed, delta/init/content hashes, exact J proxy, unchanged observer hash, both markers/manifest identity, inherited public signatures and the internal boolean method. Ordinary plugin artifacts remain separate.

## Actual red → green

- **Red H:** strict `--mode registry --expect-prelogin-abort` report `native-lifecycle-i-0f905171-037c-4db3-976c-6a0ae9ef8837/registry/evidence.json` fails because the129th connection still emits PreLogin. Serial cleanup leaves129/129 events/healthy/zero queue overflow, removing I's earlier cleanup confound.
- **J lifecycle:** parent `native-lifecycle-i-07364dc8-1202-4e37-9898-04768ae68804/`, same strict assertions: throwing modes11 each,late12,registry15 pass. Full registry rejects both online and offline requests before PreLogin, preserves128 held sockets, reuses a slot, then accepts an offline control up to independent target refusal.133/133 completed,trackRejected2,healthy. After timeout, both new modes stop before PreLogin;4 events=1failed+3dropped,trackRejected2,unhealthy retained.
- **J normal:** `run-4fa2080f-53ca-4949-9080-dbe26b184e48/`:39 groups,66/66 normal future completions,shutdown close1,TCP0.
- **J original Limbo/Rememberme:** default `ref-combination-4399adce-de89-4daa-8db2-4788d37ba7df/`, explicit pre-order `ref-combination-a850d967-20aa-4eb8-b913-471cc5ad3e1b/`; each14 clients/30 checks,27/27 normal future completions,TCP0/no proxy errors.
- **J upstream Java:**225 passed,4 Linux-only native skipped,0 failures/errors. Shared libraries remain retained resources, not rebuilt/platform-validated binaries.

Accepted candidate is `candidate-1792912061523026000`; proxy `042eb0f9de886d874fc5452dd3a8dd433b89c667249adaa892c3e957839898ae`, delta `2762db82a4115fa0cdf2d9abfd2095cfe94fa18b0523299b50f4ea7d99652ce7`. Observer remains G/H `19e52d3b...`, inventory `3cdc8836...`. Compared with H, the archive adds only the J marker and changes the manifest plus three class entries emitted from the two edited Java units (including nested `LoginState`); other contents match.

## Remaining explicit gap

Later K evidence implements a [separate declared-local-consumer receipt/barrier](../consumer-k/README.md), including the fixed shared LoginEvent boundary for original Limbo. J's artifact and results below remain the no-consumer-ACK baseline; K does not turn a local declaration into a remote/business receipt.

**J does not fix required-consumer failure acknowledgement.** Both throwing controls deliberately still demonstrate Velocity swallowing/logging handler failures while its event future completes normally:4`delivered`,healthy,registration followed by independent target denial. The counter means normal broadcast-future completion, not every consumer's success or business acceptance. Late effects also remain possible; J prevents new native admission after the latch, not rollback/cancellation of old callbacks.

Only the tested native track-refusal seam is repaired. Exhaustive offline/crypto/timeout/shutdown races, mandatory-consumer ownership/explicit ACK, remote/durable/crash behavior, valid accounts/native-platform/Paper/client/full plugin compatibility, source distribution/licensing and stable upstream SPI remain open. No production/SSO, routing/window R02/R03, gameplay service or domain capability is enabled. Bilingual [W08 §15](../../../../../LASLOG/docs/w08-gateway-evidence.md#15-w08-j--stop-rejected-native-tracking-before-prelogin) owns the dated evidence and remaining gates.
