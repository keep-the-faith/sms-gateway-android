package pro.ktf.smsgateway.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import pro.ktf.smsgateway.GatewayApp
import pro.ktf.smsgateway.R
import pro.ktf.smsgateway.api.ApiServer
import pro.ktf.smsgateway.api.gatewayModule
import pro.ktf.smsgateway.di.ServerState
import pro.ktf.smsgateway.security.TlsMaterial
import pro.ktf.smsgateway.ui.MainActivity

/**
 * Foreground service hosting the HTTPS server. The server restarts when the port or the
 * certificate changes; nothing else (queue, receivers) depends on it.
 */
class GatewayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var server: ApiServer? = null
    private val wifiLocks = mutableListOf<WifiManager.WifiLock>()
    private var wakeLock: PowerManager.WakeLock? = null
    private val container get() = (application as GatewayApp).container

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(getString(R.string.notification_starting)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        if (job == null) {
            acquireLocks()
            job = scope.launch { run() }
        }
        return START_STICKY
    }

    private suspend fun run() {
        val container = container
        try {
            container.initialize()
        } catch (e: Exception) {
            container.serverState.value = ServerState(error = "Initialization failed: $e")
            container.events.add("server.error", e.toString())
            return
        }
        scope.launch { updateNotification() }
        scope.launch { container.queue.run() }
        combine(
            container.settings.flow.map { it.port }.distinctUntilChanged(),
            container.tls.material.filterNotNull(),
        ) { port, tls -> port to tls }
            .collectLatest { (port, tls) -> restartServer(port, tls) }
    }

    private fun restartServer(port: Int, tls: TlsMaterial) {
        val container = container
        server?.stop()
        server = null
        val apiServer = ApiServer(tls, port) { gatewayModule(container.apiDependencies) }
        container.serverState.value = try {
            val startupMs = apiServer.start()
            server = apiServer
            container.events.add("server.started", "port $port, Netty $startupMs ms")
            ServerState(running = true, port = port, startupMs = startupMs, startedAtMillis = System.currentTimeMillis())
        } catch (e: Exception) {
            apiServer.stop()
            container.events.add("server.error", e.toString())
            ServerState(port = port, error = e.toString())
        }
    }

    private suspend fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        combine(
            container.serverState,
            container.network.addresses,
            container.database.queueDao().observeCount(),
        ) { state, addresses, queued ->
            when {
                state.error != null -> getString(R.string.notification_error)
                !state.running -> getString(R.string.notification_starting)
                addresses.isEmpty() -> getString(R.string.notification_no_network)
                else -> getString(R.string.notification_running, "https://${addresses.first()}:${state.port}", queued)
            }
        }.distinctUntilChanged().collect { manager.notify(NOTIFICATION_ID, notification(it)) }
    }

    /**
     * The server must answer with the screen off. A foreground service alone does not stop the CPU
     * from sleeping, and the low-latency Wi-Fi lock only works with the screen on. The phone is
     * dedicated and plugged in, so the battery cost is accepted.
     */
    @Suppress("DEPRECATION") // FULL_HIGH_PERF is the only Wi-Fi lock that applies with the screen off.
    @SuppressLint("WakelockTimeout") // Held for the whole life of the service on purpose; released in onDestroy.
    private fun acquireLocks() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "smsgateway:server")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
        val wifi = getSystemService(WifiManager::class.java)
        listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WifiManager.WIFI_MODE_FULL_LOW_LATENCY).forEach { mode ->
            wifiLocks += wifi.createWifiLock(mode, "smsgateway:server:$mode").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        server?.stop()
        server = null
        wifiLocks.forEach { it.release() }
        wifiLocks.clear()
        wakeLock?.release()
        container.serverState.value = ServerState()
        container.events.add("server.stopped", "service destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_gateway)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "gateway"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            context.startForegroundService(Intent(context, GatewayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GatewayService::class.java))
        }
    }
}
