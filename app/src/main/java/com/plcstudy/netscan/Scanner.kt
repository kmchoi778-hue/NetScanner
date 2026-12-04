package com.plcstudy.netscan

import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 장비 분류 (목록 왼쪽 배지 색) */
enum class Category(private val badgeRes: Int, val color: Int) {
    PLC(0, 0xFF2E7D32.toInt()),
    ROBOT(R.string.cat_robot, 0xFF6A1B9A.toInt()),
    INDUSTRIAL(R.string.cat_industrial, 0xFF00838F.toInt()),
    ROUTER(R.string.cat_router, 0xFF1565C0.toInt()),
    PC(0, 0xFF455A64.toInt()),
    CAMERA(R.string.cat_camera, 0xFFEF6C00.toInt()),
    PRINTER(R.string.cat_printer, 0xFF795548.toInt()),
    PHONE(R.string.cat_phone, 0xFFF9A825.toInt()),
    OTHER(R.string.cat_other, 0xFF8D99A6.toInt());

    /** 배지 글자 (PLC·PC 는 모든 언어 공통) */
    val badge: String get() = if (badgeRes == 0) name else L.s(badgeRes)

    val isIndustrial get() = this == PLC || this == ROBOT || this == INDUSTRIAL
}

/** 잘 알려진 포트와 설명 */
object PortTable {
    val labels: Map<Int, String> get() = linkedMapOf(
        102 to "S7 (${L.s(R.string.br_siemens)})",
        502 to "Modbus TCP",
        2004 to "XGT FEnet (LS)",
        5000 to "MC/SLMP (${L.s(R.string.br_mitsubishi)})",
        5001 to "MC/SLMP (${L.s(R.string.br_mitsubishi)})",
        5002 to "MC/SLMP (${L.s(R.string.br_mitsubishi)})",
        5007 to "MELSOFT (${L.s(R.string.br_mitsubishi)} GX Works)",
        9600 to "FINS (${L.s(R.string.br_omron)})",
        44818 to "EtherNet/IP",
        7171 to "ARCL (${L.s(R.string.br_omron)} AMR)",
        8501 to "${L.s(R.string.k_kv)} (${L.s(R.string.br_keyence)})",
        4840 to "OPC UA",
        48898 to "ADS (${L.s(R.string.br_beckhoff)})",
        5515 to L.s(R.string.pl_abb),
        29999 to L.s(R.string.pl_ur_dash),
        30002 to L.s(R.string.pl_ur),
        1883 to "MQTT",
        21 to "FTP",
        22 to "SSH",
        23 to "Telnet",
        80 to L.s(R.string.pl_http),
        443 to L.s(R.string.pl_https),
        445 to L.s(R.string.pl_smb),
        554 to L.s(R.string.pl_rtsp),
        3389 to L.s(R.string.pl_rdp),
        8080 to L.s(R.string.pl_http),
        9100 to L.s(R.string.cat_printer)
    )

    const val PLC_PORTS = "102, 502, 2004, 5000-5002, 5007, 9600, 44818, 7171, 8501, 4840, 48898, 5515, 29999"
    const val ALL_PORTS = "102, 502, 2004, 5000-5002, 5007, 9600, 44818, 7171, 8501, 4840, 48898, 5515, 29999, " +
        "21, 22, 23, 80, 443, 445, 554, 1883, 3389, 8080, 9100"

    fun label(p: Int) = labels[p] ?: "TCP $p"

    /** "502, 5000-5002" → [502, 5000, 5001, 5002] */
    fun parse(text: String): List<Int> {
        val set = sortedSetOf<Int>()
        for (part in text.split(',', ' ', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }) {
            if (part.contains('-')) {
                val a = part.substringBefore('-').trim().toIntOrNull() ?: continue
                val b = part.substringAfter('-').trim().toIntOrNull() ?: continue
                if (a in 1..65535 && b in a..65535 && b - a <= 2000) for (p in a..b) set.add(p)
            } else {
                part.toIntOrNull()?.takeIf { it in 1..65535 }?.let { set.add(it) }
            }
        }
        return set.toList()
    }
}

