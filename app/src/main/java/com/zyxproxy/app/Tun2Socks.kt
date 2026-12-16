package com.zyxproxy.app

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object Tun2Socks {
    private const val TAG = "Tun2Socks"
    private var proc: Process? = null
    private var logThread: Thread? = null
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
        Log.i(TAG, "bin=${out.absolutePath} size=${out.length()}")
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
            Log.i(TAG, "cmd=${cmd.joinToString(" ")}")
            val pb = ProcessBuilder(cmd)
            pb.redirectErrorStream(true)
            proc = pb.start()

            logThread = Thread {
                try {
                    proc?.inputStream?.bufferedReader()?.useLines { lines ->
                        lines.forEach { Log.i(TAG, it) }
                    }
                } catch (_: Throwable) {}
            }.also { it.start() }

            val exited = proc!!.waitFor(1200, TimeUnit.MILLISECONDS)
            if (exited) {
                val code = proc!!.exitValue()
                Log.e(TAG, "exited early code=$code")
                false
            } else {
                Log.i(TAG, "running ok")
                true
            }
        } catch (t: Throwable) {
            Log.e(TAG, "start fail: ${t.message}")
            false
        }
    }

    fun stop() {
        try {
            proc?.destroy()
            if (!proc!!.waitFor(500, TimeUnit.MILLISECONDS)) {
                proc!!.destroyForcibly()
            }
        } catch (_: Throwable) {}
        proc = null
        logThread?.interrupt(); logThread = null
    }
}
