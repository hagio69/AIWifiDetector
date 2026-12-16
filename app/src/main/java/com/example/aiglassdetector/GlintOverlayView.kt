package com.example.aiglassdetector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** 카메라 미리보기 위에 반사점 후보를 동그라미로 표시 */
class GlintOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var result: GlintResult? = null

    private val strongPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.RED
    }
    private val confirmedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.YELLOW
    }
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x99FFFFFF.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED; textSize = 40f; isFakeBoldText = true
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }

    fun update(r: GlintResult) {
        result = r
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = result ?: return
        if (r.imgW == 0 || r.imgH == 0) return

        // PreviewView 를 FIT_CENTER 로 쓰므로 같은 방식으로 맞춘다
        val scale = min(width / r.imgW.toFloat(), height / r.imgH.toFloat())
        val dw = r.imgW * scale
        val dh = r.imgH * scale
        val ox = (width - dw) / 2f
        val oy = (height - dh) / 2f

        for (g in r.glints) {
            val cx = ox + g.u * dw
            val cy = oy + g.v * dh
            val rad = max(28f, g.radius * dw * 2f)
            val p = when {
                g.strong -> strongPaint
                g.confirmed -> confirmedPaint
                else -> candidatePaint
            }
            canvas.drawCircle(cx, cy, rad, p)
            if (g.strong) canvas.drawText("렌즈?", cx + rad + 8f, cy + 14f, textPaint)
        }
    }
}
