"""W08-G THROWAWAY complete pinned Velocity Java-source build, not a binary overlay or release.

Requires the clean pinned checkout under build/w08-probe/velocity-source-snapshot16.
Build network/JDK/cache settings are external environment/arguments, never persisted project defaults.
"""
import argparse
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import threading
import time
import xml.etree.ElementTree as ET
import zipfile
from prepare_native_hook import API, PROXY, PATHS, SOURCE_PINS, modify, stable_entry
from run import ROOT, REFERENCES, require, digest

REVISION = REFERENCES['4.1.0-SNAPSHOT-16']['source']
BASE = ROOT / 'build' / 'w08-probe'
CHECKOUT = BASE / 'velocity-source-snapshot16'
WORK = BASE / 'velocity-native-source-snapshot16'
OUTPUT = BASE / 'native-source-snapshot16'


def validate_response_patch(text):
    old = '''              final GameProfile profile;
              try {
                profile = GENERAL_GSON.fromJson(response.body(), GameProfile.class);
              } catch (RuntimeException w08InvalidResponse) {
                mcConnection.w08Native.result("SESSION_RESPONSE_INVALID", null, false);
                throw w08InvalidResponse;
              }
              boolean w08KeyAccepted = true;'''
    new = '''              final GameProfile profile;
              try {
                var decoded = com.google.gson.JsonParser.parseString(response.body());
                if (!decoded.isJsonObject()) throw new IllegalArgumentException("Session profile object required");
                var fields = decoded.getAsJsonObject();
                var id = fields.get("id");
                var name = fields.get("name");
                var properties = fields.get("properties");
                if (id == null || !id.isJsonPrimitive() || !id.getAsJsonPrimitive().isString()
                    || !id.getAsString().matches("[0-9a-fA-F]{32}")
                    || name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()
                    || !name.getAsString().matches("[A-Za-z0-9_]{1,16}")
                    || !name.getAsString().equalsIgnoreCase(login.getUsername())
                    || properties == null || !properties.isJsonArray()) {
                  throw new IllegalArgumentException("Invalid session profile fields");
                }
                for (var property : properties.getAsJsonArray()) {
                  if (!property.isJsonObject()) throw new IllegalArgumentException("Invalid session property");
                  var item = property.getAsJsonObject();
                  for (var key : java.util.List.of("name", "value")) {
                    if (!item.has(key) || !item.get(key).isJsonPrimitive()
                        || !item.get(key).getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Invalid session property field");
                  }
                  if (item.has("signature") && (!item.get("signature").isJsonPrimitive()
                      || !item.get("signature").getAsJsonPrimitive().isString())) throw new IllegalArgumentException("Invalid property signature field");
                }
                profile = GENERAL_GSON.fromJson(decoded, GameProfile.class);
                if (profile == null || profile.getId() == null || profile.getName() == null) throw new IllegalArgumentException("Session profile missing");
              } catch (RuntimeException w08InvalidResponse) {
                mcConnection.w08Native.result("SESSION_RESPONSE_INVALID", null, false);
                inbound.disconnect(Component.translatable("multiplayer.disconnect.authservers_down"));
                return;
              }
              boolean w08KeyAccepted = true;'''
    require(text.count(old) == 1, 'Strict-response source anchor changed')
    text = text.replace(old, new, 1)
    needle = '''                  inbound.disconnect(
                      Component.translatable("multiplayer.disconnect.invalid_public_key"));'''
    require(text.count(needle) == 1, 'Secure-key source branch changed')
    # The original branch could continue after requesting disconnect: strict variant ends it explicitly.
    text = text.replace(needle, needle + '\n                  return;', 1)
    for anchor in ('      if (playerKey.hasExpired()) {', '      if (!isKeyValid) {'):
        require(text.count(anchor) == 1, 'Secure-profile validator source branch differs')
        text = text.replace(anchor, anchor + '\n        mcConnection.w08Native.result("CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", null, false);', 1)
    anchor = '''      inbound.disconnect(Component.translatable("multiplayer.disconnect.missing_public_key"));'''
    require(text.count(anchor) == 1, 'Missing secure-profile source branch differs')
    text = text.replace(anchor, '      mcConnection.w08Native.result("CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", null, false);\n' + anchor, 1)
    return text


def git(*arguments, cwd=CHECKOUT):
    return subprocess.run(['git', *arguments], cwd=cwd, text=True, encoding='utf-8', capture_output=True, check=True).stdout.strip()


