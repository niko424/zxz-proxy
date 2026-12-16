package com.zyxproxy.app

import android.content.Context
import android.os.Environment
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object Tun2Socks {
    private const val TAG = "Tun2Socks"
    private var proc: Process? = null
    private var logThread: Thread? = null
    private var binPath: String? = null
    private var logFile: File? = null

    fun initLog(ctx: Context) {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(ctx.filesDir, "logs").also { it.mkdirs() }
        logFile = File(dir, "t2s.log")
        try { logFile?.writeText("=== ${System.currentTimeMillis()} ===\n") } catch (_: Throwable) {}
    }

    private fun wlog(msg: String) {
        Log.i(TAG, msg)
        try { logFile?.appendText(msg + "\n") } catch (_: Throwable) {}
    }

    fun ensureBinary(ctx: Context): String {
        binPath?.let { if (File(it).exists()) return it }

        // Android 15: exec dari filesDir diblok (W^X). coba nativeLibraryDir dulu.
        val native = File(ctx.applicationInfo.nativeLibraryDir, "libtun2socks.so")
        if (native.exists() && native.canExecute()) {
            binPath = native.absolutePath
            wlog("using nativeLib: ${native.absolutePath} size=${native.length()}")
            return binPath!!
        }

        // fallback: extract ke cacheDir (debug apk boleh exec dari sini)
        val out = File(ctx.codeCacheDir, "tun2socks")
        if (!out.exists() || out.length() < 1024) {
            ctx.assets.open("tun2socks").use { inp ->
                FileOutputStream(out).use { o -> inp.copyTo(o) }
            }
            out.setExecutable(true, false)
        }
        binPath = out.absolutePath
        wlog("using codeCacheDir: ${out.absolutePath} size=${out.length()} exec=${out.canExecute()}")
        return binPath!!
    }

    fun isRunning(): Boolean {
        val p = proc ?: return false
        return try { p.exitValue(); false } catch (_: IllegalThreadStateException) { true }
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
        initLog(ctx)
        stop()
        return try {
            val bin = ensureBinary(ctx)
            val scheme = if (proto == "socks5") "socks5" else "http"
            val auth = if (user.isNotEmpty()) "$user:$pass@" else ""
            val proxy = "$scheme://$auth$host:$port"
            val cmd = listOf(bin, "-device", "fd://$tunFd", "-proxy", proxy, "-loglevel", "info")
            wlog("cmd=${cmd.joinToString(" ")}")
            val pb = ProcessBuilder(cmd)
            pb.redirectErrorStream(true)
            proc = pb.start()

            logThread = Thread {
                try {
                    proc?.inputStream?.bufferedReader()?.useLines { lines ->
                        lines.forEach { wlog("OUT: $it") }
                    }
                } catch (t: Throwable) { wlog("logThread err: ${t.message}") }
            }.also { it.start() }

            val exited = proc!!.waitFor(1500, TimeUnit.MILLISECONDS)
            if (exited) {
                wlog("exited early code=${proc!!.exitValue()}")
                false
            } else {
                wlog("running ok")
                true
            }
        } catch (t: Throwable) {
            wlog("start fail: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    fun stop() {
        try {
            proc?.destroy()
            if (!proc!!.waitFor(500, TimeUnit.MILLISECONDS)) proc!!.destroyForcibly()
        } catch (_: Throwable) {}
        proc = null
        logThread?.interrupt(); logThread = null
    }
}
