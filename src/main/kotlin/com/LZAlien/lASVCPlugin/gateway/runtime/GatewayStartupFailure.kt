package com.LZAlien.lASVCPlugin.gateway.runtime

/** Fixed operator hints shared with the separately compiled stock provider. */
enum class GatewayStartupHint(val diagnostic: String) {
    STOCK_PACKAGE("Install exactly one LASVCPlugin stock-all JAR; remove plain, all and older plugin JARs."),
    VELOCITY_PIN("Use the reviewed official Velocity 4.1.0 build 22 JAR; check its SHA-256."),
    LIMBO_MISSING("Install and load pinned LimboAPI for default waiting, or explicitly configure a restricted waiting-server."),
    LIMBO_PIN("Replace the loaded LimboAPI with the reviewed aVJOZwdS JAR, not another SNAPSHOT; check its SHA-256."),
    PROVIDER_PREPARE("Cannot initialize the stock provider; check pinned dependencies and the selected waiting mode."),
    PROVIDER_REGISTER("Cannot activate the stock provider; check the waiting configuration and co-installed plugins."),
    COMMAND_CONFLICT("Another plugin registered /laslog; remove the conflict before starting LASVCPlugin."),
    JOURNAL_LOCKED("journal-directory is already owned; stop the other instance or use a separately provisioned directory."),
    JOURNAL_PERMISSIONS("Cannot access journal-directory; check ownership and permissions for the Velocity account."),
    JOURNAL_OWNER("The existing journal belongs to another gateway or backend-uri; restore the matching settings and preserve the journal."),
    JOURNAL_OPEN("Cannot open the journal; check its local storage, permissions, snapshot and atomic replacement support. Preserve existing files."),
}

class GatewayStartupFailure(hint: GatewayStartupHint) : IllegalStateException(hint.diagnostic)
