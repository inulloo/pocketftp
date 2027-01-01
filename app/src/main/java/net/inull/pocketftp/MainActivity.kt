package net.inull.pocketftp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.io.File
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.tabs.TabLayout

/** Android 17（API 37）本地网络保护权限名；编译 SDK 未含常量时用字面量。 */
private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

/**
 * 单页配置 + 启停 FTP 服务（薄 UI 层）。
 *
 * 只做三件事：绑定视图、把用户操作转成事件、按 [FtpServerManager.Snapshot] 渲染。
 * 配置读写交给 [ConfigStore]，校验交给 [ConfigValidator]，网络枚举交给 [NetworkSource]，
 * 系统权限与设置页交给 [SystemCapabilities]，对话框交给 [Dialogs]。
 *
 * 约定：服务运行中禁止修改配置（输入控件整体置灰），改完再重启服务才生效。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var spNetwork: Spinner
    private lateinit var etPort: EditText
    private lateinit var etMaxConnections: EditText
    private lateinit var etWelcome: EditText
    private lateinit var etRoot: EditText
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var cbAnonymous: CheckBox
    private lateinit var cardPermissions: MaterialCardView
    private lateinit var tvPermissions: TextView
    private lateinit var tvPermissionsEdit: TextView

    private lateinit var btnToggle: Button
    private lateinit var btnChooseRoot: Button
    private lateinit var btnAllFiles: Button
    private lateinit var btnMore: TextView
    private lateinit var tvKeepAlive: TextView
    private lateinit var cbKeepScreenOn: CheckBox

    /** 顶部“存储权限未授予”红字提示。 */
    private lateinit var tvStoragePerm: TextView

    /** 当前权限勾选状态（内存态，点“确定”后进入配置）。 */
    private var permissions = FtpPermissions()

    private lateinit var store: ConfigStore

    /** 顶部“网络/访问地址”下拉框的绑定器。 */
    private lateinit var networkPicker: NetworkPicker

    /** FTP CLIENT 选项卡与底部共享日志面板。 */
    private var clientTab: ClientTab? = null
    private var logPanel: LogPanel? = null

    /** 客户端“上传”用的系统文件选择器（支持多选）。 */
    private val uploadPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) clientTab?.onUploadPicked(uris)
        }

    /** 选择 SFTP 私钥文件（任意文件，读取 PEM/OpenSSH 文本）。 */
    private val keyPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                try {
                    val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: throw java.io.IOException(getString(R.string.site_err_key_read))
                    if (text.isBlank()) throw java.io.IOException(getString(R.string.site_err_key_read))
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "private key"
                    clientTab?.onKeyPicked(text, name)
                } catch (t: Throwable) {
                    toast(getString(R.string.site_err_key_read) + ": " + (t.message ?: t.javaClass.simpleName))
                }
            }
        }

    /** 服务状态回调：状态变化时刷新界面。 */
    private val stateListener: (FtpServerManager.Snapshot) -> Unit = { render(it) }

    /** Android 13+ 通知权限请求器；拒绝也不阻塞前台服务（通知会静默）。 */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** 等本地网络权限授予后再继续启动。 */
    private var pendingStartAfterLocalNet = false

    /** Android 17（API 37）起，访问局域网（包括监听端口接收外部连接）需要运行时权限 ACCESS_LOCAL_NETWORK。 */
    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                toast(getString(R.string.local_network_granted))
                if (pendingStartAfterLocalNet) {
                    pendingStartAfterLocalNet = false
                    startServer()
                }
            } else {
                pendingStartAfterLocalNet = false
                toast(getString(R.string.local_network_denied))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 应用内语言：系统 per-app locale 在部分 ROM/重装后不保留，这里用私有偏好兜底恢复
        val savedLang = getSharedPreferences("app_prefs", MODE_PRIVATE).getString("lang", null)
        if (savedLang != null && AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore('-').lowercase() != savedLang.substringBefore('-')) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(savedLang))
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        store = ConfigStore(this)
        bindViews()
        networkPicker = NetworkPicker(this, spNetwork, store)
        loadConfigIntoViews()
        wireActions()
        ensureNotificationPermission()
        FtpServerManager.addListener(stateListener)
        setupTabs()
    }

    override fun onDestroy() {
        FtpServerManager.removeListener(stateListener)
        clientTab?.close()
        clientTab = null
        ServerLogBridge.detach()
        super.onDestroy()
    }

    /** 初始化「FTP SERVER / FTP CLIENT」两个选项卡、客户端页与底部日志面板。 */
    private fun setupTabs() {
        val tabMode: TabLayout = findViewById(R.id.tabMode)
        ServerLogBridge.attach()
        logPanel = LogPanel(this)
        clientTab = ClientTab(
            this,
            SiteStore(this),
            CommonsNetFtpClient(),
            SftpClientEngine(File(filesDir, "known_hosts")),
            {
                try {
                    uploadPicker.launch(arrayOf("*/*"))
                } catch (t: Throwable) {
                    toast(getString(R.string.client_transfer_failed, t.message ?: "无法打开文件选择器"))
                }
            },
            {
                try {
                    keyPicker.launch(arrayOf("*/*"))
                } catch (t: Throwable) {
                    toast(getString(R.string.site_err_key_read) + ": " + (t.message ?: t.javaClass.simpleName))
                }
            },
        )
        tabMode.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                showTab(tab.position)
                // 记住用户停留的 Tab：切语言等导致 Activity 重建时保持在同一页
                getSharedPreferences("app_prefs", MODE_PRIVATE).edit().putInt("tab", tab.position).apply()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        // 恢复上次停留的 Tab（首次安装默认 0 = 服务端）
        val savedTab = getSharedPreferences("app_prefs", MODE_PRIVATE).getInt("tab", 0).coerceIn(0, 1)
        tabMode.getTabAt(savedTab)?.select()
        showTab(savedTab)
    }

    /** 只切换可见性，不重建页面：切到客户端时服务端照常运行。 */
    private fun showTab(index: Int) {
        val serverVisible = index == 0
        findViewById<View>(R.id.serverScroll).visibility = if (serverVisible) View.VISIBLE else View.GONE
        findViewById<View>(R.id.clientPanel).visibility = if (serverVisible) View.GONE else View.VISIBLE
        // 客户端访问局域网/连接本机也需要该权限；切到客户端时主动申请
        if (!serverVisible) ensureLocalNetworkPermission()
    }

    override fun onResume() {
        super.onResume()
        if (pendingStartAfterLocalNet && hasLocalNetworkPermission()) {
            pendingStartAfterLocalNet = false
            startServer()
        }
        updateKeepAliveStatus()
        updateStorageWarning()
        networkPicker.refresh(currentPort(), editable = !isServerActive())
        // 以「勾选 + 服务在运行」为准重新同步屏幕常亮，避免状态漂移
        applyKeepScreenOn(cbKeepScreenOn.isChecked && isServerActive())
    }

    private fun bindViews() {
        tvStatus = findViewById(R.id.tvStatus)
        spNetwork = findViewById(R.id.spNetwork)
        etPort = findViewById(R.id.etPort)
        etMaxConnections = findViewById(R.id.etMaxConnections)
        etWelcome = findViewById(R.id.etWelcome)
        etRoot = findViewById(R.id.etRoot)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        cbAnonymous = findViewById(R.id.cbAnonymous)
        cardPermissions = findViewById(R.id.cardPermissions)
        tvPermissions = findViewById(R.id.tvPermissions)
        tvPermissionsEdit = findViewById(R.id.tvPermissionsEdit)
        btnToggle = findViewById(R.id.btnToggle)
        btnChooseRoot = findViewById(R.id.btnChooseRoot)
        btnAllFiles = findViewById(R.id.btnAllFiles)
        btnMore = findViewById(R.id.btnMore)
        tvKeepAlive = findViewById(R.id.tvKeepAlive)
        tvStoragePerm = findViewById(R.id.tvStoragePerm)
        cbKeepScreenOn = findViewById(R.id.cbKeepScreenOn)
    }

    /** 右上角 ⋮ 菜单：About / Language。 */
    private fun showMoreMenu() {
        val popup = androidx.appcompat.widget.PopupMenu(this, btnMore)
        popup.menu.add(0, 1, 0, R.string.menu_about)
        popup.menu.add(0, 2, 1, R.string.menu_language)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { Dialogs.about(this); true }
                2 -> { showLanguageDialog(); true }
                else -> false
            }
        }
        popup.show()
    }

    /** 语言选择对话框：简体中文 / English。切换由 AppCompat 持久化并自动重建界面。 */
    private fun showLanguageDialog() {
        val tags = arrayOf("zh-CN", "en")
        val labels = arrayOf(getString(R.string.language_zh), getString(R.string.language_en))
        val cur = AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore('-').lowercase()
        val selected = if (cur == "en") 1 else 0
        AlertDialog.Builder(this)
            .setTitle(R.string.language_title)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                dialog.dismiss()
                val tag = tags[which]
                getSharedPreferences("app_prefs", MODE_PRIVATE).edit().putString("lang", tag).commit()
                if (AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore('-').lowercase() != tag.substringBefore('-')) {
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
    /** 回填持久化配置；只有服务在运行时历史“保持亮屏”才立即生效。 */
    private fun loadConfigIntoViews() {
        val config = store.load()
        etPort.setText(config.port.toString())
        etMaxConnections.setText(config.maxConnections.toString())
        etWelcome.setText(config.welcome)
        etRoot.setText(config.rootPath)
        etUsername.setText(config.username)
        etPassword.setText(config.password)
        cbAnonymous.isChecked = config.anonymous
        cbKeepScreenOn.isChecked = config.keepScreenOn
        applyKeepScreenOn(config.keepScreenOn && isServerActive())
        permissions = config.permissions
        refreshPermissionSummary()
        updateFieldEnableState()
        updateStorageWarning()
        networkPicker.refresh(currentPort(), editable = !isServerActive())
        render(FtpServerManager.snapshot())
    }

    private fun wireActions() {
        // 运行/启动中→停止；其余（空闲、错误）→启动
        btnToggle.setOnClickListener {
            when (FtpServerManager.snapshot().state) {
                FtpServerManager.State.STARTING, FtpServerManager.State.RUNNING -> stopServer()
                FtpServerManager.State.STOPPING -> Unit
                else -> startServer()
            }
        }
        etPort.doAfterTextChanged { networkPicker.update(currentPort(), editable = !isServerActive()) }
        btnChooseRoot.setOnClickListener {
            Dialogs.rootChooser(this) { path -> etRoot.setText(path) }
        }
        btnAllFiles.setOnClickListener {
            if (SystemCapabilities.hasAllFilesAccess()) {
                toast(getString(R.string.all_files_granted))
            } else {
                openFirst(SystemCapabilities.allFilesAccessIntents(packageName))
            }
        }
        btnMore.setOnClickListener { showMoreMenu() }
        tvKeepAlive.setOnClickListener {
            Dialogs.keepAlive(
                activity = this,
                onBattery = { requestIgnoreBatteryOptimizations() },
                onOem = { openFirst(SystemCapabilities.oemAutostartIntents(packageName)) },
            )
        }
        cbAnonymous.setOnCheckedChangeListener { _, _ -> updateFieldEnableState() }
        cbKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            store.setKeepScreenOn(checked)
            applyKeepScreenOn(checked && isServerActive())
            if (FtpServerManager.snapshot().state == FtpServerManager.State.RUNNING) {
                startService(
                    Intent(this, FtpService::class.java)
                        .setAction(FtpService.ACTION_KEEP_SCREEN_ON)
                        .putExtra(FtpService.EXTRA_SCREEN_ON, checked)
                )
            }
        }
        cardPermissions.setOnClickListener {
            Dialogs.permissions(this, permissions) { updated ->
                permissions = updated
                refreshPermissionSummary()
            }
        }
    }

    /** 按服务快照刷新状态文案、按钮、控件可用性、权限配色与访问地址。 */
    private fun render(snapshot: FtpServerManager.Snapshot) {
        btnToggle.isEnabled = snapshot.state != FtpServerManager.State.STOPPING
        when (snapshot.state) {
            FtpServerManager.State.STOPPED -> {
                tvStatus.text = getString(R.string.status_stopped)
                btnToggle.text = getString(R.string.start_server)
                setInputsEnabled(true)
            }
            FtpServerManager.State.STARTING -> {
                tvStatus.text = getString(R.string.status_starting)
                btnToggle.text = getString(R.string.stop_server)
                setInputsEnabled(false)
            }
            FtpServerManager.State.RUNNING -> {
                tvStatus.text = if (snapshot.clients > 0) {
                    getString(R.string.status_running_clients, snapshot.clients)
                } else {
                    getString(R.string.status_running)
                }
                btnToggle.text = getString(R.string.stop_server)
                setInputsEnabled(false)
            }
            FtpServerManager.State.STOPPING -> {
                tvStatus.text = getString(R.string.status_stopping)
                btnToggle.text = getString(R.string.stop_server)
            }
            FtpServerManager.State.ERROR -> {
                val error = snapshot.error.orEmpty()
                tvStatus.text = if (error.startsWith(FtpServerManager.ERROR_PORT_IN_USE)) {
                    getString(R.string.error_port_in_use, snapshot.port)
                } else {
                    getString(R.string.status_error, error.ifEmpty { "unknown" })
                }
                btnToggle.text = getString(R.string.start_server)
                setInputsEnabled(true)
            }
        }
        val active = snapshot.state != FtpServerManager.State.STOPPED &&
            snapshot.state != FtpServerManager.State.ERROR
        updatePermissionCardTextColor(active)
        applyKeepScreenOn(active && cbKeepScreenOn.isChecked)
        val statusColor = when (snapshot.state) {
            FtpServerManager.State.RUNNING -> R.color.status_running
            FtpServerManager.State.STOPPED, FtpServerManager.State.ERROR -> R.color.status_stopped
            else -> null
        }
        if (statusColor != null) {
            tvStatus.setTextColor(ContextCompat.getColor(this, statusColor))
        } else {
            tvStatus.setTextColor(
                MaterialColors.getColor(tvStatus, com.google.android.material.R.attr.colorOnSurface),
            )
        }
        val port = if (snapshot.port > 0) snapshot.port else currentPort()
        networkPicker.update(port, editable = !isServerActive())
    }

    /** 服务未起时用输入框端口，避免地址区显示旧端口。 */
    private fun currentPort(): Int =
        etPort.text.toString().toIntOrNull() ?: FtpConfig.DEFAULT_PORT

    private fun updateKeepAliveStatus() {
        tvKeepAlive.setText(
            if (SystemCapabilities.isIgnoringBatteryOptimizations(this)) R.string.keepalive_ready
            else R.string.keepalive_need_setup
        )
    }

    /** 未授权时显示红字与授权按钮，已授权时一起隐藏。 */
    private fun updateStorageWarning() {
        val granted = SystemCapabilities.hasAllFilesAccess()
        tvStoragePerm.visibility = if (granted) View.GONE else View.VISIBLE
        btnAllFiles.visibility = if (granted) View.GONE else View.VISIBLE
    }

    /** 权限卡片文字颜色：服务活动时置灰（只读展示），否则正常色。 */
    private fun updatePermissionCardTextColor(active: Boolean) {
        val attr = if (active) {
            com.google.android.material.R.attr.colorOutline
        } else {
            com.google.android.material.R.attr.colorOnSurface
        }
        val color = MaterialColors.getColor(tvPermissions, attr)
        tvPermissions.setTextColor(color)
        tvPermissionsEdit.setTextColor(color)
    }

    /** 根据当前权限生成摘要文案：只读、若干项、或“无”。 */
    private fun refreshPermissionSummary() {
        if (permissions.readOnly) {
            tvPermissions.text = getString(R.string.permissions_summary_readonly)
            return
        }
        val enabled = mutableListOf<String>()
        if (permissions.allowUpload) enabled += getString(R.string.perm_upload)
        if (permissions.allowDownload) enabled += getString(R.string.perm_download)
        if (permissions.allowRename) enabled += getString(R.string.perm_rename)
        if (permissions.allowDelete) enabled += getString(R.string.perm_delete)
        if (permissions.allowMkdir) enabled += getString(R.string.perm_mkdir)
        tvPermissions.text = if (enabled.isEmpty()) {
            getString(R.string.permissions_summary_none)
        } else {
            enabled.joinToString(getString(R.string.list_separator))
        }
    }

    /** 匿名模式下禁用用户名/密码输入（服务运行中也禁用）。 */
    private fun updateFieldEnableState() {
        val running = isServerActive()
        val anonymous = cbAnonymous.isChecked
        etUsername.isEnabled = !running && !anonymous
        etPassword.isEnabled = !running && !anonymous
    }

    /** 批量启用/禁用配置控件；启用时按匿名状态重算账号字段。 */
    private fun setInputsEnabled(enabled: Boolean) {
        val controls: List<View> = listOf(
            etPort, etMaxConnections, etWelcome, etRoot, etUsername, etPassword, spNetwork,
            cbAnonymous, cardPermissions, btnChooseRoot, btnAllFiles,
        )
        controls.forEach { it.isEnabled = enabled }
        if (enabled) {
            updateFieldEnableState()
        }
    }

    private fun isServerActive(): Boolean {
        val state = FtpServerManager.snapshot().state
        return state == FtpServerManager.State.STARTING ||
            state == FtpServerManager.State.RUNNING ||
            state == FtpServerManager.State.STOPPING
    }

    /** 切换窗口常亮标志（只影响本界面可见期间；息屏后的锁由 [FtpService] 负责）。 */
    private fun applyKeepScreenOn(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** 启动前的保活提示：去设置 / 仍然启动 / 取消。 */
    private fun showKeepAliveGuard() {
        AlertDialog.Builder(this)
            .setTitle(R.string.keepalive_guard_title)
            .setMessage(R.string.keepalive_guard_message)
            .setPositiveButton(R.string.keepalive_guard_go) { dialog, _ ->
                dialog.dismiss()
                requestIgnoreBatteryOptimizations()
            }
            .setNegativeButton(R.string.keepalive_guard_start_anyway) { dialog, _ ->
                dialog.dismiss()
                startServer(forceStart = true)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    /** 校验输入、持久化配置并启动前台服务。 */
    private fun startServer(forceStart: Boolean = false) {
        if (!hasLocalNetworkPermission()) {
            pendingStartAfterLocalNet = true
            localNetworkPermissionLauncher.launch(LOCAL_NETWORK_PERMISSION)
            return
        }
        if (!forceStart && !SystemCapabilities.hasAllFilesAccess()) {
            toast(getString(R.string.storage_guard_toast))
            openFirst(SystemCapabilities.allFilesAccessIntents(packageName))
            return
        }
        if (!forceStart && !SystemCapabilities.isIgnoringBatteryOptimizations(this)) {
            showKeepAliveGuard()
            return
        }
        val username = etUsername.text.toString().trim()
        when (
            val result = ConfigValidator.validate(
                portText = etPort.text.toString(),
                maxConnectionsText = etMaxConnections.text.toString(),
                rootText = etRoot.text.toString(),
                username = username,
                anonymous = cbAnonymous.isChecked,
            )
        ) {
            is ConfigValidation.Invalid -> toast(validationMessage(result.error))
            is ConfigValidation.Valid -> {
                val config = FtpConfig(
                    port = result.port,
                    maxConnections = result.maxConnections,
                    anonymous = cbAnonymous.isChecked,
                    username = username,
                    password = etPassword.text.toString(),
                    welcome = etWelcome.text.toString().trim(),
                    rootPath = result.rootPath,
                    permissions = permissions,
                    keepScreenOn = cbKeepScreenOn.isChecked,
                    bindAddress = networkPicker.selectedIp().orEmpty(),
                )
                store.save(config)
                networkPicker.update(result.port, editable = false)
                try {
                    FtpService.start(this)
                } catch (t: Throwable) {
                    // 悬浮窗/后台启动受限等场景：明确提示而不是静默失败
                    toast(getString(R.string.error_start_service, t.message ?: t.javaClass.simpleName))
                }
            }
        }
    }

    private fun validationMessage(error: ConfigValidation.Error): String = when (error) {
        ConfigValidation.Error.PORT -> getString(R.string.error_invalid_port)
        ConfigValidation.Error.MAX_CONNECTIONS -> getString(R.string.error_invalid_max_connections)
        ConfigValidation.Error.ROOT_EMPTY -> getString(R.string.error_root_empty)
        ConfigValidation.Error.ROOT_UNAVAILABLE ->
            getString(R.string.error_root_unavailable, etRoot.text.toString().trim())
        ConfigValidation.Error.USERNAME_EMPTY -> getString(R.string.error_username_empty)
    }

    /** 停止服务：先停 FTP 再停前台服务（服务销毁时会再兜底停一次）。 */
    private fun stopServer() {
        FtpServerManager.stop()
        FtpService.stop(this)
    }

    /** 请求忽略电池优化；已授权则直接提示。 */
    private fun requestIgnoreBatteryOptimizations() {
        if (SystemCapabilities.isIgnoringBatteryOptimizations(this)) {
            toast(getString(R.string.keepalive_battery_granted))
            return
        }
        openFirst(SystemCapabilities.batteryOptimizationIntents(packageName))
    }

    /** 依次尝试启动系统页 Intent，全部失败才提示。 */
    private fun openFirst(intents: List<Intent>) {
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // 该 ROM 无此页面，继续尝试下一个
            }
        }
        toast(getString(R.string.error_open_settings))
    }

    private fun hasLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(this, LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun ensureLocalNetworkPermission() {
        if (!hasLocalNetworkPermission()) {
            localNetworkPermissionLauncher.launch(LOCAL_NETWORK_PERMISSION)
        }
    }

    /** Android 13+ 主动申请通知权限（前台服务通知需要）。 */
    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}








