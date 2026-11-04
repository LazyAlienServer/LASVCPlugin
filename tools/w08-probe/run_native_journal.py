"""W08-M process-crash journal/recovery experiment on K, derived from L fixture only.

Never restores a native future or invents a missing CLOSED event; exact resubmission is explicit history-only.
"""
import argparse
import hashlib
import json
import os
import pathlib
import shutil
import struct
import subprocess
import time
import uuid
import zipfile
from prepare_native_consumer import load
from run import ROOT, NativeTargetCounter, digest, require
from run_native_fact_bridge import CollectorProcess, Proxy, SOURCE as L_SOURCE, wait_until

TOOLS = ROOT / 'tools/w08-probe/native-hook/journal-m'
MODES = ('normal', 'capture-before-registration', 'register-before-send', 'fact-before-send', 'fact-after-response',
         'fact-commit-drop', 'register-commit-drop', 'revoked-recovery', 'journal-failure', 'journal-integrity', 'observed-close')


def change(text, old, new):
    require(text.count(old) == 1, 'M inherited L anchor differs: ' + old[:100])
    return text.replace(old, new)


def bridge_source():
    text = L_SOURCE.read_text(encoding='utf-8').replace('W08FactBridge', 'W08JournalBridge')
    text = change(text, 'import com.google.inject.Inject;', 'import com.google.inject.Inject;\nimport com.las.w08journal.W08Journal;')
    text = change(text, '    private final HttpClient http;', '''    private final HttpClient http;
    private final W08Journal journal;
    private final String crashGate = System.getProperty("las.w08.journal.gate", "none");''')
    text = change(text, '''        this.proxy = proxy;''', '''        try {
            Path journalPath = Path.of(System.getProperty("las.w08.journal.path"));
            journal = new W08Journal(journalPath, Long.getLong("las.w08.journal.limit", 4194304L), false);
            if (!journal.records().isEmpty()) throw new IllegalStateException("W08-M new proxy requires a new producer journal");
            var header = new JsonObject();
            header.addProperty("schema", "w08-m-journal-v1");
            header.addProperty("endpoint", endpoint.toString());
            header.addProperty("producerInstanceId", producer.toString());
            header.addProperty("credentialFingerprint", W08JournalRecovery.sha(credential));
            journal.append("HEADER", header);
        } catch (Exception failure) { throw new IllegalStateException("W08-M journal initialization failed", failure); }
        this.proxy = proxy;''')
    text = change(text, '        UUID handle = event.snapshot().handle();', '''        appendJournal("CAPTURE", gson.toJsonTree(event).getAsJsonObject());
        gate("capture-before-registration", "CAPTURE");
        UUID handle = event.snapshot().handle();''')
    text = change(text, '        operations.put(key, operation);', '''        var durable = new JsonObject();
        durable.addProperty("operationId", key.toString());
        durable.addProperty("operationType", type);
        durable.addProperty("path", type.equals("REGISTER") ? "/native-streams" : "/native-streams/" + stream + "/facts");
        durable.addProperty("body", raw);
        durable.addProperty("payloadSha256", digest);
        appendJournal("OPERATION", durable);
        operations.put(key, operation);''')
    text = change(text, '''        operation.state = "SENT";
        var request''', '''        operation.state = "SENT";
        persistState(operation);
        gate(operation.type.equals("REGISTER") ? "register-before-send" : "fact-before-send", operation.type);
        if ("CLOSED".equals(operation.kind)) gate("close-before-send", operation.type);
        var request''')
    text = change(text, '''                operation.state = "COLLECTOR_ACKNOWLEDGED";
                emitState(operation);''', '''                if (operation.type.equals("FACT")) gate("fact-after-response", operation.type);
                operation.state = "COLLECTOR_ACKNOWLEDGED";
                persistState(operation);
                emitState(operation);''')
    text = change(text, '''    private void emitState(Operation operation) {
        emit''', '''    private void emitState(Operation operation) {
        if (operation.state.startsWith("UNCONFIRMED")) persistState(operation);
        emit''')
    text = change(text, '    private synchronized void emit(String kind, Object... pairs) {', '''    private void appendJournal(String type, JsonObject data) {
        try { journal.append(type, data); }
        catch (Exception failure) { throw new IllegalStateException("W08-M journal append failed"); }
    }
    private void persistState(Operation operation) {
        var data = new JsonObject();
        data.addProperty("operationId", operation.id.toString());
        data.addProperty("state", operation.state);
        appendJournal("STATE", data);
    }
    private void gate(String label, String type) {
        if (!crashGate.equals(label)) return;
        emit("M_CRASH_GATE", "gate", label, "operationType", type);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!Files.isRegularFile(control.resolve("release-journal-gate"))) {
            if (System.nanoTime() > deadline) throw new IllegalStateException("W08-M crash gate deadline");
            try { Thread.sleep(10); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("W08-M gate interrupted"); }
        }
    }
    private synchronized void emit(String kind, Object... pairs) {''')
    text = change(text, '    @Subscribe public void shutdown(ProxyShutdownEvent event) { if (poll != null) poll.cancel(); http.shutdownNow(); }',
                  '''    @Subscribe public void shutdown(ProxyShutdownEvent event) {
        if (poll != null) poll.cancel();
        http.shutdownNow();
        try { journal.close(); } catch (Exception failure) { throw new IllegalStateException("W08-M journal close failed"); }
    }''')
    text = change(text, '    private static final class BoundedBody', '    static final class BoundedBody')
    return text


