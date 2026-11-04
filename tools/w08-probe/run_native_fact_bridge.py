"""W08-L real K callback -> loopback durable collector -> exact receipt/diagnostic reconciliation.

Fixture-only protocol and SQLite; no LASLOG endpoint, route, binding, connection or admission implementation.
"""
import argparse
import concurrent.futures
import http.client
import json
import os
import pathlib
import shutil
import socket
import sqlite3
import struct
import subprocess
import sys
import threading
import time
import uuid
import zipfile
from prepare_native_consumer import load
from run import ROOT, NativeTargetCounter, digest, free_port, require
from run_native_lifecycle_i import varint, text, packet

SOURCE = ROOT / 'tools/w08-probe/native-hook/fact-bridge-l/W08FactBridge.java'
COLLECTOR = ROOT / 'tools/w08-probe/native_fact_collector.py'
PROTOCOL = 'w08-l-native-facts-v1'
MODES = ('normal', 'protocol-controls', 'fact-commit-drop', 'register-commit-drop', 'late',
         'invalid-ack', 'oversized', 'redirect', 'auth-denied', 'proxy-restart')


def wait_until(predicate, label, seconds=8):
    deadline = time.monotonic() + seconds
    while not predicate():
        require(time.monotonic() < deadline, 'Missing L condition: ' + label)
        time.sleep(0.01)


def compile_bridge(parent, artifact, java_home):
    classes = parent / 'classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-proc:none', '-encoding', 'UTF-8', '-cp', str(artifact),
                    '-d', str(classes), str(SOURCE)], check=True, timeout=60)
    path = parent / 'w08-fact-bridge-l.jar'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as jar:
        contents = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
        contents['velocity-plugin.json'] = json.dumps({'id': 'las-w08-fact-bridge-l', 'version': 'w08-l-fixture-only',
            'main': 'com.las.w08facts.W08FactBridge'}).encode()
        for name, value in contents.items():
            item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            item.compress_type = zipfile.ZIP_DEFLATED
            item.external_attr = 0o644 << 16
            jar.writestr(item, value)
    return path


class CollectorProcess:
    def __init__(self, folder, env, trap_port):
        self.folder, self.env, self.trap_port = folder, env, trap_port
        self.database = folder / 'collector.sqlite'
        self.control = folder / 'collector-control'
        self.control.mkdir()
        self.process, self.port, self.version = None, 0, 0
        self.logs = []

    def start(self, mode):
        self.version += 1
        ready = self.folder / ('collector-ready-' + str(self.version) + '.json')
        log = self.folder / ('collector-' + str(self.version) + '.log')
        self.logs.append(log)
        with log.open('w', encoding='utf-8') as output:
            self.process = subprocess.Popen([sys.executable, str(COLLECTOR), '--database', str(self.database),
                '--control', str(self.control), '--ready', str(ready), '--port', str(self.port), '--mode', mode,
                '--trap-port', str(self.trap_port)], env=self.env, stdout=output, stderr=subprocess.STDOUT)
        wait_until(lambda: ready.is_file() or self.process.poll() is not None, 'collector readiness')
        require(ready.is_file() and self.process.poll() is None, 'Collector startup failed; see ' + str(log))
        self.port = json.loads(ready.read_text())['port']

    def stop(self):
        if self.process is not None and self.process.poll() is None:
            self.process.terminate()
            self.process.wait(timeout=5)

    def snapshot(self):
        db = sqlite3.connect(self.database, timeout=3)
        try:
            counts = {table: db.execute('SELECT count(*) FROM ' + table).fetchone()[0] for table in ('streams', 'operations', 'facts')}
            counts['terminalStreams'] = db.execute('SELECT count(*) FROM streams WHERE terminal=1').fetchone()[0]
            counts['nativeHandles'] = [row[0] for row in db.execute('SELECT handle FROM streams ORDER BY rowid')]
            counts['producerInstances'] = [row[0] for row in db.execute('SELECT producer FROM streams ORDER BY rowid')]
            return counts
        finally: db.close()

    def operation_rows(self):
        db = sqlite3.connect(self.database, timeout=3)
        try:
            return list(db.execute('SELECT operation_id,operation_type,stream_id,body,receipt FROM operations ORDER BY rowid'))
        finally: db.close()

    def request_counts(self):
        db = sqlite3.connect(self.database, timeout=3)
        try:
            return [{'principal': principal, 'method': method, 'path': path, 'operationId': operation, 'count': count}
                    for principal, method, path, operation, count in db.execute(
                        'SELECT principal,method,path,operation_id,count(*) FROM requests GROUP BY principal,method,path,operation_id ORDER BY method,path,principal')]
        finally: db.close()


