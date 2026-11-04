"""W08-N recent-observation leases and producer CAS on real held K connections; fixture only.

One command: python tools/w08-probe/run_native_liveness.py --java-home "$env:JAVA_HOME"
"""
import argparse
import concurrent.futures
import json
import os
import pathlib
import sqlite3
import subprocess
import sys
import uuid
import zipfile
from prepare_native_consumer import load
from run import ROOT, NativeTargetCounter, digest, require
from run_native_fact_bridge import CollectorProcess, Proxy, SOURCE as L_SOURCE, request, wait_until

COLLECTOR = ROOT / 'tools/w08-probe/native_liveness_collector.py'
MODES = ('normal-close', 'history-only', 'renewal-controls', 'expiry', 'proxy-crash', 'replacement', 'inflight-fence',
         'collector-restart', 'activation-race', 'revocation')
BASE = '/__w08_n'
PROTOCOL = 'w08-n-liveness-v1'


def change(text, old, new):
    require(text.count(old) == 1, 'N source anchor differs: ' + old[:100])
    return text.replace(old, new)


def bridge_source():
    text = L_SOURCE.read_text(encoding='utf-8').replace('W08FactBridge', 'W08LivenessBridge')
    text = change(text, '    private com.velocitypowered.api.scheduler.ScheduledTask poll;', '''    private com.velocitypowered.api.scheduler.ScheduledTask poll;
    private com.velocitypowered.api.scheduler.ScheduledTask observations;
    private final AtomicBoolean localProbed = new AtomicBoolean();
    private volatile long generation;
    private final Map<UUID, Observation> observed = new ConcurrentHashMap<>();
    private static final class Observation {
        final com.velocitypowered.proxy.connection.client.ConnectedPlayer player;
        final AtomicBoolean inFlight = new AtomicBoolean();
        long sequence;
        volatile boolean stopped;
        Observation(com.velocitypowered.proxy.connection.client.ConnectedPlayer player) { this.player = player; }
    }''')
    text = change(text, '    @Subscribe public void initialize(ProxyInitializeEvent event) {', '''    @Subscribe public com.velocitypowered.api.event.EventTask initialize(ProxyInitializeEvent event) {
        return com.velocitypowered.api.event.EventTask.resumeWhenComplete(activate().thenRun(this::initializeReady));
    }
    private void initializeReady() {''')
    text = change(text, '        emit("INVENTORY", "producerInstanceId", producer, "plugins",', '''        observations = proxy.getScheduler().buildTask(this, this::sample).repeat(Duration.ofMillis(100)).schedule();
        emit("INVENTORY", "producerInstanceId", producer, "generation", generation, "plugins",''')
    text = change(text, '    @Subscribe public void login(LoginEvent event) { emit("LOGIN", "name", event.getPlayer().getUsername()); }', '''    @Subscribe public com.velocitypowered.api.event.EventTask login(LoginEvent event) {
        emit("LOGIN", "name", event.getPlayer().getUsername());
        if (!(event.getPlayer() instanceof com.velocitypowered.proxy.connection.client.ConnectedPlayer player)) {
            throw new IllegalStateException("W08-N fixed native Player required");
        }
        observed.put(player.w08NativeSnapshot().handle(), new Observation(player));
        // Hold before formal registration, without blocking its native event loop.
        var done = new CompletableFuture<Void>();
        var scheduled = new java.util.concurrent.atomic.AtomicReference<com.velocitypowered.api.scheduler.ScheduledTask>();
        scheduled.set(proxy.getScheduler().buildTask(this, () -> {
            if (!player.isActive() || Files.isRegularFile(control.resolve("release-login"))) {
                done.complete(null);
                if (scheduled.get() != null) scheduled.get().cancel();
            }
        }).delay(Duration.ofMillis(10)).repeat(Duration.ofMillis(50)).schedule());
        return com.velocitypowered.api.event.EventTask.resumeWhenComplete(done);
    }''')
    text = change(text, '    private void emitState(Operation operation) {', '''    private URI observationUri(String path) {
        return URI.create("http://" + endpoint.getAuthority() + "/__w08_n" + path);
    }
    private CompletableFuture<Long> activate() {
        var get = HttpRequest.newBuilder(observationUri("/generations/current")).timeout(Duration.ofMillis(timeout))
            .header("Authorization", "Bearer " + credential).GET().build();
        return send(get).thenCompose(response -> {
            if (response.statusCode() != 200) throw new IllegalStateException("W08-N generation read refused");
            long expected = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("data").get("generation").getAsLong();
            var body = new JsonObject();
            UUID operation = UUID.randomUUID();
            body.addProperty("protocol", "w08-n-liveness-v1");
            body.addProperty("operationId", operation.toString());
            body.addProperty("producerInstanceId", producer.toString());
            body.addProperty("expectedGeneration", expected);
            var post = HttpRequest.newBuilder(observationUri("/generations")).timeout(Duration.ofMillis(timeout))
                .header("Authorization", "Bearer " + credential).header("Idempotency-Key", operation.toString())
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body))).build();
            return send(post).thenApply(reply -> {
                if (reply.statusCode() != 201) throw new IllegalStateException("W08-N generation CAS refused");
                var data = JsonParser.parseString(reply.body()).getAsJsonObject().getAsJsonObject("data");
                if (!data.get("operationId").getAsString().equals(operation.toString())
                    || !data.get("producerInstanceId").getAsString().equals(producer.toString())
                    || !data.get("currentlySelected").getAsBoolean() || data.get("generation").getAsLong() != expected + 1) {
                    throw new IllegalStateException("W08-N generation receipt differs");
                }
                generation = expected + 1;
                return generation;
            });
        });
    }
    private void sample() {
        if (Files.isRegularFile(control.resolve("probe-local-once")) && localProbed.compareAndSet(false, true)) {
            observed.forEach((handle, entry) -> entry.player.getConnection().eventLoop().execute(() -> {
                var connection = entry.player.getConnection();
                emit("LOCAL_CHANNEL_PROBE", "nativeHandle", handle,
                     "active", !connection.isClosed() && connection.getChannel().isActive(),
                     "sampledOnOwnerLoop", connection.eventLoop().inEventLoop());
            }));
        }
        if (Files.isRegularFile(control.resolve("pause-observations"))) return;
        observed.forEach((handle, entry) -> {
            Stream stream = streams.get(handle);
            if (entry.stopped || stream == null || !stream.registered.isDone() || stream.registered.isCompletedExceptionally()
                || !entry.inFlight.compareAndSet(false, true)) return;
            var connection = entry.player.getConnection();
            connection.eventLoop().execute(() -> {
                boolean active = !connection.isClosed() && connection.getChannel().isActive();
                if (!entry.player.w08NativeSnapshot().handle().equals(handle)) throw new IllegalStateException("W08-N native handle changed");
                var body = new JsonObject();
                UUID operation = UUID.randomUUID();
                body.addProperty("protocol", "w08-n-liveness-v1");
                body.addProperty("operationId", operation.toString());
                body.addProperty("producerInstanceId", producer.toString());
                body.addProperty("generation", generation);
                body.addProperty("nativeStreamId", stream.registered.join());
                body.addProperty("nativeHandle", handle.toString());
                body.addProperty("observationSequence", ++entry.sequence);
                body.addProperty("active", active);
                emit("LIVE_SAMPLE", "nativeHandle", handle, "active", active, "sampledOnOwnerLoop", connection.eventLoop().inEventLoop());
                var request = HttpRequest.newBuilder(observationUri("/observations")).timeout(Duration.ofMillis(timeout))
                    .header("Authorization", "Bearer " + credential).header("Idempotency-Key", operation.toString())
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body))).build();
                send(request).whenComplete((response, failure) -> {
                    int status = failure == null ? response.statusCode() : 0;
                    if (status != 200 || !active) entry.stopped = true;
                    emit("LIVE_REPLY", "nativeHandle", handle, "status", status, "observationSequence", entry.sequence);
                    entry.inFlight.set(false);
                });
            });
        });
    }
    private void emitState(Operation operation) {''')
    text = change(text, 'if (poll != null) poll.cancel(); http.shutdownNow();',
                  'if (poll != null) poll.cancel(); if (observations != null) observations.cancel(); http.shutdownNow();')
    return text


