package dev.paperreader.extensions.sample.theme

import dev.paperreader.extensions.api.CommunityTheme
import dev.paperreader.extensions.api.ThemeDecoration
import dev.paperreader.extensions.api.ThemeFontFamily
import dev.paperreader.extensions.api.ThemePalette
import dev.paperreader.extensions.api.ThemeSemanticIcon
import dev.paperreader.extensions.api.requireValidIconPathData

internal const val THEME_ID = "sample.blueprint"

private val PATH_DATA = Regex("android:pathData=\"([^\"]+)\"")

/** Returns the single path of a vector drawable as the bounded ASCII data that the host accepts. */
internal fun iconPathData(vectorXml: String): ByteArray {
    val pathData = PATH_DATA.findAll(vectorXml).single().groupValues[1]
    return pathData.encodeToByteArray().also(::requireValidIconPathData)
}

internal fun blueprintTheme(requestId: String) = CommunityTheme(
    requestId = requestId,
    themeId = THEME_ID,
    displayName = "Blueprint",
    lightPalette = ThemePalette(
        canvas = color(0xFFF4F8FB),
        surface = color(0xFFFFFFFF),
        surfaceMuted = color(0xFFDCEAF4),
        ink = color(0xFF102A43),
        inkMuted = color(0xFF486581),
        border = color(0xFF1F5F8B),
        primary = color(0xFF147DAD),
        onPrimary = color(0xFFFFFFFF),
        primaryContainer = color(0xFFCDEDFC),
        onPrimaryContainer = color(0xFF063A54),
        secondary = color(0xFF7C3AED),
        onSecondary = color(0xFFFFFFFF),
        secondaryContainer = color(0xFFEDE9FE),
        onSecondaryContainer = color(0xFF3B1678),
        success = color(0xFF15803D),
        warning = color(0xFFB45309),
        danger = color(0xFFB91C1C),
        emptyStateAccent = color(0xFF147DAD),
        selection = color(0xFFBAE6FD),
        hardShadow = color(0xFF102A43),
    ),
    darkPalette = ThemePalette(
        canvas = color(0xFF0B1721),
        surface = color(0xFF102636),
        surfaceMuted = color(0xFF183B50),
        ink = color(0xFFF0F9FF),
        inkMuted = color(0xFFB6D2E3),
        border = color(0xFF7DD3FC),
        primary = color(0xFF7DD3FC),
        onPrimary = color(0xFF082433),
        primaryContainer = color(0xFF164E63),
        onPrimaryContainer = color(0xFFCFFAFE),
        secondary = color(0xFFC4B5FD),
        onSecondary = color(0xFF2E1065),
        secondaryContainer = color(0xFF4C1D95),
        onSecondaryContainer = color(0xFFEDE9FE),
        success = color(0xFF86EFAC),
        warning = color(0xFFFCD34D),
        danger = color(0xFFFCA5A5),
        emptyStateAccent = color(0xFF7DD3FC),
        selection = color(0xFF155E75),
        hardShadow = color(0xFF020617),
    ),
    cornerRadiusDp = 6f,
    borderWidthDp = 1f,
    shadowOffsetDp = 0f,
    titleFont = ThemeFontFamily.SYSTEM_SERIF,
    bodyFont = ThemeFontFamily.SYSTEM_SANS,
    labelFont = ThemeFontFamily.SYSTEM_MONOSPACE,
    decoration = ThemeDecoration.NONE,
    iconKeys = ThemeSemanticIcon.entries.toSet(),
)

private fun color(value: Long): Int = value.toInt()
