package com.plcstudy.netscan

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("netscan", Context.MODE_PRIVATE) }

    // ---------- 뷰 ----------
    private lateinit var list: ListView
    private lateinit var txtNetKind: TextView
    private lateinit var txtNetInfo: TextView
    private lateinit var txtNetWarn: TextView
    private lateinit var btnSsid: TextView
    private lateinit var edtStart: EditText
    private lateinit var edtEnd: EditText
    private lateinit var edtPorts: EditText
    private lateinit var edtTimeout: EditText
    private lateinit var edtThreads: EditText
    private lateinit var chkPing: CheckBox
    private lateinit var chkIdentify: CheckBox
    private lateinit var chkFins: CheckBox
    private lateinit var chkHostname: CheckBox
    private lateinit var chkOnlyIndustrial: CheckBox
    private lateinit var panelSettings: View
    private lateinit var txtSettingsToggle: TextView
    private lateinit var btnScan: Button
    private lateinit var progress: ProgressBar
    private lateinit var txtStatus: TextView
    private lateinit var txtCount: TextView

    // ---------- 상태 ----------
    private var net: NetInfo? = null
    private var scanner: Scanner? = null
    private val results = ConcurrentHashMap<String, HostResult>()
    private val shown = ArrayList<HostResult>()
    private lateinit var adapter: HostAdapter
    @Volatile private var refreshPending = false
    private var lastScanTime: Date? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        list = findViewById(R.id.listHosts)
        val top = LayoutInflater.from(this).inflate(R.layout.panel_top, list, false)
        val footer = LayoutInflater.from(this).inflate(R.layout.panel_footer, list, false)
        list.addHeaderView(top, null, false)
        list.addFooterView(footer, null, false)
        adapter = HostAdapter()
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val i = pos - list.headerViewsCount
            if (i in shown.indices) showDetail(shown[i])
        }

        txtNetKind = top.findViewById(R.id.txtNetKind)
        txtNetInfo = top.findViewById(R.id.txtNetInfo)
        txtNetWarn = top.findViewById(R.id.txtNetWarn)
        btnSsid = top.findViewById(R.id.btnSsid)
        edtStart = top.findViewById(R.id.edtStart)
        edtEnd = top.findViewById(R.id.edtEnd)
        edtPorts = top.findViewById(R.id.edtPorts)
        edtTimeout = top.findViewById(R.id.edtTimeout)
        edtThreads = top.findViewById(R.id.edtThreads)
        chkPing = top.findViewById(R.id.chkPing)
        chkIdentify = top.findViewById(R.id.chkIdentify)
        chkFins = top.findViewById(R.id.chkFins)
        chkHostname = top.findViewById(R.id.chkHostname)
        chkOnlyIndustrial = top.findViewById(R.id.chkOnlyIndustrial)
        panelSettings = top.findViewById(R.id.panelSettings)
        txtSettingsToggle = top.findViewById(R.id.txtSettingsToggle)
        btnScan = top.findViewById(R.id.btnScan)
        progress = top.findViewById(R.id.progress)
        txtStatus = top.findViewById(R.id.txtStatus)
        txtCount = top.findViewById(R.id.txtCount)

        // 저장된 설정
        edtPorts.setText(prefs.getString("ports", PortTable.ALL_PORTS))
        edtTimeout.setText(prefs.getInt("timeout", 400).toString())
        edtThreads.setText(prefs.getInt("threads", 128).toString())
        chkPing.isChecked = prefs.getBoolean("ping", true)
        chkIdentify.isChecked = prefs.getBoolean("identify", true)
        chkFins.isChecked = prefs.getBoolean("fins", true)
        chkHostname.isChecked = prefs.getBoolean("hostname", false)

        top.findViewById<View>(R.id.rowSettingsTitle).setOnClickListener { toggleSettings() }
        top.findViewById<View>(R.id.btnRefreshNet).setOnClickListener { refreshNet(true) }
        top.findViewById<View>(R.id.btnPresetPlc).setOnClickListener {
            edtPorts.setText(PortTable.PLC_PORTS); toast("PLC·로봇 포트 ${PortTable.parse(PortTable.PLC_PORTS).size}개")
        }
        top.findViewById<View>(R.id.btnPresetAll).setOnClickListener {
            edtPorts.setText(PortTable.ALL_PORTS); toast("전체 포트 ${PortTable.parse(PortTable.ALL_PORTS).size}개")
        }
        top.findViewById<View>(R.id.btnShare).setOnClickListener { share() }
        btnSsid.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 23)
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
        chkOnlyIndustrial.setOnCheckedChangeListener { _, _ -> rebuildList() }
        btnScan.setOnClickListener { if (scanner == null) startScan() else stopScan() }

        applySystemBarInsets()
        refreshNet(true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshNet(false)
        if (net?.ssid == null && grantResults.any { it == PackageManager.PERMISSION_GRANTED })
            toast("Wi-Fi 이름이 안 보이면 폰의 '위치' 기능을 켜 주세요.")
    }

    override fun onDestroy() {
        scanner?.stop()
        super.onDestroy()
    }

    /** Android 15 이상 edge-to-edge 대응: 제목줄은 상태바만큼, 목록은 내비게이션바만큼 여백 */
    private fun applySystemBarInsets() {
        if (Build.VERSION.SDK_INT < 35) return
        val root = findViewById<View>(R.id.rootLayout)
        val header = findViewById<View>(R.id.header)
        val headerTop = header.paddingTop
        val padB = list.paddingBottom
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            header.setPadding(header.paddingLeft, headerTop + bars.top, header.paddingRight, header.paddingBottom)
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, padB + maxOf(bars.bottom, ime.bottom))
            WindowInsets.CONSUMED
        }
        root.requestApplyInsets()
    }

    private fun toggleSettings() {
        val show = panelSettings.visibility != View.VISIBLE
        panelSettings.visibility = if (show) View.VISIBLE else View.GONE
        txtSettingsToggle.text = if (show) "상세 설정 ▲" else "상세 설정 ▼"
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // =====================================================================
    // 현재 네트워크
    // =====================================================================
    private fun refreshNet(fillRange: Boolean) {
        val n = NetInfoReader.read(this)
        net = n
        txtNetKind.text = when {
            n.ip == null -> "연결된 Wi-Fi·이더넷 없음"
            n.kind == "Wi-Fi" -> "Wi-Fi  ${n.ssid ?: ""}".trim()
            else -> "${n.kind}  (${n.iface ?: ""})"
        }
        val sb = StringBuilder()
        if (n.ip != null) {
            sb.append("내 IP     ${n.ip}/${n.prefix}\n")
            sb.append("서브넷    ${n.mask}\n")
            sb.append("게이트웨이 ${n.gateway ?: "-"}\n")
            sb.append("DNS       ${if (n.dns.isEmpty()) "-" else n.dns.joinToString(", ")}\n")
            val wifi = listOfNotNull(
                n.linkSpeedMbps?.let { "${it}Mbps" },
                n.rssi?.let { "신호 ${it}dBm" },
                n.freqMHz?.let { if (it > 4900) "5GHz" else "2.4GHz" }
            )
            if (wifi.isNotEmpty()) sb.append("Wi-Fi     ${wifi.joinToString(" · ")}\n")
            sb.append("인터넷    ${if (n.hasInternet) "연결됨" else "없음 (사내·장비 전용망)"}")
        } else {
            sb.append("Wi-Fi 에 연결한 뒤 '새로고침'을 누르세요.")
        }
        txtNetInfo.text = sb.toString()

        val warns = ArrayList<String>()
        if (n.ip != null && !n.hasInternet && n.mobileAlsoOn)
            warns.add("인터넷 없는 Wi-Fi 입니다. 스캔할 때는 앱이 자동으로 이 Wi-Fi 로 고정해서 검사합니다.")
        if (n.ip != null && n.prefix < 24)
            warns.add("서브넷이 /${n.prefix} 로 넓어서 기본 범위는 내 IP 기준 256개로 잡았습니다. 필요하면 직접 바꾸세요.")
        if (n.kind == "핫스팟·기타")
            warns.add("핫스팟/기타 인터페이스(${n.iface}) 주소로 범위를 잡았습니다.")
        txtNetWarn.visibility = if (warns.isEmpty()) View.GONE else View.VISIBLE
        txtNetWarn.text = warns.joinToString("\n") { "• $it" }

        val needPerm = n.kind == "Wi-Fi" && n.ssid == null && Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
        btnSsid.visibility = if (needPerm) View.VISIBLE else View.GONE

        if (fillRange && scanner == null) {
            n.defaultRange()?.let { (a, b) -> edtStart.setText(a); edtEnd.setText(b) }
        }
    }

    // =====================================================================
    // 스캔
    // =====================================================================
    private fun startScan() {
        refreshNet(false)
        val n = net
        val s = IpUtil.toLong(edtStart.text.toString())
        val e = IpUtil.toLong(edtEnd.text.toString())
        if (s == null || e == null) { toast("IP 주소 형식을 확인하세요. 예) 192.168.0.1"); return }
        if (e < s) { toast("끝 IP 가 시작 IP 보다 작습니다."); return }
        if (e - s + 1 > 4096) { toast("한 번에 4096개까지 스캔할 수 있습니다."); return }
        val ports = PortTable.parse(edtPorts.text.toString())
        if (ports.isEmpty() && !chkPing.isChecked && !chkFins.isChecked) { toast("확인할 포트를 입력하세요."); return }
        val timeout = (edtTimeout.text.toString().toIntOrNull() ?: 400).coerceIn(100, 5000)
        val threads = (edtThreads.text.toString().toIntOrNull() ?: 128).coerceIn(4, 256)
        edtTimeout.setText(timeout.toString()); edtThreads.setText(threads.toString())

        prefs.edit()
            .putString("ports", edtPorts.text.toString())
            .putInt("timeout", timeout).putInt("threads", threads)
            .putBoolean("ping", chkPing.isChecked).putBoolean("identify", chkIdentify.isChecked)
            .putBoolean("fins", chkFins.isChecked).putBoolean("hostname", chkHostname.isChecked)
            .apply()

        // 인터넷 없는 Wi-Fi 라도 모바일 데이터로 새지 않게 이 네트워크로 고정
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        n?.network?.let { try { cm.bindProcessToNetwork(it) } catch (_: Exception) {} }

        results.clear()
        rebuildList()
        lastScanTime = Date()
        btnScan.text = "중지"
        btnScan.setBackgroundResource(R.drawable.bg_btn_stop)
        progress.visibility = View.VISIBLE
        progress.progress = 0
        txtStatus.text = "스캔 준비 중… (${IpUtil.toIp(s)} ~ ${IpUtil.toIp(e)}, 포트 ${ports.size}개)"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val cfg = ScanConfig(
            startIp = s, endIp = e, ports = ports, timeoutMs = timeout, threads = threads,
            ping = chkPing.isChecked, identify = chkIdentify.isChecked, fins = chkFins.isChecked,
            hostnames = chkHostname.isChecked, myIp = n?.ip, gateway = n?.gateway
        )
        val sc = Scanner(cfg, object : Scanner.Listener {
            override fun onHost(h: HostResult) {
                results[h.ip] = h
                scheduleRefresh()
            }

            override fun onProgress(done: Int, total: Int, phase: String) {
                main.post {
                    if (scanner == null) return@post
                    val pct = if (total == 0) 0 else done * 100 / total
                    progress.progress = if (total == 0) 0 else done * 1000 / total
                    txtStatus.text = "$phase… $pct%  ($done / $total)"
                }
            }

            override fun onFinished(hosts: List<HostResult>, stopped: Boolean, elapsedMs: Long) {
                main.post {
                    hosts.forEach { results[it.ip] = it }
                    endScanUi()
                    val ind = hosts.count { it.category.isIndustrial }
                    txtStatus.text = (if (stopped) "중지됨 · " else "완료 · ") +
                        "%.1f초 · 장비 %d대 (PLC·로봇·산업기기 %d대)".format(elapsedMs / 1000.0, hosts.size, ind)
                    rebuildList()
                }
            }
        })
        scanner = sc
        sc.start()
    }

    private fun stopScan() {
        txtStatus.text = "중지하는 중…"
        scanner?.stop()
    }

    private fun endScanUi() {
        scanner = null
        btnScan.text = "다시 스캔"
        btnScan.setBackgroundResource(R.drawable.bg_btn_primary)
        progress.visibility = View.INVISIBLE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try { cm.bindProcessToNetwork(null) } catch (_: Exception) {}
    }

    private fun scheduleRefresh() {
        if (refreshPending) return
        refreshPending = true
        main.postDelayed({ refreshPending = false; rebuildList() }, 250)
    }

    private fun rebuildList() {
        val all = results.values.sortedBy { it.ipNum }
        val only = chkOnlyIndustrial.isChecked
        shown.clear()
        shown.addAll(if (only) all.filter { it.category.isIndustrial } else all)
        val ind = all.count { it.category.isIndustrial }
        txtCount.text = "찾은 장비 ${all.size}" + (if (ind > 0) "  ·  PLC·로봇 $ind" else "")
        adapter.notifyDataSetChanged()
    }

    // =====================================================================
    // 목록
    // =====================================================================
    private inner class HostAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = shown[position].ipNum

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_host, parent, false)
            val h = shown[position]
            val badge = v.findViewById<TextView>(R.id.badge)
            badge.text = h.category.badge
            badge.background = GradientDrawable().apply {
                cornerRadius = 12 * resources.displayMetrics.density
                setColor(h.category.color)
            }
            val tags = listOfNotNull(
                if (h.isGateway) "게이트웨이" else null,
                if (h.isSelf) "이 폰" else null
            )
            v.findViewById<TextView>(R.id.txtIp).text =
                h.ip + if (tags.isNotEmpty()) "  " + tags.joinToString(" ") { "[$it]" } else ""
            v.findViewById<TextView>(R.id.txtPing).text = h.pingMs?.let { "${it}ms" } ?: ""
            v.findViewById<TextView>(R.id.txtTitle).text = h.title
            val ports = synchronized(h.openPorts) { h.openPorts.toList() }
            val tp = v.findViewById<TextView>(R.id.txtPorts)
            tp.text = if (ports.isEmpty()) "열린 포트 없음" else "포트 " + ports.joinToString(" · ")
            tp.setTextColor(if (ports.isEmpty()) 0xFF8D99A6.toInt() else 0xFF1565C0.toInt())
            val sub = listOfNotNull(h.hostname, h.subInfo().takeIf { it.isNotEmpty() }).joinToString(" · ")
            val ts = v.findViewById<TextView>(R.id.txtSub)
            ts.text = sub
            ts.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
            return v
        }
    }

    // =====================================================================
    // 상세 보기
    // =====================================================================
    private fun detailText(h: HostResult): String {
        val sb = StringBuilder()
        sb.append("추정: ${h.title}\n")
        sb.append("분류: ${h.category.badge}\n")
        h.hostname?.let { sb.append("호스트 이름: $it\n") }
        h.pingMs?.let { sb.append("Ping: ${it}ms\n") }
        if (h.isGateway) sb.append("※ 이 네트워크의 게이트웨이(공유기)\n")
        if (h.isSelf) sb.append("※ 지금 사용 중인 이 폰\n")
        val ports = synchronized(h.openPorts) { h.openPorts.toList() }
        sb.append("\n[열린 포트]\n")
        if (ports.isEmpty()) sb.append("  없음 (Ping 또는 접속 거절 응답으로 확인)\n")
        ports.forEach { sb.append("  %-5d %s\n".format(it, PortTable.label(it))) }
        val d = synchronized(h.details) { LinkedHashMap(h.details) }
        if (d.isNotEmpty()) {
            sb.append("\n[조회 결과]\n")
            d.forEach { (k, v) -> sb.append("  ${detailKey(k)}: $v\n") }
        }
        return sb.toString().trimEnd()
    }

    private fun detailKey(k: String) = when {
        k == "MC" -> "MC 프로토콜 형명"
        k == "S7" -> "S7 통신"
        k == "XGT" -> "XGT FEnet"
        k == "FINS" -> "FINS 형식"
        k == "ENIP" -> "EtherNet/IP"
        k == "MODBUS" -> "Modbus 기기정보"
        k == "KV" -> "KV 상위링크"
        k == "ARCL" -> "ARCL"
        k.startsWith("HTTP:") -> "웹(${k.substringAfter(':')})"
        k.startsWith("BANNER:") -> "인사말"
        else -> k
    }

    private fun showDetail(h: HostResult) {
        val tv = TextView(this).apply {
            text = detailText(h)
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            val p = (18 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
        }
        val ports = synchronized(h.openPorts) { h.openPorts.toList() }
        val webPort = listOf(80, 8080, 443).firstOrNull { it in ports }
        val b = AlertDialog.Builder(this)
            .setTitle(h.ip)
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("닫기", null)
            .setNeutralButton("IP 복사") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("IP", h.ip))
                toast("${h.ip} 복사됨")
            }
        if (webPort != null) {
            b.setNegativeButton("웹 열기") { _, _ ->
                val url = if (webPort == 443) "https://${h.ip}" else "http://${h.ip}:$webPort"
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { toast("브라우저를 열 수 없습니다.") }
            }
        }
        b.show()
    }

    // =====================================================================
    // 공유 (카톡·메일·메모 등으로 결과 보내기)
    // =====================================================================
    private fun share() {
        val all = results.values.sortedBy { it.ipNum }
        if (all.isEmpty()) { toast("먼저 스캔하세요."); return }
        val n = net
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(lastScanTime ?: Date())
        val sb = StringBuilder()
        sb.append("[PLC STUDY 네트워크 스캐너] $time\n")
        if (n?.ip != null) sb.append("${n.kind} ${n.ssid ?: ""} / 내 IP ${n.ip}/${n.prefix} / GW ${n.gateway ?: "-"}\n")
        sb.append("장비 ${all.size}대\n\n")
        sb.append("IP,분류,추정,열린포트,조회결과\n")
        for (h in all) {
            val ports = synchronized(h.openPorts) { h.openPorts.joinToString(" ") }
            val det = synchronized(h.details) { h.details.values.joinToString(" / ") }
            sb.append(listOf(h.ip, h.category.badge, h.title, ports, det)
                .joinToString(",") { "\"" + it.replace("\"", "'") + "\"" }).append('\n')
        }
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "네트워크 스캔 결과 $time")
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(i, "스캔 결과 공유"))
    }
}
