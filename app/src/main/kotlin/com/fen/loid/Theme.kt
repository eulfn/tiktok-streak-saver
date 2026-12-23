package com.fen.loid

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Colours by the clock. The sky blends minute by minute; the interface has one main colour that changes four times a day.
 * Only the flame is orange, so the thing to look at is always clear.
 */
class Palette(
    val dark: Boolean,
    val sky: IntArray, val dunes: IntArray, val clock: Int, val title: Int,
    val stars: Float, val isSun: Boolean, val orbit: Float, val sun: Int,
    val ground: Int, val card: Int, val line: Int, val ink: Int, val muted: Int,
    val main: Int, val onMain: Int, val soft: Int, val onSoft: Int, val cloud: Int,
) {
    val error get() = if (dark) 0xFFFF9C9C.toInt() else 0xFFB8243A.toInt()

    companion object {
        const val FLAME = 0xFFFF7A2E.toInt()

        private class Time(val sky: String, val dunes: String, val ui: String)
        // Each: sky top, middle, bottom | two hills | ground, card, line, ink, muted, main, on main, soft, on soft, cloud
        private val DAYLIGHT = listOf(
            Time("0A1738 1C3A78 6485BC", "6E8FC4 AFC5E6", "F5F8FE E9EFF9 DBE4F4 14203A 55627F 2B4FA8 FFFFFF D3E0F8 27479A 2EFFFFFF"),
            Time("8DB9E8 F3C5C0 FFE2B5", "EBAF9B F6D3B8", "FFF8F3 F9ECE4 F3DFD4 2B1B1F 75595C B5345A FFFFFF FADADF A32A4F D9FFFFFF"),
            Time("3A9DF2 95D2FA E2F3FB", "F0C482 F8DFB2", "FFFFFF F0F4F9 E1E8F0 1E2530 5D6570 1560CF FFFFFF D2E5FC 1155B8 F2FFFFFF"),
            Time("4A458F D9607C FFBE73", "C56F7C EDB39B", "FFF8F4 F8EBE5 F2DCD5 2B1826 74566A 8D2F6E FFFFFF F3D6E6 7F2862 73FFFFFF"),
        )
        private val DARK = listOf(
            Time("070F26 152C5E 3F5F95", "1B356A 13264E", "0B1322 18233A 26344F EEF3FC A4B3D0 A9C4FF 0A1B40 24396B D5E1FF 1FFFFFFF"),
            Time("3E5A8C B0748A E8A57C", "5C3A4C 39262F", "191316 2A2126 3B2F36 FBF1EE C7AFB1 FFA3B5 42091B 552A38 FFD6DD 40FFFFFF"),
            Time("17568F 3B82B5 8FB9C9", "2B4A5E 1B303E", "0F161D 1D2731 2B3844 EFF4F8 A3B1BE 82BBFF 04213F 1C4068 D0E6FF 59FFFFFF"),
            Time("2A2760 A0406A E88A55", "5A2C52 371E38", "18111D 2A2031 3C2E45 F9EFF6 C3AEC4 F3A6CF 420C2B 4D2745 FBD6E9 33FFFFFF"),
        )
        private const val NIGHT = 0; private const val DAWN = 1; private const val DAY = 2; private const val DUSK = 3
        private val KEYS = listOf(0f to NIGHT, 4.8f to NIGHT, 6.5f to DAWN, 9f to DAY, 16f to DAY, 18.2f to DUSK, 20.3f to NIGHT, 24f to NIGHT)

        fun part(h: Float) = when { h < 5.4f || h >= 19.4f -> NIGHT; h < 8f -> DAWN; h < 16.9f -> DAY; else -> DUSK }

        private fun colors(s: String) = s.split(' ').map { (if (it.length == 8) it.toLong(16) else it.toLong(16) or 0xFF000000).toInt() }

        fun mix(a: Int, b: Int, k: Float): Int {
            fun c(shift: Int): Int { val x = a ushr shift and 255; val y = b ushr shift and 255; return (x + (y - x) * k + .5f).toInt() shl shift }
            return c(24) or c(16) or c(8) or c(0)
        }
        fun alpha(color: Int, a: Float) = color and 0xFFFFFF or ((color ushr 24) * a + .5f).toInt().coerceIn(0, 255).shl(24)

        fun light(c: Int): Double {
            fun f(v: Int) = (v / 255.0).let { if (it <= .03928) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
            return .2126 * f(c shr 16 and 255) + .7152 * f(c shr 8 and 255) + .0722 * f(c and 255)
        }
        fun contrast(a: Int, b: Int): Double { val x = light(a) + .05; val y = light(b) + .05; return if (x > y) x / y else y / x }
        private const val INK = 0xFF060A14.toInt()
        /** Dark or white text, whichever reads better there. */
        fun on(back: Int) = if (contrast(back, -1) > contrast(back, INK)) -1 else INK

        fun at(h: Float, dark: Boolean): Palette {
            val times = if (dark) DARK else DAYLIGHT
            val i = KEYS.indexOfFirst { h <= it.first }.coerceAtLeast(1)
            val (from, a) = KEYS[i - 1]; val (to, b) = KEYS[i]
            val k = (h - from) / (to - from)
            fun blend(part: (Time) -> String) = colors(part(times[a])).zip(colors(part(times[b]))) { x, y -> mix(x, y, k) }.toIntArray()
            val sky = blend { it.sky }
            val u = colors(times[part(h)].ui)
            val isSun = h in 5.6f..19f
            return Palette(
                dark, sky, blend { it.dunes }, on(mix(sky[0], sky[1], .12f)), on(mix(sky[0], sky[1], .75f)),
                stars = when { h < 4.8f || h > 20.3f -> 1f; h < 6.5f -> (6.5f - h) / 1.7f; h > 18.2f -> (h - 18.2f) / 2.1f; else -> 0f },
                isSun = isSun, orbit = if (isSun) (h - 5.6f) / 13.4f else (h + 24 - 19) % 24 / 10.6f, sun = if (isSun) 0xFFFFD45A.toInt() else 0xFFF4EBD0.toInt(),
                ground = u[0], card = u[1], line = u[2], ink = u[3], muted = u[4], main = u[5], onMain = u[6], soft = u[7], onSoft = u[8], cloud = u[9],
            )
        }

        /** Height of the sun or moon on its way across, 0 at the horizon and 1 at the top. */
        fun height(orbit: Float) = sin(PI * min(1f, orbit)).toFloat()

        /** One calm colour per friend, always the same one. Background and text. */
        private val PEOPLE = listOf("FFC9BA 6B200C", "FFDC93 573A00", "BDE4C6 124823", "B9DBF8 0D3E68", "D6CCF5 3A2076", "F8C6DB 6A1340").map(::colors)
        fun person(key: String) = PEOPLE[Math.floorMod(key.hashCode(), PEOPLE.size)]
    }
}

