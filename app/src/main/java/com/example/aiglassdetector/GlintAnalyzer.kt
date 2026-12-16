package com.example.aiglassdetector

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 화면에 표시할 반사점 하나. u, v 는 회전을 반영한 0..1 좌표 */
data class Glint(
    val u: Float,
    val v: Float,
    val radius: Float,      // 회전된 이미지 폭 대비 비율
    val contrast: Int,
    val confirmed: Boolean, // 여러 프레임 연속으로 보임
    val verified: Boolean,  // 플래시를 끄면 사라짐 (= 빛을 되돌려 보내는 렌즈일 가능성 높음)
    val strong: Boolean,    // 경고 대상
)

data class GlintResult(
    val glints: List<Glint>,
    val imgW: Int,
    val imgH: Int,
    val meanLuma: Int,
    val threshold: Int,
)

/**
 * 카메라 렌즈 반사(글린트) 탐지기.
 *
 * 원리: 카메라 렌즈는 비춘 빛을 거의 그대로 되돌려 보내서(재귀반사) 작고 매우 밝은 점으로 찍힌다.
 * 1) 밝기(Y) 채널을 줄여서 본 뒤 임계값보다 밝은 '작은' 덩어리만 고른다
 * 2) 주변보다 확실히 밝은지(대비) 확인한다
 * 3) 여러 프레임 연속으로 보이는 점만 '확정'
 * 4) 깜빡임 모드: 플래시 ON 일 때만 밝고 OFF 일 때 어두워지는 점 = 렌즈 반사로 '검증'
 *    (형광등·창문 같은 광원은 플래시와 상관없이 늘 밝다)
 */
class GlintAnalyzer(private val listener: (GlintResult) -> Unit) : ImageAnalysis.Analyzer {

    @Volatile var sensitivity = 60          // 0..100
    @Volatile var blinkMode = false
    @Volatile var torchOn = true
    @Volatile var torchChangedAt = 0L
    @Volatile var resetRequested = false

    private var sw = 0
    private var sh = 0
    private var luma = IntArray(0)
    private var offLuma = IntArray(0)
    private var offAt = 0L
    private var labels = IntArray(0)
    private var queue = IntArray(0)

    private class Blob(val cx: Float, val cy: Float, val radius: Float, val peak: Int, val contrast: Int)

    private class Track(
        var x: Float, var y: Float, var radius: Float,
        var hits: Int, var misses: Int, var verifiedHits: Int, var contrast: Int,
    )

    private val tracks = ArrayList<Track>()

    override fun analyze(image: ImageProxy) {
        try {
            process(image)
        } finally {
            image.close()
        }
    }

