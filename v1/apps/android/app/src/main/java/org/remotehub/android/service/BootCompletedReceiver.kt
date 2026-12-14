package org.remotehub.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.remotehub.android.core.RemoteSessionRuntime
import org.remotehub.android.core.isTelevisionDevice

/**
 * Starts 10RemoteHub's background controller (remapping + LAN web/WeChat server) automatically
 * after device boot or package replacement when "开机自动启动" is enabled.
 *
 * Defaults to ON on Android TV / TV boxes (where users expect the remote & LAN console to work
 * immediately after powering on the TV) and OFF on phones (user-toggleable in Settings).
 */
class BootCompletedReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "10RemoteHub"
        private const val PREFS_NAME = "remotehub_ui"
        private const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"

        fun isAutoStartOnBootEnabled(context: Context): Boolean {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return if (prefs.contains(KEY_AUTO_START_ON_BOOT)) {
                prefs.getBoolean(KEY_AUTO_START_ON_BOOT, false)
            } else {
                isTelevisionDevice(context.applicationContext)
            }
        }

        fun setAutoStartOnBootEnabled(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_START_ON_BOOT, enabled)
                .apply()
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val accepted = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        if (!accepted) return

        val appCtx = context.applicationContext
        if (!isAutoStartOnBootEnabled(appCtx)) {
            Log.i(TAG, "BootCompletedReceiver($action): autoStartOnBoot=false, skipping")
            return
        }
        Log.i(TAG, "BootCompletedReceiver($action): bootstrapping 10RemoteHub background services")
        runCatching {
            RemoteSessionRuntime.get(appCtx)
            RemoteKeepAliveService.start(appCtx)
        }.onFailure { err ->
            Log.w(TAG, "BootCompletedReceiver bootstrap failed: ${err.message}")
        }
    }
}
