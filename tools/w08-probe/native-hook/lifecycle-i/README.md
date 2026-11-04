# W08-I THROWAWAY actual lifecycle boundary probes

Question: on H's exact reconstructed proxy, does event-future completion detect observer exceptions, can a timed-out dispatched callback still produce effects, and what happens at the128-connection native tracking limit?

From `LASVCPlugin/`, with the reviewed H v3 bundle/anchor/reconstruction already available and a Java25 JDK:

```powershell
python tools/w08-probe/run_native_lifecycle_i.py --java-home "$env:JAVA_HOME"
```

`--mode throw-sync|throw-async|late|registry` runs one control. The runner verifies H through `load_review`, compiles only this separate fixture against the accepted proxy, and starts one loopback proxy at a time with **only** `las-w08-lifecycle-i` installed. It does not run the H observer or base public probe, so their denials/capacity cannot mask these controls. Native source, H v3 payload/anchor and ordinary plugin artifacts are not rewritten.

## Observed verdict, not provider acceptance

Accepted reports are under `build/w08-probe/native-lifecycle-i-6cf23ce8-8a27-40c3-8cd3-0f307b737352/`:

| Mode | Checks | Native shutdown summary / actual boundary |
| --- | --- | --- |
| `throw-sync` |11|4 produced/4`delivered`,0 failed/dropped,healthy; one expected handler error, later listener still runs and both offline controls register before independent target refusal |
| `throw-async` |11|Same, using an exceptional continuation rather than a synchronous throw |
| `late` |12|3 produced/0`delivered`/1 failed/2 dropped; explicit file release after native200ms timeout still produces one callback effect and resumes the event tail, but unhealthy remains and native registration/new tracking stay refused |
| `registry` |15|128 distinct held online sockets;129th physically closes but still emits PreLogin; existing128 remain open, one freed slot is reused, then an offline registration control reaches independent target refusal;132/132 completed,trackRejected1,peakTracked128,no queue failure |

Every mode drains with zero pending/tracked work and forbidden backend TCP0. `passed` means the observations/accounting match the boundary assertions, **not** that the observer-failure/PreLogin gaps are repaired. Each report says `supportedProviderReady: false` and names the relevant known gap. `delivered` is the frozen native counter name: it counts normal `EventManager.fire` future completion, not successful processing by every handler, durable receipt, business acknowledgement or target authority.

Fixed snapshot16 `VelocityEventManager` catches synchronous handler failures; continuation failures are also logged and resume the chain. Both paths ultimately complete the aggregate future normally. The native worker therefore cannot detect these exceptions through `.get()` alone. The fixture explicitly proves this with one expected logged error per throwing mode and a lower-priority tail listener. Calling this "all handlers succeeded" would be wrong.

The late callback and Login handlers use disposable local file gates. The runner releases the callback **only after** it observes native timeout, waits for its actual effect/tail, then releases Login. There is no sleep-based guess that cancellation occurred. No callback is replayed; late completion does not reset the native health latch. These are local controlled effects, not a remote write or crash/restart proof.

At the registry bound, `W08NativeObservation.login()` requests close when tracking fails but returns `void`; `InitialLoginSessionHandler.handle` still dispatches PreLogin before later liveness checks. The refused online socket closes and never reaches Login, but PreLogin presence/snapshot cannot prove successful native tracking. This is an actual uncorrected callback-admission gap, not authorization of an extra tracked connection. The probe does not prove every rejected offline/crypto race is safe.

## Retained red case and isolation

Initial `native-lifecycle-i-79434631-d1cf-4073-9f34-a347ed7e590a/registry/evidence.json` failed the intended "no PreLogin after capacity refusal" assertion. Its error cleanup then closed128 sockets in a burst and overflowed the64-event queue; that cleanup summary must not be attributed to capacity refusal alone. The final probe records the PreLogin escape explicitly as a known gap and serializes held-socket closes through observed CLOSED-tail barriers to isolate registry capacity from queue pressure. It changes no production queue/timeout/retry default.

All numeric settings are disposable controls: callback200ms,queue64,registry128 and30s read timeout while holding synthetic encryption waits. Clients do not send encryption responses or official credentials. Raw encryption-request bodies are discarded, not retained. Java API use is public/experimental, without reflection. Logs/compiled fixture/control files exist only in generated directories; the runner stops its own proxy and closes its own sockets/listener.

Next technical work must make required consumer success/failure explicit rather than infer it from the EventManager future, and stop rejected native admission before public PreLogin dispatch. The required-consumer/ack ownership contract still needs a narrow review; arbitrary observer code cannot be rolled back/preempted by a timeout. Stable ABI, platform/native builds, valid accounts, durable/crash/business acknowledgement, service registration and product R02/R03/provider gates remain open. See bilingual [W08 §14](../../../../../LASLOG/docs/w08-gateway-evidence.md#14-w08-i--observer-exceptions-late-effects-and-native-registry-capacity).

## W08-J strict early-abort regression

The [separate J source delta/build](../admission-j/README.md) repairs the native track-refusal callback escape without altering H v3. `--expect-prelogin-abort` changes the capacity expectation to online **and** offline refusal before PreLogin; it is intentionally red on H. `--native-admission-build --expect-prelogin-abort` loads the separately reviewed J artifact and passes this stricter control. Fault-latched refusal likewise checks both modes. The fixture tail now records `closeCause`; failed registry cleanup is serialized to preserve the red case without queue-pressure confounding. J reports remain under the lifecycle runner's existing I-named directory/schema; actual runtime hash, J provenance and `expectNativePreLoginAbort` distinguish them. I's original reports/hashes above retain their dated meanings. Required-consumer exception handling and late effects remain known gaps on J.
