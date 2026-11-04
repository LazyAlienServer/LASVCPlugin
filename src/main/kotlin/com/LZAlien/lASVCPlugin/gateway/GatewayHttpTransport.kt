package com.LZAlien.lASVCPlugin.gateway

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit

/** Bounded asynchronous transport. Never follows a redirect carrying service credentials. */
class GatewayHttpTransport(
    private val timeout: Duration,
    private val maximumResponseBytes: Int = 65_536,
) {
    private val client: HttpClient

    init {
        require(!timeout.isNegative && !timeout.isZero) { "HTTP timeout must be positive" }
        require(maximumResponseBytes > 0) { "Response size limit must be positive" }
        client = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }

    fun get(uri: URI): CompletableFuture<HttpResponse<String>> = get(uri, emptyMap())

    fun get(uri: URI, headers: Map<String, String>): CompletableFuture<HttpResponse<String>> {
        val builder = HttpRequest.newBuilder(uri).timeout(timeout).GET()
        headers.forEach { (name, value) -> builder.header(name, value) }
        return send(builder.build())
    }

    fun postJson(
        uri: URI,
        body: String,
        headers: Map<String, String>,
    ): CompletableFuture<HttpResponse<String>> {
        return writeJson("POST", uri, body, headers)
    }

    fun putJson(uri: URI, body: String, headers: Map<String, String>): CompletableFuture<HttpResponse<String>> = writeJson("PUT", uri, body, headers)

    private fun writeJson(method: String, uri: URI, body: String, headers: Map<String, String>): CompletableFuture<HttpResponse<String>> {
        val builder = HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=utf-8")
            .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
        headers.forEach { (name, value) -> builder.header(name, value) }
        return send(builder.build())
    }

    private fun send(request: HttpRequest): CompletableFuture<HttpResponse<String>> {
        val pending = try {
            client.sendAsync(request) { LimitedUtf8Subscriber(maximumResponseBytes) }
        } catch (failure: Exception) {
            return CompletableFuture.failedFuture(failure)
        }
        // Covers slow bodies as well as connecting and receiving response headers.
        val bounded = pending.thenApply { it }.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
        bounded.whenComplete { _, failure -> if (failure != null) pending.cancel(true) }
        return bounded
    }

    fun shutdown() = client.shutdownNow()

    private class LimitedUtf8Subscriber(private val limit: Int) : HttpResponse.BodySubscriber<String> {
        private val result = CompletableFuture<String>()
        private val bytes = ByteArrayOutputStream()
        private var subscription: Flow.Subscription? = null

        override fun getBody(): CompletionStage<String> = result

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(1)
        }

        override fun onNext(items: List<ByteBuffer>) {
            try {
                for (buffer in items) {
                    val count = buffer.remaining()
                    check(count <= limit - bytes.size()) { "Response exceeds size limit" }
                    val chunk = ByteArray(count)
                    buffer.get(chunk)
                    bytes.write(chunk)
                }
                subscription?.request(1)
            } catch (failure: Exception) {
                subscription?.cancel()
                result.completeExceptionally(failure)
            }
        }

        override fun onError(throwable: Throwable) {
            result.completeExceptionally(throwable)
        }

        override fun onComplete() {
            try {
                val decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                result.complete(decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString())
            } catch (failure: Exception) {
                result.completeExceptionally(failure)
            }
        }
    }
}
