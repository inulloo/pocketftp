package net.inull.pocketftp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

/**
 * “FTP CLIENT” 选项卡的全部行为：站点列表（[SiteStore]）与已连接后的远端文件浏览。
 *
 * 线程模型：FTP 调用全部阻塞，统一丢到单线程 [io]；结果用 [ui] 回主线程刷新。
 * 同一时刻只允许一个连接/列目录/传输操作（[busy]）。
 */
class ClientTab(
    private val activity: AppCompatActivity,
    private val store: SiteStore,
    private val ftpEngine: FtpClientEngine,
    private val sftpEngine: SftpClientEngine,
    private val onPickUpload: () -> Unit,
    private val onPickKey: () -> Unit,
) {

    private var activeEngine: FtpClientEngine? = null

    /** 当前使用的引擎：连接 SFTP 站点时切到 [sftpEngine]，否则明文 FTP。 */
    private val engine: FtpClientEngine get() = activeEngine ?: ftpEngine

    /** 排序：0 = 目录优先，1 = 名称，2 = 修改时间（新→旧）。 */
    private var sortMode = 0
    private lateinit var tvDirSummary: TextView
    private lateinit var btnSort: Button

    /** 站点弹窗里临时选中的私钥（尚未保存）。 */
    private var pickedKeyText: String? = null
    private var pickedKeyName: String? = null
    private var keyLabelSetter: ((String) -> Unit)? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    // 站点列表态
    private val siteListPanel: LinearLayout = activity.findViewById(R.id.siteListPanel)
    private val rvSites: RecyclerView = activity.findViewById(R.id.rvSites)
    private val tvSitesEmpty: TextView = activity.findViewById(R.id.tvSitesEmpty)
    private val btnAddSite: Button = activity.findViewById(R.id.btnAddSite)

    // 浏览态
    private val browserPanel: LinearLayout = activity.findViewById(R.id.browserPanel)
    private val tvBrowserTitle: TextView = activity.findViewById(R.id.tvBrowserTitle)
    private val btnDisconnect: Button = activity.findViewById(R.id.btnDisconnect)
    private val btnUp: Button = activity.findViewById(R.id.btnUp)
    private val tvRemotePath: TextView = activity.findViewById(R.id.tvRemotePath)
    private val rvRemoteFiles: RecyclerView = activity.findViewById(R.id.rvRemoteFiles)
    private val tvTransferStatus: TextView = activity.findViewById(R.id.tvTransferStatus)
    private val btnUpload: Button = activity.findViewById(R.id.btnUpload)
    private val btnMkdir: Button = activity.findViewById(R.id.btnMkdir)
    private val btnRefresh: Button = activity.findViewById(R.id.btnRefresh)

    // 本地栏
    private val btnLocalUp: Button = activity.findViewById(R.id.btnLocalUp)
    private val btnLocalRefresh: Button = activity.findViewById(R.id.btnLocalRefresh)
    private val btnChooseDir: Button = activity.findViewById(R.id.btnChooseDir)
    private val tvLocalPath: TextView = activity.findViewById(R.id.tvLocalPath)
    private val tvLocalSummary: TextView = activity.findViewById(R.id.tvLocalSummary)
    private val rvLocalFiles: RecyclerView = activity.findViewById(R.id.rvLocalFiles)

    // 勾选操作条
    private val actionBar: LinearLayout = activity.findViewById(R.id.actionBar)
    private val tvSelectInfo: TextView = activity.findViewById(R.id.tvSelectInfo)
    private val btnCancelSelect: Button = activity.findViewById(R.id.btnCancelSelect)
    private val btnConfirmDownload: Button = activity.findViewById(R.id.btnConfirmDownload)
    private val btnConfirmUpload: Button = activity.findViewById(R.id.btnConfirmUpload)

    private val siteAdapter = SiteAdapter()
    private val fileAdapter = FileAdapter()
    private val localAdapter = LocalAdapter()

    // ---- 双栏文件管理状态 ----
    /** 远端（服务器）栏勾选的文件名；长按条目进入勾选模式。 */
    private val remoteSelected = linkedSetOf<String>()
    /** 本地栏勾选的文件绝对路径。 */
    private val localSelected = linkedSetOf<String>()
    /** 只要任一栏有勾选就处于“勾选模式”：此时单击条目为切换勾选。 */
    private val selectionMode: Boolean get() = remoteSelected.isNotEmpty() || localSelected.isNotEmpty()
    private var localDir: File = resolveInitialLocalDir()
    private var localEntries: List<LocalEntry> = emptyList()

    private var currentSite: Site? = null
    private var currentPath: String = "/"
    private var files: List<RemoteFile> = emptyList()
    private var busy = false

    init {
        rvSites.layoutManager = LinearLayoutManager(activity)
        rvSites.adapter = siteAdapter
        rvRemoteFiles.layoutManager = LinearLayoutManager(activity)
        rvRemoteFiles.adapter = fileAdapter
        rvLocalFiles.layoutManager = LinearLayoutManager(activity)
        rvLocalFiles.adapter = localAdapter
        tvDirSummary = activity.findViewById(R.id.tvDirSummary)
        btnSort = activity.findViewById(R.id.btnSort)
        btnSort.setOnClickListener {
            sortMode = (sortMode + 1) % 3
            btnSort.text = activity.getString(
                when (sortMode) {
                    0 -> R.string.client_sort_dirs
                    1 -> R.string.client_sort_name
                    else -> R.string.client_sort_time
                }
            )
            renderFiles()
            renderLocal()
        }

        btnAddSite.setOnClickListener { showSiteDialog(null, false) }
        btnDisconnect.setOnClickListener { disconnect() }
        btnUp.setOnClickListener { navigateTo(parentOf(currentPath)) }
        btnRefresh.setOnClickListener { refreshRemote() }
        btnUpload.setOnClickListener {
            if (guardBusy()) return@setOnClickListener
            onPickUpload()
        }
        btnMkdir.setOnClickListener { askMkdir() }

        btnLocalUp.setOnClickListener { LocalBrowser.parentOf(localDir)?.let { openLocalDir(it) } }
        btnLocalRefresh.setOnClickListener { loadLocalEntries(); renderLocal() }
        btnChooseDir.setOnClickListener { showDirChooser() }
        btnCancelSelect.setOnClickListener { clearSelection() }
        btnConfirmDownload.setOnClickListener { confirmDownloadSelected() }
        btnConfirmUpload.setOnClickListener { confirmUploadSelected() }

        activity.lifecycleScope.launch {
            store.sites.collect { list ->
                siteAdapter.submit(list.map { SiteRow(it, store.hasStoredPassword(it.id)) })
                val empty = list.isEmpty()
                tvSitesEmpty.visibility = if (empty) View.VISIBLE else View.GONE
                rvSites.visibility = if (empty) View.GONE else View.VISIBLE
            }
        }
        loadLocalEntries()
        renderLocal()
        showBrowser(false)
    }

    // ================= 站点列表 =================

    private data class SiteRow(val site: Site, val hasPassword: Boolean)

    private inner class SiteAdapter : RecyclerView.Adapter<SiteAdapter.VH>() {
        private var items: List<SiteRow> = emptyList()

        fun submit(list: List<SiteRow>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.tvSiteName)
            val addr: TextView = v.findViewById(R.id.tvSiteAddr)
            val meta: TextView = v.findViewById(R.id.tvSiteMeta)
            val more: TextView = v.findViewById(R.id.btnSiteMore)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_site, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = items[position]
            val s = row.site
            holder.name.text = s.name
            holder.addr.text = "${s.host}:${s.port} · ${s.user.ifBlank { "anonymous" }}"
            val parts = mutableListOf<String>()
            if (s.remark.isNotBlank()) parts += s.remark
            parts += if (s.usesKey) activity.getString(R.string.site_meta_key) else if (row.hasPassword) activity.getString(R.string.site_meta_pwd_saved) else activity.getString(R.string.site_meta_no_pwd)
            if (s.lastUsedAt > 0) parts += activity.getString(R.string.site_meta_recent, relativeTime(s.lastUsedAt))
            holder.meta.text = parts.joinToString(" · ")
            holder.itemView.setOnClickListener { connectSite(s) }
            holder.more.setOnClickListener { showSiteMenu(holder.more, s) }
        }
    }

    private fun relativeTime(t: Long): String {
        val diff = System.currentTimeMillis() - t
        return when {
            diff < 60_000 -> activity.getString(R.string.time_just_now)
            diff < 3_600_000 -> activity.getString(R.string.time_min_ago, diff / 60_000)
            diff < 86_400_000 -> activity.getString(R.string.time_hour_ago, diff / 3_600_000)
            else -> activity.getString(R.string.time_day_ago, diff / 86_400_000)
        }
    }

    private fun showSiteMenu(anchor: View, site: Site) {
        val pm = PopupMenu(activity, anchor)
        pm.menu.add(0, 1, 0, R.string.client_edit)
        pm.menu.add(0, 2, 1, R.string.client_duplicate)
        pm.menu.add(0, 3, 2, R.string.client_delete)
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showSiteDialog(site, false)
                2 -> {
                    val copy = store.add(
                        site.copy(
                            id = java.util.UUID.randomUUID().toString(),
                            name = activity.getString(R.string.site_copy_suffix, site.name),
                            lastUsedAt = 0,
                        ),
                        store.passwordFor(site.id),
                    )
                    toast(activity.getString(R.string.client_site_saved) + ": " + copy.name)
                }
                3 -> confirmDeleteSite(site)
            }
            true
        }
        pm.show()
    }

    private fun confirmDeleteSite(site: Site) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.client_site_delete_title)
            .setMessage(activity.getString(R.string.client_site_delete_msg, site.name))
            .setPositiveButton(R.string.client_delete) { _, _ ->
                store.delete(site.id)
                toast(activity.getString(R.string.client_site_deleted))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 新建（[existing] == null）或编辑站点；保存后可按需立刻连接。 */
    private fun showSiteDialog(existing: Site?, connectAfter: Boolean) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_site_edit, null)
        val etName: EditText = view.findViewById(R.id.etSiteName)
        val etHost: EditText = view.findViewById(R.id.etSiteHost)
        val etPort: EditText = view.findViewById(R.id.etSitePort)
        val etUser: EditText = view.findViewById(R.id.etSiteUser)
        val etPwd: EditText = view.findViewById(R.id.etSitePassword)
        val tvPwdHint: TextView = view.findViewById(R.id.tvSitePwdHint)
        val cbPassive: CheckBox = view.findViewById(R.id.cbSitePassive)
        val etCharset: EditText = view.findViewById(R.id.etSiteCharset)
        // 默认远程路径：纯文本输入框（可直接编辑或粘贴），留空表示 /
        val etDefaultPath: EditText = view.findViewById(R.id.etSiteDefaultPath)
        val etRemark: EditText = view.findViewById(R.id.etSiteRemark)
        val tvError: TextView = view.findViewById(R.id.tvSiteError)
        val rgProtocol: android.widget.RadioGroup = view.findViewById(R.id.rgSiteProtocol)
        val rbSftp: android.widget.RadioButton = view.findViewById(R.id.rbSiteSftp)
        val rgAuth: android.widget.RadioGroup = view.findViewById(R.id.rgSiteAuth)
        val rbAuthKey: android.widget.RadioButton = view.findViewById(R.id.rbSiteAuthKey)
        val tvKeyFile: TextView = view.findViewById(R.id.tvKeyFile)
        val btnPickKey: Button = view.findViewById(R.id.btnPickKey)

        pickedKeyText = null
        pickedKeyName = null
        var passphraseText = ""

        if (existing != null) {
            etName.setText(existing.name)
            etHost.setText(existing.host)
            etPort.setText(existing.port.toString())
            etUser.setText(existing.user)
            cbPassive.isChecked = existing.passive
            etCharset.setText(existing.charset)
            etDefaultPath.setText(existing.defaultPath)
            etRemark.setText(existing.remark)
            if (existing.isSftp) rbSftp.isChecked = true
            if (existing.usesKey) rbAuthKey.isChecked = true
            if (existing.usesKey) {
                tvKeyFile.text = if (existing.keyName.isNotBlank()) activity.getString(R.string.site_key_saved, existing.keyName)
                else activity.getString(R.string.site_key_saved_unknown)
            }
            tvPwdHint.text = activity.getString(R.string.site_field_password_hint)
        } else {
            etPort.setText("21")
            etUser.setText("ftp")
            etCharset.setText("UTF-8")
        }

        fun keyMode(): Boolean = rbSftp.isChecked && rbAuthKey.isChecked
        fun refreshVisibility() {
            val sftp = rbSftp.isChecked
            cbPassive.visibility = if (sftp) View.GONE else View.VISIBLE
            rgAuth.visibility = if (sftp) View.VISIBLE else View.GONE
            val key = keyMode()
            etPwd.visibility = if (key) View.GONE else View.VISIBLE
            tvPwdHint.visibility = if (key) View.GONE else View.VISIBLE
            btnPickKey.visibility = if (key) View.VISIBLE else View.GONE
            tvKeyFile.visibility = if (key) View.VISIBLE else View.GONE
            tvPwdHint.text = activity.getString(if (key) R.string.site_field_password_hint else R.string.site_pwd_hint_ftp)
        }
        keyLabelSetter = { label -> tvKeyFile.text = label }

        rgProtocol.setOnCheckedChangeListener { _, checkedId ->
            val sftp = checkedId == R.id.rbSiteSftp
            val portNow = etPort.text.toString().trim()
            if (sftp && (portNow == "21" || portNow.isEmpty())) etPort.setText("22")
            if (!sftp && portNow == "22") etPort.setText("21")
            refreshVisibility()
        }
        rgAuth.setOnCheckedChangeListener { _, _ -> refreshVisibility() }
        btnPickKey.setOnClickListener { onPickKey() }
        refreshVisibility()

        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (existing == null) R.string.client_site_new_title else R.string.client_site_edit_title)
            .setView(view)
            .setPositiveButton(R.string.site_save, null)
            .setNeutralButton(R.string.site_save_connect, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun showErr(res: Int) {
            tvError.text = activity.getString(res)
            tvError.visibility = View.VISIBLE
        }

        fun collect(): Site? {
            val name = etName.text.toString().trim()
            val host = SiteValidator.normalizeHost(etHost.text.toString())
            val portText = etPort.text.toString().trim()
            val err = SiteValidator.errorOf(name, host, portText)
            if (err != null) {
                showErr(
                    when (err) {
                        SiteValidator.ERR_NAME -> R.string.site_err_name
                        SiteValidator.ERR_HOST -> R.string.site_err_host
                        else -> R.string.site_err_port
                    }
                )
                return null
            }
            val sftp = rbSftp.isChecked
            val keyMode = keyMode()
            if (keyMode && pickedKeyText == null && (existing == null || !existing.usesKey)) {
                showErr(R.string.site_err_key_missing)
                return null
            }
            val prot = if (sftp) Site.PROTO_SFTP else Site.PROTO_FTP
            val auth = if (keyMode) Site.AUTH_KEY else Site.AUTH_PASSWORD
            val defaultPath = SiteValidator.normalizeRemotePath(etDefaultPath.text.toString())
            val base = existing?.copy(name = name, host = host, port = portText.toInt(), user = etUser.text.toString().trim().ifEmpty { "anonymous" }, passive = cbPassive.isChecked, charset = etCharset.text.toString().trim().ifEmpty { "UTF-8" }, remark = etRemark.text.toString().trim(), defaultPath = defaultPath) ?: Site(name = name, host = host, port = portText.toInt(), user = etUser.text.toString().trim().ifEmpty { "anonymous" }, passive = cbPassive.isChecked, charset = etCharset.text.toString().trim().ifEmpty { "UTF-8" }, remark = etRemark.text.toString(), defaultPath = defaultPath)
            return base.copy(protocol = prot, authMode = auth)
        }

        fun save(connect: Boolean) {
            val site = collect() ?: return
            val pwd = etPwd.text.toString()
            val newPwd: String? = pwd.ifEmpty { null }
            val saved = if (existing == null) store.add(site, newPwd) else { store.update(site, newPwd); site }
            if (site.isSftp && site.usesKey && pickedKeyText != null) {
                store.saveKey(saved.id, pickedKeyText!!, passphraseText, pickedKeyName ?: "")
            }
            val protoTag = if (saved.isSftp) "sftp" else "ftp"
            FtpLog.client(activity.getString(R.string.log_site_saved, saved.name, saved.host, saved.port) + " [$protoTag]")
            toast(activity.getString(R.string.client_site_saved))
            dialog.dismiss()
            if (connect) connectSite(saved)
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save(false) }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { save(true) }
        }
        // 口令只保存在内存里，由外层通过 onKeyPicked 回填后调用 setter
        dialog.setOnDismissListener { keyLabelSetter = null }
        keyPassphraseProvider = { passphraseText }
        dialog.show()
    }

    /** 由 MainActivity 的密钥文件选择器回调转入。 */
    fun onKeyPicked(text: String, name: String) {
        pickedKeyText = text
        pickedKeyName = name
        keyLabelSetter?.invoke(activity.getString(R.string.site_key_picked, name))
    }

    private var keyPassphraseProvider: (() -> String)? = null
    // ================= 连接 =================

    private fun guardBusy(): Boolean {
        if (busy) {
            toast(activity.getString(R.string.client_busy))
            return true
        }
        return false
    }

    private fun connectSite(site: Site) {
        if (guardBusy()) return
        if (site.usesKey) {
            if (store.keyFor(site.id) == null) {
                toast(activity.getString(R.string.site_err_key_missing))
                return
            }
            beginConnect(site, "")
            return
        }
        val stored = store.passwordFor(site.id)
        val needPrompt = stored == null && (store.hasStoredPassword(site.id) || !site.user.equals("anonymous", true))
        if (needPrompt) {
            promptPassword(site, store.hasStoredPassword(site.id))
        } else {
            beginConnect(site, stored ?: "")
        }
    }

    private fun promptPassword(site: Site, decryptFailed: Boolean) {
        val et = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = activity.getString(R.string.site_field_password)
        }
        val box = LinearLayout(activity).apply {
            setPadding(56, 16, 56, 0)
            addView(et)
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.client_pwd_needed_title)
            .setMessage(
                if (decryptFailed) activity.getString(R.string.client_pwd_needed_msg, site.name)
                else activity.getString(R.string.client_connecting, "${site.name}（${site.host}:${site.port}）")
            )
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> beginConnect(site, et.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun beginConnect(site: Site, password: String) {
        busy = true
        FtpLog.client(activity.getString(R.string.log_connecting, site.name, site.host, site.port))
        val chosen: FtpClientEngine = if (site.isSftp) sftpEngine else ftpEngine
        io.execute {
            try {
                activeEngine = chosen
                runCatching { if (ftpEngine.isConnected) ftpEngine.disconnect() }
                runCatching { if (sftpEngine.isConnected) sftpEngine.disconnect() }
                if (site.usesKey) {
                    val key = store.keyFor(site.id) ?: throw FtpEngineException(activity.getString(R.string.site_err_key_missing))
                    sftpEngine.connectWithKey(site, key.first, key.second, password)
                } else {
                    chosen.connect(site, password)
                }
                // 默认远程路径：先列该目录；不存在/无权限等失败时回退根目录并在日志与 toast 中提示
                val wanted = SiteValidator.normalizeRemotePath(site.defaultPath)
                var fellBack = false
                val startPath: String
                val list: List<RemoteFile>
                if (wanted == "/") {
                    startPath = "/"
                    list = chosen.list("/")
                } else {
                    var first: List<RemoteFile>? = null
                    try {
                        first = chosen.list(wanted)
                    } catch (t: Throwable) {
                        val why = t.message ?: t.javaClass.simpleName
                        FtpLog.client("⚠ 默认路径 $wanted 不可用（$why），已回到 /", FtpLog.Level.WARN)
                    }
                    if (first != null) {
                        startPath = wanted
                        list = first
                    } else {
                        fellBack = true
                        startPath = "/"
                        list = chosen.list("/")
                    }
                }
                ui {
                    busy = false
                    store.touch(site.id)
                    currentSite = site
                    currentPath = startPath
                    files = list
                    showBrowser(true)
                    renderFiles()
                    if (fellBack) toast(activity.getString(R.string.client_default_path_fallback, wanted))
                    else toast(activity.getString(R.string.client_connected, site.name))
                }
            } catch (t: Throwable) {
                val detail = t.message ?: t.javaClass.simpleName
                // 失败原因同时写进底部日志，排障时不用只盯着会消失的 toast
                FtpLog.client("✖ 连接失败：$detail", FtpLog.Level.ERROR)
                ui {
                    busy = false
                    toast(activity.getString(R.string.client_connect_failed, detail))
                }
            }
        }
    }

    private fun disconnect() {
        if (guardBusy()) return
        busy = true
        io.execute {
            runCatching { ftpEngine.disconnect() }
            runCatching { sftpEngine.disconnect() }
            ui {
                busy = false
                activeEngine = null
                currentSite = null
                files = emptyList()
                fileAdapter.submit(emptyList())
                showBrowser(false)
            }
        }
    }

    private fun showBrowser(b: Boolean) {
        siteListPanel.visibility = if (b) View.GONE else View.VISIBLE
        browserPanel.visibility = if (b) View.VISIBLE else View.GONE
        if (b) {
            val s = currentSite
            tvBrowserTitle.text = if (s == null) "" else "${s.name} · ${s.host}:${s.port}"
        }
    }

    // ================= 远端浏览 =================

    private fun parentOf(path: String): String {
        if (path == "/" || path.isEmpty()) return "/"
        val p = path.trimEnd('/').substringBeforeLast('/', "")
        return if (p.isEmpty()) "/" else p
    }

    private fun childPath(name: String): String =
        (if (currentPath == "/") "" else currentPath.trimEnd('/')) + "/" + name

    private fun renderFiles() {
        val sorted = when (sortMode) {
            0 -> files.sortedWith(compareBy<RemoteFile> { !it.isDirectory }.thenBy { it.name.lowercase() })
            1 -> files.sortedBy { it.name.lowercase() }
            else -> files.sortedWith(compareBy<RemoteFile> { !it.isDirectory }.thenByDescending { it.modified }.thenBy { it.name.lowercase() })
        }
        fileAdapter.submit(sorted)
        tvRemotePath.text = currentPath
        btnUp.isEnabled = currentPath != "/"
        val dirs = files.count { it.isDirectory }
        tvDirSummary.text = activity.getString(R.string.client_dir_summary, dirs, files.size - dirs)
        updateActionBar()
    }

    private fun refreshRemote() {
        if (guardBusy()) return
        val path = currentPath
        busy = true
        io.execute {
            try {
                val list = engine.list(path)
                ui {
                    busy = false
                    if (path == currentPath) {
                        files = list
                        renderFiles()
                    }
                }
            } catch (t: Throwable) {
                ui {
                    busy = false
                    toast(t.message ?: activity.getString(R.string.client_refresh_failed))
                }
            }
        }
    }

    private fun navigateTo(path: String) {
        if (guardBusy()) return
        busy = true
        io.execute {
            try {
                val list = engine.list(path)
                ui {
                    busy = false
                    currentPath = path
                    files = list
                    remoteSelected.clear()
                    renderFiles()
                }
            } catch (t: Throwable) {
                ui {
                    busy = false
                    toast(t.message ?: activity.getString(R.string.client_open_dir_failed))
                }
            }
        }
    }

    private inner class FileAdapter : RecyclerView.Adapter<FileAdapter.VH>() {
        private var items: List<RemoteFile> = emptyList()

        fun submit(list: List<RemoteFile>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cb: CheckBox = v.findViewById(R.id.cbRemoteSelect)
            val name: TextView = v.findViewById(R.id.tvFileName)
            val meta: TextView = v.findViewById(R.id.tvFileMeta)
            val more: TextView = v.findViewById(R.id.btnRemoteMore)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_remote_file, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val f = items[position]
            holder.cb.visibility = if (selectionMode) View.VISIBLE else View.GONE
            holder.cb.isChecked = remoteSelected.contains(f.name)
            holder.more.visibility = if (selectionMode) View.GONE else View.VISIBLE
            holder.name.text = if (f.isDirectory) "📁 ${f.name}" else "📄 ${f.name}"
            holder.meta.text = if (f.isDirectory) activity.getString(R.string.client_label_dir) else CommonsNetFtpClient.humanSize(f.size)
            holder.itemView.setOnClickListener {
                when {
                    selectionMode -> toggleRemoteSelection(f)
                    f.isDirectory -> navigateTo(childPath(f.name))
                    // 单击文件不再直接下载，而是先弹确认框（提示会覆盖本地同名文件）
                    else -> confirmDownload(listOf(f), fromSelection = false)
                }
            }
            // 长按进入勾选模式（并勾上当前条目）；之后单击条目即切换勾选
            holder.itemView.setOnLongClickListener {
                remoteSelected.add(f.name)
                renderFiles()
                true
            }
            holder.more.setOnClickListener { showRemoteMenu(holder.more, f) }
        }
    }

    /** 条目右侧「⋮」：下载（仅文件）/ 复制路径（仅目录）/ 重命名 / 删除。 */
    private fun showRemoteMenu(anchor: View, f: RemoteFile) {
        val pm = PopupMenu(activity, anchor)
        if (!f.isDirectory) pm.menu.add(0, 1, 0, R.string.client_download)
        if (f.isDirectory) pm.menu.add(0, 4, 0, R.string.client_copy_path)
        pm.menu.add(0, 2, 1, R.string.client_rename)
        pm.menu.add(0, 3, 2, R.string.client_delete)
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> confirmDownload(listOf(f), fromSelection = false)
                2 -> askRename(f)
                3 -> askDelete(f)
                4 -> copyPath(childPath(f.name))
            }
            true
        }
        pm.show()
    }

    /** 把目录的完整路径写入系统剪贴板，并 toast + 记日志确认。 */
    private fun copyPath(path: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("path", path))
        toast(activity.getString(R.string.client_path_copied, path))
        FtpLog.client(activity.getString(R.string.client_path_copied, path))
    }

    // ================= 勾选与本地栏 =================

    private fun resolveInitialLocalDir(): File {
        val fallbacks = listOfNotNull(activity.getExternalFilesDir(null), activity.filesDir)
        return LocalBrowser.resolve(ClientPrefs.localDir(activity), fallbacks)
    }

    private fun loadLocalEntries() {
        localEntries = LocalBrowser.list(localDir, sortMode)
    }

    private fun renderLocal() {
        localAdapter.submit(localEntries)
        tvLocalPath.text = localDir.absolutePath
        val dirs = localEntries.count { it.isDirectory }
        tvLocalSummary.text = activity.getString(R.string.client_local_summary, dirs, localEntries.size - dirs)
        btnLocalUp.isEnabled = LocalBrowser.parentOf(localDir) != null
        updateActionBar()
    }

    private fun openLocalDir(dir: File) {
        localDir = try { dir.canonicalFile } catch (_: Throwable) { dir.absoluteFile }
        ClientPrefs.saveLocalDir(activity, localDir.absolutePath)
        localSelected.clear()
        loadLocalEntries()
        renderLocal()
    }

    private fun toggleRemoteSelection(f: RemoteFile) {
        if (!remoteSelected.remove(f.name)) remoteSelected.add(f.name)
        renderFiles()
    }

    private fun toggleLocalSelection(e: LocalEntry) {
        if (!localSelected.remove(e.absolutePath)) localSelected.add(e.absolutePath)
        renderLocal()
    }

    private fun clearSelection() {
        remoteSelected.clear()
        localSelected.clear()
        renderFiles()
        renderLocal()
    }

    /** 底部操作条只在有勾选时出现；文字给出已选总数与两个动作各自的数量。 */
    private fun updateActionBar() {
        val show = selectionMode
        actionBar.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val rc = remoteSelected.size
        val lc = localSelected.size
        tvSelectInfo.text = activity.getString(R.string.client_selected_count, rc + lc)
        btnConfirmDownload.visibility = if (rc > 0) View.VISIBLE else View.GONE
        btnConfirmUpload.visibility = if (lc > 0) View.VISIBLE else View.GONE
        btnConfirmDownload.text = activity.getString(R.string.client_confirm_download, rc)
        btnConfirmUpload.text = activity.getString(R.string.client_confirm_upload, lc)
    }

    private inner class LocalAdapter : RecyclerView.Adapter<LocalAdapter.VH>() {
        private var items: List<LocalEntry> = emptyList()

        fun submit(list: List<LocalEntry>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cb: CheckBox = v.findViewById(R.id.cbLocalSelect)
            val name: TextView = v.findViewById(R.id.tvLocalName)
            val meta: TextView = v.findViewById(R.id.tvLocalMeta)
            val more: TextView = v.findViewById(R.id.btnLocalMore)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_local_file, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            holder.cb.visibility = if (selectionMode) View.VISIBLE else View.GONE
            holder.cb.isChecked = localSelected.contains(e.absolutePath)
            holder.more.visibility = if (selectionMode) View.GONE else View.VISIBLE
            holder.name.text = if (e.isDirectory) "📁 ${e.name}" else "📄 ${e.name}"
            holder.meta.text = if (e.isDirectory) activity.getString(R.string.client_label_dir) else CommonsNetFtpClient.humanSize(e.size)
            holder.itemView.setOnClickListener {
                when {
                    selectionMode -> toggleLocalSelection(e)
                    e.isDirectory -> openLocalDir(e.file)
                    // 单击本地文件：先确认，再上传到当前远端目录
                    else -> confirmUpload(listOf(e))
                }
            }
            holder.itemView.setOnLongClickListener {
                localSelected.add(e.absolutePath)
                renderLocal()
                true
            }
            holder.more.setOnClickListener { showLocalMenu(holder.more, e) }
        }
    }

    /** 本地条目右侧「⋮」：上传（仅文件）/ 复制路径（仅目录）/ 重命名 / 删除；只操作本机文件，不经过远端引擎。 */
    private fun showLocalMenu(anchor: View, e: LocalEntry) {
        val pm = PopupMenu(activity, anchor)
        if (!e.isDirectory) pm.menu.add(0, 1, 0, R.string.client_upload)
        if (e.isDirectory) pm.menu.add(0, 4, 0, R.string.client_copy_path)
        pm.menu.add(0, 2, 1, R.string.client_rename)
        pm.menu.add(0, 3, 2, R.string.client_delete)
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> confirmUpload(listOf(e))
                2 -> askLocalRename(e)
                3 -> askLocalDelete(e)
                4 -> copyPath(e.file.absolutePath)
            }
            true
        }
        pm.show()
    }

    /** 本地重命名：同目录内改名，带名称校验与同名检测；完成后刷新本地栏。 */
    private fun askLocalRename(e: LocalEntry) {
        askText(R.string.client_rename_title, R.string.client_rename_hint, e.name) { newName ->
            if (newName.isEmpty() || newName == e.name) return@askText
            if (!LocalBrowser.validateNewName(newName)) {
                toast(activity.getString(R.string.client_local_rename_invalid))
                return@askText
            }
            if (File(localDir, newName).exists()) {
                toast(activity.getString(R.string.client_rename_exists))
                return@askText
            }
            io.execute {
                val ok = LocalBrowser.rename(localDir, e.name, newName)
                ui {
                    if (!ok) {
                        toast(activity.getString(R.string.client_local_rename_failed))
                    } else {
                        FtpLog.client(activity.getString(R.string.client_log_local_rename, e.name, newName))
                        localSelected.remove(e.absolutePath)
                        loadLocalEntries()
                        renderLocal()
                    }
                }
            }
        }
    }

    /** 本地删除：文件删自身；目录连带其中全部内容一起删（确认框文案不同），完成后刷新本地栏。 */
    private fun askLocalDelete(e: LocalEntry) {
        val msgRes = if (e.isDirectory) R.string.client_local_delete_dir_msg else R.string.client_local_delete_file_msg
        AlertDialog.Builder(activity)
            .setTitle(R.string.client_confirm_delete_title)
            .setMessage(activity.getString(msgRes, e.name))
            .setPositiveButton(R.string.client_delete) { _, _ ->
                io.execute {
                    val ok = LocalBrowser.delete(localDir, e.name, recursive = e.isDirectory)
                    ui {
                        if (!ok) {
                            toast(activity.getString(R.string.client_delete_failed))
                        } else {
                            FtpLog.client(activity.getString(R.string.client_log_local_delete, e.name))
                            localSelected.remove(e.absolutePath)
                            loadLocalEntries()
                            renderLocal()
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 更换本地目录：弹窗里逐级浏览，点「使用此目录」才把本地栏切过去。 */
    private fun showDirChooser() {
        var cur = localDir
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }
        val scroll = ScrollView(activity).apply { addView(container) }
        lateinit var fill: (File) -> Unit
        fill = { dir ->
            container.removeAllViews()
            container.addView(TextView(activity).apply {
                text = dir.absolutePath
                textSize = 13f
                setTextColor(0xFF888888.toInt())
                setPadding(0, 0, 0, 8)
            })
            val sub = dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() } ?: emptyList()
            if (sub.isEmpty()) {
                container.addView(TextView(activity).apply { text = activity.getString(R.string.client_local_empty) })
            }
            for (d in sub) {
                container.addView(TextView(activity).apply {
                    text = "📁 ${d.name}"
                    textSize = 16f
                    setPadding(0, 20, 0, 20)
                    setOnClickListener { cur = d; fill(d) }
                })
            }
        }
        fill(cur)
        val dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.client_choose_dir)
            .setView(scroll)
            .setPositiveButton(R.string.client_use_dir, null)
            .setNeutralButton(R.string.client_up, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { openLocalDir(cur); dlg.dismiss() }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                LocalBrowser.parentOf(cur)?.let { cur = it; fill(cur) }
            }
        }
        dlg.show()
    }

    // ================= 下载（确认 → 逐个下载到本地栏当前目录） =================

    /** 单击文件或「下载所选」的公共入口：先弹下载确认（列出目标路径），确认后再查本地同名项，有冲突时再问是否覆盖。 */
    private fun confirmDownload(targets: List<RemoteFile>, fromSelection: Boolean) {
        if (guardBusy()) return
        val files = targets.filter { !it.isDirectory }
        if (files.isEmpty()) {
            toast(activity.getString(R.string.client_select_none))
            return
        }
        val lines = files.take(8).joinToString("\n") { "• ${it.name} → ${File(localDir, it.name).absolutePath}" }
        val more = if (files.size > 8) "\n… +${files.size - 8}" else ""
        AlertDialog.Builder(activity)
            .setTitle(R.string.client_download_confirm_title)
            .setMessage(lines + more)
            .setPositiveButton(R.string.client_download) { _, _ -> scanDownloadThen(files, fromSelection) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDownloadSelected() {
        val files = files.filter { remoteSelected.contains(it.name) && !it.isDirectory }
        if (files.isEmpty()) {
            toast(activity.getString(R.string.client_select_none))
            return
        }
        confirmDownload(files, fromSelection = true)
    }

    private fun startDownload(files: List<RemoteFile>, fromSelection: Boolean, overwrite: Boolean = false) {
        busy = true
        tvTransferStatus.visibility = View.VISIBLE
        tvTransferStatus.text = activity.getString(R.string.client_downloading, files.first().name, "0%")
        if (fromSelection) {
            remoteSelected.clear()
            renderFiles()
        }
        io.execute {
            var ok = 0
            var lastErr: String? = null
            for (f in files) {
                val local = File(localDir, f.name)
                val remote = childPath(f.name)
                FtpLog.client(activity.getString(R.string.client_log_download_start, f.name))
                try {
                    if (local.exists()) {
                        // 同名项（文件或文件夹）必须已被用户确认覆盖，否则拒绝写入
                        if (!overwrite) throw FtpEngineException(activity.getString(R.string.client_overwrite_required, f.name))
                        val removed = if (local.isDirectory) deleteLocalTree(local) else local.delete()
                        if (!removed && local.exists()) throw FtpEngineException(activity.getString(R.string.client_overwrite_delete_failed, f.name))
                        FtpLog.client(activity.getString(R.string.client_log_overwrite_local, f.name), FtpLog.Level.WARN)
                    }
                    var lastPost = 0L
                    engine.download(remote, local, { d, t ->
                        val now = System.currentTimeMillis()
                        if (now - lastPost >= 150) {
                            lastPost = now
                            ui { tvTransferStatus.text = activity.getString(R.string.client_downloading, f.name, progressText(d, t)) }
                        }
                    }) { false }
                    ok++
                    FtpLog.client(activity.getString(R.string.client_log_download_ok, remote, local.absolutePath), FtpLog.Level.OK)
                } catch (t: Throwable) {
                    lastErr = t.message ?: t.javaClass.simpleName
                    FtpLog.client(activity.getString(R.string.client_log_download_fail, f.name, lastErr), FtpLog.Level.ERROR)
                }
            }
            ui {
                busy = false
                tvTransferStatus.visibility = View.GONE
                loadLocalEntries()
                renderLocal()
                if (lastErr == null && files.size > 1) toast(activity.getString(R.string.client_download_done, ok, localDir.absolutePath))
                if (lastErr != null) toast(activity.getString(R.string.client_download_failed, lastErr!!))
                else if (files.size == 1) toast(activity.getString(R.string.client_downloaded, File(localDir, files.first().name).absolutePath))
            }
        }
    }

    // ================= 上传（确认 → 逐个上传到远端当前目录） =================

    private fun confirmUpload(entries: List<LocalEntry>) {
        if (guardBusy()) return
        val files = entries.filter { !it.isDirectory }.map { it.file }
        if (files.isEmpty()) {
            toast(activity.getString(R.string.client_select_none))
            return
        }
        val names = files.take(8).joinToString("\n") { "• ${it.name}" } + if (files.size > 8) "\n… +${files.size - 8}" else ""
        val msg = activity.getString(R.string.client_upload_confirm_msg, files.size, currentPath) + "\n\n" + names
        AlertDialog.Builder(activity)
            .setTitle(R.string.client_upload_confirm_title)
            .setMessage(msg)
            .setPositiveButton(R.string.client_upload) { _, _ -> scanUploadThen(files) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmUploadSelected() {
        val files = localEntries.filter { localSelected.contains(it.absolutePath) && !it.isDirectory }.map { it.file }
        if (files.isEmpty()) {
            toast(activity.getString(R.string.client_select_none))
            return
        }
        confirmUpload(localEntries.filter { localSelected.contains(it.absolutePath) && !it.isDirectory })
    }

    // ---------- 传输前同名检查与「覆盖确认」 ----------

    private fun overwriteLabel(remote: Boolean, isDirectory: Boolean): Int = when {
        remote && isDirectory -> R.string.client_overwrite_remote_dir
        remote -> R.string.client_overwrite_remote_file
        isDirectory -> R.string.client_overwrite_local_dir
        else -> R.string.client_overwrite_local_file
    }

    /** 二级对话框：逐项标明目标侧同名的是文件还是文件夹；取消则什么都不做，点「覆盖」才回调 [onConfirm]。 */
    private fun askOverwrite(conflicts: List<TransferConflict>, remote: Boolean, onConfirm: () -> Unit) {
        val ctx = activity
        val lines = conflicts.take(8).joinToString("\n") { c ->
            "• ${c.name}（${ctx.getString(overwriteLabel(remote, c.isDirectory))}）"
        } + if (conflicts.size > 8) "\n… +${conflicts.size - 8}" else ""
        AlertDialog.Builder(ctx)
            .setTitle(R.string.client_overwrite_title)
            .setMessage(ctx.getString(R.string.client_overwrite_msg, conflicts.size) + "\n\n" + lines)
            .setPositiveButton(R.string.client_overwrite_confirm) { _, _ -> onConfirm() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 下载：在本地目标目录里找同名项（文件或文件夹），无冲突直接下载，有冲突先问是否覆盖。 */
    private fun scanDownloadThen(files: List<RemoteFile>, fromSelection: Boolean) {
        val conflicts = TransferConflicts.find(files.map { it.name }, TransferConflicts.localEntries(localDir))
        if (conflicts.isEmpty()) startDownload(files, fromSelection)
        else askOverwrite(conflicts, remote = false) { startDownload(files, fromSelection, overwrite = true) }
    }

    /** 上传：在 IO 线程向服务器取当前目录的实时列表做同名检查；取不到列表则取消传输，绝不跳过检查直接传。 */
    private fun scanUploadThen(sources: List<File>) {
        busy = true
        io.execute {
            val conflicts: List<TransferConflict>
            try {
                val existing = TransferConflicts.remoteEntries(engine.list(currentPath))
                conflicts = TransferConflicts.find(sources.map { it.name }, existing)
            } catch (t: Throwable) {
                val detail = t.message ?: t.javaClass.simpleName
                FtpLog.client(activity.getString(R.string.client_log_conflict_check_failed, detail), FtpLog.Level.ERROR)
                ui { busy = false; toast(activity.getString(R.string.client_conflict_check_failed, detail)) }
                return@execute
            }
            ui {
                busy = false
                if (conflicts.isEmpty()) startUpload(sources)
                else askOverwrite(conflicts, remote = true) { startUpload(sources, overwrite = true) }
            }
        }
    }

    /** 递归删除本地文件/目录；返回目标是否已不存在。 */
    private fun deleteLocalTree(target: File): Boolean {
        if (target.isDirectory) target.listFiles()?.forEach { deleteLocalTree(it) }
        return target.delete() || !target.exists()
    }

    private fun joinRemote(dir: String, name: String): String = if (dir == "/") "/$name" else "$dir/$name"

    /** 递归删除远端目录 [dir] 里的全部内容（目录本身由调用方再 delete）。 */
    private fun deleteRemoteTree(dir: String) {
        for (e in engine.list(dir)) {
            val path = joinRemote(dir, e.name)
            if (e.isDirectory) { deleteRemoteTree(path); engine.delete(path, true) }
            else engine.delete(path, false)
        }
    }

    /**
     * 单个上传文件写入前的远端同名处置（[remoteName] 是写入远端后的名字）：
     * - 未确认覆盖（overwrite=false）却发现同名项 → 抛错拒绝写入（防扫描后目标侧并发变化）；
     * - 已确认且同名项是文件夹 → 递归删除该远端目录，再由引擎写入同名文件；
     * - 已确认且同名项是文件 → 交给引擎覆盖（FTP STOR / SFTP put）。
     */
    private fun prepareRemoteUploadTarget(remoteName: String, remotePath: String, overwrite: Boolean) {
        val existing = runCatching { engine.list(currentPath) }.getOrNull()?.firstOrNull { it.name == remoteName } ?: return
        if (!overwrite) throw FtpEngineException(activity.getString(R.string.client_overwrite_required, remoteName))
        if (existing.isDirectory) {
            FtpLog.client(activity.getString(R.string.client_log_overwrite_remote_dir, remotePath), FtpLog.Level.WARN)
            deleteRemoteTree(remotePath)
            engine.delete(remotePath, true)
        } else {
            FtpLog.client(activity.getString(R.string.client_log_overwrite_remote, remotePath), FtpLog.Level.WARN)
        }
    }

    private fun startUpload(sources: List<File>, overwrite: Boolean = false) {
        busy = true
        tvTransferStatus.visibility = View.VISIBLE
        tvTransferStatus.text = activity.getString(R.string.client_uploading, sources.first().name, "0%")
        localSelected.clear()
        renderLocal()
        io.execute {
            var ok = 0
            var lastErr: String? = null
            for (file in sources) {
                val remote = childPath(file.name)
                FtpLog.client(activity.getString(R.string.client_log_upload_start, file.name, remote))
                try {
                    prepareRemoteUploadTarget(file.name, remote, overwrite)
                    var lastPost = 0L
                    engine.upload(file, remote, { d, t ->
                        val now = System.currentTimeMillis()
                        if (now - lastPost >= 150) {
                            lastPost = now
                            ui { tvTransferStatus.text = activity.getString(R.string.client_uploading, file.name, progressText(d, t)) }
                        }
                    }) { false }
                    ok++
                    FtpLog.client(activity.getString(R.string.client_log_upload_ok, file.name, remote), FtpLog.Level.OK)
                } catch (t: Throwable) {
                    lastErr = t.message ?: t.javaClass.simpleName
                    FtpLog.client(activity.getString(R.string.client_log_upload_fail, file.name, lastErr), FtpLog.Level.ERROR)
                }
            }
            val list = runCatching { engine.list(currentPath) }.getOrNull()
            ui {
                busy = false
                tvTransferStatus.visibility = View.GONE
                if (list != null) files = list
                renderFiles()
                renderLocal()
                if (lastErr != null) toast(activity.getString(R.string.client_upload_failed, lastErr!!))
                else toast(activity.getString(R.string.client_upload_done, ok))
            }
        }
    }
    private fun progressText(done: Long, total: Long): String =
        if (total > 0) "${done * 100 / total}% · ${CommonsNetFtpClient.humanSize(done)}"
        else CommonsNetFtpClient.humanSize(done)

    /**
     * 由 MainActivity 的系统文件选择器（支持多选）回调转入。
     * 先在 IO 线程解析显示名并向远端取实时列表做同名检查：无冲突直接上传；有冲突先在 UI 线程弹「覆盖确认」，确认后才逐个上传。
     */
    fun onUploadPicked(uris: List<Uri>) {
        if (uris.isEmpty() || guardBusy()) return
        busy = true
        tvTransferStatus.visibility = View.VISIBLE
        io.execute {
            val stamp = System.currentTimeMillis()
            val names = uris.mapIndexed { index, uri -> queryDisplayName(uri) ?: "upload_${stamp}_$index.bin" }
            val conflicts: List<TransferConflict>
            try {
                val existing = TransferConflicts.remoteEntries(engine.list(currentPath))
                conflicts = TransferConflicts.find(names, existing)
            } catch (t: Throwable) {
                val detail = t.message ?: t.javaClass.simpleName
                FtpLog.client(activity.getString(R.string.client_log_conflict_check_failed, detail), FtpLog.Level.ERROR)
                ui {
                    busy = false
                    tvTransferStatus.visibility = View.GONE
                    toast(activity.getString(R.string.client_conflict_check_failed, detail))
                }
                return@execute
            }
            ui {
                busy = false
                tvTransferStatus.visibility = View.GONE
                if (conflicts.isEmpty()) startPickedUpload(uris, names, stamp, overwrite = false)
                else askOverwrite(conflicts, remote = true) { startPickedUpload(uris, names, stamp, overwrite = true) }
            }
        }
    }

    /** 系统选择器选中的文件（先复制到缓存临时文件）逐个上传；[overwrite] 表示用户已确认覆盖同名项。 */
    private fun startPickedUpload(uris: List<Uri>, names: List<String>, stamp: Long, overwrite: Boolean) {
        busy = true
        tvTransferStatus.visibility = View.VISIBLE
        io.execute {
            var ok = 0
            var lastError: String? = null
            for ((index, uri) in uris.withIndex()) {
                val name = names[index]
                val tmp = File(activity.cacheDir, "upload_${stamp}_${index}_$name")
                try {
                    activity.contentResolver.openInputStream(uri)?.use { ins ->
                        tmp.outputStream().use { out -> ins.copyTo(out) }
                    } ?: throw java.io.IOException(activity.getString(R.string.client_read_uri_failed))
                    val remote = childPath(name)
                    prepareRemoteUploadTarget(name, remote, overwrite)
                    ui { tvTransferStatus.text = activity.getString(R.string.client_uploading, name, "0%") }
                    var lastPost = 0L
                    engine.upload(tmp, remote, { d, t ->
                        val now = System.currentTimeMillis()
                        if (now - lastPost >= 150) {
                            lastPost = now
                            ui { tvTransferStatus.text = activity.getString(R.string.client_uploading, name, progressText(d, t)) }
                        }
                    }) { false }
                    ok++
                } catch (t: Throwable) {
                    lastError = "${t.message ?: t.javaClass.simpleName}"
                } finally {
                    tmp.delete()
                }
            }
            val list = runCatching { engine.list(currentPath) }.getOrNull()
            ui {
                busy = false
                tvTransferStatus.visibility = View.GONE
                if (list != null) { files = list; renderFiles() }
                if (lastError != null) {
                    toast(activity.getString(R.string.client_upload_partial, ok, uris.size, lastError!!))
                } else {
                    toast(activity.getString(R.string.client_upload_multi_done, ok))
                }
            }
        }
    }
    private fun queryDisplayName(uri: Uri): String? {
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun askText(titleRes: Int, hintRes: Int, initial: String, onOk: (String) -> Unit) {
        val et = EditText(activity).apply {
            hint = activity.getString(hintRes)
            setText(initial)
            setSelection(initial.length)
        }
        val box = LinearLayout(activity).apply {
            setPadding(56, 16, 56, 0)
            addView(et)
        }
        AlertDialog.Builder(activity)
            .setTitle(titleRes)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> onOk(et.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askMkdir() {
        if (guardBusy()) return
        askText(R.string.client_mkdir_title, R.string.client_mkdir_hint, "") { name ->
            if (name.isEmpty()) return@askText
            runOp { engine.mkdir(childPath(name)) }
        }
    }

    private fun askRename(f: RemoteFile) {
        if (guardBusy()) return
        askText(R.string.client_rename_title, R.string.client_rename_hint, f.name) { newName ->
            if (newName.isEmpty() || newName == f.name) return@askText
            runOp { engine.rename(childPath(f.name), childPath(newName)) }
        }
    }

    private fun askDelete(f: RemoteFile) {
        if (guardBusy()) return
        AlertDialog.Builder(activity)
            .setTitle(R.string.client_confirm_delete_title)
            .setMessage(activity.getString(R.string.client_confirm_delete_msg, f.name))
            .setPositiveButton(R.string.client_delete) { _, _ -> runOp { engine.delete(childPath(f.name), f.isDirectory) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 执行一个会改变远端目录的操作，完成后自动刷新列表。 */
    private fun runOp(op: () -> Unit) {
        if (guardBusy()) return
        busy = true
        io.execute {
            try {
                op()
                val list = engine.list(currentPath)
                ui {
                    busy = false
                    files = list
                    renderFiles()
                }
            } catch (t: Throwable) {
                ui {
                    busy = false
                    toast(t.message ?: activity.getString(R.string.client_op_failed))
                }
            }
        }
    }

    // ================= 生命周期 =================

    fun close() {
        io.execute { runCatching { ftpEngine.disconnect() }
        runCatching { sftpEngine.disconnect() } }
        io.shutdown()
        uiHandler.removeCallbacksAndMessages(null)
    }

    private fun ui(block: () -> Unit) {
        uiHandler.post { if (!activity.isFinishing && !activity.isDestroyed) block() }
    }

    private fun toast(msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }
}





