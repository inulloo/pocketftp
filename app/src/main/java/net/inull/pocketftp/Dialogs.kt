package net.inull.pocketftp

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Environment
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.widget.CheckBox
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * 全部对话框集中在这里，Activity 只负责传入当前状态、接收结果。
 *
 * 这样界面类不再内联十几个 inflate/findViewById/show 段落，对话框可单独演进。
 */
object Dialogs {

    /** 权限勾选：只读联动其余项；点“确定”后通过 [onSave] 回传。 */
    fun permissions(activity: Activity, current: FtpPermissions, onSave: (FtpPermissions) -> Unit) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_permissions, null)
        val readOnly = view.findViewById<CheckBox>(R.id.cbReadOnly)
        val upload = view.findViewById<CheckBox>(R.id.cbUpload)
        val download = view.findViewById<CheckBox>(R.id.cbDownload)
        val rename = view.findViewById<CheckBox>(R.id.cbRename)
        val delete = view.findViewById<CheckBox>(R.id.cbDelete)
        val mkdir = view.findViewById<CheckBox>(R.id.cbMkdir)

        readOnly.isChecked = current.readOnly
        upload.isChecked = current.allowUpload
        download.isChecked = current.allowDownload
        rename.isChecked = current.allowRename
        delete.isChecked = current.allowDelete
        mkdir.isChecked = current.allowMkdir

        // 只读：其余禁用并强制勾选下载；取消只读恢复可编辑（不自动勾选）
        fun syncDependents() {
            val ro = readOnly.isChecked
            listOf(upload, download, rename, delete, mkdir).forEach { it.isEnabled = !ro }
            if (ro) download.isChecked = true
        }
        readOnly.setOnCheckedChangeListener { _, _ -> syncDependents() }
        syncDependents()

        AlertDialog.Builder(activity)
            .setTitle(R.string.permissions_dialog_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                onSave(
                    FtpPermissions(
                        readOnly = readOnly.isChecked,
                        allowUpload = upload.isChecked,
                        allowDownload = download.isChecked || readOnly.isChecked,
                        allowRename = rename.isChecked,
                        allowDelete = delete.isChecked,
                        allowMkdir = mkdir.isChecked,
                    )
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 关于：版本、开发者、GitHub（可点）、版权，并可进入开源许可。 */
    fun about(activity: Activity) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_about, null)
        view.findViewById<TextView>(R.id.tvAboutVersion).text =
            activity.getString(R.string.app_version_format, versionName(activity))
        view.findViewById<TextView>(R.id.tvAboutDeveloper).text =
            activity.getString(R.string.about_developer_format, activity.getString(R.string.app_developer))
        view.findViewById<TextView>(R.id.tvAboutGithub).apply {
            text = activity.getString(R.string.about_github_format, activity.getString(R.string.project_url))
            Linkify.addLinks(this, Linkify.WEB_URLS)
            movementMethod = LinkMovementMethod.getInstance()
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.about_title)
            .setView(view)
            .setPositiveButton(R.string.open_source_licenses) { _, _ -> licenses(activity) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    /** 开源许可：从 raw 资源读取全文，放进可滚动、可复制的对话框。 */
    fun licenses(activity: Activity) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_licenses, null)
        val text = activity.resources.openRawResource(R.raw.licenses).bufferedReader().use { it.readText() }
        view.findViewById<TextView>(R.id.tvLicenses).text = text
        AlertDialog.Builder(activity)
            .setTitle(R.string.open_source_licenses)
            .setView(view)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    /** 后台保活引导：两个入口（电池优化白名单、厂商自启动页）。 */
    fun keepAlive(activity: Activity, onBattery: () -> Unit, onOem: () -> Unit) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_keepalive, null)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.keepalive_dialog_title)
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()
        view.findViewById<TextView>(R.id.btnKeepAliveBattery).setOnClickListener {
            dialog.dismiss()
            onBattery()
        }
        view.findViewById<TextView>(R.id.btnKeepAliveOem).setOnClickListener {
            dialog.dismiss()
            onOem()
        }
        dialog.show()
    }

    /** 选择根目录：内部存储、下载目录、应用外部目录、应用私有目录。 */
    fun rootChooser(activity: Activity, onPick: (String) -> Unit) {
        val candidates = mutableListOf<Pair<String, String>>()
        candidates.add(
            activity.getString(R.string.root_internal) to
                Environment.getExternalStorageDirectory().absolutePath
        )
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.let {
            candidates.add(activity.getString(R.string.root_downloads) to it.absolutePath)
        }
        activity.getExternalFilesDir(null)?.let {
            candidates.add(activity.getString(R.string.root_app_external) to it.absolutePath)
        }
        candidates.add(activity.getString(R.string.root_app_private) to activity.filesDir.absolutePath)

        val labels = candidates.map { "${it.first}\n${it.second}" }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle(R.string.choose_root)
            .setItems(labels) { _, which -> onPick(candidates[which].second) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 读取 versionName；取不到时显示占位符。 */
    private fun versionName(activity: Activity): String = try {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "—"
    } catch (_: PackageManager.NameNotFoundException) {
        "—"
    }
}
