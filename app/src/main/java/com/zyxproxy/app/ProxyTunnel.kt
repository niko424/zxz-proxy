package com.zyxproxy.app

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection

class ProxyTunnel(
    tunFd: Int,
    private val proxyHost: String,
    private val proxyPort: Int,
    private val proxyUser: String,
    private val proxyPass: String,
    private val proto: String
) {
    private val TAG = "ProxyTunnel"
    private val pfd = ParcelFileDescriptor.fromFd(tunFd)
    private val input = FileInputStream(pfd.fileDescriptor)
    private val output = FileOutputStream(pfd.fileDescriptor)
    private val outLock = Any()

    @Volatile private var running = true
    private val sessions = ConcurrentHashMap<String, Session>()

    fun start() {
        try { loop() } finally { cleanup() }
    }

    fun stop() {
        running = false
        try { pfd.close() } catch (_: Throwable) {}
        for (s in sessions.values) { try { s.sock.close() } catch (_: Throwable) {} }
        sessions.clear()
    }

    private fun cleanup() {
        running = false
        try { pfd.close() } catch (_: Throwable) {}
        for (s in sessions.values) { try { s.sock.close() } catch (_: Throwable) {} }
        sessions.clear()
    }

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
        if ((buf[0].toInt() and 0xF0) != 0x40) return
        val ihl = (buf[0].toInt() and 0x0F) * 4
        if (ihl < 20 || n < ihl) return
        val totalLen = minOf(u16(buf, 2), n)
        val protoNum = buf[9].toInt() and 0xFF
        val srcIp = ipStr(buf, 12)
        val dstIp = ipStr(buf, 16)

        if (protoNum == 17) { // UDP
            if (ihl + 8 <= totalLen) {
                val srcPort = u16(buf, ihl)
                val dstPort = u16(buf, ihl + 2)
                if (dstPort == 53) {
                    val dnsLen = totalLen - ihl - 8
                    if (dnsLen > 0) {
                        val dnsPayload = buf.copyOfRange(ihl + 8, ihl + 8 + dnsLen)
                        Thread { handleDns(dnsPayload, srcIp, srcPort) }.start()
                    }
                }
            }
            return
        }
        if (protoNum != 6) return
        if (n < ihl + 20) return

        val srcPort = u16(buf, ihl)
        val dstPort = u16(buf, ihl + 2)
        val flags = buf[ihl + 13].toInt() and 0xFF
        val tcpHeaderLen = ((buf[ihl + 12].toInt() and 0xF0) shr 4) * 4
        val payloadOff = ihl + tcpHeaderLen
        val payload = if (totalLen > payloadOff) buf.copyOfRange(payloadOff, totalLen) else ByteArray(0)

        val key = "$dstIp:$dstPort"
        if ((flags and 0x02) != 0) {
            Thread { connectAndProxy(key, dstIp, dstPort, srcIp, srcPort) }.start()
            return
        }
        val s = sessions[key] ?: return
        try {
            if (payload.isNotEmpty()) { s.out.write(payload); s.out.flush() }
            if ((flags and 0x01) != 0) {
                try { s.sock.close() } catch (_: Throwable) {}
                sessions.remove(key)
            }
        } catch (_: Throwable) {}
    }

    inner class Session(
        val key: String, val dstIp: String, val dstPort: Int,
        val srcIp: String, val srcPort: Int
    ) {
        lateinit var sock: Socket
        lateinit var out: OutputStream
        var seq = 1000
    }

    private fun connectAndProxy(key: String, dstIp: String, dstPort: Int, srcIp: String, srcPort: Int) {
        if (sessions.containsKey(key)) return
        try {
            val sock = Socket()
            sock.connect(InetSocketAddress(proxyHost, proxyPort), 8000)
            sock.soTimeout = 30000
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()

            val ok = if (proto == "socks5") socks5Handshake(inp, out, dstIp, dstPort)
                     else httpConnect(inp, out, dstIp, dstPort)
            if (!ok) { sock.close(); return }

            val s = Session(key, dstIp, dstPort, srcIp, srcPort)
            s.sock = sock; s.out = out
            sessions[key] = s

            sendTcp(dstIp, dstPort, srcIp, srcPort, 0x12, ByteArray(0))
            Log.i(TAG, "connected $key")

            Thread { readFromProxy(s) }.start()
        } catch (t: Throwable) {
            Log.e(TAG, "connect fail $key: ${t.message}")
        }
    }

    private fun readFromProxy(s: Session) {
        val buf = ByteArray(32767)
        while (running) {
            val n = try { s.sock.getInputStream().read(buf) } catch (_: Throwable) { break }
            if (n <= 0) break
            s.seq += n
            sendTcp(s.dstIp, s.dstPort, s.srcIp, s.srcPort, 0x18, buf.copyOfRange(0, n))
        }
        try { s.sock.close() } catch (_: Throwable) {}
        sessions.remove(s.key)
    }

    private fun httpConnect(inp: InputStream, out: OutputStream, dstIp: String, dstPort: Int): Boolean {
        val sb = StringBuilder()
        sb.append("CONNECT $dstIp:$dstPort HTTP/1.1\r\n")
        sb.append("Host: $dstIp:$dstPort\r\n")
        if (proxyUser.isNotEmpty()) {
            val b64 = android.util.Base64.encodeToString("$proxyUser:$proxyPass".toByteArray(), android.util.Base64.NO_WRAP)
            sb.append("Proxy-Authorization: Basic $b64\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray()); out.flush()
        val line = BufferedReader(InputStreamReader(inp)).readLine() ?: return false
        Log.i(TAG, "HTTP resp: $line")
        return line.contains("200")
    }

    private fun socks5Handshake(inp: InputStream, out: OutputStream, dstIp: String, dstPort: Int): Boolean {
        out.write(byteArrayOf(5, 1, 2)); out.flush()
        val rep = ByteArray(2); inp.read(rep)
        if ((rep[1].toInt() and 0xFF) != 2) return false
        val u = proxyUser.toByteArray(); val p = proxyPass.toByteArray()
        val auth = ByteArray(3 + u.size + p.size)
        auth[0] = 1; auth[1] = u.size.toByte(); System.arraycopy(u, 0, auth, 2, u.size)
        auth[2 + u.size] = p.size.toByte(); System.arraycopy(p, 0, auth, 3 + u.size, p.size)
        out.write(auth); out.flush()
        val ar = ByteArray(2); inp.read(ar)
        if ((ar[1].toInt() and 0xFF) != 0) return false

        val ipBytes = dstIp.split(".").map { it.toInt().toByte() }.toByteArray()
        val conn = ByteArray(10)
        conn[0] = 5; conn[1] = 1; conn[2] = 0; conn[3] = 1
        System.arraycopy(ipBytes, 0, conn, 4, 4)
        conn[8] = (dstPort shr 8).toByte(); conn[9] = (dstPort and 0xFF).toByte()
        out.write(conn); out.flush()
        val cr = ByteArray(10); inp.read(cr)
        return (cr[1].toInt() and 0xFF) == 0
    }

    private fun handleDns(payload: ByteArray, srcIp: String, srcPort: Int) {
        try {
            val resp = doh(payload)
            val udp = buildUdpPacket("10.8.0.2", srcIp, 53, srcPort, resp)
            synchronized(outLock) { output.write(udp); output.flush() }
            Log.i(TAG, "dns ok ${resp.size}b")
        } catch (t: Throwable) { Log.e(TAG, "dns: ${t.message}") }
    }

    private fun doh(query: ByteArray): ByteArray {
        val url = URL("https://1.1.1.1/dns-query")
        val conn = url.openConnection() as HttpsURLConnection
        conn.connectTimeout = 4000; conn.readTimeout = 4000
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/dns-message")
        conn.doOutput = true
        conn.outputStream.use { it.write(query) }
        return conn.inputStream.use { it.readBytes() }
    }

    private fun u16(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun ipStr(b: ByteArray, o: Int): String =
        "${b[o].toInt() and 0xFF}.${b[o + 1].toInt() and 0xFF}.${b[o + 2].toInt() and 0xFF}.${b[o + 3].toInt() and 0xFF}"

    private fun sendTcp(srcIp: String, srcPort: Int, dstIp: String, dstPort: Int, flags: Int, payload: ByteArray) {
        val tcpLen = 20 + payload.size
        val tcp = ByteArray(tcpLen)
        val tb = ByteBuffer.wrap(tcp)
        tb.putShort(srcPort.toShort()); tb.putShort(dstPort.toShort())
        tb.putInt(0); tb.putInt(0)
        tb.put((5 shl 4).toByte()); tb.put(flags.toByte())
        tb.putShort(65535.toShort()); tb.putShort(0); tb.putShort(0)
        tb.put(payload)
        val tcpSum = tcpChecksum(srcIp, dstIp, tcp)
        tcp[16] = (tcpSum shr 8).toByte(); tcp[17] = (tcpSum and 0xFF).toByte()
        val ip = buildIpPacket(srcIp, dstIp, 6, tcp)
        synchronized(outLock) { output.write(ip); output.flush() }
    }

    private fun buildUdpPacket(srcIp: String, dstIp: String, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val udp = ByteArray(udpLen)
        val ub = ByteBuffer.wrap(udp)
        ub.putShort(srcPort.toShort()); ub.putShort(dstPort.toShort())
        ub.putShort(udpLen.toShort()); ub.putShort(0)
        ub.put(payload)
        return buildIpPacket(srcIp, dstIp, 17, udp)
    }

    private fun buildIpPacket(srcIp: String, dstIp: String, protoNum: Int, body: ByteArray): ByteArray {
        val total = 20 + body.size
        val b = ByteArray(total)
        val bb = ByteBuffer.wrap(b)
        bb.put(0x45); bb.put(0); bb.putShort(total.toShort())
        bb.putShort(0); bb.putShort(0)
        bb.put(64.toByte()); bb.put(protoNum.toByte()); bb.putShort(0)
        for (v in srcIp.split(".")) bb.put(v.toInt().toByte())
        for (v in dstIp.split(".")) bb.put(v.toInt().toByte())
        bb.put(body)
        val csum = ipChecksum(b, 20)
        b[10] = (csum shr 8).toByte(); b[11] = (csum and 0xFF).toByte()
        return b
    }

    private fun ipChecksum(data: ByteArray, len: Int): Int {
        var sum = 0; var i = 0
        while (i + 1 < len) { sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF); i += 2 }
        if (i < len) sum += (data[i].toInt() and 0xFF) shl 8
        while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }

    private fun tcpChecksum(srcIp: String, dstIp: String, tcp: ByteArray): Int {
        var sum = 0
        val s = srcIp.split(".").map { it.toInt() }; val d = dstIp.split(".").map { it.toInt() }
        sum += ((s[0] shl 8) or s[1]) + ((s[2] shl 8) or s[3])
        sum += ((d[0] shl 8) or d[1]) + ((d[2] shl 8) or d[3])
        sum += 6; sum += tcp.size
        var i = 0
        while (i + 1 < tcp.size) { sum += ((tcp[i].toInt() and 0xFF) shl 8) or (tcp[i + 1].toInt() and 0xFF); i += 2 }
        if (i < tcp.size) sum += (tcp[i].toInt() and 0xFF) shl 8
        while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }
}