/** 한 IP 에 대한 결과 */
class HostResult(val ip: String, val ipNum: Long) {
    @Volatile var alive = false
    @Volatile var pingMs: Long? = null
    @Volatile var hostname: String? = null
    @Volatile var isSelf = false
    @Volatile var isGateway = false
    val openPorts: MutableSet<Int> = java.util.Collections.synchronizedSortedSet(sortedSetOf())
    /** 프로토콜 조회 결과 (키: MC, S7, XGT, FINS, ENIP, MODBUS, KV, ARCL, HTTP:80 …) */
    val details: MutableMap<String, String> = java.util.Collections.synchronizedMap(LinkedHashMap())

    var category = Category.OTHER; private set
    var title = L.s(R.string.t_responding); private set

    fun classify() {
        val d = synchronized(details) { HashMap(details) }
        val p = synchronized(openPorts) { HashSet(openPorts) }
        fun has(vararg ports: Int) = ports.any { it in p }
        val r: Pair<Category, String> = when {
            isSelf -> Category.PHONE to L.s(R.string.tag_self)
            d["MC"] != null -> Category.PLC to "${L.s(R.string.br_mitsubishi)} ${d["MC"]}"
            d["S7"] != null -> Category.PLC to "${L.s(R.string.br_siemens)} ${d["S7"]}"
            d["XGT"] != null -> Category.PLC to "LS ELECTRIC ${d["XGT"]}"
            d["FINS"] != null -> Category.PLC to "${L.s(R.string.br_omron)} ${d["FINS"]}"
            d["KV"] != null -> Category.PLC to "${L.s(R.string.br_keyence)} ${d["KV"]}"
            d["ENIP"] != null -> (if (d["ENIP"]!!.contains("· PLC ·")) Category.PLC else Category.INDUSTRIAL) to
                "EtherNet/IP · ${d["ENIP"]!!.substringBefore(" · S/N")}"
            d["ARCL"] != null -> Category.ROBOT to "${L.s(R.string.br_omron)} AMR (ARCL)"
            d["MODBUS"] != null -> Category.INDUSTRIAL to "Modbus TCP · ${d["MODBUS"]}"
            has(5007) -> Category.PLC to L.s(R.string.t_g_melsoft)
            has(102) -> Category.PLC to L.s(R.string.t_g_s7)
            has(2004) -> Category.PLC to L.s(R.string.t_g_xgt)
            has(9600) -> Category.PLC to L.s(R.string.t_g_fins)
            has(8501) -> Category.PLC to L.s(R.string.t_g_kv)
            has(5000, 5001, 5002) -> Category.PLC to L.s(R.string.t_g_mc)
            has(7171) -> Category.ROBOT to L.s(R.string.t_g_amr)
            has(29999, 30002) -> Category.ROBOT to L.s(R.string.t_g_ur)
            has(5515) -> Category.ROBOT to L.s(R.string.t_g_abb)
            has(44818) -> Category.INDUSTRIAL to L.s(R.string.t_enip_dev)
            has(502) -> Category.INDUSTRIAL to L.s(R.string.t_modbus_dev)
            has(48898) -> Category.INDUSTRIAL to "${L.s(R.string.br_beckhoff)} TwinCAT (ADS)"
            has(4840) -> Category.INDUSTRIAL to L.s(R.string.t_opcua)
            isGateway -> Category.ROUTER to L.s(R.string.t_gateway)
            has(554) -> Category.CAMERA to L.s(R.string.t_g_camera)
            has(9100) -> Category.PRINTER to L.s(R.string.t_g_printer)
            has(3389, 445) -> Category.PC to L.s(R.string.t_g_win)
            has(22) -> Category.PC to L.s(R.string.t_g_linux)
            has(80, 443, 8080) -> Category.OTHER to L.s(R.string.t_web)
            p.isNotEmpty() -> Category.OTHER to L.s(R.string.t_open)
            else -> Category.OTHER to L.s(R.string.t_noport)
        }
        category = r.first
        title = r.second
    }

