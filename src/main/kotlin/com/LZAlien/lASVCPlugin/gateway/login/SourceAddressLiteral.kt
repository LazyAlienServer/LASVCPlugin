package com.LZAlien.lASVCPlugin.gateway.login

import java.net.InetAddress

/** Numeric literals only, no host lookup, port, zone or interface disclosure. */
object SourceAddressLiteral {
    fun parse(value: String): String? {
        if (value.length !in 2..45) return null
        if (':' !in value) {
            val parts = value.split('.')
            if (parts.size != 4 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,2}")) || it.toInt() > 255 }) return null
            return InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray()).hostAddress
        }
        if (!value.matches(Regex("[0-9a-fA-F:]+"))) return null
        return try { val bytes = InetAddress.getByName(value).address
            if (bytes.size != 16) null else InetAddress.getByAddress(bytes).hostAddress
        } catch (_: Exception) { null }
    }
    fun observed(address: InetAddress): String = InetAddress.getByAddress(address.address).hostAddress
}
