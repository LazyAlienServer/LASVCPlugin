package com.LZAlien.lASVCPlugin.gateway.login

import java.time.*
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

/** Separate strict lane: old execution poll remains byte-compatible. */
data class ScopedEndCommand(val operationId: UUID,val connectionId: String,val nativeHandle: UUID,val serverId: String,
    val transferId: UUID,val transferSequence: Long,val executionVersion: Long,val authorizeUntil: Instant)
data class ScopedEndProof(val connectionId: String,val nativeHandle: UUID,val serverId: String,val transferId: UUID,
    val transferSequence: String,val executionVersion: String)
data class ScopedEndClaim(val operationId: UUID,val allowed: Boolean,val expiresAt: Instant?)
data class ScopedEndReceipt(val proof: ScopedEndProof,val outcome: String)
data class ScopedEndStatus(val operationId:UUID,val state:String)
interface ScopedEndBackend {
    fun pollScoped(limit: Int): CompletionStage<List<ScopedEndCommand>>
    fun claimScoped(command: ScopedEndCommand, proof: ScopedEndProof): CompletionStage<ScopedEndClaim>
    fun receiptScoped(command: ScopedEndCommand, receipt: ScopedEndReceipt): CompletionStage<Unit>
    fun readScoped(command:ScopedEndCommand):CompletionStage<ScopedEndStatus>
}
class ScopedEndPoller(private val backend: ScopedEndBackend,private val core: LoginCoordinator,interval: Duration,
    private val deadline: Duration,private val batch: Int):AutoCloseable {
    private class Pending(val command:ScopedEndCommand){var receipt:ScopedEndReceipt?=null}
    private val pending=ConcurrentHashMap<UUID,Pending>()
    private val reading=AtomicBoolean();private val closed=AtomicBoolean()
    private val lane=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue(1),{r->Thread(r,"laslog-scoped-end-io").apply{isDaemon=true}},ThreadPoolExecutor.AbortPolicy())
    private val timer=Executors.newSingleThreadScheduledExecutor { r->Thread(r,"laslog-scoped-end-tick").apply{isDaemon=true} }
    init{require(interval.toMillis()>0 && deadline.toMillis()>0 && batch in 1..100);timer.scheduleWithFixedDelay(::tick,0,interval.toMillis(),TimeUnit.MILLISECONDS)}
    private fun tick(){if(closed.get() || !reading.compareAndSet(false,true))return
        var work:CompletionStage<Unit> = CompletableFuture.completedFuture(Unit)
        for(p in pending.values.toList())work=work.thenCompose{reconcile(p).handle{_,_->Unit}}
        work.thenCompose{if(pending.size>=batch)CompletableFuture.completedFuture(emptyList()) else network{backend.pollScoped(batch-pending.size)}}.thenCompose{commands->
            var result:CompletionStage<Unit> = CompletableFuture.completedFuture(Unit)
            for(c in commands)result=result.thenCompose{
                if(pending.size>=batch || pending.containsKey(c.operationId))CompletableFuture.completedFuture(Unit)
                else {val saved=Pending(c);pending[c.operationId]=saved
                    core.scopedEnd(c){proof->network{backend.claimScoped(c,proof)}}.toCompletableFuture().orTimeout(deadline.toMillis(),TimeUnit.MILLISECONDS).handle{receipt,_->saved.receipt=receipt;Unit}
                        .thenCompose{reconcile(saved)}.handle{_,_->Unit}
                }
            };result
        }.whenComplete{_,_->reading.set(false)}
    }
    /** A possibly consumed claim is never retried; inspect canonical state before receipt redelivery. */
    private fun reconcile(p:Pending):CompletionStage<Unit> = network{backend.readScoped(p.command)}.thenCompose{status->
        if(status.state in setOf("NO_ACTION","EXECUTED","UNCERTAIN")){pending.remove(p.command.operationId,p);CompletableFuture.completedFuture(Unit)}
        else {val receipt=p.receipt
            if(receipt==null)CompletableFuture.completedFuture(Unit)
            else network{backend.receiptScoped(p.command,receipt)}.thenApply{pending.remove(p.command.operationId,p);Unit}
        }
    }
    private fun <T> network(action:()->CompletionStage<T>):CompletableFuture<T>{val result=CompletableFuture<T>().orTimeout(deadline.toMillis(),TimeUnit.MILLISECONDS);try{lane.execute{if(closed.get())result.completeExceptionally(LoginFailure("SCOPED_END_STOPPED"))else try{action().whenComplete{v,e->if(e==null)result.complete(v)else result.completeExceptionally(e)}}catch(e:Exception){result.completeExceptionally(e)}}}catch(e:Exception){result.completeExceptionally(e)};return result}
    override fun close(){closed.set(true);timer.shutdownNow();lane.shutdownNow();pending.clear()}
}
