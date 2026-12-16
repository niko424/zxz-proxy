package com.zyxproxy.app

object Tun2SocksNative {
    private var loaded = false
    init {
        loaded = try {
            System.loadLibrary("tun2socks")
            true
        } catch (t: Throwable) {
            android.util.Log.e("Tun2SocksNative", "load fail: ${t.message}")
            false
        }
    }

    fun isAvailable(): Boolean = loaded

    /** proxy format: socks5://user:pass@host:port atau http://user:pass@host:port */
    external fun run(fd: Int, proxy: String): Int
    external fun stop()
}
