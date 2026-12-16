package com.example.aiglassdetector

import java.util.Locale

/** 와이파이 신호의 종류 */
enum class WifiKind(val icon: String, val label: String) {
    ROUTER("📶", "공유기"),
    HOTSPOT("📱", "핫스팟"),
    DIRECT("🔗", "Wi-Fi Direct"),
    UNKNOWN("❓", "알 수 없음"),
}

/**
 * 종류 추정 결과.
 * sure = false 이면 화면에 '❓ 핫스팟?' 처럼 물음표를 붙여 보여 준다.
 */
data class KindGuess(val kind: WifiKind, val sure: Boolean, val reasons: List<String>) {
    val icon: String get() = if (sure) kind.icon else "❓"
    val name: String get() = if (sure || kind == WifiKind.UNKNOWN) kind.label else "${kind.label}?"
}

/**
 * 와이파이 신호에는 '나는 핫스팟이다' 같은 공식 표시가 없어서
 * 이름·MAC 주소·주파수 묶음 같은 단서에 점수를 매겨 추정한다.
 */
object WifiClassifier {

    private val hotspotNames = listOf(
        "iphone", "ipad", "galaxy", "androidap", "androidshare", "android_", "pixel",
        "redmi", "xiaomi", "poco", "oppo", "vivo", "oneplus", "nothing phone",
        "hotspot", "핫스팟", "phone"
    )

    private val routerNames = listOf(
        "iptime", "kt_", "olleh", "giga", "sk_wifi", "skbroadband", "u+net", "lgu+",
        "tp-link", "tplink", "asus", "netgear", "linksys", "eduroam", "guest", "_5g", "-5g"
    )

    /**
     * @param ssid    와이파이 이름 (숨김이면 빈 문자열)
     * @param bssids  같은 이름으로 보인 공유기 주소들
     * @param bands   보인 주파수 대역 (2 = 2.4GHz, 5, 6)
     */
    fun guess(ssid: String, bssids: Collection<String>, bands: Set<Int>): KindGuess {
        val lower = ssid.lowercase(Locale.ROOT)
        if (lower.startsWith("direct-")) {
            return KindGuess(WifiKind.DIRECT, true, listOf("이름이 'DIRECT-'로 시작 (Wi-Fi Direct 규칙)"))
        }

        var hotspot = 0
        var router = 0
        val reasons = mutableListOf<String>()

        hotspotNames.firstOrNull { lower.contains(it) }?.let {
            hotspot += 2; reasons.add("휴대폰 기본 이름('$it')")
        }
        routerNames.firstOrNull { lower.contains(it) }?.let {
            router += 2; reasons.add("공유기·통신사 이름('$it')")
        }

        val randomCount = bssids.count { isLocallyAdministered(it) }
        when {
            bssids.isEmpty() -> Unit
            randomCount == bssids.size -> { hotspot += 1; reasons.add("임의 생성 MAC") }
            randomCount == 0 -> { router += 1; reasons.add("제조사 고정 MAC") }
        }

        if (bands.size >= 2 || bssids.size >= 2) {
            router += 1
            reasons.add(if (bands.size >= 2) "여러 대역 동시 송출" else "같은 이름 공유기 ${bssids.size}대")
        }

        return when {
            hotspot == router -> KindGuess(WifiKind.UNKNOWN, false, reasons)
            hotspot > router -> KindGuess(WifiKind.HOTSPOT, hotspot >= 2 && router == 0, reasons)
            else -> KindGuess(WifiKind.ROUTER, router >= 2 && hotspot == 0, reasons)
        }
    }

    /** MAC 첫 바이트의 두 번째 비트 = 임의(로컬) 주소 */
    fun isLocallyAdministered(mac: String): Boolean {
        val first = mac.split(":").firstOrNull()?.toIntOrNull(16) ?: return false
        return first and 0x02 != 0
    }

    /** 주파수(MHz) → 대역 숫자 (2, 5, 6) */
    fun band(freq: Int): Int = when {
        freq < 3000 -> 2
        freq < 5925 -> 5
        else -> 6
    }

    fun bandAndChannel(freq: Int): String = when {
        freq == 2484 -> "2.4GHz ch14"
        freq < 3000 -> "2.4GHz ch${(freq - 2407) / 5}"
        freq < 5925 -> "5GHz ch${(freq - 5000) / 5}"
        else -> "6GHz ch${(freq - 5950) / 5}"
    }
}
