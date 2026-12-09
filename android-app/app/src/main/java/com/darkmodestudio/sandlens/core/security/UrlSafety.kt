package com.darkmodestudio.sandlens.core.security

import okhttp3.Dns
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

object UrlSafety {
    fun isPublicAddress(addr: InetAddress): Boolean =
        !(addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress)

    fun isSafePublicHttps(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        if (host == "localhost" || host.endsWith(".local")) return false
        val addrs = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
        return addrs.isNotEmpty() && addrs.all(::isPublicAddress)
    }
}

class PublicInternetDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val h = hostname.lowercase()
        if (h == "localhost" || h.endsWith(".local")) {
            throw UnknownHostException("Blocked local host: $hostname")
        }
        val addrs = Dns.SYSTEM.lookup(hostname).filter(UrlSafety::isPublicAddress)
        if (addrs.isEmpty()) throw UnknownHostException("No public IP for $hostname")
        return addrs
    }
}
