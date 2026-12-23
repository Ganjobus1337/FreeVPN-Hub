package app.freevpnhub.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import org.json.JSONObject
import java.lang.reflect.Proxy

class XrayVpnService : VpnService() {
    companion object {
        const val ACTION_START = "app.freevpnhub.client.XRAY_START"
        const val ACTION_STOP = "app.freevpnhub.client.XRAY_STOP"
        const val EXTRA_CONFIG = "xray_config"
        @JvmField @Volatile var running = false
        @JvmField @Volatile var lastError: String? = null
    }

    private var tun: ParcelFileDescriptor? = null
    private var xrayClass: Class<*>? = null
    private var controller: Any? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEngine()
            return START_NOT_STICKY
        }
        val config = intent?.getStringExtra(EXTRA_CONFIG)
        if (config.isNullOrBlank()) {
            lastError = "Пустая конфигурация Xray"
            stopSelf()
            return START_NOT_STICKY
        }
        createNotificationChannel()
        startForeground(7813, buildNotification("Запускаем Xray…"))
        Thread {
            try {
                startEngine(config)
            } catch (e: Throwable) {
                lastError = e.message ?: e.toString()
                Log.e("FreeVPN-Xray", "Start failed", e)
                running = false
                stopEngine()
            }
        }.start()
        return START_NOT_STICKY
    }

    private fun startEngine(rawConfig: String) {
        stopCoreOnly()
        val builder = Builder()
            .setSession("FreeVPN Hub")
            .setMtu(1400)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        runCatching { builder.addAddress("fdfe:dcba:9876::1", 126); builder.addRoute("::", 0) }
        tun = builder.establish() ?: error("Android не создал VPN-интерфейс")

        val config = JSONObject(rawConfig)
        val env = config.optJSONObject("env") ?: JSONObject().also { config.put("env", it) }
        env.put("xray.tun.fd", tun!!.fd.toString())

        val lib = Class.forName("libXray.LibXray")
        xrayClass = lib
        val dialerInterface = Class.forName("libXray.DialerController")
        controller = Proxy.newProxyInstance(
            dialerInterface.classLoader,
            arrayOf(dialerInterface)
        ) { _, method, args ->
            if (method.name.equals("protectFd", true)) {
                val fd = (args?.get(0) as? Number)?.toInt() ?: -1
                fd >= 0 && protect(fd)
            } else {
                when (method.name) {
                    "toString" -> "FreeVPN Hub socket protector"
                    "hashCode" -> System.identityHashCode(this)
                    "equals" -> false
                    else -> false
                }
            }
        }

        val register = lib.methods.firstOrNull {
            it.name.equals("registerDialerController", true) && it.parameterCount == 1
        } ?: error("В libXray не найден registerDialerController")
        register.invoke(null, controller)

        val setDns = lib.methods.firstOrNull {
            it.name.equals("setDNS", true) && it.parameterCount == 2
        }
        setDns?.invoke(null, controller, "1.1.1.1:53")

        val request = JSONObject()
            .put("apiVersion", 3)
            .put("method", "runXray")
            .put("payload", JSONObject().put("xrayJson", config.toString()))
        val response = invokeXray(request.toString())
        val result = JSONObject(response)
        if (!result.optBoolean("success", false)) {
            error(result.optString("error", "Xray не смог запуститься"))
        }
        running = true
        lastError = null
        updateNotification("Xray запущен · VLESS")
    }

    private fun invokeXray(request: String): String {
        val lib = xrayClass ?: Class.forName("libXray.LibXray")
        val method = lib.methods.firstOrNull {
            it.name.equals("invoke", true) && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        } ?: error("В libXray не найден метод invoke(String)")
        return method.invoke(null, request) as? String ?: error("Пустой ответ Xray")
    }

    private fun stopCoreOnly() {
        if (xrayClass != null) {
            runCatching {
                val request = JSONObject()
                    .put("apiVersion", 3)
                    .put("method", "stopXray")
                    .put("payload", JSONObject())
                invokeXray(request.toString())
            }
        }
        running = false
    }

    private fun stopEngine() {
        stopCoreOnly()
        runCatching {
            xrayClass?.methods?.firstOrNull { it.name.equals("resetDNS", true) && it.parameterCount == 0 }?.invoke(null)
        }
        runCatching { tun?.close() }
        tun = null
        controller = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("freevpn_xray", "FreeVPN Hub VPN", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, "freevpn_xray")
                .setContentTitle("FreeVPN Hub").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_warning).setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("FreeVPN Hub").setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_warning).setOngoing(true).build()
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(7813, buildNotification(text))
    }

    override fun onDestroy() {
        stopEngine()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)
}
