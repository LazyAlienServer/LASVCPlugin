"""W08-G actual-source-built proxy: pre-Player secure-profile rejection and physical read timeout.

Synthetic RSA keys/signatures only. No credentials, real accounts or external session service.
"""
import argparse
import http.server
import json
import pathlib
import queue
import shutil
import subprocess
import threading
import time
import uuid
from prepare_native_source import load
from run import ROOT, HINT, digest, free_port, require


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', required=True, type=pathlib.Path)
    args = parser.parse_args()
    artifact, observer, manifest = load()
    require(manifest.get('validationEnabled'), 'Prepare strict source build before security probe')
    java = args.java_home / 'bin/java.exe'
    run = ROOT / 'build/w08-probe' / ('native-security-' + str(uuid.uuid4()))
    plugins = run / 'plugins'
    plugins.mkdir(parents=True)
    shutil.copy2(artifact, run / artifact.name)
    shutil.copy2(observer, plugins / observer.name)
    probe = ROOT / 'build/libs/LASVCPlugin-1.0-SNAPSHOT-w08-probe.jar'
    shutil.copy2(probe, plugins / probe.name)
    (plugins / 'bStats').mkdir()
    (plugins / 'bStats/config.txt').write_text('enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
    port = free_port()
    (run / 'velocity.toml').write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{port}"
online-mode = true
force-key-authentication = true
player-info-forwarding-mode = "NONE"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
unused = "127.0.0.1:1"
try = ["unused"]
[forced-hosts]
"lobby.example.com" = ["unused"]
"factions.example.com" = ["unused"]
"minigames.example.com" = ["unused"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = 1000
log-player-connections = false
''', encoding='utf-8')
    subprocess.run([str(args.java_home / 'bin/javac.exe'), '-d', str(run), str(ROOT / 'tools/w08-probe/WireClient.java')],
                   check=True, timeout=30)
    http_calls = []

    class NoSessionRequests(http.server.BaseHTTPRequestHandler):
        def log_message(self, *_): pass
        def do_GET(self):
            http_calls.append('UNEXPECTED_REQUEST')  # Never retain the URL/auth query.
            self.send_response(503)
            self.end_headers()

    service = http.server.ThreadingHTTPServer(('127.0.0.1', 0), NoSessionRequests)
    service_thread = threading.Thread(target=service.serve_forever, daemon=True)
    service_thread.start()
    records, public, clients = [], [], []
    lines = queue.Queue()
    process = subprocess.Popen([str(java), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-Dlas.w08.probe=true', '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true', '-Dauth.forceSecureProfiles=true',
        f'-Dmojang.sessionserver=http://127.0.0.1:{service.server_port}/hasJoined', '-Xms128m', '-Xmx256m',
        '-jar', str(run / artifact.name)], cwd=run, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')

    def capture():
        with (run / 'proxy-output.log').open('w', encoding='utf-8') as output:
            for line in process.stdout:
                output.write(line)
                output.flush()
                lines.put(line)
                for prefix, collection in (('W08_NATIVE ', records), ('W08_DELIVERY ', records), ('W08 ', public)):
                    if prefix + '{' in line:
                        collection.append(json.loads(line.split(prefix, 1)[1]))
    reader = threading.Thread(target=capture, daemon=True)
    reader.start()
    failure = None
    checks = {}
    accepted_handles = set()
    try:
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            require(process.poll() is None, 'Security fixture proxy exited before startup')
            try:
                if 'Done (' in lines.get(timeout=0.2): break
            except queue.Empty: pass
        else: raise AssertionError('Security fixture did not start')

        for name, action in (('W08KeyMissing', 'abort'), ('W08KeyExpired', 'secure-expired'), ('W08KeyBadSig', 'secure-badsig')):
            begin = len(records)
            result = subprocess.run([str(java), '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', str(run),
                'WireClient', str(port), '760', name, HINT, action], capture_output=True, text=True, encoding='utf-8', timeout=12)
            clients.append({'name': name, 'exit': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr})
            require(result.returncode == 0 and 'LOGIN_DENIED' in result.stdout, 'Secure-profile rejection missing ' + name)
            deadline = time.monotonic() + 3
            while not any(r['kind'] == 'CLOSED' for r in records[begin:]):
                require(time.monotonic() < deadline, 'Missing secure-profile native close ' + name)
                time.sleep(0.01)
            events = [r for r in records[begin:] if r['kind'] in ('RESULT', 'CLOSED')]
            require(len(events) == 2 and {r['snapshot']['sequence'] for r in events} == {1, 2}, 'Secure native sequence differs')
            handles = {r['snapshot']['handle'] for r in events}
            require(len(handles) == 1 and not (handles & accepted_handles), 'Native handle reused across pre-login rejection')
            accepted_handles.update(handles)
            require(all(r['snapshot']['outcome'] == 'CLIENT_PROTOCOL_OR_CRYPTO_REJECTED' for r in events), 'Secure result misclassified')
            require(not any(r.get('name') == name for r in public if r['kind'] in ('PRE_LOGIN', 'LOGIN', 'PROFILE_ORIGINAL', 'PLAYER_DISCONNECT')),
                    'Pre-validation secure-profile failure invented a normal public attempt/Player')
            checks[name + 'RejectedBeforePreLogin'] = True

        begin = len(records)
        result = subprocess.run([str(java), '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', str(run),
            'WireClient', str(port), '758', 'W08ReadTimeout', 'absent', 'read-timeout'], capture_output=True,
            text=True, encoding='utf-8', timeout=8)
        clients.append({'name': 'W08ReadTimeout', 'exit': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr})
        require(result.returncode == 0 and 'SERVER_READ_TIMEOUT_CLOSED' in result.stdout, 'Server did not close idle encryption request')
        deadline = time.monotonic() + 3
        while not any(r['kind'] == 'CLOSED' for r in records[begin:]):
            require(time.monotonic() < deadline, 'Read-timeout native close missing')
            time.sleep(0.01)
        events = [r for r in records[begin:] if r['kind'] in ('RESULT', 'CLOSED')]
        require(len(events) == 1 and events[0]['kind'] == 'CLOSED' and events[0]['snapshot']['outcome'] == 'PENDING'
                and events[0]['closeCause'] == 'READ_TIMEOUT', 'Physical timeout fabricated authentication failure')
        checks['physicalReadTimeoutIsClosureOnly'] = True
        checks['noSessionRequest'] = not http_calls
    except Exception as error:
        failure = {'type': type(error).__name__, 'message': str(error)}
    finally:
        if process.poll() is None:
            process.stdin.write('shutdown\n')
            process.stdin.flush()
            try: process.wait(timeout=12)
            except subprocess.TimeoutExpired: process.terminate(); process.wait(timeout=5)
        reader.join(timeout=5)
        service.shutdown()
        service.server_close()
        summary = next((r for r in records if r['kind'] == 'SHUTDOWN_DELIVERY'), {})
        checks.update({'cleanShutdown': process.returncode == 0, 'allEventsCompleted': summary.get('healthy') is True
            and summary.get('produced') == 7 and summary.get('delivered') == 7 and summary.get('pending') == 0
            and summary.get('remainingTracked') == 0, 'noNormalPlayerFromSecureCases': not any(r['kind'] == 'LOGIN' for r in public)})
        report = {'slice': 'W08-G secure-profile and physical timeout', 'passed': failure is None and all(checks.values()),
            'checks': checks, 'failure': failure, 'clients': clients, 'nativeObservations': records, 'publicObservations': public,
            'manifest': manifest, 'summary': summary, 'sessionRequests': len(http_calls), 'runnerSha256': digest(pathlib.Path(__file__)),
            'scope': 'Synthetic invalid secure profiles and one server-side idle read timeout, not valid signed account authentication'}
        output = run / 'evidence.json'
        output.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
        print(json.dumps({'report': str(output), 'passed': report['passed'], 'checks': checks, 'summary': summary, 'failure': failure}, indent=2))
    require(report['passed'], 'Source-built secure-profile experiment failed')


if __name__ == '__main__': main()
