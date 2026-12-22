package app.freevpnhub.client

import android.net.ConnectivityManager
import android.os.Build
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.Libbox
import java.net.InetAddress
import java.net.InetSocketAddress

internal class CommyPlatformInterface(
    private val service: SingBoxVpnService,
    private val monitor: DefaultNetworkMonitor,
) : PlatformInterface {
    private val dns: LocalDNSTransport = AndroidDnsTransport(monitor)

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
    override fun autoDetectInterfaceControl(fd: Int) {
        if (!service.protect(fd)) throw IllegalStateException("VpnService.protect($fd) failed")
    }
    override fun openTun(options: TunOptions): Int = service.openTun(options)
    override fun useProcFS(): Boolean = false

    override fun findConnectionOwner(
        ipProtocol: Int, sourceAddress: String, sourcePort: Int,
        destinationAddress: String, destinationPort: Int,
    ): ConnectionOwner {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw UnsupportedOperationException("Android 10+ required")
        val cm = service.getSystemService(ConnectivityManager::class.java)
            ?: throw IllegalStateException("ConnectivityManager unavailable")
        val uid = cm.getConnectionOwnerUid(
            ipProtocol,
            InetSocketAddress(InetAddress.getByName(sourceAddress), sourcePort),
            InetSocketAddress(InetAddress.getByName(destinationAddress), destinationPort),
        )
        return ConnectionOwner().apply {
            setUserId(uid)
            setUserName(service.packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty())
            setProcessPath("")
            setAndroidPackageNames(StringArray(service.packageManager.getPackagesForUid(uid)?.filterNotNull().orEmpty()))
        }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) = monitor.register(listener)
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) = monitor.unregister(listener)
    override fun getInterfaces(): NetworkInterfaceIterator = InterfaceArray(monitor.interfaces())
    override fun underNetworkExtension(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState? = null
    override fun systemCertificates(): StringIterator = StringArray.EMPTY
    override fun localDNSTransport(): LocalDNSTransport = dns
    override fun clearDNSCache() = Unit
    override fun sendNotification(notification: io.nekohasekai.libbox.Notification) = Unit
}
