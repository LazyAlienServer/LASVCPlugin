"""THROWAWAY W08-A: pinned loopback proxy + synthetic wire driver + hasJoined FIXTURE.

Run after `gradlew build w08ProbeJar`. No credentials, Paper, Limbo or real session service.
All generated files are confined to build/w08-probe; existing run/ is never used.
"""
import argparse
import hashlib
import http.server
import json
import pathlib
import queue
import shutil
import socket
import subprocess
import threading
import time
import urllib.parse
import urllib.request
import uuid
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
SHA = "bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d"
SOURCE = "a078053e26eff94b106afcaf594f9fde2897c592"
HINT = "12345678-1234-4234-8234-123456789abc"
REFERENCES = {
    "4.1.0-22": {"version": "4.1.0", "build": 22, "source": SOURCE, "sha256": SHA},
    "4.1.0-SNAPSHOT-16": {"version": "4.1.0-SNAPSHOT", "build": 16,
                           "source": "00759e52790e85e148efc08adb7e7dd29e6c5110",
                           "sha256": "aebade8be3b15d7c3c61514a50ce857cbf78ee87bd32e8d16d2352c6ca3e472f"},
}


def reference_artifact(base, reference):
    pin = REFERENCES[reference]
    filename = f"velocity-{reference}.jar"
    artifact = base / filename
    if not artifact.exists():
        url = f"https://fill-data.papermc.io/v1/objects/{pin['sha256']}/{filename}"
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "LAS-W08-isolated-evidence/1"}), timeout=90) as response:
            artifact.write_bytes(response.read())
    require(digest(artifact) == pin["sha256"], "Velocity artifact checksum mismatch")
    return artifact


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def require(condition, message):
    if not condition:
        raise AssertionError(message)


