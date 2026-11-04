"""Capture new login-core JVM/packaging evidence. No service endpoint or provider is installed."""
import argparse
import difflib
import hashlib
import json
import pathlib
import re
import shutil
import os
import subprocess
import time
import xml.etree.ElementTree as ET
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]


def digest(path): return hashlib.sha256(path.read_bytes()).hexdigest()


def disassembly(artifact, name):
    java_home = os.environ.get('JAVA_HOME')
    javap = str(pathlib.Path(java_home) / 'bin/javap.exe') if java_home else 'javap'
    value = subprocess.run([javap, '-p', '-c', '-s', '-constants', '-classpath', str(artifact), name[:-6].replace('/', '.')],
                           capture_output=True, text=True, encoding='utf-8', check=True, timeout=30).stdout
    value = value.replace('com/LZAlien/lASVCPlugin/libs/gson', 'com/google/gson').replace('com.LZAlien.lASVCPlugin.libs.gson', 'com.google.gson')
    # Shadow's ASM rewrite can widen ldc and renumber all later PCs/constant-pool entries.
    blocks = value.split('    Code:')
    normalized = [blocks[0]]
    for block in blocks[1:]:
        labels = {match.group(1): 'I' + str(index) for index, match in enumerate(re.finditer(r'^\s+(\d+):\s+([a-z][a-z0-9_]*)\b', block, re.M))}
        lines = []
        for line in block.splitlines():
            instruction = re.match(r'^(\s+)(\d+):\s+([a-z][a-z0-9_]*)(.*)$', line)
            if instruction:
                opcode, tail = instruction.group(3), instruction.group(4)
                if opcode.startswith('if') or opcode in ('goto', 'goto_w', 'jsr', 'jsr_w'):
                    tail = re.sub(r'\b\d+\b', lambda match: labels.get(match.group(), 'END'), tail, count=1)
                line = labels[instruction.group(2)] + ': ' + ('ldc' if opcode == 'ldc_w' else opcode) + tail
            elif re.match(r'^\s+(?:-?\d+|default):\s+\d+\s*$', line):
                line = re.sub(r'(?<=:)\s*(\d+)', lambda match: ' ' + labels.get(match.group(1), 'END'), line)
            elif re.match(r'^\s+\d+\s+\d+\s+\d+\s+(?:Class|any)', line):
                line = re.sub(r'\b\d+\b', lambda match: labels.get(match.group(), 'END'), line, count=3)
            lines.append(line)
        normalized.append('\n'.join(lines))
    return re.sub(r'\s+', ' ', re.sub(r'#\d+', '#CP', '    Code:'.join(normalized))).strip()


