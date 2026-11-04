"""Disposable transparent protocol758 TCP relay; stores only phase/keepalive facts.

No encryption/compression support: the W08 fixture explicitly disables both on this hop.
Login payloads (including modern-forwarding material) are forwarded, never logged.
"""
import socket
import struct
import threading
import time


def read_varint(connection):
    value = 0
    prefix = bytearray()
    for shift in range(0, 35, 7):
        byte = connection.recv(1)
        if not byte:
            raise EOFError()
        prefix.extend(byte)
        value |= (byte[0] & 127) << shift
        if byte[0] < 128:
            return value, prefix
    raise ValueError("Invalid frame prefix")


def packet_id(body):
    value = 0
    for index, byte in enumerate(body[:5]):
        value |= (byte & 127) << (index * 7)
        if byte < 128:
            return value, index + 1
    raise ValueError("Invalid packet ID")


class BackendKeepaliveTap:
    def __init__(self, backend_port, join_delay_ms=0, hold_first_response=False, handoff_delay_ms=250):
        self.backend_port = backend_port
        self.join_delay_ms = join_delay_ms
        self.hold_first_response = hold_first_response
        self.handoff_delay_ms = handoff_delay_ms
        self.started = time.monotonic_ns()
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen()
        self.listener.settimeout(0.2)
        self.port = self.listener.getsockname()[1]
        self.events = []
        self.errors = []
        self.connections = []
        self.threads = []
        self.stopping = threading.Event()
        self.thread = threading.Thread(target=self.accept, daemon=True)
        self.thread.start()

    def fact(self, connection, kind, **fields):
        if len(self.events) < 2048:
            self.events.append({"connection": connection, "kind": kind,
                                "elapsedMs": (time.monotonic_ns() - self.started) / 1_000_000, **fields})

    def accept(self):
        number = 0
        while not self.stopping.is_set():
            try:
                upstream, _ = self.listener.accept()
            except socket.timeout:
                continue
            number += 1
            downstream = socket.create_connection(("127.0.0.1", self.backend_port), timeout=5)
            downstream.settimeout(None)
            self.connections.extend((upstream, downstream))
            state = {"play": False, "join": threading.Event(), "held": False}
            for source, target, direction in ((upstream, downstream, "proxyToPaper"),
                                               (downstream, upstream, "paperToProxy")):
                thread = threading.Thread(target=self.relay, args=(number, source, target, direction, state), daemon=True)
                self.threads.append(thread)
                thread.start()

    def relay(self, number, source, target, direction, state):
        try:
            while not self.stopping.is_set():
                length, prefix = read_varint(source)
                if not 0 <= length <= 2_097_152:
                    raise ValueError("Frame outside fixture limit")
                body = bytearray()
                while len(body) < length:
                    chunk = source.recv(length - len(body))
                    if not chunk:
                        raise EOFError()
                    body.extend(chunk)
                identifier, offset = packet_id(body)
                forwarded_join = False
                if direction == "paperToProxy" and not state["play"] and identifier == 2:
                    state["play"] = True
                    self.fact(number, "LOGIN_SUCCESS")
                elif state["play"]:
                    if direction == "paperToProxy" and identifier == 0x26:
                        self.fact(number, "JOIN_GAME_READ", delayMs=self.join_delay_ms)
                        if self.join_delay_ms:
                            self.stopping.wait(self.join_delay_ms / 1000)
                        forwarded_join = True
                    keepalive = 0x21 if direction == "paperToProxy" else 0x0f
                    if identifier == keepalive and len(body) - offset == 8:
                        self.fact(number, "KEEPALIVE", direction=direction,
                                  id=str(struct.unpack(">q", body[offset:])[0]))
                        if self.hold_first_response and direction == "proxyToPaper" and not state["held"] and not state["join"].is_set():
                            state["held"] = True
                            self.fact(number, "CONFIG_RESPONSE_HELD", id=str(struct.unpack(">q", body[offset:])[0]))
                            state["join"].wait(timeout=10)
                            if state["join"].is_set():
                                self.stopping.wait(self.handoff_delay_ms / 1000)
                            self.fact(number, "CONFIG_RESPONSE_RELEASED", afterJoin=state["join"].is_set(),
                                      id=str(struct.unpack(">q", body[offset:])[0]))
                target.sendall(prefix + body)
                if forwarded_join:
                    self.fact(number, "JOIN_GAME_FORWARD")
                    state["join"].set()
        except (EOFError, ConnectionError, OSError):
            pass
        except Exception as error:
            self.errors.append({"type": type(error).__name__, "message": str(error)})
        finally:
            try: target.shutdown(socket.SHUT_WR)
            except OSError: pass

    def close(self):
        self.stopping.set()
        self.thread.join(timeout=2)
        self.listener.close()
        for connection in self.connections:
            try: connection.shutdown(socket.SHUT_RDWR)
            except OSError: pass
            connection.close()
        for thread in self.threads:
            thread.join(timeout=2)
