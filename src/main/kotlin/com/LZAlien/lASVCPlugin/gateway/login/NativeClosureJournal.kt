package com.LZAlien.lASVCPlugin.gateway.login

import com.LZAlien.lASVCPlugin.gateway.runtime.GatewayStartupFailure
import com.LZAlien.lASVCPlugin.gateway.runtime.GatewayStartupHint
import java.io.*
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.*
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

data class NativeClosureLimits(val maximumRecords: Int, val maximumBytes: Int, val retention: Duration,
                               val interval: Duration, val requestTimeout: Duration, val batch: Int) {
    init {
        require(maximumRecords in 1..100_000 && maximumBytes in 1024..16_777_216)
        require(retention > Duration.ZERO && retention <= Duration.ofDays(90))
        require(interval.toMillis() > 0 && requestTimeout.toMillis() > 0 && batch in 1..maximumRecords)
    }
}

/** Single-writer,atomic forced snapshots. Only opaque observed physical-close records,no secrets.
 * Open on a provisioned protected local directory. Process-crash persistence is tested;valid backup
 * rollback/power loss and physical facts not yet captured remain explicit uncertainty.
 */
class NativeClosureJournal(
    directory: Path, private val endpoint: URI, private val gatewayId: UUID,
    private val limits: NativeClosureLimits,
) : AutoCloseable {
    data class Record(val operationId: UUID, val nativeHandle: UUID, val observedAt: Instant)
    private val folder = directory.toAbsolutePath().normalize()
    private val snapshot = folder.resolve("native-closures.bin")
    private val temporary = folder.resolve("native-closures.next")
    private val lockChannel: FileChannel
    private val writerLock: FileLock
    private val records = linkedMapOf<UUID, Record>()
    @Volatile private var closed = false
    @Volatile private var fault = false
    init {
        require(endpoint.isAbsolute && endpoint.host != null && endpoint.rawUserInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null)
        require(endpoint.path.endsWith("/") && (endpoint.scheme == "https" || endpoint.scheme == "http" && endpoint.host in setOf("127.0.0.1", "localhost", "[::1]")))
        require(Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(folder))
        for (path in listOf(snapshot, temporary, folder.resolve("native-closures.lock"))) require(!Files.isSymbolicLink(path))
        lockChannel = FileChannel.open(folder.resolve("native-closures.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
        try {
            writerLock = lockChannel.tryLock() ?: throw GatewayStartupFailure(GatewayStartupHint.JOURNAL_LOCKED)
            try {
                if (Files.exists(snapshot, LinkOption.NOFOLLOW_LINKS)) load() else {
                    check(!Files.exists(temporary, LinkOption.NOFOLLOW_LINKS)) { "Uncommitted initial closure snapshot" }
                    persist()
                }
            } catch (failure: Exception) { writerLock.release(); throw failure }
        } catch (failure: Exception) { lockChannel.close(); throw failure }
    }
    fun healthy(): Boolean = !closed && !fault
    @Synchronized fun pending(): List<Record> { check(healthy()); return records.values.toList() }
    @Synchronized fun capture(request: NativeConnectionEnd, time: Instant): Record {
        check(healthy())
        require(request.reason == "NATIVE_CHANNEL_CLOSED" && request.sequence == null && request.kind == null && request.outcome == null && request.closeCause == null)
        records[request.nativeHandle]?.let { return it }
        if (records.size >= limits.maximumRecords) { fault = true; throw IllegalStateException("Native closure journal full") }
        val row = Record(request.operationId, request.nativeHandle, time)
        check(records.values.none { it.operationId == request.operationId })
        records[row.nativeHandle] = row
        try { persist() } catch (failure: Exception) { fault = true; throw failure }
        return row
    }
    @Synchronized fun acknowledged(record: Record) {
        check(healthy()); check(records[record.nativeHandle] == record)
        records.remove(record.nativeHandle)
        try { persist() } catch (failure: Exception) { fault = true; throw failure }
    }
    private fun persist() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC); out.writeInt(1); out.writeUTF(endpoint.toASCIIString()); uuid(out, gatewayId); out.writeInt(records.size)
            for (row in records.values) { uuid(out, row.operationId); uuid(out, row.nativeHandle); out.writeLong(row.observedAt.epochSecond); out.writeInt(row.observedAt.nano) }
        }
        val payload = bytes.toByteArray(); check(payload.size + 32 <= limits.maximumBytes) { "Native closure byte capacity" }
        val digest = MessageDigest.getInstance("SHA-256").digest(payload)
        FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { file ->
            for (content in listOf(payload, digest)) { val buffer = ByteBuffer.wrap(content); while (buffer.hasRemaining()) file.write(buffer) }
            file.force(true)
        }
        Files.move(temporary, snapshot, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    private fun load() {
        check(Files.size(snapshot) in 32..limits.maximumBytes.toLong()) { "Native closure snapshot size invalid" }
        val bytes = Files.readAllBytes(snapshot); val payload = bytes.copyOfRange(0, bytes.size - 32)
        check(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(payload), bytes.copyOfRange(bytes.size - 32, bytes.size))) { "Native closure snapshot corrupt" }
        DataInputStream(ByteArrayInputStream(payload)).use { input ->
            check(input.readInt() == MAGIC && input.readInt() == 1)
            if (input.readUTF() != endpoint.toASCIIString() || uuid(input) != gatewayId) {
                throw GatewayStartupFailure(GatewayStartupHint.JOURNAL_OWNER)
            }
            val count = input.readInt(); check(count in 0..limits.maximumRecords)
            repeat(count) {
                val operation = uuid(input); val handle = uuid(input); val seconds = input.readLong(); val nanos = input.readInt()
                check(nanos in 0..999_999_999)
                val row = Record(operation, handle, Instant.ofEpochSecond(seconds, nanos.toLong()))
                check(records.putIfAbsent(row.nativeHandle, row) == null && records.values.count { it.operationId == row.operationId } == 1)
            }
            check(input.available() == 0)
        }
        // An interrupted replace leaves the previous full snapshot authoritative;no torn-tail repair.
        if (Files.exists(temporary, LinkOption.NOFOLLOW_LINKS)) Files.delete(temporary)
    }
    @Synchronized override fun close() { if (!closed) { closed = true; try { writerLock.release() } finally { lockChannel.close() } } }
    companion object {
        private const val MAGIC = 0x4c434a31
        private fun uuid(out: DataOutputStream, value: UUID) { out.writeLong(value.mostSignificantBits); out.writeLong(value.leastSignificantBits) }
        private fun uuid(input: DataInputStream) = UUID(input.readLong(), input.readLong())
    }
}

