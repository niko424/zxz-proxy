package com.zyxproxy.app

import android.util.Log

object HevBridge {
    private const val TAG = "HevBridge"
    var loadError: String? = null
        private set

    private val loaded: Boolean = try {
        System.loadLibrary("hev-socks5-tunnel")
        System.loadLibrary("hev-jni")
        Log.i(TAG, "libs loaded")
        true
    } catch (t: Throwable) {
        loadError = "${t.javaClass.simpleName}: ${t.message}"
        Log.e(TAG, "load fail: $loadError")
        false
    }

    fun isAvailable(): Boolean = loaded
    external fun nativeRun(tunFd: Int, configPath: String): Int
    external fun nativeStop()

    fun run(tunFd: Int, configPath: String): Int = try {
        nativeRun(tunFd, configPath)
    } catch (t: Throwable) {
        Log.e(TAG, "run fail: ${t.message}")
        -99
    }

    fun stop() { try { nativeStop() } catch (_: Throwable) {} }
}
