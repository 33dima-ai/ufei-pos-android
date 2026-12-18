package ru.ufei.pos

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

class LanDiscovery(private val context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val prefs = context.getSharedPreferences("ufei_pos_cfg", Context.MODE_PRIVATE)
    private val serviceType = "_ufeipos._tcp."
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun registerMasterServer(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = "UfeiPosMaster"
            serviceType = this@LanDiscovery.serviceType
            setPort(port)
        }
        regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) {}
            override fun onRegistrationFailed(s: NsdServiceInfo, err: Int) {}
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, err: Int) {}
        }
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)
        } catch (_: Exception) {}
    }

    fun discoverMasterServer(onFound: (String) -> Unit) {
        val savedIp = prefs.getString("last_master_url", "") ?: ""
        if (savedIp.isNotEmpty()) {
            onFound(savedIp)
        }

        discListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.contains("ufeipos")) {
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(si: NsdServiceInfo) {
                            val host = si.host?.hostAddress ?: return
                            val url = "http://$host:${si.port}"
                            prefs.edit().putString("last_master_url", url).apply()
                            onFound(url)
                        }
                    })
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discListener)
        } catch (_: Exception) {}

        // Параллельное сканирование Wi-Fi подсети на порт 8080
        scope.launch {
            while (isActive) {
                val found = scanSubnetForMaster(8080)
                if (found != null) {
                    prefs.edit().putString("last_master_url", found).apply()
                    onFound(found)
                }
                delay(15_000)
            }
        }
    }

    private fun scanSubnetForMaster(port: Int): String? {
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ipInt = wm.connectionInfo.ipAddress
            if (ipInt == 0) return null
            val prefix = "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}."
            for (i in 1..254) {
                val host = "$prefix$i"
                try {
                    val socket = Socket()
                    socket.connect(InetSocketAddress(host, port), 120)
                    socket.close()
                    val conn = URL("http://$host:$port/p2p/ping").openConnection() as HttpURLConnection
                    conn.connectTimeout = 300
                    conn.readTimeout = 300
                    if (conn.responseCode == 200) {
                        conn.disconnect()
                        return "http://$host:$port"
                    }
                    conn.disconnect()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return null
    }

    fun stop() {
        scope.cancel()
        try { regListener?.let { nsdManager.unregisterService(it) } } catch (_: Exception) {}
        try { discListener?.let { nsdManager.stopServiceDiscovery(it) } } catch (_: Exception) {}
    }
}
