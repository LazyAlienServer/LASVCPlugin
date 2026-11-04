"""Real main backend/core/native adapter integration. Backend URI/ephemeral key arrive only through environment.

Called by LASLOG's isolated verifyGatewayNativeFlow task with an actual HTTP/PostgreSQL application.
"""
import argparse
import http.client
import http.server
import json
import os
import pathlib
import shutil
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
import uuid
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/w08-probe'))
from prepare_login_adapter import load
from run import NativeTargetCounter, digest, free_port, require
from run_login_adapter import Client

ADAPTER = ROOT / 'src/w08LoginAdapter/java/com/LZAlien/lASVCPlugin/w08login/NativeLoginAdapter.java'
SOURCE = pathlib.Path(__file__).with_name('RealLoginFlow.java')
CORE = ROOT / 'build/libs/LASVCPlugin-1.0-SNAPSHOT-all.jar'
LIMBO = ROOT / 'ref/limboapi-1.1.27-SNAPSHOT.jar'
MODES = ('normal', 'close-before-attempt', 'close-routing', 'close-outcome', 'close-registration', 'tamper', 'reconnect', 'profile-unavailable', 'lost-outcome-reply', 'lost-registration-reply')


def compile_plugin(parent, artifact, java_home):
    require(digest(artifact) == '23f613dbb4264197763d3c06590f4bee2a966eddaa72f3d6ed6841f884ac45c0', 'Unsupported native provider')
    require(digest(LIMBO) == '1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18', 'Unsupported Limbo')
    classes = parent / 'classes'; classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-J-Duser.language=en', '-proc:none', '-encoding', 'UTF-8', '-cp', os.pathsep.join(map(str, (artifact, CORE, LIMBO))), '-d', str(classes), str(ADAPTER), str(SOURCE)], check=True, timeout=60)
    entries = {p.relative_to(classes).as_posix(): p.read_bytes() for p in classes.rglob('*.class')}
    with zipfile.ZipFile(CORE) as source:
        for name in source.namelist():
            if name.startswith(('kotlin/', 'org/jetbrains/annotations/', 'com/LZAlien/lASVCPlugin/gateway/login/', 'com/LZAlien/lASVCPlugin/gateway/GatewayHttpTransport',
                                'com/LZAlien/lASVCPlugin/gateway/AdmissionRequest', 'com/LZAlien/lASVCPlugin/gateway/AdmissionResult', 'com/LZAlien/lASVCPlugin/libs/gson/', 'META-INF/LICENSE', 'META-INF/NOTICE', 'LICENSE', 'NOTICE')) and not name.endswith('/'):
                entries[name] = source.read(name)
    entries['velocity-plugin.json'] = json.dumps({'id': 'las-w09-login-b', 'version': 'w09-b-real-backend-integration', 'main': 'com.las.w09login.RealLoginFlow', 'dependencies': [{'id': 'limboapi', 'optional': False}]}).encode()
    path = parent / 'w09-real-login.jar'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as jar:
        for name, content in sorted(entries.items()):
            item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0)); item.compress_type = zipfile.ZIP_DEFLATED; item.external_attr = 0o644 << 16
            jar.writestr(item, content)
    require('com/LZAlien/lASVCPlugin/LASVCPlugin.class' not in entries, 'Ordinary entry leaked into integration')
    return path


