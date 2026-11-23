"""Prepare and operate the persistent loopback LASLOG management test environment (Windows)."""
import argparse
import ctypes
import getpass
import hashlib
import http.client
import json
import os
import pathlib
import secrets
import shutil
import socket
import struct
import subprocess
import sys
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[2]
HOME = ROOT / 'runs/management-test'
MARKER = 'laslog-local-management-native-cutover-v1'
PORTS = {'proxy': 25565, 'paper-a': 25566, 'paper-b': 25567}
PINS = {
    'proxy': ('build/w08-probe/native-cutover/velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar', '07240726db4cd6bc4b84b8588fda9aa437e5bf7c2bf38f0f7c2d3dbbfd58208e'),
    'limbo': ('ref/limboapi-1.1.27-SNAPSHOT.jar', '1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18'),
    'plugin': ('build/libs/LASVCPlugin-1.0-SNAPSHOT-native-cutover-all.jar', None),
    'paper': ('build/w08-probe/paper-26.2-92.jar', '059d00bbce0fa1707739618b3276f5c80b9655dc0f964306fa799a9c7cb01cc2'),
    'via': ('ref/ViaVersion-5.11.1-SNAPSHOT.jar', 'c40e43397d83de8a715e5763556cad7377b9efd94a1b2ea8ffce0fb46de4e15a'),
    'backwards': ('ref/ViaBackwards-5.11.1-SNAPSHOT.jar', 'ad45b4cca1c246a489a9c38fe7cb39f9718af17149b3bfd0468051d9a2404951'),
}


