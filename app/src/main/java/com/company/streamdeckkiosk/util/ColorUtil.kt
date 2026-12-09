package com.company.streamdeckkiosk.util

import android.graphics.Color

/** 버튼 배경색 팔레트와 색 계산. */
object ColorUtil {

    data class PaletteColor(val name: String, val value: String)

    /** 관리자 화면에서 고를 수 있는 기본 색. */
    val PALETTE: List<PaletteColor> = listOf(
        PaletteColor("슬레이트", "#FF2B3245"),
        PaletteColor("네이비", "#FF1F3A93"),
        PaletteColor("블루", "#FF1E6FD9"),
        PaletteColor("스카이", "#FF0F9BD7"),
        PaletteColor("틸", "#FF0F8B8D"),
        PaletteColor("그린", "#FF1F8A4C"),
        PaletteColor("올리브", "#FF6B7A1E"),
        PaletteColor("옐로", "#FFB8860B"),
        PaletteColor("오렌지", "#FFC45A14"),
        PaletteColor("레드", "#FFB3261E"),
        PaletteColor("핑크", "#FFA32E6B"),
        PaletteColor("퍼플", "#FF6B3FA0"),
        PaletteColor("그레이", "#FF3C4152"),
        PaletteColor("차콜", "#FF1A1E28"),
    )

    fun parse(value: String, fallback: Int): Int = try {
        if (value.isBlank()) fallback else Color.parseColor(value)
    } catch (e: IllegalArgumentException) {
        fallback
    }

    /** 배경색 위에서 잘 읽히는 글자색(흰색/검정)을 고른다. */
    fun contrastTextColor(background: Int): Int {
        val luminance = (0.299 * Color.red(background) +
            0.587 * Color.green(background) +
            0.114 * Color.blue(background)) / 255.0
        return if (luminance > 0.62) Color.BLACK else Color.WHITE
    }
}
