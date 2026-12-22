package app.freevpnhub.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.IpPrefix
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import java.net.InetAddress

class SingBoxVpnService : VpnService(), CommandServerHandler {
    companion object {
        const val ACTION_START = "app.freevpnhub.client.SINGBOX_START"
        const val ACTION_STOP = "app.freevpnhub.client.SINGBOX_STOP"
        const val EXTRA_CONFIG = "singbox_config"
        @JvmField @Volatile var running = false
        @JvmField @Volatile var lastError: String? = null
        @Volatile private var setupComplete = false
    }

    private val monitor by lazy { DefaultNetworkMonitor(this) }
    private val platform by lazy { CommyPlatformInterface(this, monitor) }
    private var commandServer: CommandServer? = null
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var currentConfig: String? = null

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
                ensureLibboxSetup()
                val server = Libbox.newCommandServer(this, platform)
                    ?: error("Libbox.newCommandServer вернул null")
                server.start()
                monitor.attach(server)
                server.startOrReloadService(config, OverrideOptions())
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

    private fun ensureLibboxSetup() {
        if (setupComplete) return
        val options = SetupOptions()
        options.setBasePath(filesDir.absolutePath)
        options.setWorkingPath(getExternalFilesDir(null)?.absolutePath ?: filesDir.absolutePath)
        options.setTempPath(cacheDir.absolutePath)
        options.setFixAndroidStack(false)
        options.setCommandServerListenPort(0)
        options.setCommandServerSecret("")
        options.setLogMaxLines(1000L)
        options.setDebug(false)
        Libbox.setup(options)
        setupComplete = true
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
                .setContentTitle("FreeVPN Hub").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_warning).setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("FreeVPN Hub").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_warning).setOngoing(true).build()
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(7812, buildNotification(text))
    }

    fun openTun(options: TunOptions): Int {
        val builder = Builder().setSession("FreeVPN Hub").setMtu(options.getMTU())
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)

        for (address in options.getInet4Address().drain()) builder.addAddress(address.address, address.length)
        for (address in options.getInet6Address().drain()) builder.addAddress(address.address, address.length)

        val dnsBox = runCatching { options.getDNSServerAddress() }.getOrNull()
        val dnsText = readStringBoxValue(dnsBox)
        val dnsServers = dnsText?.split(Regex("[,\\s]+"))?.filter { it.isNotBlank() }.orEmpty()
        if (dnsServers.isEmpty()) {
            builder.addDnsServer("1.1.1.1")
            builder.addDnsServer("8.8.8.8")
        } else {
            dnsServers.forEach { runCatching { builder.addDnsServer(it) } }
        }

        if (options.getAutoRoute()) {
            for (route in options.getInet4RouteRange().drain()) builder.addRoute(route.address, route.length)
            for (route in options.getInet6RouteRange().drain()) builder.addRoute(route.address, route.length)
            if (Build.VERSION.SDK_INT >= 33) {
                for (route in options.getInet4RouteExcludeAddress().drain()) {
                    runCatching { builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address), route.length)) }
                }
                for (route in options.getInet6RouteExcludeAddress().drain()) {
                    runCatching { builder.excludeRoute(IpPrefix(InetAddress.getByName(route.address), route.length)) }
                }
            }
            for (pkg in options.getIncludePackage().drain()) runCatching { builder.addAllowedApplication(pkg) }
            for (pkg in options.getExcludePackage().drain()) runCatching { builder.addDisallowedApplication(pkg) }
        }

        if (options.isHTTPProxyEnabled() && Build.VERSION.SDK_INT >= 29) {
            val bypass = options.getHTTPProxyBypassDomain().drain()
            runCatching {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(
                    options.getHTTPProxyServer(), options.getHTTPProxyServerPort(), bypass
                ))
            }
        }

        val descriptor = builder.establish() ?: error("VpnService.Builder.establish() вернул null")
        tunDescriptor?.let { runCatching { it.close() } }
        tunDescriptor = descriptor
        return descriptor.fd
    }

    private fun readStringBoxValue(box: Any?): String? {
        if (box == null) return null
        val getter = box.javaClass.methods.firstOrNull { it.name == "getValue" && it.parameterCount == 0 }
        if (getter != null) return runCatching { getter.invoke(box) as? String }.getOrNull()
        val field = box.javaClass.declaredFields.firstOrNull { it.name == "value" } ?: return null
        return runCatching {
            field.isAccessible = true
            field.get(box) as? String
        }.getOrNull()
    }

    private fun stopEngine() {
        running = false
        try { commandServer?.closeService() } catch (_: Throwable) {}
        try { commandServer?.close() } catch (_: Throwable) {}
        commandServer = null
        try { monitor.close() } catch (_: Throwable) {}
        try { tunDescriptor?.close() } catch (_: Throwable) {}
        tunDescriptor = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopEngine()
        super.onDestroy()
    }

    override fun serviceStop() { stopEngine() }
    override fun serviceReload() {
        val config = currentConfig ?: return
        Thread {
            runCatching { commandServer?.startOrReloadService(config, OverrideOptions()) }
        }.start()
    }
    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus().apply {
        setAvailable(false)
        setEnabled(false)
    }
    override fun setSystemProxyEnabled(enabled: Boolean) = Unit
    override fun writeDebugMessage(message: String) { Log.d("FreeVPN-SingBox", message) }
    override fun triggerNativeCrash() = Unit
    override fun connectSSHAgent(): Int = -1
}
