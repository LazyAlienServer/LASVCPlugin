# W08-K THROWAWAY required local consumer and native result barrier

K answers I/J's actual failure: a broadcast future can complete normally after listener errors, so it cannot prove that a required consumer accepted a native fact. This experiment introduces a **separate, explicit local consumer contract** and waits for the exact result receipt before native registration. It does not implement LASLOG service registration, persistence or remote/business acknowledgement.

## Contract under experiment

- `ProxyServer.registerW08RequiredConsumer(owner, consumer)` requires a loaded plugin instance whose ID equals the configured experimental `las.w08.consumer.owner` (default `las-w08-native-observer`). Exactly one registration is accepted; the first native login attempt seals registration. Unknown owner instances, wrong IDs, duplicates and replacement after sealing are refused. This is trusted plugin composition, **not a plugin sandbox, service credential or human permission**.
- `W08RequiredConsumer.accept(event)` returns `CompletionStage<W08NativeReceipt>`. A receipt must exactly match the event's native handle, sequence and RESULT/CLOSED kind. Nulls, synchronous throws, exceptional completion, wrong or another connection's receipt fail the required path. A matching value is the configured consumer's declared local success, not proof of an external commit.
- One dedicated invocation thread with one bounded handoff slot isolates even a blocking `accept()` invocation from native I/O and the delivery worker. One delivery worker/one in-flight envelope plus the existing bounded event queue remain. Invocation, receipt wait and broadcast completion share one per-event processing deadline; queued waiting time is separately bounded by queue capacity, not by a claimed end-to-end business deadline.
- `requiredAcknowledged` counts validated local receipts. `broadcastCompleted` counts normal event-chain future completion, possibly after swallowed optional-listener exceptions. K's `delivered` requires both. Broadcast stalls still conservatively fail the bounded delivery pipeline; an optional throw does not impersonate required-consumer failure.
- The native result confirmation is connection-owned and exposed internally as a read-only completion stage. The **public LoginEvent future return boundary** waits asynchronously for that confirmation on the native event loop; the final registration guard independently checks receipt, identity, liveness and health under the existing commit lock. Profile/Login listeners and Limbo virtual presentation can already have run: this is a formal-registration barrier, not a pre-presentation or business-admission guarantee.
- Timeout/failure latches unhealthy, completes queued confirmations exceptionally and refuses later online/offline work before PreLogin through J's early abort. Late consumer work can still have effects; it cannot clear the latch or revive a closed connection. There is no automatic replay, replacement or fault reset.

## One-command boundary matrix

With the reviewed H/J inputs and the K build/profile available, from `LASVCPlugin/`:

```powershell
python tools/w08-probe/run_native_consumer.py --java-home "$env:JAVA_HOME"
```

The current command includes19 modes; `--mode <name>` selects one. Accepted evidence is an18-mode aggregate at `native-consumer-k-run-abc1adc6-71ff-4379-91fe-fa3a56c4c690/evidence.json` plus the subsequently added overflow control at `native-consumer-k-run-13474f53-3160-4443-b2ce-a9c3ff4ec822/overflow/evidence.json`.

| Modes | Actual boundary |
| --- | --- |
| `normal`, `ack-gate` |2/2 local receipts/completions; allowed Login waits without registration until explicit receipt release |
| `throw`, `failed`, `null`, `wrong` |4 produced=0 completed+1 failed/unconfirmed+3 dropped; failure latch and new online/offline refusal; wrong sequence refused |
| `replay` |Another connection's old RESULT receipt refused; first2 facts remain completed, then1 failed+3 dropped |
| `late`, `blocking` |Late receipt/effect or blocking invocation return only after failure; no recovery/admission;0 accepted receipts |
| `hung` |One invocation deliberately ignores interruption forever; native waits/registration stop, shutdown reports **drained=false/consumerExecutorTerminated=false/active1** honestly and the disposable proxy exits in about3.37s |
| `close` |Close before receipt cannot revive that connection; its immutable facts may still be consumed, and a separate connection works;4/4 receipts |
| `ownership`, `missing`, `owner-mismatch` |Unknown/duplicate/sealed registration rejected; absent/wrong owner refuses native work before PreLogin, without a fabricated auth result |
| `optional-throw`, `optional-stall` |A logged broadcast error is distinct from required success; a stalled broadcast fails the bounded pipeline despite one valid local receipt |
| `shutdown`, `registry` |Pending native close acknowledged as PENDING/PROXY_SHUTDOWN;128 existing waits survive two refused modes and capacity recovers,133/133 receipts/completions |
| `overflow` |Capacity2,one held receipt plus burst:15 produced=1 valid in-flight completion+14 dropped,overflow1; queued waiters fail, health outranks the valid in-flight receipt |