def compile_bridge(parent, artifact, java_home):
    source = parent / 'W08JournalBridge.java'
    source.write_text(bridge_source(), encoding='utf-8', newline='\n')
    classes = parent / 'classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-proc:none', '-encoding', 'UTF-8', '-cp', str(artifact),
        '-d', str(classes), str(source), str(TOOLS / 'W08Journal.java'), str(TOOLS / 'W08JournalRecovery.java')], check=True, timeout=60)
    path = parent / 'w08-journal-m.jar'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as jar:
        values = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
        values['velocity-plugin.json'] = json.dumps({'id': 'las-w08-fact-bridge-l', 'version': 'w08-m-journal-fixture',
            'main': 'com.las.w08facts.W08JournalBridge'}).encode()
        for name, data in values.items():
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = 0o644 << 16
            jar.writestr(entry, data)
    return path, source


def read_journal(path):
    raw = path.read_bytes()
    position, previous, records = 0, bytes(32), []
    while position < len(raw):
        require(position + 4 <= len(raw), 'M incomplete journal prefix')
        size = struct.unpack('>I', raw[position:position+4])[0]
        require(0 < size <= 65536 and position + 36 + size <= len(raw), 'M incomplete/invalid journal frame')
        body = raw[position+4:position+4+size]
        checksum = raw[position+4+size:position+36+size]
        require(hashlib.sha256(previous + body).digest() == checksum, 'M hash-chain mismatch')
        record = json.loads(body)
        require(record['journalSequence'] == len(records) + 1, 'M journal sequence mismatch')
        records.append(record)
        previous, position = checksum, position + 36 + size
    return records


def recovery(java_home, artifact, bridge, journal, endpoint, env, resubmit=False, repair=False):
    process = subprocess.run([str(java_home / 'bin/java.exe'), '-cp', str(bridge) + os.pathsep + str(artifact),
        'com.las.w08facts.W08JournalRecovery', str(journal), endpoint, str(resubmit).lower(), str(repair).lower()],
        env=env, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=30)
    summaries = [json.loads(line.split('W08_M_SUMMARY ', 1)[1]) for line in process.stdout.splitlines() if line.startswith('W08_M_SUMMARY ')]
    return {'exit': process.returncode, 'summary': summaries[-1] if summaries else None,
            'stdout': process.stdout, 'stderr': process.stderr}


