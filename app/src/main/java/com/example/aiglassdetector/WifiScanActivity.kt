package com.example.aiglassdetector

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import java.util.Locale

/**
 * 와이파이 탐지
 * - 스캔이 끝나면 바로 다음 스캔 시작 (연속 스캔)
 * - 같은 이름의 와이파이(2.4/5GHz, 주소가 바뀐 핫스팟 등)는 한 줄로 묶음
 * - 종류(공유기·핫스팟·Wi-Fi Direct) 추정, 신호 세기 0~100 막대
 * - 항목을 누르면 그 와이파이 하나만 신호 세기로 추적
 * - Wi-Fi Direct 기기 검색 (30초마다)
 */
class WifiScanActivity : AppCompatActivity() {

    /** 공유기 주소(BSSID)별 측정 기록 */
    private class ApStat(val bssid: String) {
        var ssid = ""
        var freq = 0
        var last = -100
        var smooth = -100.0
        var lastTs = -1L            // ScanResult.timestamp: 이 값이 바뀌어야 '새 측정값'
        var lastSeen = 0L
        var updates = 0
    }

    /** 화면에 한 줄로 보여 줄 묶음 (같은 이름 = 같은 와이파이) */
    private class ApGroup(val key: String, val ssid: String, val members: List<ApStat>, current: Set<String>) {
        val fresh = members.filter { it.bssid in current }
        val best: ApStat = fresh.maxByOrNull { it.smooth } ?: members.maxBy { it.lastSeen }
        val stale = fresh.isEmpty()
        val bands = members.map { WifiClassifier.band(it.freq) }.toSet()
        val guess = WifiClassifier.guess(ssid, members.map { it.bssid }, bands)
        val signal = SignalUi.percent(best.smooth)
        val lastSeen = members.maxOf { it.lastSeen }
        val updates = members.sumOf { it.updates }
        val title = if (ssid.isBlank()) "(숨김 네트워크)" else ssid

        fun channels(): String = members.sortedBy { it.freq }
            .map { WifiClassifier.bandAndChannel(it.freq) }.distinct().joinToString(", ")
    }

    private lateinit var wifi: WifiManager
    private var p2p: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var receiverRegistered = false
    private var awaitingOwnScan = false   // 내가 요청한 스캔의 결과를 기다리는 중

    private val stats = HashMap<String, ApStat>()
    private var currentBssids: Set<String> = emptySet()
    private var p2pRows: List<Row> = emptyList()

    // 추적 (묶음 단위)
    private var trackedKey: String? = null
    private val trackHistory = ArrayDeque<Double>() // 최근 평균 dBm (추세 계산용)

    // 스캔 통계
    private var scanStartedAt = 0L
    private var scanCount = 0
    private var avgScanMs = 0.0
    private var throttled = false
    private var p2pNote = ""

