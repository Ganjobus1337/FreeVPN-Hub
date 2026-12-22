package app.freevpnhub.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import java.net.NetworkInterface as JavaNetworkInterface
import java.util.concurrent.CopyOnWriteArrayList

internal class DefaultNetworkMonitor(context: Context) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val listeners = CopyOnWriteArrayList<InterfaceUpdateListener>()
    @Volatile var defaultNetwork: Network? = null
        private set
    @Volatile private var commandServer: CommandServer? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    init { defaultNetwork = choosePhysicalNetwork() }

    fun attach(server: CommandServer) { commandServer = server }

    fun register(listener: InterfaceUpdateListener) {
        listeners.addIfAbsent(listener)
        if (callback == null) startWatching()
        publish(listener)
    }

    fun unregister(listener: InterfaceUpdateListener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) stopWatching()
    }

    fun close() {
        listeners.clear()
        stopWatching()
        commandServer = null
        defaultNetwork = null
    }

    private fun startWatching() {
        val cm = manager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (isPhysical(network)) update(network)
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) update(network)
            }
            override fun onLost(network: Network) {
                if (defaultNetwork == network) update(choosePhysicalNetwork(exclude = network))
            }
        }
        callback = watcher
        runCatching { cm.registerNetworkCallback(request, watcher) }
            .onFailure { callback = null }
    }

    private fun stopWatching() {
        val current = callback ?: return
        callback = null
        runCatching { manager?.unregisterNetworkCallback(current) }
    }

    private fun isPhysical(network: Network): Boolean {
        val caps = manager?.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }

    private fun choosePhysicalNetwork(exclude: Network? = null): Network? {
        val cm = manager ?: return null
        val active = cm.activeNetwork
        if (active != null && active != exclude && isPhysical(active)) return active
        @Suppress("DEPRECATION")
        return runCatching { cm.allNetworks.firstOrNull { it != exclude && isPhysical(it) } }.getOrNull()
    }

    private fun update(network: Network?) {
        if (defaultNetwork == network) return
        defaultNetwork = network
        listeners.forEach(::publish)
        runCatching { commandServer?.resetNetwork() }
    }

    private fun publish(listener: InterfaceUpdateListener) {
        val network = defaultNetwork
        val name = network?.let { manager?.getLinkProperties(it)?.interfaceName }.orEmpty()
        val index = if (name.isBlank()) -1 else
            runCatching { JavaNetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
        val metered = network?.let { manager?.getNetworkCapabilities(it) }
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)?.not() ?: false
        runCatching { listener.updateDefaultInterface(name, index, metered, false) }
    }

    fun interfaces(): List<LibboxNetworkInterface> {
        val result = mutableListOf<LibboxNetworkInterface>()
        val all = runCatching { JavaNetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        for (source in all) {
            val addresses = source.interfaceAddresses.mapNotNull { item ->
                item.address?.hostAddress?.substringBefore('%')?.let { "$it/${item.networkPrefixLength}" }
            }
            val item = LibboxNetworkInterface()
            item.setIndex(source.index)
            item.setMTU(runCatching { source.mtu }.getOrDefault(1500))
            item.setName(source.name)
            item.setAddresses(StringArray(addresses))
            var flags = 0
            runCatching {
                if (source.isUp) flags = flags or 1 or 32
                if (source.isLoopback) flags = flags or 4
                if (source.isPointToPoint) flags = flags or 8
                if (source.supportsMulticast()) flags = flags or 16
            }
            item.setFlags(flags)
            item.setType(Libbox.InterfaceTypeOther)
            item.setDNSServer(StringArray(emptyList()))
            item.setMetered(false)
            result += item
        }
        return result
    }
}