def scenario(mode, parent, artifact, bridge, source, java_home, provenance):
    folder = parent / mode
    folder.mkdir()
    journal = folder / 'client.w08m'
    gate = mode if mode in ('capture-before-registration', 'register-before-send', 'fact-before-send', 'fact-after-response') else 'none'
    if mode == 'observed-close': gate = 'close-before-send'
    env = dict(os.environ, W08_L_FIXTURE_A='w08-l-fixture-' + str(uuid.uuid4()), W08_L_FIXTURE_B='w08-l-fixture-' + str(uuid.uuid4()))
    # Only a child-JVM experiment setting; no project or global workstation configuration.
    env['JAVA_TOOL_OPTIONS'] = (env.get('JAVA_TOOL_OPTIONS', '') + ' -Dlas.w08.journal.path=' + str(journal)
        + ' -Dlas.w08.journal.gate=' + gate + ' -Dlas.w08.journal.limit=' + ('1000' if mode == 'journal-failure' else '4194304')).strip()
    trap = NativeTargetCounter()
    collector = CollectorProcess(folder, env, trap.port)
    proxies, checks, recoveries = [], {}, []
    failure, forced_crash, before, after = None, False, None, None
    try:
        collector_mode = 'fact-commit-drop' if mode == 'revoked-recovery' else mode if mode in ('fact-commit-drop', 'register-commit-drop') else 'normal'
        collector.start(collector_mode)
        proxy = Proxy(folder / 'proxy', artifact, bridge, java_home, collector, env, 'normal', proxies)
        sock = proxy.connect('W08LOffOne')
        if gate != 'none':
            proxy.wait(lambda: bool(proxy.matching('M_CRASH_GATE', gate=gate)), 'durable crash gate ' + gate)
            live_env = {key: value for key, value in env.items() if key != 'JAVA_TOOL_OPTIONS'}
            live_recovery = recovery(java_home, artifact, bridge, journal,
                'http://127.0.0.1:' + str(collector.port) + '/__w08_l', live_env)
            recoveries.append(live_recovery)
            require(live_recovery['exit'] != 0 and 'writer already active' in live_recovery['stderr'],
                    'Recovery acquired an active proxy journal')
            checks['activeWriterExcludesConcurrentRecovery'] = True
            # Actual process-tree kill, no shutdown hook/channelInactive fiction.
            subprocess.run(['taskkill', '/PID', str(proxy.process.pid), '/T', '/F'], capture_output=True, check=True)
            proxy.process.wait(timeout=5)
            proxy.reader.join(timeout=5)
            forced_crash = True
            proxy.close_peer(sock)
            recovered_prefix = read_journal(journal)
            require(any(record['type'] == 'CAPTURE' for record in recovered_prefix), 'Crash lost previously forced journal capture')
            require(bool(proxy.matching('TARGET_REFUSED')) == (mode == 'observed-close'), 'Crash gate crossed unintended target selection')
            checks['forcedProxyCrashPreservesForcedJournalPrefix'] = True
        else:
            proxy.close_peer(sock)
            if mode in ('fact-commit-drop', 'register-commit-drop', 'revoked-recovery', 'journal-failure'):
                proxy.wait(lambda: bool(proxy.matching('DELIVERY_FAILURE')), 'native journal/HTTP failure')
                require(not proxy.matching('TARGET_REFUSED'), 'Unconfirmed journal consumer reached target')
                proxy.refuse_new()
                checks['failureDoesNotRestoreNativeAuthority'] = True
            else:
                proxy.wait(lambda: bool(proxy.matching('TARGET_REFUSED')), 'normal journal target control')
                wait_until(lambda: collector.snapshot()['facts'] == 2, 'normal result/close recorded')
            proxy.stop()
        records = read_journal(journal)
        operations = [record['data'] for record in records if record['type'] == 'OPERATION']
        captures = [record['data'] for record in records if record['type'] == 'CAPTURE']
        checks['capturedNativeFactsBeforeHttpAndNoCredentialBody'] = bool(captures) and all(env['W08_L_FIXTURE_A'] not in json.dumps(record) for record in records)
        for item in operations:
            require(hashlib.sha256(item['body'].encode()).hexdigest() == item['payloadSha256'], 'Original serialized operation changed')
        checks['operationIdentityAndExactBytesSurvive'] = True
        collector.stop()
        collector.start('normal')
        endpoint = 'http://127.0.0.1:' + str(collector.port) + '/__w08_l'
        before = collector.snapshot()
        clean_env = {key: value for key, value in env.items() if key != 'JAVA_TOOL_OPTIONS'}
        if mode == 'revoked-recovery': (collector.control / 'revoke-fixture-a').write_text('fixture recovery caller revoked\n')
        first = recovery(java_home, artifact, bridge, journal, endpoint, clean_env)
        recoveries.append(first)
        require(first['exit'] == 0 and first['summary']['nativeAuthorityRestored'] is False, 'Read-only history recovery failed')
        require(collector.snapshot() == before, 'Read-only recovery mutated collector records')
        checks['separateRecoveryProcessIsHistoricalReadOnlyByDefault'] = True
        if mode in ('register-before-send', 'fact-before-send', 'observed-close'):
            require(first['summary']['unconfirmed'] == 1, 'Unsent operation was falsely observed')
            replay = recovery(java_home, artifact, bridge, journal, endpoint, clean_env, resubmit=True)
            recoveries.append(replay)
            require(replay['exit'] == 0 and replay['summary']['resubmitted'] == 1 and not replay['summary']['nativeAuthorityRestored'],
                    'Explicit original-operation recovery did not submit once')
            after = collector.snapshot()
            require(after['operations'] == before['operations'] + 1 and after['facts'] == before['facts'] + (mode in ('fact-before-send', 'observed-close')),
                    'Historical resubmission created unexpected state')
            again = recovery(java_home, artifact, bridge, journal, endpoint, clean_env, resubmit=True)
            recoveries.append(again)
            require(again['exit'] == 0 and again['summary']['resubmitted'] == 0 and collector.snapshot() == after, 'Recovery minted a new operation')
            checks['explicitResubmissionUsesOriginalKeyBytesAndNeverRepeatsEffect'] = True
        elif mode in ('fact-commit-drop', 'register-commit-drop', 'fact-after-response'):
            require(first['summary']['observed'] == len(operations) and first['summary']['resubmitted'] == 0,
                    'Committed ambiguous operation was not reconciled exactly')
            checks['lostAcknowledgementRecoveredAsHistoryNotNativeSuccess'] = True
        elif mode == 'capture-before-registration':
            require(not operations and first['summary']['capturedFacts'] == 1 and collector.snapshot()['streams'] == 0,
                    'Capture-only crash fabricated a remotely registered operation')
            checks['captureWithoutPreparedOperationStaysUnsubmitted'] = True
        elif mode == 'revoked-recovery':
            require(first['summary']['observed'] == 0 and first['summary']['unconfirmed'] == len(operations), 'Revoked recovery read history')
            replay = recovery(java_home, artifact, bridge, journal, endpoint, clean_env, resubmit=True)
            recoveries.append(replay)
            require(replay['exit'] == 0 and replay['summary']['resubmitted'] == 0 and collector.snapshot() == before, 'Revoked recovery submitted effects')
            checks['currentRevocationCannotBeBypassedWithJournal'] = True
        elif mode == 'journal-failure':
            require(not operations and before['operations'] == 0, 'Journal failure sent unrecorded HTTP write')
            checks['journalCapacityFailurePreventsNetworkMutation'] = True
        if mode == 'journal-integrity':
            original = journal.read_bytes()
            corrupt = folder / 'corrupt.w08m'
            altered = bytearray(original)
            altered[20] ^= 1
            corrupt.write_bytes(altered)
            broken = recovery(java_home, artifact, bridge, corrupt, endpoint, clean_env, resubmit=True)
            recoveries.append(broken)
            require(broken['exit'] != 0 and 'hash chain differs' in broken['stderr'], 'Complete-frame corruption was accepted')
            torn = folder / 'torn.w08m'
            torn.write_bytes(original + b'\x00\x00')
            denied = recovery(java_home, artifact, bridge, torn, endpoint, clean_env)
            recoveries.append(denied)
            require(denied['exit'] != 0 and 'incomplete tail' in denied['stderr'], 'Unreviewed incomplete tail accepted')
            repaired = recovery(java_home, artifact, bridge, torn, endpoint, clean_env, repair=True)
            recoveries.append(repaired)
            require(repaired['exit'] == 0 and repaired['summary']['truncatedTailBytes'] == 2, 'Explicit prefix-only repair failed')
            wrong_env = dict(clean_env, W08_L_FIXTURE_A='w08-l-fixture-' + str(uuid.uuid4()))
            denied_owner = recovery(java_home, artifact, bridge, journal, endpoint, wrong_env, resubmit=True)
            recoveries.append(denied_owner)
            require(denied_owner['exit'] != 0 and 'credential binding differs' in denied_owner['stderr'], 'Journal retargeted to another credential')
            wrong_endpoint = recovery(java_home, artifact, bridge, journal,
                'http://127.0.0.1:' + str(trap.port) + '/__w08_l', clean_env, resubmit=True)
            recoveries.append(wrong_endpoint)
            require(wrong_endpoint['exit'] != 0 and 'endpoint/fixture credential binding differs' in wrong_endpoint['stderr'],
                    'Journal retargeted to another collector')
            require(collector.snapshot() == before, 'Journal integrity controls mutated collector facts')
            checks['corruptionRefusedIncompleteTailNeedsExplicitRepair'] = True
            checks['credentialBindingNotSilentlyRetargeted'] = True
            checks['collectorBindingNotSilentlyRetargeted'] = True
        # Recovering captured/known operations cannot manufacture a CLOSED not observed before death/fault.
        final = collector.snapshot()
        if mode not in ('normal', 'journal-integrity', 'observed-close'):
            require(final['terminalStreams'] == 0 and not any(capture['kind'] == 'CLOSED' for capture in captures),
                    'Unobserved closure was invented')
            checks['missingCloseRemainsExplicitObservationLoss'] = True
        else:
            require(any(capture['kind'] == 'CLOSED' for capture in captures) and final['terminalStreams'] == 1,
                    'Actually observed closure was not journaled/delivered')
            checks['onlyActuallyObservedCloseCanBeRecovered'] = True
        checks['historicalRecoveryNeverRegistersNativeConnection'] = all(not r.get('summary', {}).get('nativeAuthorityRestored', False) for r in recoveries if r['exit'] == 0)
    except Exception as problem:
        failure = {'type': type(problem).__name__, 'message': str(problem)}
    finally:
        for proxy in proxies: proxy.stop()
        collector.stop()
        trap.close()
    after = collector.snapshot() if collector.database.exists() else None
    checks.update({'allOwnProcessesExited': bool(proxies) and all(p.process.poll() is not None and not p.reader.is_alive() for p in proxies)
                  and collector.process is not None and collector.process.poll() is not None,
                  'noForbiddenBackendOrRedirectTcp': trap.connections == 0 and all(p.target.connections == 0 for p in proxies)})
    report = {'phase': 'W08-M', 'mode': mode, 'passed': failure is None and all(checks.values()), 'failure': failure,
        'checks': checks, 'forcedProxyCrash': forced_crash, 'collectorBeforeRecovery': before, 'collectorAfterRecovery': after,
        'recoveries': recoveries, 'proxyObservations': [p.rows for p in proxies],
        'journalRecords': read_journal(journal) if journal.exists() else [], 'runtimeSha256': digest(artifact),
        'bridgeSha256': digest(bridge), 'derivedBridgeSourceSha256': digest(source),
        'journalSourceSha256': digest(TOOLS / 'W08Journal.java'), 'recoverySourceSha256': digest(TOOLS / 'W08JournalRecovery.java'),
        'runnerSha256': digest(pathlib.Path(__file__)), 'provenance': provenance,
        'scope': 'Forced child-process crash and exact historical journal recovery; not power-loss, production durable outbox, fabricated close, service provisioning or native authority restoration'}
    path = folder / 'evidence.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(checks.values()),
                      'report': str(path), 'collectorAfterRecovery': after, 'failure': failure}, indent=2), flush=True)
    require(report['passed'], 'W08-M probe failed; inspect ' + str(path))
    return {'mode': mode, 'checksPassed': len(checks), 'report': str(path), 'reportSha256': digest(path)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--mode', choices=('all',) + MODES, default='all')
    args = parser.parse_args()
    artifact, _, provenance = load(args.java_home)
    parent = ROOT / 'build/w08-probe' / ('native-journal-m-' + str(uuid.uuid4()))
    parent.mkdir()
    bridge, source = compile_bridge(parent, artifact, args.java_home)
    results = [scenario(mode, parent, artifact, bridge, source, args.java_home, provenance)
               for mode in MODES if args.mode == 'all' or mode == args.mode]
    path = parent / 'evidence.json'
    path.write_text(json.dumps({'phase': 'W08-M', 'passed': True, 'results': results, 'runtimeSha256': digest(artifact),
        'bridgeSha256': digest(bridge)}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': True, 'modes': len(results), 'report': str(path)}, indent=2))