    /** 부가 설명 (웹 제목, 배너 등) */
    fun subInfo(): String {
        val d = synchronized(details) { LinkedHashMap(details) }
        return d.filterKeys { it.startsWith("HTTP") || it.startsWith("BANNER") }.values.firstOrNull() ?: ""
    }
}

data class ScanConfig(
    val startIp: Long,
    val endIp: Long,
    val ports: List<Int>,
    val timeoutMs: Int,
    val threads: Int,
    val ping: Boolean,
    val identify: Boolean,
    val fins: Boolean,
    val hostnames: Boolean,
    val myIp: String?,
    val gateway: String?
)

/**
 * 스캔 엔진
 * 1단계: (IP × 포트) 접속 확인 + Ping + FINS(UDP)  → 살아있는 장비 찾기
 * 2단계: 찾은 장비에 프로토콜로 물어서 회사·기종 확인, 호스트 이름 조회
 */
class Scanner(private val cfg: ScanConfig, private val listener: Listener) {

    interface Listener {
        fun onHost(h: HostResult)
        fun onProgress(done: Int, total: Int, phase: String)
        fun onFinished(hosts: List<HostResult>, stopped: Boolean, elapsedMs: Long)
    }

    @Volatile private var stopped = false
    private var pool: ExecutorService? = null
    private val hosts = ConcurrentHashMap<Long, HostResult>()
    private val announced = ConcurrentHashMap.newKeySet<Long>()

    fun stop() {
        stopped = true
        pool?.shutdownNow()
    }

    fun start() {
        Thread({ run() }, "scanner").start()
    }

    private fun host(ipNum: Long): HostResult =
        hosts.getOrPut(ipNum) {
            HostResult(IpUtil.toIp(ipNum), ipNum).also {
                it.isSelf = it.ip == cfg.myIp
                it.isGateway = it.ip == cfg.gateway
            }
        }

    private fun markAlive(h: HostResult) {
        h.alive = true
        h.classify()
        listener.onHost(h)
        announced.add(h.ipNum)
    }

