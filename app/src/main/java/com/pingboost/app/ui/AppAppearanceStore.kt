package com.pingboost.app.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

data class NetBoostThemePalette(
    val id: String,
    val label: String,
    val bgColors: List<Color>,
    val aurora1: Color,
    val aurora2: Color,
    val aurora3: Color,
    val aurora4: Color,
    val accent: Color
)

object AppAppearanceStore {
    private const val PREF_NAME = "netboost_appearance"
    private const val KEY_THEME = "theme_id"
    private const val KEY_FONT = "font_id"
    private const val KEY_SCALE = "scale_id"
    private var initialized = false

    val themes = listOf(
        NetBoostThemePalette(
            id = "cyber_neon",
            label = "Cyber Neon",
            bgColors = listOf(Color(0xFF0A0620), Color(0xFF170B33), Color(0xFF0B1633), Color(0xFF09071A)),
            aurora1 = Color(0xFF00E5FF),
            aurora2 = Color(0xFFFF1E8A),
            aurora3 = Color(0xFF8B5CF6),
            aurora4 = Color(0xFF00E676),
            accent = Color(0xFF00E5FF)
        ),
        NetBoostThemePalette(
            id = "emerald_matrix",
            label = "Emerald",
            bgColors = listOf(Color(0xFF041410), Color(0xFF08241C), Color(0xFF071B24), Color(0xFF040E0C)),
            aurora1 = Color(0xFF00E676),
            aurora2 = Color(0xFF00E5FF),
            aurora3 = Color(0xFF10B981),
            aurora4 = Color(0xFFA3E635),
            accent = Color(0xFF00E676)
        ),
        NetBoostThemePalette(
            id = "crimson_fury",
            label = "Crimson",
            bgColors = listOf(Color(0xFF1A050D), Color(0xFF2B0917), Color(0xFF1F0D14), Color(0xFF120409)),
            aurora1 = Color(0xFFFF1E56),
            aurora2 = Color(0xFFFF6B00),
            aurora3 = Color(0xFFFF1E8A),
            aurora4 = Color(0xFFFFD600),
            accent = Color(0xFFFF1E56)
        ),
        NetBoostThemePalette(
            id = "royal_gold",
            label = "Royal Gold",
            bgColors = listOf(Color(0xFF140D04), Color(0xFF221608), Color(0xFF180E29), Color(0xFF0E0905)),
            aurora1 = Color(0xFFFFD600),
            aurora2 = Color(0xFFFF8F00),
            aurora3 = Color(0xFFA855F7),
            aurora4 = Color(0xFFFFE082),
            accent = Color(0xFFFFD600)
        ),
        NetBoostThemePalette(
            id = "midnight_ocean",
            label = "Ocean",
            bgColors = listOf(Color(0xFF040D1F), Color(0xFF081B38), Color(0xFF0A2444), Color(0xFF040A17)),
            aurora1 = Color(0xFF38BDF8),
            aurora2 = Color(0xFF00E5FF),
            aurora3 = Color(0xFF3B82F6),
            aurora4 = Color(0xFF818CF8),
            accent = Color(0xFF38BDF8)
        )
    )

    var themeId by mutableStateOf("cyber_neon")
        private set
    var fontId by mutableStateOf("sans")
        private set
    var scaleId by mutableStateOf("normal")
        private set

    val activeTheme: NetBoostThemePalette
        get() = themes.firstOrNull { it.id == themeId } ?: themes.first()

    val activeFontFamily: FontFamily
        get() = when (fontId) {
            "mono" -> FontFamily.Monospace
            "serif" -> FontFamily.Serif
            else -> FontFamily.Default
        }

    val activeFontScale: Float
        get() = when (scaleId) {
            "small" -> 0.90f
            "large" -> 1.12f
            else -> 1.00f
        }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        themeId = prefs.getString(KEY_THEME, "cyber_neon") ?: "cyber_neon"
        fontId = prefs.getString(KEY_FONT, "sans") ?: "sans"
        scaleId = prefs.getString(KEY_SCALE, "normal") ?: "normal"
    }

    fun setTheme(context: Context, id: String) {
        init(context)
        themeId = id
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_THEME, id).apply()
    }

    fun setFont(context: Context, id: String) {
        init(context)
        fontId = id
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_FONT, id).apply()
    }

    fun setScale(context: Context, id: String) {
        init(context)
        scaleId = id
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SCALE, id).apply()
    }
}
