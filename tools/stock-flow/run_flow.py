"""Run the LASLOG browser/PG fixture against official Velocity and two actual Paper targets."""
import argparse
from contextlib import ExitStack, contextmanager
import hashlib
import http.client
import json
import os
from pathlib import Path, PurePosixPath
import queue
import re
import secrets
import shutil
import socket
import subprocess
import threading
import time
from urllib.parse import urlsplit
import uuid

ROOT = Path(__file__).resolve().parents[2]
LIBS = ROOT / 'build/libs'
PLUGIN_ARTIFACT_PREFIX = 'LASVCPlugin-1.1.0-rc.2'
REF = ROOT / 'ref'
CLIENT = Path(__file__).with_name('transfer-client.cjs')
NAME = 'StockPaperFlow'
RESERVED_PORTS = {9000, 8090, 3443, 54329, 54330, 25565, 25566, 25567, 13000, 18090, 18091}
VELOCITY_SHA = 'bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d'
PAPER_SHA = '059d00bbce0fa1707739618b3276f5c80b9655dc0f964306fa799a9c7cb01cc2'
LIMBO_SHA = '1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18'
VIA = {'ViaVersion-5.11.1-SNAPSHOT.jar': 'c40e43397d83de8a715e5763556cad7377b9efd94a1b2ea8ffce0fb46de4e15a',
       'ViaBackwards-5.11.1-SNAPSHOT.jar': 'ad45b4cca1c246a489a9c38fe7cb39f9718af17149b3bfd0468051d9a2404951'}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def pinned(path, expected):
    require(re.fullmatch('[a-f0-9]{64}', expected) and path.is_file(), f'Missing artifact or invalid pin: {path.name}')
    with path.open('rb') as stream:
        require(hashlib.file_digest(stream, 'sha256').hexdigest() == expected, f'Artifact checksum mismatch: {path.name}')
    return path.resolve()


def wait_for(predicate, step, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = predicate()
        if result:
            return result
        time.sleep(0.2)
    raise RuntimeError(step)


def free_port(taken):
    while True:
        with socket.socket() as server:
            server.bind(('127.0.0.1', 0))
            port = server.getsockname()[1]
        if port not in taken:
            taken.add(port)
            return port


class JsonPeer:
    def __init__(self, argv, env):
        self.process = subprocess.Popen(argv, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding='utf-8')
        self.results = queue.Queue()
        self.reader = threading.Thread(target=self.read, daemon=True)
        self.reader.start()

    def read(self):
        try:
            for line in self.process.stdout:
                self.results.put(json.loads(line))
        except (UnicodeError, ValueError):
            pass  # Never write the raw control stream (it can contain a confirmation token).
        finally:
            self.results.put(None)

    def receive(self, action, timeout=20):
        try:
            value = self.results.get(timeout=timeout)
        except queue.Empty:
            raise RuntimeError(f'No response from worker: {action}') from None
        require(isinstance(value, dict), f'Worker stream ended: {action}')
        return value

    def call(self, action, **fields):
        self.process.stdin.write(json.dumps(dict(action=action, **fields)) + '\n')
        self.process.stdin.flush()
        value = self.receive(action)
        require(value.get('ok') is not False, f'Worker refused action: {action}')
        return value

    def close(self):
        self.process.stdin.close()
        try:
            self.process.wait(timeout=12)
        except subprocess.TimeoutExpired:
            kill_tree(self.process)
        self.reader.join(timeout=3)
        self.process.stdout.close()


def kill_tree(process):
    if os.name == 'nt':
        subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10)
    else:
        process.kill()
    process.wait(timeout=5)


@contextmanager
def server(argv, cwd, env, stop, log):
    with log.open('w', encoding='utf-8') as output:
        process = subprocess.Popen(argv, cwd=cwd, env=env, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT, text=True, encoding='utf-8')
        try:
            yield process
        finally:
            if process.poll() is None:
                try:
                    console(process, stop)
                    process.wait(timeout=30)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    if process.poll() is None:
                        kill_tree(process)
            process.stdin.close()


