package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.login.*
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.time.Duration
import java.util.Properties

/** Explicit local configuration;the Bearer value is obtained separately and is never a property. */
class GatewaySettings private constructor(
    val backend: URI, val confirmationOrigin: URI, val credentialEnvironment: String,
    val waitingServer: String?, val confirmationMessage: ConfirmationMessage,
    val login: LoginLimits, val httpTimeout: Duration, val serviceThreads: Int, val serviceQueue: Int,
    val confirmationInterval: Duration, val endpointInterval: Duration, val executionWait: Duration, val executionInterval: Duration,
    val executionTimeout: Duration, val executionBatch: Int, val journalDirectory: Path,
    val closures: NativeClosureLimits,
) {
    override fun toString() = "GatewaySettings(targets=[Velocity discovery], credential=[external])"

    internal fun startupCredential(environment: Map<String, String>): GatewayServiceCredential {
        requireConfiguration(environment["LASLOG_SCOPED_END_ENABLED"] != "true" && "LASLOG_SOURCE_PROVENANCE" !in environment) {
            "Unset LASLOG_SCOPED_END_ENABLED and LASLOG_SOURCE_PROVENANCE; stock does not support these features."
        }
        val value = environment[credentialEnvironment] ?: throw GatewayConfigurationFailure(
            "Set the environment variable named by credential-environment to the LASLOG gateway credential."
        )
        return try { GatewayServiceCredential(value) } catch (_: IllegalArgumentException) {
            throw GatewayConfigurationFailure(
                "credential-environment must name a variable holding the original LASLOG gateway credential, without a Bearer prefix."
            )
        }
    }

    internal fun checkJournalDirectory() {
        requireConfiguration(Files.isDirectory(journalDirectory, LinkOption.NOFOLLOW_LINKS)) {
            "Provision journal-directory as an exclusive, protected local directory (not a symlink)."
        }
    }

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
            requireConfiguration(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                "Install gateway.properties as a readable regular file (not a symlink); use the stock JAR init command."
            }
            try {
                requireConfiguration(Files.size(file) in 1..65_536) {
                    "gateway.properties must be between 1 and 65,536 bytes."
                }
                return parse(Files.readString(file, StandardCharsets.UTF_8), file.toAbsolutePath().parent)
            } catch (_: IOException) {
                throw GatewayConfigurationFailure("Cannot read gateway.properties; check permissions and UTF-8 encoding.")
            }
        }

        internal fun parse(text: String, directory: Path): GatewaySettings {
            val values = object : Properties() {
                override fun put(key: Any, value: Any): Any? {
                    requireConfiguration(!containsKey(key)) { "Duplicate gateway setting; keep only one entry per key." }
                    return super.put(key, value)
                }
            }
            try { values.load(StringReader(text)) } catch (failure: IllegalArgumentException) {
                if (failure is GatewayConfigurationFailure) throw failure
                throw GatewayConfigurationFailure("Invalid escape in gateway.properties; use UTF-8 and forward slashes in paths.")
            }
            fun required(key: String): String = (values.remove(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw GatewayConfigurationFailure("Missing gateway setting: $key")
            fun duration(key: String, low: Duration, high: Duration): Duration {
                val value = required(key)
                val result = try { Duration.parse(value) } catch (_: java.time.format.DateTimeParseException) {
                    throw GatewayConfigurationFailure("Invalid ISO-8601 duration: $key")
                }
                requireConfiguration(result in low..high && result.toMillis() > 0) { "$key must be between $low and $high." }
                return result
            }
            fun integer(key: String, range: IntRange): Int {
                val result = required(key).toIntOrNull()
                if (result == null || result !in range) {
                    throw GatewayConfigurationFailure("$key must be between ${range.first} and ${range.last}.")
                }
                return result
            }
            fun boolean(key: String): Boolean = when (required(key)) {
                "true" -> true; "false" -> false; else -> throw GatewayConfigurationFailure("$key must be true or false.")
            }
            fun uri(key: String): URI {
                val value = required(key)
                return try { URI.create(value) } catch (_: IllegalArgumentException) {
                    throw GatewayConfigurationFailure("Invalid URI: $key")
                }
            }
            fun endpoint(value: URI) = value.isAbsolute && value.host != null && value.rawUserInfo == null && value.rawQuery == null && value.rawFragment == null
            requireConfiguration(required("format") == "1") { "Set gateway configuration format=1." }
            val base = uri("backend-uri"); val origin = uri("confirmation-origin"); val loopback = boolean("allow-loopback-http")
            requireConfiguration(endpoint(base) && base.rawPath == "/api/v1/gateway/" &&
                (base.scheme == "https" || loopback && base.scheme == "http" && base.host in setOf("127.0.0.1", "localhost", "[::1]"))) {
                "backend-uri requires HTTPS with the exact /api/v1/gateway/ path; HTTP is only allowed on enabled loopback."
            }
            requireConfiguration(endpoint(origin) && origin.scheme == "https" && origin.rawPath in setOf("", "/")) {
                "confirmation-origin must be an HTTPS origin without a path, credentials, query or fragment."
            }
            val credential = required("credential-environment")
            requireConfiguration(Regex("[A-Z][A-Z0-9_]{0,127}").matches(credential)) {
                "credential-environment must contain the environment variable name, not its value."
            }
            requireConfiguration(required("login-ingress") == "direct") { "Set login-ingress=direct and use direct Minecraft ingress." }
            requireConfiguration(values.stringPropertyNames().none { it.startsWith("target.") }) {
                "Remove target.* settings; bind discovered endpoints in LASLOG."
            }
            val waitingServer = (values.remove("waiting-server") as? String)?.also {
                requireConfiguration(Regex("[A-Za-z0-9_-]{1,64}").matches(it)) {
                    "Omit waiting-server for Limbo or use an exact registered name (1–64 characters: A–Z, a–z, 0–9, _ or -)."
                }
            }
            val confirmationMessage = ConfirmationMessage.parse(values.remove("confirmation-message") as? String)
            val http = duration("http-timeout", Duration.ofMillis(100), Duration.ofSeconds(30))
            val service = duration("service-timeout", http, Duration.ofSeconds(60))
            val transfer = duration("transfer-timeout", Duration.ofMillis(100), Duration.ofMinutes(1))
            val waiting = duration("maximum-waiting", Duration.ofSeconds(1), Duration.ofMinutes(10))
            // Keep the stock connection bound explicit.
            val capacity = integer("maximum-connections", 1..128)
            val threads = integer("service-threads", 1..32); val queue = integer("service-queue", 1..100_000)
            val confirmation = duration("confirmation-interval", Duration.ofMillis(100), Duration.ofSeconds(30))
            val endpoints = duration("endpoint-interval", Duration.ofMillis(100), Duration.ofMinutes(5))
            val executionWait = duration("execution-wait", Duration.ofMillis(1), Duration.ofSeconds(20))
            val executionInterval = duration("execution-interval", Duration.ofMillis(10), Duration.ofSeconds(30))
            val executionTimeout = duration("execution-timeout", executionWait.plusMillis(1), Duration.ofSeconds(60))
            val batch = integer("execution-batch", 1..100)
            val journalPath = required("journal-directory")
            val journal = try { directory.resolve(journalPath).normalize().toAbsolutePath() } catch (_: InvalidPathException) {
                throw GatewayConfigurationFailure("Invalid path: journal-directory")
            }
            val records = integer("journal-maximum-records", 1..100_000)
            requireConfiguration(records >= capacity) { "journal-maximum-records must cover maximum-connections." }
            val bytes = integer("journal-maximum-bytes", 1024..16_777_216)
            val retention = duration("journal-retention", Duration.ofSeconds(1), Duration.ofDays(90))
            val interval = duration("journal-interval", Duration.ofMillis(10), Duration.ofMinutes(5))
            val timeout = duration("journal-request-timeout", Duration.ofMillis(100), Duration.ofSeconds(30))
            val recoveryBatch = integer("journal-batch", 1..records)
            requireConfiguration(values.isEmpty()) {
                "Unknown gateway setting; compare with gateway.properties.example. Do not add credential values or provider settings."
            }
            return GatewaySettings(base, origin, credential, waitingServer, confirmationMessage,
                LoginLimits(service, waiting, capacity, transfer), http, threads, queue, confirmation, endpoints,
                executionWait, executionInterval, executionTimeout, batch, journal,
                NativeClosureLimits(records, bytes, retention, interval, timeout, recoveryBatch))
        }
    }
}

// Only application-authored diagnostics may reach startup logs and the offline command.
internal open class GatewayConfigurationFailure(message: String) : IllegalArgumentException(message)

private class InvalidConfirmationMessage : GatewayConfigurationFailure(
    "Invalid gateway setting: confirmation-message; use one {{non-blank label}}, no other braces or control characters, and at most 256 UTF-16 code units."
)

internal inline fun requireConfiguration(condition: Boolean, message: () -> String) {
    if (!condition) throw GatewayConfigurationFailure(message())
}
