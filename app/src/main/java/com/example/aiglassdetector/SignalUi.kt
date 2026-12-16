package com.example.aiglassdetector

import kotlin.math.roundToInt

/**
 * 신호 세기(dBm)를 0~100 단계로 바꿔 보여 주는 도우미.
 * -100 dBm → 0, -30 dBm → 100 (그 사이는 직선으로 나눔)
 */
object SignalUi {

    private const val MIN_DBM = -100.0
    private const val MAX_DBM = -30.0

    fun percent(dbm: Double): Int =
        ((dbm - MIN_DBM) / (MAX_DBM - MIN_DBM) * 100).roundToInt().coerceIn(0, 100)

    fun percent(dbm: Int): Int = percent(dbm.toDouble())

    /** dBm 차이를 0~100 단계 차이로 바꿈 (추세 표시용) */
    fun pointsFromDbm(deltaDbm: Double): Double = deltaDbm * 100.0 / (MAX_DBM - MIN_DBM)

    fun word(p: Int): String = when {
        p >= 85 -> "바로 옆!"
        p >= 65 -> "매우 가까움"
        p >= 50 -> "가까움"
        p >= 35 -> "보통"
        p >= 20 -> "멂"
        else -> "아주 멂"
    }

    fun color(p: Int): Int = when {
        p >= 65 -> 0xFF2E7D32.toInt() // 초록
        p >= 35 -> 0xFFF9A825.toInt() // 노랑
        else -> 0xFFC62828.toInt()    // 빨강
    }
}
