"""THROWAWAY W08-L loopback native-fact collector. SQLite is a scratch fixture, not LASLOG persistence.

All routes live under /__w08_l; no routing, identity link, business connection or admission is created.
"""
import argparse
import contextlib
import hashlib
import json
import os
import pathlib
import socket
import sqlite3
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PROTOCOL = 'w08-l-native-facts-v1'
BASE = '/__w08_l'


class Refusal(Exception):
    def __init__(self, status, code): self.status, self.code = status, code


def require(value, status=400, code='INVALID_FIXTURE_INPUT'):
    if not value: raise Refusal(status, code)


def opaque(value):
    require(isinstance(value, str) and str(uuid.UUID(value)) == value)
    return value


def strict_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, code='DUPLICATE_FIELD')
        result[key] = value
    return result


@contextlib.contextmanager
def connect_db(path):
    db = sqlite3.connect(path, timeout=3)
    db.execute('PRAGMA foreign_keys=ON')
    db.execute('PRAGMA synchronous=FULL')
    try:
        with db: yield db
    finally: db.close()


def initialize(path):
    with connect_db(path) as db:
        db.execute('PRAGMA journal_mode=WAL')
        db.executescript('''
CREATE TABLE IF NOT EXISTS streams (
 id TEXT PRIMARY KEY, principal TEXT NOT NULL, producer TEXT NOT NULL, handle TEXT NOT NULL,
 last_sequence INTEGER NOT NULL DEFAULT 0, terminal INTEGER NOT NULL DEFAULT 0,
 outcome TEXT, original_uuid TEXT, exact_name TEXT, online INTEGER,
 UNIQUE(principal,producer,handle));
CREATE TABLE IF NOT EXISTS operations (
 principal TEXT NOT NULL, operation_id TEXT NOT NULL, operation_type TEXT NOT NULL,
 stream_id TEXT NOT NULL REFERENCES streams(id), body_sha TEXT NOT NULL, body TEXT NOT NULL,
 receipt TEXT NOT NULL, PRIMARY KEY(principal,operation_id));
CREATE TABLE IF NOT EXISTS facts (
 stream_id TEXT NOT NULL REFERENCES streams(id), sequence INTEGER NOT NULL, kind TEXT NOT NULL,
 operation_id TEXT NOT NULL, body_sha TEXT NOT NULL, body TEXT NOT NULL,
 PRIMARY KEY(stream_id,sequence));
CREATE TABLE IF NOT EXISTS requests (principal TEXT, method TEXT NOT NULL, path TEXT NOT NULL, status INTEGER NOT NULL, operation_id TEXT);
''')


