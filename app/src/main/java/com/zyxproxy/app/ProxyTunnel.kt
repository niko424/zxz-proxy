package com.zyxproxy.app

import android.util.Log
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/**
 * Pure-Kotlin TCP tunnel lewat HTTP CONNECT / SOCKS5.
 * Batasan: cuma TCP. UDP/ICMP di-drop. DNS di-intercept port 53 → DoH.
 */
class ProxyTunnel(
    private val tunFd: Int,
    private val proxyHost: String,
    private val proxyPort: Int,
    private val proxyUser: String,
    private val proxyPass: String,
    private val proto: String
) {
    private val TAG = "ProxyTunnel"
    private val input = FileInputStream(tunFd)
    private val output = FileOutputStream(tunFd)
    private val outLock = Any()
    private val nextIpId = AtomicInteger(1)

    // map: (dstIp:port) -> virtual IP 10.8.1.x
    private val dstToVip = ConcurrentHashMap<String, ByteArray>()
    private val vipToDst = ConcurrentHashMap<String, String>()
    private val seq = AtomicInteger(1000)

    @Volatile private var running = true
    private var dnsThread: Thread? = null

    fun start() {
        dnsThread = Thread { dnsLoop() }.also { it.start() }
        loop()
    }

    fun stop() { running = false }

    private fun loop() {
        val buf = ByteArray(65535)
        while (running) {
            val n = try { input.read(buf) } catch (_: Throwable) { break }
            if (n <= 0) continue
            try { handlePacket(buf, n) } catch (t: Throwable) { Log.e(TAG, "pkt: ${t.message}") }
        }
        Log.i(TAG, "loop exit")
    }

    private fun handlePacket(buf: ByteArray, n: Int) {
        if (n < 20) return
        val ver = buf[0].toInt() and 0xF0
        if (ver != 0x40) return // hanya IPv4
        val ihl = (buf[0].toInt() and 0x0F) * 4
        val totalLen = u16(buf, 2)
        val protoNum = buf[9].toInt() and 0xFF
        val srcIp = ipStr(buf, 12)
        val dstIp = ipStr(buf, 16)
        if (protoNum == 17) { // UDP → cek DNS
            val srcPort = u16(buf, ihl)
            val dstPort = u16(buf, ihl + 2)
            if (dstPort == 53) {
                val dnsPayload = buf.copyOfRange(ihl + 8, totalLen)
                Thread { handleDns(dnsPayload, srcIp, srcPort) }.start()
            }
            return
        }
        if (protoNum != 6) return
        val srcPort = u16(buf, ihl)
        val dstPort = u16(buf, ihl + 2)
        val tcpOff = ihl + 4
        val flags = buf[tcpOff + 9].toInt() and 0xFF
        val payloadOff = ihl + ((buf[tcpOff + 12].toInt() and 0xF0) shr 4) * 4
        val payload = if (totalLen > payloadOff) buf.copyOfRange(payloadOff, totalLen) else ByteArray(0)

        val key = "$dstIp:$dstPort"
        if ((flags and 0x02) != 0) { // SYN
            Thread { connectAndProxy(key, dstIp, dstPort, srcIp, srcPort) }.start()
            return
        }
        // data ke existing conn
        val conn = sessions[key] ?: return
        try {
            if (payload.isNotEmpty()) {
                conn.out.write(payload); conn.out.flush()
            }
            if ((flags and 0x01) != 0) { // FIN
                conn.close()
                sessions.remove(key)
            }
        } catch (_: Throwable) {}
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    inner class Session(val key: String, val dstIp: String, val dstPort: Int, val srcIp: String, val srcPort: Int) {
        lateinit var out: OutputStream
        lateinit var sock: Socket
        val localPort = seq.getAndIncrement() and 0xFFFF
        val synAckSent = AtomicInteger(0)

        fun close() {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    private fun connectAndProxy(key: String, dstIp: String, dstPort: Int, srcIp: String, srcPort: Int) {
        if (sessions.containsKey(key)) return
        val s = Session(key, dstIp, dstPort, srcIp, srcPort)
        try {
            val sock = Socket()
            sock.connect(InetSocketAddress(proxyHost, proxyPort), 8000)
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            if (proto == "socks5") {
                if (!socks5Handshake(inp, out, dstIp, dstPort)) { sock.close(); return }
            } else {
                if (!httpConnect(inp, out, dstIp, dstPort)) { sock.close(); return }
            }
            s.sock = sock
            s.out = out
            sessions[key] = s
            // balas SYN+ACK ke app lewat tun
            sendTcp(srcIp, srcPort, dstIp, dstPort, s.localPort, s.localPort + 1, s.seq(), 0x12, ByteArray(0))
            Log.i(TAG, "connected $key via $proto")
            // loop baca dari proxy → tulis ke tun
            Thread { readFromProxy(s) }.start()
        } catch (t: Throwable) {
            Log.e(TAG, "connect fail $key: ${t.message}")
        }
    }

    private fun Session.seq(): Int = 1

    private fun readFromProxy(s: Session) {
        val buf = ByteArray(32767)
        while (running) {
            val n = try { s.sock.getInputStream().read(buf) } catch (_: Throwable) { break }
            if (n <= 0) break
            sendTcp(s.srcIp, s.srcPort, s.dstIp, s.dstPort, s.localPort, s.localPort + 1, 100, 0x18, buf.copyOfRange(0, n))
        }
        try { s.sock.close() } catch (_: Throwable) {}
        sessions.remove(s.key)
    }

    private fun httpConnect(inp: InputStream, out: OutputStream, dstIp: String, dstPort: Int): Boolean {
        val req = "CONNECT $dstIp:$dstPort HTTP/1.1\r\nHost: $dstIp:$dstPort\r\n"
        if (proxyUser.isNotEmpty()) {
            val b64 = android.util.Base64.encodeToString("$proxyUser:$proxyPass".toByteArray(), android.util.Base64.NO_WRAP)
            out.write((req + "Proxy-Authorization: Basic $b64\r\n\r\n").toByteArray())
        } else out.write((req + "\r\n").toByteArray())
        out.flush()
        val line = BufferedReader(InputStreamReader(inp)).readLine() ?: return false
        Log.i(TAG, "HTTP resp: $line")
        return line.contains("200")
    }

    private fun socks5Handshake(inp: InputStream, out: OutputStream, dstIp: String, dstPort: Int): Boolean {
        out.write(byteArrayOf(5, 2, 0, 2)); out.flush()
        val rep = ByteArray(2); inp.read(rep)
        if (rep[1].toInt() != 2) { // auth user/pass
            return false
        }
        val u = proxyUser.toByteArray(); val p = proxyPass.toByteArray()
        val auth = ByteArray(3 + u.size + p.size)
        auth[0] = 1; auth[1] = u.size.toByte(); System.arraycopy(u, 0, auth, 2, u.size)
        auth[2 + u.size] = p.size.toByte(); System.arraycopy(p, 0, auth, 3 + u.size, p.size)
        out.write(auth); out.flush()
        val ar = ByteArray(2); inp.read(ar)
        if (ar[1].toInt() != 0) return false

        val ipBytes = dstIp.split(".").map { it.toInt() }.toByteArray()
        val conn = ByteArray(10)
        conn[0] = 5; conn[1] = 1; conn[2] = 0; conn[3] = 1; System.arraycopy(ipBytes, 0, conn, 4, 4)
        conn[8] = (dstPort shr 8).toByte(); conn[9] = (dstPort and 0xFF).toByte()
        out.write(conn); out.flush()
        val cr = ByteArray(10); inp.read(cr)
        return cr[1].toInt() == 0
    }

    // ---------- DNS via DoH ----------
    private fun dnsLoop() { /* no-op: DoH dipicu dari handlePacket */ }

    private fun handleDns(payload: ByteArray, srcIp: String, srcPort: Int) {
        try {
            val resp = doh(payload)
            val udpPacket = buildUdpPacket("10.8.0.1", "1.1.1.1", 53, srcPort, resp)
            synchronized(outLock) { output.write(udpPacket); output.flush() }
        } catch (t: Throwable) { Log.e(TAG, "dns: ${t.message}") }
    }

    private fun doh(query: ByteArray): ByteArray {
        val url = URL("https://1.1.1.1/dns-query")
        val conn = url.openConnection() as HttpsURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/dns-message")
        conn.doOutput = true
        conn.outputStream.use { it.write(query) }
        return conn.inputStream.use { it.readBytes() }
    }

    // ---------- helpers ----------
    private fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun ipStr(b: ByteArray, o: Int): String =
        "${b[o].toInt() and 0xFF}.${b[o + 1].toInt() and 0xFF}.${b[o + 2].toInt() and 0xFF}.${b[o + 3].toInt() and 0xFF}"

    private fun sendTcp(srcIp: String, srcPort: Int, dstIp: String, dstPort: Int, srcPortOut: Int, dstPortOut: Int, seqNum: Int, flags: Int, payload: ByteArray) {
        // rebuild paket: src=dstIp (server), dst=srcIp (app)
        val tcp = ByteBuffer.allocate(20 + payload.size)
        tcp.putShort((srcPortOut and 0xFFFF).toShort())
        tcp.putShort((dstPortOut and 0xFFFF).toShort())
        tcp.putInt(seqNum)
        tcp.putInt(0)
        tcp.put((5 shl 4).toByte())
        tcp.put(flags.toByte())
        tcp.putShort(65535.toShort())
        tcp.putShort(0) // checksum → biar kernel hitung atau 0 (Android tun terima)
        tcp.putShort(0)
        tcp.put(payload)
        val tcpBytes = tcp.array()
        val ip = buildIpPacket(dstIp, srcIp, 6, tcpBytes)
        synchronized(outLock) { output.write(ip); output.flush() }
    }

    private fun buildUdpPacket(srcIp: String, dstIp: String, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val udp = ByteBuffer.allocate(8 + payload.size)
        udp.putShort((srcPort and 0xFFFF).toShort())
        udp.putShort((dstPort and 0xFFFF).toShort())
        udp.putShort((8 + payload.size).toShort())
        udp.putShort(0)
        udp.put(payload)
        return buildIpPacket(dstIp, srcIp, 17, udp.array())
    }

    private fun buildIpPacket(srcIp: String, dstIp: String, protoNum: Int, body: ByteArray): ByteArray {
        val total = 20 + body.size
        val b = ByteBuffer.allocate(total)
        b.put(0x45)
        b.put(0)
        b.putShort(total.toShort())
        b.putShort(0)
        b.putShort(0)
        b.put(64.toByte())
        b.put(protoNum.toByte())
        b.putShort(0)
        val s = srcIp.split(".").map { it.toInt() }
        val d = dstIp.split(".").map { it.toInt() }
        for (v in s) b.put(v.toByte())
        for (v in d) b.put(v.toByte())
        b.put(body)
        return b.array()
    }
}
