"""W08-K actual required-local-consumer receipts, native barrier and bounded failure probes.

One command: python tools/w08-probe/run_native_consumer.py --java-home "$env:JAVA_HOME"
"""
import argparse
import json
import pathlib
import select
import shutil
import socket
import struct
import subprocess
import threading
import time
import uuid
import zipfile
from prepare_native_consumer import load
from run import ROOT, NativeTargetCounter, digest, free_port, require
from run_native_lifecycle_i import varint, text, packet, receive

SOURCE = ROOT / 'tools/w08-probe/native-hook/consumer-k/W08ConsumerFixture.java'
MODES = ('normal', 'ack-gate', 'throw', 'failed', 'null', 'wrong', 'replay', 'late', 'blocking', 'hung',
         'close', 'ownership', 'missing', 'owner-mismatch', 'optional-throw', 'optional-stall', 'shutdown', 'registry', 'overflow')


def compile_fixture(parent, artifact, java_home):
    classes = parent / 'classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-proc:none', '-encoding', 'UTF-8', '-cp', str(artifact),
                    '-d', str(classes), str(SOURCE)], check=True, timeout=60)
    path = parent / 'w08-consumer-k.jar'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as jar:
        data = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
        data['velocity-plugin.json'] = json.dumps({'id': 'las-w08-consumer-k', 'version': 'w08-k-throwaway',
            'main': 'com.las.w08consumer.W08ConsumerFixture'}).encode()
        for name, value in data.items():
            item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            item.compress_type = zipfile.ZIP_DEFLATED
            item.external_attr = 0o644 << 16
            jar.writestr(item, value)
    return path


