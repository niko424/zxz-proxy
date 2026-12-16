package com.zyxproxy.app

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import java.io.File

class ZyxVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.zyxproxy.START"
        const val ACTION_STOP  = "com.zyxproxy.STOP"
        private const val CHANNEL_ID = "zyx_vpn"
        private const val NOTIF_ID = 0x2A
        private const val TAG = "ZyxVpn"
    }

    private var tun: ParcelFileDescriptor? = null

    private fun log(msg: String) {
        Log.i(TAG, msg)
        try {
            File(filesDir, "zyx.log").appendText("${System.currentTimeMillis()} $msg\n")
        } catch (_: Throwable) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_STOP -> { stopVpn(); return START_NOT_STICKY }
                ACTION_START -> {
                    val user  = intent.getStringExtra("user") ?: ""
                    val pass  = intent.getStringExtra("pass") ?: ""
                    val host  = intent.getStringExtra("host") ?: ""
                    val port  = intent.getIntExtra("port", 823)
                    val proto = intent.getStringExtra("proto") ?: "socks5"
                    startForegroundNotif("Menyambungkan…", "$host:$port")
                    log("onStart host=$host port=$port proto=$proto user=${user.take(12)}")
                    Thread {
                        try { bringUp(user, pass, host, port, proto) }
                        catch (t: Throwable) {
                            log("bringUp outer crash: ${t.javaClass.simpleName}: ${t.message}")
                            startForegroundNotif("Gagal", t.message ?: "crash")
                        }
                    }.start()
                }
            }
        } catch (t: Throwable) {
            log("onStart crash: ${t.javaClass.simpleName}: ${t.message}")
        }
        return START_STICKY
    }

    private fun bringUp(user: String, pass: String, host: String, port: Int, proto: String) {
        log("step 1: check HevBridge")
        if (!HevBridge.isAvailable()) {
            log("hev not available: ${HevBridge.loadError}")
            startForegroundNotif("Gagal", "hev load: ${HevBridge.loadError}")
            return
        }
        log("step 2: establish tun")
        val b = Builder()
            .setSession("ZYX PROXY APPS")
            .setMtu(1500)
            .addAddress("10.8.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .setBlocking(true)
        val fd = b.establish()
        if (fd == null) {
            log("establish null — VPN permission belum di-approve")
            startForegroundNotif("Gagal", "VPN permission belum di-approve")
            return
        }
        tun = fd
        log("step 3: tun fd=${fd.fd}, tulis yaml")
        val yamlPath = writeConfig(user, pass, host, port)
        log("yaml -> $yamlPath")
        log("step 4: HevBridge.run")
        val rc = HevBridge.run(fd.fd, yamlPath)
        log("hev run rc=$rc")
        if (rc == 0) startForegroundNotif("Tersambung", "$host:$port")
        else startForegroundNotif("Gagal tersambung", "rc=$rc")
    }

    private fun writeConfig(user: String, pass: String, host: String, port: Int): String {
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
        try {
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
        } catch (t: Throwable) {
            log("notif crash: ${t.message}")
        }
    }

    private fun stopVpn() {
        log("stopVpn called")
        try { HevBridge.stop() } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() { stopVpn(); super.onRevoke() }
    override fun onDestroy() { stopVpn(); super.onDestroy() }
}
