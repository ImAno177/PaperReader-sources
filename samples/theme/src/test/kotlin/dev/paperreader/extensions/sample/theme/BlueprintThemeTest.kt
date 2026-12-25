package dev.paperreader.extensions.sample.theme

import dev.paperreader.extensions.api.ThemePalette
import dev.paperreader.extensions.api.ThemeSemanticIcon
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BlueprintThemeTest {
    @Test
    fun assetsMatchHostSemanticIcons() {
        val assets = requireNotNull(File("src/main/assets/icons").listFiles()).associateBy(File::getName)

        assertEquals(
            ThemeSemanticIcon.entries.map { "ic_tabler_${it.wireValue}.xml" }.toSet(),
            assets.keys,
        )
        assets.values.forEach { asset -> assertTrue(asset.name, iconPathData(asset.readText()).isNotEmpty()) }
    }

    @Test
    fun rejectsIconsWithoutExactlyOneValidPath() {
        val path = """<path android:pathData="M0 0Z" />"""

        assertThrows(NoSuchElementException::class.java) { iconPathData("<vector />") }
        assertThrows(IllegalArgumentException::class.java) { iconPathData(path + path) }
        assertThrows(IllegalArgumentException::class.java) { iconPathData(path.replace("M0", "@")) }
    }

    @Test
    fun textColorsKeepReadableContrast() {
        val theme = blueprintTheme("contrast")

        mapOf("light" to theme.lightPalette, "dark" to theme.darkPalette).forEach { (mode, palette) ->
            palette.textPairs().forEach { (name, colors) ->
                val ratio = contrast(colors.first, colors.second)
                assertTrue("$mode $name contrast is $ratio", ratio >= 4.5)
            }
        }
    }

    private fun ThemePalette.textPairs(): Map<String, Pair<Int, Int>> = mapOf(
        "ink on canvas" to (ink to canvas),
        "ink on surface" to (ink to surface),
        "ink on muted surface" to (ink to surfaceMuted),
        "ink on selection" to (ink to selection),
        "muted ink on canvas" to (inkMuted to canvas),
        "muted ink on surface" to (inkMuted to surface),
        "muted ink on muted surface" to (inkMuted to surfaceMuted),
        "primary" to (onPrimary to primary),
        "primary container" to (onPrimaryContainer to primaryContainer),
        "secondary" to (onSecondary to secondary),
        "secondary container" to (onSecondaryContainer to secondaryContainer),
    )

    private fun contrast(first: Int, second: Int): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color ushr shift and 0xff) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