class Collector(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *_): pass  # Do not log headers/bodies/fixture credentials.

    def authorize(self):
        token = self.headers.get('Authorization', '')
        principal = self.server.credentials.get(token)
        require(principal is not None, 401, 'FIXTURE_AUTHENTICATION_REQUIRED')
        require(not (self.server.control / ('revoke-' + principal)).exists(), 403, 'FIXTURE_GATEWAY_REVOKED')
        return principal

    def respond(self, status, data=None, code=None):
        value = {'requestId': str(uuid.uuid4())}
        value['error' if code else 'data'] = {'code': code} if code else data
        raw = json.dumps(value, separators=(',', ':')).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Connection', 'close')
        self.send_header('Content-Length', str(len(raw)))
        self.end_headers()
        self.close_connection = True
        try: self.wfile.write(raw)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError): pass

    def body(self):
        length = int(self.headers.get('Content-Length', '-1'))
        require(0 < length <= 65536, 413, 'FIXTURE_BODY_LIMIT')
        raw = self.rfile.read(length)
        require(len(raw) == length)
        value = json.loads(raw.decode('utf-8'), object_pairs_hook=strict_object)
        require(isinstance(value, dict) and value.get('protocol') == PROTOCOL)
        require('gatewayId' not in value and 'principalId' not in value and 'connectionId' not in value)
        operation = opaque(value.get('operationId'))
        require(self.headers.get('Idempotency-Key') == operation, code='OPERATION_KEY_MISMATCH')
        return value, raw.decode('utf-8'), hashlib.sha256(raw).hexdigest()

    def record_request(self, principal, status):
        with connect_db(self.server.database) as db:
            db.execute('INSERT INTO requests VALUES(?,?,?,?,?)',
                       (principal, self.command, self.path, status, self.headers.get('Idempotency-Key')))

    def mutate(self, principal, body, raw, body_sha):
        operation = body['operationId']
        producer, handle = opaque(body.get('producerInstanceId')), opaque(body.get('nativeHandle'))
        registration = self.path == BASE + '/native-streams'
        parts = self.path.split('/')
        require(registration or (len(parts) == 5 and parts[1:3] == ['__w08_l', 'native-streams'] and parts[4] == 'facts'), 404, 'FIXTURE_NOT_FOUND')
        with connect_db(self.server.database) as db:
            db.execute('BEGIN IMMEDIATE')
            stream = None if registration else db.execute('SELECT * FROM streams WHERE id=?', (parts[3],)).fetchone()
            if not registration:
                require(stream is not None and stream[1] == principal, 403, 'FIXTURE_STREAM_NOT_OWNED')
                require(body.get('nativeStreamId') == stream[0] and producer == stream[2] and handle == stream[3], 409, 'STREAM_REFERENCE_MISMATCH')
            # Current authentication and stream ownership are checked before original-operation replay.
            existing = db.execute('SELECT body_sha,receipt FROM operations WHERE principal=? AND operation_id=?',
                                  (principal, operation)).fetchone()
            if existing:
                require(existing[0] == body_sha, 409, 'IDEMPOTENCY_CONFLICT')
                return json.loads(existing[1]), 201 if registration else 200
            if registration:
                require(set(body) == {'protocol', 'operationId', 'producerInstanceId', 'nativeHandle'})
                require(db.execute('SELECT count(*) FROM streams').fetchone()[0] < 1024, 503, 'FIXTURE_CAPACITY')
                require(db.execute('SELECT 1 FROM streams WHERE principal=? AND producer=? AND handle=?',
                                   (principal, producer, handle)).fetchone() is None, 409, 'STREAM_ALREADY_EXISTS')
                stream_id = str(uuid.uuid4())
                db.execute('INSERT INTO streams(id,principal,producer,handle) VALUES(?,?,?,?)', (stream_id, principal, producer, handle))
                receipt = {'protocol': PROTOCOL, 'operationId': operation, 'operationType': 'REGISTER',
                           'producerInstanceId': producer, 'nativeHandle': handle, 'nativeStreamId': stream_id,
                           'payloadSha256': body_sha, 'receiptId': str(uuid.uuid4()), 'status': 'RECORDED'}
            else:
                require(set(body) == {'protocol', 'operationId', 'producerInstanceId', 'nativeHandle', 'nativeStreamId',
                    'nativeSequence', 'kind', 'outcome', 'online', 'closed', 'originalUuid', 'originalExactName', 'closeCause'})
                sequence, kind = body['nativeSequence'], body['kind']
                require(type(sequence) is int and sequence > 0 and kind in ('RESULT', 'CLOSED'))
                require(type(body['online']) is bool and type(body['closed']) is bool)
                require(not stream[5], 409, 'STREAM_ENDED')
                require(sequence == stream[4] + 1, 409, 'NATIVE_SEQUENCE_GAP')
                require(isinstance(body['outcome'], str) and 0 < len(body['outcome']) <= 80)
                if kind == 'RESULT':
                    require(sequence == 1 and not body['closed'] and body['outcome'] != 'PENDING' and body['closeCause'] is None)
                else:
                    require(body['closed'] and isinstance(body['closeCause'], str))
                    if stream[4]:
                        require((body['outcome'], body['originalUuid'], body['originalExactName'], int(body['online'])) == tuple(stream[6:10]),
                                409, 'NATIVE_EVIDENCE_REWRITTEN')
                    else: require(body['outcome'] == 'PENDING' and body['originalUuid'] is None and body['originalExactName'] is None)
                if body['originalUuid'] is not None: opaque(body['originalUuid'])
                require((body['originalUuid'] is None) == (body['originalExactName'] is None))
                db.execute('INSERT INTO facts VALUES(?,?,?,?,?,?)', (stream[0], sequence, kind, operation, body_sha, raw))
                db.execute('UPDATE streams SET last_sequence=?,terminal=?,outcome=?,original_uuid=?,exact_name=?,online=? WHERE id=?',
                    (sequence, int(kind == 'CLOSED'), body['outcome'], body['originalUuid'], body['originalExactName'], int(body['online']), stream[0]))
                stream_id = stream[0]
                receipt = {'protocol': PROTOCOL, 'operationId': operation, 'operationType': 'FACT',
                    'producerInstanceId': producer, 'nativeHandle': handle, 'nativeStreamId': stream_id,
                    'nativeSequence': sequence, 'kind': kind, 'payloadSha256': body_sha,
                    'receiptId': str(uuid.uuid4()), 'status': 'RECORDED'}
            db.execute('INSERT INTO operations VALUES(?,?,?,?,?,?,?)',
                (principal, operation, 'REGISTER' if registration else 'FACT', stream_id, body_sha, raw, json.dumps(receipt)))
            return receipt, 201 if registration else 200

    def do_POST(self):
        principal, status = None, 500
        try:
            principal = self.authorize()
            body, raw, digest = self.body()
            registration = self.path == BASE + '/native-streams'
            if not registration and self.server.mode == 'redirect':
                self.send_response(302)
                self.send_header('Location', 'http://127.0.0.1:' + str(self.server.trap_port) + '/fixture-redirect-trap')
                self.send_header('Content-Length', '0')
                self.send_header('Connection', 'close')
                self.end_headers()
                self.close_connection = True
                status = 302
                return
            receipt, status = self.mutate(principal, body, raw, digest)
            if registration and self.server.mode == 'auth-denied':
                (self.server.control / ('revoke-' + principal)).write_text('fixture current authorization revoked\n')
            first_fact = not registration and body['nativeSequence'] == 1
            if (registration and self.server.mode == 'register-commit-drop') or (first_fact and self.server.mode == 'fact-commit-drop'):
                self.close_connection = True
                self.connection.shutdown(socket.SHUT_RDWR)
                self.connection.close()
                return
            if first_fact and self.server.mode == 'late': time.sleep(0.8)
            if first_fact and self.server.mode == 'invalid-ack': receipt = dict(receipt, payloadSha256='0' * 64)
            if first_fact and self.server.mode == 'oversized': receipt = dict(receipt, fixturePadding='x' * 70000)
            self.respond(status, receipt)
        except Refusal as failure:
            status = failure.status
            self.respond(status, code=failure.code)
        except (ValueError, TypeError, UnicodeError, KeyError):
            status = 400
            self.respond(status, code='INVALID_FIXTURE_INPUT')
        finally:
            self.record_request(principal, status)

    def do_GET(self):
        principal, status = None, 500
        try:
            principal = self.authorize()
            prefix = BASE + '/receipts/'
            require(self.path.startswith(prefix), 404, 'FIXTURE_NOT_FOUND')
            operation = opaque(self.path[len(prefix):])
            with connect_db(self.server.database) as db:
                row = db.execute('SELECT receipt FROM operations WHERE principal=? AND operation_id=?', (principal, operation)).fetchone()
            require(row is not None, 404, 'RECEIPT_NOT_OBSERVED')
            status = 200
            self.respond(status, json.loads(row[0]))
        except Refusal as failure:
            status = failure.status
            self.respond(status, code=failure.code)
        except (ValueError, TypeError):
            status = 400
            self.respond(status, code='INVALID_FIXTURE_INPUT')
        finally:
            self.record_request(principal, status)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--database', type=pathlib.Path, required=True)
    parser.add_argument('--control', type=pathlib.Path, required=True)
    parser.add_argument('--ready', type=pathlib.Path, required=True)
    parser.add_argument('--port', type=int, default=0)
    parser.add_argument('--trap-port', type=int, required=True)
    parser.add_argument('--mode', choices=('normal', 'fact-commit-drop', 'register-commit-drop', 'late', 'invalid-ack', 'redirect', 'auth-denied', 'oversized'), default='normal')
    args = parser.parse_args()
    if not args.database.parent.is_dir() or not args.control.is_dir() or not args.ready.parent.is_dir():
        raise ValueError('Existing isolated fixture parents required')
    initialize(args.database)
    server = Collector(('127.0.0.1', args.port), Handler)
    server.database, server.control, server.mode, server.trap_port = args.database, args.control, args.mode, args.trap_port
    server.credentials = {'Bearer ' + os.environ['W08_L_FIXTURE_A']: 'fixture-a', 'Bearer ' + os.environ['W08_L_FIXTURE_B']: 'fixture-b'}
    args.ready.write_text(json.dumps({'port': server.server_port, 'protocol': PROTOCOL}) + '\n')
    server.serve_forever()
