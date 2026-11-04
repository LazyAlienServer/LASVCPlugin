"""W08-H experimental native-hook review package; reconstructs from frozen patch, not source generators.

All generated bundles/checkouts/evidence stay under build/w08-probe. No runtime installation or trust signing.
"""
import argparse
import difflib
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import time
import zipfile

SCRIPT = pathlib.Path(__file__).resolve()
BUNDLED = SCRIPT.parent.parent if (SCRIPT.parent.parent / 'bundle-manifest.json').is_file() else None
ROOT = SCRIPT.parents[2]


def require(condition, message):
    if not condition: raise AssertionError(message)


def digest(path): return hashlib.sha256(path.read_bytes()).hexdigest()

TOOLS = ROOT / 'tools/w08-probe'
BASE = ROOT / 'build/w08-probe'
CHECKOUT = BASE / 'velocity-source-snapshot16'
EXPERIMENT = BASE / 'velocity-native-source-snapshot16'
G_OUTPUT = BASE / 'native-source-snapshot16'
PACKAGE = BUNDLED or BASE / 'native-review-v3'
TRUST = PACKAGE / 'support.json' if BUNDLED else TOOLS / 'native-hook/review-support.json'
ANCHOR = TOOLS / 'native-hook/review-bundle-anchor.json'
EXPECTED_MANIFEST = None
NEW_PATHS = (
    'api/src/main/java/com/velocitypowered/api/event/connection/W08NativeObservationEvent.java',
    'api/src/main/java/com/velocitypowered/api/proxy/W08NativeSnapshot.java',
    'proxy/src/main/java/com/velocitypowered/proxy/connection/W08NativeObservation.java',
    'proxy/src/main/java/com/velocitypowered/proxy/connection/W08NativeDelivery.java',
    'proxy/src/main/resources/META-INF/W08-G-THROWAWAY.json')


def sha(data): return hashlib.sha256(data).hexdigest()
def canonical(path): return path.read_bytes().replace(b'\r\n', b'\n')
def json_bytes(value): return (json.dumps(value, indent=2, sort_keys=True) + '\n').encode('utf-8')
def run(*args, cwd=None):
    return subprocess.run(list(map(str, args)), cwd=cwd, capture_output=True, text=True, encoding='utf-8',
                          errors='replace', check=True, timeout=90).stdout.strip()


def safe_path(name):
    path = pathlib.PurePosixPath(name)
    require(name and '\\' not in name and ':' not in name and not path.is_absolute()
            and all(part not in ('..', '.') for part in path.parts), 'Unsafe bundle path: ' + name)
    return path


def support(): return json.loads(TRUST.read_text(encoding='utf-8'))


def verify_baseline(root, rules):
    require(run('git', 'rev-parse', 'HEAD', cwd=root) == rules['revision'], 'Unsupported native source revision')
    require(run('git', 'rev-parse', 'HEAD^{tree}', cwd=root) == rules['tree'], 'Unsupported native source tree')
    require(not run('git', 'status', '--porcelain', '--untracked-files=all', cwd=root), 'Native source baseline is not clean')


def verify_package(package=None, check_anchor=True):
    package = package or PACKAGE
    rules = support()
    if check_anchor:
        expected = EXPECTED_MANIFEST
        if expected is None:
            require(not BUNDLED, 'Standalone review requires externally reviewed --manifest-sha256')
            expected = json.loads(ANCHOR.read_text())['manifestSha256']
        require(digest(package / 'bundle-manifest.json') == expected, 'Bundle manifest differs from reviewed external anchor')
    definition = json.loads((package / 'bundle-manifest.json').read_text(encoding='utf-8'))
    require(definition['supportSha256'] == digest(TRUST), 'Bundle support profile differs from reviewed local profile')
    require(json.loads((package / 'support.json').read_text(encoding='utf-8')) == rules, 'Bundle support contents differ')
    actual = {path.relative_to(package).as_posix() for path in package.rglob('*') if path.is_file()}
    require(actual == set(definition['files']) | {'bundle-manifest.json'}, 'Bundle payload set differs')
    for name, expected in definition['files'].items():
        safe_path(name)
        path = package / name
        require(not path.is_symlink() and digest(path) == expected, 'Bundle payload digest differs: ' + name)
    changed = definition['sourceChanges']
    require(len(changed) == 12 and len([entry for entry in changed if entry['new']]) == 5,
            'Unexpected reviewed source patch surface')
    require(len({entry['path'] for entry in changed}) == len(changed), 'Duplicate source patch path')
    for entry in changed:
        safe_path(entry['path'])
        require(entry['path'].endswith('.java') or entry['path'] == NEW_PATHS[-1], 'Unexpected source patch type')
    return rules, definition


