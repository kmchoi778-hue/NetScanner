package com.plcstudy.netscan

import java.io.InputStream
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * 포트 열림 확인과 각 회사 프로토콜로 "실제로 물어보기"(프로브).
 * 프로브는 장비에 값을 쓰지 않고 읽기 명령만 보냅니다.
 */
object Probes {

    enum class PortState { OPEN, REFUSED, NO_ANSWER }

    /** TCP 접속 시도. REFUSED = 포트는 닫혔지만 장비는 살아 있음(RST 응답) */
    fun tcpCheck(ip: String, port: Int, timeoutMs: Int): PortState {
        val s = Socket()
        return try {
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            PortState.OPEN
        } catch (e: ConnectException) {
            val m = e.message ?: ""
            if (m.contains("ECONNREFUSED") || m.contains("refused", true)) PortState.REFUSED else PortState.NO_ANSWER
        } catch (e: Exception) {
            PortState.NO_ANSWER
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------
    // 공통 도우미
    // ------------------------------------------------------------------
    private inline fun <T> withSocket(ip: String, port: Int, timeoutMs: Int, block: (Socket) -> T?): T? {
        val s = Socket()
        return try {
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            s.soTimeout = timeoutMs
            s.tcpNoDelay = true
            block(s)
        } catch (e: Exception) {
            null
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    /** 정확히 n바이트를 읽음 (시간 초과·끊김이면 null) */
    private fun readN(inp: InputStream, n: Int): ByteArray? {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = try { inp.read(buf, off, n - off) } catch (e: SocketTimeoutException) { return null }
            if (r < 0) return null
            off += r
        }
        return buf
    }

    /** 시간 안에 들어오는 만큼 읽음 (최대 max 바이트) */
    private fun readSome(inp: InputStream, max: Int, stopAt: (ByteArray, Int) -> Boolean = { _, _ -> false }): ByteArray {
        val buf = ByteArray(max)
        var off = 0
        while (off < max) {
            val r = try { inp.read(buf, off, max - off) } catch (e: Exception) { break }
            if (r < 0) break
            off += r
            if (stopAt(buf, off)) break
        }
        return buf.copyOf(off)
    }

    private fun u16le(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u16be(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    private fun u32le(b: ByteArray, i: Int): Long =
        (u16le(b, i).toLong()) or (u16le(b, i + 2).toLong() shl 16)

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** 사람이 읽을 수 있는 글자만 남김 */
    fun clean(s: String): String =
        s.filter { it == ' ' || (it.code in 0x21..0x7E) || it.code >= 0xAC00 }.trim()

    // ------------------------------------------------------------------
    // 미쓰비시 MC 프로토콜 (3E 프레임) - 형명 읽기(0101)
    // ------------------------------------------------------------------
    fun mcModel(ip: String, port: Int, timeoutMs: Int): String? =
        mcBinary(ip, port, timeoutMs) ?: mcAscii(ip, port, timeoutMs)

    private fun mcBinary(ip: String, port: Int, timeoutMs: Int): String? = withSocket(ip, port, timeoutMs) { s ->
        // 서브헤더 5000 / 네트워크 00 / PC FF / 요구 유닛 03FF / 국번 00 / 길이 6 / 타이머 0010 / 명령 0101 / 서브 0000
        val req = bytes(0x50, 0x00, 0x00, 0xFF, 0xFF, 0x03, 0x00, 0x06, 0x00, 0x10, 0x00, 0x01, 0x01, 0x00, 0x00)
        s.getOutputStream().write(req)
        val inp = s.getInputStream()
        val head = readN(inp, 11) ?: return@withSocket null
        if ((head[0].toInt() and 0xFF) != 0xD0 || head[1].toInt() != 0x00) return@withSocket null
        val len = u16le(head, 7)
        val end = u16le(head, 9)
        if (end != 0) return@withSocket L.f(R.string.p_mc_err, end)
        val data = readN(inp, len - 2) ?: return@withSocket L.s(R.string.p_mc)
        val model = clean(String(data, 0, minOf(16, data.size), Charsets.US_ASCII))
        val code = if (data.size >= 18) L.f(R.string.p_code, u16le(data, 16)) else ""
        if (model.isEmpty()) L.s(R.string.p_mc) else "$model$code"
    }

    private fun mcAscii(ip: String, port: Int, timeoutMs: Int): String? = withSocket(ip, port, timeoutMs) { s ->
        val req = "500000FF03FF00000C001001010000"
        s.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
        val inp = s.getInputStream()
        val head = readN(inp, 22) ?: return@withSocket null
        val h = String(head, Charsets.US_ASCII)
        if (!h.startsWith("D000")) return@withSocket null
        val len = h.substring(14, 18).toIntOrNull(16) ?: return@withSocket L.s(R.string.p_mc_ascii)
        val end = h.substring(18, 22)
        if (end != "0000") return@withSocket L.f(R.string.p_mc_ascii_err, end)
        val data = readN(inp, len - 4) ?: return@withSocket L.s(R.string.p_mc_ascii)
        val model = clean(String(data, 0, minOf(16, data.size), Charsets.US_ASCII))
        if (model.isEmpty()) L.s(R.string.p_mc_ascii) else "$model (ASCII)"
    }

    // ------------------------------------------------------------------
    // Modbus TCP - 기기 정보 읽기 (FC43 / MEI 14)
    // ------------------------------------------------------------------
    fun modbus(ip: String, port: Int, timeoutMs: Int): String? = withSocket(ip, port, timeoutMs) { s ->
        val req = bytes(0x00, 0x01, 0x00, 0x00, 0x00, 0x05, 0x01, 0x2B, 0x0E, 0x01, 0x00)
        s.getOutputStream().write(req)
        val inp = s.getInputStream()
        val head = readN(inp, 7) ?: return@withSocket null
        if (head[2].toInt() != 0 || head[3].toInt() != 0) return@withSocket null   // 프로토콜 ID 0 이어야 함
        val len = u16be(head, 4)
        if (len < 2 || len > 300) return@withSocket null
        val pdu = readN(inp, len - 1) ?: return@withSocket null
        val fc = pdu[0].toInt() and 0xFF
        if (fc == 0xAB) return@withSocket L.s(R.string.p_modbus_noinfo)
        if (fc != 0x2B || pdu.size < 7) return@withSocket L.s(R.string.p_modbus)
        val count = pdu[6].toInt() and 0xFF
        var i = 7
        val names = HashMap<Int, String>()
        repeat(count) {
            if (i + 2 > pdu.size) return@repeat
            val id = pdu[i].toInt() and 0xFF
            val l = pdu[i + 1].toInt() and 0xFF
            if (i + 2 + l > pdu.size) return@repeat
            names[id] = clean(String(pdu, i + 2, l, Charsets.UTF_8))
            i += 2 + l
        }
        val text = listOfNotNull(names[0], names[1], names[2]?.let { "v$it" }).filter { it.isNotEmpty() }.joinToString(" ")
        if (text.isEmpty()) L.s(R.string.p_modbus) else text
    }

    // ------------------------------------------------------------------
    // 지멘스 S7 (ISO-on-TCP 102) - 접속 후 SZL 0x0011 으로 주문번호(6ES7...) 읽기
    // ------------------------------------------------------------------
    fun s7(ip: String, timeoutMs: Int): String? {
        var seen = false
        for (slot in intArrayOf(2, 1, 0)) {
            val r = s7Try(ip, slot, timeoutMs)
            if (r != null && r != "ISO") return r
            if (r == "ISO") seen = true
        }
        return if (seen) L.s(R.string.p_s7) else null
    }

    private fun s7Try(ip: String, slot: Int, timeoutMs: Int): String? = withSocket(ip, 102, timeoutMs) { s ->
        val out = s.getOutputStream()
        val inp = s.getInputStream()
        val cr = bytes(0x03, 0x00, 0x00, 0x16, 0x11, 0xE0, 0x00, 0x00, 0x00, 0x01, 0x00,
            0xC0, 0x01, 0x0A, 0xC1, 0x02, 0x01, 0x00, 0xC2, 0x02, 0x01, slot)
        out.write(cr)
        val cc = readTpkt(inp) ?: return@withSocket null
        if (cc.size < 6 || (cc[5].toInt() and 0xFF) != 0xD0) return@withSocket "ISO"
        val setup = bytes(0x03, 0x00, 0x00, 0x19, 0x02, 0xF0, 0x80, 0x32, 0x01, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x08, 0x00, 0x00, 0xF0, 0x00, 0x00, 0x01, 0x00, 0x01, 0x01, 0xE0)
        out.write(setup)
        readTpkt(inp) ?: return@withSocket "S7 PLC (Rack0 Slot$slot)"
        val szl = bytes(0x03, 0x00, 0x00, 0x21, 0x02, 0xF0, 0x80,
            0x32, 0x07, 0x00, 0x00, 0x01, 0x00, 0x00, 0x08, 0x00, 0x08,
            0x00, 0x01, 0x12, 0x04, 0x11, 0x44, 0x01, 0x00,
            0xFF, 0x09, 0x00, 0x04, 0x00, 0x11, 0x00, 0x00)
        out.write(szl)
        val resp = readTpkt(inp) ?: return@withSocket "S7 PLC (Rack0 Slot$slot)"
        val txt = String(resp, Charsets.ISO_8859_1)
        val idx = txt.indexOf("6ES7").let { if (it < 0) txt.indexOf("6AV") else it }
        if (idx >= 0) {
            val order = clean(txt.substring(idx, minOf(txt.length, idx + 20)))
            "S7 PLC $order"
        } else "S7 PLC (Rack0 Slot$slot)"
    }

    private fun readTpkt(inp: InputStream): ByteArray? {
        val h = readN(inp, 4) ?: return null
        if (h[0].toInt() != 0x03) return null
        val len = u16be(h, 2)
        if (len < 4 || len > 2048) return null
        val body = readN(inp, len - 4) ?: return null
        return h + body
    }

    // ------------------------------------------------------------------
    // LS ELECTRIC XGT FEnet (2004) - %MW0 1워드 읽기 요청 후 응답 헤더로 CPU 종류 확인
    // ------------------------------------------------------------------
    fun xgt(ip: String, timeoutMs: Int): String? = withSocket(ip, 2004, timeoutMs) { s ->
        val varName = "%MW0".toByteArray(Charsets.US_ASCII)
        val inst = ArrayList<Byte>()
        fun add16(v: Int) { inst.add((v and 0xFF).toByte()); inst.add(((v shr 8) and 0xFF).toByte()) }
        add16(0x0054); add16(0x0002); add16(0x0000); add16(0x0001); add16(varName.size)
        varName.forEach { inst.add(it) }
        val head = ByteArray(20)
        "LSIS-XGT".toByteArray(Charsets.US_ASCII).copyInto(head, 0)
        head[13] = 0x33                         // 클라이언트 → 서버
        head[14] = 0x01                         // Invoke ID
        head[16] = (inst.size and 0xFF).toByte()
        head[17] = ((inst.size shr 8) and 0xFF).toByte()
        var sum = 0
        for (i in 0 until 19) sum += head[i].toInt() and 0xFF
        head[19] = (sum and 0xFF).toByte()
        s.getOutputStream().write(head + inst.toByteArray())
        val r = readN(s.getInputStream(), 20) ?: return@withSocket null
        val id = String(r, 0, 8, Charsets.US_ASCII)
        if (!id.startsWith("LSIS") && !id.startsWith("LGIS")) return@withSocket null
        val cpu = when (r[12].toInt() and 0xFF) {
            0xA0 -> "XGK"
            0xA4 -> "XGI"
            0xA8 -> "XGR"
            0xB0 -> L.s(R.string.p_xgb_k)
            0xB4 -> L.s(R.string.p_xgb_i)
            else -> null
        }
        if (cpu != null) "XGT $cpu" else L.s(R.string.p_xgt)
    }

    // ------------------------------------------------------------------
    // EtherNet/IP (44818) - ListIdentity 로 제조사·제품명 읽기
    // ------------------------------------------------------------------
    private val enipVendors = mapOf(1 to "Rockwell (Allen-Bradley)", 47 to "OMRON")

    fun enip(ip: String, timeoutMs: Int): String? = withSocket(ip, 44818, timeoutMs) { s ->
        val req = ByteArray(24)
        req[0] = 0x63
        s.getOutputStream().write(req)
        val inp = s.getInputStream()
        val head = readN(inp, 24) ?: return@withSocket null
        if (u16le(head, 0) != 0x63) return@withSocket null
        val len = u16le(head, 2)
        if (len < 2 || len > 1024) return@withSocket L.s(R.string.p_enip)
        val d = readN(inp, len) ?: return@withSocket L.s(R.string.p_enip)
        // 항목 수(2) + 항목 형식(2) + 항목 길이(2) + 항목 데이터
        if (d.size < 6 + 34 || u16le(d, 2) != 0x0C) return@withSocket L.s(R.string.p_enip)
        val b = 6
        val vendor = u16le(d, b + 18)
        val devType = u16le(d, b + 20)
        val nameLen = d[b + 32].toInt() and 0xFF
        val name = if (b + 33 + nameLen <= d.size) clean(String(d, b + 33, nameLen, Charsets.US_ASCII)) else ""
        val serial = u32le(d, b + 28)
        val vName = enipVendors[vendor] ?: "Vendor ID $vendor"
        val type = when (devType) {
            0x0E -> "PLC"
            0x0C -> L.s(R.string.p_comm_adapter)
            0x02 -> L.s(R.string.p_inverter)
            0x2B -> L.s(R.string.p_generic)
            else -> L.f(R.string.p_devtype, devType)
        }
        "$vName · $name · $type · S/N %08X".format(serial)
    }

    // ------------------------------------------------------------------
    // 오므론 FINS (UDP 9600) - 컨트롤러 데이터 읽기(0501) 로 형식 읽기
    // ------------------------------------------------------------------
    fun finsUdp(ip: String, myLastOctet: Int, timeoutMs: Int): String? {
        val sock = try { DatagramSocket() } catch (e: Exception) { return null }
        return try {
            sock.soTimeout = timeoutMs
            val target = ip.substringAfterLast('.').toInt()
            val req = bytes(0x80, 0x00, 0x02, 0x00, target, 0x00, 0x00, myLastOctet and 0xFF, 0x00, 0x19, 0x05, 0x01)
            val addr = InetAddress.getByName(ip)
            sock.send(DatagramPacket(req, req.size, addr, 9600))
            val buf = ByteArray(512)
            val p = DatagramPacket(buf, buf.size)
            sock.receive(p)
            if (p.length < 14 || buf[10].toInt() != 0x05 || buf[11].toInt() != 0x01) return null
            val end = u16be(buf, 12)
            if (p.length >= 34) {
                val model = clean(String(buf, 14, 20, Charsets.US_ASCII))
                if (model.isNotEmpty()) return model
            }
            L.f(R.string.p_fins_end, end)
        } catch (e: Exception) {
            null
        } finally {
            sock.close()
        }
    }

    // ------------------------------------------------------------------
    // 키엔스 KV 상위 링크 (8501) - ?K 기종 확인
    // ------------------------------------------------------------------
    fun keyence(ip: String, timeoutMs: Int): String? = withSocket(ip, 8501, timeoutMs) { s ->
        s.getOutputStream().write("?K\r".toByteArray(Charsets.US_ASCII))
        val r = readSome(s.getInputStream(), 32) { b, n -> n > 0 && b[n - 1].toInt() == 0x0A }
        val t = clean(String(r, Charsets.US_ASCII))
        if (t.isEmpty() || t.length > 6) return@withSocket null
        if (t.startsWith("E")) return@withSocket L.f(R.string.p_kv_err, t)
        L.f(R.string.p_kv, t)
    }

    // ------------------------------------------------------------------
    // 오므론 AMR ARCL (7171) / 텔넷·SSH·FTP 첫 인사말
    // ------------------------------------------------------------------
    fun banner(ip: String, port: Int, timeoutMs: Int): String? = withSocket(ip, port, maxOf(timeoutMs, 800)) { s ->
        val r = readSome(s.getInputStream(), 256) { b, n -> n > 0 && b[n - 1].toInt() == 0x0A }
        val t = String(r, Charsets.ISO_8859_1)
            .lines().map { clean(it) }.firstOrNull { it.isNotEmpty() }
        t?.take(60)
    }

    // ------------------------------------------------------------------
    // 웹 (HTTP) - Server 헤더와 페이지 제목
    // ------------------------------------------------------------------
    fun http(ip: String, port: Int, timeoutMs: Int): String? = withSocket(ip, port, maxOf(timeoutMs, 1000)) { s ->
        s.getOutputStream().write("GET / HTTP/1.0\r\nHost: $ip\r\nUser-Agent: PLCSTUDY-NetScan\r\nConnection: close\r\n\r\n".toByteArray())
        val r = readSome(s.getInputStream(), 8192)
        val t = String(r, Charsets.UTF_8)
        if (!t.startsWith("HTTP/")) return@withSocket null
        val server = Regex("(?im)^Server:\\s*(.+)$").find(t)?.groupValues?.get(1)?.let { clean(it) }
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(t)?.groupValues?.get(1)
            ?.replace(Regex("\\s+"), " ")?.let { clean(it) }
        val realm = Regex("(?im)^WWW-Authenticate:.*realm=\"([^\"]*)\"").find(t)?.groupValues?.get(1)
        listOfNotNull(
            title?.takeIf { it.isNotEmpty() }?.let { "\"${it.take(40)}\"" },
            realm?.takeIf { it.isNotEmpty() }?.let { L.f(R.string.p_auth, it.take(30)) },
            server?.takeIf { it.isNotEmpty() }?.let { L.f(R.string.p_server, it.take(30)) }
        ).joinToString(" · ").ifEmpty { L.s(R.string.p_web) }
    }
}
