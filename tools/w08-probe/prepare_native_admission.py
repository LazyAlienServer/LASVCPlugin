"""W08-J THROWAWAY full Java-source build: stop refused native tracking before PreLogin.

Reconstructs the frozen H patch, then applies one reviewed J delta. Never rewrites H/G outputs or trust anchors.
"""
import argparse
import json
import os
import pathlib
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET
import zipfile
import native_bundle as bundle

TOOLS = bundle.TOOLS / 'native-hook/admission-j'
DELTA = TOOLS / 'native-admission.patch'
REVIEW = TOOLS / 'review.json'
OUTPUT = bundle.BASE / 'native-admission-j'
MARKER = 'proxy/src/main/resources/META-INF/W08-J-THROWAWAY.json'
CHANGED = (
    'proxy/src/main/java/com/velocitypowered/proxy/connection/W08NativeObservation.java',
    'proxy/src/main/java/com/velocitypowered/proxy/connection/client/InitialLoginSessionHandler.java')


def init_bytes():
    original = (bundle.PACKAGE / 'build/native-source-build.init.gradle').read_bytes()
    for old, new in ((b"'Velocity W08-G THROWAWAY'", b"'Velocity W08-J THROWAWAY'"),
                     (b"'W08-G-source-snapshot16'", b"'W08-J-source-snapshot16'")):
        bundle.require(original.count(old) == 1, 'J build identity anchor differs')
        original = original.replace(old, new)
    return b'// W08-J: inherited H/G build instrumentation; only experimental archive identity differs.\n' + original


def verify_sources(root, source_hashes, baseline):
    rules = bundle.support()
    bundle.require(bundle.run('git', 'rev-parse', 'HEAD', cwd=root) == rules['revision'], 'J source revision differs')
    bundle.require(set(source_hashes) == {item['path'] for item in baseline['sourceChanges']} | {MARKER}, 'J source surface differs')
    bundle.require(set(bundle.run('git', 'diff', 'HEAD', '--name-only', cwd=root).splitlines()) == set(source_hashes),
                   'Unexpected J tracked source change')
    for name, expected in source_hashes.items():
        bundle.require(bundle.sha(bundle.canonical(root / name)) == expected, 'J source digest differs: ' + name)
    locks = {path.relative_to(bundle.PACKAGE / 'locks').as_posix()
             for path in (bundle.PACKAGE / 'locks').rglob('*') if path.is_file()}
    bundle.require(set(bundle.run('git', 'ls-files', '--others', '--exclude-standard', cwd=root).splitlines()) <= locks,
                   'Unexpected J untracked input')
    for name in locks:
        bundle.require(bundle.digest(root / name) == bundle.digest(bundle.PACKAGE / 'locks' / name), 'J lock differs: ' + name)
    for name, expected in baseline['baselineSharedLibraries'].items():
        bundle.require(bundle.digest(root / name) == expected, 'J native resource differs: ' + name)


def test_results(root):
    output = {}
    for module in ('api', 'native', 'proxy'):
        suites = [ET.parse(path).getroot() for path in sorted((root / module / 'build/test-results/test').glob('TEST-*.xml'))]
        bundle.require(suites, 'J upstream test reports absent: ' + module)
        result = {key: sum(int(suite.attrib.get(key, 0)) for suite in suites) for key in ('tests', 'failures', 'errors', 'skipped')}
        result['passed'] = result['tests'] - result['skipped'] - result['errors'] - result['failures']
        result['skippedCases'] = [case.attrib['name'] for suite in suites for case in suite.findall('testcase')
                                  if case.find('skipped') is not None]
        bundle.require(result['failures'] == 0 and result['errors'] == 0, 'J upstream test failure: ' + module)
        output[module] = result
    return output


