"""THROWAWAY W08-I: actual H proxy observer exceptions, late effects and 128-track saturation.

Question: does event-future completion detect listener failure, can a timed-out callback still act,
and does a full native registry refuse only new work/recover a slot without inventing auth facts?
One command: python tools/w08-probe/run_native_lifecycle_i.py --java-home "$env:JAVA_HOME"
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
from native_bundle import load_review
from run import ROOT, NativeTargetCounter, digest, free_port, require

SOURCE = ROOT / 'tools/w08-probe/native-hook/lifecycle-i/W08LifecycleFixture.java'


def varint(number):
    output = bytearray()
    while number > 127:
        output.append((number & 127) | 128)
        number >>= 7
    output.append(number)
    return bytes(output)


def text(value):
    raw = value.encode('utf-8')
    return varint(len(raw)) + raw


def packet(sock, data): sock.sendall(varint(len(data)) + data)


def exact(sock, length):
    output = bytearray()
    while len(output) < length:
        block = sock.recv(length - len(output))
        if not block: raise EOFError('Peer closed')
        output.extend(block)
    return bytes(output)


def number(sock):
    result = 0
    for index in range(5):
        value = exact(sock, 1)[0]
        result |= (value & 127) << (7 * index)
        if value < 128: return result
    raise AssertionError('Oversized protocol varint')


def receive(sock):
    length = number(sock)
    require(0 < length <= 65536, 'Unexpected fixture frame size')
    return exact(sock, length)


def build_fixture(folder, artifact, java_home):
    classes = folder / 'classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-proc:none', '-encoding', 'UTF-8', '-cp', str(artifact),
                    '-d', str(classes), str(SOURCE)], check=True, timeout=45)
    result = folder / 'w08-lifecycle-i.jar'
    with zipfile.ZipFile(result, 'w', zipfile.ZIP_DEFLATED) as jar:
        contents = {path.relative_to(classes).as_posix(): path.read_bytes() for path in sorted(classes.rglob('*.class'))}
        contents['velocity-plugin.json'] = json.dumps({'id': 'las-w08-lifecycle-i', 'version': 'w08-i-throwaway',
            'main': 'com.las.w08lifecycle.W08LifecycleFixture'}).encode()
        for name, data in contents.items():
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = 0o644 << 16
            jar.writestr(entry, data)
    return result


def scenario(mode, parent, artifact, fixture, java_home, provenance, expect_abort=False):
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
    records, sockets, checks, error_lines = [], [], {}, []
    held_handles = {}
    started, condition = threading.Event(), threading.Condition()
    process = subprocess.Popen([str(java_home / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
        '-Dstderr.encoding=UTF-8', '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true',
        '-Dlas.w08.lifecycle.fixture=true', '-Dlas.w08.lifecycle.mode=' + mode,
        '-Dlas.w08.lifecycle.control=' + str(control), '-Dlas.w08.delivery.timeoutMs=200',
        '-Xms128m', '-Xmx256m', '-jar', str(folder / artifact.name)], cwd=folder,
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')

    def capture():
        with (folder / 'proxy-output.log').open('w', encoding='utf-8') as log:
            for line in process.stdout:
                log.write(line)
                log.flush()
                if 'Done (' in line: started.set()
                with condition:
                    if 'ERROR' in line: error_lines.append(line.strip())
                    for prefix in ('W08_I ', 'W08_GUARD ', 'W08_DELIVERY '):
                        if prefix + '{' in line:
                            records.append(json.loads(line.split(prefix, 1)[1]))
                    condition.notify_all()
    reader = threading.Thread(target=capture, daemon=True)
    reader.start()
    failure = None

    def matching(kind, **fields):
        return [record for record in records if record['kind'] == kind
                and all(record.get(key) == value for key, value in fields.items())]

    def wait_for(predicate, label, seconds=5):
        deadline = time.monotonic() + seconds
        with condition:
            while not predicate():
                require(process.poll() is None, 'Proxy exited while waiting: ' + label)
                remaining = deadline - time.monotonic()
                require(remaining > 0, 'Missing fixture condition: ' + label)
                condition.wait(min(remaining, 0.1))

    def connect(name):
        sock = socket.create_connection(('127.0.0.1', port), timeout=5)
        sock.settimeout(5)
        sockets.append(sock)
        packet(sock, b'\x00' + varint(758) + text('localhost') + struct.pack('>H', port) + b'\x02')
        packet(sock, b'\x00' + text(name))
        return sock

    def close_peer(sock):
        while sock.recv(4096): pass  # No packet bodies/authentication material are retained.

    def held(name):
        sock = connect(name)
        require(receive(sock)[0] == 1, 'Held online connection did not reach encryption request')
        wait_for(lambda: bool(matching('PRE', name=name)), name)
        handle = matching('PRE', name=name)[0]['snapshot']['handle']
        held_handles[sock] = handle
        return sock, handle

    def close_held(sock, handle):
        sock.close()
        wait_for(lambda: any(record['snapshot']['handle'] == handle and record['eventKind'] == 'CLOSED'
                             for record in matching('CALLBACK_TAIL')), 'held connection CLOSED tail')

    try:
        require(started.wait(45) and process.poll() is None, 'Lifecycle proxy did not start')
        wait_for(lambda: bool(matching('INVENTORY')), 'plugin inventory')
        require(matching('INVENTORY')[0]['plugins'] == ['las-w08-lifecycle-i', 'velocity'], 'Unexpected runtime plugin inventory')
        checks['onlyIndependentLifecycleFixtureLoaded'] = True
        if mode == 'registry':
            held_sockets = [held('W08IHold' + str(index).zfill(3)) for index in range(128)]
            handles = {handle for _, handle in held_sockets}
            require(len(handles) == 128, 'Native handles collided')
            checks['128DistinctActiveEncryptionWaits'] = True
            refusals = ('W08IOverflow', 'W08IOffFull') if expect_abort else ('W08IOverflow',)
            for name in refusals:
                before = {row['snapshot']['handle'] for row in matching('CALLBACK_TAIL', eventKind='CLOSED')}
                refused = connect(name)
                close_peer(refused)
                wait_for(lambda: any(row['snapshot']['handle'] not in before
                                     for row in matching('CALLBACK_TAIL', eventKind='CLOSED')), 'capacity-refused closure')
                closed = [row for row in matching('CALLBACK_TAIL', eventKind='CLOSED') if row['snapshot']['handle'] not in before]
                require(len(closed) == 1 and closed[0]['snapshot']['handle'] not in handles
                        and closed[0]['snapshot']['outcome'] == 'PENDING', 'Refused connection invented accepted native evidence')
                if expect_abort:
                    require(not matching('PRE', name=name) and not matching('LOGIN_ENTER', name=name)
                            and closed[0]['closeCause'] == 'OBSERVER_UNAVAILABLE', 'Rejected native tracking still dispatched PreLogin: ' + name)
                else:
                    wait_for(lambda: bool(matching('PRE', name=name)), 'capacity-refused PreLogin escape')
                    require(len(matching('PRE', name=name)) == 1 and not matching('LOGIN_ENTER', name=name),
                            'Capacity-refused callback surface changed')
            checks['RejectedOnlineAndOfflineStopBeforePreLogin' if expect_abort else 'CapacityRefusalPreLoginEscapeRecordedNotHidden'] = True
            require(not select.select([sock for sock, _ in held_sockets], [], [], 0)[0], 'Full registry closed existing held work')
            checks['129thRefusedExisting128RemainOpen'] = True
            close_held(*held_sockets.pop(0))
            replacement = held('W08IReplacement')
            require(replacement[1] not in handles, 'Replacement reused native handle')
            checks['FreedSlotReusedWithoutRestart'] = True
            for sock, handle in held_sockets + [replacement]: close_held(sock, handle)
            final = connect('W08IOffFinal')
            close_peer(final)
            wait_for(lambda: bool(matching('TARGET_REFUSED', name='W08IOffFinal')), 'post-capacity registration control')
            checks['PostCapacityRegistrationReachesIndependentTargetRefusal'] = True
        else:
            first = connect('W08IOffFirst')
            wait_for(lambda: bool(matching('LOGIN_ENTER', name='W08IOffFirst'))
                     and bool(matching('CALLBACK_ENTER', eventKind='RESULT')), 'held Login and native callback')
            if mode == 'late':
                wait_for(lambda: bool(matching('DELIVERY_FAILURE')), 'bounded native timeout')
                require(not matching('CALLBACK_LATE_EFFECT'), 'Callback effect happened before explicit release')
                (control / 'release-callback').write_text('released only after native timeout\n')
                wait_for(lambda: bool(matching('CALLBACK_LATE_EFFECT')) and bool(matching('CALLBACK_TAIL', eventKind='RESULT')),
                         'late effect and resumed event chain')
                checks['TimedOutCallbackStillExecutesAfterExplicitRelease'] = True
            else:
                wait_for(lambda: bool(matching('CALLBACK_THROW')) and bool(matching('CALLBACK_TAIL', eventKind='RESULT')),
                         'exception swallowed and later handler invoked')
                checks['ThrownObserverDoesNotAbortEventChain'] = True
            (control / 'release-login').write_text('released after observed callback outcome\n')
            close_peer(first)
            if mode == 'late':
                wait_for(lambda: bool(matching('REGISTRATION_GUARD')), 'post-timeout guard')
                require(all(not row['allowed'] and row['reason'] == 'OBSERVER_UNAVAILABLE' for row in matching('REGISTRATION_GUARD')),
                        'Late completion reopened native registration')
                for name in (('W08IAfter', 'W08IOffAfter') if expect_abort else ('W08IAfter',)):
                    after = connect(name)
                    close_peer(after)
                    require(not matching('PRE', name=name) and not matching('LOGIN_ENTER', name=name)
                            and not matching('TARGET_REFUSED'), 'Unhealthy work progressed')
                checks['LateCompletionDoesNotClearFailureLatch'] = True
            else:
                wait_for(lambda: bool(matching('TARGET_REFUSED', name='W08IOffFirst')), 'registration despite observer exception')
                after = connect('W08IOffAfter')
                close_peer(after)
                wait_for(lambda: bool(matching('TARGET_REFUSED', name='W08IOffAfter')), 'second healthy registration')
                require(len(matching('REGISTRATION_GUARD')) == 2 and all(row['allowed'] for row in matching('REGISTRATION_GUARD')),
                        'Observer exception unexpectedly latched native failure')
                checks['ExceptionAloneDoesNotLatchDeliveryUnhealthy'] = True
    except Exception as problem:
        failure = {'type': type(problem).__name__, 'message': str(problem)}
    finally:
        for sock in sockets:
            if mode == 'registry' and sock.fileno() != -1 and sock in held_handles and process.poll() is None:
                try: close_held(sock, held_handles[sock])
                except (AssertionError, OSError): sock.close()
            else: sock.close()
        if process.poll() is None:
            try:
                process.stdin.write('shutdown\n')
                process.stdin.flush()
                process.wait(timeout=15)
            except (subprocess.TimeoutExpired, BrokenPipeError):
                subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
                process.wait(timeout=5)
        reader.join(timeout=5)
        target.close()
    summary = next(iter(matching('SHUTDOWN_DELIVERY')), {})
    checks.update({'cleanShutdown': process.returncode == 0 and not reader.is_alive(),
        'summaryRecorded': bool(summary), 'noGateDeadline': not matching('GATE_DEADLINE'),
        'backendTcpZero': target.connections == 0,
        'boundedAndDrained': summary.get('drained') is True and summary.get('pending') == 0
                            and summary.get('remainingTracked') == 0 and summary.get('peakTracked', 999) <= 128,
        'nativeCountsReconcile': summary.get('produced', -1) == summary.get('delivered', 0) + summary.get('failed', 0) + summary.get('dropped', 0)})
    if mode == 'late':
        checks.update({'timeoutNotCancelledOrRedelivered': len(matching('CALLBACK_LATE_EFFECT')) == 1
                       and summary.get('failed') == 1 and summary.get('delivered') == 0 and summary.get('dropped') == (3 if expect_abort else 2),
                       'failureLatchRetained': summary.get('healthy') is False and summary.get('trackRejected') == (2 if expect_abort else 1),
                       'noUnexpectedHandlerError': not error_lines})
    elif mode == 'registry':
        checks.update({'exactRegistryBoundAndRecovery': summary.get('peakTracked') == 128 and summary.get('trackRejected') == (2 if expect_abort else 1),
                       'capacityRefusalNotGlobalFailure': summary.get('healthy') is True and summary.get('failed') == 0
                         and summary.get('overflow') == 0 and summary.get('dropped') == 0 and summary.get('produced') == (133 if expect_abort else 132),
                       'noUnexpectedHandlerError': not error_lines})
    else:
        checks.update({'callbackExceptionButNativeFutureCountedComplete': len(matching('CALLBACK_THROW')) == 1
                       and summary.get('healthy') is True and summary.get('failed') == 0 and summary.get('dropped') == 0
                       and summary.get('delivered') == 4,
                       'exactExpectedHandlerError': len(error_lines) == 1
                         and "Couldn't pass W08NativeObservationEvent to las-w08-lifecycle-i" in error_lines[0]})
    report = {'slice': 'W08-I actual native lifecycle boundaries', 'mode': mode, 'checks': checks,
        'passed': failure is None and all(checks.values()), 'failure': failure, 'summary': summary,
        'observations': records, 'handlerErrorLines': error_lines, 'backendTcpConnections': target.connections,
        'runtimeSha256': digest(folder / artifact.name), 'fixtureSha256': digest(fixture),
        'fixtureSourceSha256': digest(SOURCE), 'runnerSha256': digest(pathlib.Path(__file__)), 'provenance': provenance,
        'supportedProviderReady': False, 'expectNativePreLoginAbort': expect_abort,
        'knownGap': ('Listener exceptions are logged/swallowed; normal event-future completion is not successful consumer processing'
                     if mode.startswith('throw-') else 'Timeout does not cancel dispatched observer side effects'
                     if mode == 'late' else 'Required-consumer acknowledgement and broader native admission races remain unverified'
                     if expect_abort else 'Native track refusal closes the socket but does not abort PreLogin dispatch'),
        'scope': 'Synthetic local observer/control/registry; not durable acknowledgement, real login or admission'}
    path = folder / 'evidence.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(checks.values()),
                      'report': str(path), 'summary': summary, 'failure': failure}, indent=2), flush=True)
    require(report['passed'], 'Lifecycle boundary evidence failed; inspect ' + str(path))
    return {'mode': mode, 'checksPassed': len(checks), 'report': str(path), 'reportSha256': digest(path)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--mode', choices=('all', 'throw-sync', 'throw-async', 'late', 'registry'), default='all')
    parser.add_argument('--expect-prelogin-abort', action='store_true', help='Require online/offline refusal to stop before PreLogin (red on H)')
    parser.add_argument('--native-admission-build', action='store_true', help='Load the separate reviewed W08-J source build')
    args = parser.parse_args()
    require(not args.native_admission_build or args.expect_prelogin_abort, 'J regression requires strict early-abort assertions')
    if args.native_admission_build:
        from prepare_native_admission import load
        artifact, _, provenance = load(args.java_home)
    else: artifact, _, provenance = load_review(args.java_home)
    parent = ROOT / 'build/w08-probe' / ('native-lifecycle-i-' + str(uuid.uuid4()))
    parent.mkdir()
    fixture = build_fixture(parent, artifact, args.java_home)
    modes = ('throw-sync', 'throw-async', 'late', 'registry') if args.mode == 'all' else (args.mode,)
    results = [scenario(mode, parent, artifact, fixture, args.java_home, provenance, args.expect_prelogin_abort) for mode in modes]
    (parent / 'evidence.json').write_text(json.dumps({'slice': 'W08-I', 'passed': True, 'results': results,
        'runtimeSha256': digest(artifact), 'fixtureSha256': digest(fixture)}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': True, 'report': str(parent / 'evidence.json'), 'modes': len(results)}, indent=2))
