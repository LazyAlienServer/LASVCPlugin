"""THROWAWAY W08-N liveness evidence/producer CAS, separate from L immutable native fact history.

SQLite and all /__w08_n rules are test-only; recent observation is not authoritative physical liveness.
"""
import argparse
import json
import os
import pathlib
import time
import uuid
from native_fact_collector import Collector, Handler as FactHandler, Refusal, connect_db, initialize, opaque, require

PROTOCOL = 'w08-n-liveness-v1'
BASE = '/__w08_n'


def initialize_liveness(path):
    initialize(path)
    with connect_db(path) as db:
        db.executescript('''
CREATE TABLE n_gateways (principal TEXT PRIMARY KEY,generation INTEGER NOT NULL);
CREATE TABLE n_producers (principal TEXT NOT NULL,producer TEXT NOT NULL,generation INTEGER NOT NULL,
 PRIMARY KEY(principal,producer),UNIQUE(principal,generation));
CREATE TABLE n_leases (stream TEXT PRIMARY KEY REFERENCES streams(id),principal TEXT NOT NULL,producer TEXT NOT NULL,
 generation INTEGER NOT NULL,sequence INTEGER NOT NULL,boot TEXT NOT NULL,deadline_ns INTEGER NOT NULL,state TEXT NOT NULL);
CREATE TABLE n_operations (principal TEXT NOT NULL,operation_id TEXT NOT NULL,path TEXT NOT NULL,body_sha TEXT NOT NULL,
 body TEXT NOT NULL,receipt TEXT NOT NULL,PRIMARY KEY(principal,operation_id));
'''.replace('CREATE TABLE ', 'CREATE TABLE IF NOT EXISTS '))


