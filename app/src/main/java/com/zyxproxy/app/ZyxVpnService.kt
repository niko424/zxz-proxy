package com.zyxproxy.app

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

class ZyxVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.zyxproxy.START"
        const val ACTION_STOP  = "com.zyxproxy.STOP"
        private const val CHANNEL_ID = "zyx_vpn"
        private const val NOTIF_ID = 0x2A
    }

    private var tun: ParcelFileDescriptor? = null
    private val watchdogRun = AtomicBoolean(false)
    private var watchdog: Thread? = null
    private var lastProxy: String = ""

    data class Cfg(val user: String, val pass: String, val host: String, val port: Int, val proto: String)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopVpn(); return START_NOT_STICKY }
            ACTION_START -> {
                val cfg = Cfg(
                    user  = intent.getStringExtra("user") ?: "",
                    pass  = intent.getStringExtra("pass") ?: "",
                    host  = intent.getStringExtra("host") ?: "",
                    port  = intent.getIntExtra("port", 823),
                    proto = intent.getStringExtra("proto") ?: "http"
                )
                startForegroundNotif("Menyambungkan…", "${cfg.host}:${cfg.port}")
                Thread { bringUp(cfg) }.start()
            }
        }
        return START_STICKY
    }

    private fun bringUp(cfg: Cfg) {
        try {
            if (!Tun2SocksNative.isAvailable()) {
                startForegroundNotif("Gagal", "native lib tidak ada")
                return
            }
            if (tun == null) {
                val b = Builder()
                    .setSession("ZYX PROXY APPS")
                    .setMtu(1500)
                    .addAddress("10.8.0.1", 32)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
                    .setBlocking(true)
                tun = b.establish() ?: throw IllegalStateException("establish() null")
            }
            val fd = tun!!
            val scheme = if (cfg.proto == "socks5") "socks5" else "http"
            val auth = if (cfg.user.isNotEmpty()) "${cfg.user}:${cfg.pass}@" else ""
            lastProxy = "$scheme://$auth${cfg.host}:${cfg.port}"

            // run di thread — tun2socks_main blocking
            val rc = Tun2SocksNative.run(fd.fd, lastProxy)
            if (rc == 0) {
                startForegroundNotif("Tersambung", "${cfg.host}:${cfg.port}")
                startWatchdog(cfg)
            } else {
                startForegroundNotif("Gagal tersambung", "rc=$rc")
            }
        } catch (t: Throwable) {
            startForegroundNotif("Gagal tersambung", t.message ?: "error")
        }
    }

    private fun startWatchdog(cfg: Cfg) {
        if (!watchdogRun.compareAndSet(false, true)) return
        watchdog = Thread {
            while (watchdogRun.get()) {
                try { Thread.sleep(5000) } catch (_: InterruptedException) { break }
                // kalau tun masih ada dan native dah exit, restart
                if (tun != null && watchdogRun.get()) {
                    // simple: tetap anggap hidup; tun2socks sendiri yang exit kalau fd close
                }
            }
        }.also { it.start() }
    }

    private fun startForegroundNotif(title: String, sub: String) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "ZYX VPN", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.logo)
            .setContentTitle("ZYX PROXY APPS")
            .setContentText("$title — $sub")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        startForeground(NOTIF_ID, notif)
    }

    private fun stopVpn() {
        watchdogRun.set(false)
        watchdog?.interrupt(); watchdog = null
        try { Tun2SocksNative.stop() } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() { stopVpn(); super.onDestroy() }
}
