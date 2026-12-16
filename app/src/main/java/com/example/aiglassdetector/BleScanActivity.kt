package com.example.aiglassdetector

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import kotlin.math.pow

/**
 * 블루투스(BLE) 상시 스캔.
 * - 광고 패킷의 제조사 ID / 서비스 UUID / 기기 이름으로 AI 안경 여부 판정
 * - 기기를 누르면 신호 세기(RSSI) 추적 모드
 */
class BleScanActivity : AppCompatActivity() {

    private class Dev(val address: String, val firstSeen: Long) {
        var name: String? = null
        var rssi = -100
        var smooth = -100.0
        var companyIds: Set<Int> = emptySet()
        var services: Set<Int> = emptySet()
        var level = Level.INFO
        var reasons: List<String> = emptyList()
        var lastSeen = 0L
        var count = 0
    }

    private val devices = LinkedHashMap<String, Dev>() // 메인 스레드에서만 접근
    private val alerted = HashSet<String>()
    private val handler = Handler(Looper.getMainLooper())

    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private var wantScanning = false
    private var scanStartedAt = 0L
    private var lastAlertAt = 0L
    private var trackedAddress: String? = null

    private lateinit var alert: AlertHelper
    private lateinit var adapter: RowAdapter
    private lateinit var tvStatus: TextView
    private lateinit var btnScan: Button
    private lateinit var cbOnlySuspicious: CheckBox
    private lateinit var trackPanel: LinearLayout
    private lateinit var tvTrackTitle: TextView
    private lateinit var tvTrackInfo: TextView
    private lateinit var progressSignal: ProgressBar

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.all { it }) startScan()
            else tvStatus.text = "권한이 거부되었습니다. 설정 > 앱 > 권한에서 '근처 기기'와 '위치'를 허용해 주세요."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ble)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        alert = AlertHelper(this)
        tvStatus = findViewById(R.id.tvStatus)
        btnScan = findViewById(R.id.btnScan)
        cbOnlySuspicious = findViewById(R.id.cbOnlySuspicious)
        trackPanel = findViewById(R.id.trackPanel)
        tvTrackTitle = findViewById(R.id.tvTrackTitle)
        tvTrackInfo = findViewById(R.id.tvTrackInfo)
        progressSignal = findViewById(R.id.progressSignal)

        findViewById<CheckBox>(R.id.cbSound).setOnCheckedChangeListener { _, c -> alert.soundEnabled = c }
        cbOnlySuspicious.setOnCheckedChangeListener { _, _ -> render() }
        findViewById<Button>(R.id.btnStopTrack).setOnClickListener { stopTracking() }

        adapter = RowAdapter { row -> startTracking(row.key) }
        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)
        rv.addItemDecoration(DividerItemDecoration(this, DividerItemDecoration.VERTICAL))
        (rv.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false // 값만 바뀔 때 깜빡임 방지
        rv.adapter = adapter

        btnScan.setOnClickListener {
            if (wantScanning) {
                wantScanning = false
                stopScan()
            } else {
                wantScanning = true
                ensurePermissionsThenScan()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        handler.post(refreshLoop)
        if (trackedAddress != null) handler.post(beepLoop)
        if (wantScanning && hasPermissions()) startScan()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        stopScan()
    }

    override fun onDestroy() {
        super.onDestroy()
        alert.release()
    }

    // ---------- 권한 ----------

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasPermissions() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensurePermissionsThenScan() {
        if (hasPermissions()) startScan() else permLauncher.launch(requiredPermissions())
    }

    // ---------- 스캔 ----------

    @SuppressLint("MissingPermission")
    private fun startScan() {
        if (scanning) return
        val btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (btAdapter == null) {
            tvStatus.text = "이 기기는 블루투스를 지원하지 않습니다."
            return
        }
        if (!btAdapter.isEnabled) {
            tvStatus.text = "블루투스가 꺼져 있습니다. 켜고 다시 시작해 주세요."
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            wantScanning = false
            updateButton()
            return
        }
        if (Build.VERSION.SDK_INT <= 30) {
            // Android 8.0~11 은 위치(GPS)가 꺼져 있으면 BLE 스캔 결과가 오지 않는다
            val lm = getSystemService(LocationManager::class.java)
            if (lm != null && !LocationManagerCompat.isLocationEnabled(lm)) {
                tvStatus.text = "Android 11 이하는 위치(GPS)가 켜져 있어야 스캔됩니다."
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                wantScanning = false
                updateButton()
                return
            }
        }
        val s = btAdapter.bluetoothLeScanner ?: run {
            tvStatus.text = "BLE 스캐너를 열 수 없습니다. 블루투스를 껐다 켜 보세요."
            return
        }
        val builder = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setReportDelay(0)
        if (btAdapter.isLeExtendedAdvertisingSupported) {
            // 확장 광고(BLE 5)까지 수신
            builder.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        try {
            s.startScan(null, builder.build(), scanCallback)
            scanner = s
            scanning = true
            scanStartedAt = System.currentTimeMillis()
        } catch (e: SecurityException) {
            tvStatus.text = "권한 문제로 스캔을 시작하지 못했습니다."
        }
        updateButton()
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (scanning) {
            try {
                scanner?.stopScan(scanCallback)
            } catch (_: Exception) {
            }
        }
        scanning = false
        updateButton()
    }

    private fun updateButton() {
        btnScan.text = if (wantScanning) "스캔 중지" else "스캔 시작"
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            runOnUiThread { handleResult(result) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            runOnUiThread { results.forEach { handleResult(it) } }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnUiThread {
                scanning = false
                wantScanning = false // 버튼이 '스캔 중지'로 남아 있지 않게
                updateButton()
                tvStatus.text = "스캔 실패 (코드 $errorCode). 블루투스를 껐다 켠 뒤 다시 시도해 주세요."
            }
        }
    }

    private fun handleResult(result: ScanResult) {
        val now = System.currentTimeMillis()
        val addr = result.device.address
        val d = devices.getOrPut(addr) { Dev(addr, now) }

        d.rssi = result.rssi
        d.smooth = if (d.count == 0) result.rssi.toDouble() else d.smooth * 0.7 + result.rssi * 0.3
        d.lastSeen = now
        d.count++

        result.scanRecord?.let { rec ->
            rec.deviceName?.let { if (it.isNotBlank()) d.name = it }

            rec.manufacturerSpecificData?.let { msd ->
                val ids = HashSet(d.companyIds)
                for (i in 0 until msd.size()) ids.add(msd.keyAt(i))
                d.companyIds = ids
            }

            val svc = HashSet(d.services)
            rec.serviceUuids?.forEach { p -> Signatures.short16(p.uuid)?.let { svc.add(it) } }
            rec.serviceData?.keys?.forEach { p -> Signatures.short16(p.uuid)?.let { svc.add(it) } }
            d.services = svc
        }

        classify(d)

        if (d.level == Level.STRONG && alerted.add(addr) && now - lastAlertAt > 3000) {
            lastAlertAt = now
            alert.alarm()
        }
    }

    private fun classify(d: Dev) {
        val matches = mutableListOf<Match>()
        d.companyIds.forEach { id ->
            Signatures.companyIds[id]?.let { v ->
                matches.add(Match(v.level, "제조사 ID ${Signatures.hex(id)} = ${v.name} (${v.note})"))
            }
        }
        d.services.forEach { s ->
            Signatures.serviceUuids[s]?.let { v ->
                matches.add(Match(v.level, "서비스 UUID ${Signatures.hex(s)} = ${v.note}"))
            }
        }
        Signatures.classifyName(d.name)?.let { matches.add(it) }

        d.level = matches.maxByOrNull { it.level.rank }?.level ?: Level.INFO
        d.reasons = matches.map { it.reason }
    }

    // ---------- 화면 갱신 ----------

    private val refreshLoop = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()

            // 2분 넘게 안 보인 기기는 목록에서 제거 (추적 중인 기기는 유지)
            devices.values.removeAll { now - it.lastSeen > 120_000 && it.address != trackedAddress }

            // Android는 30분 넘게 돌린 스캔을 약하게 만들므로 10분마다 재시작
            if (scanning && now - scanStartedAt > 10 * 60_000) {
                stopScan()
                startScan()
            }

            render()
            handler.postDelayed(this, 500)
        }
    }

    private fun render() {
        val now = System.currentTimeMillis()
        val all = devices.values.toList()
        val strong = all.count { it.level == Level.STRONG && now - it.lastSeen < 30_000 }
        val warn = all.count { it.level == Level.WARN && now - it.lastSeen < 30_000 }

        tvStatus.text = when {
            !wantScanning -> "스캔 대기 중 · 기기 ${all.size}개 기록됨"
            strong > 0 -> "⚠ AI 안경 의심 ${strong}개 · 전자기기 ${warn}개 · 전체 ${all.size}개"
            else -> "스캔 중… 전자기기 ${warn}개 · 전체 ${all.size}개"
        }

        val rows = all
            .filter { !cbOnlySuspicious.isChecked || it.level != Level.INFO }
            .sortedWith(compareByDescending<Dev> { it.level.rank }.thenByDescending { it.smooth })
            .map { toRow(it, now) }
        adapter.submit(rows)

        renderTracking(now)
    }

    private fun toRow(d: Dev, now: Long): Row {
        val ago = (now - d.lastSeen) / 1000
        val companies = if (d.companyIds.isEmpty()) "없음"
        else d.companyIds.joinToString { Signatures.companyLabel(it) }
        val detail = buildString {
            append("주소 ${d.address} · 제조사 ID: $companies")
            if (d.reasons.isNotEmpty()) append("\n근거: ").append(d.reasons.joinToString(" / "))
        }
        return Row(
            key = d.address,
            level = d.level,
            title = d.name ?: "(이름 없음)",
            subtitle = "${d.rssi} dBm · 약 ${fmtDist(d.smooth)} · ${d.count}회 수신 · ${ago}초 전",
            detail = detail,
            stale = ago > 10,
            highlighted = d.address == trackedAddress,
        )
    }

    // ---------- 추적 모드 ----------

    private fun startTracking(address: String) {
        trackedAddress = address
        trackPanel.visibility = View.VISIBLE
        handler.removeCallbacks(beepLoop)
        handler.post(beepLoop)
        render()
    }

    private fun stopTracking() {
        trackedAddress = null
        trackPanel.visibility = View.GONE
        handler.removeCallbacks(beepLoop)
        render()
    }

    private fun renderTracking(now: Long) {
        val d = trackedAddress?.let { devices[it] } ?: return
        val lost = now - d.lastSeen > 5000
        tvTrackTitle.text = "추적 중: ${d.name ?: d.address}"
        // -100 dBm → 0, -40 dBm → 60
        progressSignal.progress = if (lost) 0 else (d.smooth + 100).toInt().coerceIn(0, 60)
        tvTrackInfo.text = if (lost) {
            "신호 끊김 (${(now - d.lastSeen) / 1000}초). 기기가 꺼졌거나 주소가 바뀌었을 수 있어요."
        } else {
            "신호 ${"%.0f".format(d.smooth)} dBm · 약 ${fmtDist(d.smooth)} (벽·사람에 따라 오차 큼)"
        }
    }

    /** 신호가 강할수록 빨리 삐삐/진동 (금속 탐지기처럼) */
    private val beepLoop = object : Runnable {
        override fun run() {
            val d = trackedAddress?.let { devices[it] }
            var next = 1500L
            if (d != null && System.currentTimeMillis() - d.lastSeen < 5000) {
                alert.tick()
                val t = ((d.smooth + 100) / 60.0).coerceIn(0.0, 1.0) // 0..1
                next = (1500 - t * 1350).toLong()                      // 1.5초 → 0.15초
            }
            handler.postDelayed(this, next)
        }
    }

    /** 경로 손실 모델로 거리 추정 (1m 기준 -59 dBm, 실내 계수 2.5). 참고용. */
    private fun fmtDist(rssi: Double): String {
        val m = 10.0.pow((-59.0 - rssi) / 25.0)
        return if (m < 1) String.format(Locale.US, "%.1fm", m) else String.format(Locale.US, "%.0fm", m)
    }
}
