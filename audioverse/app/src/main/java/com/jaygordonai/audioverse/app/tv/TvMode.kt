package com.jaygordonai.audioverse.app.tv

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent

/** TV Mode setting: by itself on TV devices, with a manual override either way. */
object TvMode {
    enum class Setting(val label: String) { AUTO("Automatic: on for TV devices"), ON("Always on"), OFF("Off") }

    private fun prefs(c: Context) = c.getSharedPreferences("audioverse_tv_mode", Context.MODE_PRIVATE)
    fun setting(c: Context): Setting = Setting.entries.firstOrNull { it.name == prefs(c).getString("mode", null) } ?: Setting.AUTO
    fun set(c: Context, s: Setting) = prefs(c).edit().putString("mode", s.name).apply()

    /** Android TV, Google TV (Onn) and Fire TV. */
    fun isTvDevice(c: Context): Boolean =
        (c.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            c.packageManager.hasSystemFeature("android.software.leanback") || c.packageManager.hasSystemFeature("amazon.hardware.fire_tv")

    fun active(c: Context): Boolean = when (setting(c)) { Setting.ON -> true; Setting.OFF -> false; Setting.AUTO -> isTvDevice(c) }
}

/**
 * Where keys and the phone remote meet the screen. The activity sends keys here first, so TV Mode doesn't
 * depend on which item happens to have focus. Main thread only.
 */
object TvInput {
    /** Set while TV Mode is on screen. */
    var handler: ((TvCmd) -> Unit)? = null
    /** Opens TV Mode from anywhere in the app (phone remote). */
    var open: (() -> Unit)? = null
    private val repeat = TvKeys.Repeat()

    /** True when the key was TV Mode's. Dialogs have their own window, so their keys never come here. */
    fun onKey(e: KeyEvent): Boolean {
        val h = handler ?: return false
        val cmd = TvKeys.command(e.keyCode) ?: return false
        if (e.action == KeyEvent.ACTION_DOWN && repeat.allow(cmd, e.repeatCount, SystemClock.uptimeMillis())) h(cmd)
        return true
    }

    fun fromRemote(cmd: TvCmd) { handler?.invoke(cmd) ?: open?.invoke() }
}
