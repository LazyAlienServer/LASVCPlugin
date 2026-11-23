"""Actual native click-link -> generated browser page -> real BFF/PG -> native current-state read.

Explicit fixture SSO sessions only. No mocked business response, gameplay allow or production entry.
"""
import argparse
import http.client
import http.server
import json
import os
import pathlib
import queue
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.parse
import uuid

from run_real_login import ROOT, ADAPTER, SOURCE, LIMBO, CORE, compile_plugin, load, NativeTargetCounter, digest, free_port, require
from run_native_lifecycle_i import packet, varint, text, number, exact

MODES = ('first-binding', 'existing-owner', 'close-challenge', 'late-confirmed-read', 'lost-challenge-reply', 'expired-challenge')


class Browser:
    def __init__(self, node):
        worker = pathlib.Path(os.environ['LASLOG_W09_BROWSER_WORKER']).resolve(strict=True)
        self.process = subprocess.Popen([str(node), str(worker)], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding='utf-8')
        self.responses, self.errors = queue.Queue(maxsize=16), []
        def responses():
            for line in self.process.stdout:
                try: self.responses.put(json.loads(line), timeout=5)
                except (ValueError, queue.Full): self.errors.append('Invalid browser worker output'); return
        def errors():
            for _ in self.process.stderr:
                if len(self.errors) < 16: self.errors.append('Browser worker stderr')
        self.reader = threading.Thread(target=responses, daemon=True)
        self.stderr = threading.Thread(target=errors, daemon=True)
        self.reader.start(); self.stderr.start()
        try:
            require(self.responses.get(timeout=30).get('ready'), 'Browser worker not ready')
            self.call('login', owner='one'); self.call('login', owner='two')
        except BaseException:
            self.abort(); raise
    def call(self, action, **fields):
        self.process.stdin.write(json.dumps(dict(action=action, **fields)) + '\n'); self.process.stdin.flush()
        result = self.responses.get(timeout=20)
        require(result.get('ok'), 'Browser action failed: ' + json.dumps(result)); return result
    def state(self, connection): return self.call('state', id=connection)['state']
    def close(self):
        try: result = self.call('stop'); self.process.wait(timeout=15)
        except BaseException:
            self.abort(); raise
        self.reader.join(timeout=3); self.stderr.join(timeout=3)
        require(self.process.returncode == 0 and not result['unsafe'] and not self.errors, 'Browser worker did not stop cleanly/private')
        return result
    def abort(self):
        if self.process.poll() is None:
            self.process.stdin.close()
            try: self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                subprocess.run(['taskkill','/PID',str(self.process.pid),'/T','/F'],capture_output=True)
                self.process.wait(timeout=5)
        self.reader.join(timeout=3); self.stderr.join(timeout=3)


class Client:
    def __init__(self, port, name):
        self.socket = socket.create_connection(('127.0.0.1', port), timeout=5); self.socket.settimeout(10)
        self.links, self.confirmed, self.joined, self.failure = [], False, False, None
        self.writes = threading.Lock()
        self.send(b'\x00' + varint(758) + text('localhost') + struct.pack('>H', port) + b'\x02'); self.send(b'\x00' + text(name))
        self.thread = threading.Thread(target=self.read, daemon=True); self.thread.start()
    def send(self, body):
        with self.writes: packet(self.socket, body)
    def chat(self, value): self.send(b'\x03' + text(value))
    def read(self):
        login = True
        try:
            while True:
                length = number(self.socket); require(0 < length <= 2_097_152, 'Invalid native frame')
                body = exact(self.socket, length); ident = body[0]
                if login:
                    if ident == 2: login = False
                    elif ident in (0, 1): return
                elif ident == 0x21: self.send(b'\x0f' + body[1:])
                elif ident == 0x26: self.joined = True
                if b'W09-C identity confirmed' in body: self.confirmed = True
                if b'minecraft-confirm#token=' in body:
                    offset, size, shift = 1, 0, 0
                    while True:
                        byte = body[offset]; offset += 1; size |= (byte & 127) << shift
                        if byte < 128: break
                        shift += 7; require(shift <= 28, 'Invalid chat length')
                    require(size <= 32768, 'Oversized click component'); component = json.loads(body[offset:offset+size])
                    def visit(value):
                        if isinstance(value, dict):
                            for key, child in value.items():
                                if key in ('clickEvent', 'click_event') and isinstance(child, dict) and child.get('action') == 'open_url':
                                    url = child.get('value', child.get('url')); require(isinstance(url, str) and url.startswith(os.environ['LASLOG_W09_CONFIRMATION_ORIGIN'] + '/minecraft-confirm#token='), 'Unsafe native click link')
                                    require(len(self.links) < 8, 'Too many native links'); self.links.append(url)
                                else: visit(child)
                        elif isinstance(value, list):
                            for child in value: visit(child)
                    visit(component)
        except (EOFError, OSError): pass
        except Exception as error: self.failure = type(error).__name__
    def close(self):
        try: self.socket.shutdown(socket.SHUT_WR)
        except OSError: pass
        self.thread.join(timeout=3); self.socket.close(); self.thread.join(timeout=3)


