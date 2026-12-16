package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.GatewayHttpTransport
import com.LZAlien.lASVCPlugin.gateway.login.*
import com.velocitypowered.api.proxy.ProxyServer
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AccessDeniedException
import java.time.Clock
import java.util.ServiceConfigurationError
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
    private val activity: ActivityPublisher,
    internal val providerId: String,
) {
    private val closing = AtomicBoolean()
    private val stopped = CompletableFuture<Unit>()
    fun shutdown(): CompletionStage<Unit> {
        if (!closing.compareAndSet(false, true)) return stopped
        activity.close()
        discovery.close(); confirmations.close(); execution.close()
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
            val providers = try {
                ServiceLoader.load(GatewayNativeProvider::class.java, GatewayNativeProvider::class.java.classLoader).toList()
            } catch (_: ServiceConfigurationError) {
                throw GatewayStartupFailure(GatewayStartupHint.STOCK_PACKAGE)
            }
            if (providers.size != 1) throw GatewayStartupFailure(GatewayStartupHint.STOCK_PACKAGE)
            return start(owner, proxy, settings, environment, observations, providers.single())
        }

        internal fun start(owner: Any, proxy: ProxyServer, settings: GatewaySettings,
                           environment: Map<String, String>, observations: BiConsumer<String, Map<String, Any>>,
                           provider: GatewayNativeProvider): GatewayRuntime {
            val credential = settings.startupCredential(environment)
            val waitingServer = settings.waitingServer?.let { name ->
                proxy.getServer(name).orElse(null)?.takeIf { it.serverInfo.name == name }
                    ?: throw GatewayConfigurationFailure("waiting-server must exactly match a Velocity [servers] name; omit it for pinned LimboAPI.")
            }
            settings.checkJournalDirectory()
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
                    waitingServer?.serverInfo?.name, waitingServer?.serverInfo?.address)
                    .also { cleanup.addFirst { it.close() } }
                val journal = try {
                    NativeClosureJournal(settings.journalDirectory, settings.backend,
                        UUID.fromString(credential.value.substringBefore('.')), settings.closures)
                } catch (_: OverlappingFileLockException) {
                    throw GatewayStartupFailure(GatewayStartupHint.JOURNAL_LOCKED)
                } catch (_: AccessDeniedException) {
                    throw GatewayStartupFailure(GatewayStartupHint.JOURNAL_PERMISSIONS)
                } catch (failure: Exception) {
                    if (failure is GatewayStartupFailure) throw failure
                    throw GatewayStartupFailure(GatewayStartupHint.JOURNAL_OPEN)
                }
                val journalCleanup = { journal.close() }; cleanup.addFirst(journalCleanup)
                val closureBackend = HttpLoginBackend(settings.backend, credential, closureHttp, clock)
                val closures = DurableNativeClosureLifecycle(journal, closureBackend, closureBackend, clock, settings.closures)
                cleanup.remove(journalCleanup); cleanup.addFirst { closures.close() }
                val platform = initializeProvider(GatewayStartupHint.PROVIDER_PREPARE) {
                    provider.prepare(proxy, settings, waitingServer, observations)
                }
                cleanup.addFirst { platform.close() }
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
                initializeProvider(GatewayStartupHint.PROVIDER_REGISTER) {
                    platform.register(owner, core, closures, services, confirmations)
                }
                discovery.start(core, settings.endpointInterval)
                val activityHttp = GatewayHttpTransport(settings.httpTimeout, 65_536)
                val activity = ActivityPublisher(core, HttpLoginBackend(settings.backend, credential, activityHttp, clock), activityHttp)
                cleanup.addFirst { activity.close() }
                activity.start()
                return GatewayRuntime(core, platform, confirmations, execution, closures, services,
                    listOf(serviceHttp, executionHttp, closureHttp), discovery, activity, provider.id)
            } catch (failure: Throwable) {
                cleanup.forEach { action -> try { action() } catch (_: Exception) { } }
                throw failure
            }
        }

        private inline fun <T> initializeProvider(hint: GatewayStartupHint, action: () -> T): T = try {
            action()
        } catch (failure: Exception) {
            if (failure is GatewayStartupFailure) throw failure
            throw GatewayStartupFailure(hint)
        } catch (_: LinkageError) {
            throw GatewayStartupFailure(hint)
        }
    }
}