    private fun run() {
        val t0 = System.currentTimeMillis()
        val ips = (cfg.startIp..cfg.endIp).toList()
        val myLast = cfg.myIp?.substringAfterLast('.')?.toIntOrNull() ?: 0

        // ---------------- 1단계 ----------------
        val p1 = Executors.newFixedThreadPool(cfg.threads.coerceIn(4, 256))
        pool = p1
        val total1 = ips.size * (cfg.ports.size + (if (cfg.ping) 1 else 0) + (if (cfg.fins) 1 else 0))
        val done1 = AtomicInteger()
        fun tick() {
            val d = done1.incrementAndGet()
            if (d % 25 == 0 || d == total1) listener.onProgress(d, total1, L.s(R.string.phase_find))
        }
        try {
            // Ping 을 먼저 넣어서 빨리 목록이 채워지게 함
            if (cfg.ping) for (ip in ips) p1.execute {
                if (!stopped) {
                    try {
                        val t = System.nanoTime()
                        if (InetAddress.getByName(IpUtil.toIp(ip)).isReachable(maxOf(cfg.timeoutMs, 500))) {
                            val h = host(ip)
                            h.pingMs = (System.nanoTime() - t) / 1_000_000
                            markAlive(h)
                        }
                    } catch (_: Exception) {}
                }
                tick()
            }
            for (port in cfg.ports) for (ip in ips) p1.execute {
                if (!stopped) {
                    when (Probes.tcpCheck(IpUtil.toIp(ip), port, cfg.timeoutMs)) {
                        Probes.PortState.OPEN -> { val h = host(ip); h.openPorts.add(port); markAlive(h) }
                        Probes.PortState.REFUSED -> { val h = host(ip); if (!h.alive) markAlive(h) }
                        else -> {}
                    }
                }
                tick()
            }
            if (cfg.fins) for (ip in ips) p1.execute {
                if (!stopped) {
                    val r = Probes.finsUdp(IpUtil.toIp(ip), myLast, maxOf(cfg.timeoutMs, 500))
                    if (r != null) { val h = host(ip); h.details["FINS"] = r; markAlive(h) }
                }
                tick()
            }
            p1.shutdown()
            p1.awaitTermination(1, TimeUnit.HOURS)
        } catch (_: Exception) {}

        // 내 폰은 응답이 없어도 목록에 표시
        cfg.myIp?.let { IpUtil.toLong(it) }?.takeIf { it in cfg.startIp..cfg.endIp }?.let {
            val h = host(it); if (!h.alive) markAlive(h)
        }

        // ---------------- 2단계 ----------------
        val found = hosts.values.filter { it.alive }
        if (!stopped && (cfg.identify || cfg.hostnames) && found.isNotEmpty()) {
            val p2 = Executors.newFixedThreadPool(32)
            pool = p2
            val jobs = ArrayList<Pair<HostResult, () -> Unit>>()
            val to = maxOf(cfg.timeoutMs * 3, 1200)
            for (h in found) {
                if (h.isSelf) continue
                val op = synchronized(h.openPorts) { h.openPorts.toList() }
                if (cfg.identify) {
                    for (port in op) {
                        val job: (() -> Unit)? = when (port) {
                            502 -> { { Probes.modbus(h.ip, port, to)?.let { h.details["MODBUS"] = it } } }
                            102 -> { { Probes.s7(h.ip, to)?.let { h.details["S7"] = it } } }
                            2004 -> { { Probes.xgt(h.ip, to)?.let { h.details["XGT"] = it } } }
                            44818 -> { { Probes.enip(h.ip, to)?.let { h.details["ENIP"] = it } } }
                            8501 -> { { Probes.keyence(h.ip, to)?.let { h.details["KV"] = it } } }
                            5000, 5001, 5002 -> { {
                                if (h.details["MC"] == null) Probes.mcModel(h.ip, port, to)?.let { h.details["MC"] = L.f(R.string.port_suffix, it, port) }
                            } }
                            7171 -> { {
                                val b = Probes.banner(h.ip, port, to)
                                if (b != null) {
                                    h.details["BANNER:7171"] = "7171: $b"
                                    if (b.contains("password", true) || b.contains("ARCL", true)) h.details["ARCL"] = b
                                }
                            } }
                            21, 22, 23 -> { { Probes.banner(h.ip, port, to)?.let { h.details["BANNER:$port"] = "${PortTable.label(port)}: $it" } } }
                            80, 8080 -> { { Probes.http(h.ip, port, to)?.let { h.details["HTTP:$port"] = it } } }
                            else -> null
                        }
                        if (job != null) jobs.add(h to job)
                    }
                    // 포트 목록에 없던 미쓰비시 MC 포트를 사용자가 넣었을 수도 있으므로:
                    // 알 수 없는 열린 포트에는 MC → Modbus 순서로 한 번씩 물어봄
                    for (port in op.filter { it !in PortTable.labels }) {
                        jobs.add(h to {
                            if (h.details["MC"] == null) {
                                val mc = Probes.mcModel(h.ip, port, to)
                                if (mc != null) h.details["MC"] = L.f(R.string.port_suffix, mc, port)
                                else Probes.modbus(h.ip, port, to)?.let { h.details["MODBUS"] = L.f(R.string.port_suffix, it, port) }
                            }
                        })
                    }
                }
                if (cfg.hostnames) jobs.add(h to {
                    try {
                        val n = InetAddress.getByName(h.ip).canonicalHostName
                        if (n != null && n != h.ip) h.hostname = n
                    } catch (_: Exception) {}
                })
            }
            val done2 = AtomicInteger()
            try {
                for ((h, job) in jobs) p2.execute {
                    if (!stopped) {
                        try { job() } catch (_: Exception) {}
                        h.classify()
                        listener.onHost(h)
                    }
                    val d = done2.incrementAndGet()
                    listener.onProgress(d, jobs.size, L.s(R.string.phase_identify))
                }
                p2.shutdown()
                p2.awaitTermination(1, TimeUnit.HOURS)
            } catch (_: Exception) {}
        }

        val list = hosts.values.filter { it.alive }.onEach { it.classify() }.sortedBy { it.ipNum }
        listener.onFinished(list, stopped, System.currentTimeMillis() - t0)
    }
}
