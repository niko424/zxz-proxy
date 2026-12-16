package com.zyxproxy.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.ProxyInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * System-wide HTTP proxy (bukan tun/VPN). Set ConnectivityManager proxy
 * supaya Chrome + WebView lewat gw.dataimpulse.com:823.
 * App lain yang gak ngikutin system proxy → tetap konek langsung.
 */
class ZyxVpnService : Service() {

    companion object {
        const val ACTION_START = "com.zyxproxy.START"
        const val ACTION_STOP  = "com.zyxproxy.STOP"
        private const val CHANNEL_ID = "zyx_vpn"
        private const val NOTIF_ID = 0x2A
        private const val TAG = "ZyxProxy"
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopProxy(); return START_NOT_STICKY }
            ACTION_START -> {
                val user  = intent.getStringExtra("user") ?: ""
                val pass  = intent.getStringExtra("pass") ?: ""
                val host  = intent.getStringExtra("host") ?: ""
                val port  = intent.getIntExtra("port", 823)
                startForegroundNotif("Menyambungkan…", "$host:$port")
                setProxy(user, pass, host, port)
            }
        }
        return START_STICKY
    }

    private fun setProxy(user: String, pass: String, host: String, port: Int) {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val info: ProxyInfo = if (Build.VERSION.SDK_INT >= 29) {
                // API 29+: pake pac / url — set manual via ProxyInfo.buildDirectProxy? 
                // ProxyInfo(host, port, null, ...) buat manual:
                // API 29 constructor: ProxyInfo(ProxyInfo.Builder)
                ProxyInfo.Builder()
                    .setHost(host)
                    .setPort(port)
                    .setExclusionList(arrayOf("localhost", "127.0.0.1"))
                    .build()
            } else {
                @Suppress("DEPRECATION")
                ProxyInfo.buildDirectProxy(host, port, listOf("localhost", "127.0.0.1"))
            }
            cm.setGlobalProxy(info)
            Log.i(TAG, "global proxy set: $host:$port user=${user.take(8)}…")
            startForegroundNotif("Tersambung", "$host:$port")
        } catch (t: Throwable) {
            Log.e(TAG, "set proxy fail: ${t.message}")
            startForegroundNotif("Gagal", t.message ?: "error")
        }
    }

    private fun stopProxy() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.setGlobalProxy(null)
            Log.i(TAG, "proxy cleared")
        } catch (_: Throwable) {}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundNotif(title: String, sub: String) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "ZYX PROXY", NotificationManager.IMPORTANCE_LOW)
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

    override fun onDestroy() { stopProxy(); super.onDestroy() }
}
