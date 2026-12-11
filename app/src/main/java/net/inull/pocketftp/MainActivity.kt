package net.inull.pocketftp

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * 单页配置 + 启停 FTP 服务。
 *
 * 界面职责：
 * - 端口/最大连接数/欢迎语/根目录/账号/匿名/权限/保持亮屏等配置项；
 * - 通过 [FtpConfig] 读写 SharedPreferences；
 * - 通过 [FtpService] 启停前台服务，并订阅 [FtpServerManager] 的状态刷新 UI；
 * - 提供权限、关于、开源许可、电池优化引导等对话框。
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

    /** 当前权限勾选状态（内存态，点“确定”后才写入配置）。 */
    private var permissions = FtpPermissions()

    private lateinit var btnToggle: Button
    private lateinit var btnChooseRoot: Button
    private lateinit var btnAllFiles: Button
    private lateinit var tvAbout: TextView
    private lateinit var tvKeepAlive: TextView
    private lateinit var cbKeepScreenOn: CheckBox

    /** 顶部“存储权限未授予”红字提示。 */
    private lateinit var tvStoragePerm: TextView

    /** 当前可用网络（网卡 + IPv4）：Wi‑Fi 在前，移动数据在后。 */
    private data class NetworkOption(val ifName: String, val ip: String)

    private var networkOptions: List<NetworkOption> = emptyList()

    /** 服务状态回调：状态变化时刷新界面。 */
    private val stateListener: (FtpServerManager.Snapshot) -> Unit = { render(it) }

    /** Android 13+ 通知权限请求器；拒绝也不阻塞前台服务（通知会静默）。 */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** 初始化界面：边到边显示、绑定控件、回填配置、挂事件、订阅服务状态。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        // 让内容避开状态栏/导航栏（edge-to-edge 下必须自行处理 insets）
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        bindViews()
        loadConfigIntoViews()
        wireActions()
        ensureNotificationPermission()
        FtpServerManager.addListener(stateListener)
    }

    /** 注销状态监听，避免 Activity 泄漏。 */
    override fun onDestroy() {
        FtpServerManager.removeListener(stateListener)
        super.onDestroy()
    }

    /** 每次回到前台刷新保活状态，并按真实服务状态重新同步屏幕常亮。 */
    override fun onResume() {
        super.onResume()
        updateKeepAliveStatus()
        updateStorageWarning()
        refreshNetworks()
        // 回到前台时以「勾选 + 服务在运行」为准重新同步屏幕常亮，避免状态漂移
        applyKeepScreenOn(cbKeepScreenOn.isChecked && isServerActive())
    }

    /** 后台保活：电池优化白名单 + 厂商设置引导。 */
    private fun showKeepAliveDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_keepalive, null)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.keepalive_dialog_title)
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()
        // 两个入口：系统电池优化白名单、厂商自启动/省电页面
        view.findViewById<TextView>(R.id.btnKeepAliveBattery).setOnClickListener {
            dialog.dismiss()
            requestIgnoreBatteryOptimizations()
        }
        view.findViewById<TextView>(R.id.btnKeepAliveOem).setOnClickListener {
            dialog.dismiss()
            openOemSettings()
        }
        dialog.show()
    }

    /** 查询本应用是否已在系统电池优化白名单中。 */
    private fun isIgnoringBatteryOptimizations(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        return power.isIgnoringBatteryOptimizations(packageName)
    }

    /** 刷新“后台保活”一行文案（已设置/未设置）。 */
    private fun updateKeepAliveStatus() {
        tvKeepAlive.setText(
            if (isIgnoringBatteryOptimizations()) R.string.keepalive_ready
            else R.string.keepalive_need_setup
        )
    }

    /** 请求忽略电池优化；已被授权则直接提示。 */
    private fun requestIgnoreBatteryOptimizations() {
        if (isIgnoringBatteryOptimizations()) {
            toast(getString(R.string.keepalive_battery_granted))
            return
        }
        // 优先直达本应用的白名单页，失败再退到列表页
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                toast(getString(R.string.error_open_settings))
            }
        }
    }

    /** 打开厂商（MIUI/HyperOS）自启动页，失败退到应用详情页。 */
    private fun openOemSettings() {
        val autostart = Intent().setComponent(
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity",
            )
        )
        try {
            startActivity(autostart)
            return
        } catch (_: Exception) {
            // 非 MIUI 或页面不存在，退回应用详情
        }
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            toast(getString(R.string.error_open_settings))
        }
    }

    /** 一次性绑定布局中的全部控件。 */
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
        tvAbout = findViewById(R.id.tvAbout)
        tvKeepAlive = findViewById(R.id.tvKeepAlive)
        tvStoragePerm = findViewById(R.id.tvStoragePerm)
        cbKeepScreenOn = findViewById(R.id.cbKeepScreenOn)
    }

    /**
     * 把持久化配置回填到控件，并按当前服务状态刷新摘要与渲染。
     *
     * 注意“保持亮屏”的恢复：只有当服务确实在运行时才立即生效，
     * 否则由 [render] 依据真实状态决定，避免界面一打开就误持锁。
     */
    private fun loadConfigIntoViews() {
        val config = FtpConfig.load(this)
        etPort.setText(config.port.toString())
        etMaxConnections.setText(config.maxConnections.toString())
        etWelcome.setText(config.welcome)
        etRoot.setText(config.rootPath)
        etUsername.setText(config.username)
        etPassword.setText(config.password)
        cbAnonymous.isChecked = config.anonymous
        cbKeepScreenOn.isChecked = config.keepScreenOn
        // 只有“服务已在运行”时，历史勾选值才允许立即生效；否则等 render() 按真实状态决定
        applyKeepScreenOn(config.keepScreenOn && isServerActive())
        permissions = config.permissions
        refreshPermissionSummary()
        updateFieldEnableState()
        updateStorageWarning()
        refreshNetworks()
        render(FtpServerManager.snapshot())
    }

    /** 挂接所有点击/勾选事件。 */
    private fun wireActions() {
        // 启停按钮：运行/启动中→停止；其余（空闲、错误）→启动
        btnToggle.setOnClickListener {
            val state = FtpServerManager.snapshot().state
            if (state == FtpServerManager.State.STARTING || state == FtpServerManager.State.RUNNING) {
                stopServer()
            } else if (state != FtpServerManager.State.STOPPING) {
                startServer()
            }
        }
        // 端口变化时同步刷新下拉项（下拉即地址，端口要跟着变）
        etPort.doAfterTextChanged { updateNetworkSpinner(currentPort()) }
        btnChooseRoot.setOnClickListener { showRootChooser() }
        btnAllFiles.setOnClickListener { openAllFilesAccessSettings() }
        tvAbout.setOnClickListener { showAboutDialog() }
        tvKeepAlive.setOnClickListener { showKeepAliveDialog() }
        // 勾选匿名会影响用户名/密码的可编辑性
        cbAnonymous.setOnCheckedChangeListener { _, _ -> updateFieldEnableState() }
        // 保持亮屏：立即写配置 + 同步窗口标志；服务运行中再通知服务调整锁
        cbKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            FtpConfig.setKeepScreenOn(this, checked)
            applyKeepScreenOn(checked && isServerActive())
            if (FtpServerManager.snapshot().state == FtpServerManager.State.RUNNING) {
                startService(
                    Intent(this, FtpService::class.java)
                        .setAction(FtpService.ACTION_KEEP_SCREEN_ON)
                        .putExtra(FtpService.EXTRA_SCREEN_ON, checked)
                )
            }
        }
        cardPermissions.setOnClickListener { showPermissionsDialog() }
    }

    /** 主界面只显示权限摘要，具体勾选放进对话框。 */
    private fun showPermissionsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_permissions, null)
        val readOnly = view.findViewById<CheckBox>(R.id.cbReadOnly)
        val upload = view.findViewById<CheckBox>(R.id.cbUpload)
        val download = view.findViewById<CheckBox>(R.id.cbDownload)
        val rename = view.findViewById<CheckBox>(R.id.cbRename)
        val delete = view.findViewById<CheckBox>(R.id.cbDelete)
        val mkdir = view.findViewById<CheckBox>(R.id.cbMkdir)

        // 回填当前状态
        readOnly.isChecked = permissions.readOnly
        upload.isChecked = permissions.allowUpload
        download.isChecked = permissions.allowDownload
        rename.isChecked = permissions.allowRename
        delete.isChecked = permissions.allowDelete
        mkdir.isChecked = permissions.allowMkdir

        /**
         * 只读模式联动：勾上只读则其余全部禁用并强制勾选“下载”。
         * 取消只读时恢复可编辑（但不自动勾选）。
         */
        fun syncDependents() {
            val ro = readOnly.isChecked
            listOf(upload, download, rename, delete, mkdir).forEach { it.isEnabled = !ro }
            if (ro) download.isChecked = true
        }
        readOnly.setOnCheckedChangeListener { _, _ -> syncDependents() }
        syncDependents()

        AlertDialog.Builder(this)
            .setTitle(R.string.permissions_dialog_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // 只读时忽略其余勾选值，直接从“只读”派生
                permissions = FtpPermissions(
                    readOnly = readOnly.isChecked,
                    allowUpload = upload.isChecked,
                    allowDownload = download.isChecked || readOnly.isChecked,
                    allowRename = rename.isChecked,
                    allowDelete = delete.isChecked,
                    allowMkdir = mkdir.isChecked,
                )
                refreshPermissionSummary()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 关于：版本、开发者、版权，并可进入开源许可。 */
    private fun showAboutDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_about, null)
        view.findViewById<TextView>(R.id.tvAboutVersion).text =
            getString(R.string.app_version_format, versionName())
        view.findViewById<TextView>(R.id.tvAboutDeveloper).text =
            getString(R.string.about_developer_format, getString(R.string.app_developer))
        // GitHub 地址：整行显示，只有 URL 片段可点（Linkify 打开浏览器）
        view.findViewById<TextView>(R.id.tvAboutGithub).apply {
            text = getString(R.string.about_github_format, getString(R.string.project_url))
            Linkify.addLinks(this, Linkify.WEB_URLS)
            movementMethod = LinkMovementMethod.getInstance()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.about_title)
            .setView(view)
            .setPositiveButton(R.string.open_source_licenses) { _, _ -> showLicensesDialog() }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    /** 开源许可：从 raw 资源读取全文，放进可滚动、可复制的对话框。 */
    private fun showLicensesDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_licenses, null)
        val text = resources.openRawResource(R.raw.licenses).bufferedReader().use { it.readText() }
        view.findViewById<TextView>(R.id.tvLicenses).text = text
        AlertDialog.Builder(this)
            .setTitle(R.string.open_source_licenses)
            .setView(view)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    /** 读取 versionName；取不到时显示占位符。 */
    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "—"
    } catch (e: PackageManager.NameNotFoundException) {
        "—"
    }

    /**
     * 权限卡片文字颜色：服务运行时置灰（表示只读展示），停止时正常色。
     *
     * @param active 服务是否处于启动/运行/停止中（非 STOPPED/ERROR）
     */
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
            enabled.joinToString("、")
        }
    }

    /** 匿名模式下禁用用户名/密码输入（服务运行中也禁用）。 */
    private fun updateFieldEnableState() {
        val running = FtpServerManager.snapshot().state != FtpServerManager.State.STOPPED &&
            FtpServerManager.snapshot().state != FtpServerManager.State.ERROR
        val anonymous = cbAnonymous.isChecked
        etUsername.isEnabled = !running && !anonymous
        etPassword.isEnabled = !running && !anonymous
    }

    /**
     * 批量启用/禁用配置控件。启用时还要按匿名状态重新计算账号字段。
     *
     * @param enabled true 表示服务已停止、允许编辑
     */
    private fun setInputsEnabled(enabled: Boolean) {
        val controls: List<View> = listOf(
            etPort, etMaxConnections, etWelcome, etRoot, etUsername, etPassword, spNetwork,
            cbAnonymous, cardPermissions,
            btnChooseRoot, btnAllFiles,
        )
        controls.forEach { it.isEnabled = enabled }
        if (enabled) {
            updateFieldEnableState()
        }
    }

    /** 主界面窗口保持常亮（仅在界面可见时有效）。 */
    @Suppress("DEPRECATION")
    private fun isServerActive(): Boolean {
        val state = FtpServerManager.snapshot().state
        return state == FtpServerManager.State.STARTING ||
            state == FtpServerManager.State.RUNNING ||
            state == FtpServerManager.State.STOPPING
    }

    /**
     * 切换窗口常亮标志。
     *
     * 只影响本界面可见期间；息屏后的常亮由 [FtpService] 的屏幕锁负责。
     */
    private fun applyKeepScreenOn(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** 是否已获得 MANAGE_EXTERNAL_STORAGE（所有文件访问）。 */
    private fun hasAllFilesAccess(): Boolean =
        android.os.Environment.isExternalStorageManager()

    /**
     * 依据存储权限状态切换授权区：未授权时显示红字与「授予所有文件访问权限」按钮，
     * 已授权时两者一起隐藏，把版面让给其他设置。
     */
    private fun updateStorageWarning() {
        val granted = hasAllFilesAccess()
        tvStoragePerm.visibility = if (granted) View.GONE else View.VISIBLE
        btnAllFiles.visibility = if (granted) View.GONE else View.VISIBLE
    }

    /**
     * 启动前的保活提示：未加入电池优化白名单时给出三选一
     * （去设置 / 仍然启动 / 取消）。
     */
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

    /**
     * 校验输入、持久化配置并启动前台服务。
     *
     * @param forceStart true 表示用户已确认“仍然启动”，跳过保活提示
     */
    private fun startServer(forceStart: Boolean = false) {
        // 存储权限前置检查：未授权时直接跳到系统「所有文件访问」页面
        if (!forceStart && !hasAllFilesAccess()) {
            toast(getString(R.string.storage_guard_toast))
            openAllFilesAccessSettings()
            return
        }
        // 保活前置检查（可在提示里选择强制启动）
        if (!forceStart && !isIgnoringBatteryOptimizations()) {
            showKeepAliveGuard()
            return
        }
        // 端口：1024–65535（避开特权端口，也用不到 0）
        val port = etPort.text.toString().trim().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            toast(getString(R.string.error_invalid_port))
            return
        }
        // 最大连接数：0 表示不限，负数非法
        val maxConnections = etMaxConnections.text.toString().trim().toIntOrNull() ?: 0
        if (maxConnections < 0) {
            toast(getString(R.string.error_invalid_max_connections))
            return
        }
        // 根目录：非空、可创建、且必须是目录
        val rootPath = etRoot.text.toString().trim()
        if (rootPath.isEmpty()) {
            toast(getString(R.string.error_root_empty))
            return
        }
        val root = File(rootPath)
        if (!root.exists() && !root.mkdirs()) {
            toast(getString(R.string.error_root_unavailable, rootPath))
            return
        }
        if (!root.isDirectory) {
            toast(getString(R.string.error_root_unavailable, rootPath))
            return
        }
        // 非匿名模式必须有用户名
        val username = etUsername.text.toString().trim()
        if (!cbAnonymous.isChecked && username.isEmpty()) {
            toast(getString(R.string.error_username_empty))
            return
        }

        // 组装并落盘配置（服务进程会重新读取，保证与界面一致）
        val config = FtpConfig(
            port = port,
            maxConnections = maxConnections,
            anonymous = cbAnonymous.isChecked,
            username = username,
            password = etPassword.text.toString(),
            welcome = etWelcome.text.toString().trim(),
            rootPath = root.absolutePath,
            permissions = permissions,
            keepScreenOn = cbKeepScreenOn.isChecked,
            bindAddress = selectedNetwork()?.ip.orEmpty(),
        )
        config.save(this)
        updateNetworkSpinner(port)
        try {
            FtpService.start(this)
        } catch (t: Throwable) {
            // 悬浮窗/后台启动受限等场景：明确提示而不是静默失败
            toast(getString(R.string.error_start_service, t.message ?: t.javaClass.simpleName))
        }
    }

    /** 停止服务：先停 FTP 再停前台服务（服务销毁时会再兜底停一次）。 */
    private fun stopServer() {
        FtpServerManager.stop()
        FtpService.stop(this)
    }

    /**
     * 按服务快照刷新界面：状态文案/颜色、按钮文案、控件可用性、权限卡片配色、访问地址。
     *
     * @param snapshot [FtpServerManager] 发布的状态快照
     */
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
                tvStatus.text = getString(R.string.status_running)
                btnToggle.text = getString(R.string.stop_server)
                setInputsEnabled(false)
            }

            FtpServerManager.State.STOPPING -> {
                tvStatus.text = getString(R.string.status_stopping)
                btnToggle.text = getString(R.string.stop_server)
            }

            FtpServerManager.State.ERROR -> {
                tvStatus.text = getString(R.string.status_error, snapshot.error ?: "unknown")
                btnToggle.text = getString(R.string.start_server)
                setInputsEnabled(true)
            }
        }
        val active = snapshot.state != FtpServerManager.State.STOPPED &&
            snapshot.state != FtpServerManager.State.ERROR
        updatePermissionCardTextColor(active)
        // 未运行时即使勾选也不保持屏幕常亮（服务已停，没有理由让屏幕不灭）
        applyKeepScreenOn(active && cbKeepScreenOn.isChecked)
        // 运行中绿色、停止/错误红色、其余（启动中/停止中）用默认前景色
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
        // 地址优先用服务真实端口；服务未起时用输入框值
        val port = if (snapshot.port > 0) {
            snapshot.port
        } else {
            etPort.text.toString().toIntOrNull() ?: FtpConfig.DEFAULT_PORT
        }
        updateNetworkSpinner(port)
    }

        /**
     * 重新枚举网络，并把“访问地址”下拉框刷新成当前可用地址。
     *
     * 下拉项本身就是地址（选择与显示合一）：
     *  - Wi‑Fi 排在最前，作为默认项；
     *  - 只有一个网络时只显示一项；
     *  - 没有网络时显示“未检测到网络”并禁用。
     *
     * 选中项写回配置，供服务进程启动监听时使用。
     */
    private fun refreshNetworks() {
        networkOptions = enumerateNetworks()
        if (networkOptions.isNotEmpty()) {
            val saved = FtpConfig.load(this).bindAddress
            val index = networkOptions.indexOfFirst { it.ip == saved }.coerceAtLeast(0)
            // 首次运行/网络变化后落盘默认项（Wi‑Fi 优先），服务进程据此绑定
            FtpConfig.setBindAddress(this, networkOptions[index].ip)
            spinnerIndex = index
        } else {
            spinnerIndex = 0
        }
        updateNetworkSpinner(currentPort())
    }

    /** 下拉框当前应选中的索引（重建适配器时保持选择）。 */
    private var spinnerIndex = 0

    /** 用“ftp://ip:port（网络类型）”作为下拉项，选择即显示。 */
    private fun updateNetworkSpinner(port: Int) {
        val labels = if (networkOptions.isEmpty()) {
            listOf(getString(R.string.address_unavailable))
        } else {
            networkOptions.map { option ->
                val suffix = when {
                    networkOptions.size == 1 -> ""
                    option.ifName.startsWith("wlan") -> "（${getString(R.string.network_wifi)}）"
                    else -> "（${getString(R.string.network_mobile)}）"
                }
                "ftp://${option.ip}:$port$suffix"
            }
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spNetwork.adapter = adapter
        spNetwork.isEnabled = networkOptions.isNotEmpty() && !isServerActive()
        if (networkOptions.isEmpty()) {
            spNetwork.setSelection(0, false)
            return
        }
        val index = spinnerIndex.coerceIn(0, networkOptions.size - 1)
        spNetwork.setSelection(index, false)
        spNetwork.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val option = networkOptions.getOrNull(position) ?: return
                spinnerIndex = position
                FtpConfig.setBindAddress(this@MainActivity, option.ip)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    /** 当前选中的网络；没有可选网络时返回 null（此时监听全部网卡）。 */
    private fun selectedNetwork(): NetworkOption? =
        networkOptions.getOrNull(spNetwork.selectedItemPosition)
/** 服务未起时用输入框端口，避免地址区显示旧端口。 */
    private fun currentPort(): Int =
        etPort.text.toString().toIntOrNull() ?: FtpConfig.DEFAULT_PORT

    /** 枚举本机 IPv4（排除回环/未启用网卡），按 Wi‑Fi 优先排序返回。 */
    private fun enumerateNetworks(): List<NetworkOption> {
        val result = mutableListOf<NetworkOption>()
        try {
            Collections.list(NetworkInterface.getNetworkInterfaces()).forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                Collections.list(nif.inetAddresses).forEach { address ->
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        address.hostAddress?.let { result.add(NetworkOption(nif.name, it)) }
                    }
                }
            }
        } catch (_: Exception) {
            // 权限或系统限制时忽略，界面显示“未检测到”
        }
        // 去重 + Wi‑Fi 优先 + 其余按接口名稳定排序
        return result.distinctBy { it.ifName to it.ip }
            .sortedWith(compareBy({ if (it.ifName.startsWith("wlan")) 0 else 1 }, { it.ifName }))
    }
    /** 选择根目录：内部存储、下载目录、应用外部目录、应用私有目录。 */
    private fun showRootChooser() {
        val candidates = mutableListOf<Pair<String, String>>()
        candidates.add(getString(R.string.root_internal) to Environment.getExternalStorageDirectory().absolutePath)
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.let {
            candidates.add(getString(R.string.root_downloads) to it.absolutePath)
        }
        getExternalFilesDir(null)?.let {
            candidates.add(getString(R.string.root_app_external) to it.absolutePath)
        }
        candidates.add(getString(R.string.root_app_private) to filesDir.absolutePath)
        val labels = candidates.map { "${it.first}\n${it.second}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_root)
            .setItems(labels) { _, which -> etRoot.setText(candidates[which].second) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 打开“所有文件访问权限”（Android 11+ 的 MANAGE_EXTERNAL_STORAGE）。 */
    private fun openAllFilesAccessSettings() {
        if (Environment.isExternalStorageManager()) {
            toast(getString(R.string.all_files_granted))
            return
        }
        // 优先直达本应用授权页，失败退到总列表页
        val appIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(appIntent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
                toast(getString(R.string.error_open_settings))
            }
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

    /** 统一的短提示。 */
    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}













