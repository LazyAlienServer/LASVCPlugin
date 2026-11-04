"""W08-F disposable real-proxy delivery timeout/overflow experiments; never a production runtime."""
import argparse
import json
import pathlib
import queue
import shutil
import subprocess
import threading
import time
import uuid
from prepare_native_hook import prepare
from run import ROOT, free_port, require, digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=pathlib.Path, required=True)
    parser.add_argument("--mode", choices=("timeout", "overflow"), required=True)
    parser.add_argument('--native-source-build', action='store_true', help='Use prepared W08-G source-built proxy')
    args = parser.parse_args()
    java = args.java_home / "bin" / "java.exe"
    if args.native_source_build:
        from prepare_native_source import load
        artifact, observer, manifest = load()
    else:
        artifact, observer, manifest = prepare(args.java_home, "4.1.0-SNAPSHOT-16", True)
    run = ROOT / "build" / "w08-probe" / ("native-failure-" + str(uuid.uuid4()))
    plugins = run / "plugins"
    plugins.mkdir(parents=True)
    for path in (artifact, observer):
        shutil.copy2(path, run / path.name if path == artifact else plugins / path.name)
    probe = ROOT / "build" / "libs" / "LASVCPlugin-1.0-SNAPSHOT-w08-probe.jar"
    shutil.copy2(probe, plugins / probe.name)
    (plugins / "bStats").mkdir()
    (plugins / "bStats" / "config.txt").write_text("enabled=false\nserverUuid=" + str(uuid.uuid4()) + "\n")
    port = free_port()
    (run / "velocity.toml").write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{port}"
online-mode = true
force-key-authentication = false
player-info-forwarding-mode = "NONE"
forwarding-secret-file = "forwarding.secret"
kick-existing-players = false
enable-player-address-logging = false
[servers]
unused = "127.0.0.1:1"
try = ["unused"]
[forced-hosts]
"lobby.example.com" = ["unused"]
"factions.example.com" = ["unused"]
"minigames.example.com" = ["unused"]
[advanced]
compression-threshold = -1
login-ratelimit = 0
read-timeout = 5000
log-player-connections = false
''')
    subprocess.run([str(args.java_home / "bin" / "javac.exe"), "-d", str(run),
                    str(ROOT / "tools" / "w08-probe" / "WireClient.java")], check=True, timeout=30)
    records, clients = [], []
    lines = queue.Queue()
    process = subprocess.Popen([str(java), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
        "-Dlas.w08.probe=true", "-Dlas.w08.native=true", "-Dlas.w08.native.lifecycle=true", "-Dlas.w08.observer.mode=stalled",
        f"-Dlas.w08.delivery.timeoutMs={2000 if args.mode == 'overflow' else 200}", f"-Dlas.w08.delivery.capacity={2 if args.mode == 'overflow' else 64}",
        "-Xms128m", "-Xmx256m", "-jar", str(run / artifact.name)], cwd=run, stdin=subprocess.PIPE,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8", errors="replace", text=True)

    def capture():
        with (run / "proxy-output.log").open("w", encoding="utf-8") as log:
            for line in process.stdout:
                log.write(line)
                log.flush()
                lines.put(line)
                for prefix in ("W08_NATIVE ", "W08_DELIVERY ", "W08_GUARD "):
                    if prefix + "{" in line:
                        records.append(json.loads(line.split(prefix, 1)[1]))
    reader = threading.Thread(target=capture, daemon=True)
    reader.start()
    children = []
    failure = None
    clean = False
    checks = {}
    try:
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            require(process.poll() is None, "Proxy failed before startup")
            try:
                if "Done (" in lines.get(timeout=0.2): break
            except queue.Empty: pass
        else: raise AssertionError("Proxy did not start")

        def start(name):
            child = subprocess.Popen([str(java), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", str(run),
                "WireClient", str(port), "758", name, "absent", "guard"], text=True, encoding="utf-8",
                stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            children.append(child)
            return child

        first = start("W08OffFault")
        deadline = time.monotonic() + 3
        while not any(r["kind"] == "OBSERVER_STALLED" for r in records):
            require(time.monotonic() < deadline, "Observer never entered stalled callback")
            time.sleep(0.005)
        if args.mode == "overflow":
            # Distinct socket attempts fill the finite queue while the single observer remains stalled.
            for i in range(8): start("W08OffBurst" + str(i))
        deadline = time.monotonic() + 4
        while not any(r["kind"] == "DELIVERY_FAILURE" for r in records):
            require(time.monotonic() < deadline, "Expected bounded delivery failure missing")
            time.sleep(0.005)
        after = start("W08OffOkay")
        for child in children:
            stdout, stderr = child.communicate(timeout=12)
            clients.append({"exit": child.returncode, "stdout": stdout, "stderr": stderr})
        checks["clientsClosedWithoutHang"] = all(c["exit"] == 0 for c in clients)
        checks["postFailureNoRegistration"] = not any(r["kind"] == "TARGET_REFUSED" for r in records)
    except Exception as error:
        failure = {"type": type(error).__name__, "message": str(error)}
    finally:
        for child in children:
            if child.poll() is None:
                child.terminate()
                child.communicate(timeout=5)
        if process.poll() is None:
            process.stdin.write("shutdown\n")
            process.stdin.flush()
            try: process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=5)
        reader.join(timeout=5)
        clean = process.returncode == 0
        summary = next((r for r in records if r["kind"] == "SHUTDOWN_DELIVERY"), {})
        checks.update({"cleanShutdown": clean, "summaryRecorded": bool(summary),
            "failureExplicit": summary.get("healthy") is False and summary.get("failed", 0) + summary.get("overflow", 0) > 0,
            "resourceBounds": summary.get("peakQueue", 999) <= summary.get("capacity", 0) and summary.get("peakTracked", 999) <= 128,
            "unavailableRejectsNewNativeTracking": summary.get("trackRejected", 0) > 0,
            "pendingReleased": summary.get("drained") is True and summary.get("pending") == 0 and summary.get("remainingTracked") == 0,
            "lossCounted": summary.get("produced", -1) == summary.get("delivered", 0) + summary.get("failed", 0) + summary.get("dropped", 0),
            "specificFailure": summary.get("overflow", 0) > 0 if args.mode == "overflow" else summary.get("failed", 0) == 1})
        report = {"slice": "W08-F deliberate delivery failure", "mode": args.mode, "passed": failure is None and all(checks.values()),
            "failure": failure, "checks": checks, "summary": summary, "clients": clients, "observations": records,
            "manifest": manifest, "runnerSha256": digest(pathlib.Path(__file__)), "scope": "Local prototype failure accounting, not durable consumer delivery"}
        if args.native_source_build: report['slice'] = 'W08-G complete Java-source delivery fault regression'
        output = run / "evidence.json"
        output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"report": str(output), "passed": report["passed"], "checks": checks, "summary": summary, "failure": failure}, indent=2))
    require(report["passed"], "Native delivery fault experiment failed; inspect report")


if __name__ == "__main__": main()