class Relay:
    def __init__(self, mode):
        upstream = urllib.parse.urlsplit(os.environ['LASLOG_W09_BACKEND_URI']); self.entered, self.release = threading.Event(), threading.Event()
        self.rows, self.connections, self.gated = [], {}, False
        relay = self
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_GET(self): self.forward()
            def do_POST(self): self.forward()
            def forward(self):
                size = int(self.headers.get('Content-Length', 0)); require(size <= 32768, 'Oversized gateway command'); body = self.rfile.read(size)
                c = http.client.HTTPConnection(upstream.hostname, upstream.port, timeout=5)
                try:
                    c.request(self.command, self.path, body=body if size else None, headers={key: self.headers[key] for key in ('Authorization', 'Idempotency-Key', 'X-Operation-Id', 'Content-Type', 'Accept') if self.headers.get(key)})
                    response = c.getresponse(); data = response.read(65537); require(len(data) <= 65536, 'Oversized gateway response')
                    value = json.loads(data).get('data', {})
                    row = dict(method=self.command, path=self.path, status=response.status)
                    if self.path.endswith('/connections') and response.status == 201: relay.connections[value['nativeHandle']] = value['connectionId']
                    if self.path.endswith('/challenges') and response.status == 201:
                        row.update(challengeId=value['challengeId'], operationId=value['operationId'], delivery=value['secretDelivery'])
                    if self.path.endswith('/admissions'):
                        require(set(json.loads(body)) == {'transferId', 'transferSequence', 'targetServerId'}, 'Admission must not contain a ticket or caller-selected identity')
                        row.update(decision=value.get('decision'), reasonCode=value.get('reasonCode'))
                    relay.rows.append(row)
                    select = (mode == 'close-challenge' and self.path.endswith('/challenges')) or (mode == 'late-confirmed-read' and self.command == 'GET' and value.get('state') == 'IDENTITY_CONFIRMED')
                    if select and not relay.gated: relay.gated = True; relay.entered.set(); relay.release.wait(8)
                    if mode == 'lost-challenge-reply' and self.path.endswith('/challenges') and not relay.gated:
                        relay.gated = True; relay.entered.set(); self.close_connection = True; self.connection.shutdown(socket.SHUT_RDWR); self.connection.close(); return
                    self.send_response(response.status); self.send_header('Content-Type', response.getheader('Content-Type', 'application/json')); self.send_header('Content-Length', str(len(data))); self.end_headers()
                    try: self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError): pass
                finally: c.close()
        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler); self.thread = threading.Thread(target=self.server.serve_forever, daemon=True); self.thread.start()
        self.uri = f'http://127.0.0.1:{self.server.server_port}/api/v1/gateway/'
    def close(self): self.release.set(); self.server.shutdown(); self.server.server_close(); self.thread.join(timeout=3)


