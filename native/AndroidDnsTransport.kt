package app.freevpnhub.client

import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * Uses Android's underlying physical Network for local lookups. Returning null
 * from PlatformInterface.localDNSTransport() makes sing-box try /etc/resolv.conf,
 * which Android does not provide.
 */
internal class AndroidDnsTransport(private val monitor: DefaultNetworkMonitor) : LocalDNSTransport {
    override fun raw(): Boolean = false

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        ctx.errorCode(2)
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        val host = domain.trimEnd('.')
        if (host.isBlank()) {
            ctx.errorCode(1)
            return
        }
        val addresses = runCatching {
            val physical = monitor.defaultNetwork
            if (physical != null) physical.getAllByName(host) else throw IllegalStateException("No underlying network")
        }.getOrElse {
            ctx.errorCode(2)
            return
        }
        val filtered = addresses.filter {
            when (network) {
                "ip4" -> it is Inet4Address
                "ip6" -> it is Inet6Address
                else -> true
            }
        }.mapNotNull { it.hostAddress?.substringBefore('%') }
        ctx.success(filtered.joinToString("\n"))
    }
}
