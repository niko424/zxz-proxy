package com.zyxproxy.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Wrapper tun2socks (xjasonlyu/tun2socks) prebuilt arm64.
 * Binary di-extract dari assets ke filesDir, lalu di-exec dengan tun fd.
 */
object Tun2Socks {

    private var proc: Process? = null
    private var binPath: String? = null

    fun ensureBinary(ctx: Context): String {
        binPath?.let { if (File(it).exists()) return it }
        val out = File(ctx.filesDir, "tun2socks")
        if (!out.exists() || out.length() < 1024) {
            ctx.assets.open("tun2socks").use { inp ->
                FileOutputStream(out).use { o -> inp.copyTo(o) }
            }
            out.setExecutable(true, false)
        }
        binPath = out.absolutePath
        return out.absolutePath
    }

    fun start(
        ctx: Context,
        tunFd: Int,
        host: String,
        port: Int,
        user: String,
        pass: String,
        proto: String
    ): Boolean {
        stop()
        return try {
            val bin = ensureBinary(ctx)
            val scheme = if (proto == "socks5") "socks5" else "http"
            val auth = if (user.isNotEmpty()) "$user:$pass@" else ""
            val proxy = "$scheme://$auth$host:$port"
            val cmd = listOf(
                bin,
                "-device", "fd://$tunFd",
                "-proxy", proxy,
                "-loglevel", "info"
            )
            val pb = ProcessBuilder(cmd)
            pb.redirectErrorStream(true)
            proc = pb.start()
            // tunggu sebentar, kalau langsung exit → gagal
            val exited = proc!!.waitFor(800, TimeUnit.MILLISECONDS)
            if (exited) {
                val err = proc!!.inputStream.bufferedReader().readText()
                android.util.Log.e("Tun2Socks", "exited early: $err")
                false
            } else {
                android.util.Log.i("Tun2Socks", "running: $proxy")
                true
            }
        } catch (t: Throwable) {
            android.util.Log.e("Tun2Socks", "start fail: ${t.message}")
            false
        }
    }

    fun stop() {
        try { proc?.destroy() } catch (_: Throwable) {}
        proc = null
    }
}
