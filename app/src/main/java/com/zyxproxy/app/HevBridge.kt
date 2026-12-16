package com.zyxproxy.app

import android.util.Log

object HevBridge {
    private const val TAG = "HevBridge"
    private var loaded = false
    init {
        loaded = try {
            System.loadLibrary("hev-socks5-tunnel")
            System.loadLibrary("hev-jni")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "load fail: ${t.message}")
            false
        }
    }
    fun isAvailable(): Boolean = loaded
    external fun nativeRun(tunFd: Int, configPath: String): Int
    external fun nativeStop()

    fun run(tunFd: Int, configPath: String): Int = nativeRun(tunFd, configPath)
    fun stop() = nativeStop()
}
