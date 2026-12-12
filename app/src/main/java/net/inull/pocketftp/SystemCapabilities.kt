package net.inull.pocketftp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings

/**
 * 系统权限检查与系统设置页入口。
 *
 * 界面只负责“按顺序尝试启动 Intent”，权限名、Action、包名等系统细节集中在这里，
 * 方便以后适配不同 ROM，也避免散落在 Activity 里。
 */
object SystemCapabilities {

    /** 是否已获得 MANAGE_EXTERNAL_STORAGE（所有文件访问）。 */
    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    /** 是否已加入系统电池优化白名单。 */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** 「所有文件访问」：优先直达本应用，失败退到总列表。 */
    fun allFilesAccessIntents(packageName: String): List<Intent> = listOf(
        Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName"),
        ),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
    )

    /** 电池优化白名单：优先直达本应用，失败退到列表。 */
    fun batteryOptimizationIntents(packageName: String): List<Intent> = listOf(
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        ),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
    )

    /** 厂商自启动页（MIUI/HyperOS）；失败退到应用详情。 */
    fun oemAutostartIntents(packageName: String): List<Intent> = listOf(
        Intent().setComponent(
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity",
            )
        ),
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName"),
        ),
    )
}
