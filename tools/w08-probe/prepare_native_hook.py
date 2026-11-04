"""THROWAWAY W08-E: compile pinned source overlays into a separate experimental proxy.

Not a complete Velocity source build, distribution or supported API. Original JARs stay read-only.
Downloaded GPL/MIT sources and modified copies keep their notices under ignored build/.
"""
import argparse
import difflib
import json
import os
import pathlib
import shutil
import subprocess
import urllib.request
import zipfile
from run import ROOT, REFERENCES, digest, reference_artifact, require

PROXY = "proxy/src/main/java/com/velocitypowered/proxy/"
API = "api/src/main/java/com/velocitypowered/api/"
PATHS = [API + "proxy/InboundConnection.java", PROXY + "connection/MinecraftConnection.java",
         PROXY + "connection/client/InitialInboundConnection.java", PROXY + "connection/client/LoginInboundConnection.java",
         PROXY + "connection/client/ConnectedPlayer.java", PROXY + "connection/client/InitialLoginSessionHandler.java"]
SOURCE_PINS = dict(zip(PATHS, (
    "399b6d55e79aa085e16217f2af433fc8b2066554f407af967dc04ec729a60333",
    "08cd5ebb79ab40741da5c1c2b434614b13bca269a68c94543994702ac6a33f13",
    "af161cae85d2b101aecbfca932c2f58bdd8549bf03a51130e6390dc2553a69a2",
    "896d95e310d1ecd3201366422fdc085d480809611ae3901d12c3580aec482fd1",
    "983e6f59a49434c65d95a2f0ffff00246ce75b87b3ed06bad3cc82e4d173e682",
    "a8310c858231289f6b79483ce0ab01e13bf86568df92a83ff728bc0fbccfda3d")))
SOURCE_PINS[PROXY + "VelocityServer.java"] = "c83f307578985b07ae70f3af5b27d265bf8d352b0b473c35c863490e33e7a3fb"
COMPILE_PINS = {
    "org/checkerframework/checker-qual/3.53.0/checker-qual-3.53.0.jar": "7ca002815d92fad79e966b375c2ee7b2b4bf953024bc9a5d5e0c59df13ff5af8",
    "org/jetbrains/annotations/26.0.2-1/annotations-26.0.2-1.jar": "2037be378980d3ba9333e97955f3b2cde392aa124d04ca73ce2eee6657199297"}


def stable_entry(name):
    info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    return info


def replace(source, old, new):
    require(source.count(old) == 1, "Native source anchor count differs: " + old[:100])
    return source.replace(old, new, 1)


