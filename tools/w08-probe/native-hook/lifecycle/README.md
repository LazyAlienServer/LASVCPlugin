# W08-F THROWAWAY bounded lifecycle / registration experiment

Question: can E's missing early-connection shutdown close be delivered within a finite local bound, can stalled/overflowing observers be counted honestly without blocking native I/O, and can final identity changes be refused at native registration after all Login handlers finish?

This is a separate **seven-source-file snapshot16 class overlay**, not a supported provider or full upstream build. It retains E's native result/accessor vocabulary and adds a connection registry, one bounded delivery worker, shutdown drain and a final `VelocityServer.registerConnection` guard. Source notices, fixed source/dependency hashes, patches and generated class lists remain under ignored `build/w08-probe/native-lifecycle-snapshot16/`. The experimental proxy is `velocity-W08-F-THROWAWAY.jar`. Ordinary plugin code, dependencies, reference inputs and production directories are unchanged.

From `LASVCPlugin/`, with Java25 selected:

```powershell
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --require-native-shutdown-delivery
```

Additional actual-runtime controls:

```powershell
python tools/w08-probe/run.py --java-home "$env:JAVA_HOME" --velocity-reference 4.1.0-SNAPSHOT-16 --correlation --early-outcomes --native-hook --native-lifecycle --require-native-shutdown-delivery --observer-mode slow
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle
python tools/w08-probe/run_ref_combination.py --java-home "$env:JAVA_HOME" --correlation --native-hook --native-lifecycle --pre-limbo-profile
python tools/w08-probe/run_native_failure.py --java-home "$env:JAVA_HOME" --mode timeout
python tools/w08-probe/run_native_failure.py --java-home "$env:JAVA_HOME" --mode overflow
python tools/w08-probe/prepare_native_hook.py --java-home "$env:JAVA_HOME" --lifecycle --verify-rebuild
```

## Meaning of the evidence

- **W08-I clarification:** the [actual exception/late/registry probes](../lifecycle-i/README.md) show that synchronous and asynchronous handler exceptions are logged/swallowed by Velocity while the aggregate event future completes normally. The frozen `delivered` counter therefore means event-future completion, **not all handlers succeeded**; these exceptions alone do not trip F's health latch. Track-capacity refusal can still dispatch PreLogin after requesting socket close. I records these as uncorrected provider gaps; earlier F/G/H counts retain their original scope.

- The worker retains one in-flight event plus at most64 queued events (fixture-supported range1–256); it waits at most1000ms for a normal Velocity event future. No wait for consumer completion runs on a connection event loop. Native state changes require the owner event loop. At most128 login connections are tracked for shutdown; unknown pre-login connections are not covered by that registry.
- Shutdown stops accepting tracks/registration, requests real channel closure on the owning loops, waits for `channelInactive` to record closure, then drains the worker under one3s budget before `ProxyShutdownEvent`. Existing successful auth evidence is not changed by closure. This is bounded local event processing, not crash-safe, remote or durable delivery.
- Queue overflow or event-future failure/timeout latches unhealthy. Unsent events are counted dropped; the in-flight event is counted failed/unconfirmed and **may have partially executed**. No automatic replay. The same latch is serialized with native registration, and later login tracking is refused. Existing registered sessions are not proactively mass-disconnected by observer failure.
- The final guard executes in `registerConnection`, after native Login event completion; it compares original native UUID/exact name/mode with the actual Player and requires live accepted native evidence and a healthy accepting delivery layer. It is not a late Login listener. No waiting-listener priority can override it in the tested path.
- Adversarial fixture handlers replace offline UUID, exact name or online UUID at the lowest profile priority, then deliberately override the base probe's normal Login refusal. Those mutations must fail native registration with `IDENTITY_MISMATCH` and never reach target selection. A same-field profile clone is a positive control: it registers, then a separate target fixture refuses it. A real TCP listener counts zero backend connections. This proves the guard rather than relying on the base probe's unconditional refusal. The target refusal remains a local fixture, not LASLOG admission.
- On actual LimboAPI013034d/Rememberme originals, fourteen connections/thirty checks cover the same identity controls plus C/E continuity. Limbo's early login-success/virtual environment is already active before this final registration guard; the result does **not** prove mismatches are refused before virtual waiting presentation.

## Limits

All numeric bounds above are prototype controls, not accepted production settings. An event future completing means Velocity finished/resumed the event chain, possibly after logging handler exceptions; it does not prove successful handler processing or an external commit. Timeout does not cancel or preempt arbitrary observer code; one already-dispatched callback can remain pending or execute later. This prototype counts uncertainty and refuses further registration after its detected timeout/queue failure, without guaranteeing consumer rollback, replay or full executor-level isolation. A slow-but-completing100ms observer and a never-completing observer are separate cases.

This does not repair invalid native200 profiles, validate expected routing UUID against a real service, test every secure-profile/mode mutation, supply service credentials, enforce all post-registration identity mutations or target transfers, support other proxy versions/Paper, or provide a complete-source build. Guard refusals currently reuse the upstream duplicate-login disconnect message; a supported adapter needs a reviewed identity-integrity/unavailable message. Queue-stall deadlines, crash/restart reconciliation, exported event idempotency and registered-player collision/revocation policy remain open. `R02`/`R03` retry-window policy is unchanged.

The registration guard checks native evidence and the current delivery-health latch; it does **not** wait for that connection's result event to finish processing before registration. The successful-auth fact can still be queued when native registration succeeds. A future owning contract must decide whether any external registration/admission requires its own acknowledged evidence barrier; no remote business authority is inferred here.

For exact report paths, hashes and retained red/intermediate runs see [W08 §11](../../../../../LASLOG/docs/w08-gateway-evidence.md#11-w08-f--bounded-local-delivery-and-native-registration-integrity).
