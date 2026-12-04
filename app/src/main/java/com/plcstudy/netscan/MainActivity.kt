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
        L.init(this)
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
            edtPorts.setText(PortTable.PLC_PORTS); toast(getString(R.string.toast_preset_plc, PortTable.parse(PortTable.PLC_PORTS).size))
        }
        top.findViewById<View>(R.id.btnPresetAll).setOnClickListener {
            edtPorts.setText(PortTable.ALL_PORTS); toast(getString(R.string.toast_preset_all, PortTable.parse(PortTable.ALL_PORTS).size))
        }
        top.findViewById<View>(R.id.btnShare).setOnClickListener { share() }
        btnSsid.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 23)
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
        chkOnlyIndustrial.setOnCheckedChangeListener { _, _ -> rebuildList() }
        btnScan.setOnClickListener { if (scanner == null) startScan() else stopScan() }

        // PLC STUDY 유튜브 채널 연결 (제목줄 배지 + 아래쪽 버튼)
        findViewById<View>(R.id.chipPlcStudy).setOnClickListener { openYoutube() }
        footer.findViewById<View>(R.id.btnYoutube).setOnClickListener { openYoutube() }
        txtCount.text = getString(R.string.count_found, 0)
        footer.findViewById<TextView>(R.id.txtVersion).text = "Net Scan v" + appVersion()

        applySystemBarInsets()
        refreshNet(true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshNet(false)
        if (net?.ssid == null && grantResults.any { it == PackageManager.PERMISSION_GRANTED })
            toast(getString(R.string.toast_location))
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

    /** 유튜브 앱이 있으면 앱으로, 없으면 브라우저로 PLC STUDY 채널 열기 */
    private fun openYoutube() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.youtube_url))))
        } catch (_: Exception) {
            toast(getString(R.string.no_browser))
        }
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) { "" }

    private fun toggleSettings() {
        val show = panelSettings.visibility != View.VISIBLE
        panelSettings.visibility = if (show) View.VISIBLE else View.GONE
        txtSettingsToggle.text = getString(if (show) R.string.settings_open else R.string.settings_closed)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // =====================================================================
    // 현재 네트워크
    // =====================================================================
    private fun refreshNet(fillRange: Boolean) {
        val n = NetInfoReader.read(this)
        net = n
        txtNetKind.text = when {
            n.ip == null -> getString(R.string.no_network)
            n.kind == "Wi-Fi" -> "Wi-Fi  ${n.ssid ?: ""}".trim()
            else -> "${n.kind}  (${n.iface ?: ""})"
        }
        val sb = StringBuilder()
        if (n.ip != null) {
            sb.append(getString(R.string.ni_ip, "${n.ip}/${n.prefix}")).append('\n')
            sb.append(getString(R.string.ni_mask, n.mask)).append('\n')
            sb.append(getString(R.string.ni_gw, n.gateway ?: "-")).append('\n')
            sb.append(getString(R.string.ni_dns, if (n.dns.isEmpty()) "-" else n.dns.joinToString(", "))).append('\n')
            val wifi = listOfNotNull(
                n.linkSpeedMbps?.let { "${it}Mbps" },
                n.rssi?.let { getString(R.string.ni_signal, it) },
                n.freqMHz?.let { if (it > 4900) "5GHz" else "2.4GHz" }
            )
            if (wifi.isNotEmpty()) sb.append(getString(R.string.ni_wifi, wifi.joinToString(" · "))).append('\n')
            sb.append(getString(R.string.ni_internet, getString(if (n.hasInternet) R.string.ni_inet_yes else R.string.ni_inet_no)))
        } else {
            sb.append(getString(R.string.ni_connect_first))
        }
        txtNetInfo.text = sb.toString()

        val warns = ArrayList<String>()
        if (n.ip != null && !n.hasInternet && n.mobileAlsoOn)
            warns.add(getString(R.string.warn_no_inet))
        if (n.ip != null && n.prefix < 24)
            warns.add(getString(R.string.warn_wide, n.prefix))
        if (n.kind == getString(R.string.kind_hotspot))
            warns.add(getString(R.string.warn_hotspot, n.iface))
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
        if (s == null || e == null) { toast(getString(R.string.err_ip_format)); return }
        if (e < s) { toast(getString(R.string.err_ip_order)); return }
        if (e - s + 1 > 4096) { toast(getString(R.string.err_ip_max)); return }
        val ports = PortTable.parse(edtPorts.text.toString())
        if (ports.isEmpty() && !chkPing.isChecked && !chkFins.isChecked) { toast(getString(R.string.err_ports)); return }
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
        btnScan.text = getString(R.string.btn_stop)
        btnScan.setBackgroundResource(R.drawable.bg_btn_stop)
        progress.visibility = View.VISIBLE
        progress.progress = 0
        txtStatus.text = getString(R.string.status_preparing, IpUtil.toIp(s), IpUtil.toIp(e), ports.size)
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
                    txtStatus.text = getString(if (stopped) R.string.status_stopped_prefix else R.string.status_done_prefix) +
                        getString(R.string.status_summary, elapsedMs / 1000.0, hosts.size, ind)
                    rebuildList()
                }
            }
        })
        scanner = sc
        sc.start()
    }

    private fun stopScan() {
        txtStatus.text = getString(R.string.status_stopping)
        scanner?.stop()
    }

    private fun endScanUi() {
        scanner = null
        btnScan.text = getString(R.string.btn_rescan)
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
        txtCount.text = getString(R.string.count_found, all.size) + (if (ind > 0) getString(R.string.count_ind, ind) else "")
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
                if (h.isGateway) getString(R.string.tag_gateway) else null,
                if (h.isSelf) getString(R.string.tag_self) else null
            )
            v.findViewById<TextView>(R.id.txtIp).text =
                h.ip + if (tags.isNotEmpty()) "  " + tags.joinToString(" ") { "[$it]" } else ""
            v.findViewById<TextView>(R.id.txtPing).text = h.pingMs?.let { "${it}ms" } ?: ""
            v.findViewById<TextView>(R.id.txtTitle).text = h.title
            val ports = synchronized(h.openPorts) { h.openPorts.toList() }
            val tp = v.findViewById<TextView>(R.id.txtPorts)
            tp.text = if (ports.isEmpty()) getString(R.string.no_open_ports) else getString(R.string.ports_prefix) + ports.joinToString(" · ")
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
        sb.append(getString(R.string.d_guess, h.title)).append('\n')
        sb.append(getString(R.string.d_category, h.category.badge)).append('\n')
        h.hostname?.let { sb.append(getString(R.string.d_hostname, it)).append('\n') }
        h.pingMs?.let { sb.append("Ping: ${it}ms\n") }
        if (h.isGateway) sb.append(getString(R.string.d_gateway)).append('\n')
        if (h.isSelf) sb.append(getString(R.string.d_self)).append('\n')
        val ports = synchronized(h.openPorts) { h.openPorts.toList() }
        sb.append('\n').append(getString(R.string.d_open_ports)).append('\n')
        if (ports.isEmpty()) sb.append(getString(R.string.d_no_ports)).append('\n')
        ports.forEach { sb.append("  %-5d %s\n".format(it, PortTable.label(it))) }
        val d = synchronized(h.details) { LinkedHashMap(h.details) }
        if (d.isNotEmpty()) {
            sb.append('\n').append(getString(R.string.d_results)).append('\n')
            d.forEach { (k, v) -> sb.append("  ${detailKey(k)}: $v\n") }
        }
        return sb.toString().trimEnd()
    }

    private fun detailKey(k: String) = when {
        k == "MC" -> getString(R.string.k_mc)
        k == "S7" -> getString(R.string.k_s7)
        k == "XGT" -> "XGT FEnet"
        k == "FINS" -> getString(R.string.k_fins)
        k == "ENIP" -> "EtherNet/IP"
        k == "MODBUS" -> getString(R.string.k_modbus)
        k == "KV" -> getString(R.string.k_kv)
        k == "ARCL" -> "ARCL"
        k.startsWith("HTTP:") -> getString(R.string.k_http, k.substringAfter(':'))
        k.startsWith("BANNER:") -> getString(R.string.k_banner)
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
            .setPositiveButton(getString(R.string.btn_close), null)
            .setNeutralButton(getString(R.string.btn_copy_ip)) { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("IP", h.ip))
                toast(getString(R.string.toast_copied, h.ip))
            }
        if (webPort != null) {
            b.setNegativeButton(getString(R.string.btn_open_web)) { _, _ ->
                val url = if (webPort == 443) "https://${h.ip}" else "http://${h.ip}:$webPort"
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { toast(getString(R.string.no_browser)) }
            }
        }
        b.show()
    }

    // =====================================================================
    // 공유 (카톡·메일·메모 등으로 결과 보내기)
    // =====================================================================
    private fun share() {
        val all = results.values.sortedBy { it.ipNum }
        if (all.isEmpty()) { toast(getString(R.string.toast_scan_first)); return }
        val n = net
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(lastScanTime ?: Date())
        val sb = StringBuilder()
        sb.append("[PLC STUDY Net Scan] $time\n")
        if (n?.ip != null) sb.append("${n.kind} ${n.ssid ?: ""} / ${getString(R.string.share_my_ip)} ${n.ip}/${n.prefix} / GW ${n.gateway ?: "-"}\n")
        sb.append(getString(R.string.share_devices, all.size)).append("\n\n")
        sb.append(getString(R.string.share_csv_head)).append('\n')
        for (h in all) {
            val ports = synchronized(h.openPorts) { h.openPorts.joinToString(" ") }
            val det = synchronized(h.details) { h.details.values.joinToString(" / ") }
            sb.append(listOf(h.ip, h.category.badge, h.title, ports, det)
                .joinToString(",") { "\"" + it.replace("\"", "'") + "\"" }).append('\n')
        }
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.share_subject, time))
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(i, getString(R.string.share_chooser)))
    }
}
