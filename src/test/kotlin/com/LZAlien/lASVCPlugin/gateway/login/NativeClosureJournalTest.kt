package com.LZAlien.lASVCPlugin.gateway.login

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.nio.file.*
import java.time.*
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

class NativeClosureJournalTest {
    @TempDir lateinit var folder: Path
    private val endpoint = URI.create("https://log.example/api/v1/gateway/")
    private val gateway = UUID.randomUUID()
    private val time = Instant.parse("2026-10-29T00:00:00Z")
    private fun limits(max: Int = 8) = NativeClosureLimits(max, 8192, Duration.ofDays(1), Duration.ofMillis(10), Duration.ofMillis(200), minOf(max, 4))
    @Test fun `forced close survives reopen with exact operation and opaque handle without credentials`() {
        val request = NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED")
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { journal -> journal.capture(request, time); assertEquals(request.operationId, journal.pending().single().operationId) }
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { journal ->
            val row = journal.pending().single(); assertEquals(request.nativeHandle, row.nativeHandle); assertEquals(time, row.observedAt)
            assertEquals(row, journal.capture(request.copy(operationId = UUID.randomUUID()), time.plusSeconds(10)))
            journal.acknowledged(row); assertTrue(journal.pending().isEmpty())
        }
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { assertTrue(it.pending().isEmpty()) }
        val bytes = Files.readAllBytes(folder.resolve("native-closures.bin")).toString(Charsets.ISO_8859_1)
        assertFalse(bytes.contains("Bearer")); assertFalse(bytes.contains("credential"))
    }
    @Test fun `competing writers wrong gateway and changed endpoint are refused before delivery`() {
        NativeClosureJournal(folder, endpoint, gateway, limits()).use {
            assertThrows(Exception::class.java) { NativeClosureJournal(folder, endpoint, gateway, limits()) }
        }
        assertThrows(Exception::class.java) { NativeClosureJournal(folder, endpoint, UUID.randomUUID(), limits()) }
        assertThrows(Exception::class.java) { NativeClosureJournal(folder, URI.create("https://other.example/api/v1/gateway/"), gateway, limits()) }
    }
    @Test fun `corruption and truncated authoritative snapshot never trigger prefix repair or empty recovery`() {
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { it.capture(NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED"), time) }
        val path = folder.resolve("native-closures.bin"); val bytes = Files.readAllBytes(path)
        Files.write(path, bytes.copyOf(bytes.size - 1)); assertThrows(Exception::class.java) { NativeClosureJournal(folder, endpoint, gateway, limits()) }
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte(); Files.write(path, bytes)
        assertThrows(Exception::class.java) { NativeClosureJournal(folder, endpoint, gateway, limits()) }
    }
    @Test fun `full store latches health without evicting an unacknowledged close`() {
        NativeClosureJournal(folder, endpoint, gateway, limits(1)).use { journal ->
            journal.capture(NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED"), time)
            assertThrows(Exception::class.java) { journal.capture(NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED"), time) }
            assertFalse(journal.healthy())
        }
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { assertEquals(1, it.pending().size) }
    }
    @Test fun `recovery sends exact original close and queries accepted evidence after committed lost reply`() {
        val request = NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED")
        val other = UUID.randomUUID(); val stored = NativeClosureJournal(folder, endpoint, gateway, limits()); stored.capture(request, time)
        val sent = CopyOnWriteArrayList<NativeConnectionEnd>(); val reads = AtomicInteger(); val accepted = java.util.concurrent.atomic.AtomicBoolean()
        val backend = NativeConnectionLifecycle { value -> sent.add(value); accepted.set(true); CompletableFuture.failedFuture(LoginFailure("GATEWAY_BACKEND_UNAVAILABLE")) }
        val lookup = NativeClosureLookup { handle -> assertNotEquals(other, handle); assertEquals(request.nativeHandle, handle); reads.incrementAndGet(); CompletableFuture.completedFuture(accepted.get()) }
        DurableNativeClosureLifecycle(stored, backend, lookup, Clock.fixed(time.plusSeconds(1), ZoneOffset.UTC), limits()).use {
            await { stored.pending().isEmpty() }; assertEquals(listOf(request), sent); assertTrue(reads.get() >= 2)
        }
    }
    @Test fun `close capture is off caller thread and transport failure retains evidence across restart`() {
        val stored = NativeClosureJournal(folder, endpoint, gateway, limits()); val request = NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED")
        val failed = NativeConnectionLifecycle { assertTrue(Thread.currentThread().name.startsWith("laslog-native-closure-network")); CompletableFuture.failedFuture<Unit>(LoginFailure("GATEWAY_BACKEND_UNAVAILABLE")) }
        DurableNativeClosureLifecycle(stored, failed, NativeClosureLookup { CompletableFuture.completedFuture(false) }, Clock.fixed(time, ZoneOffset.UTC), limits()).use { lifecycle ->
            assertThrows(Exception::class.java) { lifecycle.endNativeConnection(request).toCompletableFuture().get(2, TimeUnit.SECONDS) }
            assertEquals(request.nativeHandle, stored.pending().single().nativeHandle)
        }
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { assertEquals(request.operationId, it.pending().single().operationId) }
    }
    @Test fun `expired or future capture stays retained and blocks new native work without submitting`() {
        for ((index, observed) in listOf(time.minus(Duration.ofDays(2)), time.plusSeconds(1)).withIndex()) {
            val directory = Files.createDirectory(folder.resolve("case$index")); val stored = NativeClosureJournal(directory, endpoint, gateway, limits())
            stored.capture(NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED"), observed)
            DurableNativeClosureLifecycle(stored, NativeConnectionLifecycle { fail<CompletionStage<Unit>>("Expired close was submitted") }, NativeClosureLookup { fail<CompletionStage<Boolean>>("Expired close was queried") }, Clock.fixed(time, ZoneOffset.UTC), limits()).use { lifecycle -> await { !lifecycle.acceptingNativeWork() }; assertEquals(1, stored.pending().size) }
        }
    }
    @Test fun `orphan temporary snapshot preserves previous authoritative record set`() {
        val request = NativeConnectionEnd(UUID.randomUUID(), UUID.randomUUID(), "NATIVE_CHANNEL_CLOSED")
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { it.capture(request, time) }
        Files.write(folder.resolve("native-closures.next"), byteArrayOf(1, 2, 3))
        NativeClosureJournal(folder, endpoint, gateway, limits()).use { assertEquals(request.nativeHandle, it.pending().single().nativeHandle) }
    }
    private fun await(condition: () -> Boolean) { val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3); while (!condition()) { check(System.nanoTime() < until) { "Closure recovery did not settle" }; Thread.sleep(5) } }
}
