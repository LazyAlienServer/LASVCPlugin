// THROWAWAY W08-L: loopback collector protocol, never LASLOG business registration/admission.
package com.las.w08facts;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.W08NativeReceipt;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

public final class W08FactBridge {
    private static final String PROTOCOL = "w08-l-native-facts-v1";
    private final ProxyServer proxy;
    private final Logger logger;
    private final Gson gson = new GsonBuilder().serializeNulls().create();
    private final UUID producer = UUID.randomUUID();
    private final URI endpoint = URI.create(System.getProperty("las.w08.factbridge.endpoint"));
    private final Path control = Path.of(System.getProperty("las.w08.factbridge.control"));
    private final String credential = System.getenv("W08_L_FIXTURE_A");
    private final long timeout = Long.getLong("las.w08.factbridge.timeoutMs", 500L);
    private final HttpClient http;
    private final Map<UUID, Stream> streams = new ConcurrentHashMap<>();
    private final Map<UUID, Operation> operations = new ConcurrentHashMap<>();
    private final Map<String, Operation> facts = new ConcurrentHashMap<>();
    private final AtomicBoolean reconciled = new AtomicBoolean();
    private com.velocitypowered.api.scheduler.ScheduledTask poll;

    private static final class Stream {
        final UUID handle;
        final CompletableFuture<String> registered;
        Stream(UUID handle, CompletableFuture<String> registered) { this.handle = handle; this.registered = registered; }
    }
    private static final class Operation {
        final UUID id;
        final UUID handle;
        final String type, body, digest, streamId, kind;
        final long sequence;
        volatile String state = "PREPARED";
        Operation(UUID id, UUID handle, String type, String body, String digest, String streamId, long sequence, String kind) {
            this.id = id; this.handle = handle; this.type = type; this.body = body; this.digest = digest;
            this.streamId = streamId; this.sequence = sequence; this.kind = kind;
        }
    }

    @Inject public W08FactBridge(ProxyServer proxy, Logger logger) {
        if (!Boolean.getBoolean("las.w08.factbridge.fixture") || !"http".equals(endpoint.getScheme())
                || !"127.0.0.1".equals(endpoint.getHost()) || !"/__w08_l".equals(endpoint.getPath())
                || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                || credential == null || !credential.startsWith("w08-l-fixture-") || credential.contains("\r") || credential.contains("\n")
                || !control.isAbsolute() || !Files.isDirectory(control) || timeout < 100 || timeout > 3000) {
            throw new IllegalStateException("W08-L isolated loopback fixture inputs required");
        }
        this.proxy = proxy;
        this.logger = logger;
        http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeout)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Subscribe public void initialize(ProxyInitializeEvent event) {
        proxy.registerW08RequiredConsumer(this, this::accept);
        poll = proxy.getScheduler().buildTask(this, () -> {
            if (!Files.isRegularFile(control.resolve("reconcile")) || !reconciled.compareAndSet(false, true)) return;
            CompletableFuture<?>[] reads = operations.values().stream().map(this::reconcile).toArray(CompletableFuture[]::new);
            CompletableFuture.allOf(reads).whenComplete((unused, failure) -> emit("RECONCILIATION_COMPLETE", "operations", reads.length));
        }).repeat(Duration.ofMillis(50)).schedule();
        emit("INVENTORY", "producerInstanceId", producer, "plugins", proxy.getPluginManager().getPlugins().stream()
                .map(plugin -> plugin.getDescription().getId()).sorted().toList());
    }