def build(java_home, run_tests):
    rules, baseline = bundle.verify_package()
    version = subprocess.run([str(java_home / 'bin/java.exe'), '-version'], capture_output=True, text=True, check=True).stderr
    bundle.require('version "25' in version, 'J requires reviewed Java25 major')
    OUTPUT.mkdir(exist_ok=True)
    candidate = OUTPUT / ('candidate-' + str(time.time_ns()))
    candidate.mkdir()
    root = bundle.reconstruct()
    delta = candidate / 'native-admission.patch'
    shutil.copy2(DELTA, delta)
    bundle.run('git', '-c', 'core.autocrlf=true', 'apply', '--check', '--index', delta, cwd=root)
    bundle.run('git', '-c', 'core.autocrlf=true', 'apply', '--index', delta, cwd=root)
    old_hashes = {entry['path']: entry['after'] for entry in baseline['sourceChanges']}
    sources = {name: bundle.sha(bundle.canonical(root / name)) for name in old_hashes | {MARKER: None}}
    bundle.require({name for name in old_hashes if old_hashes[name] != sources[name]} == set(CHANGED), 'J delta changed wrong H inputs')
    verify_sources(root, sources, baseline)
    init = candidate / 'native-admission-build.init.gradle'
    init.write_bytes(init_bytes())
    inventory = bundle.PACKAGE / 'inputs/resolved-inputs.json'
    command = [str(root / 'gradlew.bat'), ':velocity-proxy:shadowJar', 'w08ResolvedInputs', 'w08VerifyBundleInputs',
        '--offline', '--write-locks', '--rerun-tasks', '--no-daemon', '--console=plain',
        '-I', str(init), '-I', str(bundle.PACKAGE / 'build/native-bundle-check.init.gradle'),
        '-Dw08.bundle.inputs=' + str(inventory)]
    if run_tests: command += [':velocity-api:test', ':velocity-native:test', ':velocity-proxy:test']
    env = dict(os.environ, JAVA_HOME=str(java_home))
    log = candidate / 'build.log'
    with log.open('w', encoding='utf-8') as output:
        process = subprocess.Popen(command, cwd=root, env=env, stdout=output, stderr=subprocess.STDOUT)
        try: code = process.wait(timeout=600)
        except subprocess.TimeoutExpired:
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
            process.wait(timeout=10)
            raise AssertionError('J build timed out; own process tree stopped; see ' + str(log))
    bundle.require(code == 0, 'J build failed; see ' + str(log))
    verify_sources(root, sources, baseline)
    resolved = root / 'build/w08-resolved-inputs.json'
    bundle.require(bundle.digest(resolved) == rules['expectedResolvedInputsSha256'], 'J dependency content inventory differs')
    artifact = candidate / 'velocity-W08-J-SOURCE-THROWAWAY.jar'
    shutil.copy2(root / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar', artifact)
    observer = candidate / 'w08-native-observer.jar'
    shutil.copy2(bundle.compile_observer(root, artifact, java_home), observer)
    manifest = {'phase': 'W08-J', 'status': 'experimental-candidate-not-provider-acceptance',
        'sourceBuild': True, 'validationEnabled': True, 'nativeAdmissionAbort': True, 'requiredConsumerAcknowledgement': False,
        'root': str(root), 'artifact': str(artifact), 'observer': str(observer), 'revision': rules['revision'], 'tree': rules['tree'],
        'patchedSha256': bundle.digest(artifact), 'observerSha256': bundle.digest(observer),
        'baseBundleManifestSha256': bundle.digest(bundle.PACKAGE / 'bundle-manifest.json'),
        'deltaSha256': bundle.digest(DELTA), 'initSha256': bundle.digest(init), 'generatorSha256': bundle.digest(pathlib.Path(__file__)),
        'sourceHashes': sources, 'deltaBeforeHashes': {name: old_hashes[name] for name in CHANGED},
        'resolvedInputsSha256': bundle.digest(resolved),
        'dependencyCheck': json.loads((root / 'build/w08-bundle-dependency-check.json').read_text()),
        'nativeResourceHashes': baseline['baselineSharedLibraries'],
        'lockfiles': {path.relative_to(bundle.PACKAGE / 'locks').as_posix(): bundle.digest(path)
                      for path in (bundle.PACKAGE / 'locks').rglob('*') if path.is_file()},
        'upstreamTests': test_results(root) if run_tests else None,
        'buildLog': str(log), 'buildLogSha256': bundle.digest(log), 'javaVersion': version.strip(),
        'scope': 'Full upstream Java build of H plus narrow native admission abort; shared libraries retained, no required-consumer ACK'}
    path = candidate / 'manifest.json'
    path.write_bytes(bundle.json_bytes(manifest))
    (OUTPUT / 'latest.json').write_bytes(bundle.json_bytes({'manifest': str(path), 'manifestSha256': bundle.digest(path)}))
    return manifest


def load(java_home):
    rules, _ = bundle.verify_package()
    reviewed = json.loads(REVIEW.read_text())
    latest = json.loads((OUTPUT / 'latest.json').read_text())
    path = pathlib.Path(latest['manifest'])
    bundle.require(bundle.digest(path) == latest['manifestSha256'], 'J candidate metadata changed')
    manifest = json.loads(path.read_text())
    artifact, observer = pathlib.Path(manifest['artifact']), pathlib.Path(manifest['observer'])
    bundle.require(manifest['revision'] == rules['revision'] and manifest['tree'] == rules['tree']
        and manifest['baseBundleManifestSha256'] == bundle.digest(bundle.PACKAGE / 'bundle-manifest.json')
        and manifest['deltaSha256'] == bundle.digest(DELTA) == reviewed['deltaSha256']
        and manifest['initSha256'] == bundle.sha(init_bytes())
        and manifest['resolvedInputsSha256'] == rules['expectedResolvedInputsSha256'], 'J reviewed source/input profile differs')
    bundle.require(bundle.digest(artifact) == manifest['patchedSha256'] == reviewed['proxySha256'], 'Unsupported J runtime digest')
    bundle.require(bundle.digest(observer) == manifest['observerSha256'] == rules['expectedObserverSha256'], 'J observer differs')
    version = subprocess.run([str(java_home / 'bin/java.exe'), '-version'], capture_output=True, text=True, check=True).stderr
    bundle.require('version "25' in version, 'J requires Java25')
    with zipfile.ZipFile(artifact) as jar:
        bundle.require(set(rules['requiredEntries']) <= set(jar.namelist()), 'J inherited native API/marker missing')
        marker = json.loads(jar.read('META-INF/W08-J-THROWAWAY.json'))
        bundle.require(marker['nativeTrackRefusalStopsBeforePreLogin'] is True
                       and marker['requiredConsumerAcknowledgement'] is False, 'J admission/ACK marker differs')
        bundle.require(b'Implementation-Title: Velocity W08-J THROWAWAY' in jar.read('META-INF/MANIFEST.MF'), 'J archive identity absent')
    for name, signatures in rules['publicSignatures'].items():
        output = bundle.run(java_home / 'bin/javap.exe', '-public', '-classpath', artifact, name)
        bundle.require(all(signature in output for signature in signatures), 'J public API differs: ' + name)
    internal = bundle.run(java_home / 'bin/javap.exe', '-public', '-classpath', artifact,
                          'com.velocitypowered.proxy.connection.W08NativeObservation')
    bundle.require('public boolean login();' in internal and 'public void login();' not in internal, 'J native boolean admission absent')
    return artifact, observer, manifest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', required=True, type=pathlib.Path)
    parser.add_argument('--tests', action='store_true')
    parser.add_argument('--verify', action='store_true', help='Verify/load the separately reviewed J candidate')
    args = parser.parse_args()
    result = load(args.java_home)[2] if args.verify else build(args.java_home, args.tests)
    print(json.dumps(result, indent=2))
