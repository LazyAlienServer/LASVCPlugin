"""Start the supplied Paper login-server stack in a disposable loopback directory."""
import argparse
import hashlib
import json
import os
import pathlib
import queue
import shutil
import subprocess
import threading
import time
import uuid
import zipfile
from inspect_artifacts import inspect
from run import ROOT, digest, free_port, require
from backend_keepalive_tap import BackendKeepaliveTap

PAPER_SHA = "059d00bbce0fa1707739618b3276f5c80b9655dc0f964306fa799a9c7cb01cc2"
PAPER_URL = f"https://fill-data.papermc.io/v1/objects/{PAPER_SHA}/paper-26.2-92.jar"
PLUGIN_PINS = {
    "DeluxeHub-3.8.2.jar": "8a217a8f4d9ad01b86d5d77a1fa939d51ab7b6213ece7e96b689c95008b013ba",
    "ViaVersion-5.11.1-SNAPSHOT.jar": "c40e43397d83de8a715e5763556cad7377b9efd94a1b2ea8ffce0fb46de4e15a",
    "ViaBackwards-5.11.1-SNAPSHOT.jar": "ad45b4cca1c246a489a9c38fe7cb39f9718af17149b3bfd0468051d9a2404951",
}
NODE_MODULES = ROOT / "build" / "w08-probe" / "paper-client" / "node_modules"
def npm_package_version(name):
    return json.loads((NODE_MODULES / name / "package.json").read_text(encoding="utf-8"))["version"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True, type=pathlib.Path)
    parser.add_argument("--observe-backend", action="store_true", help="Diagnostic protocol758 TCP observation")
    parser.add_argument("--hold-first-config-response", action="store_true", help="Diagnostic: delay a pre-JoinGame reply until after JoinGame")
    parser.add_argument("--keepalive-only", action="store_true", help="Use one native758 client and omit DeluxeHub")
    parser.add_argument("--expect-keepalive-mismatch", action="store_true", help="Pass only when the held challenge reproduces Paper's exact mismatch")
    args = parser.parse_args()
    java = args.java_home / "bin" / "java.exe"
    require(java.is_file(), "Full Java25 JDK required")
    version = subprocess.run([str(java), "-version"], capture_output=True, text=True, check=True).stderr.splitlines()[0]
    require('version "25' in version, "Use Java25 for this Paper26.2 probe")
    require(npm_package_version("minecraft-protocol") == "1.66.2" and npm_package_version("minecraft-data") == "3.97.0",
            "Run prepare_paper_client.py for the fixed protocol client")
    base = ROOT / "build" / "w08-probe"
    base.mkdir(parents=True, exist_ok=True)
    paper = base / "paper-26.2-92.jar"
    if not paper.exists():
        import urllib.request
        with urllib.request.urlopen(urllib.request.Request(PAPER_URL, headers={"User-Agent": "LAS-W08-Paper-isolated/1"}), timeout=120) as response:
            paper.write_bytes(response.read())
    require(digest(paper) == PAPER_SHA, "Paper SHA-256 mismatch")
    inventories = []
    for filename, expected in PLUGIN_PINS.items():
        path = ROOT / "ref" / filename
        require(path.is_file() and digest(path) == expected, "Missing or changed supplied Paper plugin " + filename)
        inventories.append(inspect(path))
    run = base / ("paper-reference-" + str(uuid.uuid4()))
    plugins = run / "plugins"
    plugins.mkdir(parents=True)
    included_plugins = [name for name in PLUGIN_PINS if not (args.keepalive_only and name.startswith("DeluxeHub"))]
    for filename in included_plugins:
        shutil.copy2(ROOT / "ref" / filename, plugins / filename)
    bstats = plugins / "bStats"
    bstats.mkdir()
    (bstats / "config.yml").write_text("enabled: false\n", encoding="utf-8")
    via_config = plugins / "ViaVersion"
    via_config.mkdir()
    (via_config / "config.yml").write_text("check-for-updates: false\n", encoding="utf-8")
    hub_config = plugins / "DeluxeHub"
    hub_config.mkdir()
    with zipfile.ZipFile(ROOT / "ref" / "DeluxeHub-3.8.2.jar") as jar:
        config = jar.read("config.yml").decode("utf-8").replace("check-updates: true", "check-updates: false")
    (hub_config / "config.yml").write_text(config, encoding="utf-8")
    port = free_port()
    require(args.observe_backend or not args.hold_first_config_response, "Hold requires diagnostic observation")
    require(not args.observe_backend or args.keepalive_only, "Diagnostic observer supports only protocol758")
    require(not args.expect_keepalive_mismatch or (args.observe_backend and args.hold_first_config_response and args.keepalive_only),
            "Expected mismatch requires the direct held-keepalive diagnostic")
    tap = BackendKeepaliveTap(port, hold_first_response=args.hold_first_config_response) if args.observe_backend else None
    (run / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (run / "server.properties").write_text(f'''server-ip=127.0.0.1
server-port={port}
online-mode=false
enforce-secure-profile=false
network-compression-threshold=-1
view-distance=2
simulation-distance=2
spawn-protection=0
enable-command-block=false
enable-rcon=false
enable-query=false
motd=W08 isolated login Paper
max-players=2
''', encoding="utf-8")
    process = None
    reader = None
    logs = []
    lines = queue.Queue()
    clients = []
    started = False
    clean = False
    error_lines = []
    try:
        process = subprocess.Popen([str(java), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                                    "-Xms512m", "-Xmx1536m", "-jar", str(paper), "--nogui"], cwd=run,
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   text=True, encoding="utf-8", errors="replace")

        def capture():
            with (run / "paper-output.log").open("w", encoding="utf-8") as output:
                for line in process.stdout:
                    output.write(line)
                    output.flush()
                    logs.append(line.rstrip())
                    lines.put(line)

        reader = threading.Thread(target=capture, daemon=True)
        reader.start()
        deadline = time.monotonic() + 180
        while process.poll() is None and time.monotonic() < deadline:
            try:
                line = lines.get(timeout=0.2)
                if "Done (" in line:
                    started = True
                    break
            except queue.Empty:
                pass
        if not started:
            raise RuntimeError("Paper did not finish startup; see generated evidence/log")
        require(any("[ViaVersion] ViaVersion detected server version: 26.2 (776)" in line for line in logs),
                "ViaVersion startup completion for server protocol not observed")
        require(any("[ViaBackwards] Enabling ViaBackwards v5.11.1-SNAPSHOT" in line for line in logs),
                "ViaBackwards startup completion for server protocol not observed")
        if not args.keepalive_only:
            require(any("[DeluxeHub] Successfully loaded" in line for line in logs), "DeluxeHub enable not observed")
        time.sleep(2)  # Let mapping initialization settle before the connection attempt.
        client_script = ROOT / "tools" / "w08-probe" / "paper-client" / "client.js"
        client_env = os.environ.copy()
        client_env["NODE_PATH"] = str(NODE_MODULES)
        if args.observe_backend:
            client_env["W08_KEEPALIVE_DIAGNOSTIC"] = "true"
        cases = [("1.18.2", "W08Paper1182", "absent")]
        if not args.keepalive_only:
            cases += [("1.19.2", "W08Paper1192", "absent"), ("1.19.2", "W08Paper1192UUID", "present")]
        for client_version, username, uuid_mode in cases:
            result = subprocess.run(["node", str(client_script), "127.0.0.1", str(tap.port if tap else port), client_version, username, uuid_mode],
                                    capture_output=True, text=True, encoding="utf-8", timeout=40, env=client_env)
            try: observation = json.loads(result.stdout.strip().splitlines()[-1])
            except (json.JSONDecodeError, IndexError): observation = {"stage": "unparsed", "stdout": result.stdout[-1000:]}
            clients.append({"version": client_version, "username": username, "exit": result.returncode,
                            "uuidMode": uuid_mode, "observation": observation, "stderr": result.stderr[-1000:]})
        require(all(c["exit"] == 0 and c["observation"].get("stage") == "joinGameAndPosition" for c in clients),
                "Paper native protocol JoinGame/position client failed; inspect report")
    except Exception as failure:
        clients.append({"runnerError": type(failure).__name__, "message": str(failure)})
    finally:
        if process is not None and process.poll() is None:
            time.sleep(3)  # Wait for observed client disconnects before closing plugin classloaders.
            process.stdin.write("stop\n")
            process.stdin.flush()
            try:
                process.wait(timeout=45)
                clean = process.returncode == 0
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=10)
        if reader:
            reader.join(timeout=8)
        if tap:
            tap.close()
        error_lines = [line for line in logs if " ERROR]" in line or "[ERROR" in line or "Exception" in line]
        plugins_loaded = [name for name in ("ViaVersion", "ViaBackwards", "DeluxeHub")
                          if any(f"[{name}] Enabling {name} " in line for line in logs)]
        def completed(name, declared):
            return any(c.get("username") == name and c.get("exit") == 0
                       and c.get("observation", {}).get("stage") == "joinGameAndPosition"
                       and c["observation"].get("declaredUuid") == declared for c in clients)
        checks = {
            "startup": started,
            "cleanShutdown": clean,
            "viaVersionInitialized": any("[ViaVersion] ViaVersion detected server version: 26.2 (776)" in line for line in logs),
            "viaBackwardsInitialized": any("[ViaBackwards] Enabling ViaBackwards v5.11.1-SNAPSHOT" in line for line in logs),
            "deluxeHubEnabled": any("[DeluxeHub] Successfully loaded" in line for line in logs),
            "old1182JoinGameAndPosition": completed("W08Paper1182", None),
            "optionalUuidMissingJoinGameAndPosition": completed("W08Paper1192", None),
            "optionalUuidPresentJoinGameAndPosition": completed("W08Paper1192UUID", "12345678-1234-4234-8234-123456789abc"),
            "exactOfflineUuid": len(clients) == 3 and all(c.get("observation", {}).get("uuid") ==
                str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + c["username"]).encode()).digest(), version=3)) for c in clients),
            "serverSideJoinObserved": len(clients) == 3 and all(any(f"{c['username']} joined the game" in line
                                                                  or f"+ {c['username']} Connected" in line for line in logs) for c in clients),
            "noServerErrorLines": not error_lines,
        }
        if args.keepalive_only:
            del checks["deluxeHubEnabled"]
            del checks["optionalUuidMissingJoinGameAndPosition"]
            del checks["optionalUuidPresentJoinGameAndPosition"]
            checks["exactOfflineUuid"] = len(clients) == 1 and clients[0].get("observation", {}).get("uuid") == str(
                uuid.UUID(bytes=hashlib.md5(b"OfflinePlayer:W08Paper1182").digest(), version=3))
            checks["serverSideJoinObserved"] = any("W08Paper1182 joined the game" in line for line in logs)
            checks["deluxeHubNotLoaded"] = not any("[DeluxeHub]" in line for line in logs)
        if tap:
            checks["noKeepaliveMismatch"] = not any("without matching challenge" in line for line in logs)
            checks["transparentTapHealthy"] = not tap.errors
        if args.expect_keepalive_mismatch:
            held = next((event for event in tap.events if event["kind"] == "CONFIG_RESPONSE_HELD"), None)
            released = next((event for event in tap.events if event["kind"] == "CONFIG_RESPONSE_RELEASED"), None)
            mismatch = next((line for line in logs if "without matching challenge" in line), "")
            checks["expectedMismatchObserved"] = bool(held and released and released["afterJoin"] and
                                                        f"({held['id']}) without matching challenge!" in mismatch)
            del checks["noKeepaliveMismatch"]
        report = {"scope": "Disposable loopback Paper native-login smoke; no Velocity proxy, backend gameplay or production config",
                  "slice": "W08-B2", "passed": all(checks.values()), "checks": checks,
                  "java": version, "paper": {"filename": paper.name, "size": paper.stat().st_size, "sha256": digest(paper),
                                              "reportedBuild": "26.2-92", "upstreamRevision": "0a993450f129c4942c2a9ed45ba047412b4667cf"},
                  "plugins": [entry for entry in inventories if entry["filename"] in included_plugins],
                  "reportedLoadedPluginNames": sorted(plugins_loaded), "clients": clients,
                  "clientHarness": ({"name": "minecraft-protocol", "version": npm_package_version("minecraft-protocol"),
                                     "minecraftData": npm_package_version("minecraft-data"),
                                     "scriptSha256": hashlib.sha256((ROOT / "tools" / "w08-probe" / "paper-client" / "client.js").read_bytes()).hexdigest(),
                                     "lockSha256": digest(ROOT / "tools" / "w08-probe" / "paper-client" / "package-lock.json")}
                                    if (NODE_MODULES / "minecraft-protocol").is_dir() else None),
                  "runnerSha256": digest(pathlib.Path(__file__)), "configProfile": "Bundled DeluxeHub defaults; only update check off",
                   "errorLines": error_lines, "runDirectory": str(run)}
        if tap:
            report["slice"] = "W08-B3 direct expected-mismatch reproduction" if args.expect_keepalive_mismatch else "W08-B3 direct diagnostic"
            report["keepaliveDiagnostic"] = {"holdFirstConfigResponse": args.hold_first_config_response,
                                             "keepaliveOnly": args.keepalive_only, "events": tap.events, "errors": tap.errors,
                                             "mismatchLines": [line for line in logs if "without matching challenge" in line]}
        if args.keepalive_only:
            report["configProfile"] = "ViaVersion/ViaBackwards defaults; DeluxeHub omitted"
        if args.expect_keepalive_mismatch:
            report["scope"] = "Disposable loopback fault-injection reproduction; expected Paper listener-handoff mismatch"
        output = run / "evidence.json"
        output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"report": str(output), "passed": report["passed"], "checks": checks,
                          "errorLines": len(error_lines), "clients": clients}, indent=2))
    require(report["passed"], "Paper supplied-plugin smoke failed/incomplete; inspect evidence and paper-output.log")


if __name__ == "__main__":
    main()
