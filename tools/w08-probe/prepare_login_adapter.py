"""W08-P isolated full-source K derivative: expose the exact early physical connection.

No reflection, replacement verifier, supported-API claim or production activation.
"""
import argparse
import difflib
import json
import os
import pathlib
import shutil
import subprocess
import time
import zipfile
import native_bundle as bundle
import prepare_native_admission as admission
import prepare_native_consumer as consumer

OUTPUT = bundle.BASE / 'native-login-p'
INBOUND = 'proxy/src/main/java/com/velocitypowered/proxy/connection/client/LoginInboundConnection.java'
MARKER = 'proxy/src/main/resources/META-INF/W08-P-THROWAWAY.json'


def init_bytes():
    return consumer.init_bytes().replace(b'W08-K', b'W08-P')


def verify(root, sources, baseline):
    bundle.require(bundle.run('git', 'rev-parse', 'HEAD', cwd=root) == bundle.support()['revision'], 'P revision differs')
    bundle.require(set(bundle.run('git', 'diff', 'HEAD', '--name-only', cwd=root).splitlines()) == set(sources), 'P source surface differs')
    for name, value in sources.items():
        bundle.require(bundle.sha(bundle.canonical(root / name)) == value, 'P source differs: ' + name)
    for name, value in baseline['baselineSharedLibraries'].items():
        bundle.require(bundle.digest(root / name) == value, 'P retained native bytes differ')
    locks = {p.relative_to(bundle.PACKAGE / 'locks').as_posix(): p for p in (bundle.PACKAGE / 'locks').rglob('*') if p.is_file()}
    bundle.require(set(bundle.run('git', 'ls-files', '--others', '--exclude-standard', cwd=root).splitlines()) <= set(locks), 'P unexpected source input')
    for name, path in locks.items():
        bundle.require(bundle.digest(root / name) == bundle.digest(path), 'P lock differs')