def scenario(mode, parent, artifact, plugin, java_home, browser):
    folder = parent / mode; plugins = folder / 'plugins'; plugins.mkdir(parents=True)
    for source in (plugin, LIMBO): shutil.copy2(source, plugins / source.name)
    shutil.copy2(artifact, folder / artifact.name)
    (plugins / 'bStats').mkdir(); (plugins / 'bStats/config.txt').write_text('enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
    (plugins / 'limboapi').mkdir(); (plugins / 'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
    target = NativeTargetCounter(); port = free_port(); relay = Relay(mode)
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
    process = subprocess.Popen([str(java_home / 'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true', '-Dlas.w08.consumer.owner=las-w09-login-b', '-Dlas.w08.delivery.timeoutMs=2000',
        '-Dlas.w09.login.fixture=true', '-Dlas.w09.binding=true', '-Dlas.w09.mode=' + mode, '-Xms128m', '-Xmx384m', '-jar', str(folder / artifact.name)],
        cwd=folder, env=dict(os.environ, LASLOG_W09_BACKEND_URI=relay.uri), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
    rows, errors, clients, checks = [], [], [], {}; started = threading.Event()
    def capture():
        with (folder / 'proxy-output.log').open('w', encoding='utf-8') as log:
            for line in process.stdout:
                log.write(line); log.flush()
                if 'Done (' in line: started.set()
                if 'ERROR' in line or 'Exception while' in line: errors.append(line.rstrip())
                for prefix in ('W09_B ', 'W08_DELIVERY ', 'W08_GUARD '):
                    if prefix + '{' in line: rows.append(json.loads(line.split(prefix, 1)[1]))
    reader = threading.Thread(target=capture, daemon=True); reader.start()
    def matching(kind, **fields): return [row for row in rows if row['kind'] == kind and all(row.get(k) == v for k, v in fields.items())]
    def wait(predicate, label, seconds=6):
        until = time.monotonic() + seconds
        while not predicate():
            require(process.poll() is None and time.monotonic() < until, 'Missing condition: ' + label); time.sleep(0.01)
    def link(client): wait(lambda: bool(client.links), 'actual click link on native wire'); require(client.joined and client.failure is None, 'Native client not valid'); return client.links[-1]
    def confirm(client, name):
        browser.call('open', url=link(client)); browser.call('inspect', name=name); browser.call('confirm')
    problem = None
    try:
        require(started.wait(45), 'Confirmation proxy not ready')
        name = 'W09BOffOne' if mode in ('first-binding', 'existing-owner', 'late-confirmed-read') else 'W09B' + {'close-challenge':'CloseLink','lost-challenge-reply':'LostLink','expired-challenge':'Expire'}[mode]
        client = Client(port, name); clients.append(client)
        if mode == 'close-challenge':
            require(relay.entered.wait(5), 'Challenge response not held'); client.close(); wait(lambda: bool(matching('NATIVE_END_ACKNOWLEDGED')), 'close before challenge reply'); relay.release.set()
            checks['lateChallengeNeverPresented'] = not client.links and not matching('CHALLENGE_LINK_PRESENTED')
        elif mode == 'lost-challenge-reply':
            require(relay.entered.wait(5), 'Challenge commit not observed'); wait(lambda: bool(matching('WAITING_READY')), 'first delivery becomes unknown')
            require(not client.links, 'Lost response must not deliver a link'); client.chat('/laslog-link retry'); wait(lambda: bool(matching('CHALLENGE_ACTION', needsReplacement=True)), 'exact explicit retry returns metadata')
            client.chat('/laslog-link replace'); confirm(client, name); wait(lambda: client.confirmed, 'replacement link confirmed')
            issued = [row for row in relay.rows if row['path'].endswith('/challenges')]
            checks['exactRetryThenExplicitReplacement'] = len(issued) == 3 and issued[0]['operationId'] == issued[1]['operationId'] and issued[0]['challengeId'] == issued[1]['challengeId'] and issued[2]['challengeId'] != issued[0]['challengeId'] and issued[1]['delivery'] == 'ALREADY_DELIVERED'
        else:
            url = link(client); handle = matching('PRE')[0]['handle']; connection = relay.connections[handle]
            checks['openingDidNotBind'] = not browser.state(connection)['confirmed']
            if mode == 'existing-owner':
                require(browser.state(connection)['requirement'] == 'CONFIRM_OFFLINE_CONNECTION', 'New offline connection skipped owner confirmation')
                browser.call('open', owner='two', url=url); browser.call('wrong-owner', owner='two'); checks['wrongOwnerDidNotConfirm'] = not browser.state(connection)['confirmed']
            browser.call('open', url=url); browser.call('inspect', name=name)
            checks['inspectionDidNotBind'] = not browser.state(connection)['confirmed']
            if mode == 'expired-challenge':
                browser.call('advance'); browser.call('expired'); checks['expiredChallengeDidNotConfirm'] = not browser.state(connection)['confirmed'] and not client.confirmed
            else:
                browser.call('confirm')
                if mode == 'late-confirmed-read':
                    require(relay.entered.wait(5), 'Confirmed read not held'); client.close(); wait(lambda: bool(matching('NATIVE_END_ACKNOWLEDGED')), 'old confirmed connection physically ended')
                    replacement = Client(port, name); clients.append(replacement); link(replacement); relay.release.set()
                    fresh = matching('PRE')[-1]['handle']; require(fresh != handle, 'Reconnect merged native handles')
                    checks['lateConfirmedReadCannotAdoptReconnect'] = not replacement.confirmed and not browser.state(relay.connections[fresh])['confirmed'] and not matching('SERVER_CONFIRMATION_OBSERVED', handle=handle)
                    confirm(replacement, name); wait(lambda: replacement.confirmed, 'fresh owner confirmation')
                else: wait(lambda: client.confirmed, 'browser confirmation observed on game wire')
                checks['browserCommittedIdentityOnly'] = browser.state(relay.connections[matching('PRE')[-1]['handle']])['confirmed']
        if mode not in ('close-challenge', 'expired-challenge'):
            clients[-1].chat('/laslog-enter game')
            handle = matching('PRE')[-1]['handle']
            wait(lambda: bool(matching('DIRECT_ADMISSION_RESULT', handle=handle, disposition='DENIED', reason='WHITELIST_REQUIRED')), 'real direct target denial after browser confirmation')
            checks['confirmedConnectionStillRequiresCurrentTargetAdmission'] = any(row['path'].endswith('/admissions') and row['status'] == 200 and row.get('decision') == 'DENY' and row.get('reasonCode') == 'WHITELIST_REQUIRED' for row in relay.rows)
        for client in clients: client.close()
        wait(lambda: len(matching('NATIVE_END_ACKNOWLEDGED')) == len(clients), 'all physical closes acknowledged')
    except Exception as error: problem = dict(type=type(error).__name__, message=str(error))
    finally:
        relay.release.set()
        for client in clients: client.close()
        if process.poll() is None:
            try: process.stdin.write('shutdown\n'); process.stdin.flush(); process.wait(timeout=20)
            except (subprocess.TimeoutExpired, BrokenPipeError): subprocess.run(['taskkill','/PID',str(process.pid()),'/T','/F'],capture_output=True); process.wait(timeout=5)
        reader.join(timeout=5); relay.close(); target.close()
    summary = next(iter(matching('SHUTDOWN_DELIVERY')), {})
    checks.update(noGameplayTcp=target.connections == 0, noProxyErrors=not errors,
        exactNativeInventory=bool(matching('INVENTORY', plugins=['las-w09-login-b','limboapi','velocity'])),
        allOwnProcessesStopped=process.returncode == 0 and not reader.is_alive() and all(not c.thread.is_alive() and c.failure is None for c in clients),
        nativeDeliveryHealthyDrained=summary.get('healthy') is True and summary.get('drained') is True and summary.get('pending') == 0,
        noNativeFactLoss=summary.get('produced',-1) == summary.get('delivered') == summary.get('requiredAcknowledged') and summary.get('failed') == summary.get('dropped') == 0,
        noFalseEndAcknowledgement=not matching('NATIVE_END_UNCONFIRMED') and not matching('NATIVE_FACT_END_UNCONFIRMED'),
        confirmationEffectsOnOwner=all(row.get('ownerThread') is True for row in matching('SERVER_CONFIRMATION_OBSERVED') + matching('CHALLENGE_LINK_PRESENTED')))
    report = dict(mode=mode, passed=problem is None and all(checks.values()), checks=checks, failure=problem, observations=rows, httpOperations=relay.rows,
        handles=[row['handle'] for row in matching('PRE')], proxyErrors=errors, gameplayTcp=target.connections)
    path = folder / 'evidence.json'; path.write_text(json.dumps(report,indent=2)+'\n'); print(json.dumps(dict(mode=mode,passed=report['passed'],report=str(path),failure=problem)),flush=True)
    require(report['passed'], 'Confirmation scenario failed: '+str(path)); return report


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__); parser.add_argument('--java-home',type=pathlib.Path,required=True); parser.add_argument('--node',type=pathlib.Path,required=True); parser.add_argument('--mode',choices=('all',)+MODES,default='all'); args=parser.parse_args()
    artifact, provenance=load(args.java_home); parent=ROOT/'build/w09-login'/('browser-native-'+str(uuid.uuid4())); parent.mkdir(parents=True)
    plugin=compile_plugin(parent,artifact,args.java_home)
    for source in (SOURCE,ADAPTER,pathlib.Path(__file__)):
        destination=parent/'sources'/source.relative_to(ROOT); destination.parent.mkdir(parents=True,exist_ok=True); shutil.copy2(source,destination)
    browser=Browser(args.node)
    try: results=[scenario(mode,parent,artifact,plugin,args.java_home,browser) for mode in MODES if args.mode in ('all',mode)]
    finally: browser_result=browser.close()
    evidence=dict(passed=True,results=results,browser=browser_result,provenance=provenance,coreSha256=digest(CORE),pluginSha256=digest(plugin),runnerSha256=digest(pathlib.Path(__file__)),scope='Real native/static-browser/BFF/PG business path; explicit fixture SSO login, no gameplay admission')
    path=parent/'evidence.json'; path.write_text(json.dumps(evidence,indent=2)+'\n'); print('W09_CONFIRMATION_RESULT '+str(path),flush=True)
