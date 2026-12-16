package com.example.aiglassdetector

import java.util.Locale
import java.util.UUID

/** 탐지 등급. rank 가 클수록 의심도가 높다. */
enum class Level(val label: String, val rank: Int, val color: Int) {
    STRONG("AI 안경 의심", 3, 0xFFD32F2F.toInt()),
    WARN("전자기기 주의", 2, 0xFFF57C00.toInt()),
    INFO("기타 신호", 1, 0xFF757575.toInt());

    companion object {
        fun max(a: Level, b: Level): Level = if (a.rank >= b.rank) a else b
    }
}

data class Match(val level: Level, val reason: String)

/**
 * AI 안경을 알아보는 단서 모음.
 * 새 기기의 제조사 ID를 알게 되면 여기만 고치면 된다.
 */
object Signatures {

    data class Vendor(val name: String, val level: Level, val note: String)

    /**
     * 블루투스 SIG가 회사마다 정해 준 제조사 ID (BLE 광고 패킷의 Manufacturer Specific Data 앞 2바이트).
     * MAC 주소와 달리 바뀌지 않아서 탐지 단서로 쓴다.
     */
    val companyIds: Map<Int, Vendor> = mapOf(
        0x0D53 to Vendor("Luxottica", Level.STRONG, "Ray-Ban Meta / Oakley Meta"),
        0x01AB to Vendor("Meta Platforms", Level.STRONG, "Meta 웨어러블·Quest"),
        0x058E to Vendor("Meta Platforms Technologies", Level.STRONG, "Meta 웨어러블"),
        0x03C2 to Vendor("Snap", Level.STRONG, "Snap Spectacles"),
        // 시험장에서는 휴대폰·워치도 반입 금지라 '주의'로 표시
        0x004C to Vendor("Apple", Level.WARN, "아이폰·애플워치·에어팟 등"),
        0x0075 to Vendor("Samsung", Level.WARN, "갤럭시 폰·워치·버즈 등"),
        0x0006 to Vendor("Microsoft", Level.WARN, "윈도우 기기 등"),
    )

    /** 16비트 서비스 UUID */
    val serviceUuids: Map<Int, Vendor> = mapOf(
        0xFD5F to Vendor("Meta (Oculus)", Level.STRONG, "Meta 웨어러블 서비스"),
    )

    private val glassesKeywords = listOf(
        "ray-ban", "rayban", "ray ban", "meta", "oakley", "spectacles", "glasses",
        "xreal", "nreal", "rayneo", "rokid", "vuzix", "even g"
    )

    private val gadgetKeywords = listOf(
        "iphone", "ipad", "galaxy", "watch", "buds", "airpods", "band",
        "phone", "hotspot", "핫스팟", "androidap"
    )

    /** 기기 이름(또는 와이파이 이름)으로 판정 */
    fun classifyName(name: String?): Match? {
        if (name.isNullOrBlank()) return null
        val n = name.lowercase(Locale.ROOT)
        glassesKeywords.firstOrNull { n.contains(it) }?.let {
            return Match(Level.STRONG, "이름에 '$it' 포함")
        }
        gadgetKeywords.firstOrNull { n.contains(it) }?.let {
            return Match(Level.WARN, "이름에 '$it' 포함")
        }
        return null
    }

    fun hex(id: Int): String = String.format(Locale.US, "0x%04X", id)

    fun companyLabel(id: Int): String = companyIds[id]?.let { "${hex(id)}(${it.name})" } ?: hex(id)

    /** 128비트 UUID 중 블루투스 기본형이면 16비트 값으로 줄인다. */
    fun short16(uuid: UUID): Int? {
        val s = uuid.toString().lowercase(Locale.ROOT)
        return if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) {
            s.substring(4, 8).toInt(16)
        } else null
    }
}
