package app.metanotes.ui.tasks

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * What a list's colour becomes on screen. The colours come from Nextcloud and can be anything (very pale, black, or
 * none), so they are only mixed into the surface behind a text, and a stripe is made visible when it isn't.
 * Colours are 0xAARRGGBB. Pure, so tested on the PC.
 */
object ListTint {
    /** "#RRGGBB" or "#RRGGBBAA" as Nextcloud writes it; null when there is none. */
    fun parse(color: String?): Int? {
        val hex = color?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6 && hex.length != 8) return null
        return hex.take(6).toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
    }

    /** [part] (0 to 1) of [color] over [surface]. */
    fun mix(color: Int, surface: Int, part: Float): Int {
        fun ch(shift: Int): Int {
            val a = (color shr shift) and 0xFF
            val b = (surface shr shift) and 0xFF
            return (b + (a - b) * part).roundToInt().coerceIn(0, 255) shl shift
        }
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }

    private fun luminance(c: Int): Double {
        fun lin(shift: Int): Double {
            val v = ((c shr shift) and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(16) + 0.7152 * lin(8) + 0.0722 * lin(0)
    }

    /** The contrast between two colours, 1 (none) to 21 (black on white). */
    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    /** The colour of a stripe on [surface]: the list's own, made darker or lighter only as far as needed to be seen (3:1). */
    fun stripe(color: Int, surface: Int): Int {
        val to = if (luminance(surface) > 0.18) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        for (step in 0..20) {
            val c = mix(to, color, step / 20f)
            if (contrast(c, surface) >= 3.0) return c
        }
        return to
    }
}