class NativeTargetCounter:
    """Disposable real listener: registration-control clients must never open a backend TCP socket."""
    def __init__(self):
        self.socket = socket.socket()
        self.socket.bind(("127.0.0.1", 0))
        self.socket.listen()
        self.socket.settimeout(0.1)
        self.port = self.socket.getsockname()[1]
        self.connections = 0
        self.stopping = threading.Event()
        self.thread = threading.Thread(target=self.accept, daemon=True)
        self.thread.start()

    def accept(self):
        while not self.stopping.is_set():
            try:
                connection, _ = self.socket.accept()
                self.connections += 1
                connection.close()
            except socket.timeout:
                pass

    def close(self):
        self.stopping.set()
        self.thread.join(timeout=2)
        self.socket.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True, type=pathlib.Path)
    parser.add_argument("--velocity-reference", choices=REFERENCES, default="4.1.0-22")
    parser.add_argument("--correlation", action="store_true", help="Enable bounded profile-object identity experiment")
    parser.add_argument("--early-outcomes", action="store_true", help="Exercise precise fixture causes against ambiguous public early closure")
    parser.add_argument("--native-hook", action="store_true", help="Run the separately compiled W08-E native source-overlay prototype")
    parser.add_argument("--require-native-shutdown-delivery", action="store_true", help="Regression seam: require the pending shutdown native close to be delivered")
    parser.add_argument("--native-lifecycle", action="store_true", help="W08-F bounded delivery and exact native registration guard experiment")
    parser.add_argument("--observer-mode", choices=("normal", "slow"), default="normal", help="Native lifecycle observer completion control")
    parser.add_argument("--native-source-build", action="store_true", help="Use the prepared W08-G complete-source build, not an overlay")
    parser.add_argument("--native-review-build", action="store_true", help="Use independently reconstructed W08-H proxy/observer")
    parser.add_argument("--native-admission-build", action="store_true", help="Use the separate reviewed W08-J early-admission source build")
    parser.add_argument("--native-consumer-build", action="store_true", help="Use W08-K explicit required-local-consumer receipts")
    parser.add_argument("--strict-responses", action="store_true", help="Regression cases for invalid HTTP200 session profiles")
    args = parser.parse_args()
    require(not args.native_hook or (args.velocity_reference == "4.1.0-SNAPSHOT-16" and args.correlation and args.early_outcomes),
            "Native prototype requires snapshot16, --correlation and --early-outcomes")
    require(not args.native_lifecycle or args.native_hook, "Native lifecycle requires --native-hook")
    require(not args.require_native_shutdown_delivery or args.native_hook, "Native shutdown check requires --native-hook")
    require(args.observer_mode == "normal" or args.native_lifecycle, "Slow observer requires --native-lifecycle")
    require(not args.native_source_build or args.native_lifecycle, "Source build requires native lifecycle fixture")
    require(not args.native_review_build or args.native_source_build, "Review build requires --native-source-build")
    require(not args.native_admission_build or (args.native_source_build and not args.native_review_build),
            "J build requires --native-source-build and excludes --native-review-build")
    require(not args.native_consumer_build or (args.native_source_build and not args.native_review_build and not args.native_admission_build),
            "K requires --native-source-build and excludes H/J selection")
    require(not args.strict_responses or args.native_source_build, "Strict-response cases require source-built fixture")
    java = args.java_home / "bin" / "java.exe"
    javac = args.java_home / "bin" / "javac.exe"
    require(java.is_file() and javac.is_file(), "A full Java 25 JDK is required")
    java_version = subprocess.run([str(java), "-version"], capture_output=True, text=True, check=True).stderr.splitlines()[0]
    require('version "25' in java_version, "Use the pinned Java 25 baseline")
    base = ROOT / "build" / "w08-probe"
    base.mkdir(parents=True, exist_ok=True)
    artifact = reference_artifact(base, args.velocity_reference)
    native_manifest = None
    native_observer = None
    if args.native_hook:
        if args.native_source_build:
            if args.native_consumer_build:
                from prepare_native_consumer import load
                artifact, native_observer, native_manifest = load(args.java_home)
            elif args.native_admission_build:
                from prepare_native_admission import load
                artifact, native_observer, native_manifest = load(args.java_home)
            elif args.native_review_build:
                from native_bundle import load_review
                artifact, native_observer, native_manifest = load_review(args.java_home)
            else:
                from prepare_native_source import load
                artifact, native_observer, native_manifest = load()
        else:
            from prepare_native_hook import prepare
            artifact, native_observer, native_manifest = prepare(args.java_home, args.velocity_reference, args.native_lifecycle)
    probe = ROOT / "build" / "libs" / "LASVCPlugin-1.0-SNAPSHOT-w08-probe.jar"
    require(probe.is_file(), "Run gradlew build w08ProbeJar first")
    for suffix in ("", "-all"):
        with zipfile.ZipFile(ROOT / "build" / "libs" / f"LASVCPlugin-1.0-SNAPSHOT{suffix}.jar") as jar:
            require(not any("/w08/" in name or "/w08limbo/" in name or "/w08paper/" in name
                            or "/w08papergateway/" in name or name.startswith("org/bukkit/")
                            or name.startswith("com/viaversion/") or name.startswith("net/zithium/deluxehub/")
                            or name.startswith("net/elytrium/limboapi/") or name.startswith("com/rakku212/")
                            for name in jar.namelist()),
                    "Reference/probe leaked into normal artifact")
            require(json.loads(jar.read("velocity-plugin.json"))["id"] == "lasvcplugin", "Normal plugin metadata changed")
    run = base / ("run-" + str(uuid.uuid4()))
    plugins = run / "plugins"
    plugins.mkdir(parents=True)
    metrics = plugins / "bStats"
    metrics.mkdir()
    (metrics / "config.txt").write_text("enabled=false\nserverUuid=" + str(uuid.uuid4()) + "\n", encoding="utf-8")
    shutil.copy2(probe, plugins / probe.name)
    if native_observer:
        shutil.copy2(native_observer, plugins / native_observer.name)
        shutil.copy2(artifact, run / artifact.name)
        artifact = run / artifact.name
    subprocess.run([str(javac), "-d", str(run), str(ROOT / "tools" / "w08-probe" / "WireClient.java")], check=True)
    port = free_port()
    native_target = NativeTargetCounter() if args.native_lifecycle else None
    (run / "velocity.toml").write_text(f'''# THROWAWAY W08 ONLY
config-version = "2.8"
bind = "127.0.0.1:{port}"
motd = "W08 synthetic observation only"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "NONE"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
unused = "127.0.0.1:{native_target.port if native_target else 1}"
try = ["unused"]
[forced-hosts]
"lobby.example.com" = ["unused"]
"factions.example.com" = ["unused"]
"minigames.example.com" = ["unused"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = 10000
log-player-connections = false
''', encoding="utf-8")
    calls = []
    fixture_facts = []
    fixture_lock = threading.Lock()
    fixture_started = time.monotonic_ns()
    pending = {name: {kind: threading.Event() for kind in ("entered", "release", "completed")}
               for name in ("W08PendingOk", "W08PendingNo")}

    def fixture_fact(name, fact, **values):
        # Synthetic names/cause only: never retain the full hasJoined URL, query or auth material.
        with fixture_lock:
            fixture_facts.append({"sequence": len(fixture_facts) + 1, "name": name, "fact": fact,
                                  "elapsedMs": (time.monotonic_ns() - fixture_started) / 1_000_000, **values})

    class HasJoinedFixture(http.server.BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            name = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)["username"][0]
            calls.append(name)  # No server hash, key, secret, IP or credential in evidence.
            if name.startswith('W08Resp'):
                valid = {"id": HINT.replace('-', ''), "name": name, "properties": []}
                if name == 'W08RespName': valid['name'] = 'W08Different'
                if name == 'W08RespUuid': valid['id'] = 'not-a-uuid'
                if name == 'W08RespType': valid['name'] = 123
                if name == 'W08RespProps': valid['properties'] = 'invalid'
                if name == 'W08RespCase': valid['name'] = 'w08respcase'
                body = b'null' if name == 'W08RespNull' else b'{bad json' if name == 'W08RespJson' else json.dumps(valid).encode()
                fixture_fact(name, 'INVALID_PROFILE_RESPONSE', status=200)
                self.send_response(200)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            if name in pending:
                fixture_fact(name, "REQUEST_ENTERED")
                pending[name]["entered"].set()
                if not pending[name]["release"].wait(timeout=8):
                    fixture_fact(name, "FIXTURE_GATE_EXPIRED")
                    pending[name]["completed"].set()
                    return
            if name == "W08Transport":
                # Fully read a request, then close without an HTTP response. No HTTP retry policy added.
                fixture_fact(name, "CLOSE_WITHOUT_RESPONSE")
                self.close_connection = True
                self.connection.shutdown(socket.SHUT_RDWR)
                return
            if name == "W08Truncated":
                fixture_fact(name, "TRUNCATED_BODY", status=200)
                self.send_response(200)
                self.send_header("Content-Length", "100")
                self.end_headers()
                self.wfile.write(b'{"id":')
                self.wfile.flush()
                self.close_connection = True
                return
            if name in ("W08Success", "W08Late", "W08PendingOk", "W08GuardOn"):
                if name == "W08Late":
                    time.sleep(3.4)
                body = json.dumps({"id": HINT.replace("-", ""), "name": name, "properties": []}).encode()
                fixture_fact(name, "RESPONSE", status=200)
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                try:
                    self.wfile.write(body)
                except (BrokenPipeError, ConnectionResetError):
                    fixture_fact(name, "RESPONSE_SOCKET_CLOSED")
            else:
                status = 429 if name == "W08RateLimit" else 503 if name == "W08Unavailable" else (
                    204 if name.startswith("W08Invalid") or name in ("W08Forged", "W08PendingNo") else 500)
                fixture_fact(name, "RESPONSE", status=status)
                self.send_response(status)
                self.end_headers()
            if name in pending:
                pending[name]["completed"].set()

    service = http.server.ThreadingHTTPServer(("127.0.0.1", 0), HasJoinedFixture)
    service_thread = threading.Thread(target=service.serve_forever, daemon=True)
    service_thread.start()
    process = None
    log_thread = None
    records = []
    native_records = []
    lines = queue.Queue()
    checks = []
    raw = run / "proxy-output.log"
    try:
        process = subprocess.Popen([str(java), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                                     "-Xms128m", "-Xmx256m", "-Dlas.w08.probe=true", f"-Dlas.w08.correlation={str(args.correlation).lower()}",
                                     f"-Dlas.w08.native={str(args.native_hook).lower()}",
                                     f"-Dlas.w08.native.lifecycle={str(args.native_lifecycle).lower()}",
                                     f"-Dlas.w08.observer.mode={args.observer_mode}",
                                    f"-Dmojang.sessionserver=http://127.0.0.1:{service.server_port}/hasJoined",
                                    "-jar", str(artifact)], cwd=run, stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")

        def capture():
            with raw.open("w", encoding="utf-8") as log:
                for line in process.stdout:
                    log.write(line)
                    log.flush()
                    lines.put(line)
                    if "W08 {" in line:
                        records.append(json.loads(line[line.index("W08 {") + 4:]))
                    if "W08_NATIVE {" in line:
                        native_records.append(json.loads(line[line.index("W08_NATIVE {") + 11:]))
                    if "W08_DELIVERY {" in line:
                        native_records.append(json.loads(line[line.index("W08_DELIVERY {") + 13:]))
                    if "W08_GUARD {" in line:
                        native_records.append(json.loads(line[line.index("W08_GUARD {") + 10:]))

        log_thread = threading.Thread(target=capture, daemon=True)
        log_thread.start()
        deadline = time.monotonic() + 45
        while True:
            require(process.poll() is None, "Proxy exited before startup; inspect " + str(raw))
            require(time.monotonic() < deadline, "Proxy startup timeout; inspect " + str(raw))
            try:
                if "Done (" in lines.get(timeout=0.2):
                    break
            except queue.Empty:
                pass
        inventory = next(record for record in records if record["kind"] == "INVENTORY")
        require(inventory["plugins"] == (["las-w08-native-observer", "las-w08-probe", "velocity"] if args.native_hook else
                                        ["las-w08-probe", "velocity"]), "Unexpected plugin inventory")

        def events(kind, name):
            return [r for r in records if r["kind"] == kind and r.get("name") == name]

        def wait_for(predicate, description, timeout=5):
            end = time.monotonic() + timeout
            while not predicate():
                require(time.monotonic() < end, description)
                time.sleep(0.02)

        def client(protocol, name, hint="absent", action="abort"):
            result = subprocess.run([str(java), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                                     "-cp", str(run), "WireClient", str(port), str(protocol), name, hint, action],
                                    capture_output=True, text=True, encoding="utf-8", timeout=15)
            require(result.returncode == 0, f"Wire driver failed for {name}: {result.stderr}")
            return result.stdout.strip()

        def end_for(name):
            initial = events("PRE_LOGIN", name)
            if not initial:
                return []
            return [r for r in records if r["kind"] == "END" and r["attemptId"] == initial[-1]["attemptId"]]

        for protocol, name, hint in [(758, "W08Legacy", "absent"), (760, "W08Optional", "absent"),
                                     (760, "W08Hint", HINT), (764, "W08Required", HINT)]:
            require(client(protocol, name, hint) == "CLIENT_ABORT", "Expected online encryption request")
            wait_for(lambda: end_for(name), f"Missing early-close observation {name}")
            pre = events("PRE_LOGIN", name)[0]
            require(pre.get("declaredUuid") == (None if hint == "absent" else HINT), "UUID presence/provenance differs")
            require(end_for(name)[0]["observation"] == "INCOMPLETE_UNKNOWN", "Abort must not invent invalid credentials")
            require(not events("PLAYER_DISCONNECT", name), "Pre-Player close unexpectedly had DisconnectEvent")
            checks.append(f"protocol-{protocol}-{name}: UUID presence and early close")

        for hint in ("absent", "malformed"):
            require(client(764, "W08Malformed", hint) == "CLOSED_BEFORE_RESPONSE", "Required UUID omission not rejected")
            require(not events("PRE_LOGIN", "W08Malformed"), "Malformed required UUID became legacy branch")
            checks.append(f"required UUID {hint}: rejected before PreLogin")

        require(client(758, "W08Reset", action="reset") == "CLIENT_RESET", "Expected network reset")
        wait_for(lambda: end_for("W08Reset"), "Missing reset observation")
        require(end_for("W08Reset")[0]["observation"] == "INCOMPLETE_UNKNOWN", "Reset reason invented")
        checks.append("TCP reset: public observation remains unknown")
        require(client(758, "W08Hold", action="hold") == "CLIENT_HELD_ACTIVE", "Expected active hold")
        wait_for(lambda: end_for("W08Hold"), "Missing active expiry")
        require(end_for("W08Hold")[0]["observation"] == "EXPIRED_STILL_ACTIVE", "Active timeout misclassified")
        checks.append("active observation expiry: not official failure")

        for name in ("W08OffCase", "W08Offcase", "W08Rewrite"):
            require("W08 observation complete" in client(758, name, action="offline"), "Expected probe refusal")
            wait_for(lambda: events("LOGIN", name), "Missing profile-to-Player observation " + name)
            original = events("PROFILE_ORIGINAL", name)[0]
            last = events("PROFILE_LAST", name)[0]
            login = events("LOGIN", name)[0]
            expected = str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3))
            require(original["uuid"] == expected and not original["online"], "Offline UUID differs")
            require(not login["sameTrackedInboundObject"], "Unexpected public object continuity")
            require(original["attemptId"] == last["attemptId"], "Profile event correlation lost")
            require(last["rewritten"] == (name == "W08Rewrite"), "Profile rewrite observation differs")
            require(login["uuid"] == last["uuid"], "Login must expose resulting profile")
            checks.append(name + ": exact offline UUID, profile progress and Player correlation gap")
        require(events("PROFILE_ORIGINAL", "W08OffCase")[0]["uuid"] != events("PROFILE_ORIGINAL", "W08Offcase")[0]["uuid"],
                "Case variants collapsed")

        for name, protocol, hint in [("W08Invalid", 758, "absent"), ("W08Outage", 758, "absent"),
                                     ("W08Forged", 764, HINT), ("W08Success", 758, "absent"), ("W08Late", 758, "absent")]:
            require("ENCRYPTED_LOGIN_DENIED" in client(protocol, name, hint, "online"), "Encrypted result missing")
            wait_for(lambda: end_for(name), "Missing completed observation " + name)
            success = name in ("W08Success", "W08Late")
            if success:
                wait_for(lambda: events("LOGIN", name), "Missing fixture profile-to-Player observation " + name)
            require(bool(events("PROFILE_ORIGINAL", name)) == success, "Fixture profile progress differs")
            if not success:
                require(end_for(name)[0]["observation"] == "INCOMPLETE_UNKNOWN", "Public API invented fixture HTTP reason")
                require(not events("PLAYER_DISCONNECT", name), "Early HTTP failure unexpectedly had Player event")
            else:
                require(events("PROFILE_ORIGINAL", name)[0]["online"], "Fixture online-mode profile missing")
            if name == "W08Late":
                require(end_for(name)[0]["observation"] == "EXPIRED_STILL_ACTIVE", "Late fixture did not outlive tracker")
                require("attemptId" not in events("PROFILE_ORIGINAL", name)[0], "Expired tracking revived")
            checks.append(name + ": encrypted HTTP fixture outcome (NOT official authentication)")
        require(calls == ["W08Invalid", "W08Outage", "W08Forged", "W08Success", "W08Late"], "Unexpected fixture calls")
        if args.correlation:
            for name in ("W08OffCase", "W08Offcase", "W08Rewrite", "W08Success", "W08Late"):
                linked = [r for r in events("PLAYER_LINK", name) if r["stage"] == "LOGIN"]
                require(len(linked) == 1, "Missing correlation observation " + name)
                expected_id = None if name == "W08Late" else events("PRE_LOGIN", name)[0]["attemptId"]
                require(linked[0].get("attemptId") == expected_id, "Profile identity bridge/expiry differs " + name)
            checks.append("profile identity: offline/rewrite/encrypted fixture success and expired late success")
            for name in ("W08OffClone", "W08OffLate", "W08OffSetter"):
                require("W08 observation complete" in client(758, name, action="offline"), "Missing controlled refusal")
                wait_for(lambda: events("LOGIN", name), "Missing counterexample Login " + name)
                linked = next(r for r in events("PLAYER_LINK", name) if r["stage"] == "LOGIN")
                expected_id = None if name == "W08OffLate" else events("PRE_LOGIN", name)[0]["attemptId"]
                require(linked.get("attemptId") == expected_id, "Controlled profile replacement linkage differs " + name)
                if name == "W08OffSetter":
                    require(linked["source"] == "PLAYER_IDENTITY" and not linked["sameProfileObject"], "Player identity did not survive properties clone")
                checks.append(name + ": controlled profile clone linkage/late clone refusal")

        if args.early_outcomes:
            for name in ("W08RateLimit", "W08Unavailable", "W08Transport", "W08Truncated"):
                require("ENCRYPTED_LOGIN_DENIED" in client(758, name, action="online"), "Missing failed session-service response " + name)
                wait_for(lambda: end_for(name), "Missing early service closure " + name)
                require(end_for(name)[0]["observation"] == "INCOMPLETE_UNKNOWN", "Public API invented service cause " + name)
                require(not events("PROFILE_ORIGINAL", name) and not events("PLAYER_DISCONNECT", name), "Failed service produced a Player/profile " + name)
                checks.append(name + ": fixture cause differs, public result remains INCOMPLETE_UNKNOWN")
            for name, action in (("W08BadVerify", "bad-verify"), ("W08BadSecret", "bad-secret")):
                require(client(758, name, action=action) == "INVALID_CRYPTO_CLOSED", "Invalid crypto was not closed")
                wait_for(lambda: end_for(name), "Missing invalid crypto closure " + name)
                require(end_for(name)[0]["observation"] == "INCOMPLETE_UNKNOWN", "Crypto error became invalid account result")
                require(name not in calls and not events("PROFILE_ORIGINAL", name) and not events("PLAYER_DISCONNECT", name),
                        "Invalid crypto reached session service or Player")
                checks.append(name + ": invalid crypto closed before HTTP/Player, public reason unknown")
            for name in pending:
                child = subprocess.Popen([str(java), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", str(run),
                                          "WireClient", str(port), "758", name, "absent", "online-abort"],
                                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                         text=True, encoding="utf-8")
                try:
                    require(pending[name]["entered"].wait(timeout=5), "Session fixture did not enter pending request")
                    stdout, stderr = child.communicate("close\n", timeout=5)
                    require(child.returncode == 0 and "CLIENT_ABORT_DURING_SESSION_REQUEST" in stdout,
                            "Pending abort client failed " + stderr)
                    wait_for(lambda: end_for(name), "Missing client-close while session HTTP pending")
                    require(end_for(name)[0]["observation"] == "INCOMPLETE_UNKNOWN", "Pending close misclassified")
                    fixture_fact(name, "PUBLIC_CLOSED_BEFORE_RESPONSE", observation=end_for(name)[0]["observation"])
                finally:
                    pending[name]["release"].set()
                    if child.poll() is None:
                        child.terminate()
                        child.communicate(timeout=5)
                require(pending[name]["completed"].wait(timeout=5), "Late fixture response did not complete")
                require(not events("PROFILE_ORIGINAL", name) and not events("PLAYER_DISCONNECT", name), "Closed request revived into profile/Player")
                checks.append(name + ": close precedes held HTTP200/204 completion, no public revival")

        if args.native_hook:
            require(client(758, "W08BadRsa", action="bad-rsa") == "INVALID_CRYPTO_CLOSED", "Full-width RSA corruption did not close")
            wait_for(lambda: end_for("W08BadRsa"), "Missing full-width RSA close")
            require("W08BadRsa" not in calls and not events("PROFILE_ORIGINAL", "W08BadRsa"), "Invalid RSA reached HTTP/profile")
            checks.append("native prototype fixture: full-width invalid RSA reaches crypto rejection, not short-packet decoding")
        if args.native_lifecycle:
            for name in ("W08OffGuard", "W08OffName", "W08OffOkay"):
                output = client(758, name, action="guard")
                require("CLOSED" in output or "LOGIN_DENIED" in output, "Guard fixture did not close " + name)
                wait_for(lambda: end_for(name), "Guard fixture never ended " + name)
            require("ENCRYPTED_LOGIN_DENIED" in client(758, "W08GuardOn", action="online"), "Online profile mutation did not refuse")
            wait_for(lambda: end_for("W08GuardOn"), "Online guard fixture never ended")
            checks.append("native registration boundary: offline UUID/name and online UUID mismatch refused; identical-field clone can register before target refusal")
        if args.strict_responses:
            for name in ('W08RespName', 'W08RespNull', 'W08RespJson', 'W08RespUuid', 'W08RespType', 'W08RespProps'):
                require('ENCRYPTED_LOGIN_DENIED' in client(758, name, action='online'), 'Invalid response not immediately refused ' + name)
                wait_for(lambda: end_for(name), 'Invalid response fixture never ended ' + name)
                pre_handle = next(r['snapshot']['handle'] for r in native_records if r['kind'] == 'ACCESSOR'
                                  and r.get('stage') == 'PRE' and r.get('name') == name)
                related = [r for r in native_records if r.get('snapshot', {}).get('handle') == pre_handle]
                require(not any(r['kind'] == 'RESULT' and r['snapshot']['outcome'] == 'SESSION_VERIFIED' for r in related)
                        and not any(r.get('stage') in ('PROFILE', 'PERMISSIONS', 'LOGIN') for r in related),
                        'Invalid HTTP200 became an accepted profile for native handle ' + name)
                checks.append(name + ': malformed or wrong-name HTTP200 cannot reach profile/Player')
            require('ENCRYPTED_LOGIN_DENIED' in client(758, 'W08RespCase', action='online'), 'Canonical-case positive fixture did not finish')
            wait_for(lambda: end_for('W08RespCase'), 'Canonical-case fixture never ended')
            handle = next(r['snapshot']['handle'] for r in native_records if r.get('stage') == 'PRE' and r.get('name') == 'W08RespCase')
            require(any(r.get('stage') == 'LOGIN' and r.get('snapshot', {}).get('handle') == handle
                        and r['snapshot'].get('originalName') == 'w08respcase' and r.get('finalName') == 'w08respcase'
                        for r in native_records), 'Canonical official spelling was not preserved separately from login spelling')
            checks.append('HTTP200 canonical-case positive control preserves returned exact name while matching requested name case-insensitively')

        held = subprocess.Popen([str(java), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                                 "-cp", str(run), "WireClient", str(port), "758", "W08Shutdown", "absent", "hold"],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            wait_for(lambda: events("PRE_LOGIN", "W08Shutdown"), "Shutdown attempt missing")
            process.stdin.write("shutdown\n")
            process.stdin.flush()
            process.wait(timeout=20)
            log_thread.join(timeout=5)
            expected_shutdown = ("PROXY_SHUTDOWN", "INCOMPLETE_UNKNOWN") if args.native_lifecycle else ("PROXY_SHUTDOWN",)
            require(end_for("W08Shutdown")[0]["observation"] in expected_shutdown, "Shutdown became authentication failure")
            checks.append("proxy shutdown: explicit non-authentication terminal observation")
        finally:
            if held.poll() is None:
                held.terminate()
            held.communicate(timeout=10)
        require(process.returncode == 0, "Proxy shutdown failed")
        if args.early_outcomes:
            require(all(not events("PROFILE_ORIGINAL", name) and not events("LOGIN", name) for name in pending),
                    "Late HTTP completion produced a profile/login before shutdown")
            for name in ("W08RateLimit", "W08Unavailable", "W08Transport", "W08Truncated",
                         "W08BadVerify", "W08BadSecret", "W08PendingOk", "W08PendingNo"):
                require(len(events("PRE_LOGIN", name)) == 1 and len(end_for(name)) == 1,
                        "Fixture HTTP exchanges duplicated a public login attempt/outcome " + name)
            for name in pending:
                timeline = [fact["fact"] for fact in fixture_facts if fact["name"] == name]
                require(timeline.index("REQUEST_ENTERED") < timeline.index("PUBLIC_CLOSED_BEFORE_RESPONSE") < timeline.index("RESPONSE"),
                        "Pending fixture did not prove client closure before response")
        if args.native_hook:
            expected_outcomes = {"W08Invalid": "SESSION_JOIN_NOT_CONFIRMED", "W08Forged": "SESSION_JOIN_NOT_CONFIRMED",
                "W08Outage": "SESSION_SERVICE_UNAVAILABLE", "W08RateLimit": "SESSION_SERVICE_RATE_LIMITED",
                "W08Unavailable": "SESSION_SERVICE_UNAVAILABLE", "W08Transport": "SESSION_TRANSPORT_ERROR",
                "W08Truncated": "SESSION_TRANSPORT_ERROR", "W08BadVerify": "CLIENT_PROTOCOL_OR_CRYPTO_REJECTED",
                "W08BadRsa": "CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", "W08Success": "SESSION_VERIFIED",
                "W08Late": "SESSION_VERIFIED", "W08OffCase": "OFFLINE_ESTABLISHED", "W08Rewrite": "OFFLINE_ESTABLISHED"}
            if args.native_lifecycle:
                expected_outcomes.update({"W08OffGuard": "OFFLINE_ESTABLISHED", "W08OffName": "OFFLINE_ESTABLISHED",
                                          "W08OffOkay": "OFFLINE_ESTABLISHED", "W08GuardOn": "SESSION_VERIFIED"})
            if args.strict_responses:
                expected_outcomes.update({name: 'SESSION_RESPONSE_INVALID' for name in
                    ('W08RespName', 'W08RespNull', 'W08RespJson', 'W08RespUuid', 'W08RespType', 'W08RespProps')})
                expected_outcomes['W08RespCase'] = 'SESSION_VERIFIED'
            # Synthetic labels only identify fixture assertions, never runtime handle correlation.
            def native_access(name, stage):
                return [r for r in native_records if r["kind"] == "ACCESSOR" and r.get("name") == name and r.get("stage") == stage]
            all_handles = []
            for name in {r["name"] for r in records if r["kind"] == "PRE_LOGIN"}:
                pre = native_access(name, "PRE")
                require(len(pre) == 1 and pre[0].get("snapshot"), "Missing native handle " + name)
                handle = pre[0]["snapshot"]["handle"]
                all_handles.append(handle)
                result = [r for r in native_records if r["kind"] == "RESULT" and r["snapshot"]["handle"] == handle]
                close = [r for r in native_records if r["kind"] == "CLOSED" and r["snapshot"]["handle"] == handle]
                if name == "W08Shutdown":
                    if args.native_lifecycle:
                        require(not result and len(close) == 1 and close[0]["closeCause"] == "PROXY_SHUTDOWN" and
                                close[0]["snapshot"]["outcome"] == "PENDING", "Native shutdown close did not complete")
                    else:
                        shutdown = native_access(name, "SHUTDOWN_SNAPSHOT")
                        require(len(shutdown) == 1 and shutdown[0]["snapshot"]["handle"] == handle and not result,
                                "Native pending shutdown snapshot missing")
                        require(len(close) <= 1, "Duplicate shutdown close")
                    continue
                require(len(close) == 1 and close[0]["snapshot"]["closed"], "Native closure missing/duplicated " + name)
                if name in expected_outcomes:
                    require(len(result) == 1 and result[0]["snapshot"]["outcome"] == expected_outcomes[name], "Native cause differs " + name)
                    require(result[0]["snapshot"]["sequence"] == 1 and close[0]["snapshot"]["sequence"] == 2,
                            "Native sequence differs " + name)
                elif name in ("W08PendingOk", "W08PendingNo", "W08Legacy", "W08Reset", "W08Hold", "W08BadSecret",
                              "W08Optional", "W08Hint", "W08Required"):
                    require(not result and close[0]["snapshot"]["outcome"] == "PENDING" and close[0]["snapshot"]["sequence"] == 1,
                            "Native unknown close invented an auth result " + name)
                for stage in ("PROFILE", "PERMISSIONS", "LOGIN"):
                    require(all(r.get("snapshot", {}).get("handle") == handle for r in native_access(name, stage)),
                            "Native handle changed at " + stage + " " + name)
            require(len(all_handles) == len(set(all_handles)), "Native handle reused across connections")
            rewritten = native_access("W08Rewrite", "LOGIN")[0]
            require(rewritten["snapshot"]["originalUuid"] != rewritten["finalUuid"] and
                    rewritten["snapshot"]["outcome"] == "OFFLINE_ESTABLISHED", "Original native profile evidence was rewritten")
            require(native_access("W08OffLate", "LOGIN")[0].get("snapshot") and native_access("W08OffSetter", "LOGIN")[0].get("snapshot"),
                    "Native handle depended on mutable profile identity")
            checks.append("native hook: distinct handles, exact observed native causes, single result plus closure outside shutdown, immutable evidence, no late revival")
        report = {"slice": "W08-A", "scope": "Synthetic isolated protocol evidence only", "java": java_version,
                    "velocity": REFERENCES[args.velocity_reference],
                    "runtimeSha256": digest(artifact),
                  "probeSha256": digest(probe), "driverSha256": digest(ROOT / "tools" / "w08-probe" / "WireClient.java"),
                  "runnerSha256": digest(pathlib.Path(__file__)), "inventory": inventory["plugins"],
                  "checks": checks, "observations": records,
                  "remaining": ["official clients/accounts and live session service", "deployed exact artifact inventory",
                                "Paper and Limbo waiting enter/release", "same-name/UUID displacement and retained plugins",
                                 "final-target redirects and all real transfer paths", "R01-R07/R13/R14 product decisions"]}
        if args.correlation:
            report["slice"] = "W08-C bare profile identity experiment"
            report["correlationEnabled"] = True
        if args.early_outcomes:
            report["slice"] = "W08-D early-outcome differential"
            report["earlyOutcomes"] = {"fixtureFacts": fixture_facts, "sessionRequestNames": calls,
                                       "httpRequestCounts": {name: calls.count(name) for name in sorted(set(calls))},
                                       "fixtureScenarioResults": [{"name": name,
                                           "attemptId": events("PRE_LOGIN", name)[0]["attemptId"],
                                           "publicObservation": end_for(name)[0]["observation"],
                                           "profileCount": len(events("PROFILE_ORIGINAL", name)),
                                           "playerDisconnectCount": len(events("PLAYER_DISCONNECT", name)),
                                           "httpRequestCount": calls.count(name)} for name in
                                           ("W08RateLimit", "W08Unavailable", "W08Transport", "W08Truncated",
                                            "W08BadVerify", "W08BadSecret", "W08PendingOk", "W08PendingNo")],
                                       "publicReasonClassification": "INCOMPLETE_UNKNOWN before Player; no retry authority"}
        if args.native_hook:
            report["slice"] = "W08-E experimental native source overlay"
            report["scope"] = "Throwaway snapshot16 native source-overlay feasibility; not an official proxy run or production provider"
            report["nativePrototype"] = {"manifest": native_manifest, "observations": native_records,
                                        "shutdownDelivery": {"closedEvents": len([r for r in native_records if r["kind"] == "CLOSED" and
                                            r["snapshot"]["handle"] == native_access("W08Shutdown", "PRE")[0]["snapshot"]["handle"]]),
                                            "snapshotObserved": bool(native_access("W08Shutdown", "SHUTDOWN_SNAPSHOT")),
                                            "guaranteedDrainImplemented": False, "boundedDrainImplemented": args.native_lifecycle},
                                        "scope": "Experimental core API/implementation overlay; not official reference runtime or supported API"}
            if args.require_native_shutdown_delivery:
                require(report["nativePrototype"]["shutdownDelivery"]["closedEvents"] == 1,
                        "Pending shutdown native close was not delivered")
            if args.native_lifecycle:
                delivery = [r for r in native_records if r["kind"] == "SHUTDOWN_DELIVERY"]
                require(len(delivery) == 1 and delivery[0]["healthy"] and delivery[0]["drained"] and
                        delivery[0]["produced"] == delivery[0]["delivered"] and delivery[0]["remainingTracked"] == 0 and
                        delivery[0]["failed"] == 0 and delivery[0]["dropped"] == 0 and delivery[0]["closeFailures"] == 0,
                        "Native delivery did not complete within fixture bounds")
                report["nativePrototype"]["delivery"] = delivery[0]
                require(native_target.connections == 0, "Native registration control opened a backend TCP connection")
                report["nativePrototype"]["backendTcpConnections"] = native_target.connections
                for name in ("W08OffGuard", "W08OffName", "W08GuardOn", "W08OffOkay"):
                    handle = native_access(name, "PRE")[0]["snapshot"]["handle"]
                    guard = [r for r in native_records if r["kind"] == "REGISTRATION_GUARD" and r["handle"] == handle]
                    targets = [r for r in native_records if r["kind"] == "TARGET_REFUSED" and r["snapshot"]["handle"] == handle]
                    require(len(guard) == 1 and guard[0]["allowed"] == (name == "W08OffOkay"), "Registration guard verdict differs " + name)
                    require(bool(targets) == (name == "W08OffOkay"), "Rejected identity reached target selection " + name)
                    if name != "W08OffOkay": require(guard[0]["reason"] == "IDENTITY_MISMATCH", "Wrong guard refusal reason")
                report["slice"] = "W08-F bounded native lifecycle experiment"
                if args.native_source_build:
                    report['slice'] = 'W08-G complete Java-source build and response-validation experiment'
                    report['scope'] = 'Experimental complete-source Java proxy; native resources supplied by source tree, no release acceptance'
                    if args.native_review_build:
                        report['slice'] = 'W08-H frozen patch clean reconstruction regression'
                    if args.native_admission_build:
                        report['slice'] = 'W08-J native pre-PreLogin admission abort regression'
                    if args.native_consumer_build:
                        report['slice'] = 'W08-K required-local-consumer receipt regression'
        report_path = run / "evidence.json"
        report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"checksPassed": len(checks), "report": str(report_path),
                           "runtimeSha256": digest(artifact),
                           "velocitySha256": REFERENCES[args.velocity_reference]["sha256"]}, indent=2))
    except Exception as failure:
        if args.native_hook:
            (run / "failure.json").write_text(json.dumps({"slice": "W08-E failed experiment", "passed": False,
                "error": type(failure).__name__, "message": str(failure), "manifest": native_manifest,
                "publicObservations": records, "nativeObservations": native_records,
                "completedChecks": checks}, indent=2) + "\n", encoding="utf-8")
        raise
    finally:
        for gate in pending.values():
            gate["release"].set()
        if process is not None and process.poll() is None:
            process.stdin.write("shutdown\n")
            process.stdin.flush()
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=10)
        if log_thread is not None:
            log_thread.join(timeout=5)
        service.shutdown()
        service.server_close()
        if native_target: native_target.close()


if __name__ == "__main__":
    main()
