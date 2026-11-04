"""W08-H actual incompatible-input probes in disposable bundle copies/checkouts; no source generator."""
import argparse
import json
import pathlib
import shutil
import subprocess
import time
import native_bundle as bundle


def main(java_home):
    rules, definition = bundle.verify_package()
    output = bundle.BASE / ('native-review-checks-' + str(time.time_ns()))
    output.mkdir()
    results = []

    def reject(name, action, message):
        try:
            action()
        except AssertionError as failure:
            bundle.require(message in str(failure), 'Wrong rejection for ' + name + ': ' + str(failure))
            results.append({'case': name, 'rejected': True, 'reason': str(failure)})
            return str(failure)
        raise AssertionError('Incompatible input was accepted: ' + name)

    anchor = json.loads(bundle.ANCHOR.read_text())
    bundle.require(bundle.digest(bundle.PACKAGE.with_suffix('.zip')) == anchor['archiveSha256'], 'Frozen ZIP differs')
    for filename, expected in rules['verifiedReferencePlugins'].items():
        bundle.require(bundle.digest(bundle.ROOT / 'ref' / filename) == expected, 'Reference input changed')

    patch_name = 'patches/native-hook.patch'
    for kind in ('payload-tamper', 'unexpected-payload', 'self-consistent-manifest-rewrite'):
        copy = output / kind
        shutil.copytree(bundle.PACKAGE, copy)
        if kind == 'unexpected-payload':
            (copy / 'extra.java').write_text('unreviewed input\n')
            message = 'Bundle payload set differs'
        else:
            patch = copy / patch_name
            patch.write_bytes(patch.read_bytes() + b'\n# unreviewed alteration\n')
            message = 'Bundle payload digest differs'
            if kind == 'self-consistent-manifest-rewrite':
                manifest = json.loads((copy / 'bundle-manifest.json').read_text())
                manifest['files'][patch_name] = bundle.digest(patch)
                (copy / 'bundle-manifest.json').write_bytes(bundle.json_bytes(manifest))
                message = 'Bundle manifest differs from reviewed external anchor'
        reject(kind, lambda copy=copy: bundle.verify_package(copy), message)

    standalone = subprocess.run(['python', str(bundle.PACKAGE / 'tools/native_bundle.py'), 'verify'],
        capture_output=True, text=True, timeout=30)
    bundle.require(standalone.returncode != 0 and 'externally reviewed --manifest-sha256' in standalone.stderr,
                   'Standalone tool trusted its own unauthenticated manifest')
    results.append({'case': 'standalone-without-external-anchor', 'rejected': True})
    reject('different-real-repository-revision', lambda: bundle.verify_baseline(bundle.ROOT, rules),
           'Unsupported native source revision')

    baseline = output / 'dirty-baseline'
    bundle.run('git', '-c', 'core.autocrlf=true', 'clone', '--no-hardlinks', bundle.CHECKOUT, baseline)
    bundle.verify_baseline(baseline, rules)
    (baseline / 'unreviewed-input.txt').write_text('dirty baseline\n')
    reject('dirty-exact-revision-baseline', lambda: bundle.verify_baseline(baseline, rules), 'baseline is not clean')

    root = bundle.reconstruct()
    # This is a separate newly reconstructed checkout, not the accepted build-evidence root.
    mutations = [
        ('changed-native-source', root / definition['sourceChanges'][0]['path'], 'Reconstructed source digest differs'),
        ('changed-native-binary-resource', root / next(iter(definition['baselineSharedLibraries'])), 'Reconstructed source surface differs'),
        ('changed-lockfile', root / 'gradle.lockfile', 'Reconstructed lockfile differs')]
    for name, path, message in mutations:
        original = path.read_bytes()
        try:
            path.write_bytes(original + b'\nUNREVIEWED\n')
            reject(name, lambda: bundle.verify_sources(root, definition), message)
        finally:
            path.write_bytes(original)
    unexpected = root / 'proxy/src/main/java/UnreviewedInput.java'
    try:
        unexpected.write_text('class UnreviewedInput {}\n')
        reject('extra-untracked-java-source', lambda: bundle.verify_sources(root, definition), 'Unexpected untracked reconstructed input')
    finally:
        unexpected.unlink()
    bundle.verify_sources(root, definition)

    reject('unmodified-official-runtime', lambda: bundle.verify_runtime(
        bundle.BASE / 'velocity-4.1.0-SNAPSHOT-16.jar', java_home), 'Unsupported native runtime artifact digest')
    reject('same-classes-but-different-resources', lambda: bundle.verify_runtime(bundle.BASE /
        'native-review-rebuild-1792854693647869400/proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar', java_home),
        'Unsupported native runtime artifact digest')

    wrong_inputs = json.loads((bundle.PACKAGE / 'inputs/resolved-inputs.json').read_text())
    altered = next(entry for entry in wrong_inputs if entry['project'] == ':velocity-api'
                   and entry['configuration'] == 'compileClasspath' and 'velocity-brigadier' in entry['component'])
    altered['sha256'] = '0' * 64
    inventory = output / 'wrong-brigadier-content.json'
    inventory.write_bytes(bundle.json_bytes(wrong_inputs))
    reason = reject('wrong-snapshot-content-before-consumer', lambda: bundle.build(root, java_home, inventory),
                    'Bundle reconstruction build rejected; see ')
    log_path = pathlib.Path(reason.split('; see ', 1)[1])
    log = log_path.read_text(encoding='utf-8')
    bundle.require('W08 bundle dependency content differs; consumer refused' in log, 'Wrong Gradle rejection')
    bundle.require('> Task :velocity-api:compileJava FAILED' in log and '> Task :velocity-proxy:shadowJar' not in log
                   and not list((root / 'api/build/classes').rglob('*.class'))
                   and not (root / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar').exists(),
                   'Incompatible dependency produced native API classes or a proxy archive')
    shutil.copy2(root / 'build/w08-bundle-dependency-check.json', output / 'rejected-dependency-check.json')
    results[-1].update({'dependencyLog': str(log_path), 'dependencyLogSha256': bundle.digest(log_path),
                       'apiCompilerOutputAndProxyArchiveAbsent': True})
    report = {'slice': 'W08-H incompatible-input rejection probes', 'bundleManifestSha256': anchor['manifestSha256'],
              'checksPassed': len(results), 'checks': results, 'mutationCheckout': str(root),
              'acceptedBuildCheckoutMutated': False, 'runtimeLaunched': False}
    (output / 'evidence.json').write_bytes(bundle.json_bytes(report))
    print(json.dumps({'checksPassed': len(results), 'report': str(output / 'evidence.json')}, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', required=True, type=pathlib.Path)
    main(parser.parse_args().java_home)
