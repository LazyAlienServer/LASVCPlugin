"""W08-P actual new-flow coordinator/native/Limbo wiring, with explicit in-process service ports.

The ordinary plugin entry is not loaded. No real LASLOG/SSO service or gameplay backend is contacted.
"""
import argparse
import json
import os
import pathlib
import shutil
import socket
import struct
import subprocess
import threading
import time
import uuid
import zipfile
from prepare_login_adapter import load
from run import ROOT, NativeTargetCounter, digest, free_port, require
from run_native_lifecycle_i import varint, text, packet, exact, number

ADAPTER = ROOT / 'src/w08LoginAdapter/java/com/LZAlien/lASVCPlugin/w08login/NativeLoginAdapter.java'
FIXTURE = ROOT / 'tools/w08-probe/native-hook/login-p/LoginFlowFixture.java'
CORE = ROOT / 'build/libs/LASVCPlugin-1.0-SNAPSHOT-all.jar'
LIMBO = ROOT / 'ref/limboapi-1.1.27-SNAPSHOT.jar'
LIMBO_SHA = '1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18'
PROXY_SHA = '23f613dbb4264197763d3c06590f4bee2a966eddaa72f3d6ed6841f884ac45c0'
MODES = ('normal', 'confirm-denied', 'outcome-gate', 'close-route', 'close-outcome', 'close-registration',
         'pending-close', 'tamper', 'pre-denied', 'waiting-fail', 'outcome-timeout', 'twins', 'direct-uuid', 'reconnect', 'key-rejected')


def build_fixture(parent, artifact, java_home):
    require(digest(artifact) == PROXY_SHA, 'P runtime differs from the exact tested profile')
    require(digest(LIMBO) == LIMBO_SHA, 'Unsupported Limbo reference')
    classes = parent / 'classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-J-Duser.language=en', '-proc:none', '-encoding', 'UTF-8', '-cp',
                    os.pathsep.join(map(str, (artifact, CORE, LIMBO))), '-d', str(classes), str(ADAPTER), str(FIXTURE)], check=True, timeout=60)
    entries = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
    with zipfile.ZipFile(CORE) as jar:
        for name in jar.namelist():
            if name.startswith(('kotlin/', 'org/jetbrains/annotations/', 'com/LZAlien/lASVCPlugin/gateway/login/',
                                'com/LZAlien/lASVCPlugin/gateway/AdmissionRequest', 'com/LZAlien/lASVCPlugin/gateway/AdmissionResult',
                                'META-INF/LICENSE', 'META-INF/NOTICE', 'META-INF/licenses/', 'LICENSE', 'NOTICE')) and not name.endswith('/'):
                entries[name] = jar.read(name)
    entries['velocity-plugin.json'] = json.dumps({'id': 'las-w08-login-p', 'version': 'w08-p-new-flow-fixture',
        'main': 'com.las.w08login.LoginFlowFixture', 'dependencies': [{'id': 'limboapi', 'optional': False}]}).encode()
    result = parent / 'w08-login-p.jar'
    with zipfile.ZipFile(result, 'w', zipfile.ZIP_DEFLATED) as jar:
        for name, data in sorted(entries.items()):
            item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            item.compress_type = zipfile.ZIP_DEFLATED
            item.external_attr = 0o644 << 16
            jar.writestr(item, data)
    require('com/LZAlien/lASVCPlugin/LASVCPlugin.class' not in entries, 'Old entry bundled into P fixture')
    for source in (ADAPTER, FIXTURE, pathlib.Path(__file__), ROOT / 'tools/w08-probe/prepare_login_adapter.py'):
        destination = parent / 'sources' / source.relative_to(ROOT)
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, destination)
    return result