class Handler(FactHandler):
    def body(self):
        # Keep L's protocol/body checks unchanged for its own routes.
        if not self.path.startswith(BASE): return super().body()
        import hashlib
        from native_fact_collector import strict_object
        size = int(self.headers.get('Content-Length', '-1'))
        require(0 < size <= 65536)
        raw = self.rfile.read(size)
        value = json.loads(raw.decode(), object_pairs_hook=strict_object)
        require(isinstance(value, dict) and value.get('protocol') == PROTOCOL)
        key = opaque(value.get('operationId'))
        require(self.headers.get('Idempotency-Key') == key, code='OPERATION_KEY_MISMATCH')
        return value, raw.decode(), hashlib.sha256(raw).hexdigest()

    def evidence(self, db, stream):
        native = db.execute('SELECT * FROM streams WHERE id=?', (stream,)).fetchone()
        lease = db.execute('SELECT * FROM n_leases WHERE stream=?', (stream,)).fetchone()
        if not lease: return {'nativeStreamId': stream, 'state': 'UNOBSERVED', 'currentPhysicalLivenessProven': False}
        generation = db.execute('SELECT generation FROM n_gateways WHERE principal=?', (lease[1],)).fetchone()[0]
        state = lease[7]
        if native[5]: state = 'NATIVE_CLOSED'
        elif lease[3] != generation: state = 'PRODUCER_RETIRED'
        elif lease[5] != self.server.boot: state = 'COLLECTOR_RESTART_UNKNOWN'
        elif state == 'RECENTLY_OBSERVED' and lease[6] <= time.monotonic_ns(): state = 'OBSERVATION_EXPIRED'
        if state != lease[7]: db.execute('UPDATE n_leases SET state=? WHERE stream=?', (state, stream))
        return {'nativeStreamId': stream, 'producerInstanceId': lease[2], 'generation': lease[3],
                'observedSequence': lease[4], 'recordedDeadlineNs': lease[6], 'state': state,
                'collectorBoot': lease[5], 'currentPhysicalLivenessProven': False}

    def mutate_evidence(self, principal, body, raw, digest):
        operation, producer = body['operationId'], opaque(body.get('producerInstanceId'))
        activation = self.path == BASE + '/generations'
        require(activation or self.path == BASE + '/observations', 404, 'FIXTURE_NOT_FOUND')
        with connect_db(self.server.database) as db:
            db.execute('BEGIN IMMEDIATE')
            # Recheck fixture revocation inside this serialized mutation, before current replay/generation checks.
            require(not (self.server.control / ('revoke-' + principal)).exists(), 403, 'FIXTURE_GATEWAY_REVOKED')
            current = db.execute('SELECT generation FROM n_gateways WHERE principal=?', (principal,)).fetchone()
            current = current[0] if current else 0
            existing = db.execute('SELECT path,body_sha,receipt FROM n_operations WHERE principal=? AND operation_id=?',
                                  (principal, operation)).fetchone()
            if activation:
                require(set(body) == {'protocol', 'operationId', 'producerInstanceId', 'expectedGeneration'})
                require(type(body['expectedGeneration']) is int and body['expectedGeneration'] >= 0)
                if existing:
                    require(existing[:2] == (self.path, digest), 409, 'IDEMPOTENCY_CONFLICT')
                    receipt = json.loads(existing[2])
                    return dict(receipt, currentGeneration=current, currentlySelected=receipt['generation'] == current), 201
                require(body['expectedGeneration'] == current, 409, 'GENERATION_CONFLICT')
                require(db.execute('SELECT 1 FROM n_producers WHERE principal=? AND producer=?', (principal, producer)).fetchone() is None,
                        409, 'PRODUCER_ALREADY_KNOWN')
                generation = current + 1
                db.execute('INSERT INTO n_gateways VALUES(?,?) ON CONFLICT(principal) DO UPDATE SET generation=excluded.generation',
                           (principal, generation))
                db.execute('INSERT INTO n_producers VALUES(?,?,?)', (principal, producer, generation))
                receipt = {'protocol': PROTOCOL, 'operationId': operation, 'producerInstanceId': producer,
                           'generation': generation, 'currentGeneration': generation, 'currentlySelected': True}
            else:
                require(set(body) == {'protocol', 'operationId', 'producerInstanceId', 'generation', 'nativeStreamId',
                                    'nativeHandle', 'observationSequence', 'active'})
                stream = opaque(body.get('nativeStreamId'))
                native = db.execute('SELECT * FROM streams WHERE id=?', (stream,)).fetchone()
                require(native is not None and native[1] == principal, 403, 'FIXTURE_STREAM_NOT_OWNED')
                require(native[2] == producer and native[3] == opaque(body['nativeHandle']), 409, 'STREAM_REFERENCE_MISMATCH')
                require(type(body['generation']) is int and body['generation'] == current
                        and db.execute('SELECT 1 FROM n_producers WHERE principal=? AND producer=? AND generation=?',
                                       (principal, producer, current)).fetchone() is not None, 409, 'PRODUCER_RETIRED')
                require(not native[5], 409, 'STREAM_ENDED')
                require(native[4] >= 1, 409, 'NATIVE_FACT_NOT_RECORDED')
                lease = db.execute('SELECT * FROM n_leases WHERE stream=?', (stream,)).fetchone()
                # Expiry/retirement/server-boot loss is checked before exact replay: old receipts never renew evidence.
                state = self.evidence(db, stream)['state']
                require(state in ('UNOBSERVED', 'RECENTLY_OBSERVED'), 409, 'OBSERVATION_NOT_RENEWABLE')
                if existing:
                    require(existing[:2] == (self.path, digest), 409, 'IDEMPOTENCY_CONFLICT')
                    return json.loads(existing[2]), 200
                sequence = body['observationSequence']
                require(type(sequence) is int and sequence == (lease[4] + 1 if lease else 1), 409, 'OBSERVATION_SEQUENCE_GAP')
                require(type(body['active']) is bool)
                deadline = time.monotonic_ns() + self.server.lease_ms * 1000000
                state = 'RECENTLY_OBSERVED' if body['active'] else 'LOCALLY_INACTIVE'
                db.execute('INSERT INTO n_leases VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(stream) DO UPDATE SET '
                           'sequence=excluded.sequence,deadline_ns=excluded.deadline_ns,state=excluded.state',
                           (stream, principal, producer, current, sequence, self.server.boot, deadline, state))
                receipt = {'protocol': PROTOCOL, 'operationId': operation, 'producerInstanceId': producer,
                           'generation': current, 'nativeStreamId': stream, 'observationSequence': sequence,
                           'recordedDeadlineNs': deadline, 'state': state, 'collectorBoot': self.server.boot,
                           'currentPhysicalLivenessProven': False}
            require(db.execute('SELECT count(*) FROM n_operations').fetchone()[0] < 4096, 503, 'FIXTURE_CAPACITY')
            db.execute('INSERT INTO n_operations VALUES(?,?,?,?,?,?)', (principal, operation, self.path, digest, raw, json.dumps(receipt)))
            return receipt, 201 if activation else 200

    def do_POST(self):
        if not self.path.startswith(BASE): return super().do_POST()
        principal, status = None, 500
        try:
            principal = self.authorize()
            body, raw, digest = self.body()
            if self.path == BASE + '/observations' and (self.server.control / 'gate-next-observation').exists():
                try: (self.server.control / 'gate-next-observation').unlink()
                except FileNotFoundError: pass
                else:
                    (self.server.control / 'observation-entered').write_text(json.dumps({
                        'operationId': body['operationId'], 'nativeStreamId': body['nativeStreamId']}) + '\n')
                    end = time.monotonic() + 5
                    while not (self.server.control / 'release-observation').exists() and time.monotonic() < end: time.sleep(0.005)
            data, status = self.mutate_evidence(principal, body, raw, digest)
            self.respond(status, data)
        except Refusal as failure:
            status = failure.status
            self.respond(status, code=failure.code)
        except (ValueError, TypeError, KeyError):
            status = 400
            self.respond(status, code='INVALID_FIXTURE_INPUT')
        finally: self.record_request(principal, status)

    def do_GET(self):
        if not self.path.startswith(BASE): return super().do_GET()
        principal, status = None, 500
        try:
            principal = self.authorize()
            with connect_db(self.server.database) as db:
                db.execute('BEGIN IMMEDIATE')
                if self.path == BASE + '/generations/current':
                    row = db.execute('SELECT generation FROM n_gateways WHERE principal=?', (principal,)).fetchone()
                    data = {'protocol': PROTOCOL, 'generation': row[0] if row else 0, 'collectorBoot': self.server.boot}
                else:
                    require(self.path.startswith(BASE + '/leases/'), 404, 'FIXTURE_NOT_FOUND')
                    stream = opaque(self.path[len(BASE + '/leases/'):])
                    row = db.execute('SELECT principal FROM streams WHERE id=?', (stream,)).fetchone()
                    require(row is not None and row[0] == principal, 403, 'FIXTURE_STREAM_NOT_OWNED')
                    data = dict(self.evidence(db, stream), protocol=PROTOCOL)
                status = 200
                self.respond(status, data)
        except Refusal as failure:
            status = failure.status
            self.respond(status, code=failure.code)
        except (ValueError, TypeError):
            status = 400
            self.respond(status, code='INVALID_FIXTURE_INPUT')
        finally: self.record_request(principal, status)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--database', type=pathlib.Path, required=True)
    parser.add_argument('--control', type=pathlib.Path, required=True)
    parser.add_argument('--ready', type=pathlib.Path, required=True)
    parser.add_argument('--port', type=int, default=0)
    parser.add_argument('--trap-port', type=int, required=True)
    parser.add_argument('--lease-ms', type=int, default=1500)
    args = parser.parse_args()
    if not all(p.is_dir() for p in (args.database.parent, args.control, args.ready.parent)) or not 500 <= args.lease_ms <= 3000:
        raise ValueError('Existing isolated parents and bounded lease required')
    initialize_liveness(args.database)
    server = Collector(('127.0.0.1', args.port), Handler)
    server.database, server.control, server.mode, server.trap_port = args.database, args.control, 'normal', args.trap_port
    server.boot, server.lease_ms = str(uuid.uuid4()), args.lease_ms
    server.credentials = {'Bearer ' + os.environ['W08_L_FIXTURE_A']: 'fixture-a', 'Bearer ' + os.environ['W08_L_FIXTURE_B']: 'fixture-b'}
    args.ready.write_text(json.dumps({'port': server.server_port, 'protocol': PROTOCOL, 'collectorBoot': server.boot}) + '\n')
    server.serve_forever()
