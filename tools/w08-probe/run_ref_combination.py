"""Isolated supplied-JAR login/Limbo observations, never production acceptance."""
import argparse
import json
import pathlib
import queue
import shutil
import subprocess
import threading
import time
import uuid
from inspect_artifacts import inspect
from run import ROOT, REFERENCES, digest, free_port, reference_artifact, require, NativeTargetCounter

PINS = {"limboapi-1.1.27-SNAPSHOT.jar": "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18",
        "Rememberme-1.1.jar": "4def920b110405a1ae96a8ea6f9fc81da786194967c3a488c4f8484a47787e57"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True, type=pathlib.Path)
    parser.add_argument("--velocity-reference", choices=REFERENCES, default="4.1.0-SNAPSHOT-16")
    parser.add_argument("--correlation", action="store_true", help="Probe bounded profile identity and Limbo Player continuity")
    parser.add_argument("--pre-limbo-profile", action="store_true", help="Explicitly move the base probe's profile handlers before Limbo")
    parser.add_argument("--native-hook", action="store_true", help="W08-E native source-overlay continuity experiment")
    parser.add_argument("--native-lifecycle", action="store_true", help="W08-F delivery and final registration checks")
    parser.add_argument("--native-source-build", action="store_true", help="Use prepared W08-G complete Java-source build")
    parser.add_argument("--native-admission-build", action="store_true", help="Use the separate reviewed W08-J source build")
    parser.add_argument("--native-consumer-build", action="store_true", help="Use W08-K required-local-consumer receipt build")
    args = parser.parse_args()
    require(not args.pre_limbo_profile or args.correlation, "Pre-Limbo ordering comparison requires --correlation")
    require(not args.native_hook or (args.correlation and args.velocity_reference == "4.1.0-SNAPSHOT-16"),
            "Native prototype requires snapshot16 and --correlation")
    require(not args.native_lifecycle or args.native_hook, "Native lifecycle requires --native-hook")
    require(not args.native_source_build or args.native_lifecycle, "Source build requires lifecycle fixture")
    require(not args.native_admission_build or args.native_source_build, "J requires --native-source-build")
    require(not args.native_consumer_build or (args.native_source_build and not args.native_admission_build),
            "K requires --native-source-build and excludes J selection")
    java = args.java_home / "bin" / "java.exe"
    java_version = subprocess.run([str(java), "-version"], capture_output=True, text=True, check=True).stderr.splitlines()[0]
    require('version "25' in java_version, "Use Java25 for the isolated proxy baseline")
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
            else:
                from prepare_native_source import load
                artifact, native_observer, native_manifest = load()
        else:
            from prepare_native_hook import prepare
            artifact, native_observer, native_manifest = prepare(args.java_home, args.velocity_reference, args.native_lifecycle)
    inventory = []
    for filename, expected in PINS.items():
        source = ROOT / "ref" / filename
        require(digest(source) == expected, "Reference hash changed: " + filename)
        inventory.append(inspect(source))
    run = base / ("ref-combination-" + str(uuid.uuid4()))
    plugins = run / "plugins"
    plugins.mkdir(parents=True)
    if native_observer:
        shutil.copy2(native_observer, plugins / native_observer.name)
        shutil.copy2(artifact, run / artifact.name)
        artifact = run / artifact.name
    for filename in PINS:
        shutil.copy2(ROOT / "ref" / filename, plugins / filename)
    probe = ROOT / "build" / "libs" / "LASVCPlugin-1.0-SNAPSHOT-w08-probe.jar"
    shutil.copy2(probe, plugins / probe.name)
    limbo_probe = ROOT / "build" / "libs" / "LASVCPlugin-1.0-SNAPSHOT-w08-limbo-probe.jar"
    shutil.copy2(limbo_probe, plugins / limbo_probe.name)
    metrics = plugins / "bStats"
    metrics.mkdir()
    (metrics / "config.txt").write_text("enabled=false\nserverUuid=" + str(uuid.uuid4()) + "\n")
    limbo = plugins / "limboapi"
    limbo.mkdir()
    (limbo / "config.yml").write_text('''main:
  check-for-updates: false
  prepare-min-version: '1_18_2'
  prepare-max-version: '1_18_2'
''', encoding="utf-8")
    if args.pre_limbo_profile:
        with (limbo / "config.yml").open("a", encoding="utf-8") as output:
            output.write("  pre-limbo-profile-request-plugins:\n    - 'las-w08-probe'\n")
    port = free_port()
    native_target = NativeTargetCounter() if args.native_lifecycle else None
    (run / "velocity.toml").write_text(f'''config-version = "2.8"
bind = "127.0.0.1:{port}"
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
log-player-connections = false
read-timeout = 5000
''', encoding="utf-8")
    subprocess.run([str(args.java_home / "bin" / "javac.exe"), "-d", str(run),
                    str(ROOT / "tools" / "w08-probe" / "WireClient.java")], check=True)
    records = []
    native_records = []
    captured = []
    lines = queue.Queue()
    process = subprocess.Popen([str(java), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                                 "-Xms128m", "-Xmx512m", "-Dlas.w08.probe=true",
                                  f"-Dlas.w08.native={str(args.native_hook).lower()}",
                                  f"-Dlas.w08.native.lifecycle={str(args.native_lifecycle).lower()}",
                                f"-Dlas.w08.correlation={str(args.correlation).lower()}", "-jar", str(artifact)],
                               cwd=run, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               text=True, encoding="utf-8", errors="replace")

    def capture():
        with (run / "proxy-output.log").open("w", encoding="utf-8") as log:
            for line in process.stdout:
                log.write(line)
                log.flush()
                captured.append(line.rstrip())
                lines.put(line)
                if "W08 {" in line:
                    records.append(json.loads(line[line.index("W08 {") + 4:]))
                if "W08_NATIVE {" in line:
                    native_records.append(json.loads(line[line.index("W08_NATIVE {") + 11:]))
                if "W08_DELIVERY {" in line:
                    native_records.append(json.loads(line[line.index("W08_DELIVERY {") + 13:]))
                if "W08_GUARD {" in line:
                    native_records.append(json.loads(line[line.index("W08_GUARD {") + 10:]))

    reader = threading.Thread(target=capture, daemon=True)
    reader.start()
    started = False
    clients = []
    passed = False
    try:
        deadline = time.monotonic() + 45
        while process.poll() is None and time.monotonic() < deadline:
            try:
                if "Done (" in lines.get(timeout=0.2):
                    started = True
                    break
            except queue.Empty:
                pass
        if started:
            cases = [("W08Legacy", "abort"), ("W08OffRef", "denial" if args.correlation else "offline"), ("W08OffLimbo", "limbo")]
            if args.correlation:
                cases += [("W08OffClone", "denial"), ("W08OffLate", "denial"), ("W08OffSetter", "denial"), ("W08OffRegClone", "denial"),
                           ("W08OffClose", "limbo-close"), ("W08OffDelay", "limbo-delay")]
            if args.native_lifecycle:
                cases += [("W08OffGuard", "guard"), ("W08OffName", "guard"), ("W08OffOkay", "guard")]
            for name, action in cases:
                result = subprocess.run([str(java), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", str(run),
                                         "WireClient", str(port), "758", name, "absent", action],
                                        capture_output=True, text=True, encoding="utf-8", timeout=15)
                clients.append({"name": name, "exit": result.returncode, "stdout": result.stdout, "stderr": result.stderr})
            if args.correlation:
                twins = [subprocess.Popen([str(java), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", str(run),
                                           "WireClient", str(port), "758", "W08OffTwin", "absent", "denial"],
                                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8") for _ in range(2)]
                try:
                    for twin in twins:
                        stdout, stderr = twin.communicate(timeout=15)
                        clients.append({"name": "W08OffTwin", "exit": twin.returncode, "stdout": stdout, "stderr": stderr})
                finally:
                    for twin in twins:
                        if twin.poll() is None:
                            twin.terminate()
                            twin.communicate(timeout=5)
            time.sleep(0.5)
    finally:
        if process.poll() is None:
            process.stdin.write("shutdown\n")
            process.stdin.flush()
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=10)
        reader.join(timeout=5)
        if native_target: native_target.close()
        kinds = [record["kind"] for record in records]
        checks = {
            "startup": started,
            "cleanShutdown": process.returncode == 0,
            "noProxyErrors": not any("ERROR" in line or "Exception" in line for line in captured),
            "allWireClientsCompleted": len(clients) == (14 if args.native_lifecycle else 11 if args.correlation else 3) and all(client["exit"] == 0 for client in clients),
            "limboEnterReleaseExit": all(kind in kinds for kind in ("LIMBO_REGISTER", "LIMBO_ENTER", "LIMBO_RELEASE", "LIMBO_EXIT")),
            "releaseReachesDeniedLogin": any(r["kind"] == "LOGIN" and r.get("name") == "W08OffLimbo" for r in records),
            "noBackendAttempt": "UNEXPECTED_BACKEND_ATTEMPT" not in kinds,
            "exactInventory": any(r["kind"] == "INVENTORY" and r["plugins"] ==
                                  ["las-w08-limbo-probe", "las-w08-probe", "limboapi", "rememberme", "velocity"] for r in records),
            "profileDelegateChangeObserved": {r.get("connectionClass") for r in records
                                             if r["kind"] == "PROFILE_ORIGINAL" and r.get("name") == "W08OffLimbo"} ==
                                            {"LoginInboundConnection", "InitialInboundConnection"},
        }
        ordered = [r["kind"] for r in records if r.get("name") == "W08OffLimbo"]
        checks["releasePrecedesLogin"] = "LOGIN" in ordered and "LIMBO_RELEASE" in ordered and ordered.index("LIMBO_RELEASE") < ordered.index("LOGIN")
        if args.correlation:
            if args.native_hook:
                checks["exactInventory"] = any(r["kind"] == "INVENTORY" and r["plugins"] ==
                    ["las-w08-limbo-probe", "las-w08-native-observer", "las-w08-probe", "limboapi", "rememberme", "velocity"] for r in records)
            if args.pre_limbo_profile:
                checks["profileDelegateChangeObserved"] = any(r["kind"] == "PROFILE_ORIGINAL" and
                    r.get("name") == "W08OffLimbo" and r.get("connectionClass") == "LoginInboundConnection" for r in records) and any(
                    r["kind"] == "PROFILE_LINK" and r.get("stage") == "LIMBO_POST" and
                    r.get("name") == "W08OffLimbo" and r.get("connectionClass") == "InitialInboundConnection" for r in records)
            def records_for(kind, name, stage=None):
                return [r for r in records if r["kind"] == kind and r.get("name") == name and (stage is None or r.get("stage") == stage)]
            def attempt(name):
                return records_for("PRE_LOGIN", name)[0]["attemptId"]
            checks["normalLimboPlayerContinuity"] = all(
                len(records_for("PLAYER_LINK", "W08OffLimbo", stage)) == 1 and
                records_for("PLAYER_LINK", "W08OffLimbo", stage)[0].get("attemptId") == attempt("W08OffLimbo")
                for stage in ("LIMBO_REGISTER", "PERMISSIONS", "LOGIN"))
            checks["controlledProfileCloneLinked"] = any(r.get("attemptId") == attempt("W08OffClone")
                for r in records_for("PLAYER_LINK", "W08OffClone", "LOGIN"))
            checks["postProfileDelegateBridge"] = any(r.get("attemptId") == attempt("W08OffLimbo") and
                r.get("source") == "PROFILE_IDENTITY" and r.get("connectionClass") == "InitialInboundConnection"
                for r in records_for("PROFILE_LINK", "W08OffLimbo"))
            checks["closedWaitingNeverReachesLogin"] = not records_for("LOGIN", "W08OffClose") and bool(records_for("LIMBO_ENTER", "W08OffClose"))
            checks["delayedWaitingNeverRevivesAttempt"] = bool(records_for("LOGIN", "W08OffDelay")) and all(
                r.get("attemptId") is None for r in records_for("PLAYER_LINK", "W08OffDelay", "LOGIN"))
            checks["sameNameTwinAttemptsDistinct"] = len(records_for("PRE_LOGIN", "W08OffTwin")) == 2 and len({
                r["attemptId"] for r in records_for("PRE_LOGIN", "W08OffTwin")}) == 2
            checks["sameNameTwinPlayerLinksDistinct"] = len(records_for("PLAYER_LINK", "W08OffTwin", "LOGIN")) == 2 and {
                r.get("attemptId") for r in records_for("PLAYER_LINK", "W08OffTwin", "LOGIN")} == {
                r["attemptId"] for r in records_for("PRE_LOGIN", "W08OffTwin")}
            twin_order = [r for r in records if r.get("name") == "W08OffTwin"]
            checks["sameNameTwinsOverlapBeforeRefusal"] = len(records_for("PLAYER_LINK", "W08OffTwin", "TWIN_HOLD")) == 2 and all(
                r.get("stage") != "LOGIN" for r in twin_order[:1 + max(
                    (i for i, r in enumerate(twin_order) if r.get("stage") == "TWIN_HOLD"), default=-1)])
            checks["sameNameTwinUuidIdentical"] = len(records_for("LOGIN", "W08OffTwin")) == 2 and len({
                r["uuid"] for r in records_for("LOGIN", "W08OffTwin")}) == 1
            checks["profileReplacedAfterPlayerBridgeKeepsLink"] = any(r.get("attemptId") == attempt("W08OffLate")
                for r in records_for("PLAYER_LINK", "W08OffLate", "LOGIN"))
            checks["preRegistrationCloneRemainsUnlinked"] = all(
                len(records_for("PLAYER_LINK", "W08OffRegClone", stage)) == 1 and
                records_for("PLAYER_LINK", "W08OffRegClone", stage)[0].get("attemptId") is None
                for stage in ("LIMBO_REGISTER", "PERMISSIONS", "LOGIN"))
            checks["publicPropertiesCloneKeepsPlayerLink"] = any(r.get("attemptId") == attempt("W08OffSetter") and
                r.get("source") == "PLAYER_IDENTITY" and not r.get("sameProfileObject") for r in records_for("PLAYER_LINK", "W08OffSetter", "LOGIN"))
        if args.native_hook:
            accesses = [r for r in native_records if r["kind"] == "ACCESSOR"]
            pre = [r for r in accesses if r["stage"] == "PRE"]
            handles = [r.get("snapshot", {}).get("handle") for r in pre]
            checks["nativePerConnectionHandle"] = len(handles) == (14 if args.native_lifecycle else 11) and None not in handles and len(set(handles)) == len(handles)
            checks["nativeLimboDelegateAndPlayerContinuity"] = all(
                any(r["stage"] == stage and r.get("snapshot", {}).get("handle") == item["snapshot"]["handle"]
                    for r in accesses if r["name"] == item["name"])
                for item in pre if item["name"] in ("W08OffLimbo", "W08OffRegClone", "W08OffDelay", "W08OffSetter", "W08OffLate")
                for stage in ("PROFILE", "PERMISSIONS", "LOGIN"))
            checks["nativeTwinHandlesStayDistinct"] = len({r["snapshot"]["handle"] for r in accesses
                if r["name"] == "W08OffTwin" and r["stage"] == "LOGIN"}) == 2
            checks["nativeSingleResultAndClosure"] = all(
                len([r for r in native_records if r["kind"] == "CLOSED" and r["snapshot"]["handle"] == handle]) == 1 and
                len([r for r in native_records if r["kind"] == "RESULT" and r["snapshot"]["handle"] == handle]) ==
                (0 if item["name"] == "W08Legacy" else 1)
                for item, handle in zip(pre, handles))
            checks["nativeOriginalEvidenceSurvivesUnknownClone"] = any(r["stage"] == "LOGIN" and r["name"] == "W08OffRegClone"
                and r["snapshot"].get("outcome") == "OFFLINE_ESTABLISHED" and r["snapshot"].get("originalUuid") == r.get("finalUuid")
                for r in accesses)
            if args.native_lifecycle:
                # Exactly one same-identity positive control reaches a refused target, never TCP.
                del checks["noBackendAttempt"]
                checks["onlyPositiveControlTargetRefusedNoTcp"] = kinds.count("UNEXPECTED_BACKEND_ATTEMPT") == 1 and native_target.connections == 0
                summary = next((r for r in native_records if r["kind"] == "SHUTDOWN_DELIVERY"), {})
                checks["nativeDeliveryDrained"] = summary.get("healthy") is True and summary.get("drained") is True and summary.get("produced") == summary.get("delivered") and summary.get("remainingTracked") == 0
                checks["nativeGuardRefusesIdentityChanges"] = True
                checks["nativeGuardAcceptsSameIdentityClone"] = True
                for name in ("W08OffGuard", "W08OffName", "W08OffOkay"):
                    handle = next(r["snapshot"]["handle"] for r in pre if r["name"] == name)
                    guards = [r for r in native_records if r["kind"] == "REGISTRATION_GUARD" and r["handle"] == handle]
                    targets = [r for r in native_records if r["kind"] == "TARGET_REFUSED" and r["snapshot"]["handle"] == handle]
                    if name == "W08OffOkay":
                        checks["nativeGuardAcceptsSameIdentityClone"] = len(guards) == 1 and guards[0]["allowed"] and len(targets) == 1
                    else:
                        checks["nativeGuardRefusesIdentityChanges"] &= len(guards) == 1 and not guards[0]["allowed"] and guards[0]["reason"] == "IDENTITY_MISMATCH" and not targets
        passed = all(checks.values())
        report = {"scope": "Supplied JAR boot/login smoke only; full waiting/provider acceptance open",
                  "slice": "W08-B1", "passed": passed, "checks": checks, "java": java_version,
                   "velocity": REFERENCES[args.velocity_reference], "artifacts": inventory, "started": started,
                   "runtimeSha256": digest(artifact),
                  "proxyExit": process.returncode, "probeSha256": digest(probe), "limboProbeSha256": digest(limbo_probe),
                  "driverSha256": digest(ROOT / "tools" / "w08-probe" / "WireClient.java"),
                  "runnerSha256": digest(pathlib.Path(__file__)), "clients": clients,
                  "observations": records, "errors": [line for line in captured if "ERROR" in line or "Exception" in line]}
        if args.correlation:
            report["slice"] = "W08-C profile identity experiment"
            report["explicitPreLimboProfile"] = args.pre_limbo_profile
            report["scope"] = "Bounded public object-identity experiment; no official auth, connection registration, backend or product retry policy"
        if args.native_hook:
            report["slice"] = "W08-E native source-overlay Limbo continuity"
            report["scope"] = "Throwaway snapshot16 native source overlay plus original reference plugins; no supported ABI or production acceptance"
            report["nativePrototype"] = {"manifest": native_manifest, "observations": native_records,
                "scope": "Experimental proxy overlay with unmodified supplied reference plugins; no supported ABI claim"}
            if args.native_lifecycle:
                report["slice"] = "W08-F native lifecycle and registration Limbo experiment"
                report["nativePrototype"]["delivery"] = summary
                report["nativePrototype"]["backendTcpConnections"] = native_target.connections
            if args.native_source_build: report['slice'] = 'W08-G complete Java-source Limbo regression'
            if args.native_admission_build:
                report['slice'] = 'W08-J native admission Limbo regression'
                report['scope'] = 'Experimental full Java-source J proxy; original reference plugins, no provider acceptance'
                report['nativePrototype']['scope'] = 'J full Java-source proxy, not a class overlay; unmodified reference plugins'
            if args.native_consumer_build:
                report['slice'] = 'W08-K required-local-consumer Limbo regression'
                report['scope'] = 'Experimental K source proxy with local receipts; no remote/business admission'
                report['nativePrototype']['scope'] = 'K full Java-source proxy with original reference plugins'
        output = run / "evidence.json"
        output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"report": str(output), "passed": passed, "checks": checks, "errorLines": len(report["errors"]),
                          "clients": clients}, indent=2))
    require(passed, "Supplied combination has incomplete or failed checks; inspect evidence")


if __name__ == "__main__":
    main()