class Client:
    def __init__(self, port, name='W08POffOne', protocol=758, declared=None):
        self.socket = socket.create_connection(('127.0.0.1', port), timeout=5)
        self.socket.settimeout(10)
        self.packet_ids, self.failure = [], None
        self.received_confirmation = False
        self.received_join = False
        self.received_waiting = False
        packet(self.socket, b'\x00' + varint(protocol) + text('localhost') + struct.pack('>H', port) + b'\x02')
        body = b'\x00' + text(name)
        if protocol == 760: body += b'\x00'  # No signed key.
        if 760 <= protocol < 764: body += b'\x01' if declared else b'\x00'
        if declared: body += declared.bytes
        packet(self.socket, body)
        self.thread = threading.Thread(target=self.read, daemon=True)
        self.thread.start()

    def read(self):
        login = True
        try:
            while True:
                length = number(self.socket)
                require(0 < length <= 2_097_152, 'Unexpected P client frame size')
                body = exact(self.socket, length)
                # All inspected packet IDs are one-byte for these fixed protocols.
                ident = body[0]
                self.packet_ids.append(ident)
                if login:
                    if ident == 2: login = False
                    elif ident in (0, 1): return
                elif ident == 0x21:
                    packet(self.socket, b'\x0f' + body[1:])
                elif ident == 0x26: self.received_join = True
                if b'W08-P confirm in browser' in body: self.received_confirmation = True
                if b'W09-B awaiting confirmation service' in body: self.received_waiting = True
        except (EOFError, OSError):
            pass
        except Exception as failure:
            self.failure = str(failure)

    def close(self):
        # Half-close and drain server output before final close; unread Limbo chunks otherwise cause RST.
        try: self.socket.shutdown(socket.SHUT_WR)
        except OSError: pass
        self.thread.join(timeout=3)
        self.socket.close()
        self.thread.join(timeout=3)