/** Off-owner forced capture followed by finite exact historical delivery/read reconciliation.
 * Never fabricates a close from restart;expired/mismatched records remain retained and latch health.
 */
class DurableNativeClosureLifecycle(
    private val journal: NativeClosureJournal,
    private val backend: NativeConnectionLifecycle,
    private val lookup: NativeClosureLookup,
    private val clock: Clock,
    private val limits: NativeClosureLimits,
) : NativeConnectionLifecycle, NativeClosureHealth, AutoCloseable {
    private val closed = AtomicBoolean()
    private val fault = AtomicBoolean()
    private val io = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(limits.maximumRecords),
        { action -> Thread(action, "laslog-native-closure-io").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private val scheduler = Executors.newSingleThreadScheduledExecutor { action -> Thread(action, "laslog-native-closure-recovery").apply { isDaemon = true } }
    private val network = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(limits.maximumRecords),
        { action -> Thread(action, "laslog-native-closure-network").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private val flight = AtomicBoolean()
    init { scheduler.scheduleWithFixedDelay(::tick, 0, limits.interval.toMillis(), TimeUnit.MILLISECONDS) }
    override fun acceptingNativeWork(): Boolean = !closed.get() && !fault.get() && journal.healthy()
    override fun endNativeConnection(request: NativeConnectionEnd): CompletionStage<Unit> {
        if (request.reason != "NATIVE_CHANNEL_CLOSED" && request.kind != "CLOSED") return backend.endNativeConnection(request)
        val result = CompletableFuture<Unit>()
        submit(result) {
            val operation = if (request.kind == "CLOSED") UUID.nameUUIDFromBytes(("native-physical-close:" + request.operationId).toByteArray(Charsets.US_ASCII)) else request.operationId
            val signal = NativeConnectionEnd(operation, request.nativeHandle, "NATIVE_CHANNEL_CLOSED")
            val row = journal.capture(signal, clock.instant())
            // A timeout/cancel cannot erase forced capture. Recovery owns subsequent delivery.
            deliver(row).thenCompose {
                if (request.kind == "CLOSED") call { backend.endNativeConnection(request) }
                else CompletableFuture.completedFuture(Unit)
            }.whenComplete { _, failure -> if (failure == null) result.complete(Unit) else result.completeExceptionally(failure) }
        }
        return result
    }
    private fun tick() {
        if (!acceptingNativeWork() || !flight.compareAndSet(false, true)) return
        val started = CompletableFuture<List<NativeClosureJournal.Record>>()
        submit(started) { started.complete(journal.pending().take(limits.batch)) }
        started.thenCompose { rows ->
            var all: CompletionStage<Unit> = CompletableFuture.completedFuture(Unit)
            for (row in rows) all = all.thenCompose { deliver(row).handle { _, _ -> Unit } }
            all
        }.whenComplete { _, _ -> flight.set(false) }
    }
    private fun deliver(row: NativeClosureJournal.Record): CompletionStage<Unit> {
        val now = clock.instant()
        if (now.isBefore(row.observedAt) || !now.isBefore(row.observedAt.plus(limits.retention))) { fault.set(true); return failed("NATIVE_CLOSURE_RECOVERY_EXPIRED") }
        return call { lookup.physicalClosure(row.nativeHandle) }.thenCompose { accepted ->
            if (accepted) CompletableFuture.completedFuture(Unit)
            else call { backend.endNativeConnection(NativeConnectionEnd(row.operationId, row.nativeHandle, "NATIVE_CHANNEL_CLOSED")) }
        }.thenCompose {
            val saved = CompletableFuture<Unit>()
            submit(saved) {
                // Live capture and recovery may race for the same exact operation. Both remote
                // receipts are valid;only one local removal is needed.
                if (journal.pending().any { it == row }) journal.acknowledged(row)
                saved.complete(Unit)
            }
            saved
        }
    }
    private fun <T> call(action: () -> CompletionStage<T>): CompletableFuture<T> {
        val result = CompletableFuture<T>().orTimeout(limits.requestTimeout.toMillis(), TimeUnit.MILLISECONDS)
        try { network.execute {
            if (closed.get() || result.isDone) result.completeExceptionally(LoginFailure("NATIVE_CLOSURE_STOPPED"))
            else try { action().whenComplete { value, failure -> if (failure == null) result.complete(value) else result.completeExceptionally(failure) } }
            catch (failure: Exception) { result.completeExceptionally(failure) }
        } } catch (failure: Exception) { result.completeExceptionally(failure) }
        return result
    }
    private fun <T> submit(result: CompletableFuture<T>, action: () -> Unit) {
        try { io.execute {
            if (closed.get()) result.completeExceptionally(LoginFailure("NATIVE_CLOSURE_STOPPED"))
            else try { action() } catch (failure: Exception) { if (!journal.healthy()) fault.set(true); result.completeExceptionally(failure) }
        } } catch (failure: Exception) { fault.set(true); result.completeExceptionally(failure) }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scheduler.shutdownNow(); network.shutdownNow(); io.shutdown()
        if (!io.awaitTermination(limits.requestTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
            io.shutdownNow()
            // A blocked filesystem force must keep its single-writer lock until process exit.
            throw IllegalStateException("Native closure storage worker did not stop")
        }
        journal.close()
    }
    private fun <T> failed(reason: String): CompletableFuture<T> = CompletableFuture.failedFuture(LoginFailure(reason))
}
