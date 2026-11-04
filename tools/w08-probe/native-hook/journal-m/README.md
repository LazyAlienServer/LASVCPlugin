# W08-M THROWAWAY forced journal / historical recovery

Question: can an adapter preserve exact operation identity/bytes across a real proxy-process kill, then read or explicitly resubmit historical work without restoring native authority or inventing a missing CLOSED?

From `LASVCPlugin/`, with the reviewed K artifact, L tools and Java25:

```powershell
python tools/w08-probe/run_native_journal.py --java-home "$env:JAVA_HOME"
```

The one command runs11 modes. `--mode <name>` selects one. Everything is under a new ignored `build/w08-probe/native-journal-m-*/` directory. The runner derives a separate bridge from the fixed L source using checked single-occurrence anchors, compiles it with `W08Journal.java`/`W08JournalRecovery.java`, and reuses **unchanged K and the L collector**. Plugin ID remains the fixture owner `las-w08-fact-bridge-l`, but metadata main/version and artifact hash identify M. No normal plugin, upstream proxy source, real endpoint or production configuration is edited.

## Journal and recovery semantics under experiment

- A new proxy generation gets a new journal. HEADER binds schema,collector URI,producer ID and a fixture-credential fingerprint. This is an endpoint/fixture-owner mismatch guard, not production key rotation or tamper-proof authentication.
- Each CAPTURE persists the immutable native event before stream registration. OPERATION persists the exact key,type,path,body and SHA-256 before mutation I/O. SENT and accepted/unconfirmed states are separately appended. Receipt success is journaled before the callback supplies K's local confirmation.
- Frames contain length,sequence,record JSON and a chained SHA-256. The exclusive file lock prevents a live writer and recovery process sharing the journal. Each append calls `FileChannel.force(true)`; limits are4MiB total/64KiB per frame and512 operations. These are scratch experiment controls,not accepted storage/retention defaults.
- A complete-frame hash error refuses recovery. An incomplete last frame refuses by default; an **explicit prefix-only repair** can discard the incomplete tail,force the verified prefix and report the discarded count. The two-byte torn-tail control does not prove every torn-write pattern or filesystem/power-loss guarantee.
- Recovery runs in a separate JVM,never inside the new proxy and never attaches to a native future. It reads original operation receipts first. The default sends no mutations. An explicit resubmit flag may,after an authorized404 read,send only the original path,key and exact serialized body. Idempotency makes this historical recovery,not a new login/session. A later recovery finds the record and does not mint another operation.
- Already captured facts without a prepared operation stay capture-only. Missing CLOSED is not fabricated; a CLOSED can be resubmitted only if it was actually captured **and** its original operation was prepared. K can drop closure before calling the consumer,so this consumer-side journal cannot repair every lost close.

## Accepted11-mode evidence

Final parent `native-journal-m-42b95307-e464-4c49-b9ad-a789f1b7e4f6/` has **11 modes/103 assertions**. Five gates force-kill the actual child proxy tree with no shutdown hook. Each first proves a live recovery JVM cannot take the writer lock. The collector is stopped/restarted before all post-proxy recovery checks.

| Mode | Actual result |
| --- | --- |
| `normal` |CAPTURE+OPERATION/state journal,normal RESULT+CLOSED→3 collector operations/2 facts/terminal;read-only recovery preserves state |
| `capture-before-registration` |Kill after forced CAPTURE;recovery sees1 captured fact but0 prepared operations,collector stays empty |
| `register-before-send` |Kill after forced REGISTER operation/SENT before HTTP;default read does not mutate,explicit exact recovery creates only that stream,repeat recovery does not duplicate |
| `fact-before-send` |REGISTER already committed,RESULT operation forced but unsent;explicit original-operation recovery records exactly1 fact,not a native receipt or CLOSED |
| `fact-after-response` |Exact response validated but accepted state not yet journaled;kill and new JVM observe historical commit,without resubmission/native restoration |
| `fact-commit-drop`,`register-commit-drop` |Committed response loss stays uncertain locally;new JVM finds the exact historical operation after collector restart,no new effect/native success |
| `revoked-recovery` |Current fixture revocation blocks receipt reads and explicit resubmit;having a journal does not bypass caller authorization |
| `journal-failure` |1000-byte test limit permits CAPTURE but not a prepared mutation;native failure/new-work refusal,zero collector operations/network writes |
| `journal-integrity` |Complete-frame corruption rejected,partial tail rejected without explicit repair;repair discards exactly2 bytes;wrong credential or collector endpoint rejected before network |
| `observed-close` |Real CLOSED already captured/prepared before kill;collector initially only RESULT,explicit exact recovery submits the recorded CLOSED once and makes stream terminal |

Every scenario has zero forbidden backend/redirect TCP and all own processes exit. Crash scenarios are intentionally not "clean native shutdown" evidence. No recovery reports native authority restored. Where no CLOSED was captured,collector streams remain nonterminal despite dead native connections: the unresolved liveness/loss boundary stays explicit.

Final inputs:

- Proxy K: `3a54a8d271d9de2ca9b7b5b32e8970e5908a88cf2fee1aa2cae9d46cf8db132a`.
- M bridge: `09f631bdd54fe6f2e5225ba24ca6b785b6ed015281dc4cf254c8bdca684f5401`.
- Derived bridge source: `94f7c7de26e9f74e9023128747deb9c3adfc7e4569ea6fe29910e38507a9436b`.
- Journal source: `636ecfb52fb226ebc775121071c9254c76b2e9abc085b9c20ce39451fe877316`.
- Recovery source: `da3a946ddbc1aee7b7c4533f888b9a590110e253945b958f5239e1639ed668b2`.
- Runner: `db9e769c19edfa33bd4169f5b75909e324cba807a595c1a9d3452306037232e2`.

Earlier full control parent `...915e9fd4-c4bb-498a-9da9-b509cfa9e0dd/` remains as a narrower pass. Initial `...8bbd662a-a448-48a8-bdfe-df2ce54c5e69/fact-before-send/` failed because external Python tried reading a file still locked by Java on Windows. The corrected probe kills the gated writer first,then validates its persisted prefix. It neither disables the lock nor treats a failed read as missing persistence.

## Boundaries and next work

This is a tested **process-crash** scratch journal,not an accepted production outbox. Hash chaining detects tested accidental changes,not malicious recomputation,complete valid-frame suffix removal or jointly rolled-back files. No protected latestness anchor,filesystem directory fsync/power-loss validation,encryption/OS permission setup,rotation/retention/compaction,aggregate recovery deadline or durable retry budget is supplied. The credential fingerprint intentionally forbids silent credential changes;production owner identity and rotation remain a separate design. Test journal data contain synthetic UUID/name evidence and exact fixture bodies,not official credentials or browser/pass secrets.

Explicit resubmission is a fixture action,not a production recovery policy choice. Capture-only records,deferred preparation,closures never delivered by K and process-generation/live leases remain open. Native-to-real LASLOG attempt/connection mapping,R10 service scopes/credentials,R07 lifetimes,R11 commit/revocation and R12 persistence still gate real integration;R02/R03 are not decided by recovery. See bilingual [W08 §18](../../../../../LASLOG/docs/w08-gateway-evidence.md#18-w08-m--client-journal-forced-proxy-crash-and-historical-recovery) and [adapter proposal](../../../../../LASLOG/docs/minecraft-native-fact-delivery-proposal.md).