def scenario(mode, parent, artifact, fixture, java_home, provenance):
    folder = parent / mode
    plugins, control = folder / 'plugins', folder / 'control'
    plugins.mkdir(parents=True)
    control.mkdir()
    shutil.copy2(fixture, plugins / fixture.name)
    shutil.copy2(LIMBO, plugins / LIMBO.name)
    shutil.copy2(artifact, folder / artifact.name)
    (plugins / 'bStats').mkdir()
    (plugins / 'bStats/config.txt').write_text('enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
    (plugins / 'limboapi').mkdir()
    (plugins / 'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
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
game = "127.0.0.1:{target.port}"
try = ["game"]
[forced-hosts]
"lobby.example.com" = ["game"]
"factions.example.com" = ["game"]
"minigames.example.com" = ["game"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = 30000
log-player-connections = false
''', encoding='utf-8')
    fixture_mode = 'close-route' if mode == 'direct-uuid' else mode
    process = subprocess.Popen([str(java_home / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true', '-Dlas.w08.consumer.owner=las-w08-login-p',
        '-Dlas.w08.delivery.timeoutMs=2000', '-Dlas.w08.login.fixture=true', '-Dlas.w08.login.mode=' + fixture_mode,
        '-Dlas.w08.login.control=' + str(control), '-Xms128m', '-Xmx384m', '-jar', str(folder / artifact.name)],
        cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
    rows, errors, clients, checks = [], [], [], {}
    started, condition = threading.Event(), threading.Condition()

    def capture():
        with (folder / 'proxy-output.log').open('w', encoding='utf-8') as output:
            for line in process.stdout:
                output.write(line)
                output.flush()
                if 'Done (' in line: started.set()
                with condition:
                    if 'ERROR' in line or 'Exception while' in line: errors.append(line.rstrip())
                    for prefix in ('W08_P ', 'W08_DELIVERY ', 'W08_GUARD '):
                        if prefix + '{' in line: rows.append(json.loads(line.split(prefix, 1)[1]))
                    condition.notify_all()
    reader = threading.Thread(target=capture, daemon=True)
    reader.start()

    def matching(kind, **fields):
        return [r for r in rows if r['kind'] == kind and all(r.get(k) == v for k, v in fields.items())]

    def wait(predicate, label, seconds=5):
        deadline = time.monotonic() + seconds
        with condition:
            while not predicate():
                require(process.poll() is None and time.monotonic() < deadline, 'Missing P condition: ' + label)
                condition.wait(0.01)

    def release(stage): (control / ('release-' + stage)).write_text('Explicit fixture service release\n')

    problem = None
    try:
        require(started.wait(45) and process.poll() is None, 'P proxy did not start')
        wait(lambda: bool(matching('INVENTORY')), 'fixture inventory')
        checks['isolatedInventory'] = matching('INVENTORY')[0]['plugins'] == ['las-w08-login-p', 'limboapi', 'velocity']
        if mode == 'key-rejected':
            subprocess.run([str(java_home / 'bin/javac.exe'), '-J-Duser.language=en', '-d', str(folder), str(ROOT / 'tools/w08-probe/WireClient.java')], check=True, timeout=30)
            wire = subprocess.run([str(java_home / 'bin/java.exe'), '-cp', str(folder), 'WireClient', str(port), '760', 'W08PKey', 'absent', 'secure-expired'],
                                  capture_output=True, text=True, timeout=15)
            wait(lambda: bool(matching('NATIVE_FACT', eventKind='CLOSED')), 'pre-PreLogin key failure consumed')
            checks['preLoginKeyRejectionHasNoFakeAttempt'] = wire.returncode == 0 and not matching('PRE') and not matching('ATTEMPT_REQUEST') and not matching('OUTCOME_REQUEST')
            checks['actualNativeKeyFailureStillConsumed'] = bool(matching('NATIVE_FACT', eventKind='RESULT', associated=False, outcome='CLIENT_PROTOCOL_OR_CRYPTO_REJECTED'))
        else:
            client = Client(port, protocol=764 if mode == 'direct-uuid' else 758,
                            declared=uuid.UUID('11111111-2222-3333-4444-555555555555') if mode == 'direct-uuid' else None)
            clients.append(client)
        if mode == 'key-rejected':
            pass
        elif mode == 'reconnect':
            wait(lambda: bool(matching('REGISTRATION_REQUEST')), 'old connection held registration')
            old = matching('PRE')[0]['handle']
            client.close()
            wait(lambda: bool(matching('PHYSICAL_CLOSED', handle=old)), 'old physical close')
            replacement = Client(port)
            clients.append(replacement)
            wait(lambda: bool(matching('CHALLENGE_PRESENTED')) and replacement.received_confirmation, 'same-name fresh connection reaches waiting')
            fresh = matching('PRE')[1]['handle']
            require(old != fresh, 'Reconnect reused physical native handle')
            release('registration')
            wait(lambda: bool(matching('REMOTE_END_REFERENCE', handle=old)), 'late old registration cleanup')
            checks['lateOldRegistrationNeverAdoptedByReconnect'] = not matching('LOGIN_READY', handle=old) and bool(matching('LOGIN_READY', handle=fresh)) and not matching('PHYSICAL_CLOSED', handle=fresh)
            replacement.close()
            wait(lambda: bool(matching('REMOTE_END_REFERENCE', handle=fresh)), 'fresh connection independently ended')
            checks['distinctServerConnectionsAndEndOperations'] = len({r['connectionId'] for r in matching('REMOTE_END_REFERENCE')}) == 2 and len({r['operationId'] for r in matching('REMOTE_END_REFERENCE')}) == 2
        elif mode == 'pre-denied':
            wait(lambda: bool(matching('NATIVE_FACT', eventKind='CLOSED')), 'denied physical close')
            checks['priorDenialCreatesNoAttempt'] = bool(matching('PRIOR_DENIAL')) and not matching('PRE') and not matching('ATTEMPT_REQUEST')
        elif mode == 'pending-close':
            wait(lambda: 1 in client.packet_ids, 'actual native encryption request')
            client.close()
            wait(lambda: bool(matching('PHYSICAL_CLOSED')) and bool(matching('NATIVE_FACT', eventKind='CLOSED')), 'pre-Player closure')
            checks['pendingCloseHasNoInventedIdentity'] = not matching('OUTCOME_REQUEST') and not matching('REGISTRATION_REQUEST') and bool(matching('NATIVE_FACT', eventKind='CLOSED', outcome='PENDING'))
        elif mode in ('close-route', 'close-outcome', 'close-registration', 'direct-uuid', 'twins'):
            stage = 'route' if mode in ('direct-uuid', 'twins') else mode[6:]
            entered = {'route': 'ATTEMPT_REQUEST', 'outcome': 'OUTCOME_REQUEST', 'registration': 'REGISTRATION_REQUEST'}[stage]
            wait(lambda: bool(matching(entered)), 'held service invocation')
            if mode == 'twins':
                clients.append(Client(port))
                wait(lambda: len(matching('ATTEMPT_REQUEST')) == 2, 'same-name second physical attempt')
                checks['sameNameDistinctPhysicalContexts'] = len({r['handle'] for r in matching('PRE')}) == 2
            (control / 'probe-owner').write_text('Owner pulse while service unresolved\n')
            wait(lambda: bool(matching('OWNER_PULSE', active=True, ownerThread=True)), 'native owner remains responsive')
            checks['serviceWaitDoesNotBlockPhysicalOwner'] = True
            for item in clients: item.close()
            wait(lambda: len(matching('PHYSICAL_CLOSED')) == len(clients), 'physical close BEFORE service release')
            checks['closeFencesBeforeDelayedServiceReturn'] = not matching('GATE_RETURN') and not matching('POST_REGISTERED')
            release(stage)
            wait(lambda: len(matching('GATE_RETURN', stage=stage)) == len(clients), 'late service reply')
            if stage == 'registration':
                wait(lambda: bool(matching('REMOTE_END_REFERENCE')), 'late valid registration ended')
                checks['lateRegistrationEndedNeverAdopted'] = not matching('LOGIN_READY') and len(matching('REMOTE_END_REFERENCE')) == 1
            else:
                time.sleep(0.1)
                checks['lateReplyCannotAdvanceLogin'] = not matching('REGISTRATION_REQUEST') and not matching('LOGIN_READY')
            if mode == 'direct-uuid':
                checks['directRequiredUuidPreservedAsClientHint'] = bool(matching('ATTEMPT_INPUT', source='CLIENT', declaredUuidPresent=True, protocol=764))
        elif mode == 'outcome-timeout':
            wait(lambda: bool(matching('OUTCOME_REQUEST')), 'held result backend')
            wait(lambda: bool(matching('PHYSICAL_CLOSED')), 'service timeout ends native connection')
            checks['timeoutDoesNotRegisterNativeOrBusiness'] = not matching('REGISTRATION_REQUEST') and not matching('POST_REGISTERED')
            release('outcome')
            wait(lambda: bool(matching('GATE_RETURN', stage='outcome')), 'unknown outcome late service return')
        elif mode == 'tamper':
            wait(lambda: bool(matching('LOGIN_REFUSED')) and bool(matching('PHYSICAL_CLOSED')), 'final identity mismatch rejection')
            checks['originalFactCannotAuthorizeMutatedProfile'] = bool(matching('PROFILE_TAMPERED')) and not matching('REGISTRATION_REQUEST') and not matching('POST_REGISTERED')
        else:
            if mode == 'outcome-gate':
                wait(lambda: bool(matching('OUTCOME_REQUEST')) and bool(matching('LOGIN_ENTER')), 'native result and final Login independently entered')
                checks['registrationWaitsForIndependentOutcome'] = not matching('REGISTRATION_REQUEST') and not matching('POST_REGISTERED') and not matching('CHALLENGE_REQUEST')
                (control / 'probe-owner').write_text('Owner pulse before outcome ACK\n')
                wait(lambda: bool(matching('OWNER_PULSE', active=True, ownerThread=True)), 'native owner pulse during result ACK')
                checks['outcomeWaitNonblocking'] = True
                release('outcome')
            if mode == 'waiting-fail':
                wait(lambda: bool(matching('PHYSICAL_CLOSED')) and bool(matching('REMOTE_END_REFERENCE')), 'configured waiting failure ends connection')
                checks['waitingFailureNeverFallsThrough'] = bool(matching('POST_REGISTERED')) and not matching('CHALLENGE_REQUEST') and not matching('ADMISSION_REQUEST')
            else:
                wait(lambda: bool(matching('CHALLENGE_PRESENTED')) and client.received_confirmation, 'real Limbo spawn and wire-received challenge presentation')
                checks['actualWireJoinAndConfirmationMessage'] = client.received_join and client.received_confirmation
                kinds = [r['kind'] for r in rows]
                checks['businessThenNativeRegistrationThenWaiting'] = all(kinds.index(a) < kinds.index(b) for a, b in (
                    ('OUTCOME_PORT_RETURN', 'REGISTRATION_REQUEST'), ('LOGIN_READY', 'POST_REGISTERED'),
                    ('POST_REGISTERED', 'WAITING_ENTER_REQUEST'), ('LIMBO_SPAWN', 'CHALLENGE_REQUEST'), ('CHALLENGE_REQUEST', 'CHALLENGE_PRESENTED')))
                checks['waitingRunsOnRegisteredPhysicalOwner'] = bool(matching('LIMBO_SPAWN', registered=True, ownerThread=True)) and bool(matching('LOGIN_READY', registered=False))
                checks['noAdmissionBeforeServerConfirmation'] = not matching('ADMISSION_REQUEST') and not matching('ADMISSION_DENIED')
                checks['waitingRemainsPhysicallyConnected'] = not matching('PHYSICAL_CLOSED')
                if mode == 'confirm-denied':
                    (control / 'confirm').write_text('Explicit fixture server confirmation; no real human claim\n')
                    wait(lambda: bool(matching('CONFIRMED_TARGET_RESULT', disposition='DENIED')), 'confirmation read then target denial')
                    checks['confirmationStillNeedsTargetAdmission'] = bool(matching('CONFIRMATION_READ')) and bool(matching('ADMISSION_REQUEST')) and bool(matching('ADMISSION_DENIED'))
                    checks['deniedTargetRetainsWaitingConnection'] = not matching('PHYSICAL_CLOSED') and bool(matching('WAITING_STATUS', reason='FIXTURE_NO_WHITELIST'))
                client.close()
                wait(lambda: bool(matching('REMOTE_END_REFERENCE')), 'registered physical close remote end')
    except Exception as failure:
        problem = {'type': type(failure).__name__, 'message': str(failure)}
    finally:
        for client in clients: client.close()
        for stage in ('route', 'outcome', 'registration'): release(stage)
        if process.poll() is None:
            try:
                process.stdin.write('shutdown\n')
                process.stdin.flush()
                process.wait(timeout=20)
            except (subprocess.TimeoutExpired, BrokenPipeError):
                subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
                process.wait(timeout=5)
        reader.join(timeout=5)
        target.close()
    summary = next(iter(matching('SHUTDOWN_DELIVERY')), {})
    checks.update({'cleanOwnProxyShutdown': process.returncode == 0 and not reader.is_alive(), 'noProxyErrors': not errors,
        'noGameplayTcp': target.connections == 0, 'noPermitWithoutAllow': not matching('TARGET_PERMIT_CLAIMED'),
        'allNativeAllowedRegistrationHasReceipt': all(not r['allowed'] or r.get('requiredResultConfirmed') for r in matching('REGISTRATION_GUARD')),
        'nativeDeliveryHealthyAndDrained': summary.get('healthy') is True and summary.get('drained') is True and summary.get('pending') == 0,
        'noUnexplainedFactLoss': summary.get('produced', -1) == summary.get('delivered') == summary.get('requiredAcknowledged') and summary.get('failed') == summary.get('dropped') == 0,
        'noFixtureGateDeadline': not matching('GATE_DEADLINE'), 'allClientsStopped': all(not c.thread.is_alive() and c.failure is None for c in clients),
        'allCoreNativeEffectsOwnerAffine': all(r.get('ownerThread', True) for r in rows if r['kind'] not in ('INVENTORY',))})
    report = {'phase': 'W08-P', 'mode': mode, 'passed': problem is None and all(checks.values()), 'failure': problem, 'checks': checks,
        'observations': rows, 'summary': summary, 'errorLines': errors, 'gameplayTcpConnections': target.connections,
        'runtimeSha256': digest(artifact), 'fixtureSha256': digest(fixture), 'coreArtifactSha256': digest(CORE),
        'adapterSourceSha256': digest(ADAPTER), 'fixtureSourceSha256': digest(FIXTURE), 'runnerSha256': digest(pathlib.Path(__file__)),
        'provenance': provenance, 'scope': 'Actual experimental native adapter + main coordinator + original Limbo; in-process service ports, no real LASLOG/SSO or gameplay ALLOW'}
    path = folder / 'evidence.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(bool(v) for v in checks.values()), 'report': str(path), 'failure': problem}, indent=2), flush=True)
    require(report['passed'], 'P adapter scenario failed; inspect ' + str(path))
    return {'mode': mode, 'checksPassed': len(checks), 'report': str(path), 'sha256': digest(path)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--mode', choices=('all',) + MODES, default='all')
    args = parser.parse_args()
    artifact, provenance = load(args.java_home)
    parent = ROOT / 'build/w08-probe' / ('native-login-p-run-' + str(uuid.uuid4()))
    parent.mkdir()
    fixture = build_fixture(parent, artifact, args.java_home)
    results = [scenario(mode, parent, artifact, fixture, args.java_home, provenance) for mode in MODES if args.mode == 'all' or args.mode == mode]
    path = parent / 'evidence.json'
    path.write_text(json.dumps({'phase': 'W08-P', 'passed': True, 'results': results, 'runtimeSha256': digest(artifact),
        'fixtureSha256': digest(fixture)}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': True, 'modes': len(results), 'report': str(path)}, indent=2))