class Relay:
    def __init__(self, target, mode):
        parsed = urllib.parse.urlsplit(target)
        require(parsed.scheme == 'http' and parsed.hostname == '127.0.0.1' and parsed.path == '/api/v1/gateway/', 'Loopback real backend URI required')
        self.entered, self.release = threading.Event(), threading.Event()
        self.rows, self.gated = [], False
        relay = self
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_GET(self): self.forward()
            def do_POST(self): self.forward()
            def forward(self):
                size = int(self.headers.get('Content-Length', '0'))
                require(size <= 32768, 'Oversized integration request')
                body = self.rfile.read(size)
                selected = (mode in ('close-before-attempt', 'close-routing') and self.path.endswith('/login-attempts')) or (mode == 'close-outcome' and self.path.endswith('/outcome')) or (mode in ('close-registration', 'reconnect') and self.path.endswith('/connections'))
                gate = selected and not relay.gated
                if gate: relay.gated = True
                if gate and mode == 'close-before-attempt': relay.entered.set(); relay.release.wait(8)
                connection = http.client.HTTPConnection(parsed.hostname, parsed.port, timeout=5)
                try:
                    headers = {name: self.headers[name] for name in ('Authorization', 'Idempotency-Key', 'X-Operation-Id', 'Content-Type', 'Accept') if self.headers.get(name)}
                    connection.request(self.command, self.path, body=body if size else None, headers=headers)
                    response = connection.getresponse(); data = response.read(65537); require(len(data) <= 65536, 'Oversized real response')
                    relay.rows.append({'method': self.command, 'path': self.path, 'status': response.status})
                    lost = (mode == 'lost-outcome-reply' and self.path.endswith('/outcome')) or (mode == 'lost-registration-reply' and self.path.endswith('/connections'))
                    if lost:
                        # The real application already committed; deliberately lose every response for this operation.
                        self.close_connection = True
                        self.connection.shutdown(socket.SHUT_RDWR); self.connection.close()
                        return
                    if gate and mode != 'close-before-attempt': relay.entered.set(); relay.release.wait(8)
                    self.send_response(response.status); self.send_header('Content-Type', response.getheader('Content-Type', 'application/json')); self.send_header('Content-Length', str(len(data))); self.end_headers()
                    try: self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError): pass
                finally: connection.close()
        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True); self.thread.start()
        self.uri = f'http://127.0.0.1:{self.server.server_port}/api/v1/gateway/'
    def close(self): self.release.set(); self.server.shutdown(); self.server.server_close(); self.thread.join(timeout=3)