def compile_bridge(parent, artifact, java_home):
    source = parent / 'W08LivenessBridge.java'
    source.write_text(bridge_source(), encoding='utf-8', newline='\n')
    classes = parent / 'classes'
    classes.mkdir()
    subprocess.run([str(java_home / 'bin/javac.exe'), '-proc:none', '-encoding', 'UTF-8', '-cp', str(artifact),
        '-d', str(classes), str(source)], check=True, timeout=60)
    path = parent / 'w08-liveness-n.jar'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as jar:
        contents = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
        contents['velocity-plugin.json'] = json.dumps({'id': 'las-w08-fact-bridge-l', 'version': 'w08-n-liveness-fixture',
            'main': 'com.las.w08facts.W08LivenessBridge'}).encode()
        for name, data in contents.items():
            item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            item.compress_type = zipfile.ZIP_DEFLATED
            item.external_attr = 0o644 << 16
            jar.writestr(item, data)
    return path, source


class NCollector(CollectorProcess):
    def start(self, mode='normal'):
        self.version += 1
        ready = self.folder / ('n-ready-' + str(self.version) + '.json')
        log = self.folder / ('n-collector-' + str(self.version) + '.log')
        self.logs.append(log)
        with log.open('w', encoding='utf-8') as output:
            self.process = subprocess.Popen([sys.executable, str(COLLECTOR), '--database', str(self.database),
                '--control', str(self.control), '--ready', str(ready), '--port', str(self.port), '--lease-ms', '1500',
                '--trap-port', str(self.trap_port)], env=self.env, stdout=output, stderr=subprocess.STDOUT)
        wait_until(lambda: ready.exists() or self.process.poll() is not None, 'N collector readiness')
        require(ready.exists() and self.process.poll() is None, 'N collector startup failed; see ' + str(log))
        self.port = json.loads(ready.read_text())['port']

    def nrows(self, table):
        require(table in ('n_gateways', 'n_producers', 'n_leases', 'n_operations'), 'Invalid fixture table')
        with sqlite3.connect(self.database, timeout=3) as db: return list(db.execute('SELECT * FROM ' + table))


