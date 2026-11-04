"""W08-K THROWAWAY full-source explicit local consumer receipts; based on frozen H plus J.

No business/remote ACK, production activation or upstream stable-API claim.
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

TOOLS = bundle.TOOLS / 'native-hook/consumer-k'
OUTPUT = bundle.BASE / 'native-consumer-k'
REVIEW = TOOLS / 'review.json'
PROXY_API = 'api/src/main/java/com/velocitypowered/api/proxy/ProxyServer.java'
SERVER = 'proxy/src/main/java/com/velocitypowered/proxy/VelocityServer.java'
EVENT_MANAGER = 'proxy/src/main/java/com/velocitypowered/proxy/event/VelocityEventManager.java'
OBSERVATION = 'proxy/src/main/java/com/velocitypowered/proxy/connection/W08NativeObservation.java'
DELIVERY = 'proxy/src/main/java/com/velocitypowered/proxy/connection/W08NativeDelivery.java'
API = 'api/src/main/java/com/velocitypowered/api/proxy/'
MARKER = 'proxy/src/main/resources/META-INF/W08-K-THROWAWAY.json'


def replace(text, old, new):
    bundle.require(text.count(old) == 1, 'K source anchor differs: ' + str(old[:100]))
    return text.replace(old, new)


def init_bytes():
    value = admission.init_bytes()
    value = replace(value, b"'Velocity W08-J THROWAWAY'", b"'Velocity W08-K THROWAWAY'")
    return replace(value, b"'W08-J-source-snapshot16'", b"'W08-K-source-snapshot16'")


def mutate(root):
    changed = (PROXY_API, SERVER, EVENT_MANAGER, OBSERVATION, DELIVERY)
    before = {name: bundle.canonical(root / name) for name in changed}
    text = before[PROXY_API].decode()
    text = replace(text, 'public interface ProxyServer extends Audience {', '''public interface ProxyServer extends Audience {

  /** W08-K experimental local consumer registration; not a service credential or business ACK. */
  default void registerW08RequiredConsumer(Object owner, W08RequiredConsumer consumer) {
    throw new UnsupportedOperationException("W08-K required consumer API unavailable");
  }''')
    (root / PROXY_API).write_bytes(text.encode())
    text = before[SERVER].decode()
    anchor = '  @Override\n  public PluginManager getPluginManager() {'
    text = replace(text, anchor, '''  @Override
  public void registerW08RequiredConsumer(Object owner, com.velocitypowered.api.proxy.W08RequiredConsumer consumer) {
    var container = pluginManager.fromInstance(owner)
        .orElseThrow(() -> new IllegalArgumentException("W08 consumer owner is not a loaded plugin"));
    w08Delivery.registerConsumer(container.getDescription().getId(), consumer);
  }

''' + anchor)
    (root / SERVER).write_bytes(text.encode())
    text = before[EVENT_MANAGER].decode()
    text = replace(text, '  public <E> CompletableFuture<E> fire(final E event) {', '''  public <E> CompletableFuture<E> fire(final E event) {
    CompletableFuture<E> handlers = w08FirePlain(event);
    if (event instanceof com.velocitypowered.api.event.connection.LoginEvent login
        && login.getPlayer() instanceof com.velocitypowered.proxy.connection.client.ConnectedPlayer player) {
      var connection = player.getConnection();
      return handlers.thenCompose(completed -> connection.w08Native.requiredResultReceipt().handleAsync((unused, failure) -> {
        if (failure != null) {
          connection.w08Native.cause("OBSERVER_UNAVAILABLE");
          login.setResult(com.velocitypowered.api.event.ResultedEvent.ComponentResult.denied(
              net.kyori.adventure.text.Component.text("W08 required consumer unavailable")));
        }
        return completed;
      }, connection.eventLoop()));
    }
    return handlers;
  }

  private <E> CompletableFuture<E> w08FirePlain(final E event) {''')
    (root / EVENT_MANAGER).write_bytes(text.encode())
    text = before[OBSERVATION].decode()
    text = replace(text, '    private final CompletableFuture<Void> closedFact = new CompletableFuture<>();',
                   '    private final CompletableFuture<Void> closedFact = new CompletableFuture<>();\n'
                   '    private final CompletableFuture<Void> requiredResult = new CompletableFuture<>();')
    text = replace(text, '    public W08NativeSnapshot snapshot() { return snapshot; }',
                   '    public W08NativeSnapshot snapshot() { return snapshot; }\n'
                   '    public java.util.concurrent.CompletionStage<Void> requiredResultReceipt() {\n'
                   '        return requiredResult.minimalCompletionStage();\n    }')
    text = replace(text, 'new W08NativeObservationEvent("RESULT", snapshot, null)))',
                   'new W08NativeObservationEvent("RESULT", snapshot, null), requiredResult))')
    text = replace(text, 'new W08NativeObservationEvent("CLOSED", snapshot, closeCause));',
                   'new W08NativeObservationEvent("CLOSED", snapshot, closeCause), new CompletableFuture<>());')
    text = replace(text, '        closedFact.complete(null);',
                   '        requiredResult.completeExceptionally(new IllegalStateException("W08 connection closed before receipt"));\n'
                   '        closedFact.complete(null);')
    text = replace(text, 'snapshot.closed() || connection.isClosed() ? "CONNECTION_CLOSED" :',
                   'snapshot.closed() || connection.isClosed() ? "CONNECTION_CLOSED" :\n'
                   '                !requiredResult.isDone() || requiredResult.isCompletedExceptionally() ? "RESULT_RECEIPT_MISSING" :')
    text = replace(text, '        record.put("nativeOutcome", snapshot.outcome());',
                   '        record.put("nativeOutcome", snapshot.outcome());\n'
                   '        record.put("requiredResultConfirmed", requiredResult.isDone() && !requiredResult.isCompletedExceptionally());')
    (root / OBSERVATION).write_bytes(text.encode())
    shutil.copy2(TOOLS / 'W08NativeDelivery.java', root / DELIVERY)
    additions = {API + name: (TOOLS / name).read_bytes() for name in ('W08RequiredConsumer.java', 'W08NativeReceipt.java')}
    additions[MARKER] = bundle.json_bytes({'phase': 'W08-K', 'prototypeOnly': True,
        'requiredLocalConsumerReceipt': True, 'resultReceiptBeforeRegistration': True, 'remoteOrBusinessAcknowledgement': False})
    for name, data in additions.items():
        bundle.require(not (root / name).exists(), 'K addition already exists')
        (root / name).write_bytes(data)
    return before, additions


def observer_source():
    text = (bundle.PACKAGE / 'observer/W08NativeObserver.java').read_text()
    return replace(text, '    @Subscribe(priority = Short.MIN_VALUE) public void pre(', '''    @Subscribe public void requiredConsumer(com.velocitypowered.api.event.proxy.ProxyInitializeEvent event) {
        proxy.registerW08RequiredConsumer(this, fact -> CompletableFuture.completedFuture(
                new com.velocitypowered.api.proxy.W08NativeReceipt(fact.snapshot().handle(), fact.snapshot().sequence(), fact.kind())));
    }
    @Subscribe(priority = Short.MIN_VALUE) public void pre(''').encode()


def compile_observer(candidate, artifact, java_home):
    source = candidate / 'W08NativeObserver.java'
    source.write_bytes(observer_source())
    classes = candidate / 'observer-classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-proc:none', '-encoding', 'UTF-8', '-cp', str(artifact),
                    '-d', str(classes), str(source)], check=True, timeout=60)
    observer = candidate / 'w08-native-observer.jar'
    with zipfile.ZipFile(observer, 'w', zipfile.ZIP_DEFLATED) as jar:
        contents = {path.relative_to(classes).as_posix(): path.read_bytes() for path in sorted(classes.rglob('*.class'))}
        contents['velocity-plugin.json'] = json.dumps({'id': 'las-w08-native-observer',
            'version': 'w08-k-required-consumer', 'main': 'com.las.w08native.W08NativeObserver'}).encode()
        for name, data in contents.items():
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = 0o644 << 16
            jar.writestr(entry, data)
    return observer


def verify_sources(root, sources, j_sources, baseline):
    bundle.require(bundle.run('git', 'rev-parse', 'HEAD', cwd=root) == bundle.support()['revision'], 'K source revision differs')
    expected = set(j_sources) | {PROXY_API, EVENT_MANAGER, API + 'W08RequiredConsumer.java', API + 'W08NativeReceipt.java', MARKER}
    bundle.require(set(sources) == expected and len(sources) == 18, 'K cumulative source surface differs')
    bundle.require(set(bundle.run('git', 'diff', 'HEAD', '--name-only', cwd=root).splitlines()) == expected,
                   'K tracked source surface differs')
    for name, digest in sources.items():
        bundle.require(bundle.sha(bundle.canonical(root / name)) == digest, 'K source digest differs: ' + name)
    for name, digest in baseline['baselineSharedLibraries'].items():
        bundle.require(bundle.digest(root / name) == digest, 'K retained native bytes differ')
    locks = set()
    for path in (bundle.PACKAGE / 'locks').rglob('*'):
        if path.is_file():
            name = path.relative_to(bundle.PACKAGE / 'locks').as_posix()
            locks.add(name)
            bundle.require(bundle.digest(root / name) == bundle.digest(path), 'K lock differs')
    bundle.require(set(bundle.run('git', 'ls-files', '--others', '--exclude-standard', cwd=root).splitlines()) <= locks,
                   'K unexpected untracked input')


def build(java_home, tests):
    _, _, j_manifest = admission.load(java_home)
    rules, baseline = bundle.verify_package()
    OUTPUT.mkdir(exist_ok=True)
    candidate = OUTPUT / ('candidate-' + str(time.time_ns()))
    candidate.mkdir()
    root = bundle.reconstruct()
    bundle.run('git', '-c', 'core.autocrlf=true', 'apply', '--index', admission.DELTA, cwd=root)
    admission.verify_sources(root, j_manifest['sourceHashes'], baseline)
    before, additions = mutate(root)
    patches = []
    for name in sorted(set(before) | set(additions)):
        old = before.get(name, b'')
        new = bundle.canonical(root / name)
        patches.append('diff --git a/' + name + ' b/' + name + '\n')
        if name in additions: patches.append('new file mode 100644\n')
        patches.extend(difflib.unified_diff(old.decode().splitlines(True), new.decode().splitlines(True),
            fromfile='/dev/null' if name in additions else 'a/' + name, tofile='b/' + name))
    delta = candidate / 'required-consumer.patch'
    delta.write_bytes(''.join(patches).encode())
    # Stage only in this disposable clone, preserving an exact cumulative source surface.
    bundle.run('git', '-c', 'core.autocrlf=true', 'add', '--', *before.keys(), *additions.keys(), cwd=root)
    sources = {name: bundle.sha(bundle.canonical(root / name)) for name in set(j_manifest['sourceHashes']) | set(before) | set(additions)}
    verify_sources(root, sources, j_manifest['sourceHashes'], baseline)
    init = candidate / 'required-consumer-build.init.gradle'
    init.write_bytes(init_bytes())
    command = [str(root / 'gradlew.bat'), ':velocity-proxy:shadowJar', 'w08ResolvedInputs', 'w08VerifyBundleInputs',
        '--offline', '--write-locks', '--rerun-tasks', '--no-daemon', '--console=plain', '-I', str(init),
        '-I', str(bundle.PACKAGE / 'build/native-bundle-check.init.gradle'),
        '-Dw08.bundle.inputs=' + str(bundle.PACKAGE / 'inputs/resolved-inputs.json')]
    if tests: command += [':velocity-api:test', ':velocity-native:test', ':velocity-proxy:test']
    log = candidate / 'build.log'
    with log.open('w', encoding='utf-8') as output:
        process = subprocess.Popen(command, cwd=root, env=dict(os.environ, JAVA_HOME=str(java_home)), stdout=output, stderr=subprocess.STDOUT)
        try: code = process.wait(timeout=600)
        except subprocess.TimeoutExpired:
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
            process.wait(timeout=10)
            raise AssertionError('K build deadline exceeded; own process tree stopped')
    bundle.require(code == 0, 'K build failed; see ' + str(log))
    verify_sources(root, sources, j_manifest['sourceHashes'], baseline)
    bundle.require(bundle.digest(root / 'build/w08-resolved-inputs.json') == rules['expectedResolvedInputsSha256'], 'K input inventory differs')
    artifact = candidate / 'velocity-W08-K-SOURCE-THROWAWAY.jar'
    shutil.copy2(root / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar', artifact)
    observer = compile_observer(candidate, artifact, java_home)
    manifest = {'phase': 'W08-K', 'sourceBuild': True, 'validationEnabled': True,
        'requiredLocalConsumerReceipt': True, 'resultReceiptBeforeRegistration': True, 'remoteOrBusinessAcknowledgement': False,
        'root': str(root), 'artifact': str(artifact), 'observer': str(observer), 'revision': rules['revision'], 'tree': rules['tree'],
        'patchedSha256': bundle.digest(artifact), 'observerSha256': bundle.digest(observer), 'deltaSha256': bundle.digest(delta),
        'jProxySha256': j_manifest['patchedSha256'], 'baseBundleManifestSha256': bundle.digest(bundle.PACKAGE / 'bundle-manifest.json'),
        'sourceHashes': sources, 'initSha256': bundle.digest(init), 'generatorSha256': bundle.digest(pathlib.Path(__file__)),
        'templateHashes': {p.name: bundle.digest(p) for p in TOOLS.glob('*.java')},
        'resolvedInputsSha256': bundle.digest(root / 'build/w08-resolved-inputs.json'),
        'dependencyCheck': json.loads((root / 'build/w08-bundle-dependency-check.json').read_text()),
        'upstreamTests': admission.test_results(root) if tests else None, 'buildLog': str(log), 'buildLogSha256': bundle.digest(log)}
    path = candidate / 'manifest.json'
    path.write_bytes(bundle.json_bytes(manifest))
    (OUTPUT / 'latest.json').write_bytes(bundle.json_bytes({'manifest': str(path), 'manifestSha256': bundle.digest(path)}))
    return manifest


def load(java_home):
    rules, _ = bundle.verify_package()
    reviewed = json.loads(REVIEW.read_text())
    latest = json.loads((OUTPUT / 'latest.json').read_text())
    path = pathlib.Path(latest['manifest'])
    bundle.require(path.resolve().is_relative_to(OUTPUT.resolve()), 'K candidate escaped generated output')
    bundle.require(bundle.digest(path) == latest['manifestSha256'], 'K candidate metadata differs')
    manifest = json.loads(path.read_text())
    artifact, observer = pathlib.Path(manifest['artifact']), pathlib.Path(manifest['observer'])
    bundle.require(artifact.parent.resolve() == path.parent.resolve() and observer.parent.resolve() == path.parent.resolve(),
                   'K artifacts escaped reviewed candidate')
    bundle.require(bundle.digest(artifact) == manifest['patchedSha256'] == reviewed['proxySha256'], 'Unsupported K proxy')
    bundle.require(bundle.digest(observer) == manifest['observerSha256'] == reviewed['observerSha256'], 'Unsupported K observer')
    bundle.require(manifest['phase'] == 'W08-K' and manifest['revision'] == rules['revision'] and manifest['tree'] == rules['tree']
        and manifest['jProxySha256'] == json.loads(admission.REVIEW.read_text())['proxySha256']
        and bundle.digest(path.parent / 'required-consumer.patch') == manifest['deltaSha256'] == reviewed['deltaSha256']
        and bundle.digest(path.parent / 'required-consumer-build.init.gradle') == manifest['initSha256'] == bundle.sha(init_bytes())
        and manifest['resolvedInputsSha256'] == rules['expectedResolvedInputsSha256']
        and manifest['baseBundleManifestSha256'] == bundle.digest(bundle.PACKAGE / 'bundle-manifest.json'), 'K source/input profile differs')
    for name, value in manifest['templateHashes'].items(): bundle.require(bundle.digest(TOOLS / name) == value, 'K source template changed')
    version = subprocess.run([str(java_home / 'bin/java.exe'), '-version'], capture_output=True, text=True, check=True).stderr
    bundle.require('version "25' in version, 'K requires Java25')
    with zipfile.ZipFile(artifact) as jar:
        marker = json.loads(jar.read('META-INF/W08-K-THROWAWAY.json'))
        bundle.require(marker['requiredLocalConsumerReceipt'] and marker['resultReceiptBeforeRegistration']
                       and not marker['remoteOrBusinessAcknowledgement'], 'K marker differs')
    for name, signatures in rules['publicSignatures'].items():
        output = bundle.run(java_home / 'bin/javap.exe', '-public', '-classpath', artifact, name)
        bundle.require(all(signature in output for signature in signatures), 'K inherited API differs')
    output = bundle.run(java_home / 'bin/javap.exe', '-public', '-classpath', artifact, 'com.velocitypowered.api.proxy.ProxyServer')
    bundle.require('registerW08RequiredConsumer(java.lang.Object, com.velocitypowered.api.proxy.W08RequiredConsumer)' in output, 'K consumer API absent')
    return artifact, observer, manifest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--tests', action='store_true')
    parser.add_argument('--verify', action='store_true')
    args = parser.parse_args()
    print(json.dumps(load(args.java_home)[2] if args.verify else build(args.java_home, args.tests), indent=2))
