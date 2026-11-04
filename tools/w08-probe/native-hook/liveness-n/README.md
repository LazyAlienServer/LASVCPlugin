# W08-N THROWAWAY recent-observation / producer-generation fence

Question: can recent observation evidence be kept separate from immutable fact history and fenced against expired,retired or collector-restart messages,without treating evidence loss as physical disconnect or gameplay authority?

From `LASVCPlugin/`,with verified K/L inputs and Java25:

```powershell
python tools/w08-probe/run_native_liveness.py --java-home "$env:JAVA_HOME"
```

`--mode <name>` runs one of ten modes. `native_liveness_collector.py` imports the unchanged L fact handler and adds isolated `/__w08_n` generation/observation/evidence routes with separate SQLite tables. The runner derives a second fixture bridge from checked L anchors and loads it on unchanged K. It samples the **exact ConnectedPlayer/MinecraftConnection channel on its owner event loop**,holds Login without blocking,then posts a recent observation. It does not infer a connection from name/IP/UUID equality.

## Experimental state model

- A fixture gateway principal selects a fresh producer with expected-generation CAS. One contender wins;another using the same expected value conflicts. An old exact activation receipt remains historical (`currentlySelected:false`),not an instruction to reselect it;retired producer IDs cannot be reused under a new operation. Different fixture principals have independent generations.
- Observation key is current principal+producer+generation+native stream/handle plus its own monotonic observation sequence. Receipt replay returns the **original deadline**,not a new lease. Changed-key content conflicts and sequence gaps are refused.
- `RECENTLY_OBSERVED` means only that the gateway recently reported its exact channel active. Every response explicitly says `currentPhysicalLivenessProven:false`. There is always a sampling/network race;this is not authentication,binding,whitelist or target authorization.
- Expired observation,local inactive report,native CLOSED,producer retirement and collector boot loss are not renewable through old receipt replay or new observation operations. New in-order samples may renew only the still-valid current observation.
- Native immutable RESULT/CLOSED history remains separate. Reading/replaying L history never extends the observation deadline. Old historical facts may still be recorded after generation replacement;they do not acquire new live evidence. A collector restart preserves generations/history but marks its previous monotonic-clock leases unknown rather than carrying a deadline across boot.
- Parameters are fixture-only:1500ms evidence lease,100ms sampling,500ms HTTP and30s read timeout for held synthetic connections. Pausing observations does not kick a native connection. New-generation selection retires evidence only,not existing-player physical sessions. No production renewal/re-establishment/takeover policy is accepted.

## Accepted evidence

Final `native-liveness-n-81c02025-0889-4060-b671-f2fcbb676204/evidence.json`: **10 modes/63 assertions**.

| Mode | Actual boundary |
| --- | --- |
| `normal-close` |Actual client close emits native CLOSED,which dominates prior recent evidence;old observation replay cannot renew |
| `history-only` |Historical RESULT reads/replays keep the old observation deadline exactly |
| `renewal-controls` |Exact observation replay does not extend;changed-body conflict/gap rejected;next sequence renews;inactive report cannot reopen |
| `expiry` |Paused evidence expires;old/new operations cannot revive it;owner-loop probe still sees the actual local channel active |
| `proxy-crash` |Real forced proxy kill produces no fabricated CLOSED;history remains RESULT-only,observation expires |
| `replacement` |Second real proxy selects generation2;old lease retires,new same-name connection has a different handle/stream and recent evidence |
| `inflight-fence` |Old observation enters server gate before generation check;new proxy selects generation2;released old request is refused409 server-side despite its HTTP client already timing out |
| `collector-restart` |Real collector restart keeps generation/facts but invalidates old boot evidence;local channel stays active,old/new renewals refused |
| `activation-race` |Two concurrent activations yield201+409;historical activation replay cannot reselect retired producer;other principal independent |
| `revocation` |Current revocation/cross-principal checks precede observation replay/read;no unauthorized lease change |

Every mode ends its own proxies/collector,zero forbidden backend/redirect TCP,no held Login reaches target,no proxy errors. `activation-race` is a direct protocol/DB concurrency control with no game client. `replacement`/`inflight-fence` deliberately use two live proxy processes with the same fixture principal;they are not accepted production active-active behavior.

Final hashes:

- K proxy unchanged `3a54a8d271d9de2ca9b7b5b32e8970e5908a88cf2fee1aa2cae9d46cf8db132a`.
- N bridge `f7d52440a7c7fc43293d5450a375e0abd5ad305fb8aad94b44fc02275e3efe8a`.
- Derived source `9e397cf1843a71fcd10eb13e0233d2a4e652be7fb5b6968cbbba273bf351b58e`.
- Collector `733d8a4820508d4b74fdbd289a32d89ca5a3a23a57b973e63440bbe674f6c42f`.
- Runner `228d77023ab3c6e5627f5f1835ed2b53ca5fb59c4d7a58d7b540cc6cab1303bf`.

The shared L Proxy wrapper now accepts an optional held-socket read timeout;its default remains5000ms. Focused L normal (`native-fact-bridge-l-0bc67903...`,8 checks) and M normal (`native-journal-m-0c90e761...`,7 checks) regressions pass after this reversible helper change;prior full K/L/M counts are not rerun N results.

## Retained red interpretation and remaining gates

Initial `native-liveness-n-5a06a566.../inflight-fence` failed because the assertion demanded client409 after a500ms HTTP deadline while a second JVM took longer to start. Actual client status was0/unconfirmed. The final control keeps that timeout and inspects the exact operation's collector request row:it must be refused409 after generation2,with the old observation sequence/deadline unchanged. Earlier narrower9-mode pass remains `...fb16dc35...`;final adds renewal/inactive and owner-loop-after-expiry controls. No timeout was increased to hide the fault.

N is not production lease admission. SQLite/fixture credentials/CAS shape and terminal-on-expiry rules are illustrative. No TLS/service provisioning/rotation,real PostgreSQL race/restore latestness,production journal integration,heartbeat load budgets,native pre-consumer fact capture or physical transfer commit fence is supplied. A valid receipt may arrive late;the bridge stops that observation stream rather than silently retrying or extending deadline. Native missing CLOSED remains unknown,not synthesized. Next work is the owning capture/liveness/re-establishment contract and real attempt/connection/service gates;R02/R03 and production takeover/disconnect choices remain independent.

See bilingual [W08 §19](../../../../../LASLOG/docs/w08-gateway-evidence.md#19-w08-n--recent-observation-leases-and-producer-generation-fencing) and [delivery proposal](../../../../../LASLOG/docs/minecraft-native-fact-delivery-proposal.md).