def call(collector, env, method, path, body=None, principal='A'):
    raw = None if body is None else json.dumps(body, separators=(',', ':'))
    return request(collector, env['W08_L_FIXTURE_' + principal], method, BASE + path, raw,
                   None if body is None else body['operationId'])


def activate_body(expected, producer=None):
    return {'protocol': PROTOCOL, 'operationId': str(uuid.uuid4()), 'producerInstanceId': producer or str(uuid.uuid4()),
            'expectedGeneration': expected}


def scenario(mode, parent, artifact, bridge, source, java_home, provenance):
    folder = parent / mode
    folder.mkdir()
    env = dict(os.environ, W08_L_FIXTURE_A='w08-l-fixture-' + str(uuid.uuid4()), W08_L_FIXTURE_B='w08-l-fixture-' + str(uuid.uuid4()))
    trap = NativeTargetCounter()
    collector = NCollector(folder, env, trap.port)
    proxies, checks, statuses = [], {}, []
    forced = False
    failure = None

    def proxy(name):
        return Proxy(folder / name, artifact, bridge, java_home, collector, env, 'normal', proxies, read_timeout_ms=30000)

    def held(instance):
        sock = instance.connect('W08LOffOne')
        instance.wait(lambda: bool(instance.matching('LOGIN')), 'held Login')
        wait_until(lambda: collector.snapshot()['facts'] >= len(proxies), 'recorded native result')
        producer = instance.matching('INVENTORY')[0]['producerInstanceId']
        native = [row for row in collector.operation_rows() if row[1] == 'REGISTER' and json.loads(row[3])['producerInstanceId'] == producer]
        require(len(native) == 1, 'N exact producer stream missing')
        stream = native[0][2]
        wait_until(lambda: call(collector, env, 'GET', '/leases/' + stream)[1]['data']['state'] == 'RECENTLY_OBSERVED', 'recent owner-loop observation')
        require(not instance.matching('TARGET_REFUSED'), 'Held N Login reached target')
        return sock, stream

    def view(stream):
        code, value = call(collector, env, 'GET', '/leases/' + stream)
        require(code == 200, 'N evidence read refused')
        statuses.append(value['data'])
        return value['data']

    def pause(instance):
        (instance.control / 'pause-observations').write_text('fixture pause; not physical disconnect\n')
        # Wait for the last accepted in-flight sample to settle before recording immutable comparisons.
        wait_until(lambda: not instance.matching('LIVE_SAMPLE') or len(instance.matching('LIVE_REPLY')) >= len(instance.matching('LIVE_SAMPLE')),
                   'observation in-flight settle')

    def last_observation(stream):
        rows = [row for row in collector.nrows('n_operations') if row[2] == BASE + '/observations'
                and json.loads(row[4])['nativeStreamId'] == stream]
        require(rows, 'No recorded N observation')
        return json.loads(rows[-1][4])

    try:
        collector.start()
        if mode == 'activation-race':
            contenders = [activate_body(0), activate_body(0)]
            with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
                replies = list(pool.map(lambda body: call(collector, env, 'POST', '/generations', body), contenders))
            require(sorted(code for code, _ in replies) == [201, 409], 'Concurrent activation did not have one CAS winner')
            winner = contenders[next(index for index, (code, _) in enumerate(replies) if code == 201)]
            newer = activate_body(1)
            require(call(collector, env, 'POST', '/generations', newer)[0] == 201, 'Next generation failed')
            code, old = call(collector, env, 'POST', '/generations', winner)
            require(code == 201 and not old['data']['currentlySelected'] and old['data']['currentGeneration'] == 2,
                    'Activation receipt replay reselected retired producer')
            require(call(collector, env, 'POST', '/generations', activate_body(2, winner['producerInstanceId']))[0] == 409,
                    'Retired producer reused under new operation')
            require(call(collector, env, 'POST', '/generations', activate_body(0), principal='B')[0] == 201
                    and call(collector, env, 'GET', '/generations/current')[1]['data']['generation'] == 2,
                    'Other principal replaced first gateway generation')
            checks['CASWinnerHistoricalReplayCannotReactivateAndScopesIndependent'] = True
        else:
            first = proxy('proxy-1')
            sock, stream = held(first)
            initial = view(stream)
            checks['realHeldNativeConnectionSampledOnItsOwnerLoop'] = bool(first.matching('LIVE_SAMPLE')) and all(
                row['sampledOnOwnerLoop'] for row in first.matching('LIVE_SAMPLE')) and not initial['currentPhysicalLivenessProven']
            if mode == 'normal-close':
                sock.close()
                wait_until(lambda: collector.snapshot()['terminalStreams'] == 1, 'actual CLOSED fact')
                require(view(stream)['state'] == 'NATIVE_CLOSED', 'Native close did not dominate lease')
                require(call(collector, env, 'POST', '/observations', last_observation(stream))[0] == 409, 'Closed stream renewed')
                checks['nativeCloseDominatesHistoricalLease'] = True
            elif mode == 'history-only':
                pause(first)
                original = view(stream)
                fact = next(row for row in collector.operation_rows() if row[1] == 'FACT')
                for _ in range(3):
                    require(request(collector, env['W08_L_FIXTURE_A'], 'GET', '/__w08_l/receipts/' + fact[0])[0] == 200, 'Fact read failed')
                    require(request(collector, env['W08_L_FIXTURE_A'], 'POST', '/__w08_l/native-streams/' + stream + '/facts', fact[3], fact[0])[0] == 200,
                            'Historical exact fact replay failed')
                require(view(stream)['recordedDeadlineNs'] == original['recordedDeadlineNs'], 'History renewed liveness observation')
                checks['historicalFactsAndReceiptReadsNeverRenewObservation'] = True
            elif mode == 'renewal-controls':
                pause(first)
                body = last_observation(stream)
                original = view(stream)
                code, replayed = call(collector, env, 'POST', '/observations', body)
                require(code == 200 and replayed['data']['recordedDeadlineNs'] == original['recordedDeadlineNs']
                        and view(stream)['recordedDeadlineNs'] == original['recordedDeadlineNs'], 'Exact replay extended lease')
                changed = dict(body, active=False)
                conflict, _ = call(collector, env, 'POST', '/observations', changed)
                gap = dict(body, operationId=str(uuid.uuid4()), observationSequence=body['observationSequence'] + 2)
                require(conflict == 409 and call(collector, env, 'POST', '/observations', gap)[0] == 409
                        and view(stream)['recordedDeadlineNs'] == original['recordedDeadlineNs'], 'Conflict/gap changed lease')
                next_sample = dict(body, operationId=str(uuid.uuid4()), observationSequence=body['observationSequence'] + 1)
                code, next_reply = call(collector, env, 'POST', '/observations', next_sample)
                require(code == 200 and next_reply['data']['observationSequence'] == next_sample['observationSequence'],
                        'In-order observation refused')
                inactive = dict(next_sample, operationId=str(uuid.uuid4()), observationSequence=next_sample['observationSequence'] + 1, active=False)
                require(call(collector, env, 'POST', '/observations', inactive)[0] == 200
                        and view(stream)['state'] == 'LOCALLY_INACTIVE', 'Negative reported observation not separated')
                new_active = dict(inactive, operationId=str(uuid.uuid4()), observationSequence=inactive['observationSequence'] + 1, active=True)
                require(call(collector, env, 'POST', '/observations', inactive)[0] == 409
                        and call(collector, env, 'POST', '/observations', new_active)[0] == 409, 'Inactive evidence reopened')
                checks['exactReplayConflictAndSequenceGapNeverExtendDeadline'] = True
                checks['inOrderSamplesRenewButInactiveIsNotReopened'] = True
            elif mode in ('expiry', 'proxy-crash', 'collector-restart'):
                pause(first)
                original = view(stream)
                if mode == 'proxy-crash':
                    subprocess.run(['taskkill', '/PID', str(first.process.pid), '/T', '/F'], capture_output=True, check=True)
                    first.process.wait(timeout=5)
                    first.reader.join(timeout=5)
                    forced = True
                if mode == 'collector-restart':
                    collector.stop()
                    collector.start()
                    require(view(stream)['state'] == 'COLLECTOR_RESTART_UNKNOWN', 'Old collector boot lease stayed renewable')
                else:
                    wait_until(lambda: view(stream)['state'] == 'OBSERVATION_EXPIRED', 'observation expiry', seconds=5)
                state = view(stream)
                require(state['recordedDeadlineNs'] == original['recordedDeadlineNs'], 'Expiry/read extended recorded deadline')
                body = last_observation(stream)
                require(call(collector, env, 'POST', '/observations', body)[0] == 409, 'Expired exact replay renewed observation')
                fresh = dict(body, operationId=str(uuid.uuid4()), observationSequence=body['observationSequence'] + 1)
                require(call(collector, env, 'POST', '/observations', fresh)[0] == 409, 'New operation revived expired/boot-lost lease')
                if not forced:
                    (first.control / 'probe-local-once').write_text('diagnostic owner-loop check without remote renewal\n')
                    first.wait(lambda: bool(first.matching('LOCAL_CHANNEL_PROBE')), 'post-expiry native channel check')
                    require(first.matching('LOCAL_CHANNEL_PROBE')[0]['active'] is True
                            and first.matching('LOCAL_CHANNEL_PROBE')[0]['sampledOnOwnerLoop'] is True
                            and not first.matching('TARGET_REFUSED'), 'Evidence loss changed local connection/target')
                    checks['remoteEvidenceLossDoesNotMeanLocalPhysicalClosure'] = True
                else: require(collector.snapshot()['facts'] == 1 and collector.snapshot()['terminalStreams'] == 0, 'Crash fabricated native close')
                checks['expiryOrCollectorRestartCannotRenewOrInventClose'] = True
            elif mode in ('replacement', 'inflight-fence'):
                pause(first)
                if mode == 'inflight-fence':
                    (collector.control / 'gate-next-observation').write_text('gate before generation check\n')
                    (first.control / 'pause-observations').unlink()
                    wait_until(lambda: (collector.control / 'observation-entered').exists(), 'old observation entered pre-check gate')
                second = proxy('proxy-2')
                require(second.matching('INVENTORY')[0]['generation'] == 2 and view(stream)['state'] == 'PRODUCER_RETIRED',
                        'New process did not retire old lease')
                if mode == 'inflight-fence':
                    (collector.control / 'release-observation').write_text('release only after generation2 selected\n')
                    gated = json.loads((collector.control / 'observation-entered').read_text())
                    def delayed_request_refused():
                        with sqlite3.connect(collector.database, timeout=3) as db:
                            return db.execute('SELECT count(*) FROM requests WHERE operation_id=? AND status=409',
                                              (gated['operationId'],)).fetchone()[0] == 1
                    wait_until(delayed_request_refused, 'server rejects retired in-flight observation despite HTTP timeout')
                    require(view(stream)['state'] == 'PRODUCER_RETIRED', 'Late old observation renewed retired evidence')
                    checks['serverFenceNotConfusedWithAlreadyTimedOutClientReply'] = True
                else:
                    require(call(collector, env, 'POST', '/observations', last_observation(stream))[0] == 409, 'Retired lease replay succeeded')
                _, fresh_stream = held(second)
                require(fresh_stream != stream and view(fresh_stream)['state'] == 'RECENTLY_OBSERVED', 'New exact connection not independent')
                checks['newGenerationFencesOldInflightOrReplayedObservations'] = True
            elif mode == 'revocation':
                pause(first)
                before = collector.nrows('n_leases')
                require(call(collector, env, 'GET', '/leases/' + stream, principal='B')[0] == 403
                        and call(collector, env, 'POST', '/observations', last_observation(stream), principal='B')[0] == 403,
                        'Cross gateway observation access succeeded')
                (collector.control / 'revoke-fixture-a').write_text('current caller revoked\n')
                require(call(collector, env, 'GET', '/leases/' + stream)[0] == 403
                        and call(collector, env, 'POST', '/observations', last_observation(stream))[0] == 403
                        and collector.nrows('n_leases') == before, 'Revoked replay accessed/changed observation')
                checks['currentAuthAndOwnershipPrecedeObservationReplay'] = True
    except Exception as problem:
        failure = {'type': type(problem).__name__, 'message': str(problem)}
    finally:
        # Release gate on failure so a collector worker is not left waiting.
        (collector.control / 'release-observation').write_text('fixture cleanup\n')
        for instance in proxies: instance.stop()
        collector.stop()
        trap.close()
    checks.update({'ownProxyAndCollectorProcessesExited': all(p.process.poll() is not None and not p.reader.is_alive() for p in proxies)
                  and collector.process is not None and collector.process.poll() is not None,
        'noGameplayOrRedirectTcp': trap.connections == 0 and all(p.target.connections == 0 for p in proxies),
        'noHeldLoginReachedTarget': all(not p.matching('TARGET_REFUSED') for p in proxies),
        'noProxyErrors': all(not p.errors for p in proxies)})
    report = {'phase': 'W08-N', 'mode': mode, 'passed': failure is None and all(checks.values()), 'failure': failure,
        'checks': checks, 'forcedProxyCrash': forced, 'evidenceReads': statuses,
        'nativeHistory': collector.snapshot(), 'generationRows': collector.nrows('n_gateways'),
        'producerRows': collector.nrows('n_producers'), 'leaseRows': collector.nrows('n_leases'),
        'proxyObservations': [p.rows for p in proxies], 'runtimeSha256': digest(artifact), 'bridgeSha256': digest(bridge),
        'derivedSourceSha256': digest(source), 'collectorSourceSha256': digest(COLLECTOR),
        'runnerSha256': digest(pathlib.Path(__file__)), 'provenance': provenance,
        'scope': 'Recent observation/producer CAS fixture; not physical liveness proof, business authority, accepted takeover policy or production lease'}
    path = folder / 'evidence.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'mode': mode, 'passed': report['passed'], 'checksPassed': sum(checks.values()), 'report': str(path), 'failure': failure}, indent=2), flush=True)
    require(report['passed'], 'W08-N probe failed; inspect ' + str(path))
    return {'mode': mode, 'checksPassed': len(checks), 'report': str(path), 'reportSha256': digest(path)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=pathlib.Path, required=True)
    parser.add_argument('--mode', choices=('all',) + MODES, default='all')
    args = parser.parse_args()
    artifact, _, provenance = load(args.java_home)
    parent = ROOT / 'build/w08-probe' / ('native-liveness-n-' + str(uuid.uuid4()))
    parent.mkdir()
    bridge, source = compile_bridge(parent, artifact, args.java_home)
    results = [scenario(mode, parent, artifact, bridge, source, args.java_home, provenance)
               for mode in MODES if args.mode == 'all' or mode == args.mode]
    path = parent / 'evidence.json'
    path.write_text(json.dumps({'phase': 'W08-N', 'passed': True, 'runtimeSha256': digest(artifact),
        'bridgeSha256': digest(bridge), 'results': results}, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': True, 'modes': len(results), 'report': str(path)}, indent=2))
