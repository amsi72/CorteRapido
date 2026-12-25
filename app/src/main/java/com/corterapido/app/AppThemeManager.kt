package com.corterapido.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import androidx.annotation.StringRes

enum class AppThemePalette(
    val id: String,
    @StringRes val labelRes: Int,
    val bgHex: String,
    val barHex: String,
    val cardHex: String,
    val cardAltHex: String,
    val chipHex: String,
    val chipActiveHex: String,
    val borderHex: String,
    val borderAccentHex: String,
    val primaryHex: String,
    val primaryDarkHex: String,
    val accentHex: String,
    val accentLightHex: String,
    val accentStrongHex: String,
    val bannerBgHex: String,
    val overlayCardHex: String,
    val promptCardHex: String
) {
    BLUE_DARK(
        id = "blue_dark",
        labelRes = R.string.theme_blue_dark,
        bgHex = "#0F1722",
        barHex = "#141E2B",
        cardHex = "#182332",
        cardAltHex = "#1A2636",
        chipHex = "#1C2D42",
        chipActiveHex = "#1E3A5F",
        borderHex = "#2B4162",
        borderAccentHex = "#2B4C7E",
        primaryHex = "#1E88E5",
        primaryDarkHex = "#1565C0",
        accentHex = "#64B5F6",
        accentLightHex = "#90CAF9",
        accentStrongHex = "#42A5F5",
        bannerBgHex = "#163254",
        overlayCardHex = "#EE141E2B",
        promptCardHex = "#F5141E2B"
    ),
    AMOLED(
        id = "amoled",
        labelRes = R.string.theme_amoled,
        bgHex = "#000000",
        barHex = "#08080A",
        cardHex = "#0E0E12",
        cardAltHex = "#131318",
        chipHex = "#17171E",
        chipActiveHex = "#1D2A3A",
        borderHex = "#262630",
        borderAccentHex = "#2F3D52",
        primaryHex = "#1E88E5",
        primaryDarkHex = "#1565C0",
        accentHex = "#64B5F6",
        accentLightHex = "#90CAF9",
        accentStrongHex = "#42A5F5",
        bannerBgHex = "#102136",
        overlayCardHex = "#F008080A",
        promptCardHex = "#F708080A"
    ),
    GRAPHITE(
        id = "graphite",
        labelRes = R.string.theme_graphite,
        bgHex = "#141619",
        barHex = "#1B1E23",
        cardHex = "#21252B",
        cardAltHex = "#262B32",
        chipHex = "#2B313A",
        chipActiveHex = "#37414E",
        borderHex = "#39414C",
        borderAccentHex = "#4C5868",
        primaryHex = "#546E7A",
        primaryDarkHex = "#455A64",
        accentHex = "#90A4AE",
        accentLightHex = "#B0BEC5",
        accentStrongHex = "#78909C",
        bannerBgHex = "#263238",
        overlayCardHex = "#EE1B1E23",
        promptCardHex = "#F51B1E23"
    ),
    EMERALD(
        id = "emerald",
        labelRes = R.string.theme_emerald,
        bgHex = "#0B1612",
        barHex = "#10201A",
        cardHex = "#152922",
        cardAltHex = "#193028",
        chipHex = "#1C382E",
        chipActiveHex = "#1F4B3B",
        borderHex = "#275243",
        borderAccentHex = "#2E6652",
        primaryHex = "#10B981",
        primaryDarkHex = "#059669",
        accentHex = "#34D399",
        accentLightHex = "#6EE7B7",
        accentStrongHex = "#10B981",
        bannerBgHex = "#113B2E",
        overlayCardHex = "#EE10201A",
        promptCardHex = "#F510201A"
    ),
    PURPLE(
        id = "purple",
        labelRes = R.string.theme_purple,
        bgHex = "#130E21",
        barHex = "#1A132D",
        cardHex = "#211938",
        cardAltHex = "#261D40",
        chipHex = "#2C224A",
        chipActiveHex = "#3B2B63",
        borderHex = "#3F3166",
        borderAccentHex = "#544085",
        primaryHex = "#7C3AED",
        primaryDarkHex = "#6D28D9",
        accentHex = "#A78BFA",
        accentLightHex = "#C4B5FD",
        accentStrongHex = "#8B5CF6",
        bannerBgHex = "#2D1E52",
        overlayCardHex = "#EE1A132D",
        promptCardHex = "#F51A132D"
    ),
    AMBER(
        id = "amber",
        labelRes = R.string.theme_amber,
        bgHex = "#19130B",
        barHex = "#221A10",
        cardHex = "#2A2014",
        cardAltHex = "#312517",
        chipHex = "#392B1A",
        chipActiveHex = "#4E3A20",
        borderHex = "#543E24",
        borderAccentHex = "#6E512D",
        primaryHex = "#D97706",
        primaryDarkHex = "#B45309",
        accentHex = "#F59E0B",
        accentLightHex = "#FCD34D",
        accentStrongHex = "#F59E0B",
        bannerBgHex = "#422C11",
        overlayCardHex = "#EE221A10",
        promptCardHex = "#F5221A10"
    );

    val bg: Int get() = Color.parseColor(bgHex)
    val bar: Int get() = Color.parseColor(barHex)
    val card: Int get() = Color.parseColor(cardHex)
    val cardAlt: Int get() = Color.parseColor(cardAltHex)
    val chip: Int get() = Color.parseColor(chipHex)
    val chipActive: Int get() = Color.parseColor(chipActiveHex)
    val border: Int get() = Color.parseColor(borderHex)
    val borderAccent: Int get() = Color.parseColor(borderAccentHex)
    val primary: Int get() = Color.parseColor(primaryHex)
    val primaryDark: Int get() = Color.parseColor(primaryDarkHex)
    val accent: Int get() = Color.parseColor(accentHex)
    val accentLight: Int get() = Color.parseColor(accentLightHex)
    val accentStrong: Int get() = Color.parseColor(accentStrongHex)
    val bannerBg: Int get() = Color.parseColor(bannerBgHex)
    val overlayCard: Int get() = Color.parseColor(overlayCardHex)
    val promptCard: Int get() = Color.parseColor(promptCardHex)
}

object AppThemeManager {
    private const val PREFS_NAME = "corte_rapido_prefs"
    private const val KEY_THEME = "app_theme_id"

    fun current(context: Context): AppThemePalette {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_THEME, AppThemePalette.BLUE_DARK.id)
        return AppThemePalette.entries.firstOrNull { it.id == saved } ?: AppThemePalette.BLUE_DARK
    }

    fun save(context: Context, palette: AppThemePalette) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, palette.id)
            .apply()
    }

    fun applyWindowBars(activity: Activity, palette: AppThemePalette) {
        @Suppress("DEPRECATION")
        activity.window.statusBarColor = palette.bg
        @Suppress("DEPRECATION")
        activity.window.navigationBarColor = palette.bg
        activity.window.decorView.setBackgroundColor(palette.bg)
        val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }
}