def build(java_home):
    _, _, k = consumer.load(java_home)
    _, _, j = admission.load(java_home)
    rules, baseline = bundle.verify_package()
    OUTPUT.mkdir(exist_ok=True)
    candidate = OUTPUT / ('candidate-' + str(time.time_ns()))
    candidate.mkdir()
    root = bundle.reconstruct()
    bundle.run('git', '-c', 'core.autocrlf=true', 'apply', '--index', admission.DELTA, cwd=root)
    bundle.run('git', '-c', 'core.autocrlf=true', 'apply', '--index', pathlib.Path(k['artifact']).parent / 'required-consumer.patch', cwd=root)
    consumer.verify_sources(root, k['sourceHashes'], j['sourceHashes'], baseline)
    before = bundle.canonical(root / INBOUND).decode()
    after = consumer.replace(before, '  MinecraftConnection delegatedConnection() {', '''  /** W08-P experiment only: exact physical owner access, never a name/UUID lookup. */
  public MinecraftConnection w08PhysicalConnection() {
    return delegate.getConnection();
  }

  MinecraftConnection delegatedConnection() {''')
    (root / INBOUND).write_bytes(after.encode())
    marker = bundle.json_bytes({'phase': 'W08-P', 'prototypeOnly': True, 'exactEarlyPhysicalAccess': True,
                               'kProxySha256': k['patchedSha256'], 'businessApiImplemented': False})
    (root / MARKER).write_bytes(marker)
    patch = ('diff --git a/' + INBOUND + ' b/' + INBOUND + '\n' + ''.join(difflib.unified_diff(
        before.splitlines(True), after.splitlines(True), fromfile='a/' + INBOUND, tofile='b/' + INBOUND)))
    delta = candidate / 'physical-access.patch'
    delta.write_bytes(patch.encode())
    bundle.run('git', '-c', 'core.autocrlf=true', 'add', '--', INBOUND, MARKER, cwd=root)
    sources = {**k['sourceHashes'], INBOUND: bundle.sha(after.encode()), MARKER: bundle.sha(marker)}
    verify(root, sources, baseline)
    init = candidate / 'login-adapter-build.init.gradle'
    init.write_bytes(init_bytes())
    command = [str(root / 'gradlew.bat'), ':velocity-proxy:shadowJar', 'w08ResolvedInputs', 'w08VerifyBundleInputs',
               '--offline', '--write-locks', '--rerun-tasks', '--no-daemon', '--console=plain', '-I', str(init),
               '-I', str(bundle.PACKAGE / 'build/native-bundle-check.init.gradle'),
               '-Dw08.bundle.inputs=' + str(bundle.PACKAGE / 'inputs/resolved-inputs.json')]
    log = candidate / 'build.log'
    with log.open('w', encoding='utf-8') as output:
        process = subprocess.Popen(command, cwd=root, env=dict(os.environ, JAVA_HOME=str(java_home)), stdout=output, stderr=subprocess.STDOUT)
        try:
            code = process.wait(timeout=600)
        except subprocess.TimeoutExpired:
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
            process.wait(timeout=10)
            raise AssertionError('P build deadline exceeded; own process tree stopped')
    bundle.require(code == 0, 'P build failed: ' + str(log))
    verify(root, sources, baseline)
    bundle.require(bundle.digest(root / 'build/w08-resolved-inputs.json') == rules['expectedResolvedInputsSha256'], 'P inventory differs')
    artifact = candidate / 'velocity-W08-P-SOURCE-THROWAWAY.jar'
    shutil.copy2(root / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar', artifact)
    manifest = {'phase': 'W08-P', 'root': str(root), 'artifact': str(artifact), 'patchedSha256': bundle.digest(artifact),
                'kProxySha256': k['patchedSha256'], 'sourceHashes': sources, 'deltaSha256': bundle.digest(delta),
                'markerSha256': bundle.sha(marker), 'initSha256': bundle.digest(init), 'generatorSha256': bundle.digest(pathlib.Path(__file__)),
                'resolvedInputsSha256': rules['expectedResolvedInputsSha256'], 'buildLog': str(log), 'buildLogSha256': bundle.digest(log),
                'dependencyCheck': json.loads((root / 'build/w08-bundle-dependency-check.json').read_text())}
    path = candidate / 'manifest.json'
    path.write_bytes(bundle.json_bytes(manifest))
    (OUTPUT / 'latest.json').write_bytes(bundle.json_bytes({'manifest': str(path), 'manifestSha256': bundle.digest(path)}))
    return manifest


def load(java_home):
    _, _, k = consumer.load(java_home)
    latest = json.loads((OUTPUT / 'latest.json').read_text())
    path = pathlib.Path(latest['manifest'])
    bundle.require(path.resolve().is_relative_to(OUTPUT.resolve()) and bundle.digest(path) == latest['manifestSha256'], 'P candidate metadata differs')
    manifest = json.loads(path.read_text())
    artifact = pathlib.Path(manifest['artifact'])
    bundle.require(artifact.parent.resolve() == path.parent.resolve() and bundle.digest(artifact) == manifest['patchedSha256'], 'P artifact differs')
    bundle.require(manifest['kProxySha256'] == k['patchedSha256'] and manifest['generatorSha256'] == bundle.digest(pathlib.Path(__file__)), 'P parent/generator differs')
    bundle.require(bundle.digest(path.parent / 'physical-access.patch') == manifest['deltaSha256']
                   and bundle.digest(path.parent / 'login-adapter-build.init.gradle') == manifest['initSha256'] == bundle.sha(init_bytes()), 'P delta/build profile differs')
    with zipfile.ZipFile(artifact) as jar:
        bundle.require(bundle.sha(jar.read('META-INF/W08-P-THROWAWAY.json')) == manifest['markerSha256'], 'P marker differs')
    signature = bundle.run(java_home / 'bin/javap.exe', '-public', '-classpath', artifact,
                           'com.velocitypowered.proxy.connection.client.LoginInboundConnection')
    bundle.require('public com.velocitypowered.proxy.connection.MinecraftConnection w08PhysicalConnection();' in signature, 'P physical access absent')
    return artifact, manifest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--verify', action='store_true')
    args = parser.parse_args()
    print(json.dumps(load(args.java_home)[1] if args.verify else build(args.java_home), indent=2))
