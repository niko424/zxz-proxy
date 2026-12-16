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
    private var tunnel: ProxyTunnel? = null
    private var worker: Thread? = null
    private val alive = AtomicBoolean(false)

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
            stopWorker()
            if (tun == null) {
                val b = Builder()
                    .setSession("ZYX PROXY APPS")
                    .setMtu(1400)
                    .addAddress("10.8.0.1", 32)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
                    .setBlocking(true)
                tun = b.establish() ?: throw IllegalStateException("establish() null")
            }
            alive.set(true)
            val t = ProxyTunnel(tun!!.fd, cfg.host, cfg.port, cfg.user, cfg.pass, cfg.proto)
            tunnel = t
            startForegroundNotif("Tersambung", "${cfg.host}:${cfg.port}")
            worker = Thread {
                try { t.start() } catch (e: Throwable) {
                    android.util.Log.e("ZyxVpn", "tunnel err: ${e.message}")
                }
                alive.set(false)
            }.also { it.start() }
        } catch (t: Throwable) {
            startForegroundNotif("Gagal tersambung", t.message ?: "error")
        }
    }

    private fun stopWorker() {
        alive.set(false)
        try { tunnel?.stop() } catch (_: Throwable) {}
        tunnel = null
        worker?.interrupt(); worker = null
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
        stopWorker()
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