def prepare_sources(validation=False):
    require(git('rev-parse', 'HEAD') == REVISION and not git('status', '--porcelain'), 'Clean fixed baseline source checkout required')
    if not WORK.exists():
        subprocess.run(['git', 'clone', '--local', '--no-hardlinks', '--no-checkout', str(CHECKOUT), str(WORK)], check=True)
        subprocess.run(['git', 'checkout', '--detach', REVISION], cwd=WORK, check=True)
    require(git('rev-parse', 'HEAD', cwd=WORK) == REVISION, 'Wrong experimental source revision')
    expected_changed = set(PATHS) | {PROXY + 'VelocityServer.java'}
    require(set(git('diff', '--name-only', cwd=WORK).splitlines()) <= expected_changed,
            'Unexpected tracked change in experimental source tree; inspect before building')
    expected_new = {API + 'event/connection/W08NativeObservationEvent.java', API + 'proxy/W08NativeSnapshot.java',
                    PROXY + 'connection/W08NativeObservation.java', PROXY + 'connection/W08NativeDelivery.java',
                    'proxy/src/main/resources/META-INF/W08-G-THROWAWAY.json'}
    untracked = git('ls-files', '--others', '--exclude-standard', cwd=WORK).splitlines()
    require(all(path in expected_new or path.endswith('gradle.lockfile') for path in untracked),
            'Unexpected untracked input in experimental source tree; inspect before building')
    OUTPUT.mkdir(parents=True, exist_ok=True)
    template = ROOT / 'tools' / 'w08-probe' / 'native-hook'
    inputs = []
    for path in [*PATHS, PROXY + 'VelocityServer.java']:
        original = CHECKOUT / path
        canonical = hashlib.sha256(original.read_bytes().replace(b'\r\n', b'\n')).hexdigest()
        require(canonical == SOURCE_PINS[path], 'Canonical LF source pin differs: ' + path)
        text = modify(path, original.read_text(encoding='utf-8'), lifecycle=True)
        if validation and path.endswith('/InitialLoginSessionHandler.java'):
            text = validate_response_patch(text)
        if path.endswith('/VelocityServer.java'):
            # Full source build resolves unrelocated dependencies; upstream Shadow performs relocation.
            text = text.replace('import com.velocitypowered.proxy.bstats.MetricsBase;', 'import org.bstats.MetricsBase;')
        target = WORK / path
        target.write_text(text, encoding='utf-8')
        inputs.append({'path': path, 'originalSha256': canonical, 'checkoutBytesSha256': digest(original),
                       'experimentalSha256': digest(target)})
    for filename, module, package in (
        ('W08NativeSnapshot.java', 'api', 'com/velocitypowered/api/proxy'),
        ('W08NativeObservationEvent.java', 'api', 'com/velocitypowered/api/event/connection'),
        ('W08NativeObservation.java', 'proxy', 'com/velocitypowered/proxy/connection'),
        ('W08NativeDelivery.java', 'proxy', 'com/velocitypowered/proxy/connection')):
        source = template / filename if module == 'api' else template / 'lifecycle' / filename
        destination = WORK / module / 'src/main/java' / package / filename
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, destination)
    marker = WORK / 'proxy/src/main/resources/META-INF/W08-G-THROWAWAY.json'
    marker.parent.mkdir(parents=True, exist_ok=True)
    marker.write_text(json.dumps({'scope': 'W08-G experimental complete Java-source build, not official Velocity',
        'revision': REVISION, 'validationEnabled': validation,
        'lifecycleSource': 'W08-F bounded local completion and registration guard'}, indent=2) + '\n', encoding='utf-8')
    return inputs


def upstream_test_results():
    results = {}
    for module in ('api', 'native', 'proxy'):
        folder = WORK / module / 'build/test-results/test'
        suites = []
        for report in sorted(folder.glob('TEST-*.xml')):
            root = ET.parse(report).getroot()
            suites.append({'suite': root.attrib['name'],
                **{field: int(root.attrib.get(field, 0)) for field in ('tests', 'failures', 'errors', 'skipped')},
                'skippedCases': [case.attrib['name'] for case in root.findall('testcase') if case.find('skipped') is not None],
                'reportSha256': digest(report)})
        require(suites, 'Upstream test reports missing for ' + module)
        total = {field: sum(suite[field] for suite in suites) for field in ('tests', 'failures', 'errors', 'skipped')}
        total['passed'] = total['tests'] - total['skipped'] - total['failures'] - total['errors']
        results[module] = {'counts': total, 'suites': suites}
    return results