def export():
    rules = support()
    verify_baseline(CHECKOUT, rules)
    manifest = json.loads((G_OUTPUT / 'manifest.json').read_text(encoding='utf-8'))
    require(manifest.get('sourceBuild') and manifest.get('validationEnabled') and manifest['revision'] == rules['revision'],
            'Accepted strict G source build required')
    require(digest(G_OUTPUT / 'velocity-W08-G-SOURCE-THROWAWAY.jar') == rules['expectedProxySha256'], 'G artifact changed')
    require(digest(G_OUTPUT / 'w08-native-observer.jar') == rules['expectedObserverSha256'], 'G observer changed')
    require(digest(G_OUTPUT / 'w08-resolved-inputs.json') == rules['expectedResolvedInputsSha256'], 'G dependency inventory changed')
    require(digest(TOOLS / 'native-source-build.init.gradle') == rules['expectedBuildInitSha256'], 'Build init differs')
    require(not PACKAGE.exists(), 'Bundle already exists; verify it or choose a new reviewed version, do not overwrite')
    PACKAGE.mkdir()
    payload = {'support.json': TRUST.read_bytes(), 'tools/native_bundle.py': SCRIPT.read_bytes(),
        'build/native-source-build.init.gradle': (TOOLS / 'native-source-build.init.gradle').read_bytes(),
        'build/native-bundle-check.init.gradle': (TOOLS / 'native-bundle-check.init.gradle').read_bytes(),
        'inputs/resolved-inputs.json': (G_OUTPUT / 'w08-resolved-inputs.json').read_bytes(),
        'observer/W08NativeObserver.java': (TOOLS / 'native-hook/lifecycle/W08NativeObserver.java').read_bytes(),
        'licenses/Velocity-GPL-3.0.txt': canonical(CHECKOUT / 'LICENSE'),
        'licenses/Velocity-API-MIT.txt': canonical(CHECKOUT / 'api/LICENSE'),
        'README.md': (TOOLS / 'native-hook/REVIEW-BUNDLE.md').read_bytes()}
    entries = []
    patches = []
    for item in manifest['sourceInputs']:
        name = item['path']
        require(digest(EXPERIMENT / name) == item['experimentalSha256'], 'Experimental source differs from accepted G: ' + name)
        require(sha(canonical(CHECKOUT / name)) == item['originalSha256'], 'Baseline source differs: ' + name)
        old, new = canonical(CHECKOUT / name), canonical(EXPERIMENT / name)
        entries.append({'path': name, 'new': False, 'before': sha(old), 'after': sha(new)})
        patches.append('diff --git a/' + name + ' b/' + name + '\n')
        patches.extend(difflib.unified_diff(old.decode().splitlines(True), new.decode().splitlines(True),
                                          fromfile='a/' + name, tofile='b/' + name))
    for name in NEW_PATHS:
        new = canonical(EXPERIMENT / name)
        if name in manifest['newSourceHashes']:
            require(digest(EXPERIMENT / name) == manifest['newSourceHashes'][name], 'New G source differs: ' + name)
        entries.append({'path': name, 'new': True, 'before': None, 'after': sha(new)})
        patches += ['diff --git a/' + name + ' b/' + name + '\n', 'new file mode 100644\n']
        patches.extend(difflib.unified_diff([], new.decode().splitlines(True), fromfile='/dev/null', tofile='b/' + name))
    payload['patches/native-hook.patch'] = ''.join(patches).encode('utf-8')
    for name, expected in manifest['lockfiles'].items():
        require(digest(EXPERIMENT / name) == expected, 'G lockfile differs: ' + name)
        payload['locks/' + name] = (EXPERIMENT / name).read_bytes()
    for name, data in payload.items():
        destination = PACKAGE / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
    definition = {'schema': rules['schema'], 'status': rules['status'], 'supportSha256': digest(TRUST),
        'sourceChanges': entries, 'baselineSharedLibraries': manifest['nativeResourceHashes'],
        'files': {name: sha(data) for name, data in sorted(payload.items())}}
    (PACKAGE / 'bundle-manifest.json').write_bytes(json_bytes(definition))
    verify_package(check_anchor=False)
    archive = BASE / 'native-review-v3.zip'
    with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as jar:
        for path in sorted(PACKAGE.rglob('*')):
            if path.is_file():
                info = zipfile.ZipInfo(path.relative_to(PACKAGE).as_posix(), (1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                jar.writestr(info, path.read_bytes())
    return {'bundle': str(PACKAGE), 'archive': str(archive), 'archiveSha256': digest(archive),
            'manifestSha256': digest(PACKAGE / 'bundle-manifest.json'), 'sourceChanges': len(entries), 'newFiles': 5}


def verify_sources(root, definition):
    rules = support()
    require(run('git', 'rev-parse', 'HEAD', cwd=root) == rules['revision'], 'Unsupported reconstructed revision')
    for entry in definition['sourceChanges']:
        require(sha(canonical(root / entry['path'])) == entry['after'], 'Reconstructed source digest differs: ' + entry['path'])
    expected_changed = {entry['path'] for entry in definition['sourceChanges']}
    actual_changed = set(run('git', 'diff', 'HEAD', '--name-only', cwd=root).splitlines())
    require(actual_changed == expected_changed, 'Reconstructed source surface differs')
    allowed_untracked = {path.relative_to(PACKAGE / 'locks').as_posix()
                         for path in (PACKAGE / 'locks').rglob('*') if path.is_file()}
    untracked = set(run('git', 'ls-files', '--others', '--exclude-standard', cwd=root).splitlines())
    require(untracked <= allowed_untracked, 'Unexpected untracked reconstructed input')
    for name in allowed_untracked:
        require(digest(root / name) == digest(PACKAGE / 'locks' / name), 'Reconstructed lockfile differs: ' + name)
    for path, expected in definition['baselineSharedLibraries'].items():
        require(digest(root / path) == expected, 'Bundled native resource changed: ' + path)


def reconstruct():
    rules, definition = verify_package()
    verify_baseline(CHECKOUT, rules)
    root = BASE / ('native-review-rebuild-' + str(time.time_ns()))
    run('git', '-c', 'core.autocrlf=true', 'clone', '--no-hardlinks', '--no-checkout', CHECKOUT, root)
    run('git', '-c', 'core.autocrlf=true', 'checkout', '--detach', rules['revision'], cwd=root)
    verify_baseline(root, rules)
    patch = PACKAGE / 'patches/native-hook.patch'
    run('git', '-c', 'core.autocrlf=true', 'apply', '--check', '--index', patch, cwd=root)
    # Index use is confined to this disposable reconstruction; no commit or main-repo staging occurs.
    run('git', '-c', 'core.autocrlf=true', 'apply', '--index', patch, cwd=root)
    for path in (PACKAGE / 'locks').rglob('*'):
        if path.is_file():
            destination = root / path.relative_to(PACKAGE / 'locks')
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(path, destination)
    verify_sources(root, definition)
    return root


def verify_runtime(artifact, java_home):
    rules = support()
    version = subprocess.run([str(java_home / 'bin/java.exe'), '-version'], capture_output=True, text=True, check=True).stderr
    require('version "25' in version, 'Unsupported Java toolchain major')
    require(digest(artifact) == rules['expectedProxySha256'], 'Unsupported native runtime artifact digest')
    with zipfile.ZipFile(artifact) as jar:
        require(set(rules['requiredEntries']) <= set(jar.namelist()), 'Native runtime API/marker missing')
        require(json.loads(jar.read('META-INF/W08-G-THROWAWAY.json'))['validationEnabled'] is True, 'Strict validation marker absent')
    for name, signatures in rules['publicSignatures'].items():
        output = run(java_home / 'bin/javap.exe', '-public', '-classpath', artifact, name)
        require(all(signature in output for signature in signatures), 'Unsupported native ABI: ' + name)
    return {'runtimeSha256': digest(artifact), 'abiChecked': list(rules['publicSignatures']), 'status': rules['status']}


def compile_observer(root, artifact, java_home):
    classes = root / 'build/w08-review-observer-classes'
    classes.mkdir(parents=True)
    subprocess.run([str(java_home / 'bin/javac.exe'), '-J-Duser.language=en', '-proc:none', '-encoding', 'UTF-8',
        '-cp', str(artifact), '-d', str(classes), str(PACKAGE / 'observer/W08NativeObserver.java')], check=True, timeout=60)
    observer = root / 'build/w08-native-observer.jar'
    with zipfile.ZipFile(observer, 'w', zipfile.ZIP_DEFLATED) as jar:
        contents = {path.relative_to(classes).as_posix(): path.read_bytes() for path in sorted(classes.rglob('*.class'))}
        contents['velocity-plugin.json'] = json.dumps({'id': 'las-w08-native-observer',
            'version': 'w08-g-source-throwaway', 'main': 'com.las.w08native.W08NativeObserver'}).encode()
        for name, data in contents.items():
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            jar.writestr(info, data)
    require(digest(observer) == support()['expectedObserverSha256'], 'Reconstructed observer differs')
    return observer


def build(root, java_home, inventory=None):
    rules, definition = verify_package()
    verify_sources(root, definition)
    version = subprocess.run([str(java_home / 'bin/java.exe'), '-version'], capture_output=True, text=True, check=True).stderr
    require('version "25' in version, 'Unsupported Java toolchain major')
    env = os.environ.copy()
    env['JAVA_HOME'] = str(java_home)
    init = PACKAGE / 'build/native-source-build.init.gradle'
    checker = PACKAGE / 'build/native-bundle-check.init.gradle'
    expected = inventory or PACKAGE / 'inputs/resolved-inputs.json'
    command = [str(root / 'gradlew.bat'), ':velocity-proxy:shadowJar', 'w08ResolvedInputs', 'w08VerifyBundleInputs', '--offline',
        '--write-locks', '--rerun-tasks', '--no-daemon', '--console=plain', '-I', str(init), '-I', str(checker),
        '-Dw08.bundle.inputs=' + str(expected)]
    log = BASE / (root.name + '-build-' + str(time.time_ns()) + '.log')
    with log.open('w', encoding='utf-8') as output:
        process = subprocess.Popen(command, cwd=root, env=env, stdout=output, stderr=subprocess.STDOUT)
        try:
            result = process.wait(timeout=300)
        except subprocess.TimeoutExpired:
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
            process.wait(timeout=10)
            raise AssertionError('Bundle build deadline exceeded; own process tree stopped; see ' + str(log))
    require(result == 0, 'Bundle reconstruction build rejected; see ' + str(log))
    artifact = root / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar'
    checked = verify_runtime(artifact, java_home)
    require(digest(root / 'build/w08-resolved-inputs.json') == rules['expectedResolvedInputsSha256'], 'Rebuild inventory differs')
    verify_sources(root, definition)
    observer = compile_observer(root, artifact, java_home)
    checked.update({'root': str(root), 'artifact': str(artifact), 'observer': str(observer), 'observerSha256': digest(observer),
                    'buildLog': str(log), 'buildLogSha256': digest(log),
                    'bundleManifestSha256': digest(PACKAGE / 'bundle-manifest.json'),
                    'runnerSha256': digest(SCRIPT), 'buildOptions': ['--offline', '--write-locks', '--rerun-tasks'],
                    'dependencyCheck': json.loads((root / 'build/w08-bundle-dependency-check.json').read_text()),
                    'patchGeneratorUsed': False, 'runtimeLaunchRequired': False})
    return checked


def load_review(java_home):
    verify_package()
    evidence = json.loads((BASE / 'native-review-rebuild-evidence.json').read_text())
    require(evidence['bundleManifestSha256'] == digest(PACKAGE / 'bundle-manifest.json'), 'Rebuild refers to a different bundle')
    artifact, observer = pathlib.Path(evidence['artifact']), pathlib.Path(evidence['observer'])
    verify_runtime(artifact, java_home)
    require(digest(observer) == support()['expectedObserverSha256'], 'Review observer artifact changed')
    return artifact, observer, evidence


def compare_artifacts(artifact):
    reference = G_OUTPUT / 'velocity-W08-G-SOURCE-THROWAWAY.jar'
    with zipfile.ZipFile(reference) as before, zipfile.ZipFile(artifact) as after:
        a, b = set(before.namelist()), set(after.namelist())
        different = [name for name in sorted(a & b) if before.read(name) != after.read(name)]
        details = []
        for name in different:
            entry = {'entry': name, 'referenceSha256': sha(before.read(name)), 'rebuiltSha256': sha(after.read(name))}
            if name.endswith(('.json', '.MF', '.properties', '.txt')) or name.startswith('META-INF/services/'):
                entry['diff'] = ''.join(difflib.unified_diff(before.read(name).decode('utf-8', errors='replace').splitlines(True),
                    after.read(name).decode('utf-8', errors='replace').splitlines(True), fromfile='reference', tofile='reconstructed'))
            details.append(entry)
        return {'referenceSha256': digest(reference), 'rebuiltSha256': digest(artifact),
                'added': sorted(b - a), 'removed': sorted(a - b), 'contentDifferences': details}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('export', 'verify', 'reconstruct', 'build', 'runtime', 'compare'))
    parser.add_argument('--root', type=pathlib.Path)
    parser.add_argument('--java-home', type=pathlib.Path)
    parser.add_argument('--artifact', type=pathlib.Path)
    parser.add_argument('--package', type=pathlib.Path, help='Unpacked review payload; external anchor still required')
    parser.add_argument('--baseline', type=pathlib.Path, help='Existing clean exact upstream checkout')
    parser.add_argument('--work-base', type=pathlib.Path, help='Existing isolated generated-output parent')
    parser.add_argument('--manifest-sha256', help='Externally reviewed manifest digest (required for standalone tool)')
    args = parser.parse_args()
    if args.package: PACKAGE = args.package.resolve()
    if args.baseline: CHECKOUT = args.baseline.resolve()
    if args.work_base:
        require(args.work_base.is_dir(), 'Generated-output parent must already exist')
        BASE = args.work_base.resolve()
    EXPECTED_MANIFEST = args.manifest_sha256
    if args.action == 'export': result = export()
    elif args.action == 'verify':
        rules, definition = verify_package()
        result = {'verified': True, 'supportSha256': digest(TRUST), 'payloadFiles': len(definition['files'])}
    elif args.action == 'reconstruct': result = {'root': str(reconstruct()), 'sourcesVerified': True}
    elif args.action == 'runtime': result = verify_runtime(args.artifact, args.java_home)
    elif args.action == 'compare': result = compare_artifacts(args.artifact)
    else:
        root = args.root or reconstruct()
        result = build(root, args.java_home)
        (BASE / 'native-review-rebuild-evidence.json').write_bytes(json_bytes(result))
    print(json.dumps(result, indent=2))
