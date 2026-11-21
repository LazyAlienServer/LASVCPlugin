package com.LZAlien.lASVCPlugin.gateway.login

import java.net.InetSocketAddress
import java.util.UUID

/** Optional evidence only. Caller captures immutable values on the exact native owner. */
fun interface NativeSourceObserver {
    fun observed(handle: UUID, attemptId: String, socketPeer: InetSocketAddress, playerPeer: InetSocketAddress)
}