def modify(path, source, lifecycle=False):
    if path.endswith("/VelocityServer.java"):
        # Match the executable's existing bStats relocation; no metrics behavior change.
        source = replace(source, "import org.bstats.MetricsBase;", "import com.velocitypowered.proxy.bstats.MetricsBase;")
        source = replace(source, "  private final ConnectionManager cm;", """  private final ConnectionManager cm;
  public final com.velocitypowered.proxy.connection.W08NativeDelivery w08Delivery;""")
        source = replace(source, "    cm = new ConnectionManager(this);", """    cm = new ConnectionManager(this);
    w08Delivery = new com.velocitypowered.proxy.connection.W08NativeDelivery(this);""")
        source = replace(source, "        eventManager.fire(new ProxyShutdownEvent()).join();", """        System.out.println("W08_DELIVERY " + GENERAL_GSON.toJson(w08Delivery.shutdown()));
        eventManager.fire(new ProxyShutdownEvent()).join();""")
        source = replace(source, "  public boolean registerConnection(ConnectedPlayer connection) {", """  public boolean registerConnection(ConnectedPlayer connection) {
    // W08-F: health latch and registration commit serialize against delivery failure.
    synchronized (w08Delivery) {
    if (!connection.getConnection().w08Native.allowRegistration(connection)) return false;""")
        source = replace(source, "    return true;\n  }\n\n  /**\n   * Unregisters the given player", """    return true;
    }
  }

  /**
   * Unregisters the given player""")
        return source
    if path.endswith("/InboundConnection.java"):
        source = replace(source, "public interface InboundConnection {", """public interface InboundConnection {

  // W08-E THROWAWAY: null means this implementation has not integrated the native handle.
  default W08NativeSnapshot w08NativeSnapshot() { return null; }
""")
    elif path.endswith("/MinecraftConnection.java"):
        source = replace(source, "  private final Channel channel;", """  private final Channel channel;
  // W08-E THROWAWAY connection-owned state; never a LASLOG connection ID.
  public final W08NativeObservation w08Native = new W08NativeObservation(this);""")
        source = replace(source, "  public void channelInactive(ChannelHandlerContext ctx) throws Exception {",
                         "  public void channelInactive(ChannelHandlerContext ctx) throws Exception {\n    w08Native.closed();")
        source = replace(source, "    if (ctx.channel().isActive()) {", """    if (ctx.channel().isActive()) {
      w08Native.cause(cause instanceof ReadTimeoutException ? "READ_TIMEOUT" : "PROTOCOL_OR_TRANSPORT_ERROR");""")
        source = replace(source, "  public void closeWith(Object msg) {", "  public void closeWith(Object msg) {\n    w08Native.cause(\"LOCAL_CLOSE_WITH\");")
        source = replace(source, "  public void close(boolean markKnown) {", "  public void close(boolean markKnown) {\n    if (markKnown) w08Native.cause(\"LOCAL_CLOSE\");")
    elif path.endswith("/InitialLoginSessionHandler.java"):
        source = replace(source, "    this.currentState = LoginState.LOGIN_PACKET_RECEIVED;", """    this.currentState = LoginState.LOGIN_PACKET_RECEIVED;
    mcConnection.w08Native.login();""")
        source = replace(source, "      if (disconnectReason.isPresent()) {", """      if (disconnectReason.isPresent()) {
        mcConnection.w08Native.result("LOCAL_POLICY_DENIED", null, false);""")
        source = replace(source, "          } else {\n            mcConnection.setActiveSessionHandler(StateRegistry.LOGIN,", """          } else {
            mcConnection.w08Native.result("OFFLINE_ESTABLISHED", GameProfile.forOfflinePlayer(login.getUsername()), false);
            mcConnection.setActiveSessionHandler(StateRegistry.LOGIN,""")
        source = replace(source, '          throw new IllegalStateException("Invalid client public signature.");',
                         '          mcConnection.w08Native.result("CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", null, false);\n          throw new IllegalStateException("Invalid client public signature.");')
        source = replace(source, '          throw new IllegalStateException("Unable to successfully decrypt the verification token.");',
                         '          mcConnection.w08Native.result("CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", null, false);\n          throw new IllegalStateException("Unable to successfully decrypt the verification token.");')
        source = replace(source, "            if (throwable != null) {", """            if (throwable != null) {
              mcConnection.w08Native.result("SESSION_TRANSPORT_ERROR", null, false);""")
        source = replace(source, "              final GameProfile profile = GENERAL_GSON.fromJson(response.body(),\n                  GameProfile.class);", """              final GameProfile profile;
              try {
                profile = GENERAL_GSON.fromJson(response.body(), GameProfile.class);
              } catch (RuntimeException w08InvalidResponse) {
                mcConnection.w08Native.result("SESSION_RESPONSE_INVALID", null, false);
                throw w08InvalidResponse;
              }
              boolean w08KeyAccepted = true;""")
        source = replace(source, "                if (!key.internalAddHolder(profile.getId())) {", """                if (!key.internalAddHolder(profile.getId())) {
                  w08KeyAccepted = false;
                  mcConnection.w08Native.result("CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", null, false);""")
        source = replace(source, "              // All went well, initialize the session.", """              // W08-E: observe original native evidence, before AuthSessionHandler fires mutable profiles.
              if (w08KeyAccepted) mcConnection.w08Native.result(
                  profile != null && profile.getId() != null && profile.getName() != null
                      ? "SESSION_VERIFIED" : "SESSION_RESPONSE_INVALID", profile, true);
              // All went well, initialize the session.""")
        source = replace(source, "            } else if (response.statusCode() == 204) {", """            } else if (response.statusCode() == 204) {
              mcConnection.w08Native.result("SESSION_JOIN_NOT_CONFIRMED", null, false);""")
        source = replace(source, "              // Something else went wrong", """              mcConnection.w08Native.result(response.statusCode() == 429 ? "SESSION_SERVICE_RATE_LIMITED" : "SESSION_SERVICE_UNAVAILABLE", null, false);
              // Something else went wrong""")
        source = replace(source, "    } catch (GeneralSecurityException e) {", """    } catch (GeneralSecurityException e) {
      mcConnection.w08Native.result("CLIENT_PROTOCOL_OR_CRYPTO_REJECTED", null, false);""")
    else:
        access = "delegate.getConnection()" if path.endswith("/LoginInboundConnection.java") else "connection"
        source = replace(source, "  @Override\n  public InetSocketAddress getRemoteAddress() {", f"""  @Override
  public com.velocitypowered.api.proxy.W08NativeSnapshot w08NativeSnapshot() {{
    return {access}.w08Native.snapshot();
  }}

  @Override
  public InetSocketAddress getRemoteAddress() {{""")
    return source