    private fun process(image: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (resetRequested) {
            tracks.clear()
            offAt = 0
            resetRequested = false
        }
        // 플래시를 막 켜고 끈 직후 프레임은 밝기가 섞여 있으니 건너뜀
        if (blinkMode && now - torchChangedAt < SETTLE_MS) return
        val frameTorchOn = torchOn

        // ---- 1. Y 평면 축소 (블록 내 최댓값을 써서 아주 작은 점도 살린다) ----
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixStride = plane.pixelStride
        val w = image.width
        val h = image.height
        val step = max(1, w / TARGET_W)
        val nw = w / step
        val nh = h / step
        val n = nw * nh
        if (nw != sw || nh != sh) {
            sw = nw; sh = nh
            luma = IntArray(n); offLuma = IntArray(n); labels = IntArray(n); queue = IntArray(n)
            offAt = 0
            tracks.clear()
        }

        var sum = 0L
        for (y in 0 until nh) {
            val by = y * step
            for (x in 0 until nw) {
                val bx = x * step
                var m = 0
                for (dy in 0 until step) {
                    val rowBase = (by + dy) * rowStride
                    for (dx in 0 until step) {
                        val v = buf.get(rowBase + (bx + dx) * pixStride).toInt() and 0xFF
                        if (v > m) m = v
                    }
                }
                luma[y * nw + x] = m
                sum += m
            }
        }

        // 깜빡임 모드에서 플래시가 꺼진 프레임은 '비교용'으로 저장만 한다
        if (blinkMode && !frameTorchOn) {
            System.arraycopy(luma, 0, offLuma, 0, n)
            offAt = now
            return
        }

        val mean = (sum / n).toInt()
        val threshold = min(254, max((250 - sensitivity * 0.7).toInt(), mean + 45))

        // ---- 2. 밝은 작은 덩어리 찾기 (연결 요소) ----
        java.util.Arrays.fill(labels, 0)
        val maxArea = max(6, n / 800)
        val blobs = ArrayList<Blob>()
        var label = 0
        for (i in 0 until n) {
            if (labels[i] != 0 || luma[i] < threshold) continue
            label++
            var head = 0
            var tail = 0
            queue[tail++] = i
            labels[i] = label
            var area = 0
            var minX = nw; var maxX = 0; var minY = nh; var maxY = 0
            var peak = 0
            var sx = 0L; var sy = 0L
            while (head < tail) {
                val p = queue[head++]
                val px = p % nw
                val py = p / nw
                area++
                sx += px; sy += py
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
                if (luma[p] > peak) peak = luma[p]
                for (k in 0 until 4) {
                    val nx = px + DX[k]
                    val ny = py + DY[k]
                    if (nx < 0 || ny < 0 || nx >= nw || ny >= nh) continue
                    val q = ny * nw + nx
                    if (labels[q] == 0 && luma[q] >= threshold) {
                        labels[q] = label
                        queue[tail++] = q
                    }
                }
            }

            // 크기·모양 필터: 렌즈 반사는 작고 동그랗다
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            if (area > maxArea || bw > MAX_DIM || bh > MAX_DIM) continue
            if (max(bw, bh).toFloat() / min(bw, bh) > 3f) continue
            if (area.toFloat() / (bw * bh) < 0.3f) continue

            // 대비 필터: 바로 바깥 테두리 평균보다 훨씬 밝아야 함
            val ringMean = ringMean(minX, minY, maxX, maxY, nw, nh)
            val contrast = peak - ringMean
            if (contrast < MIN_CONTRAST) continue

            blobs.add(Blob(sx.toFloat() / area, sy.toFloat() / area, max(bw, bh) / 2f + 1f, peak, contrast))
        }

        // 너무 많으면(밝은 장면) 대비가 큰 것만
        blobs.sortByDescending { it.contrast }
        val top = if (blobs.size > MAX_BLOBS) blobs.subList(0, MAX_BLOBS) else blobs

        // ---- 3. 프레임 간 추적 + 4. 깜빡임 검증 ----
        val offValid = blinkMode && offAt > 0 && now - offAt < 2000
        val matched = BooleanArray(tracks.size)
        for (b in top) {
            val verifiedNow = offValid && b.peak - offMax(b.cx, b.cy, nw, nh) >= BLINK_DIFF
            var best = -1
            var bestD = TRACK_DIST
            for (t in matched.indices) { // 이번 프레임에 새로 생긴 트랙은 제외
                if (matched[t]) continue
                val d = abs(tracks[t].x - b.cx) + abs(tracks[t].y - b.cy)
                if (d < bestD) { bestD = d; best = t }
            }
            if (best >= 0) {
                val t = tracks[best]
                matched[best] = true
                t.x = t.x * 0.5f + b.cx * 0.5f
                t.y = t.y * 0.5f + b.cy * 0.5f
                t.radius = b.radius
                t.contrast = b.contrast
                t.hits++
                t.misses = 0
                if (verifiedNow) t.verifiedHits++
            } else {
                tracks.add(Track(b.cx, b.cy, b.radius, 1, 0, if (verifiedNow) 1 else 0, b.contrast))
            }
        }
        for (t in matched.indices) if (!matched[t]) tracks[t].misses++
        tracks.removeAll { it.misses > MAX_MISSES }

        // ---- 결과 (화면 회전 반영) ----
        val rotation = image.imageInfo.rotationDegrees
        val rotated = rotation == 90 || rotation == 270
        val rotW = if (rotated) sh else sw
        val rotH = if (rotated) sw else sh
        val glints = tracks.filter { it.misses == 0 }.map { t ->
            val u0 = t.x / sw
            val v0 = t.y / sh
            val (u, v) = when (rotation) {
                90 -> Pair(1f - v0, u0)
                180 -> Pair(1f - u0, 1f - v0)
                270 -> Pair(v0, 1f - u0)
                else -> Pair(u0, v0)
            }
            val confirmed = t.hits >= CONFIRM_HITS
            val verified = t.verifiedHits >= 2
            val strong = if (blinkMode) confirmed && verified else confirmed && t.contrast >= STRONG_CONTRAST
            Glint(u, v, t.radius / rotW, t.contrast, confirmed, verified, strong)
        }
        listener(GlintResult(glints, rotW, rotH, mean, threshold))
    }

    private fun ringMean(minX: Int, minY: Int, maxX: Int, maxY: Int, nw: Int, nh: Int): Int {
        val x0 = max(0, minX - RING); val x1 = min(nw - 1, maxX + RING)
        val y0 = max(0, minY - RING); val y1 = min(nh - 1, maxY + RING)
        var s = 0L
        var c = 0
        for (y in y0..y1) {
            for (x in x0..x1) {
                if (x >= minX - 1 && x <= maxX + 1 && y >= minY - 1 && y <= maxY + 1) continue
                s += luma[y * nw + x]
                c++
            }
        }
        return if (c == 0) 255 else (s / c).toInt()
    }

    /** 플래시 OFF 프레임에서 같은 위치 주변의 최대 밝기 (손떨림 감안해 ±2칸) */
    private fun offMax(cx: Float, cy: Float, nw: Int, nh: Int): Int {
        val x0 = max(0, cx.toInt() - 2); val x1 = min(nw - 1, cx.toInt() + 2)
        val y0 = max(0, cy.toInt() - 2); val y1 = min(nh - 1, cy.toInt() + 2)
        var m = 0
        for (y in y0..y1) for (x in x0..x1) m = max(m, offLuma[y * nw + x])
        return m
    }

    companion object {
        private const val TARGET_W = 320      // 분석 해상도(가로)
        private const val MAX_DIM = 14        // 덩어리 최대 크기(축소 픽셀)
        private const val RING = 3            // 주변 밝기 측정 폭
        private const val MIN_CONTRAST = 60
        private const val STRONG_CONTRAST = 90
        private const val MAX_BLOBS = 25
        private const val TRACK_DIST = 8f
        private const val MAX_MISSES = 4
        private const val CONFIRM_HITS = 3
        private const val BLINK_DIFF = 60
        private const val SETTLE_MS = 250L
        private val DX = intArrayOf(1, -1, 0, 0)
        private val DY = intArrayOf(0, 0, 1, -1)
    }
}