def build(java_home, offline=False, validation=False, rerun=False, run_tests=False):
    inputs = prepare_sources(validation)
    env = os.environ.copy()
    env['JAVA_HOME'] = str(java_home)
    # Respect an explicitly supplied cache; do not adopt this machine's stale GRADLE_USER_HOME.
    require(pathlib.Path(env.get('GRADLE_USER_HOME', pathlib.Path.home() / '.gradle')).is_dir(), 'Use a valid external GRADLE_USER_HOME')
    command = [str(WORK / 'gradlew.bat'), ':velocity-proxy:shadowJar', 'w08ResolvedInputs', '--write-locks',
               '--no-daemon', '--console=plain', '-I', str(ROOT / 'tools/w08-probe/native-source-build.init.gradle')]
    if rerun: command.append('--rerun-tasks')
    if run_tests: command += [':velocity-api:test', ':velocity-native:test', ':velocity-proxy:test']
    if offline: command.append('--offline')
    proxy = env.get('W08_GRADLE_PROXY')
    if proxy:
        host, port = proxy.rsplit(':', 1)
        command += [f'-Dhttps.proxyHost={host}', f'-Dhttps.proxyPort={port}', f'-Dhttp.proxyHost={host}', f'-Dhttp.proxyPort={port}',
                    '-Dhttp.nonProxyHosts=repo.maven.apache.org']
    stamp = str(time.time_ns())
    log_path = OUTPUT / ('build-' + stamp + '.log')
    with log_path.open('w', encoding='utf-8') as log:
        process = subprocess.Popen(command, cwd=WORK, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   encoding='utf-8', errors='replace', text=True)
        timed_out = threading.Event()
        def expire():
            if process.poll() is None:
                timed_out.set()
                subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
        watchdog = threading.Timer(600, expire)
        watchdog.daemon = True
        watchdog.start()
        try:
            for line in process.stdout:
                print(line, end='', flush=True)
                log.write(line)
            require(process.wait(timeout=10) == 0 and not timed_out.is_set(), 'Complete source build failed; see ' + str(log_path))
        finally:
            watchdog.cancel()
            if process.poll() is None: process.terminate(); process.wait(timeout=10)
    original = WORK / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar'
    artifact = OUTPUT / 'velocity-W08-G-SOURCE-THROWAWAY.jar'
    shutil.copy2(original, artifact)
    observer_classes = OUTPUT / 'observer-classes'
    if observer_classes.exists(): shutil.rmtree(observer_classes)
    observer_classes.mkdir()
    observer_source = ROOT / 'tools/w08-probe/native-hook/lifecycle/W08NativeObserver.java'
    subprocess.run([str(java_home / 'bin/javac.exe'), '-J-Duser.language=en', '-proc:none', '-encoding', 'UTF-8',
                    '-cp', str(artifact), '-d', str(observer_classes), str(observer_source)], check=True, timeout=60)
    observer = OUTPUT / 'w08-native-observer.jar'
    with zipfile.ZipFile(observer, 'w', zipfile.ZIP_DEFLATED) as jar:
        for path in sorted(observer_classes.rglob('*.class')):
            jar.writestr(stable_entry(path.relative_to(observer_classes).as_posix()), path.read_bytes())
        jar.writestr(stable_entry('velocity-plugin.json'), json.dumps({'id': 'las-w08-native-observer',
            'version': 'w08-g-source-throwaway', 'main': 'com.las.w08native.W08NativeObserver'}))
    resolved = WORK / 'build/w08-resolved-inputs.json'
    shutil.copy2(resolved, OUTPUT / resolved.name)
    (OUTPUT / 'source.patch').write_text(git('diff', '--binary', cwd=WORK) + '\n', encoding='utf-8')
    resolved_records = json.loads(resolved.read_text())
    tests = upstream_test_results() if run_tests else None
    if tests:
        (OUTPUT / ('upstream-test-results-' + stamp + '.json')).write_text(json.dumps(tests, indent=2) + '\n', encoding='utf-8')
    manifest = {'scope': 'Experimental complete upstream Java-source build; bundled native resources not rebuilt; not official release',
        'sourceBuild': True, 'validationEnabled': validation, 'revision': REVISION, 'tree': git('rev-parse', 'HEAD^{tree}'),
        'sourceInputs': inputs, 'patchedSha256': digest(artifact), 'observerSha256': digest(observer),
        'originalSha256': REFERENCES['4.1.0-SNAPSHOT-16']['sha256'], 'generatorSha256': digest(pathlib.Path(__file__)),
        'resolvedInputsSha256': digest(resolved), 'resolvedInputCount': len(resolved_records),
        'resolvedUniqueArtifactCount': len({(item['component'], item['file'], item['sha256']) for item in resolved_records}),
        'lockfiles': {path.relative_to(WORK).as_posix(): digest(path) for path in WORK.rglob('*gradle.lockfile')},
        'buildLog': log_path.name, 'buildLogSha256': digest(log_path), 'allJavaTasksRerun': rerun,
        'upstreamTestsRequested': run_tests,
        'upstreamTestCounts': {module: result['counts'] for module, result in tests.items()} if tests else None,
        'javaVersion': subprocess.run([str(java_home / 'bin/java.exe'), '-version'], capture_output=True, text=True).stderr.strip(),
        'newSourceHashes': {path.relative_to(WORK).as_posix(): digest(path) for path in WORK.rglob('W08Native*.java')
            if 'src/main/java' in path.as_posix()},
        'nativeResourceHashes': {path.relative_to(WORK).as_posix(): digest(path)
            for path in (WORK / 'native/src/main/resources').rglob('*') if path.is_file()},
        'buildScripts': {path: digest(CHECKOUT / path) for path in ('settings.gradle.kts', 'build.gradle.kts',
            'gradle/libs.versions.toml', 'gradle/wrapper/gradle-wrapper.properties', 'proxy/build.gradle.kts')},
        'initSha256': digest(ROOT / 'tools/w08-probe/native-source-build.init.gradle'),
        'sourcePatchSha256': digest(OUTPUT / 'source.patch'),
        'upstreamBaselineArtifactSha256': digest(CHECKOUT / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar')
            if (CHECKOUT / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar').is_file() else None,
        'templateHashes': {path.relative_to(ROOT / 'tools/w08-probe/native-hook').as_posix(): digest(path)
            for path in (ROOT / 'tools/w08-probe/native-hook').rglob('*.java')}}
    (OUTPUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    (OUTPUT / ('manifest-' + stamp + '.json')).write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    return artifact, observer, manifest


def load():
    manifest = json.loads((OUTPUT / 'manifest.json').read_text(encoding='utf-8'))
    artifact = OUTPUT / 'velocity-W08-G-SOURCE-THROWAWAY.jar'
    observer = OUTPUT / 'w08-native-observer.jar'
    require(manifest.get('sourceBuild') and manifest['revision'] == REVISION and digest(artifact) == manifest['patchedSha256']
            and digest(observer) == manifest['observerSha256'], 'Source-built artifact/observer manifest mismatch')
    return artifact, observer, manifest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', required=True, type=pathlib.Path)
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--prepare-only', action='store_true')
    parser.add_argument('--strict-validation', action='store_true', help='Apply W08-G strict HTTP200 identity/schema checks')
    parser.add_argument('--rerun-tasks', action='store_true', help='Re-execute all source compile/archive tasks')
    parser.add_argument('--tests', action='store_true', help='Run the upstream API/native/proxy Java test suites')
    parser.add_argument('--verify-rebuild', action='store_true', help='Repeat a full task rebuild and compare local artifact hashes')
    args = parser.parse_args()
    if args.prepare_only:
        print(json.dumps({'sourceInputs': prepare_sources(args.strict_validation)}, indent=2))
    else:
        artifact, observer, manifest = build(args.java_home, args.offline, args.strict_validation, args.rerun_tasks, args.tests)
        if args.verify_rebuild:
            _, _, rebuilt = build(args.java_home, args.offline, args.strict_validation, True, args.tests)
            require(manifest['patchedSha256'] == rebuilt['patchedSha256'] and manifest['observerSha256'] == rebuilt['observerSha256']
                and manifest['resolvedInputsSha256'] == rebuilt['resolvedInputsSha256'], 'Complete-source same-input rebuild differs')
            result = {'sameInputRebuildVerified': True, 'firstBuildLog': manifest['buildLog'], 'secondBuildLog': rebuilt['buildLog'],
                      'proxySha256': rebuilt['patchedSha256'], 'observerSha256': rebuilt['observerSha256'],
                      'resolvedInputsSha256': rebuilt['resolvedInputsSha256']}
            (OUTPUT / 'rebuild-evidence.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
            print(json.dumps(result, indent=2))
        print(json.dumps({'artifact': str(artifact), 'observer': str(observer), 'manifest': manifest}, indent=2))
