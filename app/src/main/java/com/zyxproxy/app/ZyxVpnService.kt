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
    private var lastCfg: Cfg? = null
    private val watchdogRun = AtomicBoolean(false)
    private var watchdog: Thread? = null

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
                lastCfg = cfg
                startForegroundNotif("Menyambungkan…", "${cfg.host}:${cfg.port}")
                Thread { bringUp(cfg) }.start()
            }
        }
        return START_STICKY
    }

    private fun bringUp(cfg: Cfg) {
        try {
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
            val ok = Tun2Socks.start(applicationContext, fd.fd, cfg.host, cfg.port, cfg.user, cfg.pass, cfg.proto)
            if (ok) {
                startForegroundNotif("Tersambung", "${cfg.host}:${cfg.port}")
                startWatchdog()
            } else {
                startForegroundNotif("Gagal tersambung", "tun2socks error — cek t2s.log")
                // jangan stop self, biar user bisa klik Hubungkan lagi
            }
        } catch (t: Throwable) {
            startForegroundNotif("Gagal tersambung", t.message ?: "error")
        }
    }

    private fun startWatchdog() {
        if (!watchdogRun.compareAndSet(false, true)) return
        watchdog = Thread {
            while (watchdogRun.get()) {
                try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
                if (!Tun2Socks.isRunning() && watchdogRun.get()) {
                    val c = lastCfg ?: break
                    startForegroundNotif("Menyambungkan ulang…", "${c.host}:${c.port}")
                    val fd = tun ?: continue
                    val ok = Tun2Socks.start(applicationContext, fd.fd, c.host, c.port, c.user, c.pass, c.proto)
                    if (ok) startForegroundNotif("Tersambung", "${c.host}:${c.port}")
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
        Tun2Socks.stop()
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** dipanggil kalau VPN dimatikan dari OS / app lain */
    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() { stopVpn(); super.onDestroy() }
}
