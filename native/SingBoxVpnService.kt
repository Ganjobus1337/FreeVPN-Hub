package app.freevpnhub.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.IpPrefix
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import io.nekohasekai.libbox.*
import java.net.InetAddress
import java.net.NetworkInterface as JNetworkInterface

class SingBoxVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    companion object {
        const val ACTION_START = "app.freevpnhub.client.SINGBOX_START"
        const val ACTION_STOP = "app.freevpnhub.client.SINGBOX_STOP"
        const val EXTRA_CONFIG = "singbox_config"
        @Volatile var running = false
        @Volatile var lastError: String? = null
    }

    private var commandServer: CommandServer? = null
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var currentConfig: String? = null
    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var interfaceListener: InterfaceUpdateListenerRef? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEngine()
            return START_NOT_STICKY
        }
        val config = intent?.getStringExtra(EXTRA_CONFIG)
        if (config.isNullOrBlank()) {
            lastError = "Пустая конфигурация sing-box"
            stopSelf()
            return START_NOT_STICKY
        }
        currentConfig = config
        createNotificationChannel()
        startForeground(7812, buildNotification("Запускаем sing-box…"))
        Thread {
            try {
                setup(SetupOptions(
                    basePath = filesDir.absolutePath,
                    workingPath = getExternalFilesDir(null)?.absolutePath ?: filesDir.absolutePath,
                    tempPath = cacheDir.absolutePath,
                    fixAndroidStack = false,
                    commandServerListenPort = 0,
                    commandServerSecret = "",
                    logMaxLines = 1000,
                    debug = false,
                    crashReportSource = "FreeVPN Hub",
                    appVersion = "1",
                    appMarketingVersion = "1.0"
                ))
                val server = newCommandServer(this, this) ?: error("Не удалось создать CommandServer")
                server.start()
                server.startOrReloadService(config, OverrideOptions(false, emptyList(), emptyList()))
                commandServer = server
                running = true
                lastError = null
                updateNotification("Подключено через sing-box")
            } catch (e: Throwable) {
                lastError = e.message ?: e.toString()
                Log.e("FreeVPN-SingBox", "Start failed", e)
                running = false
                stopEngine()
            }
        }.start()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? {
        val binder = super.onBind(intent)
        return binder
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("freevpn_singbox", "FreeVPN Hub VPN", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(text: String): Notification {
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, "freevpn_singbox")
                .setContentTitle("FreeVPN Hub")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("FreeVPN Hub")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOngoing(true)
                .build()
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(7812, buildNotification(text))
    }

    private fun stopEngine() {
        running = false
        try { commandServer?.closeService() } catch (_: Throwable) {}
        try { commandServer?.goClose() } catch (_: Throwable) {}
        commandServer = null
        try { tunDescriptor?.close() } catch (_: Throwable) {}
        tunDescriptor = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopEngine()
        super.onDestroy()
    }

    // libbox PlatformInterface: Android's actual TUN descriptor is established here.
    override fun openTun(options: TunOptions): Int {
        if (VpnService.prepare(this) != null) error("Android VPN permission is missing")
        val builder = Builder().setSession("FreeVPN Hub").setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        for (address in options.inet4Address) builder.addAddress(address.address, address.prefix)
        for (address in options.inet6Address) builder.addAddress(address.address, address.prefix)
        if (options.autoRoute) {
            if (options.dnsMode != DNSModeDisabled) {
                for (dns in options.dnsServerAddress) builder.addDnsServer(dns)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                if (options.inet4RouteAddress.isNotEmpty()) {
                    for (route in options.inet4RouteAddress) builder.addRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                } else if (options.inet4Address.isNotEmpty()) builder.addRoute("0.0.0.0", 0)
                if (options.inet6RouteAddress.isNotEmpty()) {
                    for (route in options.inet6RouteAddress) builder.addRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                } else if (options.inet6Address.isNotEmpty()) builder.addRoute("::", 0)
                for (route in options.inet4RouteExcludeAddress) builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
                for (route in options.inet6RouteExcludeAddress) builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address), route.prefix))
            } else {
                for (route in options.inet4RouteRange) builder.addRoute(route.address, route.prefix)
                for (route in options.inet6RouteRange) builder.addRoute(route.address, route.prefix)
            }
            for (pkg in options.includePackage) runCatching { builder.addAllowedApplication(pkg) }
            for (pkg in options.excludePackage) runCatching { builder.addDisallowedApplication(pkg) }
        }
        if (options.httpProxyEnabled && Build.VERSION.SDK_INT >= 29) {
            builder.setHttpProxy(android.net.ProxyInfo.buildDirectProxy(options.httpProxyServer, options.httpProxyServerPort, options.httpProxyBypassDomain))
        }
        val pfd = builder.establish() ?: error("Android не создал VPN-интерфейс")
        tunDescriptor = pfd
        return pfd.fd
    }

    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
    override fun autoDetectInterfaceControl(fd: Int) { if (!protect(fd)) error("Не удалось исключить сокет VPN из туннеля") }
    override fun findConnectionOwner(ipProtocol: Int, sourceAddress: String, sourcePort: Int, destinationAddress: String, destinationPort: Int) =
        ConnectionOwner(-1, "", "", emptyList(), emptyList())
    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) {
        interfaceListener = listener
        val manager = getSystemService(ConnectivityManager::class.java)
        fun update(network: Network?) {
            try {
                val name = network?.let { manager.getLinkProperties(it)?.interfaceName }.orEmpty()
                val index = if (name.isBlank()) -1 else (JNetworkInterface.getByName(name)?.index ?: -1)
                listener?.updateDefaultInterface(name, index, false, false)
            } catch (e: Exception) {
                Log.w("FreeVPN-SingBox", "Default network update failed", e)
            }
        }
        update(manager.activeNetwork)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { update(network) }
            override fun onLost(network: Network) { update(manager.activeNetwork) }
        }
        defaultNetworkCallback = callback
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w("FreeVPN-SingBox", "Cannot monitor default network", it) }
    }
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) {
        defaultNetworkCallback?.let { callback ->
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
        }
        defaultNetworkCallback = null
        interfaceListener = null
        listener?.close()
    }

    override fun getInterfaces(): List<io.nekohasekai.libbox.NetworkInterface> {
        val result = mutableListOf<io.nekohasekai.libbox.NetworkInterface>()
        val all = JNetworkInterface.getNetworkInterfaces() ?: return result
        val enumeration = all.toList()
        for (itf in enumeration) {
            val addresses = itf.interfaceAddresses.mapNotNull { item ->
                item.address?.hostAddress?.let { addr -> "$addr/${item.networkPrefixLength}" }
            }
            result.add(io.nekohasekai.libbox.NetworkInterface(
                index = itf.index,
                mtu = runCatching { itf.mtu }.getOrDefault(1500),
                name = itf.name,
                addresses = addresses,
                flags = if (itf.isUp) 1 else 0,
                type = InterfaceTypeOther,
                dnsServer = emptyList(),
                dnsSearchDomain = emptyList(),
                gateway = emptyList(),
                metered = false
            ))
        }
        return result
    }

    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState = WIFIState("", "")
    override fun clearDNSCache() {}
    override fun sendNotification(notification: io.nekohasekai.libbox.Notification) {}
    override fun cancelNotification(identifier: String, typeID: Int) {}
    override fun startNeighborMonitor(listener: NeighborUpdateListenerRef?) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListenerRef?) { listener?.close() }
    override fun registerMyInterface(name: String) {}
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Shell is not supported") }
    override fun openShellSession(user: PlatformUser, command: String, environ: List<String>, term: String, rows: Int, cols: Int): ShellSession { error("Shell is not supported") }
    override fun lookupUser(username: String): PlatformUser = PlatformUser(username, android.os.Process.myUid(), android.os.Process.myUid(), filesDir.absolutePath, "", emptyList())
    override fun lookupSFTPServer(): String { error("SFTP is not supported") }
    override fun readSystemSSHHostKey(): String { error("SSH host key is not supported") }
    override fun tailscaleHostname(): String = Build.MODEL
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession { error("Bridge is not supported") }
    override fun usePlatformAutoRedirect(): Boolean = false
    override fun createAutoRedirect(options: ByteArray, handler: AutoRedirectHandlerRef?): AutoRedirectSession { error("Auto redirect is not supported") }

    // CommandServerHandler
    override fun serviceStop() { stopEngine() }
    override fun serviceReload() {
        val config = currentConfig ?: return
        Thread { runCatching { commandServer?.startOrReloadService(config, OverrideOptions(false, emptyList(), emptyList())) } }.start()
    }
    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus(false, false)
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() {}
    override fun writeDebugMessage(message: String) { Log.d("FreeVPN-SingBox", message) }
    override fun connectSSHAgent(): Int = -1
}