    @Subscribe public void pre(PreLoginEvent event) {
        if (!event.getUsername().matches("W08L[A-Za-z0-9]{1,12}")) {
            event.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text("W08-L only"))); return;
        }
        event.setResult(event.getUsername().startsWith("W08LOff") ? PreLoginEvent.PreLoginComponentResult.forceOfflineMode()
                : PreLoginEvent.PreLoginComponentResult.forceOnlineMode());
        emit("PRE", "name", event.getUsername(), "snapshot", event.getConnection().w08NativeSnapshot());
    }
    @Subscribe public void login(LoginEvent event) { emit("LOGIN", "name", event.getPlayer().getUsername()); }
    @Subscribe public void target(ServerPreConnectEvent event) {
        emit("TARGET_REFUSED", "name", event.getPlayer().getUsername(), "snapshot", event.getPlayer().w08NativeSnapshot());
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        event.getPlayer().disconnect(Component.text("W08-L independent target refusal"));
    }

    private CompletionStage<W08NativeReceipt> accept(W08NativeObservationEvent event) {
        emit("CONSUMER_ENTER", "eventKind", event.kind(), "snapshot", event.snapshot());
        UUID handle = event.snapshot().handle();
        Stream stream = streams.get(handle);
        if (stream == null) {
            if (streams.size() >= 128) throw new IllegalStateException("W08-L bounded stream capacity");
            UUID key = UUID.randomUUID();
            JsonObject body = common(key, handle);
            Operation registration = operation(key, handle, "REGISTER", body, null, 0, null);
            stream = new Stream(handle, post(registration, "/native-streams").thenApply(data -> value(data, "nativeStreamId")));
            streams.put(handle, stream);
        }
        return stream.registered.thenCompose(streamId -> {
            String factKey = handle + ":" + event.snapshot().sequence() + ":" + event.kind();
            if (facts.containsKey(factKey)) throw new IllegalStateException("W08-L duplicate local native callback");
            UUID key = UUID.randomUUID();
            JsonObject body = common(key, handle);
            body.addProperty("nativeStreamId", streamId);
            body.addProperty("nativeSequence", event.snapshot().sequence());
            body.addProperty("kind", event.kind());
            body.addProperty("outcome", event.snapshot().outcome());
            body.addProperty("online", event.snapshot().online());
            body.addProperty("closed", event.snapshot().closed());
            body.addProperty("originalUuid", event.snapshot().originalUuid() == null ? null : event.snapshot().originalUuid().toString());
            body.addProperty("originalExactName", event.snapshot().originalName());
            body.addProperty("closeCause", event.closeCause());
            Operation operation = operation(key, handle, "FACT", body, streamId, event.snapshot().sequence(), event.kind());
            facts.put(factKey, operation);
            return post(operation, "/native-streams/" + streamId + "/facts").thenApply(data ->
                    new W08NativeReceipt(handle, event.snapshot().sequence(), event.kind()));
        });
    }

    private JsonObject common(UUID key, UUID handle) {
        var body = new JsonObject();
        body.addProperty("protocol", PROTOCOL);
        body.addProperty("operationId", key.toString());
        body.addProperty("producerInstanceId", producer.toString());
        body.addProperty("nativeHandle", handle.toString());
        return body;
    }
    private Operation operation(UUID key, UUID handle, String type, JsonObject body, String stream, long sequence, String kind) {
        if (operations.size() >= 512) throw new IllegalStateException("W08-L bounded operation capacity");
        String raw = gson.toJson(body);
        String digest;
        try { digest = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception impossible) { throw new IllegalStateException("W08-L SHA-256 unavailable"); }
        Operation operation = new Operation(key, handle, type, raw, digest, stream, sequence, kind);
        operations.put(key, operation);
        emit("OP_PREPARED", "operationId", key, "operationType", type, "payloadSha256", digest, "nativeHandle", handle);
        return operation;
    }

    private CompletableFuture<JsonObject> post(Operation operation, String path) {
        operation.state = "SENT";
        var request = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofMillis(timeout))
                .header("Authorization", "Bearer " + credential).header("Content-Type", "application/json")
                .header("Idempotency-Key", operation.id.toString())
                .POST(HttpRequest.BodyPublishers.ofString(operation.body, StandardCharsets.UTF_8)).build();
        return send(request).handle((response, failure) -> {
            if (failure != null) {
                operation.state = "UNCONFIRMED_TRANSPORT";
                emitState(operation);
                throw new IllegalStateException("W08-L transport outcome unconfirmed");
            }
            if (response.statusCode() != (operation.type.equals("REGISTER") ? 201 : 200)) {
                operation.state = "UNCONFIRMED_HTTP_" + response.statusCode();
                emitState(operation);
                throw new IllegalStateException("W08-L no exact accepted receipt");
            }
            try {
                JsonObject data = validate(response, operation);
                operation.state = "COLLECTOR_ACKNOWLEDGED";
                emitState(operation);
                return data;
            } catch (RuntimeException invalid) {
                operation.state = "UNCONFIRMED_INVALID_RECEIPT";
                emitState(operation);
                throw new IllegalStateException("W08-L receipt reference invalid");
            }
        });
    }

    private CompletableFuture<Void> reconcile(Operation operation) {
        var request = HttpRequest.newBuilder(URI.create(endpoint + "/receipts/" + operation.id)).timeout(Duration.ofMillis(timeout))
                .header("Authorization", "Bearer " + credential).GET().build();
        return send(request).handle((response, failure) -> {
            String observation = "READ_UNAVAILABLE";
            if (failure == null && response.statusCode() == 404) observation = "NOT_OBSERVED";
            else if (failure == null && response.statusCode() == 200) {
                try { validate(response, operation); observation = "REMOTE_RECORD_OBSERVED"; }
                catch (RuntimeException invalid) { observation = "INVALID_READ_RECEIPT"; }
            }
            // Diagnostic only: never completes/replaces a submission future or native receipt.
            emit("RECONCILIATION", "operationId", operation.id, "operationType", operation.type,
                    "observation", observation, "submissionState", operation.state);
            return null;
        });
    }

    private JsonObject validate(HttpResponse<String> response, Operation operation) {
        if (!response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
            throw new IllegalStateException("W08-L JSON receipt required");
        }
        var reader = new JsonReader(new StringReader(response.body()));
        reader.setStrictness(Strictness.STRICT);
        JsonObject envelope = JsonParser.parseReader(reader).getAsJsonObject();
        try { if (reader.peek() != JsonToken.END_DOCUMENT) throw new IllegalStateException(); }
        catch (java.io.IOException invalid) { throw new IllegalStateException(); }
        value(envelope, "requestId");
        if (envelope.has("error")) throw new IllegalStateException();
        JsonObject data = envelope.getAsJsonObject("data");
        if (!value(data, "protocol").equals(PROTOCOL) || !value(data, "status").equals("RECORDED")
                || !value(data, "operationId").equals(operation.id.toString())
                || !value(data, "operationType").equals(operation.type)
                || !value(data, "producerInstanceId").equals(producer.toString())
                || !value(data, "nativeHandle").equals(operation.handle.toString())
                || !value(data, "payloadSha256").equals(operation.digest)) throw new IllegalStateException();
        String stream = value(data, "nativeStreamId");
        if (!UUID.fromString(stream).toString().equals(stream)) throw new IllegalStateException();
        value(data, "receiptId");
        if (operation.type.equals("FACT") && (!stream.equals(operation.streamId) || !value(data, "kind").equals(operation.kind)
                || !data.getAsJsonPrimitive("nativeSequence").isNumber()
                || !data.get("nativeSequence").getAsString().equals(Long.toString(operation.sequence)))) throw new IllegalStateException();
        return data;
    }
    private String value(JsonObject value, String key) {
        var item = value.getAsJsonPrimitive(key);
        if (item == null || !item.isString() || item.getAsString().isBlank()) throw new IllegalStateException();
        return item.getAsString();
    }
    private CompletableFuture<HttpResponse<String>> send(HttpRequest request) {
        CompletableFuture<HttpResponse<String>> pending = http.sendAsync(request, info -> new BoundedBody());
        var bounded = pending.thenApply(response -> response).orTimeout(timeout, TimeUnit.MILLISECONDS);
        bounded.whenComplete((response, failure) -> { if (failure != null) pending.cancel(true); });
        return bounded;
    }
    private void emitState(Operation operation) {
        emit("SUBMISSION", "operationId", operation.id, "operationType", operation.type, "state", operation.state);
    }
    private synchronized void emit(String kind, Object... pairs) {
        var data = new java.util.LinkedHashMap<String, Object>();
        data.put("kind", kind);
        for (int index = 0; index < pairs.length; index += 2) data.put((String) pairs[index], pairs[index + 1]);
        logger.info("W08_L {}", gson.toJson(data));
    }
    @Subscribe public void shutdown(ProxyShutdownEvent event) { if (poll != null) poll.cancel(); http.shutdownNow(); }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<String> {
        private final CompletableFuture<String> done = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        public CompletionStage<String> getBody() { return done; }
        public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        public void onNext(java.util.List<ByteBuffer> blocks) {
            try {
                for (ByteBuffer block : blocks) {
                    if (block.remaining() > 65536 - bytes.size()) throw new IllegalStateException("W08-L response body limit");
                    byte[] value = new byte[block.remaining()]; block.get(value); bytes.write(value);
                }
                subscription.request(1);
            } catch (Exception failure) { subscription.cancel(); done.completeExceptionally(failure); }
        }
        public void onError(Throwable failure) { done.completeExceptionally(failure); }
        public void onComplete() {
            try { done.complete(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()); }
            catch (Exception failure) { done.completeExceptionally(failure); }
        }
    }
}
