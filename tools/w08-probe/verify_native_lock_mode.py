"""Single-variable W08-H Shadow control: read-only locks versus G's lock-writing mode."""
import argparse
import json
import os
import pathlib
import subprocess
import time
import native_bundle as bundle


def main(java_home):
    rules, definition = bundle.verify_package()
    root = bundle.reconstruct()
    env = dict(os.environ, JAVA_HOME=str(java_home))
    # Same frozen sources, init/checker, offline flag and forced rerun as the accepted build.
    # Only --write-locks is absent from this first control.
    command = [str(root / 'gradlew.bat'), ':velocity-proxy:shadowJar', 'w08ResolvedInputs', 'w08VerifyBundleInputs',
        '--offline', '--rerun-tasks', '--no-daemon', '--console=plain',
        '-I', str(bundle.PACKAGE / 'build/native-source-build.init.gradle'),
        '-I', str(bundle.PACKAGE / 'build/native-bundle-check.init.gradle'),
        '-Dw08.bundle.inputs=' + str(bundle.PACKAGE / 'inputs/resolved-inputs.json')]
    log = bundle.BASE / (root.name + '-read-locks-control.log')
    with log.open('w', encoding='utf-8') as output:
        process = subprocess.Popen(command, cwd=root, env=env, stdout=output, stderr=subprocess.STDOUT)
        try:
            code = process.wait(timeout=300)
        except subprocess.TimeoutExpired:
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], capture_output=True)
            process.wait(timeout=10)
            raise AssertionError('Lock-mode control deadline exceeded')
    bundle.require(code == 0, 'Read-lock control did not compile; see ' + str(log))
    artifact = root / 'proxy/build/libs/velocity-proxy-4.1.0-SNAPSHOT-all.jar'
    comparison = bundle.compare_artifacts(artifact)
    bundle.require(not comparison['added'] and not comparison['removed']
                   and {item['entry'] for item in comparison['contentDifferences']} == {
                       'META-INF/LICENSE.txt', 'META-INF/services/org.spongepowered.configurate.loader.ConfigurationFormat'},
                   'Read-lock control did not reproduce the two-resource difference')
    bundle.require(comparison['rebuiltSha256'] == '3e757cd33b0fb6eb666b66167952dc00d49d957a3ba3d232e2424710bdffc97e',
                   'Read-lock control produced a different unreviewed artifact')
    inventory = root / 'build/w08-resolved-inputs.json'
    bundle.require(bundle.digest(inventory) == rules['expectedResolvedInputsSha256'], 'Read-lock inventory changed')
    read_check = json.loads((root / 'build/w08-bundle-dependency-check.json').read_text())
    bundle.require(read_check['matched'] and read_check['checkedEntries'] == 492, 'Read-lock input check did not cover all records')
    bundle.verify_sources(root, definition)
    # Preserves the accepted H runtime-evidence pointer; this separate control returns its own evidence.
    write_result = bundle.build(root, java_home)
    report = {'slice': 'W08-H single-variable lock-mode control', 'root': str(root),
        'bundleManifestSha256': bundle.digest(bundle.PACKAGE / 'bundle-manifest.json'),
        'readOnlyLocks': {'buildLog': str(log), 'buildLogSha256': bundle.digest(log),
                          'dependencyCheck': read_check, 'artifactComparison': comparison},
        'writeLocks': write_result, 'onlyBuildOptionDifference': '--write-locks', 'passed': True,
        'acceptedRuntimeEvidencePointerReplaced': False}
    path = bundle.BASE / ('native-review-lock-mode-' + str(time.time_ns()) + '.json')
    path.write_bytes(bundle.json_bytes(report))
    print(json.dumps({'passed': True, 'report': str(path), 'readLocksSha256': comparison['rebuiltSha256'],
                      'writeLocksSha256': write_result['runtimeSha256']}, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', required=True, type=pathlib.Path)
    main(parser.parse_args().java_home)
