"""Build the isolated LASVCPlugin native routing candidate on the exact reviewed P."""
import argparse
import difflib
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

from prepare_native_hook import COMPILE_PINS, replace, stable_entry

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
JAVA = 'proxy/src/main/java/com/velocitypowered/proxy/connection/'
P_HASH = '23f613dbb4264197763d3c06590f4bee2a966eddaa72f3d6ed6841f884ac45c0'
SOURCES = {
    'client/ConnectedPlayer.java': 'be04f3f0d5dd7fced80e66520a95f3bd1bbe0cec39bf6a1050c4b8d79a3d2981',
    'client/AuthSessionHandler.java': '5d38c552a6b097f76d439a5f402aa6c5e866a8139f50ecc3cb5e62fedb1f706e',
    'client/HandshakeSessionHandler.java': 'ea9fb21d1f622ac526828389a4de96564273cad4e4441389f42dc06a264e9f5a',
    'client/InitialLoginSessionHandler.java': 'dda24537947a278abe996c98283cb93fcc9c7fec7e99b26368e758ca514a0aad',
    'backend/VelocityServerConnection.java': '2fb8a024e4da6da24a9e0df476df203808b7f21e1a65319165853f797710808c',
}
MARKER = 'META-INF/LASVC-NATIVE-CUTOVER-CANDIDATE.json'


def sha(data):
    return hashlib.sha256(data).hexdigest()



