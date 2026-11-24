package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.LZAlien.lASVCPlugin.gateway.login.*
import com.velocitypowered.api.proxy.ProxyServer
import java.time.Clock
import java.util.ServiceLoader
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiConsumer

/** Owns normal startup/cleanup;all per-player effects remain in the native provider on its owner. */
class GatewayRuntime private constructor(
    val core: LoginCoordinator, private val platform: GatewayPlatform,
    private val confirmations: ConfirmationPoller, private val execution: GatewayExecutionPoller,
    private val closures: DurableNativeClosureLifecycle, private val services: ThreadPoolExecutor,
    private val transports: List<GatewayHttpTransport>,
    private val discovery: GatewayEndpointDiscovery,
    private val scoped: ScopedEndPoller?,
) {
    private val closing = AtomicBoolean()
    private val stopped = CompletableFuture<Unit>()
    fun shutdown(): CompletionStage<Unit> {
        if (!closing.compareAndSet(false, true)) return stopped
        discovery.close(); confirmations.close(); execution.close(); scoped?.close()
        core.shutdown().handle { _, failure -> failure }.thenCompose { first ->
            platform.drainNativeEnds().handle { _, failure -> first ?: failure }
        }
            .whenCompleteAsync { prior, failure ->
                var problem = failure ?: prior
                for (action in listOf<() -> Unit>({ closures.close() }, { platform.close() },
                    { transports.forEach { it.shutdown() } }, { services.shutdownNow() })) {
                    try { action() } catch (error: Exception) { if (problem == null) problem = error }
                }
                if (problem == null) stopped.complete(Unit) else stopped.completeExceptionally(problem)
            }
        return stopped
    }

    companion object {
        fun start(owner: Any, proxy: ProxyServer, settings: GatewaySettings,
                  environment: Map<String, String>, observations: BiConsumer<String, Map<String, Any>>): GatewayRuntime {
            val providers = ServiceLoader.load(GatewayNativeProvider::class.java, GatewayNativeProvider::class.java.classLoader).toList()
            require(providers.size == 1 && providers.single().id == settings.provider) { "Install the matching gateway-provider plugin artifact" }
            return start(owner, proxy, settings, environment, observations, providers.single())
        }

        internal fun start(owner: Any, proxy: ProxyServer, settings: GatewaySettings,
                           environment: Map<String, String>, observations: BiConsumer<String, Map<String, Any>>,
                           provider: GatewayNativeProvider): GatewayRuntime {
            require(provider.id == settings.provider) { "Native provider mismatch" }
            if (settings.provider == "velocity-stock-4.1.0") {
                require(environment["LASLOG_SCOPED_END_ENABLED"] != "true" && "LASLOG_SOURCE_PROVENANCE" !in environment) {
                    "Scoped END and network source reporting require the native provider"
                }
            }
            val waitingInfo = settings.waitingServer?.let { name ->
                val info = proxy.getServer(name).orElse(null)?.serverInfo
                require(info?.name == name) { "Waiting server missing from Velocity" }
                require(proxy.allServers.none { it.serverInfo.name != name && it.serverInfo.address == info.address }) {
                    "Waiting server must be a dedicated backend"
                }
                info
            }
            val credential = GatewayServiceCredential(environment[settings.credentialEnvironment]
                ?: throw IllegalArgumentException("Gateway credential environment is missing"))
            val cleanup = ArrayDeque<() -> Unit>()
            try {
                val clock = Clock.systemUTC()
                val services = ThreadPoolExecutor(settings.serviceThreads, settings.serviceThreads, 0L, TimeUnit.MILLISECONDS,
                    ArrayBlockingQueue(settings.serviceQueue), { task -> Thread(task, "laslog-gateway-service").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
                cleanup.addFirst { services.shutdownNow() }
                fun transport(timeout: java.time.Duration): GatewayHttpTransport = GatewayHttpTransport(timeout, 65_536)
                    .also { cleanup.addFirst { it.shutdown() } }
                val serviceHttp = transport(settings.httpTimeout)
                val executionHttp = transport(settings.executionTimeout)
                val closureHttp = transport(settings.closures.requestTimeout)
                val backend = HttpLoginBackend(settings.backend, credential, serviceHttp, clock)
                val discovery = GatewayEndpointDiscovery(proxy, settings.backend, credential, serviceHttp, backend,
                    settings.waitingServer, waitingInfo?.address)
                    .also { cleanup.addFirst { it.close() } }
                val journal = NativeClosureJournal(settings.journalDirectory, settings.backend,
                    UUID.fromString(environment.getValue(settings.credentialEnvironment).substringBefore('.')), settings.closures)
                val journalCleanup = { journal.close() }; cleanup.addFirst(journalCleanup)
                val closureBackend = HttpLoginBackend(settings.backend, credential, closureHttp, clock)
                val closures = DurableNativeClosureLifecycle(journal, closureBackend, closureBackend, clock, settings.closures)
                cleanup.remove(journalCleanup); cleanup.addFirst { closures.close() }
                val platform = provider.prepare(proxy, settings, observations); cleanup.addFirst { platform.close() }
                if(platform is SourceAwarePlatform)platform.installSourceObserver(HttpNativeSourceObserver.configured(settings.backend,credential,serviceHttp,services,environment,platform.proxyProtocolEnabled))
                val core = LoginCoordinator(backend, discovery, platform.waiting, discovery.names().associateWith { it }, settings.confirmationOrigin,
                    settings.login, clock, services, EndObserver { value ->
                        observations.accept("CONNECTION_END", mapOf("status" to value.status.name))
                    })
                val confirmations = ConfirmationPoller(core, settings.confirmationInterval, settings.login.maximumConnections) { channel, _ ->
                    platform.confirmed(channel)
                    observations.accept("SERVER_CONFIRMATION_OBSERVED", mapOf("handle" to channel.nativeHandle.toString()))
                }
                cleanup.addFirst { confirmations.close() }
                val commands = HttpLoginBackend(settings.backend, credential, executionHttp, clock)
                val observed = object : GatewayExecutionBackend {
                    override fun pollExecution(wait: java.time.Duration, limit: Int) = commands.pollExecution(wait, limit)
                    override fun acknowledgeExecution(command: ExecutionCommand, ack: ExecutionAck): CompletionStage<Unit> =
                        commands.acknowledgeExecution(command, ack).whenComplete { _, failure ->
                            observations.accept(if (failure == null) "EXECUTION_ACKNOWLEDGED" else "EXECUTION_ACK_UNCONFIRMED",
                                mapOf("handle" to command.nativeHandle.toString(), "outcome" to ack.outcome))
                        }
                }
                val execution = GatewayExecutionPoller(observed, core, settings.executionWait, settings.executionInterval,
                    settings.executionTimeout, settings.executionBatch)
                cleanup.addFirst { execution.close() }
                val scoped=if(environment["LASLOG_SCOPED_END_ENABLED"]=="true")ScopedEndPoller(commands,core,settings.executionInterval,settings.executionTimeout,settings.executionBatch).also{cleanup.addFirst{it.close()}}else null
                platform.register(owner, core, closures, services, confirmations)
                discovery.start(core, settings.endpointInterval)
                return GatewayRuntime(core, platform, confirmations, execution, closures, services,
                    listOf(serviceHttp, executionHttp, closureHttp), discovery,scoped)
            } catch (failure: Throwable) {
                cleanup.forEach { action -> try { action() } catch (_: Exception) { } }
                throw failure
            }
        }
    }
}
