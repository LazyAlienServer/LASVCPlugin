package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.login.*
import java.io.StringReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.time.Duration
import java.util.Properties

/** Explicit local configuration;the Bearer value is obtained separately and is never a property. */
class GatewaySettings private constructor(
    val backend: URI, val confirmationOrigin: URI, val credentialEnvironment: String,
    val provider: String, val waitingServer: String?,
    val confirmationMessage: ConfirmationMessage,
    val login: LoginLimits, val httpTimeout: Duration, val serviceThreads: Int, val serviceQueue: Int,
    val confirmationInterval: Duration, val endpointInterval: Duration, val executionWait: Duration, val executionInterval: Duration,
    val executionTimeout: Duration, val executionBatch: Int, val journalDirectory: Path,
    val closures: NativeClosureLimits,
) {
    override fun toString() = "GatewaySettings(provider=$provider, targets=[Velocity discovery], credential=[external])"

    class ConfirmationMessage private constructor(val prefix: String, val label: String, val suffix: String) {
        companion object {
            private const val MAX_LENGTH = 256
            private const val DEFAULT = "按 T 打开聊天，然后点击 {{[打开网页确认本次连接]}}"
            private const val TEXT_CHAR = "[^{}\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]"
            private val TEMPLATE = Regex("($TEXT_CHAR*)\\{\\{($TEXT_CHAR+)\\}\\}($TEXT_CHAR*)")

            internal fun parse(value: String?): ConfirmationMessage {
                val text = value ?: DEFAULT
                if (text.length > MAX_LENGTH) throw InvalidConfirmationMessage()
                val (prefix, label, suffix) = TEMPLATE.matchEntire(text)?.destructured ?: throw InvalidConfirmationMessage()
                if (label.isBlank()) throw InvalidConfirmationMessage()
                return ConfirmationMessage(prefix, label, suffix)
            }
        }
    }

    companion object {
        fun load(file: Path): GatewaySettings {
            require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(file)) { "Gateway configuration must be a regular file" }
            require(Files.size(file) in 1..65_536) { "Gateway configuration size invalid" }
            return parse(Files.readString(file, StandardCharsets.UTF_8), file.toAbsolutePath().parent)
        }

        internal fun parse(text: String, directory: Path): GatewaySettings {
            val values = object : Properties() {
                override fun put(key: Any, value: Any): Any? {
                    require(!containsKey(key)) { "Duplicate gateway setting" }
                    return super.put(key, value)
                }
            }.apply { load(StringReader(text)) }
            fun required(key: String): String = (values.remove(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("Missing gateway setting: $key")
            fun duration(key: String, low: Duration, high: Duration): Duration {
                val result = try { Duration.parse(required(key)) } catch (_: Exception) { throw IllegalArgumentException("Invalid duration: $key") }
                require(result in low..high && result.toMillis() > 0) { "Invalid duration: $key" }; return result
            }
            fun integer(key: String, range: IntRange): Int {
                val result = required(key).toIntOrNull(); require(result != null && result in range) { "Invalid bound: $key" }; return result
            }
            fun boolean(key: String): Boolean = when (required(key)) {
                "true" -> true; "false" -> false; else -> throw IllegalArgumentException("Invalid boolean: $key")
            }
            fun uri(key: String): URI = try { URI.create(required(key)) } catch (_: Exception) { throw IllegalArgumentException("Invalid URI: $key") }
            fun endpoint(value: URI) = value.isAbsolute && value.host != null && value.rawUserInfo == null && value.rawQuery == null && value.rawFragment == null
            require(required("format") == "1") { "Unsupported gateway configuration format" }
            val base = uri("backend-uri"); val origin = uri("confirmation-origin"); val loopback = boolean("allow-loopback-http")
            require(endpoint(base) && base.rawPath == "/api/v1/gateway/" &&
                (base.scheme == "https" || loopback && base.scheme == "http" && base.host in setOf("127.0.0.1", "localhost", "[::1]"))) { "Invalid gateway backend URI" }
            require(endpoint(origin) && origin.scheme == "https" && origin.rawPath in setOf("", "/")) { "Invalid confirmation origin" }
            val credential = required("credential-environment")
            require(Regex("[A-Z][A-Z0-9_]{0,127}").matches(credential)) { "Invalid credential environment name" }
            val provider = required("provider")
            require(provider == "velocity-stock-4.1.0" || provider == "velocity-native-cutover-snapshot16") { "Unsupported gateway provider" }
            require(required("login-ingress") == "direct") { "Native login provenance requires direct Minecraft ingress" }
            require(values.stringPropertyNames().none { it.startsWith("target.") }) { "Manual target mappings are no longer supported; bind discovered endpoints in LASLOG" }
            val waitingServer = (values.remove("waiting-server") as? String)?.also {
                require(Regex("[A-Za-z0-9_-]{1,64}").matches(it)) { "Invalid waiting server" }
            }
            val confirmationMessage = ConfirmationMessage.parse(values.remove("confirmation-message") as? String)
            val http = duration("http-timeout", Duration.ofMillis(100), Duration.ofSeconds(30))
            val service = duration("service-timeout", http, Duration.ofSeconds(60))
            val transfer = duration("transfer-timeout", Duration.ofMillis(100), Duration.ofMinutes(1))
            val waiting = duration("maximum-waiting", Duration.ofSeconds(1), Duration.ofMinutes(10))
            // The pinned P provider's native registry has a verified hard capacity of128.
            val capacity = integer("maximum-connections", 1..128)
            val threads = integer("service-threads", 1..32); val queue = integer("service-queue", 1..100_000)
            val confirmation = duration("confirmation-interval", Duration.ofMillis(100), Duration.ofSeconds(30))
            val endpoints = duration("endpoint-interval", Duration.ofMillis(100), Duration.ofMinutes(5))
            val executionWait = duration("execution-wait", Duration.ofMillis(1), Duration.ofSeconds(20))
            val executionInterval = duration("execution-interval", Duration.ofMillis(10), Duration.ofSeconds(30))
            val executionTimeout = duration("execution-timeout", executionWait.plusMillis(1), Duration.ofSeconds(60))
            val batch = integer("execution-batch", 1..100)
            val journal = directory.resolve(required("journal-directory")).normalize().toAbsolutePath()
            val records = integer("journal-maximum-records", 1..100_000)
            require(records >= capacity) { "Closure capacity must cover tracked connections" }
            val bytes = integer("journal-maximum-bytes", 1024..16_777_216)
            val retention = duration("journal-retention", Duration.ofSeconds(1), Duration.ofDays(90))
            val interval = duration("journal-interval", Duration.ofMillis(10), Duration.ofMinutes(5))
            val timeout = duration("journal-request-timeout", Duration.ofMillis(100), Duration.ofSeconds(30))
            val recoveryBatch = integer("journal-batch", 1..records)
            require(values.isEmpty()) { "Unknown gateway setting" }
            return GatewaySettings(base, origin, credential, provider, waitingServer, confirmationMessage,
                LoginLimits(service, waiting, capacity, transfer), http, threads, queue, confirmation, endpoints,
                executionWait, executionInterval, executionTimeout, batch, journal,
                NativeClosureLimits(records, bytes, retention, interval, timeout, recoveryBatch))
        }
    }
}

internal class InvalidConfirmationMessage : IllegalArgumentException(
    "Invalid gateway setting: confirmation-message; use one {{non-blank label}}, no other braces or control characters, and at most 256 UTF-16 code units."
)
