"""W08 disposable Velocity→Paper Via→DeluxeHub target-denial flow. No real authority."""
import argparse
import hashlib
import json
import os
import pathlib
import queue
import secrets
import shutil
import socket
import subprocess
import threading
import time
import uuid
import zipfile
from inspect_artifacts import inspect
from run import ROOT, REFERENCES, digest, free_port, reference_artifact, require
from run_paper_ref import PAPER_SHA, PLUGIN_PINS, NODE_MODULES, npm_package_version
from backend_keepalive_tap import BackendKeepaliveTap


class ProcessLog:
    def __init__(self, command, cwd, filename):
        self.lines = []
        self.events = queue.Queue()
        self.process = subprocess.Popen(command, cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        def read():
            with (cwd / filename).open("w", encoding="utf-8") as output:
                for line in self.process.stdout:
                    output.write(line)
                    output.flush()
                    self.lines.append(line.rstrip())
                    self.events.put(line)
        self.thread = threading.Thread(target=read, daemon=True)
        self.thread.start()

    def await_line(self, text, timeout=180):
        until = time.monotonic() + timeout
        while self.process.poll() is None and time.monotonic() < until:
            if any(text in line for line in self.lines):
                return
            try: self.events.get(timeout=0.2)
            except queue.Empty: pass
        raise RuntimeError("Expected process progress missing: " + text)

    def stop(self, command):
        if self.process.poll() is None:
            self.process.stdin.write(command + "\n")
            self.process.stdin.flush()
            try: self.process.wait(timeout=45)
            except subprocess.TimeoutExpired:
                self.process.terminate()
                self.process.wait(timeout=10)
        self.thread.join(timeout=5)
        return self.process.returncode == 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=pathlib.Path, required=True)
    parser.add_argument("--observe-backend", action="store_true", help="Observe protocol758 heartbeat IDs without recording login payloads")
    parser.add_argument("--backend-join-delay-ms", type=int, default=0, choices=(0, 500, 1500, 3000),
                        help="Diagnostic only: delay one backend JoinGame frame; never a production setting")
    parser.add_argument("--client-count", type=int, default=3, choices=(1, 3, 6))
    parser.add_argument("--hold-first-config-response", action="store_true", help="Diagnostic only: release first pre-JoinGame reply after JoinGame")
    parser.add_argument("--handoff-delay-ms", type=int, default=250, choices=(0, 100, 250, 500),
                        help="Diagnostic only: delay held-response release after JoinGame is forwarded")
    parser.add_argument("--expect-keepalive-mismatch", action="store_true",
                        help="Pass only when the held challenge reproduces Paper's exact mismatch")
    parser.add_argument("--keepalive-only", action="store_true", help="Remove DeluxeHub and target requests to minimize the heartbeat experiment")
    args = parser.parse_args()
    require(not args.expect_keepalive_mismatch or
            (args.observe_backend and args.hold_first_config_response and args.keepalive_only),
            "Expected mismatch requires the minimal held-keepalive diagnostic")
    require(args.observe_backend or args.backend_join_delay_ms == 0, "Join delay requires diagnostic TCP observation")
    require(args.observe_backend or not args.hold_first_config_response, "Holding reply requires diagnostic TCP observation")
    java = args.java_home / "bin" / "java.exe"
    version = subprocess.run([str(java), "-version"], text=True, capture_output=True, check=True).stderr.splitlines()[0]
    require('version "25' in version, "Use Java25")
    base = ROOT / "build" / "w08-probe"
    paper = base / "paper-26.2-92.jar"
    require(paper.is_file() and digest(paper) == PAPER_SHA, "Run the standalone Paper probe first to cache the fixed artifact")
    velocity = reference_artifact(base, "4.1.0-SNAPSHOT-16")
    for filename, pin in PLUGIN_PINS.items():
        require(digest(ROOT / "ref" / filename) == pin, "Supplied artifact changed: " + filename)
    for name in ("w08-paper-probe", "w08-paper-gateway-probe"):
        require((ROOT / "build" / "libs" / f"LASVCPlugin-1.0-SNAPSHOT-{name}.jar").is_file(), "Build " + name + " first")
    require(npm_package_version("minecraft-protocol") == "1.66.2" and npm_package_version("minecraft-data") == "3.97.0",
            "Run prepare_paper_client.py for the fixed protocol client")
    run = base / ("paper-gateway-" + str(uuid.uuid4()))
    backend = run / "paper"
    proxy = run / "velocity"
    (backend / "plugins").mkdir(parents=True)
    (proxy / "plugins").mkdir(parents=True)
    backend_port, proxy_port = free_port(), free_port()
    tap = BackendKeepaliveTap(backend_port, args.backend_join_delay_ms, args.hold_first_config_response,
                              args.handoff_delay_ms) if args.observe_backend else None
    forbidden_listener = socket.socket()
    forbidden_listener.bind(("127.0.0.1", 0))
    forbidden_listener.listen()
    forbidden_listener.settimeout(0.2)
    forbidden_port = forbidden_listener.getsockname()[1]
    forbidden_connections = []
    stop_forbidden = threading.Event()
    def watch_forbidden():
        while not stop_forbidden.is_set():
            try:
                connection, _ = forbidden_listener.accept()
                forbidden_connections.append("unexpected TCP connection")
                connection.close()
            except socket.timeout:
                pass
    forbidden_thread = threading.Thread(target=watch_forbidden, daemon=True)
    forbidden_thread.start()
    forwarding_secret = secrets.token_hex(32)
    included_plugins = [filename for filename in PLUGIN_PINS if not (args.keepalive_only and filename.startswith("DeluxeHub"))]
    for filename in included_plugins:
        shutil.copy2(ROOT / "ref" / filename, backend / "plugins" / filename)
    paper_probe = ROOT / "build" / "libs" / "LASVCPlugin-1.0-SNAPSHOT-w08-paper-probe.jar"
    gateway_probe = ROOT / "build" / "libs" / "LASVCPlugin-1.0-SNAPSHOT-w08-paper-gateway-probe.jar"
    shutil.copy2(paper_probe, backend / "plugins" / paper_probe.name)
    shutil.copy2(gateway_probe, proxy / "plugins" / gateway_probe.name)
    for folder in (backend, proxy):
        (folder / "plugins" / "bStats").mkdir()
        (folder / "plugins" / "bStats" / "config.yml").write_text("enabled: false\n", encoding="utf-8")
        (folder / "plugins" / "bStats" / "config.txt").write_text("enabled=false\nserverUuid=" + str(uuid.uuid4()) + "\n")
    (backend / "plugins" / "ViaVersion").mkdir()
    (backend / "plugins" / "ViaVersion" / "config.yml").write_text("check-for-updates: false\n")
    (backend / "plugins" / "DeluxeHub").mkdir()
    with zipfile.ZipFile(ROOT / "ref" / "DeluxeHub-3.8.2.jar") as jar:
        config = jar.read("config.yml").decode("utf-8").replace("check-updates: true", "check-updates: false")
    (backend / "plugins" / "DeluxeHub" / "config.yml").write_text(config, encoding="utf-8")
    (backend / "plugins" / "DeluxeHub" / "commands.yml").write_text('''custom_commands:
  w08target:
    actions:
      - '[PROXY] w08-forbidden'
commands: {}
''', encoding="utf-8")
    (backend / "eula.txt").write_text("eula=true\n")
    (backend / "server.properties").write_text(f'''server-ip=127.0.0.1
server-port={backend_port}
online-mode=false
enforce-secure-profile=false
network-compression-threshold=-1
view-distance=2
simulation-distance=2
enable-rcon=false
enable-query=false
motd=W08 proxy waiting fixture
max-players=2
''')
    (backend / "config").mkdir()
    (backend / "config" / "paper-global.yml").write_text(f'''_version: 31
proxies:
  velocity:
    enabled: true
    online-mode: false
    secret: '{forwarding_secret}'
''')
    (proxy / "forwarding.secret").write_text(forwarding_secret)
    (proxy / "velocity.toml").write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{proxy_port}"
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
w08-waiting = "127.0.0.1:{tap.port if tap else backend_port}"
w08-forbidden = "127.0.0.1:{forbidden_port}"
try = ["w08-waiting"]
[forced-hosts]
"lobby.example.com" = ["w08-waiting"]
"factions.example.com" = ["w08-waiting"]
"minigames.example.com" = ["w08-waiting"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
bungee-plugin-message-channel = true
log-player-connections = false
''')
    jvm = [str(java), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
    paper_process = proxy_process = None
    clients = []
    failure = None
    clean_paper = clean_proxy = False
    try:
        paper_process = ProcessLog(jvm + ["-Dlas.w08.paper.probe=true", "-Xms512m", "-Xmx1536m", "-jar", str(paper), "--nogui"], backend, "paper-output.log")
        paper_process.await_line("Done (")
        paper_process.await_line("W08_PAPER_PROBE_ENABLED")
        proxy_process = ProcessLog(jvm + ["-Dlas.w08.paper.gateway=true", "-Xms128m", "-Xmx384m", "-jar", str(velocity)], proxy, "velocity-output.log")
        proxy_process.await_line("Done (", 45)
        env = os.environ.copy()
        env["NODE_PATH"] = str(NODE_MODULES)
        names = ["W08PaperFlow" if i == 0 else f"W08PaperFlow{i+1}" for i in range(args.client_count)]
        for name in names:
            result = subprocess.run(["node", str(ROOT / "tools" / "w08-probe" / "paper-client" / "flow.js"),
                                     str(proxy_port), name, "keepalive" if args.keepalive_only else "target"], env=env, capture_output=True,
                                    text=True, encoding="utf-8", timeout=40)
            try:
                observation = json.loads(result.stdout.strip().splitlines()[-1])
            except (json.JSONDecodeError, IndexError):
                observation = {"error": "No structured client result", "stdout": result.stdout[-1000:]}
            clients.append({"name": name, "exit": result.returncode, "observation": observation, "stderr": result.stderr[-2000:]})
    except Exception as error:
        failure = {"type": type(error).__name__, "message": str(error)}
    finally:
        if proxy_process:
            time.sleep(2)
            clean_proxy = proxy_process.stop("shutdown")
        if paper_process:
            time.sleep(2)
            clean_paper = paper_process.stop("stop")
        if tap:
            tap.close()
        stop_forbidden.set()
        forbidden_thread.join(timeout=2)
        forbidden_listener.close()
        paper_lines = paper_process.lines if paper_process else []
        proxy_lines = proxy_process.lines if proxy_process else []
        errors = [line for line in paper_lines + proxy_lines if " ERROR]" in line or " ERROR]:" in line or "Exception" in line]
        checks = {
            "cleanPaperShutdown": clean_paper,
            "cleanProxyShutdown": clean_proxy,
            "noProcessErrors": not errors,
            "clientFlowCompleted": failure is None and len(clients) == args.client_count and all(c["exit"] == 0
                and all(c["observation"].get(field) is True for field in
                        (("paperReady", "retainedWaiting") if args.keepalive_only else ("paperReady", "denialReceived", "retainedWaiting")))
                for c in clients),
            "paperForwardedIdentity": len(clients) == args.client_count and all(
                any(f"W08_PAPER_JOIN name={c['name']} uuid={c['observation'].get('uuid')} " in line
                    and "nativeViaProtocol=758" in line for line in paper_lines)
                and any(f"W08_GATEWAY_CONNECTED name={c['name']} uuid={c['observation'].get('uuid')} " in line for line in proxy_lines)
                and c["observation"].get("uuid") == str(uuid.UUID(
                    bytes=hashlib.md5(("OfflinePlayer:" + c["name"]).encode()).digest(), version=3))
                for c in clients),
            "waitingConnected": all(any(f"W08_GATEWAY_CONNECTED name={c['name']} " in line and "target=w08-waiting" in line for line in proxy_lines) for c in clients) and len(clients) == args.client_count,
            "targetDeniedWithWaitingPrevious": all(any(f"W08_GATEWAY_DENY name={c['name']} target=w08-forbidden previous=w08-waiting" in line for line in proxy_lines) for c in clients) and len(clients) == args.client_count,
            "retainedWaiting": all(any(f"W08_GATEWAY_STATUS name={c['name']} current=w08-waiting" in line for line in proxy_lines) for c in clients) and len(clients) == args.client_count,
            "noForbiddenArrival": not any("W08_GATEWAY_CONNECTED" in line and "target=w08-forbidden" in line for line in proxy_lines),
            "noKeepaliveMismatch": not any("without matching challenge" in line for line in paper_lines),
            "noForbiddenTcpConnection": not forbidden_connections,
        }
        if args.keepalive_only:
            del checks["targetDeniedWithWaitingPrevious"]
            checks["deluxeHubNotLoaded"] = not any("[DeluxeHub]" in line for line in paper_lines)
        if tap:
            checks["transparentTapHealthy"] = not tap.errors
        if args.expect_keepalive_mismatch:
            held = next((event for event in tap.events if event["kind"] == "CONFIG_RESPONSE_HELD"), None)
            released = next((event for event in tap.events if event["kind"] == "CONFIG_RESPONSE_RELEASED"), None)
            mismatch = next((line for line in paper_lines if "without matching challenge" in line), "")
            checks["expectedMismatchObserved"] = bool(
                held and released and released["afterJoin"] and
                f"({held['id']}) without matching challenge!" in mismatch)
            del checks["clientFlowCompleted"]
            del checks["retainedWaiting"]
            del checks["noKeepaliveMismatch"]
        report = {"slice": "W08-B2", "scope": "Synthetic Velocity/Paper/DeluxeHub request-denial evidence, no LASLOG authority",
                  "passed": all(checks.values()), "checks": checks, "failure": failure,
                  "java": version, "paperSha256": PAPER_SHA, "velocity": REFERENCES["4.1.0-SNAPSHOT-16"],
                  "plugins": [inspect(ROOT / "ref" / name) for name in included_plugins],
                  "probeHashes": {"paper": digest(paper_probe), "gateway": digest(gateway_probe)},
                  "clientDependencies": {"minecraftProtocol": npm_package_version("minecraft-protocol"),
                                         "minecraftData": npm_package_version("minecraft-data"),
                                         "lockSha256": digest(ROOT / "tools" / "w08-probe" / "paper-client" / "package-lock.json")},
                  "scriptSha256": digest(pathlib.Path(__file__)), "clientSha256": digest(ROOT / "tools" / "w08-probe" / "paper-client" / "flow.js"),
                  "clients": clients, "paperObservations": [line for line in paper_lines if "W08_" in line],
                  "proxyObservations": [line for line in proxy_lines if "W08_" in line], "errors": errors,
                  "forbiddenTcpConnections": len(forbidden_connections),
                  "fixtureBoundary": "Only synthetic waiting is allowed; every other target is hard-refused locally. Not real LASLOG admission."}
        if tap:
            report["slice"] = "W08-B3 expected-mismatch reproduction" if args.expect_keepalive_mismatch else "W08-B3 diagnostic"
            report["keepaliveDiagnostic"] = {"clientCount": args.client_count, "backendJoinDelayMs": args.backend_join_delay_ms,
                                             "holdFirstConfigResponse": args.hold_first_config_response,
                                             "handoffDelayMs": args.handoff_delay_ms,
                                             "keepaliveOnly": args.keepalive_only,
                                             "events": tap.events, "errors": tap.errors,
                                              "mismatchLines": [line for line in paper_lines if "without matching challenge" in line]}
        if args.expect_keepalive_mismatch:
            report["scope"] = "Disposable loopback fault-injection reproduction; expected Paper listener-handoff mismatch"
        output = run / "evidence.json"
        output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"report": str(output), "passed": report["passed"], "checks": checks, "failure": failure, "clients": clients}, indent=2))
    require(report["passed"], "Paper gateway flow did not pass; see report")


if __name__ == "__main__":
    main()
