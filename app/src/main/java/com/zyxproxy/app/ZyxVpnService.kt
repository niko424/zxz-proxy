package com.zyxproxy.app

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.File

class ZyxVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.zyxproxy.START"
        const val ACTION_STOP  = "com.zyxproxy.STOP"
        private const val CHANNEL_ID = "zyx_vpn"
        private const val NOTIF_ID = 0x2A
    }

    private var tun: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopVpn(); return START_NOT_STICKY }
            ACTION_START -> {
                val user  = intent.getStringExtra("user") ?: ""
                val pass  = intent.getStringExtra("pass") ?: ""
                val host  = intent.getStringExtra("host") ?: ""
                val port  = intent.getIntExtra("port", 823)
                val proto = intent.getStringExtra("proto") ?: "socks5"
                startForegroundNotif("Menyambungkan…", "$host:$port")
                Thread { bringUp(user, pass, host, port, proto) }.start()
            }
        }
        return START_STICKY
    }

    private fun bringUp(user: String, pass: String, host: String, port: Int, proto: String) {
        try {
            if (!HevBridge.isAvailable()) {
                startForegroundNotif("Gagal", "lib hev tidak ke-load")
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
            val yamlPath = writeConfig(user, pass, host, port, proto)
            val rc = HevBridge.run(tun!!.fd, yamlPath)
            if (rc == 0) startForegroundNotif("Tersambung", "$host:$port")
            else startForegroundNotif("Gagal tersambung", "rc=$rc")
        } catch (t: Throwable) {
            startForegroundNotif("Gagal tersambung", t.message ?: "error")
        }
    }

    private fun writeConfig(user: String, pass: String, host: String, port: Int, proto: String): String {
        val f = File(filesDir, "hev.yaml")
        f.writeText("""
tunnel:
  name: tun0
  mtu: 1500
  multi-queue: false
  ipv4: 10.8.0.1
  ipv6: 'fc00::1'
  icmp: 'reply'
socks5:
  port: $port
  address: $host
  udp: 'udp'
  username: '$user'
  password: '$pass'
misc:
  log-level: info
  tcp-read-write-timeout: 300000
  udp-read-write-timeout: 60000
        """.trimIndent())
        return f.absolutePath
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
        try { HevBridge.stop() } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() { stopVpn(); super.onRevoke() }
    override fun onDestroy() { stopVpn(); super.onDestroy() }
}
