package com.chumpautomation.forgepal.theforge.orchestrator

import com.example.core.security.ApiCredentialStore
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

object LanHostValidator {

    fun validateLanBaseUrl(
        rawUrl: String,
        dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
    ): String? {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val rawHost = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return null
        if (rawHost.isEmpty()) return null

        if (!ApiCredentialStore.isLocalOrLanUrl(trimmed) && !isLiteralLocalOrLanIp(rawHost)) {
            return null
        }

        val resolved = runCatching { dnsResolver(rawHost) }.getOrNull().orEmpty()
        if (resolved.isEmpty()) return null
        if (!resolved.all(::isAllowedLanAddress)) {
            return null
        }
        return uri.toString().trimEnd('/')
    }

    fun isAllowedLanAddress(address: InetAddress): Boolean {
        val effective = extractIpv4IfMapped(address) ?: address
        if (effective.isLoopbackAddress || effective.isLinkLocalAddress || effective.isAnyLocalAddress) {
            return true
        }
        if (effective is Inet4Address) {
            val b = effective.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // RFC1918: 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16
            if (b0 == 10) return true
            if (b0 == 172 && b1 in 16..31) return true
            if (b0 == 192 && b1 == 168) return true
            return false
        }
        if (effective is Inet6Address) {
            // Unique Local Address fc00::/7
            val b0 = effective.address[0].toInt() and 0xFF
            return (b0 and 0xFE) == 0xFC
        }
        return false
    }

    private fun isLiteralLocalOrLanIp(host: String): Boolean {
        val isIpSyntax = host.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' } &&
            (host.contains('.') || host.contains(':'))
        if (!isIpSyntax) return false
        return runCatching {
            val addr = InetAddress.getByName(host)
            isAllowedLanAddress(addr)
        }.getOrDefault(false)
    }

    private fun extractIpv4IfMapped(address: InetAddress): Inet4Address? {
        if (address !is Inet6Address) return null
        val bytes = address.address
        if (bytes.size != 16) return null
        val isMapped = (0..9).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() &&
            bytes[11] == 0xFF.toByte()
        if (!isMapped) return null
        return runCatching {
            InetAddress.getByAddress(bytes.copyOfRange(12, 16)) as? Inet4Address
        }.getOrNull()
    }
}
