package com.example.aiglassdetector

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 카메라 렌즈 반사 탐지 화면.
 * 영상은 저장·전송하지 않고 실시간 분석만 한다.
 */
class LensDetectActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: GlintOverlayView
    private lateinit var tvStatus: TextView
    private lateinit var tvAlert: TextView
    private lateinit var tvSensLabel: TextView
    private lateinit var cbBlink: CheckBox
    private lateinit var alert: AlertHelper

    private lateinit var analysisExecutor: ExecutorService
    private val handler = Handler(Looper.getMainLooper())
    private var camera: Camera? = null
    private var hasFlash = false
    private var torchOn = true
    private var lastAlertAt = 0L

    private val analyzer = GlintAnalyzer { result -> runOnUiThread { onResult(result) } }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else tvStatus.text = "카메라 권한이 필요합니다."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lens)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        alert = AlertHelper(this)
        analysisExecutor = Executors.newSingleThreadExecutor()

        previewView = findViewById(R.id.previewView)
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        overlay = findViewById(R.id.overlay)
        tvStatus = findViewById(R.id.tvStatus)
        tvAlert = findViewById(R.id.tvAlert)
        tvSensLabel = findViewById(R.id.tvSensLabel)
        cbBlink = findViewById(R.id.cbBlink)

        val seek = findViewById<SeekBar>(R.id.seekSensitivity)
        tvSensLabel.text = "민감도 ${seek.progress}"
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                analyzer.sensitivity = p
                tvSensLabel.text = "민감도 $p"
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        findViewById<CheckBox>(R.id.cbSound).setOnCheckedChangeListener { _, c -> alert.soundEnabled = c }
        cbBlink.setOnCheckedChangeListener { _, checked -> setBlinkMode(checked) }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        if (cbBlink.isChecked) handler.post(blinkLoop)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(blinkLoop)
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        alert.release()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()

            val previewSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val preview = Preview.Builder()
                .setResolutionSelector(previewSelector)
                .build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            val analysisSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                )
                .build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(analysisSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor, analyzer)

            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                setupCamera()
            } catch (e: Exception) {
                tvStatus.text = "카메라를 열 수 없습니다: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupCamera() {
        val cam = camera ?: return
        hasFlash = cam.cameraInfo.hasFlashUnit()

        // 노출을 낮춰야 주변은 어둡고 반사점만 도드라진다
        val exp = cam.cameraInfo.exposureState
        if (exp.isExposureCompensationSupported) {
            cam.cameraControl.setExposureCompensationIndex(exp.exposureCompensationRange.lower / 2)
        }

        if (!hasFlash) {
            cbBlink.isEnabled = false
            tvStatus.text = "플래시가 없는 기기입니다. 다른 손전등으로 비추며 사용하세요."
        }
        torchOn = true
        applyTorch()

        // 앱을 나갔다 오면 카메라가 다시 열리면서 플래시가 꺼진 채로 남는 기기가 있어서,
        // 카메라가 열릴 때마다 현재 플래시 상태를 다시 적용한다
        cam.cameraInfo.cameraState.observe(this) { state ->
            if (state.type == CameraState.Type.OPEN) applyTorch()
        }
    }

    private fun applyTorch() {
        val cam = camera ?: return
        if (!hasFlash) return
        cam.cameraControl.enableTorch(torchOn)
        analyzer.torchOn = torchOn
        analyzer.torchChangedAt = SystemClock.elapsedRealtime()
    }

    private fun setBlinkMode(on: Boolean) {
        analyzer.blinkMode = on
        analyzer.resetRequested = true
        handler.removeCallbacks(blinkLoop)
        if (on) {
            handler.post(blinkLoop)
        } else {
            torchOn = true
            applyTorch()
        }
    }

    /** 0.7초마다 플래시를 켰다 껐다 → 플래시에 반응하는 점만 렌즈로 판정 */
    private val blinkLoop = object : Runnable {
        override fun run() {
            torchOn = !torchOn
            applyTorch()
            handler.postDelayed(this, BLINK_MS)
        }
    }

    private fun onResult(r: GlintResult) {
        overlay.update(r)
        val strong = r.glints.count { it.strong }
        val confirmed = r.glints.count { it.confirmed }
        val mode = if (analyzer.blinkMode) "깜빡임 검증" else "기본"
        tvStatus.text = "[$mode] 후보 ${r.glints.size} · 지속 $confirmed · 의심 $strong  " +
            "(평균 밝기 ${r.meanLuma}, 기준 ${r.threshold})"
        if (r.meanLuma > 170) {
            tvStatus.append("\n화면이 너무 밝아요. 조명을 등지거나 민감도를 낮춰 보세요.")
        }

        tvAlert.visibility = if (strong > 0) View.VISIBLE else View.GONE
        val now = SystemClock.elapsedRealtime()
        if (strong > 0 && now - lastAlertAt > 2000) {
            lastAlertAt = now
            alert.alarm()
        }
    }

    companion object {
        private const val BLINK_MS = 700L
    }
}