def connected(source):
    source = replace(source, '  private @Nullable VelocityServerConnection connectionInFlight;', '''  private @Nullable VelocityServerConnection connectionInFlight;
  private long lasTransferGeneration;''')
    source = replace(source, '''    server.getEventManager().fire(originalEvent).thenAcceptAsync(event -> {
      // There can't be any connection in flight now.''', '''    final long generation = lasTransferGeneration;
    final var connected = connectedServer;
    final var inFlight = connectionInFlight;
    final var gate = W08TransferRegistration.forServer(server);
    server.getEventManager().fire(originalEvent).thenAcceptAsync(event -> {
      if (!isActive() || connection.isClosed() || generation != lasTransferGeneration
          || connected != connectedServer || inFlight != connectionInFlight || gate == null
          || gate != W08TransferRegistration.forServer(server)
          || server.getPlayer(getUniqueId()).orElse(null) != this) return;
      // This callback still owns the same current and in-flight incarnations.''')
    source = replace(source, '''        case RedirectPlayer res -> createConnectionRequest(res.getServer(), previousConnection).connect()
                .whenCompleteAsync((status, throwable) -> {
                  if (throwable != null) {''', '''        case RedirectPlayer res -> {
          var redirect = new ConnectionRequestBuilderImpl(res.getServer(), previousConnection);
          redirect.connect().whenCompleteAsync((status, throwable) -> {
                  if (!isActive() || connection.isClosed() || redirect.generation != lasTransferGeneration
                      || W08TransferRegistration.forServer(server) != gate
                      || server.getPlayer(getUniqueId()).orElse(null) != this) return;
                  if (throwable != null) {''')
    source = replace(source, '''                }, connection.eventLoop());
        case Notify res -> {''', '''                }, connection.eventLoop());
        }
        case Notify res -> {''')
    source = replace(source, '  private final class ConnectionRequestBuilderImpl implements ConnectionRequestBuilder {', '''  void lasInitialRequest(W08TransferGate gate, W08TransferGate.InitialRoute route) {
    ConnectionRequestBuilderImpl request = new ConnectionRequestBuilderImpl(route.server(), connectedServer);
    request.dedicatedWaiting = route.waiting();
    // On the first route, policy cancellation is terminal. Only the native logic
    // for errors from a claimed gameplay socket may start a separately gated fallback.
    request.internalConnect().whenCompleteAsync((result, failure) -> {
      if (failure == null && result.isSuccessful()) return;
      if (!isActive() || connection.isClosed() || W08TransferRegistration.forServer(server) != gate
          || request.generation != lasTransferGeneration) return;
      var attempted = request.initialGameplayTransport;
      if (attempted != null && isActive() && !connection.isClosed()
          && getConnectedServer() == request.previousIncarnation && request.previousIncarnation == null
          && request.generation == lasTransferGeneration && W08TransferRegistration.forServer(server) == gate) {
        if (failure != null) {
          handleConnectionException(attempted, failure, true);
          return;
        }
        if (result.getStatus() == ConnectionRequestBuilder.Status.SERVER_DISCONNECTED && result.isSafe()) {
          var reason = result.getReasonComponent().orElse(ConnectionMessages.INTERNAL_SERVER_CONNECTION_ERROR);
          handleConnectionException(attempted, DisconnectPacket.create(reason, getProtocolVersion(), connection.getState()), true);
          return;
        }
      }
      gate.initialCancelled(this, route);
    }, connection.eventLoop());
  }

  private final class ConnectionRequestBuilderImpl implements ConnectionRequestBuilder {
    private boolean dedicatedWaiting;
    private @Nullable VelocityServerConnection previousIncarnation;
    private @Nullable RegisteredServer initialGameplayTransport;
    private long generation;''')
    start = '      return this.getInitialStatus().thenCompose(initialCheck -> {'
    end = '    private void resetIfInFlightIs'
    section = source[source.index(start):source.index(end)]
    source = replace(source, section, '''      return CompletableFuture.supplyAsync(this::selectDestination, connection.eventLoop())
          .thenCompose(result -> result);
    }

    private CompletableFuture<Impl> selectDestination() {
      if (!isActive() || connection.isClosed()) return cancelled(toConnect);
      Optional<Status> initial = checkServer(toConnect);
      if (initial.isPresent()) return completedFuture(plainResult(initial.get(), toConnect));
      previousIncarnation = getConnectedServer();
      long generation = this.generation = ++lasTransferGeneration;
      W08TransferGate gate = W08TransferRegistration.forServer(server);
      if (gate == null) return cancelled(toConnect);
      ServerPreConnectEvent event = new ServerPreConnectEvent(ConnectedPlayer.this, toConnect, previousServer);
      return server.getEventManager().fire(event).thenComposeAsync(selected -> {
        if (!(selected.getResult().getServer().orElse(null) instanceof VelocityRegisteredServer target)
            || !current(generation, gate, target)) return cancelled(toConnect);
        Optional<Status> check = checkServer(target);
        if (check.isPresent()) return completedFuture(plainResult(check.get(), target));
        var attempt = new W08TransferGate.Attempt(ConnectedPlayer.this, this, toConnect, target, dedicatedWaiting);
        return gate.authorize(attempt).handleAsync((admission, failure) -> {
          if (failure != null || admission == null) return cancelled(target);
          if (!current(generation, gate, target) || checkServer(target).isPresent()) {
            admission.cancelled();
            return cancelled(target);
          }
          VelocityServerConnection backend = new VelocityServerConnection(target, previousServer, ConnectedPlayer.this, server);
          connectionInFlight = backend;
          CompletableFuture<Impl> connecting;
          try {
            connecting = backend.connect(() -> {
              if (!current(generation, gate, target) || !admission.claim()) return false;
              if (!dedicatedWaiting) initialGameplayTransport = target;
              return true;
            });
          } catch (RuntimeException rejected) {
            connecting = CompletableFuture.failedFuture(rejected);
          }
          if (connecting == null) {
            resetIfInFlightIs(backend);
            admission.cancelled();
            return cancelled(target);
          }
          return connecting.whenCompleteAsync((result, error) -> {
            resetIfInFlightIs(backend);
            admission.settled(backend, error == null && result != null && result.isSuccessful()
                && getConnectedServer() == backend && isActive() && !connection.isClosed());
            if (!dedicatedWaiting && result != null && !result.isSuccessful() && !result.isSafe()) {
              handleConnectionException(result.getAttemptedConnection(),
                  DisconnectPacket.create(result.getReasonComponent().orElseThrow(), getProtocolVersion(), connection.getState()), false);
            }
          }, connection.eventLoop());
        }, connection.eventLoop()).thenCompose(result -> result);
      }, connection.eventLoop());
    }

    private CompletableFuture<Impl> cancelled(RegisteredServer destination) {
      return completedFuture(plainResult(Status.CONNECTION_CANCELLED, destination));
    }

    private boolean current(long generation, W08TransferGate gate, VelocityRegisteredServer destination) {
      return connection.eventLoop().inEventLoop() && isActive() && !connection.isClosed()
          && getConnectedServer() == previousIncarnation && generation == lasTransferGeneration
          && W08TransferRegistration.forServer(server) == gate
          && server.getPlayer(getUniqueId()).orElse(null) == ConnectedPlayer.this
          && server.getServer(destination.getServerInfo().getName()).orElse(null) == destination;
    }

''')
    return replace(source, '    private CompletableFuture<Optional<Status>> getInitialStatus() {\n      return CompletableFuture.supplyAsync(() -> checkServer(toConnect), connection.eventLoop());\n    }\n\n', '')


def auth(source):
    start = '      Optional<RegisteredServer> toTry = event.getInitialServer();'
    end = '      player.createConnectionRequest(toTry.get()).fireAndForget();'
    original = source[source.index(start):source.index(end) + len(end)]
    return replace(source, original, '''      if (mcConnection.isClosed()) return;
      W08TransferGate gate = W08TransferRegistration.forServer(server);
      if (gate == null) {
        player.disconnect0(Component.text("Login transfer gate unavailable"), true);
        return;
      }
      gate.initialRoute(player, event.getInitialServer().orElse(null)).whenCompleteAsync((route, failure) -> {
        if (mcConnection.isClosed()) return;
        if (failure != null || route == null || route.server() == null
            || W08TransferRegistration.forServer(server) != gate) {
          player.disconnect0(Component.text("Login route unavailable"), true);
          return;
        }
        player.lasInitialRequest(gate, route);
      }, mcConnection.eventLoop());''')