def console(process, command):
    process.stdin.write(command + '\n')
    process.stdin.flush()


def log_has(log, marker):
    return marker in log.read_text(encoding='utf-8', errors='replace')


def await_log(process, log, marker, timeout):
    def found():
        require(process.poll() is None, f'{log.parent.name} exited before {marker}')
        return log_has(log, marker)
    wait_for(found, f'{log.parent.name} never emitted {marker}', timeout)


def public_environment():
    return {key: value for key, value in os.environ.items() if not key.upper().startswith('LASLOG_')}


def bootstrap_jar(java, jar, *flags):
    name = 'java.exe' if os.name == 'nt' else 'java'
    return [str(java / 'bin' / name), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', *flags, '-jar', str(jar)]


def paper(stack, args, label, port, forwarding, inputs):
    folder = args.out / label
    plugins = folder / 'plugins'
    plugins.mkdir(parents=True)
    for source in inputs['via'] + [inputs['observer']]:
        shutil.copy2(source, plugins / source.name)
    for item in inputs['cache']:
        path = PurePosixPath(item['destinationRelativePath'])
        require(path.parts and not path.is_absolute() and '..' not in path.parts and path.parts[0] in ('cache', 'libraries', 'versions'), 'Invalid Paper bootstrap cache path')
        source = pinned(Path(item['sourcePath']), item['sha256'])
        destination = folder.joinpath(*path.parts)
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, destination)
    (folder / 'eula.txt').write_text('eula=true\n', encoding='ascii')
    (folder / 'server.properties').write_text(f'''server-ip=127.0.0.1
server-port={port}
online-mode=false
enforce-secure-profile=false
network-compression-threshold=-1
view-distance=2
simulation-distance=2
spawn-protection=0
enable-rcon=false
enable-query=false
max-players=8
''', encoding='ascii')
    (folder / 'config').mkdir()
    (folder / 'config/paper-global.yml').write_text(f"_version: 31\nproxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '{forwarding}'\n", encoding='ascii')
    disable_updates(plugins)
    log = folder / 'paper-output.log'
    argv = bootstrap_jar(args.java_home, inputs['paper'], '-Dlas.stock.paper.observer=true', '-Xms512m', '-Xmx1536m') + ['--nogui']
    process = stack.enter_context(server(argv, folder, public_environment(), 'stop', log))
    await_log(process, log, 'Done (', 100)
    await_log(process, log, 'LASLOG_STOCK_PAPER_OBSERVER_ENABLED', 8)
    return process, log


def disable_updates(plugins):
    (plugins / 'ViaVersion').mkdir()
    (plugins / 'ViaVersion/config.yml').write_text('check-for-updates: false\n', encoding='ascii')
    (plugins / 'bStats').mkdir()
    (plugins / 'bStats/config.yml').write_text('enabled: false\n', encoding='ascii')


def velocity(stack, args, ports, forwarding, inputs):
    folder = args.out / 'proxy'
    plugins = folder / 'plugins'
    config = plugins / 'lasvcplugin'
    (config / 'journal').mkdir(parents=True)
    (plugins / 'limboapi').mkdir()
    (plugins / 'bStats').mkdir()
    (plugins / 'bStats/config.txt').write_text(f'enabled=false\nserverUuid={uuid.uuid4()}\n', encoding='ascii')
    for name in ('plugin', 'limbo'):
        source = inputs[name]
        shutil.copy2(source, plugins / source.name)
    (plugins / 'limboapi/config.yml').write_text("main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n  pre-limbo-profile-request-plugins:\n    - lasvcplugin\n", encoding='ascii')
    (folder / 'forwarding.secret').write_text(forwarding, encoding='ascii')
    (folder / 'velocity.toml').write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{ports[0]}"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
