package com.vixion.ui

import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG 2.x contrast for every foreground/background pair the theme ships. Text pairs need 4.5:1, graphics 3:1. */
class ThemeContrastTest {
    private fun lin(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun lum(argb: Int) = 0.2126 * lin(argb shr 16 and 0xFF) + 0.7152 * lin(argb shr 8 and 0xFF) + 0.0722 * lin(argb and 0xFF)

    private fun ratio(a: Int, b: Int): Double {
        val (hi, lo) = lum(a).let { x -> lum(b).let { y -> if (x > y) x to y else y to x } }
        return (hi + 0.05) / (lo + 0.05)
    }

    private class Pair(val name: String, val fg: Int, val bg: Int, val min: Double)

    private val text = 4.5
    private val graphic = 3.0

    private val pairs = with(Palette) {
        listOf(
            // Light scheme
            Pair("light onBackground on background", INK, IVORY, text),
            Pair("light onSurface on surface (cards)", INK, PAPER, text),
            Pair("light muted text on background", MUTED, IVORY, text),
            Pair("light muted text on surface", MUTED, PAPER, text),
            Pair("light onPrimary (button) on navy", PAPER, NAVY, text),
            Pair("light navy text/link on background", NAVY, IVORY, text),
            Pair("light secondary teal-deep text on background", TEAL_DEEP, IVORY, text),
            Pair("light secondary teal-deep text on surface", TEAL_DEEP, PAPER, text),
            Pair("light onSecondaryContainer on teal tint (passed verdict)", TEAL_ON_TINT, TEAL_TINT, text),
            Pair("light error terra-deep text on background", TERRA_DEEP, IVORY, text),
            Pair("light error terra-deep text on surface", TERRA_DEEP, PAPER, text),
            Pair("light onError on terra-deep", PAPER, TERRA_DEEP, text),
            Pair("light onErrorContainer on terra tint (recapture verdict)", TERRA_ON_TINT, TERRA_TINT, text),
            Pair("light onPrimaryContainer on navy tint (insufficient verdict)", NAVY, NAVY_TINT, text),
            Pair("light onSurfaceVariant muted on surfaceVariant (ivory)", MUTED, IVORY, text),
            Pair("light onTertiary ink on teal", INK, TEAL, text),
            Pair("light inverseOnSurface on inverseSurface (camera scrim label)", IVORY, INK, text),
            Pair("light outline (field border) on surface [graphic]", MUTED, PAPER, graphic),
            Pair("light outline (field border) on background [graphic]", MUTED, IVORY, graphic),
            Pair("light teal focus ring on surface [graphic]", TEAL, PAPER, graphic),
            Pair("light teal-deep progress ring on background [graphic]", TEAL_DEEP, IVORY, graphic),
            Pair("light teal ROI box on ink halo [graphic]", TEAL, INK, graphic),
            // Dark scheme
            Pair("dark onBackground on background", D_ON_SURFACE, D_BACKGROUND, text),
            Pair("dark onSurface on surface (cards)", D_ON_SURFACE, D_SURFACE, text),
            Pair("dark muted text on background", D_MUTED, D_BACKGROUND, text),
            Pair("dark muted text on surface", D_MUTED, D_SURFACE, text),
            Pair("dark onPrimary ink on teal button", INK, D_TEAL, text),
            Pair("dark teal text on background", D_TEAL, D_BACKGROUND, text),
            Pair("dark teal text on surface", D_TEAL, D_SURFACE, text),
            Pair("dark onSecondaryContainer on teal container", D_ON_TEAL_CONTAINER, D_TEAL_CONTAINER, text),
            Pair("dark error terra text on background", D_TERRA, D_BACKGROUND, text),
            Pair("dark error terra text on surface", D_TERRA, D_SURFACE, text),
            Pair("dark onErrorContainer on terra container", D_ON_TERRA_CONTAINER, D_TERRA_CONTAINER, text),
            Pair("dark onPrimaryContainer on navy container", D_ON_SURFACE, D_NAVY_CONTAINER, text),
            Pair("dark muted on navy container", D_MUTED, D_NAVY_CONTAINER, text),
            Pair("dark outline on surface [graphic]", D_OUTLINE, D_SURFACE, graphic),
            Pair("dark outline on background [graphic]", D_OUTLINE, D_BACKGROUND, graphic),
            Pair("dark teal focus ring on surface [graphic]", TEAL, D_SURFACE, graphic),
            Pair("dark teal focus ring on background [graphic]", TEAL, D_BACKGROUND, graphic),
        )
    }

    @Test
    fun everyShippedPairMeetsWcagAa() {
        val failures = pairs.filter { ratio(it.fg, it.bg) < it.min }
        println("contrast table:")
        pairs.forEach { println("%-70s %5.2f:1 (needs %.1f)".format(it.name, ratio(it.fg, it.bg), it.min)) }
        assertTrue("Below WCAG AA: " + failures.joinToString { "${it.name} = %.2f".format(ratio(it.fg, it.bg)) }, failures.isEmpty())
    }

    @Test
    fun rawTealAndTerraAreNotUsedForText() {
        // Documents why the *_DEEP derivatives exist: the raw brand colours fail 4.5:1 for small text.
        assertTrue(ratio(Palette.TEAL, Palette.IVORY) < 4.5)
        assertTrue(ratio(Palette.TEAL, Palette.PAPER) < 4.5)
        assertTrue(ratio(Palette.TERRA, Palette.PAPER) < 4.5)
    }
}
