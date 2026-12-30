package com.example.callmirror

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/**
 * Glassmorphic color themes selectable by the user.
 */
object ThemePrefs {

    private const val PREFS_NAME = "call_mirror_prefs"
    private const val KEY_THEME = "app_glass_theme"

    enum class GlassTheme(
        val id: String,
        val bgTop: Int,
        val bgBottom: Int,
        val accent: Int,
        val cardFill: Int,
        val cardStroke: Int,
        val labelResId: Int
    ) {
        OCEAN(
            id = "ocean",
            bgTop = Color.parseColor("#0A1A2F"),
            bgBottom = Color.parseColor("#0F3D5E"),
            accent = Color.parseColor("#38BDF8"),
            cardFill = Color.parseColor("#24FFFFFF"),
            cardStroke = Color.parseColor("#55FFFFFF"),
            labelResId = R.string.theme_ocean
        ),
        EMERALD(
            id = "emerald",
            bgTop = Color.parseColor("#071E1A"),
            bgBottom = Color.parseColor("#0E4A3E"),
            accent = Color.parseColor("#34D399"),
            cardFill = Color.parseColor("#24FFFFFF"),
            cardStroke = Color.parseColor("#55FFFFFF"),
            labelResId = R.string.theme_emerald
        ),
        SUNSET(
            id = "sunset",
            bgTop = Color.parseColor("#1F1124"),
            bgBottom = Color.parseColor("#5A2340"),
            accent = Color.parseColor("#FB923C"),
            cardFill = Color.parseColor("#24FFFFFF"),
            cardStroke = Color.parseColor("#55FFFFFF"),
            labelResId = R.string.theme_sunset
        ),
        OBSIDIAN(
            id = "obsidian",
            bgTop = Color.parseColor("#0F111A"),
            bgBottom = Color.parseColor("#1E2235"),
            accent = Color.parseColor("#A78BFA"),
            cardFill = Color.parseColor("#22FFFFFF"),
            cardStroke = Color.parseColor("#4DFFFFFF"),
            labelResId = R.string.theme_obsidian
        )
    }

    fun getCurrent(context: Context): GlassTheme {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_THEME, GlassTheme.OCEAN.id)
        return GlassTheme.values().firstOrNull { it.id == id } ?: GlassTheme.OCEAN
    }

    fun setCurrent(context: Context, theme: GlassTheme) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_THEME, theme.id).apply()
    }

    fun backgroundDrawable(theme: GlassTheme): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(theme.bgTop, theme.bgBottom)
        )
    }

    fun glassCardDrawable(theme: GlassTheme, cornerPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(theme.cardFill)
            setStroke(2, theme.cardStroke)
        }
    }
}