Every mode keeps forbidden backend TCP0 and ends native pending/tracked work at zero. `hung` is deliberately **not fully drained**: the native dispatcher does not falsely claim it can cancel arbitrary consumer code. Passing this case asserts honest bounded failure, not successful cancellation or rollback. All other modes terminate the consumer executor. File gates are disposable local controls, not remote evidence; bodies/credentials are not retained. Failed/dropped/unconfirmed facts remain distinct.

## Actual Limbo red → shared-boundary fix

Initial candidate `candidate-1792915345003759800` (`1d24d497...`) waited only inside `AuthSessionHandler`. The18 native-consumer modes and39 bare groups passed, but both original Limbo orderings failed their same-identity target/identity guard controls (`ref-combination-9dbfeeff...`, `ref-combination-ca3f4bdf...`): `RESULT_RECEIPT_MISSING` even though all27 facts eventually completed normally.

The supplied original JAR bytecode and pinned LimboAPI013034d `LoginTasksQueue.initialize` show its own LoginEvent→`registerConnection` path. It bypasses the native Auth handler. The final candidate moves the wait to the shared `VelocityEventManager.fire(LoginEvent)` completion boundary, retaining the ordinary chain behavior for other events and the final guard. The original private five-argument fire method/continuation fields used by Limbo remain; no Limbo JAR patch, added reflection or weakened receipt/identity check is used. This fixes both orderings without timing increases.

Final source root `native-review-rebuild-1792916081588303100` / candidate `native-consumer-k/candidate-1792916081431657500`:

- Proxy `3a54a8d271d9de2ca9b7b5b32e8970e5908a88cf2fee1aa2cae9d46cf8db132a`.
- Regression observer `a718c75b40bcbdd2c9a4b04a83253337c9d779745a952f3aae4e4ff83bd9896b` registers the required consumer explicitly.
- K delta `a6d1e850ba6a00a1e437e4a57e176fc95c6aee4d7ac845a06be0e53d13a2cbf3` on J; cumulative18 source paths,492 unchanged dependency entries/seven locks/12 retained native resources.
- Normal39: `run-832d4627-fb9c-4f96-9e5a-e532d5d1713c`,66 receipts/66 completions/shutdown close1/TCP0.
- Original LimboAPI/Rememberme default `ref-combination-519a8a3d-f97c-4a56-9347-aadff98fae67`, pre-order `ref-combination-468e41b6-78d1-4206-8bd6-3154ec9d0c58`: each14 clients/30 checks,27 receipts/27 completions/no proxy errors/TCP0.
- Final build actually reruns upstream Java225 passed/4 Linux-only skipped/0 failures/errors. Native shared libraries are not rebuilt or validated on Linux.

## Build, review and isolation

```powershell
python tools/w08-probe/prepare_native_consumer.py --java-home "$env:JAVA_HOME" --tests
python tools/w08-probe/prepare_native_consumer.py --java-home "$env:JAVA_HOME" --verify
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --native-source-build --native-consumer-build --strict-responses --require-native-shutdown-delivery
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --native-source-build --native-consumer-build
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --native-source-build --native-consumer-build --pre-limbo-profile
```

The builder reconstructs frozen H, applies J and the separately generated K delta in a **new disposable clone**, preserves notices, stages only that clone's explicit source paths, and compiles full upstream Java with offline/content checks. H/J outputs/profiles and the normal plugin remain separate. `review.json` v2 pins exact K proxy/observer/delta; `initial-auth-only-review.json` retains the rejected first-candidate digests. Local anchors are not author signing, release provisioning, full build-supply-chain archiving or a stable upstream SPI. The build uses external JDK/cache settings, not persisted workstation defaults.

K supplies a tested **declared local receipt** contract and formal-registration barrier. It does not prove consumer honesty, durable/remote commit, crash recovery/idempotent exported facts, real LASLOG-issued connection/credential/binding/admission or full client/Paper/plugin compatibility. A consumer must not wait for the native registration it is gating. Numeric bounds, the single-owner/fault policy and owner configuration remain experimental settings, not accepted product defaults. R02/R03 and W09 activation still require their separate gates. See bilingual [W08 §16](../../../../../LASLOG/docs/w08-gateway-evidence.md#16-w08-k--required-local-consumer-receipts-and-shared-login-barrier).
