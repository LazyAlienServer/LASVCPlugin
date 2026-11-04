// THROWAWAY W08-M offline-process recovery: historical records only; never attaches to a native stage.
package com.las.w08facts;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.las.w08journal.W08Journal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class W08JournalRecovery {
    public static String sha(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    public static void main(String[] args) throws Exception {
        // journal absolute path, expected endpoint, explicit-resubmit boolean, explicit-tail-repair boolean
        if (args.length != 4) throw new IllegalArgumentException("W08-M four explicit recovery inputs required");
        String credential = System.getenv("W08_L_FIXTURE_A");
        boolean resubmit = Boolean.parseBoolean(args[2]);
        boolean repair = Boolean.parseBoolean(args[3]);
        try (var journal = new W08Journal(Path.of(args[0]), 4194304, repair)) {
            var records = journal.records();
            if (records.isEmpty() || !records.get(0).get("type").getAsString().equals("HEADER")) throw new IllegalStateException("W08-M journal header absent");
            JsonObject header = records.get(0).getAsJsonObject("data");
            URI endpoint = URI.create(args[1]);
            if (!"w08-m-journal-v1".equals(header.get("schema").getAsString())
                    || !header.get("endpoint").getAsString().equals(args[1])
                    || !"http".equals(endpoint.getScheme()) || !"127.0.0.1".equals(endpoint.getHost())
                    || !"/__w08_l".equals(endpoint.getPath()) || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null
                    || endpoint.getRawFragment() != null || credential == null || !credential.startsWith("w08-l-fixture-")
                    || !header.get("credentialFingerprint").getAsString().equals(sha(credential))) {
                throw new IllegalStateException("W08-M recovery endpoint/fixture credential binding differs");
            }
            Map<String, JsonObject> operations = new LinkedHashMap<>();
            int captured = 0;
            for (JsonObject record : records) {
                String type = record.get("type").getAsString();
                JsonObject data = record.getAsJsonObject("data");
                if (type.equals("CAPTURE")) captured++;
                if (!type.equals("OPERATION")) continue;
                String id = data.get("operationId").getAsString(), raw = data.get("body").getAsString();
                JsonObject body = JsonParser.parseString(raw).getAsJsonObject();
                String expectedPath = data.get("operationType").getAsString().equals("REGISTER") ? "/native-streams"
                    : "/native-streams/" + body.get("nativeStreamId").getAsString() + "/facts";
                if (!sha(raw).equals(data.get("payloadSha256").getAsString())
                        || !id.equals(body.get("operationId").getAsString()) || !expectedPath.equals(data.get("path").getAsString())
                        || !header.get("producerInstanceId").getAsString().equals(body.get("producerInstanceId").getAsString())
                        || operations.putIfAbsent(id, data) != null) throw new IllegalStateException("W08-M immutable operation differs");
            }
            if (operations.size() > 512) throw new IllegalStateException("W08-M recovery operation bound");
            var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(2)).build();
            int observed = 0, resubmitted = 0, unconfirmed = 0;
            try {
                for (var entry : operations.entrySet()) {
                    String id = entry.getKey();
                    JsonObject operation = entry.getValue();
                    String state = "READ_UNAVAILABLE";
                    try {
                        var request = HttpRequest.newBuilder(URI.create(endpoint + "/receipts/" + id))
                            .timeout(Duration.ofSeconds(2)).header("Authorization", "Bearer " + credential).GET().build();
                        var response = http.sendAsync(request, info -> new W08JournalBridge.BoundedBody()).get(2, TimeUnit.SECONDS);
                        if (response.statusCode() == 200) {
                            validate(response.body(), operation);
                            state = "HISTORICAL_COMMIT_OBSERVED";
                            observed++;
                        } else if (response.statusCode() == 404 && resubmit) {
                            var post = HttpRequest.newBuilder(URI.create(endpoint + operation.get("path").getAsString()))
                                .timeout(Duration.ofSeconds(2)).header("Authorization", "Bearer " + credential)
                                .header("Idempotency-Key", id).header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(operation.get("body").getAsString(), StandardCharsets.UTF_8)).build();
                            var receipt = http.sendAsync(post, info -> new W08JournalBridge.BoundedBody()).get(2, TimeUnit.SECONDS);
                            int expected = operation.get("operationType").getAsString().equals("REGISTER") ? 201 : 200;
                            if (receipt.statusCode() != expected) throw new IllegalStateException("W08-M historical resubmission unconfirmed");
                            validate(receipt.body(), operation);
                            state = "EXACT_HISTORICAL_RESUBMISSION_ACKNOWLEDGED";
                            resubmitted++;
                        } else {
                            state = response.statusCode() == 404 ? "NOT_OBSERVED" : "READ_REFUSED_OR_UNAVAILABLE";
                            unconfirmed++;
                        }
                    } catch (Exception uncertainty) { state = "RECOVERY_UNCONFIRMED"; unconfirmed++; }
                    var data = new JsonObject();
                    data.addProperty("operationId", id);
                    data.addProperty("observation", state);
                    journal.append("RECOVERY", data);
                    System.out.println("W08_M_RECOVERY " + data);
                }
            } finally { http.shutdownNow(); }
            System.out.println("W08_M_SUMMARY " + new Gson().toJson(Map.of("operations", operations.size(), "capturedFacts", captured,
                "observed", observed, "resubmitted", resubmitted, "unconfirmed", unconfirmed,
                "truncatedTailBytes", journal.truncatedTailBytes, "nativeAuthorityRestored", false,
                "missingClosedIsNotFabricated", true)));
        }
    }
    private static void validate(String raw, JsonObject operation) {
        JsonObject envelope = JsonParser.parseString(raw).getAsJsonObject();
        if (envelope.has("error")) throw new IllegalStateException();
        JsonObject data = envelope.getAsJsonObject("data");
        JsonObject body = JsonParser.parseString(operation.get("body").getAsString()).getAsJsonObject();
        for (String name : new String[]{"protocol", "operationId", "producerInstanceId", "nativeHandle"}) {
            if (!data.get(name).equals(body.get(name))) throw new IllegalStateException("W08-M receipt mismatch");
        }
        if (!data.get("operationType").equals(operation.get("operationType"))
                || !data.get("payloadSha256").equals(operation.get("payloadSha256"))
                || !"RECORDED".equals(data.get("status").getAsString()) || !data.has("receiptId") || !data.has("nativeStreamId")) {
            throw new IllegalStateException("W08-M receipt mismatch");
        }
        if (operation.get("operationType").getAsString().equals("FACT")) {
            for (String name : new String[]{"nativeStreamId", "nativeSequence", "kind"}) {
                if (!data.get(name).equals(body.get(name))) throw new IllegalStateException("W08-M fact receipt mismatch");
            }
        }
    }
}