    private lateinit var alert: AlertHelper
    private lateinit var adapter: RowAdapter
    private lateinit var tvStatus: TextView
    private lateinit var tvHint: TextView
    private lateinit var btnScan: Button
    private lateinit var cbOnlySuspicious: CheckBox
    private lateinit var trackPanel: LinearLayout
    private lateinit var tvTrackIcon: TextView
    private lateinit var tvTrackTitle: TextView
    private lateinit var tvTrackType: TextView
    private lateinit var tvTrackSignal: TextView
    private lateinit var tvTrackWord: TextView
    private lateinit var tvTrackTrend: TextView
    private lateinit var tvTrkDbm: TextView
    private lateinit var tvTrkBand: TextView
    private lateinit var tvTrkCount: TextView
    private lateinit var tvTrkReason: TextView
    private lateinit var tvTrkAddr: TextView
    private lateinit var progressSignal: ProgressBar

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.all { it }) startLoop()
            else tvStatus.text = "권한이 거부되었습니다. 설정에서 '위치'와 '근처 기기' 권한을 허용해 주세요."
        }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> {
                    val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
                    onScanFinished(updated)
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wifi)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        p2p = getSystemService(WifiP2pManager::class.java)
        channel = p2p?.initialize(this, mainLooper, null)
        alert = AlertHelper(this)

        tvStatus = findViewById(R.id.tvStatus)
        tvHint = findViewById(R.id.tvHint)
        btnScan = findViewById(R.id.btnScan)
        cbOnlySuspicious = findViewById(R.id.cbOnlySuspicious)
        trackPanel = findViewById(R.id.trackPanel)
        tvTrackIcon = findViewById(R.id.tvTrackIcon)
        tvTrackTitle = findViewById(R.id.tvTrackTitle)
        tvTrackType = findViewById(R.id.tvTrackType)
        tvTrackSignal = findViewById(R.id.tvTrackSignal)
        tvTrackWord = findViewById(R.id.tvTrackWord)
        tvTrackTrend = findViewById(R.id.tvTrackTrend)
        tvTrkDbm = findViewById(R.id.tvTrkDbm)
        tvTrkBand = findViewById(R.id.tvTrkBand)
        tvTrkCount = findViewById(R.id.tvTrkCount)
        tvTrkReason = findViewById(R.id.tvTrkReason)
        tvTrkAddr = findViewById(R.id.tvTrkAddr)
        progressSignal = findViewById(R.id.progressSignal)

        cbOnlySuspicious.setOnCheckedChangeListener { _, _ -> render() }
        findViewById<CheckBox>(R.id.cbSound).setOnCheckedChangeListener { _, c -> alert.soundEnabled = c }
        findViewById<Button>(R.id.btnStopTrack).setOnClickListener { stopTracking() }

        adapter = RowAdapter { row ->
            // 와이파이 줄만 추적 가능 (Wi-Fi Direct 검색 결과는 신호 세기 정보가 없음)
            if (row.key.startsWith("ap:")) startTracking(row.key.removePrefix("ap:"))
        }
        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)
        rv.addItemDecoration(DividerItemDecoration(this, DividerItemDecoration.VERTICAL))
        (rv.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false // 값만 바뀔 때 깜빡임 방지
        rv.adapter = adapter

        btnScan.setOnClickListener {
            if (running) stopLoop() else ensurePermissionsThenStart()
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        if (running) {
            requestScan()
            handler.post(p2pLoop)
        }
        if (trackedKey != null) handler.post(beepLoop)
        handler.post(uiLoop)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        awaitingOwnScan = false
        if (receiverRegistered) {
            unregisterReceiver(receiver)
            receiverRegistered = false
        }
        stopPeerDiscovery()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (Build.VERSION.SDK_INT >= 27) channel?.close()
        channel = null
        alert.release()
    }

    // ---------- 권한 ----------

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasPermissions() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensurePermissionsThenStart() {
        if (hasPermissions()) startLoop() else permLauncher.launch(requiredPermissions())
    }

    // ---------- 연속 스캔 ----------

    private fun startLoop() {
        if (!wifi.isWifiEnabled) {
            tvStatus.text = "와이파이가 꺼져 있습니다. 와이파이를 켜 주세요. (인터넷 연결은 필요 없어요)"
            return
        }
        // 위치(GPS)가 꺼져 있으면 스캔 결과가 빈 목록으로 온다
        val lm = getSystemService(LocationManager::class.java)
        if (lm != null && !LocationManagerCompat.isLocationEnabled(lm)) {
            tvStatus.text = "와이파이 스캔은 위치(GPS)가 켜져 있어야 합니다. 위치를 켠 뒤 다시 시작해 주세요."
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            return
        }
        running = true
        btnScan.text = "스캔 중지"
        requestScan()
        handler.removeCallbacks(p2pLoop)
        handler.post(p2pLoop)
    }

    private fun stopLoop() {
        running = false
        awaitingOwnScan = false
        btnScan.text = "스캔 시작"
        handler.removeCallbacks(retryScan)
        handler.removeCallbacks(p2pLoop)
        stopPeerDiscovery()
        render()
    }

    /** 스캔 요청. 거절되면(횟수 제한) 잠시 후 다시 시도 */
    private fun requestScan() {
        if (!running) return
        handler.removeCallbacks(retryScan)
        @Suppress("DEPRECATION")
        val ok = try {
            wifi.startScan()
        } catch (e: SecurityException) {
            false
        }
        if (ok) {
            awaitingOwnScan = true
            scanStartedAt = SystemClock.elapsedRealtime()
            // 결과가 15초 안에 안 오면 다시 요청 (안전장치)
            handler.postDelayed(retryScan, 15_000)
        } else {
            awaitingOwnScan = false
            throttled = true
            handler.postDelayed(retryScan, 3_000)
        }
    }

    private val retryScan = Runnable { requestScan() }

    /**
     * 스캔 결과 도착.
     * 다른 앱이 요청한 스캔 결과도 이 알림으로 오므로, 목록은 항상 갱신하되
     * 다음 스캔은 '내가 요청한 스캔'이 끝났을 때만 시작한다. (2분 4회 한도 아끼기)
     */
    private fun onScanFinished(updated: Boolean) {
        updateAccessPoints()
        if (!running || !awaitingOwnScan) return

        awaitingOwnScan = false
        val now = SystemClock.elapsedRealtime()
        if (updated && scanStartedAt > 0) {
            val ms = (now - scanStartedAt).toDouble()
            avgScanMs = if (scanCount == 0) ms else avgScanMs * 0.8 + ms * 0.2
            scanCount++
            throttled = false
            requestScan()
        } else {
            // 내 스캔이 실패함 → 1초 쉬고 다시
            handler.removeCallbacks(retryScan)
            handler.postDelayed(retryScan, 1_000)
        }
    }

    // ---------- 와이파이 목록 ----------

    private fun groupKeyOf(st: ApStat) = if (st.ssid.isBlank()) "bssid:${st.bssid}" else "ssid:${st.ssid}"

    private fun groups(): List<ApGroup> =
        stats.values.groupBy { groupKeyOf(it) }
            .map { (key, members) -> ApGroup(key, members.first().ssid, members, currentBssids) }

    private fun trackedGroup(): ApGroup? {
        val key = trackedKey ?: return null
        val members = stats.values.filter { groupKeyOf(it) == key }
        if (members.isEmpty()) return null
        return ApGroup(key, members.first().ssid, members, currentBssids)
    }

    @SuppressLint("MissingPermission")
    private fun updateAccessPoints() {
        val results: List<ScanResult> = try {
            wifi.scanResults ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        val now = System.currentTimeMillis()
        val seen = HashSet<String>()
        var trackedUpdated = false
        for (r in results) {
            val bssid = r.BSSID ?: continue
            seen.add(bssid)
            val st = stats.getOrPut(bssid) { ApStat(bssid) }
            @Suppress("DEPRECATION")
            val ssid = (r.SSID ?: "").removeSurrounding("\"")
            st.ssid = ssid
            st.freq = r.frequency
            // 이전 스캔 결과가 재사용된 경우는 새 측정값으로 치지 않음
            if (r.timestamp != st.lastTs) {
                st.lastTs = r.timestamp
                st.last = r.level
                st.smooth = if (st.updates == 0) r.level.toDouble() else st.smooth * 0.6 + r.level * 0.4
                st.updates++
                st.lastSeen = now
                if (groupKeyOf(st) == trackedKey) trackedUpdated = true
            }
        }
        currentBssids = seen

        // 추적 중인 와이파이의 추세 기록 (묶음에서 가장 센 신호 기준)
        if (trackedUpdated) {
            trackedGroup()?.let { g ->
                trackHistory.addLast(g.best.smooth)
                while (trackHistory.size > 4) trackHistory.removeFirst()
            }
        }

        // 오래 안 보인 공유기는 기록 삭제 (추적 중인 것은 유지)
        stats.values.removeAll { now - it.lastSeen > 120_000 && groupKeyOf(it) != trackedKey }
        render()
    }

    private fun groupRow(g: ApGroup): Row {
        var level = Level.INFO
        val reasons = mutableListOf<String>()

        when (g.guess.kind) {
            WifiKind.DIRECT -> level = Level.max(level, Level.WARN)
            WifiKind.HOTSPOT -> if (g.guess.sure) level = Level.max(level, Level.WARN)
            else -> Unit
        }
        Signatures.classifyName(stripDirectPrefix(g.ssid))?.let {
            level = Level.max(level, it.level)
            reasons.add(it.reason)
        }
        reasons.addAll(g.guess.reasons)

        val ago = (System.currentTimeMillis() - g.lastSeen) / 1000
        val extra = buildList {
            add("${g.best.last} dBm")
            add(g.channels())
            if (g.members.size > 1) add("주소 ${g.members.size}개")
            add(if (g.stale) "${ago}초 전" else "지금 보임")
        }

        return Row(
            key = "ap:${g.key}",
            level = level,
            title = g.title,
            subtitle = extra.joinToString(" · "),
            detail = if (reasons.isEmpty()) "" else "근거: " + reasons.joinToString(" / "),
            stale = g.stale,
            highlighted = g.key == trackedKey,
            sort = if (g.stale) -1 else g.signal,
            typeIcon = g.guess.icon,
            typeName = g.guess.name,
            signal = if (g.stale) 0 else g.signal,
        )
    }

    /** 'DIRECT-xx-Galaxy S24' → 'Galaxy S24' (뒤에 붙은 기기 이름으로 다시 판정하려고) */
    private fun stripDirectPrefix(ssid: String): String {
        if (!ssid.lowercase(Locale.ROOT).startsWith("direct-")) return ssid
        return ssid.split("-", limit = 3).getOrNull(2) ?: ssid
    }

    // ---------- 추적 모드 ----------

    private fun startTracking(key: String) {
        trackedKey = key
        trackHistory.clear()
        trackedGroup()?.let { trackHistory.addLast(it.best.smooth) }
        trackPanel.visibility = View.VISIBLE
        handler.removeCallbacks(beepLoop)
        handler.post(beepLoop)
        render()
    }

    private fun stopTracking() {
        trackedKey = null
        trackHistory.clear()
        trackPanel.visibility = View.GONE
        handler.removeCallbacks(beepLoop)
        render()
    }

    private fun renderTracking() {
        val g = trackedGroup() ?: return
        val ago = (System.currentTimeMillis() - g.lastSeen) / 1000

        tvTrackIcon.text = g.guess.icon
        tvTrackTitle.text = g.title
        tvTrackType.text = g.guess.name + if (g.members.size > 1) " · 같은 이름 ${g.members.size}개 묶음" else ""
        tvTrkBand.text = g.channels()
        tvTrkCount.text = "${g.updates}회 · 마지막 갱신 ${ago}초 전"
        tvTrkReason.text = g.guess.reasons.ifEmpty { listOf("단서 없음") }.joinToString("\n")
        tvTrkAddr.text = g.members.sortedByDescending { it.smooth }.joinToString("\n") {
            "${it.bssid}  (${WifiClassifier.bandAndChannel(it.freq)})"
        }

        if (ago > 10) {
            setTrackSignal(0)
            tvTrackWord.text = "신호 없음"
            tvTrackWord.setTextColor(SignalUi.color(0))
            tvTrackTrend.text = "${ago}초째 안 잡힘 — 범위를 벗어났거나 꺼졌을 수 있어요"
            tvTrkDbm.text = "-"
            return
        }

        val p = g.signal
        setTrackSignal(p)
        tvTrackWord.text = SignalUi.word(p)
        tvTrackWord.setTextColor(SignalUi.color(p))

        // 추세: 최근 평균값과 몇 번 전 평균값의 차이 (0~100 단계로 환산)
        val oldest = trackHistory.firstOrNull() ?: g.best.smooth
        val delta = SignalUi.pointsFromDbm(g.best.smooth - oldest)
        tvTrackTrend.text = when {
            trackHistory.size < 3 -> "측정 중…"
            delta >= 3.0 -> "▲ 가까워지는 중 (+%.0f)".format(delta)
            delta <= -3.0 -> "▼ 멀어지는 중 (%.0f)".format(delta)
            else -> "■ 거리 비슷함"
        }
        tvTrkDbm.text = "현재 ${g.best.last} dBm · 평균 %.1f dBm".format(g.best.smooth)
    }

    private fun setTrackSignal(p: Int) {
        tvTrackSignal.text = p.toString()
        progressSignal.progress = p
        progressSignal.progressTintList = ColorStateList.valueOf(SignalUi.color(p))
    }

    /** 신호가 강할수록 빨리 삐삐/진동 */
    private val beepLoop = object : Runnable {
        override fun run() {
            val g = trackedGroup()
            var next = 1500L
            if (g != null && System.currentTimeMillis() - g.lastSeen < 10_000) {
                alert.tick()
                val t = g.signal / 100.0
                next = (1500 - t * 1350).toLong() // 1.5초 → 0.15초
            }
            handler.postDelayed(this, next)
        }
    }

    // ---------- Wi-Fi Direct (30초마다) ----------

    private val p2pLoop = object : Runnable {
        override fun run() {
            discoverPeers()
            handler.postDelayed(this, 30_000)
        }
    }

    @SuppressLint("MissingPermission")
    private fun discoverPeers() {
        val m = p2p ?: return
        val ch = channel ?: return
        try {
            m.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    p2pNote = ""
                }
                override fun onFailure(reason: Int) {
                    p2pNote = " (Wi-Fi Direct 검색 실패: $reason)"
                }
            })
        } catch (_: SecurityException) {
        }
    }

    private fun stopPeerDiscovery() {
        val m = p2p ?: return
        val ch = channel ?: return
        try {
            m.stopPeerDiscovery(ch, null)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestPeers() {
        val m = p2p ?: return
        val ch = channel ?: return
        try {
            m.requestPeers(ch) { list ->
                p2pRows = list.deviceList.map { dev ->
                    val name = dev.deviceName ?: ""
                    val match = Signatures.classifyName(name)
                    val level = Level.max(Level.WARN, match?.level ?: Level.WARN)
                    val reasons = listOfNotNull("근처에서 Wi-Fi Direct로 응답한 기기", match?.reason)
                    Row(
                        key = "p2p:${dev.deviceAddress}",
                        level = level,
                        title = name.ifBlank { "(이름 없음)" },
                        subtitle = "신호 세기 정보 없음 · 기기 종류 코드 ${dev.primaryDeviceType ?: "?"}",
                        detail = "주소 ${dev.deviceAddress}\n근거: " + reasons.joinToString(" / "),
                        sort = -2, // 신호 세기를 모르므로 목록 맨 아래
                        typeIcon = WifiKind.DIRECT.icon,
                        typeName = WifiKind.DIRECT.label,
                    )
                }
                render()
            }
        } catch (_: SecurityException) {
        }
    }

    // ---------- 화면 ----------

    /** '몇 초 전' 표시 등을 위해 1초마다 갱신 */
    private val uiLoop = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    private var lastRows: List<Row> = emptyList()

    private fun render() {
        val apRows = groups().map { groupRow(it) }
        // 신호가 강한 순 (안 보이는 것과 Wi-Fi Direct 검색 결과는 아래로)
        val all = (apRows + p2pRows).sortedByDescending { it.sort }
        lastRows = all
        val shown = if (cbOnlySuspicious.isChecked) {
            all.filter { it.level != Level.INFO || it.highlighted }
        } else all
        adapter.submit(shown)
        renderStatus()
        renderTracking()
    }

    private fun renderStatus() {
        val strong = lastRows.count { it.level == Level.STRONG }
        val warn = lastRows.count { it.level == Level.WARN }
        val apCount = lastRows.count { it.key.startsWith("ap:") && !it.stale }
        val head = if (running) "연속 스캔 중" else "정지"
        val speed = if (scanCount > 0) " · 1회 약 %.1f초".format(avgScanMs / 1000) else ""
        tvStatus.text = "$head · 스캔 ${scanCount}회$speed\n" +
            "와이파이 ${apCount}개, Wi-Fi Direct ${p2pRows.size}개 · " +
            (if (strong > 0) "⚠ AI 안경 의심 ${strong}개 · " else "") + "주의 ${warn}개$p2pNote"

        tvHint.text = if (running && throttled) {
            "⚠ 스캔 횟수 제한에 걸렸어요 (2분에 4번). 개발자 옵션 > 'Wi-Fi 스캔 제한'을 끄면 쉬지 않고 스캔합니다."
        } else {
            "스캔이 끝나면 바로 다음 스캔을 시작합니다. 항목을 누르면 그 와이파이만 추적해요."
        }
    }
}
