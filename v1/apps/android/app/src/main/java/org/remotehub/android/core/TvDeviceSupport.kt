package org.remotehub.android.core

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast

enum class DeviceFormMode(val id: String, val label: String) {
    AUTO("auto", "自动识别"),
    PHONE("phone", "手机 / 平板"),
    TV("tv", "电视 / 盒子");

    companion object {
        fun fromId(raw: String?): DeviceFormMode =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: AUTO
    }
}

private const val DEVICE_MODE_PREFS = "remotehub_device_mode"
private const val KEY_FORM_MODE = "form_mode"
private const val KEY_FORM_CONFIRMED = "form_confirmed"

/**
 * Shared Android TV / Leanback detection, user-selectable device form factor,
 * and remote-navigation helpers. Keeps phone and TV in one unified APK.
 */
fun isTelevisionDevice(context: Context): Boolean {
    val uiModeManager = runCatching {
        context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    }.getOrNull()
    if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) {
        return true
    }
    val pm = context.packageManager
    return runCatching {
        pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            @Suppress("DEPRECATION")
            pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION) ||
            !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }.getOrDefault(false)
}

fun resolveIsTvModeFlag(mode: DeviceFormMode, autoDetectedTv: Boolean): Boolean = when (mode) {
    DeviceFormMode.PHONE -> false
    DeviceFormMode.TV -> true
    DeviceFormMode.AUTO -> autoDetectedTv
}

fun loadDeviceFormMode(context: Context): DeviceFormMode {
    val prefs = context.applicationContext.getSharedPreferences(DEVICE_MODE_PREFS, Context.MODE_PRIVATE)
    return DeviceFormMode.fromId(prefs.getString(KEY_FORM_MODE, DeviceFormMode.AUTO.id))
}

fun hasConfirmedDeviceFormMode(context: Context): Boolean {
    val prefs = context.applicationContext.getSharedPreferences(DEVICE_MODE_PREFS, Context.MODE_PRIVATE)
    return prefs.getBoolean(KEY_FORM_CONFIRMED, false)
}

fun saveDeviceFormMode(context: Context, mode: DeviceFormMode) {
    val prefs = context.applicationContext.getSharedPreferences(DEVICE_MODE_PREFS, Context.MODE_PRIVATE)
    prefs.edit()
        .putString(KEY_FORM_MODE, mode.id)
        .putBoolean(KEY_FORM_CONFIRMED, true)
        .apply()
}

fun resolveIsTvMode(context: Context, mode: DeviceFormMode = loadDeviceFormMode(context)): Boolean =
    resolveIsTvModeFlag(mode, isTelevisionDevice(context))

/** Keys required to navigate our own UI on Android TV with a standard TV D-pad remote. */
fun isTvUiNavigationKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    KeyEvent.KEYCODE_BACK -> true
    else -> false
}

const val ACCESSIBILITY_SERVICE_COMPONENT =
    "org.remotehub.android/org.remotehub.android.service.RemoteAccessibilityService"

private val VENDOR_TV_SETTINGS_PACKAGES = listOf(
    "com.android.tv.settings",
    "com.tcl.settings",
    "com.hisense.settings",
    "com.skyworth.tvos.settings",
    "com.mitv.settings",
    "com.konka.settings",
    "com.changhong.settings",
)

/**
 * Generates a safe shell snippet for enabling 10RemoteHub's accessibility service over ADB
 * on stripped domestic Android TVs that removed native Accessibility Settings.
 * Always appends to existing services instead of overwriting built-in TV services.
 */
fun buildSafeAdbEnableAccessibilityCommand(hostIp: String = ""): String {
    val connectPrefix = if (hostIp.isNotBlank()) "adb connect ${hostIp.trim()}:5555 && " else ""
    return "${connectPrefix}adb shell 'PREV=\$(settings get secure enabled_accessibility_services); " +
        "SVC=$ACCESSIBILITY_SERVICE_COMPONENT; " +
        "case \":\$PREV:\" in *\":\$SVC:\"*) ;; *) " +
        "[ -z \"\$PREV\" ] || [ \"\$PREV\" = \"null\" ] && NEW=\"\$SVC\" || NEW=\"\$PREV:\$SVC\"; " +
        "settings put secure enabled_accessibility_services \"\$NEW\"; esac; " +
        "settings put secure accessibility_enabled 1'"
}

/**
 * Launches a system settings intent safely without crashing on stripped domestic Android TV ROMs
 * where standard Android settings activities (Accessibility, Bluetooth, Overlay, App Details,
 * Unknown Sources) are removed (`ActivityNotFoundException`).
 *
 * Returns true if the primary intent launched, or false if a fallback / toast was used.
 */
fun openSettingsSafely(
    context: Context,
    primaryIntent: Intent,
    fallbackToast: String,
    secondaryIntents: List<Intent> = emptyList(),
    fallbackToVendorSettings: Boolean = true,
): Boolean {
    if (tryStartActivity(context, primaryIntent)) return true
    for (alt in secondaryIntents) {
        if (tryStartActivity(context, alt)) {
            Toast.makeText(context, fallbackToast, Toast.LENGTH_LONG).show()
            return false
        }
    }
    if (fallbackToVendorSettings) {
        if (tryStartActivity(context, Intent(Settings.ACTION_SETTINGS))) {
            Toast.makeText(context, fallbackToast, Toast.LENGTH_LONG).show()
            return false
        }
        val pm = context.packageManager
        for (pkg in VENDOR_TV_SETTINGS_PACKAGES) {
            val launch = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() ?: continue
            if (tryStartActivity(context, launch)) {
                Toast.makeText(context, fallbackToast, Toast.LENGTH_LONG).show()
                return false
            }
        }
    }
    Toast.makeText(context, fallbackToast, Toast.LENGTH_LONG).show()
    return false
}

/**
 * Tries to launch Android's native Accessibility Settings page ONLY (without silently jumping to a
 * generic vendor settings menu or flashing a fleeting Toast). Returns `true` if opened.
 */
fun tryOpenNativeAccessibilitySettings(context: Context): Boolean =
    tryStartActivity(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

/** Opens general system settings or the domestic TV OEM settings app directly. */
fun openDeviceSystemSettings(context: Context): Boolean {
    if (tryStartActivity(context, Intent(Settings.ACTION_SETTINGS))) return true
    val pm = context.packageManager
    for (pkg in VENDOR_TV_SETTINGS_PACKAGES) {
        val launch = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() ?: continue
        if (tryStartActivity(context, launch)) return true
    }
    return false
}

private fun tryStartActivity(context: Context, intent: Intent): Boolean = runCatching {
    val prepared = Intent(intent)
    if (context !is android.app.Activity) {
        prepared.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(prepared)
    true
}.getOrDefault(false)