def main(label, expected_failures):
    if not re.fullmatch('[a-z0-9-]{1,48}', label): raise ValueError('Invalid evidence label')
    output = ROOT / 'build/login-core-evidence' / (label + '-' + str(time.time_ns()))
    output.mkdir(parents=True)
    reports = []
    for path in sorted((ROOT / 'build/test-results/test').glob('TEST-*.xml')):
        suite = ET.parse(path).getroot()
        reports.append({'name': suite.attrib['name'], 'sha256': digest(path),
            **{key: int(suite.attrib.get(key, '0')) for key in ('tests', 'skipped', 'failures', 'errors')},
            'failedCases': [case.attrib['name'] for case in suite.findall('testcase')
                            if case.find('failure') is not None or case.find('error') is not None]})
        (output / 'reports').mkdir(exist_ok=True)
        shutil.copy2(path, output / 'reports' / path.name)
    counts = {key: sum(report[key] for report in reports) for key in ('tests', 'skipped', 'failures', 'errors')}
    if not reports or counts['failures'] != expected_failures or counts['errors'] or counts['skipped']:
        raise AssertionError('Unexpected test results: ' + json.dumps(counts))
    source_files = list((ROOT / 'src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/login').glob('*.kt'))
    source_files += list((ROOT / 'src/test/kotlin/com/LZAlien/lASVCPlugin/gateway/login').glob('*.kt'))
    source_files.append(ROOT / 'src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/LasLogAdmissionClient.kt')
    source_files.append(ROOT / 'src/main/kotlin/com/LZAlien/lASVCPlugin/gateway/GatewayHttpTransport.kt')
    sources = {}
    for path in sorted(source_files):
        name = path.relative_to(ROOT).as_posix()
        sources[name] = digest(path)
        destination = output / 'sources' / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, destination)
    artifacts = {}
    packaged_core = None
    relocated = []
    if not expected_failures:
        for suffix in ('', '-all'):
            path = ROOT / ('build/libs/LASVCPlugin-1.0-SNAPSHOT' + suffix + '.jar')
            with zipfile.ZipFile(path) as jar:
                entries = jar.namelist()
                required = 'com/LZAlien/lASVCPlugin/gateway/login/LoginCoordinator.class'
                if required not in entries or 'com/LZAlien/lASVCPlugin/gateway/login/RoutingRules.class' not in entries:
                    raise AssertionError('Login core missing from normal artifact')
                if any('/w08/' in name or '/w08limbo/' in name or '/w08paper/' in name or '/w08papergateway/' in name or '/w08login/' in name
                       or name.startswith(('net/elytrium/', 'org/bukkit/', 'com/las/w08', 'com/las/w09', 'com/velocitypowered/api/proxy/W08'))
                       for name in entries): raise AssertionError('Probe/reference/native experiment leaked into normal artifact')
                if json.loads(jar.read('velocity-plugin.json'))['id'] != 'lasvcplugin': raise AssertionError('Plugin entry metadata changed')
                core = {name: hashlib.sha256(jar.read(name)).hexdigest() for name in entries
                        if name.startswith('com/LZAlien/lASVCPlugin/gateway/login/') and name.endswith('.class')}
                if packaged_core is None:
                    packaged_core = core
                    for name, value in core.items():
                        if digest(ROOT / 'build/classes/kotlin/main' / name) != value:
                            raise AssertionError('Normal JAR login core differs from compiled classes')
                elif core != packaged_core:
                    differences = {name for name in set(core) | set(packaged_core) if core.get(name) != packaged_core.get(name)}
                    allowed = {'com/LZAlien/lASVCPlugin/gateway/login/HttpLoginBackend.class', 'com/LZAlien/lASVCPlugin/gateway/login/HttpLoginBackend$WhenMappings.class'}
                    if not differences <= allowed: raise AssertionError('Unexpected bundled core byte changes: ' + str(differences))
                    for name in sorted(differences):
                        before = disassembly(ROOT / 'build/libs/LASVCPlugin-1.0-SNAPSHOT.jar', name)
                        after = disassembly(path, name)
                        if before != after: raise AssertionError('Relocated instruction/signature changes: ' + name + '\n' + '\n'.join(difflib.unified_diff(before.split(' '), after.split(' '))))
                        relocated.append({'class': name, 'plainSha256': packaged_core[name], 'bundledSha256': core[name],
                                          'normalizedDisassemblySha256': hashlib.sha256(before.encode()).hexdigest()})
            artifacts[path.name] = digest(path)
    evidence = {'slice': 'new-login-coordination-core', 'label': label, 'expectedRedFailures': expected_failures,
        'counts': counts, 'reports': reports, 'sourceHashes': sources, 'artifacts': artifacts,
        'packagedCoreClassCount': 0 if packaged_core is None else len(packaged_core),
        'classComparison': 'Plain bytes match compiled classes; bundled bytes identical except named Gson-relocated HTTP classes with javap instruction/signature comparison',
        'relocatedClassComparisons': relocated,
        'scope': 'Main-source core with asynchronous adapter fixtures/loopback admission, not real LASLOG registration or native/waiting entry wiring'}
    path = output / 'evidence.json'
    path.write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'report': str(path), 'counts': counts, 'artifacts': artifacts}, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--label', required=True)
    parser.add_argument('--expect-failures', type=int, default=0)
    args = parser.parse_args()
    main(args.label, args.expect_failures)