def scenario(mode, parent, artifact, fixture, java_home, provenance):
    folder = parent / mode
    plugins, control = folder / 'plugins', folder / 'control'
    plugins.mkdir(parents=True)
    control.mkdir()
    shutil.copy2(fixture, plugins / fixture.name)
    shutil.copy2(artifact, folder / artifact.name)
    (plugins / 'bStats').mkdir()
    (plugins / 'bStats/config.txt').write_text('enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
    target = NativeTargetCounter()
    port = free_port()
    (folder / 'velocity.toml').write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{port}"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "NONE"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
unused = "127.0.0.1:{target.port}"
try = ["unused"]
[forced-hosts]
"lobby.example.com" = ["unused"]
"factions.example.com" = ["unused"]
"minigames.example.com" = ["unused"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = 30000
log-player-connections = false
''', encoding='utf-8')
    timeout = 200 if mode in ('throw', 'failed', 'null', 'wrong', 'replay', 'late', 'blocking', 'hung', 'optional-stall') else 2000
    owner = 'other-owner' if mode == 'owner-mismatch' else 'las-w08-consumer-k'
    fixture_mode = 'ack-gate' if mode == 'overflow' else mode
    process = subprocess.Popen([str(java_home / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
        '-Dstderr.encoding=UTF-8', '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true',
        '-Dlas.w08.consumer.fixture=true', '-Dlas.w08.consumer.fixture.mode=' + fixture_mode,
        '-Dlas.w08.consumer.fixture.control=' + str(control), '-Dlas.w08.consumer.owner=' + owner,
        '-Dlas.w08.delivery.timeoutMs=' + str(timeout), '-Dlas.w08.delivery.capacity=' + ('2' if mode == 'overflow' else '64'),
        '-Xms128m', '-Xmx256m', '-jar', str(folder / artifact.name)],
        cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
        encoding='utf-8', errors='replace')
    rows, errors, sockets, held_handles, checks = [], [], [], {}, {}
    condition, started = threading.Condition(), threading.Event()

    def capture():
        with (folder / 'proxy-output.log').open('w', encoding='utf-8') as output:
            for line in process.stdout:
                output.write(line)
                output.flush()
                if 'Done (' in line: started.set()
                with condition:
                    if 'ERROR' in line: errors.append(line.strip())
                    for prefix in ('W08_K ', 'W08_DELIVERY ', 'W08_GUARD '):
                        if prefix + '{' in line: rows.append(json.loads(line.split(prefix, 1)[1]))
                    condition.notify_all()
    reader = threading.Thread(target=capture, daemon=True)
    reader.start()

    def matching(kind, **fields): return [r for r in rows if r['kind'] == kind and all(r.get(k) == v for k, v in fields.items())]

    def wait(predicate, label, seconds=5):
        deadline = time.monotonic() + seconds
        with condition:
            while not predicate():
                require(process.poll() is None and time.monotonic() < deadline, 'Missing K condition: ' + label)
                condition.wait(0.02)

    def connect(name):
        sock = socket.create_connection(('127.0.0.1', port), timeout=5)
        sock.settimeout(5)
        sockets.append(sock)
        packet(sock, b'\x00' + varint(758) + text('localhost') + struct.pack('>H', port) + b'\x02')
        packet(sock, b'\x00' + text(name))
        return sock

    def closed(sock):
        try:
            while sock.recv(4096): pass
        except ConnectionResetError: pass

    def held(name):
        sock = connect(name)
        require(receive(sock)[0] == 1, 'K held connection missing encryption request')
        wait(lambda: bool(matching('PRE', name=name)), name)
        handle = matching('PRE', name=name)[0]['snapshot']['handle']
        held_handles[sock] = handle
        return sock, handle

    def broadcast_closed(handle):
        return any(r['snapshot']['handle'] == handle for r in matching('BROADCAST', eventKind='CLOSED'))

    def close_held(sock, handle):
        sock.close()
        wait(lambda: broadcast_closed(handle), 'K held close receipt/broadcast')

    def positive(name):
        sock = connect(name)
        closed(sock)
        wait(lambda: bool(matching('TARGET_REFUSED', name=name)), 'target control ' + name)
        handle = matching('PRE', name=name)[0]['snapshot']['handle']
        wait(lambda: broadcast_closed(handle), 'positive closure')

    def refuse_new():
        for name in ('W08KAfter', 'W08KOffAfter'):
            sock = connect(name)
            closed(sock)
            require(not matching('PRE', name=name) and not matching('LOGIN', name=name), 'Failed K consumer admitted a new PreLogin')

    problem = None
    shutdown_elapsed = None
    try:
        require(started.wait(45) and process.poll() is None, 'K proxy did not start')
        wait(lambda: bool(matching('INVENTORY')), 'K inventory')
        require(matching('INVENTORY')[0]['plugins'] == ['las-w08-consumer-k', 'velocity'], 'Unexpected K fixture inventory')
        checks['isolatedExactInventory'] = True
        if mode == 'registry':
            active = [held('W08KHold' + str(i).zfill(3)) for i in range(128)]
            handles = {handle for _, handle in active}
            require(len(handles) == 128, 'K handles collided')
            for name in ('W08KFull', 'W08KOffFull'):
                before = len(matching('CONSUMER_ENTER', eventKind='CLOSED'))
                sock = connect(name)
                closed(sock)
                wait(lambda: len(matching('CONSUMER_ENTER', eventKind='CLOSED')) > before, 'refused closure receipt')
                require(not matching('PRE', name=name), 'K registry refusal reached PreLogin')
            require(not select.select([s for s, _ in active], [], [], 0)[0], 'K full registry dropped existing sockets')
            close_held(*active.pop(0))
            replacement = held('W08KReplacement')
            require(replacement[1] not in handles, 'K replacement handle reused')
            for sock, handle in active + [replacement]: close_held(sock, handle)
            positive('W08KOffFinal')
            checks['128RetainedRefusedBeforePreLoginSlotReused'] = True
        elif mode == 'shutdown':
            held('W08KHold')
            tick = time.monotonic()
            process.stdin.write('shutdown\n')
            process.stdin.flush()
            process.wait(timeout=15)
            shutdown_elapsed = time.monotonic() - tick
            checks['pendingNativeShutdownClosure'] = True
        elif mode in ('missing', 'owner-mismatch'):
            sock = connect('W08KOffOne')
            closed(sock)
            wait(lambda: bool(matching('DELIVERY_FAILURE')), 'missing required consumer latch')
            refuse_new()
            require(not matching('PRE') and not matching('LOGIN') and not matching('TARGET_REFUSED'), 'Missing consumer permitted normal login events')
            checks['missingConsumerFailsBeforePreLoginAndCannotRecover'] = True
        elif mode in ('normal', 'ownership', 'optional-throw'):
            positive('W08KOffOne')
            checks['registrationRequiresConfirmedResult'] = True
            if mode == 'ownership':
                require({r['case'] for r in matching('REGISTRATION_REJECTED')} == {'UNKNOWN_OWNER', 'DUPLICATE', 'AFTER_TRACK'}
                        and not matching('REGISTRATION_UNEXPECTED'), 'K ownership/sealing bypass')
                checks['unknownDuplicateLateRegistrationRefused'] = True
        elif mode == 'overflow':
            first = connect('W08KOffOne')
            wait(lambda: bool(matching('CONSUMER_ENTER', eventKind='RESULT')), 'held required receipt')
            burst = [connect('W08KOffBurst' + str(index)) for index in range(8)]
            wait(lambda: bool(matching('DELIVERY_FAILURE', reason='QUEUE_OVERFLOW')), 'bounded queue overflow')
            refuse_new()
            (control / 'release').write_text('receipt may finish only after queue failure\n')
            for sock in [first] + burst: closed(sock)
            require(not matching('TARGET_REFUSED'), 'Queue overflow allowed a registration target')
            wait(lambda: any(not row['allowed'] and row.get('requiredResultConfirmed') is True for row in matching('REGISTRATION_GUARD')),
                 'valid receipt cannot override queue failure')
            checks['queuedReceiptWaitersReleasedAndHealthOutranksValidReceipt'] = True
        elif mode in ('ack-gate', 'close'):
            sock = connect('W08KOffOne')
            wait(lambda: bool(matching('CONSUMER_ENTER', eventKind='RESULT')) and bool(matching('LOGIN', name='W08KOffOne')),
                 'pending result receipt and completed Login listener')
            handle = matching('PRE', name='W08KOffOne')[0]['snapshot']['handle']
            require(not matching('REGISTRATION_GUARD') and not matching('TARGET_REFUSED'), 'Registration ran before required receipt')
            checks['allowedLoginWaitsAsynchronouslyForOwnReceipt'] = True
            if mode == 'close':
                sock.close()
                wait(lambda: bool(matching('DISCONNECTED', name='W08KOffOne')), 'physical close before receipt')
            (control / 'release').write_text('explicit receipt release\n')
            if mode == 'close':
                wait(lambda: broadcast_closed(handle), 'closed connection facts consumed')
                require(not matching('REGISTRATION_GUARD') and not matching('TARGET_REFUSED'), 'Receipt revived closed connection')
                positive('W08KOffTwo')
                checks['closedConnectionNotRevivedAndOtherConnectionWorks'] = True
            else:
                closed(sock)
                wait(lambda: bool(matching('TARGET_REFUSED', name='W08KOffOne')), 'post-receipt target control')
        else:
            if mode == 'replay': positive('W08KOffFirst')
            sock = connect('W08KOffOne')
            wait(lambda: bool(matching('DELIVERY_FAILURE')), 'explicit consumer/pipeline failure')
            closed(sock)
            count = len(matching('TARGET_REFUSED'))
            require(count == (1 if mode == 'replay' else 0), 'Failed required receipt reached registration/target')
            refuse_new()
            checks['explicitFailureClosesLoginAndRejectsNewModes'] = True
            if mode in ('late', 'blocking'):
                (control / 'release').write_text('release only after native failure and refusal\n')
                kind = 'BLOCKING_RETURN' if mode == 'blocking' else 'RECEIPT_RETURN'
                wait(lambda: bool(matching(kind)), 'post-timeout consumer side effect')
                require(len(matching('TARGET_REFUSED')) == count, 'Late consumer completion reopened admission')
                checks['lateCompletionCannotClearLatchOrReviveLogin'] = True
    except Exception as failure:
        problem = {'type': type(failure).__name__, 'message': str(failure)}
    finally:
        for sock in sockets:
            if mode == 'registry' and sock.fileno() != -1 and sock in held_handles and process.poll() is None:
                try: close_held(sock, held_handles[sock])
                except (AssertionError, OSError): sock.close()
            else: sock.close()
        if process.poll() is None:
            tick = time.monotonic()
            try:
                process.stdin.write('shutdown\n')
                process.stdin.flush()
                process.wait(timeout=15)
            except (subprocess.TimeoutExpired, BrokenPipeError):
                subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
                process.wait(timeout=5)
            shutdown_elapsed = time.monotonic() - tick
        reader.join(timeout=5)
        target.close()
    summary = next(iter(matching('SHUTDOWN_DELIVERY')), {})
    guards = matching('REGISTRATION_GUARD')
    checks.update({'cleanBoundedProxyShutdown': process.returncode == 0 and not reader.is_alive()
                  and shutdown_elapsed is not None and shutdown_elapsed < 15,
        'noBackendTcp': target.connections == 0, 'summaryPresent': bool(summary),
        'countsReconcile': summary.get('produced', -1) == summary.get('delivered', 0) + summary.get('failed', 0) + summary.get('dropped', 0),
        'noPendingNativeConnections': summary.get('pending') == 0 and summary.get('remainingTracked') == 0,
        'everyAllowedNativeRegistrationHasOwnReceipt': all(not r['allowed'] or r.get('requiredResultConfirmed') is True for r in guards),
        'noFixtureGateDeadline': not matching('GATE_DEADLINE')})
    healthy = mode in ('normal', 'ack-gate', 'close', 'ownership', 'optional-throw', 'shutdown', 'registry')
    if healthy:
        expected = 133 if mode == 'registry' else 1 if mode == 'shutdown' else 4 if mode == 'close' else 2
        checks['requiredReceiptsAndBroadcastsAccounted'] = summary.get('healthy') is True and summary.get('failed') == 0
        checks['exactLocalCompletionCounts'] = summary.get('produced') == summary.get('delivered') == summary.get('requiredAcknowledged') == summary.get('broadcastCompleted') == expected
        checks['drainedConsumerExecutor'] = summary.get('drained') is True and summary.get('consumerExecutorTerminated') is True
        if mode == 'registry': checks['exactNativeRegistryBound'] = summary.get('peakTracked') == 128 and summary.get('trackRejected') == 2
        if mode == 'shutdown':
            checks['shutdownReceiptIsPendingCloseNotAuth'] = any(r['eventKind'] == 'CLOSED' and r['snapshot']['outcome'] == 'PENDING'
                and r['closeCause'] == 'PROXY_SHUTDOWN' for r in matching('CONSUMER_ENTER')) and not matching('LOGIN')
    else:
        checks['failureLatchRetained'] = summary.get('healthy') is False
        if mode in ('missing', 'owner-mismatch'):
            checks['missingOwnerCannotProduceReceipt'] = summary.get('consumerRegistered') is False and summary.get('trackRejected') == 3 and summary.get('invocationStarted') == 0
        elif mode == 'overflow':
            checks['queueBoundAndLossExplicit'] = summary.get('overflow') == 1 and summary.get('peakQueue') == 2 and summary.get('dropped', 0) > 0
            checks['onlyInflightReceiptMayComplete'] = summary.get('delivered') == summary.get('requiredAcknowledged') == 1 and summary.get('failed') == 0
        else:
            expected_ack = 2 if mode == 'replay' else 1 if mode == 'optional-stall' else 0
            checks['explicitFailureNotCountedAsCompleted'] = summary.get('failed') == 1 and summary.get('trackRejected') == 2
            checks['onlyMatchingReceiptsCounted'] = summary.get('requiredAcknowledged') == expected_ack
        checks['executorTerminationTruthful'] = (summary.get('drained') is False and summary.get('consumerExecutorTerminated') is False
            and summary.get('consumerInvocationActive') == 1) if mode == 'hung' else (
                summary.get('drained') is True and summary.get('consumerExecutorTerminated') is True)
    checks['expectedBroadcastErrorOnly'] = (len(errors) == 1 and "Couldn't pass W08NativeObservationEvent" in errors[0]) if mode == 'optional-throw' else not errors
    report = {'phase': 'W08-K', 'mode': mode, 'passed': problem is None and all(checks.values()), 'failure': problem,
        'checks': checks, 'summary': summary, 'observations': rows, 'errorLines': errors,
        'shutdownSeconds': shutdown_elapsed, 'backendTcpConnections': target.connections,
        'runtimeSha256': digest(folder / artifact.name), 'fixtureSha256': digest(fixture), 'fixtureSourceSha256': digest(SOURCE),
        'runnerSha256': digest(pathlib.Path(__file__)), 'provenance': provenance,
        'scope': 'Declared local receipt and native result gate; not durable/remote/business ACK or gameplay admission'}
    path = folder / 'evidence.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(checks.values()), 'report': str(path),
        'produced': summary.get('produced'), 'delivered': summary.get('delivered'),
        'requiredAcknowledged': summary.get('requiredAcknowledged'), 'failed': summary.get('failed'),
        'dropped': summary.get('dropped'), 'drained': summary.get('drained'), 'failure': problem}, indent=2), flush=True)
    require(report['passed'], 'K consumer experiment failed; inspect ' + str(path))
    return {'mode': mode, 'checksPassed': len(checks), 'report': str(path), 'reportSha256': digest(path)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--mode', choices=('all',) + MODES, default='all')
    args = parser.parse_args()
    artifact, _, provenance = load(args.java_home)
    parent = ROOT / 'build/w08-probe' / ('native-consumer-k-run-' + str(uuid.uuid4()))
    parent.mkdir()
    fixture = compile_fixture(parent, artifact, args.java_home)
    results = [scenario(mode, parent, artifact, fixture, args.java_home, provenance)
               for mode in MODES if args.mode == 'all' or mode == args.mode]
    path = parent / 'evidence.json'
    path.write_text(json.dumps({'phase': 'W08-K', 'passed': True, 'runtimeSha256': digest(artifact),
        'fixtureSha256': digest(fixture), 'results': results}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': True, 'modes': len(results), 'report': str(path)}, indent=2))
