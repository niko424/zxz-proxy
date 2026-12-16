package com.zyxproxy.app

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket

class ZyxVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.zyxproxy.START"
        const val ACTION_STOP  = "com.zyxproxy.STOP"
        private const val CHANNEL_ID = "zyx_vpn"
        private const val NOTIF_ID = 0x2A
    }

    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopVpn(); return START_NOT_STICKY }
            ACTION_START -> {
                val user  = intent.getStringExtra("user") ?: ""
                val pass  = intent.getStringExtra("pass") ?: ""
                val host  = intent.getStringExtra("host") ?: ""
                val port  = intent.getIntExtra("port", 823)
                val proto = intent.getStringExtra("proto") ?: "http"
                startForegroundNotif("Menyambungkan…", "$host:$port")
                Thread { bringUp(user, pass, host, port, proto) }.start()
            }
        }
        return START_STICKY
    }

    private fun bringUp(user: String, pass: String, host: String, port: Int, proto: String) {
        try {
            val b = Builder()
                .setSession("ZYX PROXY APPS")
                .setMtu(1500)
                .addAddress("10.8.0.1", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                .setBlocking(true)
            tun = b.establish() ?: throw IllegalStateException("establish() null")

            if (HevBridge.isAvailable()) {
                Thread {
                    HevBridge.start(tun!!.fd, host, port, user, pass, proto)
                }.start()
                startForegroundNotif("Tersambung", "$host:$port")
                return
            }

            worker = Thread { runFallback(tun!!, host, port, user, pass, proto) }.also { it.start() }
            startForegroundNotif("Tersambung", "$host:$port")
        } catch (t: Throwable) {
            startForegroundNotif("Gagal tersambung", t.message ?: "error")
            stopVpn()
        }
    }

    private fun runFallback(fd: ParcelFileDescriptor, host: String, port: Int, user: String, pass: String, proto: String) {
        val input = FileInputStream(fd.fileDescriptor)
        val buf = ByteArray(32767)
        while (true) {
            val n = try { input.read(buf) } catch (_: Throwable) { break }
            if (n <= 0) break
            try {
                val p = if (proto == "socks5") Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
                        else Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
                Socket(p).use { s -> s.connect(InetSocketAddress(host, port), 5000) }
            } catch (_: Throwable) { }
        }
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
        Thread { try { HevBridge.stop() } catch (_: Throwable) {} }.start()
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        worker?.interrupt(); worker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { stopVpn(); super.onDestroy() }
}