def prepare(java_home, reference, lifecycle=False):
    require(reference == "4.1.0-SNAPSHOT-16", "W08-E first prototype supports only the exact snapshot16 reference")
    base = ROOT / "build" / "w08-probe"
    base.mkdir(parents=True, exist_ok=True)
    original = reference_artifact(base, reference)
    revision = REFERENCES[reference]["source"]
    output = base / ("native-lifecycle-snapshot16" if lifecycle else "native-hook-snapshot16")
    upstream = output / "upstream"
    generated = output / "sources"
    classes = output / "classes"
    if classes.exists():
        shutil.rmtree(classes)  # Only this generated prototype's compiler output, never refs/source inputs.
    for folder in (upstream, generated, classes):
        folder.mkdir(parents=True, exist_ok=True)
    # Source-only annotations omitted from the official executable JAR. Kept out of the overlay.
    annotations = output / "compile-only"
    annotations.mkdir(exist_ok=True)
    compile_only = []
    compile_pins = dict(COMPILE_PINS)
    if lifecycle:
        compile_pins["com/github/spotbugs/spotbugs-annotations/4.9.8/spotbugs-annotations-4.9.8.jar"] = "6f69d6fe9c55a54dcb30e87d8fa2d5f52246af50d7a3445246d9539ef221be1c"
    for coordinate, expected in compile_pins.items():
        jar = annotations / coordinate.rsplit("/", 1)[1]
        url = "https://repo.maven.apache.org/maven2/" + coordinate
        if not jar.exists():
            with urllib.request.urlopen(url, timeout=60) as response:
                jar.write_bytes(response.read())
        require(digest(jar) == expected, "Compile-only annotation checksum mismatch")
        compile_only.append(jar)
    sources = []
    pins = []
    patches = []
    for path in [*PATHS, *([PROXY + "VelocityServer.java"] if lifecycle else [])]:
        target = upstream / path
        target.parent.mkdir(parents=True, exist_ok=True)
        url = f"https://raw.githubusercontent.com/PaperMC/Velocity/{revision}/{path}"
        if not target.exists():
            with urllib.request.urlopen(url, timeout=60) as response:
                target.write_bytes(response.read())
        require(digest(target) == SOURCE_PINS.get(path), "Pinned upstream source digest differs: " + path + " " + digest(target))
        text = target.read_text(encoding="utf-8")
        edited = modify(path, text, lifecycle)
        relative = path.split("src/main/java/", 1)[1]
        destination = generated / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_text(edited, encoding="utf-8")
        sources.append(destination)
        pins.append({"path": path, "revision": revision, "sha256": digest(target), "modifiedSha256": digest(destination)})
        patches.extend(difflib.unified_diff(text.splitlines(True), edited.splitlines(True), fromfile="a/" + path, tofile="b/" + path))
    template = ROOT / "tools" / "w08-probe" / "native-hook"
    runtime_templates = [("W08NativeSnapshot.java", "com/velocitypowered/api/proxy"),
                               ("W08NativeObservationEvent.java", "com/velocitypowered/api/event/connection"),
                               ("W08NativeObservation.java", "com/velocitypowered/proxy/connection")]
    if lifecycle:
        runtime_templates.append(("W08NativeDelivery.java", "com/velocitypowered/proxy/connection"))
    for filename, package in runtime_templates:
        destination = generated / package / filename
        destination.parent.mkdir(parents=True, exist_ok=True)
        origin = template / "lifecycle" / filename if lifecycle and filename in ("W08NativeObservation.java", "W08NativeDelivery.java") else template / filename
        shutil.copy2(origin, destination)
        sources.append(destination)
    (output / "source-overlay.patch").write_text("".join(patches), encoding="utf-8")
    subprocess.run([str(java_home / "bin" / "javac.exe"), "-J-Duser.language=en", "-proc:none", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, [original, *compile_only])),
                    "-d", str(classes), *map(str, sources)], check=True, timeout=90)
    label = "W08-F" if lifecycle else "W08-E"
    patched = output / f"velocity-{label}-THROWAWAY.jar"
    additions = {str(path.relative_to(classes)).replace("\\", "/"): path for path in sorted(classes.rglob("*.class"))}
    marker_name = f"META-INF/{label}-THROWAWAY.json"
    with zipfile.ZipFile(original) as source, zipfile.ZipFile(patched, "w", zipfile.ZIP_DEFLATED) as destination:
        for item in source.infolist():
            if item.filename == "META-INF/MANIFEST.MF":
                # Keep launcher/native-access entries, visibly distinguish this experimental artifact.
                metadata = source.read(item.filename).decode("utf-8")
                metadata = replace(metadata, "Implementation-Title: Velocity", f"Implementation-Title: Velocity {label} THROWAWAY")
                metadata = replace(metadata, "Implementation-Version: 4.1.0-SNAPSHOT (git-00759e52-b16)",
                                   f"Implementation-Version: {label}-THROWAWAY snapshot16")
                metadata = replace(metadata, "\r\n\r\n", "\r\nW08-Prototype-Only: true\r\n\r\n")
                destination.writestr(stable_entry(item.filename), metadata.encode("utf-8"))
            elif item.filename not in additions:
                destination.writestr(item, source.read(item.filename))
        for name, path in additions.items():
            destination.writestr(stable_entry(name), path.read_bytes())
        destination.writestr(stable_entry(marker_name), json.dumps({
            "scope": f"{label} THROWAWAY class overlay. Not an official or deployable Velocity distribution.",
            "originalSha256": digest(original), "baseRevision": revision,
            "replacedClasses": sorted(additions)}, indent=2))
    observer_classes = output / "observer-classes"
    if observer_classes.exists():
        shutil.rmtree(observer_classes)
    observer_classes.mkdir(exist_ok=True)
    observer_source = template / "lifecycle" / "W08NativeObserver.java" if lifecycle else template / "W08NativeObserver.java"
    subprocess.run([str(java_home / "bin" / "javac.exe"), "-J-Duser.language=en", "-proc:none", "-encoding", "UTF-8", "-cp", str(patched),
                    "-d", str(observer_classes), str(observer_source)], check=True, timeout=60)
    observer = output / "w08-native-observer.jar"
    with zipfile.ZipFile(observer, "w", zipfile.ZIP_DEFLATED) as jar:
        for path in sorted(observer_classes.rglob("*.class")):
            jar.writestr(stable_entry(str(path.relative_to(observer_classes)).replace("\\", "/")), path.read_bytes())
        jar.writestr(stable_entry("velocity-plugin.json"), json.dumps({"id": "las-w08-native-observer", "version": label.lower() + "-throwaway",
                       "name": "W08 native THROWAWAY", "main": "com.las.w08native.W08NativeObserver"}))
    require(digest(original) == REFERENCES[reference]["sha256"], "Original proxy was modified")
    with zipfile.ZipFile(original) as before, zipfile.ZipFile(patched) as after:
        changed = {name for name in before.namelist() if before.read(name) != after.read(name)}
        require(changed <= additions.keys() | {"META-INF/MANIFEST.MF"}, "Unexpected original archive entry changed")
        require(set(after.namelist()) - set(before.namelist()) <= additions.keys() | {marker_name}, "Unexpected overlay archive entry added")
    for suffix in ("", "-all"):
        with zipfile.ZipFile(ROOT / "build" / "libs" / f"LASVCPlugin-1.0-SNAPSHOT{suffix}.jar") as normal:
            require(not any("W08Native" in name or name.startswith("com/las/w08native/") for name in normal.namelist()),
                    "Native prototype leaked into ordinary plugin")
    manifest = {"scope": "Throwaway class overlay, not complete source build or supported API", "reference": reference,
                "originalSha256": digest(original), "patchedSha256": digest(patched), "observerSha256": digest(observer),
                "generatorSha256": digest(pathlib.Path(__file__)), "sourceInputs": pins, "replacedClasses": sorted(additions),
                "metadataEntries": ["META-INF/MANIFEST.MF", marker_name],
                "compileOnly": [{"filename": path.name, "sha256": digest(path)} for path in compile_only],
                "templateHashes": {str(path.relative_to(template)): digest(path) for path in template.rglob("*.java")},
                "lifecyclePrototype": lifecycle}
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return patched, observer, manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", required=True, type=pathlib.Path)
    parser.add_argument("--verify-rebuild", action="store_true", help="Recompile twice and require identical prototype/observer hashes")
    parser.add_argument("--lifecycle", action="store_true", help="Compile W08-F delivery/registration experiment instead of E")
    args = parser.parse_args()
    proxy, observer, manifest = prepare(args.java_home, "4.1.0-SNAPSHOT-16", args.lifecycle)
    if args.verify_rebuild:
        _, _, rebuilt = prepare(args.java_home, "4.1.0-SNAPSHOT-16", args.lifecycle)
        require(manifest["patchedSha256"] == rebuilt["patchedSha256"] and manifest["observerSha256"] == rebuilt["observerSha256"],
                "Prototype same-input rebuild is not byte-identical")
    print(json.dumps({"proxy": str(proxy), "observer": str(observer), "sameInputRebuildVerified": args.verify_rebuild,
                      "manifest": manifest}, indent=2))
