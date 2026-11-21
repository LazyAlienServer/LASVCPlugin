package com.LZAlien.lASVCPlugin.gateway.runtime

import com.LZAlien.lASVCPlugin.gateway.login.NativeSourceObserver

/** Provider supplies actual fixed-runtime listener mode, not an environment claim. */
interface SourceAwarePlatform {
    val proxyProtocolEnabled: Boolean
    fun installSourceObserver(observer: NativeSourceObserver)
}