enable-player-address-logging = false
[servers]
game = "127.0.0.1:{ports[1]}"
game-b = "127.0.0.1:{ports[2]}"
try = ["game"]
[forced-hosts]
[advanced]
compression-threshold = -1
login-ratelimit = 0
haproxy-protocol = false
log-player-connections = false
''', encoding='ascii')
    (config / 'gateway.properties').write_text(f'''format=1
login-ingress=direct
backend-uri={os.environ['LASLOG_W09_BACKEND_URI']}
confirmation-origin={os.environ['LASLOG_W09_CONFIRMATION_ORIGIN']}
allow-loopback-http=true
credential-environment=LASLOG_GAME_FIXTURE_CREDENTIAL
http-timeout=PT3S
service-timeout=PT5S
transfer-timeout=PT10S
maximum-waiting=PT60S
maximum-connections=16
service-threads=4
service-queue=32
confirmation-interval=PT0.2S
endpoint-interval=PT1S
execution-wait=PT1S
execution-interval=PT0.25S
execution-timeout=PT5S
execution-batch=16
journal-directory=journal
journal-maximum-records=64
journal-maximum-bytes=65536
journal-retention=P1D
journal-interval=PT0.25S
journal-request-timeout=PT3S
journal-batch=16
''', encoding='ascii')
    log = folder / 'proxy-output.log'
    argv = bootstrap_jar(args.java_home, inputs['velocity'], '-Xms128m', '-Xmx384m')
    env = dict(public_environment(), LASLOG_GAME_FIXTURE_CREDENTIAL=os.environ['LASLOG_W09_GATEWAY_CREDENTIAL'])
    proxy = stack.enter_context(server(argv, folder, env, 'shutdown', log))
    await_log(proxy, log, 'Done (', 35)
    require(log_has(log, 'velocity-stock-4.1.0'), 'Stock provider was not loaded')


def get(uri, path, headers):
    connection = http.client.HTTPConnection('127.0.0.1', uri.port, timeout=5)
    try:
        connection.request('GET', path, headers=headers)
        response = connection.getresponse()
        require(response.status == 200, f'Fixture read failed: HTTP {response.status}')
        body = response.read(65537)
        require(len(body) <= 65536, 'Fixture response exceeded limit')
        return json.loads(body)
    finally:
        connection.close()


def play_on(target, client, joined=False):
    process, log = target
    if joined:
        await_log(process, log, f'LASLOG_STOCK_PAPER_JOIN name={NAME} ', 20)
    initial = client.call('snapshot')['teleports']
    console(process, f'tp {NAME} 0 90 0')

    def arrived():
        state = client.call('snapshot')
        require(not state['closed'] and not log_has(log, 'without matching challenge'), f'{log.parent.name} lost the gameplay connection')
        return state['teleports'] > initial

    wait_for(arrived, f'{log.parent.name} teleport did not reach the client')


def survive_keepalive(client, log):
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        state = client.call('snapshot')
        require(not state['closed'] and not state.get('failure') and not log_has(log, 'without matching challenge'), f'{log.parent.name} lost the gameplay connection')
        time.sleep(0.25)


def flow(args, inputs, result):
    uri = urlsplit(os.environ['LASLOG_W09_BACKEND_URI'])
    require(uri.scheme == 'http' and uri.hostname == '127.0.0.1' and uri.port and uri.path == '/api/v1/gateway/', 'Expected isolated loopback LASLOG fixture')
    origin = os.environ['LASLOG_W09_CONFIRMATION_ORIGIN']
    edge = urlsplit(origin)
    require(edge.scheme == 'https' and edge.hostname == '127.0.0.1' and edge.port, 'Expected isolated HTTPS edge')
    targets = {'game': str(uuid.UUID(os.environ['LASLOG_W09_TARGET_ID'])), 'game-b': str(uuid.UUID(os.environ['LASLOG_STOCK_TARGET_B']))}
    require(len(set(targets.values())) == 2, 'Fixture targets must be distinct')
    taken = RESERVED_PORTS | {uri.port, edge.port}
    ports = [free_port(taken) for _ in range(3)]
    forwarding = secrets.token_hex(32)
    checks = result['checks']
    with ExitStack() as stack:
        target_a = paper(stack, args, 'paper-a', ports[1], forwarding, inputs)
        target_b = paper(stack, args, 'paper-b', ports[2], forwarding, inputs)
        velocity(stack, args, ports, forwarding, inputs)
        checks.append('official Velocity, LimboAPI and both Paper targets booted')
        browser_env = public_environment()
        browser_env.update({key: os.environ[key] for key in ('LASLOG_W09_BACKEND_URI', 'LASLOG_W09_CONFIRMATION_ORIGIN', 'LASLOG_W09_EDGE_PFX', 'LASLOG_W09_FIXTURE_KEY')})
        browser = JsonPeer([str(args.node), os.environ['LASLOG_W09_BROWSER_WORKER']], browser_env)
        stack.callback(browser.close)
        require(browser.receive('browser startup', 35).get('ready'), 'Chromium worker did not start')
        require(browser.call('login', owner='one').get('secureSession'), 'No test BFF session')
        def discovered():
            inventory = get(uri, uri.path + 'endpoints', {'Authorization': 'Bearer ' + os.environ['LASLOG_W09_GATEWAY_CREDENTIAL']})
            return set(targets) <= {item['serverName'] for item in inventory['data']['endpoints'] if item['present']}
        wait_for(discovered, 'Proxy did not publish both endpoints')
        for name, target in targets.items():
            browser.call('bind-endpoint', name=name, target=target)
        browser.call('grant', target=targets['game'])
        client = JsonPeer([str(args.node), str(CLIENT), str(ports[0]), NAME], dict(public_environment(), LASLOG_STOCK_CONFIRMATION_ORIGIN=origin))
        stack.callback(client.close)
        require(client.receive('client startup').get('ready'), 'Minecraft client did not start')
        links = wait_for(lambda: client.call('snapshot')['links'], 'No Limbo confirmation link')
        link = urlsplit(links[0])
        require(f'{link.scheme}://{link.netloc}' == origin and link.path == '/minecraft-confirm' and link.fragment.startswith('token='), 'Incorrect confirmation link destination')
        try:
            challenge = uuid.UUID(link.fragment.removeprefix('token=').split('.', 1)[0])
        except ValueError:
            raise RuntimeError('Invalid confirmation link identifier') from None

        def state():
            return get(uri, f'/__fixture/stock-state/{challenge}', {'X-Fixture-Key': os.environ['LASLOG_W09_FIXTURE_KEY']})

        pending = state()
        require(pending['mode'] == 'OFFLINE' and pending['state'] != 'IDENTITY_CONFIRMED' and not pending['decisions'], 'Connection bypassed confirmation')
        require(browser.call('open', url=links[0]).get('noAutomaticConsumption'), 'Browser consumed the link automatically')
        require(browser.call('inspect', name=NAME).get('explicitConsentRequired'), 'Inspection did not require consent')
        pending = state()
        require(pending['state'] != 'IDENTITY_CONFIRMED' and not pending['decisions'] and not log_has(target_a[1], f'LASLOG_STOCK_PAPER_JOIN name={NAME} '), 'Gameplay before consent')
        checks.append('Limbo link and inspection do not open gameplay before browser consent')
        require(browser.call('confirm').get('storageEmpty'), 'Confirmation did not clear browser storage')
        require(state()['state'] == 'IDENTITY_CONFIRMED', 'Browser did not confirm the original game connection')
        checks.append('Chromium completed explicit confirmation with real LASLOG')

        allowed_a = dict(target=targets['game'], decision='ALLOW', reason='')
        denied_b = dict(target=targets['game-b'], decision='DENY', reason='WHITELIST_REQUIRED')
        allowed_b = dict(target=targets['game-b'], decision='ALLOW', reason='')
        wait_for(lambda: state()['decisions'] == [allowed_a], 'Missing admission to A')
        play_on(target_a, client, joined=True)
        survive_keepalive(client, target_a[1])
        checks.append('A admitted with actual Paper movement')
        client.call('chat', value='/server game-b')
        wait_for(lambda: state()['decisions'] == [allowed_a, denied_b], 'Missing whitelist refusal for B')
        require(not log_has(target_b[1], f'LASLOG_STOCK_PAPER_JOIN name={NAME} '), 'B admitted despite refusal')
        play_on(target_a, client)
        checks.append('B unlisted; transfer refused and A still interactive')
        browser.call('grant', target=targets['game-b'])
        client.call('chat', value='/server game-b')
        expected = [allowed_a, denied_b, allowed_b]
        wait_for(lambda: state()['decisions'] == expected, 'Missing admission to B after grant')
        play_on(target_b, client, joined=True)
        survive_keepalive(client, target_b[1])
        checks.append('B admitted on the same connection after grant, with actual Paper movement')
        require(client.call('close').get('ok'), 'Minecraft client did not quit cleanly')

        def closed():
            current = state()
            return current if current['state'] == 'ENDED' and current['closed'] else None

        final = wait_for(closed, 'No exact physical-close receipt after client quit')
        require(final['connection'] == pending['connection'] and final['decisions'] == expected, 'Connection changed or recorded unexpected decisions')
        result.update(connection=final['connection'], admissions=final['decisions'])
        checks.append('PostgreSQL recorded the exact physical closure on original connection')
        browser_stop = browser.call('stop')
        require(browser_stop.get('ok') and browser_stop.get('unsafe') is False, 'Browser worker detected a confirmation token leak')
        browser.process.wait(timeout=15)
        require(browser.process.returncode == 0, 'Chromium worker did not stop cleanly')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=Path, required=True)
    parser.add_argument('--node', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--plugin-sha256', required=True)
    args = parser.parse_args()
    args.java_home = args.java_home.resolve(strict=True)
    args.node = args.node.resolve(strict=True)
    args.out = args.out.resolve(strict=True)
    require(os.environ.get('LASLOG_STOCK_ACCEPT_PAPER_EULA') == 'true', 'Acknowledge Paper/Minecraft EULA with LASLOG_STOCK_ACCEPT_PAPER_EULA=true before starting this isolated run')
    inputs = {
        'plugin': pinned(LIBS / f'{PLUGIN_ARTIFACT_PREFIX}-stock-all.jar', args.plugin_sha256),
        'velocity': pinned(Path(os.environ['LASLOG_STOCK_VELOCITY_JAR']), VELOCITY_SHA),
        'limbo': pinned(REF / 'limboapi-1.1.27-SNAPSHOT.jar', LIMBO_SHA),
        'paper': pinned(Path(os.environ['LASLOG_STOCK_PAPER_JAR']), PAPER_SHA),
        'observer': (LIBS / f'{PLUGIN_ARTIFACT_PREFIX}-paper-observer.jar').resolve(strict=True),
        'via': [pinned(REF / name, sha) for name, sha in VIA.items()],
        'cache': json.loads(pinned(Path(os.environ['LASLOG_STOCK_PAPER_CACHE_MANIFEST']), os.environ['LASLOG_STOCK_PAPER_CACHE_MANIFEST_SHA256']).read_text(encoding='utf-8'))['files'],
    }
    result = {'passed': False, 'identity': 'LASLOG fixture (no live SSO or premium session)', 'pluginSha256': args.plugin_sha256, 'velocitySha256': VELOCITY_SHA, 'paperSha256': PAPER_SHA, 'checks': []}
    try:
        flow(args, inputs, result)
        result['passed'] = True
    finally:
        (args.out / 'stock-flow-result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