def scenario(mode, parent, artifact, plugin, java_home):
    folder = parent / mode; plugins = folder / 'plugins'; plugins.mkdir(parents=True)
    for source in (plugin, LIMBO): shutil.copy2(source, plugins / source.name)
    shutil.copy2(artifact, folder / artifact.name)
    (plugins / 'bStats').mkdir(); (plugins / 'bStats/config.txt').write_text('enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
    (plugins / 'limboapi').mkdir(); (plugins / 'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
    target = NativeTargetCounter(); port = free_port(); relay = Relay(os.environ['LASLOG_W09_BACKEND_URI'], mode)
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
''')
    env = dict(os.environ, LASLOG_W09_BACKEND_URI=relay.uri)
    process = subprocess.Popen([str(java_home / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true', '-Dlas.w08.consumer.owner=las-w09-login-b', '-Dlas.w08.delivery.timeoutMs=2000',
        '-Dlas.w09.login.fixture=true', '-Dlas.w09.mode=' + mode, '-Xms128m', '-Xmx384m', '-jar', str(folder / artifact.name)],
        cwd=folder, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
    rows, errors, clients, checks = [], [], [], {}; started = threading.Event(); condition = threading.Condition()
    def capture():
        with (folder / 'proxy-output.log').open('w', encoding='utf-8') as output:
            for line in process.stdout:
                output.write(line); output.flush()
                if 'Done (' in line: started.set()
                with condition:
                    if 'ERROR' in line or 'Exception while' in line: errors.append(line.rstrip())
                    for prefix in ('W09_B ', 'W08_DELIVERY ', 'W08_GUARD '):
                        if prefix + '{' in line: rows.append(json.loads(line.split(prefix, 1)[1]))
                    condition.notify_all()
    reader = threading.Thread(target=capture, daemon=True); reader.start()
    def matching(kind, **values): return [r for r in rows if r['kind'] == kind and all(r.get(k) == v for k, v in values.items())]
    def wait(predicate, label, seconds=6):
        deadline = time.monotonic() + seconds
        with condition:
            while not predicate():
                require(process.poll() is None and time.monotonic() < deadline, 'Missing real-flow condition: ' + label); condition.wait(0.01)
    problem = None
    try:
        require(started.wait(45), 'Real-flow proxy did not start')
        client = Client(port, name='W09BFail' if mode == 'profile-unavailable' else 'W09BOffOne'); clients.append(client)
        if mode in ('normal', 'reconnect'):
            if mode == 'reconnect':
                require(relay.entered.wait(5), 'Registration relay never held'); client.close()
                wait(lambda: bool(matching('NATIVE_END_ACKNOWLEDGED')), 'old physical handle fenced before replay')
                replacement = Client(port, name='W09BOffOne'); clients.append(replacement)
                wait(lambda: bool(matching('WAITING_SPAWN')) and replacement.received_waiting, 'same-name replacement reaches real registration and wire waiting')
                fresh = matching('WAITING_SPAWN')[0]['handle']; old = matching('PRE')[0]['handle']; require(fresh != old, 'Same-name handles merged')
                checks['sameNameOldAndFreshContextSeparated'] = not matching('LOGIN_READY', handle=old) and bool(matching('LOGIN_READY', handle=fresh))
                relay.release.set()
            else: wait(lambda: bool(matching('WAITING_SPAWN')) and client.received_waiting, 'post-registration real Limbo and wire waiting')
            checks['actualWireJoinAndWaitingStatus'] = clients[-1].received_join and clients[-1].received_waiting
            checks['actualBackendRegistrationThenNativeRegistration'] = bool(matching('LOGIN_READY', registered=False)) and bool(matching('POST_REGISTERED', registered=True)) and bool(matching('WAITING_SPAWN', ownerThread=True, registered=True))
        elif mode in ('close-before-attempt', 'close-routing', 'close-outcome', 'close-registration'):
            require(relay.entered.wait(5), 'Real HTTP boundary not held'); client.close()
            wait(lambda: bool(matching('NATIVE_END_ACKNOWLEDGED')), 'independent physical-close HTTP before held response')
            checks['physicalCloseAcknowledgedBeforeHeldHttpReturn'] = not matching('POST_REGISTERED')
            relay.release.set()
        elif mode == 'tamper':
            wait(lambda: bool(matching('LOGIN_REFUSED')) and bool(matching('NATIVE_END_ACKNOWLEDGED')), 'mutated final identity closed')
            checks['mutatedProfileNeverRegistered'] = bool(matching('PROFILE_TAMPERED')) and not matching('POST_REGISTERED')
        elif mode == 'profile-unavailable':
            wait(lambda: bool(matching('ROUTE_ENDED')) and bool(matching('NATIVE_END_ACKNOWLEDGED')), 'unavailable profile fails closed')
            checks['lookupFailureHasNoNativeIdentityOrConnection'] = not matching('OUTCOME_ACCEPTED') and not matching('LOGIN_READY')
        elif mode in ('lost-outcome-reply', 'lost-registration-reply'):
            wait(lambda: bool(matching('NATIVE_END_ACKNOWLEDGED')), 'committed response loss closes by physical handle')
            checks['lostCommittedReplyCannotAdvanceNativeRegistration'] = not matching('POST_REGISTERED') and not matching('LOGIN_READY')
            suffix = '/outcome' if mode == 'lost-outcome-reply' else '/connections'
            checks['realCommitObservedBeforeLostReply'] = any(row['path'].endswith(suffix) and row['status'] in (200, 201) for row in relay.rows)
        if mode not in ('profile-unavailable', 'normal', 'tamper'): wait(lambda: any(row['path'].endswith('/login-attempts') for row in relay.rows), 'attempt actually reaches real HTTP app')
        for item in clients: item.close()
        wait(lambda: len(matching('NATIVE_END_ACKNOWLEDGED')) == len(clients), 'all physical closes acknowledged')
        wait(lambda: any(row['path'].endswith('/end') for row in relay.rows), 'real HTTP close receipt')
        time.sleep(0.1)
    except Exception as failure: problem = {'type': type(failure).__name__, 'message': str(failure)}
    finally:
        relay.release.set()
        for client in clients: client.close()
        if process.poll() is None:
            try: process.stdin.write('shutdown\n'); process.stdin.flush(); process.wait(timeout=20)
            except (subprocess.TimeoutExpired, BrokenPipeError): subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True); process.wait(timeout=5)
        reader.join(timeout=5); relay.close(); target.close()
    summary = next(iter(matching('SHUTDOWN_DELIVERY')), {})
    checks.update({'exactInventory': bool(matching('INVENTORY', plugins=['las-w09-login-b', 'limboapi', 'velocity'])),
        'allOwnProcessesAndClientsStopped': process.returncode == 0 and not reader.is_alive() and all(not c.thread.is_alive() and c.failure is None for c in clients),
        'noProxyErrors': not errors, 'noGameplayTcp': target.connections == 0,
        'noUnconfirmedNativeEnd': not matching('NATIVE_END_UNCONFIRMED') and not matching('NATIVE_FACT_END_UNCONFIRMED'),
        'healthyDrainedNativeDelivery': summary.get('healthy') is True and summary.get('drained') is True and summary.get('pending') == 0,
        'noNativeFactLoss': summary.get('produced', -1) == summary.get('delivered') == summary.get('requiredAcknowledged') and summary.get('failed') == summary.get('dropped') == 0,
        'realBackendAttemptRequest': any(row['path'].endswith('/login-attempts') for row in relay.rows),
        'everyAllowedNativeRegistrationHasOwnReceipt': all(not r['allowed'] or r.get('requiredResultConfirmed') is True for r in matching('REGISTRATION_GUARD'))})
    report = {'phase': 'W09-B-real-backend', 'mode': mode, 'passed': problem is None and all(checks.values()), 'failure': problem, 'checks': checks,
        'observations': rows, 'httpOperations': relay.rows, 'summary': summary, 'proxyErrors': errors, 'gameplayTcp': target.connections,
        'runtimeSha256': digest(artifact), 'pluginSha256': digest(plugin), 'coreSha256': digest(CORE), 'runnerSha256': digest(pathlib.Path(__file__)),
        'scope': 'Actual main HTTP/PG backend and HTTP client/native core; official name lookup fixture, no real account/browser binding/admission ALLOW'}
    path = folder / 'evidence.json'; path.write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(checks.values()), 'report': str(path), 'failure': problem}), flush=True)
    require(report['passed'], 'Real native/backend integration failed: ' + str(path))
    return {'mode': mode, 'report': str(path), 'sha256': digest(path), 'handles': [r['handle'] for r in matching('PRE')]}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__); parser.add_argument('--java-home', type=pathlib.Path, required=True); parser.add_argument('--mode', choices=('all',) + MODES, default='all'); args = parser.parse_args()
    require(os.environ.get('LASLOG_W09_GATEWAY_CREDENTIAL') and os.environ.get('LASLOG_W09_BACKEND_URI'), 'Explicit real backend environment required')
    artifact, provenance = load(args.java_home)
    parent = ROOT / 'build/w09-login' / ('real-native-' + str(uuid.uuid4())); parent.mkdir(parents=True)
    plugin = compile_plugin(parent, artifact, args.java_home)
    for source in (SOURCE, ADAPTER, pathlib.Path(__file__)):
        destination = parent / 'sources' / source.relative_to(ROOT); destination.parent.mkdir(parents=True, exist_ok=True); shutil.copy2(source, destination)
    results = [scenario(mode, parent, artifact, plugin, args.java_home) for mode in MODES if args.mode == 'all' or args.mode == mode]
    path = parent / 'evidence.json'; path.write_text(json.dumps({'phase': 'W09-B-real-backend', 'passed': True, 'results': results, 'provenance': provenance}, indent=2) + '\n')
    print('W09_RESULT ' + str(path), flush=True)