def digest(path):
    with open(path, 'rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def settings():
    value = json.loads((HOME / 'environment.json').read_text(encoding='utf-8'))
    if value.get('format') != MARKER:
        raise RuntimeError('Unknown environment directory; no files replaced')
    return value


def write(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding='utf-8')


def protect_directory(path):
    sid = subprocess.run(['whoami', '/user', '/fo', 'csv', '/nh'], capture_output=True, text=True, check=True).stdout.strip().split(',')[-1].strip('"')
    if not sid.startswith('S-1-'):
        raise RuntimeError('Could not identify local operator')
    result = subprocess.run(['icacls', str(path), '/inheritance:r', '/grant:r',
                             f'*{sid}:(OI)(CI)F', '*S-1-5-18:(OI)(CI)F', '*S-1-5-32-544:(OI)(CI)F'], capture_output=True)
    if result.returncode:
        raise RuntimeError('Cannot protect local environment directory')


def prepare(java, plugin_sha):
    if os.name != 'nt':
        raise RuntimeError('This workstation deployment command requires Windows')
    version = subprocess.run([str(java), '-version'], capture_output=True, text=True, check=True).stderr
    if 'version "25' not in version:
        raise RuntimeError('Java25 is required')
    if len(plugin_sha) != 64 or any(c not in '0123456789abcdef' for c in plugin_sha):
        raise RuntimeError('Supply reviewed native cutover plugin SHA-256')
    pins = {**PINS, 'plugin': (PINS['plugin'][0], plugin_sha)}
    for name, (relative, expected) in pins.items():
        path = ROOT / relative
        if not path.is_file() or digest(path) != expected:
            raise RuntimeError(f'Pinned {name} artifact missing or changed')
    if HOME.exists():
        settings()
        print('Existing environment retained:', HOME)
        return
    HOME.parent.mkdir(exist_ok=True)
    HOME.mkdir()
    protect_directory(HOME)
    for name in PORTS:
        (HOME / name).mkdir()
    manifest = {'format': MARKER, 'java': str(java), 'ports': PORTS, 'credentialEnvironment': 'LASLOG_GATEWAY_CREDENTIAL',
                'backend': 'http://127.0.0.1:8090/api/v1/gateway/', 'browser': 'https://127.0.0.1:3443',
                'artifacts': {name: expected for name, (_, expected) in pins.items()}}
    # Marker is written before generated private data; rerunning never resets worlds, journal or credentials.
    write(HOME / 'environment.json', json.dumps(manifest, indent=2) + '\n')
    forwarding = secrets.token_hex(32)
    proxy = HOME / 'proxy'
    shutil.copy2(ROOT / PINS['proxy'][0], proxy / 'velocity-native-cutover.jar')
    for name, filename in [('limbo', 'limboapi-1.1.27-SNAPSHOT.jar'), ('plugin', 'LASVCPlugin-native-cutover-all.jar')]:
        destination = proxy / 'plugins' / filename
        destination.parent.mkdir(exist_ok=True)
        shutil.copy2(ROOT / PINS[name][0], destination)
    write(proxy / 'forwarding.secret', forwarding + '\n')
    write(proxy / 'velocity.toml', '''config-version = "2.8"
bind = "127.0.0.1:25565"
motd = "LASLOG management test"
show-max-players = 16
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
test-a = "127.0.0.1:25566"
test-b = "127.0.0.1:25567"
try = ["test-a"]
[forced-hosts]
[advanced]
compression-threshold = -1
login-ratelimit = 3000
read-timeout = 30000
log-player-connections = false
''')
    write(proxy / 'plugins/limboapi/config.yml', "main:\n  check-for-updates: false\n  prepare-min-version: '1_18_2'\n  prepare-max-version: '1_18_2'\n")
    write(proxy / 'plugins/bStats/config.txt', 'enabled=false\nserverUuid=' + str(uuid.uuid4()) + '\n')
    journal = proxy / 'plugins/lasvcplugin/journal'
    journal.mkdir(parents=True)
    write(proxy / 'plugins/lasvcplugin/gateway.properties', '''# Loopback manual management testing only; all bounds explicitly chosen for this environment.
format=1
provider=velocity-native-cutover-snapshot16
login-ingress=direct
backend-uri=http://127.0.0.1:8090/api/v1/gateway/
confirmation-origin=https://127.0.0.1:3443
allow-loopback-http=true
credential-environment=LASLOG_GATEWAY_CREDENTIAL
http-timeout=PT5S
service-timeout=PT10S
transfer-timeout=PT10S
maximum-waiting=PT10M
maximum-connections=16
service-threads=4
service-queue=64
confirmation-interval=PT1S
endpoint-interval=PT2S
execution-wait=PT5S
execution-interval=PT0.1S
execution-timeout=PT10S
execution-batch=32
journal-directory=journal
journal-maximum-records=256
journal-maximum-bytes=262144
journal-retention=P7D
journal-interval=PT1S
journal-request-timeout=PT5S
journal-batch=16
''')
    caches = ROOT / 'build/w09-login/paper-transfer-4eb80620-aa67-4446-abb9-cc50d146096b/paper'
    for name in ('paper-a', 'paper-b'):
        folder = HOME / name
        shutil.copy2(ROOT / PINS['paper'][0], folder / 'paper.jar')
        for cache in ('libraries', 'versions', 'cache'):
            if (caches / cache).is_dir():
                shutil.copytree(caches / cache, folder / cache)
        for key, filename in [('via', 'ViaVersion-5.11.1-SNAPSHOT.jar'), ('backwards', 'ViaBackwards-5.11.1-SNAPSHOT.jar')]:
            (folder / 'plugins').mkdir(exist_ok=True)
            shutil.copy2(ROOT / PINS[key][0], folder / 'plugins' / filename)
        write(folder / 'eula.txt', '# Local test server, requested by the operator.\neula=true\n')
        write(folder / 'server.properties', f'''server-ip=127.0.0.1
server-port={PORTS[name]}
online-mode=false
enforce-secure-profile=false
network-compression-threshold=-1
view-distance=3
simulation-distance=3
spawn-protection=0
enable-command-block=false
enable-rcon=false
enable-query=false
white-list=false
max-players=16
gamemode=creative
difficulty=peaceful
level-type=minecraft:flat
generator-settings={{"biome":"minecraft:plains","layers":[{{"block":"minecraft:bedrock","height":1}},{{"block":"minecraft:dirt","height":2}},{{"block":"minecraft:grass_block","height":1}}]}}
generate-structures=false
motd=LASLOG management {name}
''')
        write(folder / 'config/paper-global.yml', f"_version: 31\nproxies:\n  velocity:\n    enabled: true\n    online-mode: false\n    secret: '{forwarding}'\n")
        write(folder / 'plugins/ViaVersion/config.yml', 'check-for-updates: false\n')
        write(folder / 'plugins/bStats/config.yml', 'enabled: false\n')
    print(json.dumps({'prepared': str(HOME), 'proxy': '127.0.0.1:25565', 'targets': ['test-a', 'test-b'],
                      'credentialInstalled': False, 'worldsCopied': False, 'fixturePluginsInstalled': False}, indent=2))


class Blob(ctypes.Structure):
    _fields_ = [('size', ctypes.c_ulong), ('data', ctypes.POINTER(ctypes.c_ubyte))]


def dpapi(value, decrypt=False):
    buffer = ctypes.create_string_buffer(value)
    source = Blob(len(value), ctypes.cast(buffer, ctypes.POINTER(ctypes.c_ubyte)))
    output = Blob()
    crypt = ctypes.WinDLL('crypt32', use_last_error=True)
    kernel = ctypes.WinDLL('kernel32', use_last_error=True)
    crypt.CryptProtectData.argtypes = [ctypes.POINTER(Blob), ctypes.c_wchar_p, ctypes.POINTER(Blob), ctypes.c_void_p, ctypes.c_void_p, ctypes.c_ulong, ctypes.POINTER(Blob)]
    crypt.CryptProtectData.restype = ctypes.c_int
    crypt.CryptUnprotectData.argtypes = [ctypes.POINTER(Blob), ctypes.c_void_p, ctypes.POINTER(Blob), ctypes.c_void_p, ctypes.c_void_p, ctypes.c_ulong, ctypes.POINTER(Blob)]
    crypt.CryptUnprotectData.restype = ctypes.c_int
    kernel.LocalFree.argtypes = [ctypes.c_void_p]
    kernel.LocalFree.restype = ctypes.c_void_p
    if decrypt:
        ok = crypt.CryptUnprotectData(ctypes.byref(source), None, None, None, None, 1, ctypes.byref(output))
    else:
        ok = crypt.CryptProtectData(ctypes.byref(source), None, None, None, None, 1, ctypes.byref(output))
    if not ok:
        raise RuntimeError('Local user credential protection failed')
    try:
        return ctypes.string_at(output.data, output.size)
    finally:
        kernel.LocalFree(output.data)


def credential():
    if not sys.stdin.isatty():
        raise RuntimeError('Use an interactive local terminal for hidden credential input')
    raw = getpass.getpass('Paste gateway credential (hidden): ').strip()
    install_credential(raw)


def install_credential(raw):
    settings()
    import re
    if not re.fullmatch(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.[A-Za-z0-9_-]{43}', raw):
        raise RuntimeError('Invalid credential format')
    connection = http.client.HTTPConnection('127.0.0.1', 8090, timeout=10)
    try:
        connection.request('GET', '/api/v1/gateway/service', headers={'Authorization': 'Bearer ' + raw})
        response = connection.getresponse()
        if response.status != 200:
            raise RuntimeError(f'LASLOG rejected credential (HTTP {response.status}); nothing installed')
        identity = json.loads(response.read(65536))['data']['gatewayId']
        if identity != raw.split('.')[0]:
            raise RuntimeError('Gateway identity mismatch')
    finally:
        connection.close()
    journal = HOME / 'proxy/plugins/lasvcplugin/journal/native-closures.bin'
    old_id = HOME / 'gateway-id.txt'
    if old_id.exists() and old_id.read_text().strip() != identity and journal.exists():
        raise RuntimeError('Existing journal belongs to another gateway; keep it and prepare a separate environment')
    temporary = HOME / 'gateway-credential.dpapi.next'
    with open(temporary, 'wb') as output:
        output.write(dpapi(raw.encode('ascii')))
        output.flush()
        os.fsync(output.fileno())
    write(old_id, identity + '\n')
    os.replace(temporary, HOME / 'gateway-credential.dpapi')
    raw = None
    print('Credential verified and stored with Windows current-user DPAPI; pending proxy starts automatically.')


def rpc(action, **values):
    config = json.loads((HOME / 'control.json').read_text())
    with socket.create_connection(('127.0.0.1', config['port']), timeout=5) as client:
        client.settimeout(160 if action in ('stop', 'restart') else 20)
        client.sendall((json.dumps({'token': config['token'], 'action': action, **values}) + '\n').encode())
        data = client.makefile('rb').readline(65537)
    if not data or len(data) > 65536:
        raise RuntimeError('Invalid local supervisor response')
    return json.loads(data)


def varint(value):
    result = bytearray()
    while True:
        byte = value & 127
        value >>= 7
        result.append(byte | (128 if value else 0))
        if not value:
            return bytes(result)


def read_exact(client, count):
    result = bytearray()
    while len(result) < count:
        chunk = client.recv(count - len(result))
        if not chunk:
            raise RuntimeError('Incomplete Minecraft status packet')
        result.extend(chunk)
    return bytes(result)


def read_varint(client):
    result = 0
    for index in range(5):
        byte = read_exact(client, 1)[0]
        result |= (byte & 127) << (7 * index)
        if not byte & 128:
            return result
    raise RuntimeError('Invalid Minecraft status size')


def probe():
    results = {}
    for name, port in PORTS.items():
        try:
            with socket.create_connection(('127.0.0.1', port), timeout=5) as client:
                host = b'127.0.0.1'
                handshake = b'\0' + varint(758) + varint(len(host)) + host + struct.pack('>H', port) + b'\1'
                client.sendall(varint(len(handshake)) + handshake + b'\1\0')
                size = read_varint(client)
                if not 1 < size <= 65536 or read_varint(client) != 0:
                    raise RuntimeError('Invalid Minecraft status packet')
                length = read_varint(client)
                if not 1 <= length < size:
                    raise RuntimeError('Invalid Minecraft status JSON')
                value = json.loads(read_exact(client, length))
                results[name] = {'port': port, 'statusResponded': True, 'version': value['version']['name'],
                                 'playersOnline': value['players']['online']}
        except (OSError, ValueError, RuntimeError, KeyError):
            results[name] = {'port': port, 'statusResponded': False}
    print(json.dumps(results, indent=2))


def self_check():
    value = secrets.token_bytes(32)
    protected = dpapi(value)
    if value == protected or dpapi(protected, True) != value:
        raise RuntimeError('DPAPI round-trip failed')
    print('Windows current-user DPAPI round-trip verified; no credential was created or installed.')


def start():
    settings()
    try:
        status = rpc('status')
        print(json.dumps(status, indent=2))
        return
    except (OSError, ValueError, FileNotFoundError):
        pass
    with open(HOME / 'supervisor.log', 'ab') as output:
        process = subprocess.Popen([sys.executable, str(pathlib.Path(__file__).resolve()), 'serve'], cwd=ROOT,
                                   stdin=subprocess.DEVNULL, stdout=output, stderr=output,
                                   creationflags=subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP)
    print('Supervisor started:', process.pid)


def serve():
    config = settings()
    for port in PORTS.values():
        with socket.socket() as probe:
            if probe.connect_ex(('127.0.0.1', port)) == 0:
                raise RuntimeError(f'Port {port} is occupied; no process replaced')
    processes = {}
    logs = {}
    stopped = False

    def launch(name):
        if name == 'proxy' and not (HOME / 'gateway-credential.dpapi').exists():
            return
        folder = HOME / name
        environment = dict(os.environ)
        command = [config['java'], '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8']
        if name == 'proxy':
            if (digest(folder / 'velocity-native-cutover.jar') != PINS['proxy'][1]
                    or digest(folder / 'plugins/LASVCPlugin-native-cutover-all.jar') != config['artifacts']['plugin']
                    or digest(folder / 'plugins/limboapi-1.1.27-SNAPSHOT.jar') != PINS['limbo'][1]):
                raise RuntimeError('Installed proxy/plugin/Limbo artifact changed')
            environment['LASLOG_GATEWAY_CREDENTIAL'] = dpapi((HOME / 'gateway-credential.dpapi').read_bytes(), True).decode('ascii')
            command += ['-Dlas.w08.native=true', '-Dlas.w08.native.lifecycle=true', '-Dlas.w08.consumer.owner=lasvcplugin',
                        '-Dlas.w08.delivery.timeoutMs=2000', '-Xms128m', '-Xmx512m', '-jar', 'velocity-native-cutover.jar']
        else:
            if digest(folder / 'paper.jar') != PINS['paper'][1]:
                raise RuntimeError('Installed Paper artifact changed')
            command += ['-Xms256m', '-Xmx1024m', '-jar', 'paper.jar', '--nogui']
        logs[name] = open(folder / 'console.log', 'ab', buffering=0)
        processes[name] = subprocess.Popen(command, cwd=folder, env=environment, stdin=subprocess.PIPE,
                                            stdout=logs[name], stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        write(HOME / 'processes.json', json.dumps({key: value.pid for key, value in processes.items()}, indent=2))

    def stop_process(name):
        process = processes.get(name)
        if process and process.poll() is None:
            process.stdin.write(('shutdown\n' if name == 'proxy' else 'stop\n').encode()); process.stdin.flush()
            try:
                process.wait(timeout=45)
            except subprocess.TimeoutExpired:
                return False
        if name in logs:
            logs.pop(name).close()
        return True

    def status():
        return {'home': str(HOME), 'supervisorPid': os.getpid(), 'credentialInstalled': (HOME / 'gateway-credential.dpapi').exists(),
                'components': {name: {'pid': processes[name].pid if name in processes else None,
                                      'running': name in processes and processes[name].poll() is None, 'port': port,
                                      'ready': ready(name)}
                               for name, port in PORTS.items()},
                'proxyPendingCredential': 'proxy' not in processes}

    def ready(name):
        process = processes.get(name)
        if process is None or process.poll() is not None:
            return False
        output = HOME / name / 'console.log'
        if not output.is_file():
            return False
        with open(output, 'rb') as log:
            log.seek(0, os.SEEK_END)
            log.seek(max(0, log.tell() - 262144))
            text = log.read().decode('utf-8', errors='replace')
        startup = 'Booting up Velocity' if name == 'proxy' else 'Starting org.bukkit.craftbukkit.Main'
        latest = text.rsplit(startup, 1)[-1]
        if 'Done (' not in latest:
            return False
        with socket.socket() as client:
            client.settimeout(0.2)
            return client.connect_ex(('127.0.0.1', PORTS[name])) == 0

    control = socket.socket(); control.bind(('127.0.0.1', 0)); control.listen(4); control.settimeout(1)
    token = secrets.token_urlsafe(32)
    write(HOME / 'control.json', json.dumps({'port': control.getsockname()[1], 'token': token}))
    try:
        launch('paper-a'); launch('paper-b'); launch('proxy')
        while not stopped:
            if 'proxy' not in processes and (HOME / 'gateway-credential.dpapi').exists():
                launch('proxy')
            try:
                client, _ = control.accept()
            except socket.timeout:
                continue
            with client:
                client.settimeout(5)
                try:
                    line = client.makefile('rb').readline(8193)
                    if len(line) > 8192:
                        raise ValueError('Oversized command')
                    request = json.loads(line)
                    if not secrets.compare_digest(str(request.get('token', '')), token):
                        raise ValueError('Local control authorization required')
                    action = request.get('action')
                    if action == 'status':
                        result = status()
                    elif action == 'console':
                        name, command = request.get('component'), request.get('command')
                        if name not in processes or not ready(name) or not isinstance(command, str) or len(command) > 512 or any(ord(char) < 32 for char in command):
                            raise ValueError('Invalid console command or stopped component')
                        processes[name].stdin.write((command + '\n').encode('utf-8')); processes[name].stdin.flush()
                        result = {'sent': True, 'component': name}
                    elif action == 'stop':
                        result = {'stopped': all([stop_process(name) for name in ('proxy', 'paper-a', 'paper-b')])}
                        stopped = result['stopped']
                    elif action == 'restart':
                        name = request.get('component')
                        if name not in PORTS or not stop_process(name):
                            raise ValueError('Component did not stop gracefully')
                        launch(name); result = status()
                    else:
                        raise ValueError('Unknown control action')
                except (OSError, ValueError, KeyError):
                    result = {'error': 'Local command refused or failed'}
                client.sendall((json.dumps(result) + '\n').encode())
    finally:
        for name in ('proxy', 'paper-a', 'paper-b'):
            stop_process(name)
        control.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    command = commands.add_parser('prepare'); command.add_argument('--java', type=pathlib.Path, required=True)
    command.add_argument('--plugin-sha256', required=True)
    for action in ('start', 'serve', 'status', 'stop', 'credential', 'probe', 'self-check'):
        commands.add_parser(action)
    command = commands.add_parser('console'); command.add_argument('component', choices=tuple(PORTS)); command.add_argument('command')
    command = commands.add_parser('restart'); command.add_argument('component', choices=tuple(PORTS))
    args = parser.parse_args()
    if args.action == 'prepare':
        prepare(args.java.resolve(strict=True), args.plugin_sha256)
    elif args.action == 'start':
        start()
    elif args.action == 'serve':
        serve()
    elif args.action == 'credential':
        credential()
    elif args.action == 'probe':
        probe()
    elif args.action == 'self-check':
        self_check()
    else:
        values = {key: value for key, value in vars(args).items() if key != 'action'}
        print(json.dumps(rpc(args.action, **values), indent=2))


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError, ValueError, http.client.HTTPException) as error:
        print('Environment operation failed:', str(error), file=sys.stderr)
        sys.exit(1)
