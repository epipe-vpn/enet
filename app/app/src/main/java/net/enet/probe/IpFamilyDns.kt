package net.enet.probe

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns

/**
 * Resolves the server host and keeps only the addresses of the requested IP
 * family. In AUTO mode IPv6 addresses are tried first, with IPv4 as fallback.
 * TLS SNI and certificate checks still use the original host name, so forcing
 * IPv4 or IPv6 does not break `wss://`.
 */
class IpFamilyDns(private val mode: IpMode) : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        if (mode == IpMode.AUTO) {
            // Stable sort: keeps the system order within each family.
            return all.sortedBy { it !is Inet6Address }
        }

        val wantV4 = mode == IpMode.V4
        val filtered = all.filter { if (wantV4) it is Inet4Address else it is Inet6Address }
        if (filtered.isEmpty()) {
            throw UnknownHostException(
                "$hostname: нет ${if (wantV4) "IPv4" else "IPv6"}-адресов",
            )
        }
        return filtered
    }
}