class Proxy:
    def __init__(self, folder, artifact, bridge, java_home, collector, env, mode, registry, read_timeout_ms=5000):
        self.folder = folder
        plugins, self.control = folder / 'plugins', folder / 'control'
        plugins.mkdir(parents=True)
        self.control.mkdir()
        shutil.copy2(bridge, plugins / bridge.name)
        shutil.copy2(artifact, folder / artifact.name)
        (plugins / 'bStats').mkdir()
        (plugins / 'bStats/config.txt').write_text('enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
        self.target, self.port = NativeTargetCounter(), free_port()
        (folder / 'velocity.toml').write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{self.port}"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "NONE"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
unused = "127.0.0.1:{self.target.port}"
try = ["unused"]
[forced-hosts]
"lobby.example.com" = ["unused"]
"factions.example.com" = ["unused"]
"minigames.example.com" = ["unused"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = {read_timeout_ms}
log-player-connections = false
''', encoding='utf-8')
        self.rows, self.errors, self.sockets = [], [], []
        self.started = threading.Event()
        self.process = subprocess.Popen([str(java_home / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
            '-Dstderr.encoding=UTF-8', '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true',
            '-Dlas.w08.consumer.owner=las-w08-fact-bridge-l', '-Dlas.w08.factbridge.fixture=true',
            '-Dlas.w08.factbridge.endpoint=http://127.0.0.1:' + str(collector.port) + '/__w08_l',
            '-Dlas.w08.factbridge.control=' + str(self.control),
            '-Dlas.w08.factbridge.timeoutMs=' + ('2000' if mode == 'late' else '500'),
            '-Dlas.w08.delivery.timeoutMs=' + ('200' if mode == 'late' else '2000'),
            '-Xms128m', '-Xmx256m', '-jar', str(folder / artifact.name)], cwd=folder, env=env,
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
        self.reader = threading.Thread(target=self.capture, daemon=True)
        self.reader.start()
        registry.append(self)
        require(self.started.wait(45) and self.process.poll() is None, 'L proxy did not start')
        self.wait(lambda: bool(self.matching('INVENTORY')), 'L plugin inventory')
        require(self.matching('INVENTORY')[0]['plugins'] == ['las-w08-fact-bridge-l', 'velocity'], 'Unexpected L plugin inventory')

    def capture(self):
        with (self.folder / 'proxy-output.log').open('w', encoding='utf-8') as output:
            for line in self.process.stdout:
                output.write(line)
                output.flush()
                if 'Done (' in line: self.started.set()
                if 'ERROR' in line: self.errors.append(line.strip())
                for prefix in ('W08_L ', 'W08_DELIVERY ', 'W08_GUARD '):
                    if prefix + '{' in line: self.rows.append(json.loads(line.split(prefix, 1)[1]))

    def matching(self, kind, **values):
        return [row for row in self.rows if row['kind'] == kind and all(row.get(k) == v for k, v in values.items())]

    def wait(self, predicate, label):
        wait_until(lambda: predicate() or self.process.poll() is not None, label)
        require(predicate(), 'L proxy exited before ' + label)

    def connect(self, name):
        sock = socket.create_connection(('127.0.0.1', self.port), timeout=5)
        sock.settimeout(8)
        self.sockets.append(sock)
        packet(sock, b'\x00' + varint(758) + text('localhost') + struct.pack('>H', self.port) + b'\x02')
        packet(sock, b'\x00' + text(name))
        return sock

    def close_peer(self, sock):
        try:
            while sock.recv(4096): pass
        except ConnectionResetError: pass

    def reconcile(self):
        (self.control / 'reconcile').write_text('diagnostic only; never complete a native receipt\n')
        self.wait(lambda: bool(self.matching('RECONCILIATION_COMPLETE')), 'diagnostic reconciliation')

    def refuse_new(self):
        for name in ('W08LAfter', 'W08LOffAfter'):
            self.close_peer(self.connect(name))
            require(not self.matching('PRE', name=name) and not self.matching('LOGIN', name=name), 'Reconciliation cleared native failure latch')

    def stop(self):
        for sock in self.sockets: sock.close()
        if self.process.poll() is None:
            try:
                self.process.stdin.write('shutdown\n')
                self.process.stdin.flush()
                self.process.wait(timeout=15)
            except (subprocess.TimeoutExpired, BrokenPipeError):
                subprocess.run(['taskkill', '/PID', str(self.process.pid), '/T', '/F'], capture_output=True)
                self.process.wait(timeout=5)
        self.reader.join(timeout=5)
        self.target.close()


def request(collector, token, method, path, raw=None, key=None):
    connection = http.client.HTTPConnection('127.0.0.1', collector.port, timeout=3)
    try:
        headers = {'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json'}
        if key: headers['Idempotency-Key'] = key
        connection.request(method, path, None if raw is None else raw.encode(), headers)
        response = connection.getresponse()
        body = response.read(80000)
        return response.status, json.loads(body)
    finally: connection.close()


def protocol_controls(collector, env, checks):
    operation = next(row for row in collector.operation_rows() if row[1] == 'FACT')
    key, _, stream, raw, stored = operation
    path = '/__w08_l/native-streams/' + stream + '/facts'
    before = collector.snapshot()
    status, replay = request(collector, env['W08_L_FIXTURE_A'], 'POST', path, raw, key)
    require(status == 200 and replay['data']['receiptId'] == json.loads(stored)['receiptId'], 'Exact replay changed receipt')
    changed = json.loads(raw)
    changed['outcome'] = 'SESSION_SERVICE_UNAVAILABLE'
    conflict, _ = request(collector, env['W08_L_FIXTURE_A'], 'POST', path, json.dumps(changed), key)
    cross, _ = request(collector, env['W08_L_FIXTURE_B'], 'POST', path, raw, key)
    wrong, _ = request(collector, 'w08-l-fixture-invalid', 'POST', path, raw, key)
    unknown, _ = request(collector, env['W08_L_FIXTURE_A'], 'GET', '/__w08_l/receipts/' + str(uuid.uuid4()))
    require(collector.snapshot() == before, 'Replay/conflict/read mutated terminal fact state')
    checks['historicalReceiptDoesNotReviveTerminalStream'] = before['terminalStreams'] == 1

    # A separate raw-protocol stream isolates sequence/terminal checks from the real proxy's stream.
    register_key, native_handle = str(uuid.uuid4()), str(uuid.uuid4())
    registration = {'protocol': PROTOCOL, 'operationId': register_key,
                    'producerInstanceId': str(uuid.uuid4()), 'nativeHandle': native_handle}
    code, registered = request(collector, env['W08_L_FIXTURE_A'], 'POST', '/__w08_l/native-streams', json.dumps(registration), register_key)
    require(code == 201, 'Raw protocol control registration refused')
    other_stream = registered['data']['nativeStreamId']
    other_path = '/__w08_l/native-streams/' + other_stream + '/facts'
    base = {'protocol': PROTOCOL, 'operationId': str(uuid.uuid4()),
        'producerInstanceId': registration['producerInstanceId'], 'nativeHandle': native_handle,
        'nativeStreamId': other_stream, 'nativeSequence': 1, 'kind': 'RESULT', 'outcome': 'OFFLINE_ESTABLISHED',
        'online': False, 'closed': False, 'originalUuid': str(uuid.uuid4()), 'originalExactName': 'W08LControl', 'closeCause': None}
    snapshot = collector.snapshot()
    gap = dict(base, nativeSequence=2)
    gap_status, gap_error = request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, json.dumps(gap), gap['operationId'])
    mixed = dict(base, nativeHandle=str(uuid.uuid4()))
    reference_status, _ = request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, json.dumps(mixed), mixed['operationId'])
    require(gap_status == 409 and gap_error['error']['code'] == 'NATIVE_SEQUENCE_GAP'
            and reference_status == 409 and collector.snapshot() == snapshot, 'Gap/reference rejection changed state')
    checks['sequenceGapAndCrossHandleReferencesRefusedAtomically'] = True
    raw_fact = json.dumps(base)
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        submissions = list(pool.map(lambda _: request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, raw_fact, base['operationId']), range(2)))
    require(all(code == 200 for code, _ in submissions)
            and submissions[0][1]['data']['receiptId'] == submissions[1][1]['data']['receiptId']
            and collector.snapshot()['facts'] == snapshot['facts'] + 1, 'Concurrent exact replay produced multiple facts')
    checks['concurrentSameOperationCommitsOnce'] = True
    terminal = dict(base, operationId=str(uuid.uuid4()), nativeSequence=2, kind='CLOSED', closed=True, closeCause='CLIENT_CLOSED')
    wrong_evidence = dict(terminal, originalExactName='W08LChanged')
    rewrite_status, _ = request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, json.dumps(wrong_evidence), wrong_evidence['operationId'])
    close_status, _ = request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, json.dumps(terminal), terminal['operationId'])
    terminal_state = collector.snapshot()
    after_close = dict(base, operationId=str(uuid.uuid4()), nativeSequence=3)
    terminal_status, terminal_error = request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, json.dumps(after_close), after_close['operationId'])
    duplicate_status, duplicate = request(collector, env['W08_L_FIXTURE_A'], 'POST', other_path, raw_fact, base['operationId'])
    require(rewrite_status == 409 and close_status == 200 and terminal_status == 409
            and terminal_error['error']['code'] == 'STREAM_ENDED' and duplicate_status == 200
            and duplicate['data']['receiptId'] == submissions[0][1]['data']['receiptId']
            and collector.snapshot() == terminal_state, 'Terminal/evidence monotonicity or historical replay failed')
    checks['immutableEvidenceAndTerminalStatePreserved'] = True
    (collector.control / 'revoke-fixture-a').write_text('current authorization must precede replay\n')
    revoked, _ = request(collector, env['W08_L_FIXTURE_A'], 'POST', path, raw, key)
    revoked_read, _ = request(collector, env['W08_L_FIXTURE_A'], 'GET', '/__w08_l/receipts/' + key)
    require(conflict == 409 and cross == 403 and wrong == 401 and unknown == 404 and revoked == revoked_read == 403,
            'Fixture replay/current authorization semantics changed')
    require(collector.snapshot() == terminal_state, 'Revocation mutated terminal fact state')
    checks['exactReplayStableConflictAndCrossGatewayRejected'] = True
    checks['currentAuthorizationBeforeReplayAndReceiptRead'] = True


def scenario(mode, parent, artifact, bridge, java_home, provenance):
    folder = parent / mode
    folder.mkdir()
    env = dict(os.environ, W08_L_FIXTURE_A='w08-l-fixture-' + str(uuid.uuid4()), W08_L_FIXTURE_B='w08-l-fixture-' + str(uuid.uuid4()))
    trap = NativeTargetCounter()
    collector = CollectorProcess(folder, env, trap.port)
    proxies, checks = [], {}
    failure, before_restart, after_restart = None, None, None
    try:
        collector.start('normal' if mode in ('protocol-controls', 'proxy-restart') else mode)
        proxy = Proxy(folder / 'proxy-1', artifact, bridge, java_home, collector, env, mode, proxies)
        sock = proxy.connect('W08LOffOne')
        proxy.close_peer(sock)
        if mode in ('normal', 'protocol-controls', 'proxy-restart'):
            proxy.wait(lambda: bool(proxy.matching('TARGET_REFUSED')), 'accepted receipt target control')
            wait_until(lambda: collector.snapshot()['facts'] == 2, 'RESULT and CLOSED persisted')
            checks['normalNativeReceiptAfterCollectorAck'] = True
            if mode == 'protocol-controls': protocol_controls(collector, env, checks)
            if mode == 'proxy-restart':
                first = collector.snapshot()
                proxy.stop()
                second = Proxy(folder / 'proxy-2', artifact, bridge, java_home, collector, env, mode, proxies)
                second.close_peer(second.connect('W08LOffOne'))
                second.wait(lambda: bool(second.matching('TARGET_REFUSED')), 'fresh proxy target control')
                wait_until(lambda: collector.snapshot()['facts'] == 4, 'new producer facts')
                current = collector.snapshot()
                require(current['streams'] == 2 and len(set(current['nativeHandles'])) == len(set(current['producerInstances'])) == 2,
                        'Proxy restart reused a native stream/producer')
                checks['sameNameReconnectUsesNewProducerHandleAndCollectorStream'] = first['streams'] == 1
        else:
            proxy.wait(lambda: bool(proxy.matching('DELIVERY_FAILURE')), 'unconfirmed submission/native failure')
            require(not proxy.matching('TARGET_REFUSED'), 'Unconfirmed collector operation admitted native target')
            if mode == 'late':
                proxy.wait(lambda: bool(proxy.matching('SUBMISSION', operationType='FACT', state='COLLECTOR_ACKNOWLEDGED')), 'late valid collector acknowledgement')
                checks['lateExactHttpAckCannotReviveNativeLogin'] = True
            else:
                proxy.wait(lambda: any(row['state'].startswith('UNCONFIRMED') for row in proxy.matching('SUBMISSION')), 'explicit unconfirmed client outcome')
            before_restart = collector.snapshot()
            if mode in ('fact-commit-drop', 'register-commit-drop'):
                collector.stop()  # Real collector process restart; scratch SQLite is the only retained server fixture state.
                collector.start('normal')
                after_restart = collector.snapshot()
                require(before_restart == after_restart, 'Collector process restart lost committed records')
                checks['collectorCommitSurvivesProcessRestart'] = True
            proxy.reconcile()
            observations = proxy.matching('RECONCILIATION')
            if mode in ('fact-commit-drop', 'register-commit-drop', 'late', 'invalid-ack', 'oversized'):
                require(any(row['observation'] == 'REMOTE_RECORD_OBSERVED' for row in observations), 'Diagnostic read did not find original commit')
                expected_facts = 0 if mode == 'register-commit-drop' else 1
                require(collector.snapshot()['facts'] == expected_facts, 'Unexpected committed fact count')
                checks['readReconcilesHistoryWithoutNativeReceipt'] = True
            elif mode == 'redirect':
                require(any(row['observation'] == 'NOT_OBSERVED' for row in observations) and collector.snapshot()['facts'] == 0,
                        'Redirect/no observed record was misclassified')
                checks['notObservedReadIsDiagnosticOnly'] = True
            elif mode == 'auth-denied':
                require(all(row['observation'] == 'READ_UNAVAILABLE' for row in observations) and collector.snapshot()['facts'] == 0,
                        'Revoked fixture principal received receipt data')
                checks['revokedPrincipalCannotReadOrReplay'] = True
            proxy.refuse_new()
            require(not proxy.matching('TARGET_REFUSED'), 'Reconciliation restored old native authority')
            checks['readOrLateReplyNeverClearsFailureLatch'] = True
    except Exception as problem:
        failure = {'type': type(problem).__name__, 'message': str(problem)}
    finally:
        for proxy in proxies: proxy.stop()
        collector.stop()
        trap.close()
    summaries = [next(iter(proxy.matching('SHUTDOWN_DELIVERY')), {}) for proxy in proxies]
    healthy = mode in ('normal', 'protocol-controls', 'proxy-restart')
    checks.update({'proxyAndCollectorStopped': bool(proxies) and all(p.process.returncode == 0 and not p.reader.is_alive() for p in proxies)
                  and collector.process is not None and collector.process.poll() is not None,
        'noForbiddenBackendOrRedirectTcp': trap.connections == 0 and all(p.target.connections == 0 for p in proxies),
        'nativeCountsReconcile': bool(summaries) and all(s.get('produced', -1) == s.get('delivered', 0) + s.get('failed', 0) + s.get('dropped', 0) for s in summaries),
        'nativeQueueAndInvocationDrained': bool(summaries) and all(s.get('drained') is True and s.get('pending') == 0 and s.get('remainingTracked') == 0 for s in summaries),
        'expectedNativeReceiptState': bool(summaries) and all((s.get('healthy') is True and s.get('requiredAcknowledged') == 2)
                  if healthy else (s.get('healthy') is False and s.get('requiredAcknowledged') == 0 and s.get('trackRejected') == 2) for s in summaries),
        'noProxyErrors': all(not p.errors for p in proxies)})
    snapshot = collector.snapshot() if collector.database.exists() else None
    request_counts = collector.request_counts() if collector.database.exists() else []
    if mode != 'protocol-controls':
        checks['noAutomaticApplicationPostRetry'] = all(row['count'] == 1 for row in request_counts if row['method'] == 'POST')
    report = {'phase': 'W08-L', 'mode': mode, 'passed': failure is None and all(checks.values()), 'failure': failure,
        'checks': checks, 'summaries': summaries, 'collectorState': snapshot, 'requestCounts': request_counts, 'beforeCollectorRestart': before_restart,
        'afterCollectorRestart': after_restart, 'observations': [p.rows for p in proxies],
        'runtimeSha256': digest(artifact), 'bridgeSha256': digest(bridge), 'bridgeSourceSha256': digest(SOURCE),
        'collectorSourceSha256': digest(COLLECTOR), 'runnerSha256': digest(pathlib.Path(__file__)), 'provenance': provenance,
        'scope': 'Loopback collector receipts and collector-process SQLite recovery; not LASLOG endpoints, service provisioning, client durable outbox or business connection/admission'}
    path = folder / 'evidence.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(checks.values()),
                      'report': str(path), 'collectorState': snapshot, 'failure': failure}, indent=2), flush=True)
    require(report['passed'], 'W08-L bridge probe failed; inspect ' + str(path))
    return {'mode': mode, 'checksPassed': len(checks), 'report': str(path), 'reportSha256': digest(path)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--mode', choices=('all',) + MODES, default='all')
    args = parser.parse_args()
    artifact, _, provenance = load(args.java_home)
    parent = ROOT / 'build/w08-probe' / ('native-fact-bridge-l-' + str(uuid.uuid4()))
    parent.mkdir()
    bridge = compile_bridge(parent, artifact, args.java_home)
    results = [scenario(mode, parent, artifact, bridge, args.java_home, provenance)
               for mode in MODES if args.mode == 'all' or mode == args.mode]
    path = parent / 'evidence.json'
    path.write_text(json.dumps({'phase': 'W08-L', 'passed': True, 'results': results,
        'runtimeSha256': digest(artifact), 'bridgeSha256': digest(bridge)}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': True, 'modes': len(results), 'report': str(path)}, indent=2))
