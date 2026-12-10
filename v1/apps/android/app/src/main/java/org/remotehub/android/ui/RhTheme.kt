package org.remotehub.android.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * 外观：跟随系统 / 浅色 / 深色. Colours read [dark] inside composition, so every screen recolours
 * as soon as the choice or the system setting changes.
 */
object RhTheme {
    private const val PREFS = "remotehub_ui"
    private const val KEY = "theme"

    var pref by mutableStateOf("auto")
        private set
    var systemDark by mutableStateOf(false)

    val dark: Boolean
        get() = pref == "dark" || (pref == "auto" && systemDark)

    fun parse(raw: String?): String = if (raw == "light" || raw == "dark") raw else "auto"

    /** Called before the first frame so the app opens in the right colours. */
    fun load(ctx: Context) {
        pref = parse(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
        systemDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    fun set(ctx: Context, value: String) {
        pref = parse(value)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, pref).apply()
    }
}

/** A fixed colour together with its dark-appearance counterpart. */
internal fun rh(light: Long, dark: Long): Color = Color(if (RhTheme.dark) dark else light)
