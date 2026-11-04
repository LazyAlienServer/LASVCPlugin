# W08-L THROWAWAY HTTP native-fact bridge

Question: when K's real native consumer calls an HTTP recorder, can an exact acknowledged write be distinguished from commit-with-lost-response, late acknowledgement and an authenticated historical receipt read, without reviving old native authority?

From `LASVCPlugin/`, with the verified K artifact and Java25:

```powershell
python tools/w08-probe/run_native_fact_bridge.py --java-home "$env:JAVA_HOME"
```

`--mode` selects one of ten controls. The runner compiles this **separate bridge fixture**, loads it alone on K's exact proxy, starts a loopback Python collector with a new scratch SQLite/WAL database, and creates ephemeral per-run fixture credentials in child-process environments. All files stay under `build/w08-probe/native-fact-bridge-l-*/`. No normal plugin/backend/SSO configuration or production endpoint is changed.

## Inputs and protocol

- Reused K proxy `3a54a8d271d9de2ca9b7b5b32e8970e5908a88cf2fee1aa2cae9d46cf8db132a`, unchanged.
- `W08FactBridge.java`: generated bridge plugin ID `las-w08-fact-bridge-l`; configured as K's required owner.
- `native_fact_collector.py`: fixture-only `/__w08_l/native-streams`, `.../{id}/facts` and `/__w08_l/receipts/{operationId}`. No `/api/v1` route.
- `nativeStreamId` is a collector-issued **observation association**, never a LASLOG login attempt/connection/session or gameplay permit. Producer instance and native handle are distinct and fresh.
- A fact ACK binds protocol,operation ID/type,producer,handle,stream ID,sequence/kind and SHA-256 of the exact serialized bytes. The bridge supplies K's matching local receipt only after registration and exact fact response validation. No application POST retries or redirect following are enabled.
- Reconciliation is explicitly signalled,GET-only and diagnostic. It never completes/replaces a POST future or resets native health. A later valid POST response also cannot reopen a timed-out native stage.

## Accepted evidence

Final aggregate: `native-fact-bridge-l-9edcb40f-7fcf-4dfc-b8ad-aa1833771c09/evidence.json`: **10 modes/96 boundary assertions**. Initial smaller controls remain under `...-ce37f19e-7f85-4811-b0fb-597d7bab857e/`; final protocol assertions additionally cover sequence/terminal/cross-handle/concurrent replay and exact per-operation request counts.

| Mode | Observed result |
| --- | --- |
| `normal` |One stream,three operations (register+RESULT+CLOSED),two facts,terminal;K2 receipts/completions;native registers then independent target refusal |
| `protocol-controls` |Same original proxy control plus a separate raw-protocol stream;stable exact receipt replay,409 same-key conflict,concurrent same-key commit once,sequence gap/cross-handle/evidence rewrite refusal,terminal monotonicity,401/403/current revocation checked before replay/read |
| `fact-commit-drop` |Fact transaction committed,connection dropped before response;K0 receipts/failed login;collector restart retains one fact;read sees history,not native success |
| `register-commit-drop` |Stream registration committed,reply lost;no local stream registration success/fact submission;collector restart preserves stream;read cannot revive it |
| `late` |Native processing deadline expires before collector's exact valid fact ACK;bridge later observes ACK but K remains failed/unhealthy;no target |
| `invalid-ack`,`oversized` |Collector committed one fact,but wrong digest or >64KiB response refuses local success;diagnostic read may find the record |
| `redirect` |No redirect-following:trap TCP0,no fact commit;receipt read404 is only NOT_OBSERVED,not proof of no future/old commit |
| `auth-denied` |Fixture principal revoked after stream registration;fact POST and receipt reads refused;no fact or native success |
| `proxy-restart` |Graceful restart,same login name:new producer/native handle/collector stream;two terminal streams/four facts,total6 operations |

All ten modes end their proxy/collector processes, native queue/invocation and tracked connections. Forbidden backend and redirect-trap TCP counts remain zero. Non-normal native failures count4 facts produced=1 failed/unconfirmed+3 dropped,0 required receipts,trackRejected2; GET reconciliation and late HTTP cannot clear that latch. Per-operation server logs observe no automatic POST duplication outside the deliberately replayed protocol control. This is not a guarantee about all transport/server combinations.

## Important loss boundary

In failure cases the collector can retain RESULT **without CLOSED**, while the real proxy connection is already ended. K faults and can drop later closure facts. A nonterminal collector stream is therefore **not a live connection**, and a historical receipt gives no current authority. The Java bridge inventory is bounded/in-memory (128 streams/512 operations),not a durable outbox; crash can lose unsent records. Graceful proxy restart does not prove client crash recovery. SQLite process-restart persistence is not PostgreSQL production,restore/power-loss/latestness or full retention evidence.

Credentials require a fixture prefix and a hardcoded loopback-only namespace guard. They are not a selected production credential system; TLS,rotation,scopes,authorization-to-commit races and real LASLOG service identity remain unresolved. Body bounds/no redirects and exact receipt checks are real fixture code,not release acceptance. Collector request JSON rejects duplicate fields; comprehensive response schema/duplicate-field validation and production request admission/load bounds remain open.

The [bilingual adapter proposal](../../../../../LASLOG/docs/minecraft-native-fact-delivery-proposal.md) defines the candidate layering and uncertainty semantics. [W08 §17](../../../../../LASLOG/docs/w08-gateway-evidence.md#17-w08-l--http-fact-bridge-commit-ambiguity-and-read-only-reconciliation) owns hashes/reports. No API/schema/permission/window/provider decision is promoted; main LASVCPlugin remains the legacy boolean transfer listener. Next work is the durable client submission/recovery owner and reviewed mapping/service-authentication gates before real LASLOG connection/binding/admission integration.
