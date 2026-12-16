package com.zyxproxy.app

object HevBridge {
    private var loaded = false
    init {
        loaded = try { System.loadLibrary("hev-socks5-tunnel-jni"); true } catch (_: Throwable) { false }
    }
    fun isAvailable(): Boolean = loaded
    external fun start(tunFd: Int, host: String, port: Int, user: String, pass: String, proto: String)
    external fun stop()
}