def handshake(source):
    return replace(source, '    final LoginInboundConnection lic = new LoginInboundConnection(ic);',
        '''    OriginalLogin.handshake(connection, handshake.getProtocolVersion());
    final LoginInboundConnection lic = new LoginInboundConnection(ic);''')


def login(source):
    return replace(source, '    IdentifiedKey playerKey = packet.getPlayerKey();', '''    if (!OriginalLogin.login(mcConnection, packet)) {
      mcConnection.w08Native.result("LOCAL_POLICY_DENIED", null, false);
      inbound.disconnect(Component.text("Unverified login protocol provenance"));
      return true;
    }
    IdentifiedKey playerKey = packet.getPlayerKey();''')


def backend(source):
    source = replace(source, '  public CompletableFuture<Impl> connect() {',
        '''  public @org.checkerframework.checker.nullness.qual.Nullable CompletableFuture<Impl> connect(
      java.util.function.BooleanSupplier commit) {''')
    return replace(source, '''    server.createBootstrap(proxyPlayer.getConnection().eventLoop())
        .handler(server.getBackendChannelInitializer())
        .connect(registeredServer.getServerInfo().getAddress())''', '''    var bootstrap = server.createBootstrap(proxyPlayer.getConnection().eventLoop())
        .handler(server.getBackendChannelInitializer());
    if (!commit.getAsBoolean()) return null;
    bootstrap.connect(registeredServer.getServerInfo().getAddress())''')


def build(args):
    if sha(args.proxy.read_bytes()) != P_HASH:
        raise ValueError('Reviewed P digest differs')
    annotations = (args.checker, args.annotations)
    if [sha(p.read_bytes()) for p in annotations] != list(COMPILE_PINS.values()):
        raise ValueError('Compile-only input digest differs')
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='compile-', dir=out) as temp:
        temp = Path(temp)
        classes = temp / 'classes'
        classes.mkdir()
        files, patches = [], []
        for name, edit in zip(SOURCES, (connected, auth, handshake, login, backend), strict=True):
            original = (args.source / JAVA / name).read_text(encoding='utf-8')
            if sha(original.encode()) != SOURCES[name]:
                raise ValueError(f'Reviewed source digest differs: {name}')
            modified = edit(original)
            patches.extend(difflib.unified_diff(original.splitlines(True), modified.splitlines(True),
                           fromfile='a/' + JAVA + name, tofile='b/' + JAVA + name))
            file = temp / Path(name).name
            file.write_bytes(modified.encode())
            files.append(file)
        helpers = sorted((HERE / 'native-hook' / 'transfer-p1').glob('*.java'))
        subprocess.run([str(args.java_home / 'bin' / 'javac.exe'), '-proc:none', '-encoding', 'UTF-8',
                        '-classpath', os.pathsep.join(map(str, (args.proxy, *annotations))),
                        '-d', str(classes), *map(str, (*files, *helpers))], check=True, timeout=90)
        additions = {p.relative_to(classes).as_posix(): p.read_bytes() for p in sorted(classes.rglob('*.class'))}
        patch = ''.join(patches).encode()
        metadata = {'phase': 'LASVC-NATIVE-CUTOVER', 'candidateOnly': True, 'parentSha256': P_HASH,
                    'sourceSha256': SOURCES, 'patchSha256': sha(patch),
                    'helpersSha256': {file.name: sha(file.read_bytes()) for file in helpers}, 'classes': list(additions)}
        staged = temp / 'velocity.jar'
        with zipfile.ZipFile(args.proxy) as original, zipfile.ZipFile(staged, 'w') as candidate:
            for entry in original.infolist():
                if entry.filename not in additions:
                    candidate.writestr(entry, original.read(entry))
            for name, content in additions.items():
                candidate.writestr(stable_entry(name), content)
            candidate.writestr(stable_entry(MARKER), json.dumps(metadata, sort_keys=True))
        artifact = out / 'velocity-LASVC-NATIVE-CUTOVER-CANDIDATE.jar'
        report = {**metadata, 'artifact': str(artifact), 'sha256': sha(staged.read_bytes())}
        shutil.copyfile(staged, artifact)
        (out / 'source-overlay.patch').write_bytes(patch)
        (out / 'manifest.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
        return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ('java-home', 'source', 'checker', 'annotations'):
        parser.add_argument('--' + flag, type=Path, required=True)
    parser.add_argument('--proxy', type=Path, default=ROOT / 'ref/reviewed-velocity-p.jar')
    parser.add_argument('--output', type=Path, default=ROOT / 'build/w08-probe/native-cutover')
    print(json.dumps(build(parser.parse_args()), indent=2))
