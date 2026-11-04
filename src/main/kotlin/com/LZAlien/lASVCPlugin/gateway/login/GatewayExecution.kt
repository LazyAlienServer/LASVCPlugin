package com.LZAlien.lASVCPlugin.gateway.login

import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

enum class ExecutionAction { FENCE_TARGET, END_CONNECTION }
data class ExecutionCommand(val commandId: UUID, val connectionId: String, val nativeHandle: UUID,
                            val targetServerId: String?, val executionVersion: Long, val action: ExecutionAction,
                            val reasonCode: String, val createdAt: Instant) {
    init { require(executionVersion > 0 && (targetServerId == null) == (action == ExecutionAction.END_CONNECTION)) }
}
data class ExecutionAck(val connectionId: String, val nativeHandle: UUID, val executionVersion: Long,
                        val outcome: String, val activeTargetServerId: String?, val activeExecutionVersion: Long?,
                        val oldTransfersSettled: Boolean)
interface GatewayExecutionBackend {
    fun pollExecution(wait: Duration, limit: Int): CompletionStage<List<ExecutionCommand>>
    fun acknowledgeExecution(command: ExecutionCommand, ack: ExecutionAck): CompletionStage<Unit>
}

/** Independent single-flight poll/ACK lane. Cache only secret-free physical receipts,never authority. */
class GatewayExecutionPoller(
    private val backend: GatewayExecutionBackend,
    private val core: LoginCoordinator,
    private val wait: Duration,
    interval: Duration,
    private val deadline: Duration,
    private val maximumBatch: Int,
) : AutoCloseable {
    private data class Completed(val command: ExecutionCommand, val ack: ExecutionAck)
    private val completed = ConcurrentHashMap<UUID, Completed>()
    private val closed = AtomicBoolean()
    private val reading = AtomicBoolean()
    private val network = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        { action -> Thread(action, "laslog-execution-io").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private val scheduler = Executors.newSingleThreadScheduledExecutor { action -> Thread(action, "laslog-execution-tick").apply { isDaemon = true } }
    init {
        require(!wait.isNegative && wait <= Duration.ofSeconds(20) && deadline > wait && deadline.toMillis() > 0)
        require(interval.toMillis() > 0 && maximumBatch in 1..100)
        scheduler.scheduleWithFixedDelay(::tick, 0, interval.toMillis(), TimeUnit.MILLISECONDS)
    }
    private fun tick() {
        if (closed.get() || !reading.compareAndSet(false, true)) return
        var flow: CompletionStage<Unit> = CompletableFuture.completedFuture(Unit)
        for (receipt in completed.values.toList()) flow = flow.thenCompose { send(receipt).handle { _, _ -> Unit } }
        flow.thenCompose { invoke { backend.pollExecution(wait, maximumBatch) } }.thenCompose { commands ->
            if (commands.size > maximumBatch || commands.map { it.commandId }.toSet().size != commands.size) throw LoginFailure("INVALID_EXECUTION_COMMANDS")
            var applied: CompletionStage<Unit> = CompletableFuture.completedFuture(Unit)
            for (command in commands) applied = applied.thenCompose {
                val previous = completed[command.commandId]
                val receipt = if (previous != null) {
                    if (previous.command != command) CompletableFuture.failedFuture(LoginFailure("EXECUTION_COMMAND_CONFLICT")) else CompletableFuture.completedFuture(previous)
                } else if (closed.get() || completed.size >= maximumBatch) CompletableFuture.failedFuture(LoginFailure("EXECUTION_CAPACITY"))
                else core.execute(command).toCompletableFuture().orTimeout(deadline.toMillis(), TimeUnit.MILLISECONDS).thenApply { ack ->
                    Completed(command, ack).also { if (!closed.get()) completed[command.commandId] = it }
                }
                receipt.thenCompose(::send).handle { _, _ -> Unit }
            }
            applied
        }.whenComplete { _, _ -> reading.set(false) }
    }
    private fun send(receipt: Completed): CompletionStage<Unit> = invoke { backend.acknowledgeExecution(receipt.command, receipt.ack) }
        .thenApply { completed.remove(receipt.command.commandId, receipt); Unit }
    private fun <T> invoke(action: () -> CompletionStage<T>): CompletableFuture<T> {
        val result = CompletableFuture<T>().orTimeout(deadline.toMillis(), TimeUnit.MILLISECONDS)
        try { network.execute {
            if (closed.get() || result.isDone) result.completeExceptionally(LoginFailure("EXECUTION_STOPPED"))
            else try { action().whenComplete { value, failure -> if (failure == null) result.complete(value) else result.completeExceptionally(failure) } }
            catch (failure: Exception) { result.completeExceptionally(failure) }
        } } catch (failure: Exception) { result.completeExceptionally(failure) }
        return result
    }
    override fun close() { closed.set(true); scheduler.shutdownNow(); network.shutdownNow(); completed.clear() }
}
