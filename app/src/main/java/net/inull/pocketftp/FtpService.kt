package net.inull.pocketftp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * 前台服务：真正持有 FTP 服务实例，保证应用退到后台/息屏后仍可传输。
 *
 * 职责：
 * - 前台通知（避免被系统低内存回收）；
 * - 持 `PARTIAL_WAKE_LOCK`（保 CPU）、`WifiLock`（保 Wi-Fi）、可选 `SCREEN_BRIGHT_WAKE_LOCK`（保持亮屏）；
 * - 收到启动命令时从磁盘读配置并交给 [FtpServerManager]；
 * - `onTaskRemoved` 尝试自拉起，`START_STICKY` 兜底。
 */
class FtpService : Service() {

    /** CPU 唤醒锁：保证息屏后仍有 CPU 时间处理网络。 */
    private var wakeLock: PowerManager.WakeLock? = null

    /** Wi-Fi 锁：避免省电模式降低 Wi-Fi 吞吐/休眠。 */
    private var wifiLock: WifiManager.WifiLock? = null

    /** 屏幕常亮锁（best-effort，仅在用户勾选“保持亮屏”时持有）。 */
    private var screenLock: PowerManager.WakeLock? = null

    /** 是否已由 [FtpServerManager] 启动 FTP。为 false 时说明本实例只是个“空壳”，不应持锁。 */
    private var ftpRunning = false

    /** 状态监听：运行中把在线人数/传输文件刷进常驻通知；启动失败则撤下通知。 */
    private val stateListener: (FtpServerManager.Snapshot) -> Unit = { snapshot ->
        if (ftpRunning) {
            updateNotification(snapshot)
            if (snapshot.state == FtpServerManager.State.ERROR) {
                // 启动失败：不保留常驻通知，用 Toast 告知原因；界面同步显示错误
                ftpRunning = false
                applyScreenLock(false)
                cancelNotification()
                Toast.makeText(this, errorText(snapshot), Toast.LENGTH_LONG).show()
                stopSelf()
            }
        }
    }

    /** 注册状态监听（服务创建时一次）。 */
    override fun onCreate() {
        super.onCreate()
        FtpServerManager.addListener(stateListener)
    }

    /** 该服务不提供绑定。 */
    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 服务入口，按 action 分派：
     * - [ACTION_KEEP_SCREEN_ON]：运行中只调整屏幕锁；未运行则直接退出，避免留下只持锁的僵尸服务；
     * - [ACTION_STOP]：停 FTP、释放屏幕锁、结束自身；
     * - 其余（含 null）：正常启动流程。
     *
     * @return START_STICKY 以便被系统回收后重建
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_KEEP_SCREEN_ON) {
            if (!ftpRunning) {
                // 服务没在提供 FTP 时收到这条命令：不要被拉起成一个只持锁的僵尸服务
                applyScreenLock(false)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            applyScreenLock(intent.getBooleanExtra(EXTRA_SCREEN_ON, false))
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            ftpRunning = false
            applyScreenLock(false)
            FtpServerManager.stop()
            cancelNotification()
            stopSelf()
            return START_NOT_STICKY
        }
        // 正常启动：先转前台，再上锁、读配置、启动 FTP
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        acquireWakeLock()
        acquireWifiLock()
        val config = ConfigStore(this).load()
        applyScreenLock(config.keepScreenOn)
        FtpServerManager.start(config)
        ftpRunning = true
        // 被系统回收后尝试重启，避免息屏期间静默退出
        return START_STICKY
    }

    /** 任务卡上划后，MIUI 等系统可能连带清理服务；尝试自拉起一次。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        try {
            ContextCompat.startForegroundService(this, Intent(this, FtpService::class.java))
        } catch (_: Exception) {
            // 后台启动受限时忽略，交由 START_STICKY 兜底
        }
        super.onTaskRemoved(rootIntent)
    }

    /** 服务销毁：停 FTP 并释放全部锁，防止资源泄漏（尤其是屏幕锁）。 */
    override fun onDestroy() {
        FtpServerManager.removeListener(stateListener)
        cancelNotification()
        FtpServerManager.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        screenLock?.let { if (it.isHeld) it.release() }
        screenLock = null
        super.onDestroy()
    }

    /** 构建常驻通知：点击回到界面，附“停止”动作。 */
    private fun buildNotification(
        snapshot: FtpServerManager.Snapshot = FtpServerManager.snapshot(),
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, FtpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(
                when (snapshot.state) {
                    FtpServerManager.State.STARTING -> getString(R.string.notification_title_starting)
                    FtpServerManager.State.ERROR -> getString(R.string.notification_title_error)
                    else -> getString(R.string.notification_title)
                }
            )
            .setContentText(statusText(snapshot))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.notification_stop), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    /** 通知正文：有传输优先显示文件，其次在线人数，最后是默认文案。 */
    private fun statusText(snapshot: FtpServerManager.Snapshot): String {
        val name = snapshot.transferName
        val direction = if (snapshot.transferUploading) {
            R.string.transfer_upload
        } else {
            R.string.transfer_download
        }
        return when {
            snapshot.state == FtpServerManager.State.STARTING ->
                getString(R.string.notification_text_starting)
            snapshot.state == FtpServerManager.State.ERROR -> errorText(snapshot)
            name != null && snapshot.clients > 0 -> getString(
                R.string.notification_text_transfer,
                snapshot.clients,
                getString(direction, name),
            )
            snapshot.clients > 0 -> getString(R.string.notification_text_clients, snapshot.clients)
            else -> getString(R.string.notification_text)
        }
    }

    /** 错误文案：端口占用走专用文案，其余原样透出。 */
    private fun errorText(snapshot: FtpServerManager.Snapshot): String {
        val error = snapshot.error ?: return getString(R.string.notification_text)
        return if (error.startsWith(FtpServerManager.ERROR_PORT_IN_USE)) {
            getString(R.string.error_port_in_use, snapshot.port)
        } else {
            getString(R.string.status_error, error)
        }
    }

    /**
     * 撤下常驻通知。
     *
     * 运行中更新走 `NotificationManager.notify()`，这会把前台通知退化成普通通知；
     * 仅靠 `stopSelf()` 系统不会回收，必须显式退前台并按 id 取消。
     */
    private fun cancelNotification() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
    }

    /** 运行中刷新常驻通知（人数/文件名变化时调用）。 */
    private fun updateNotification(snapshot: FtpServerManager.Snapshot) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    /** 创建低优先级通知渠道（API 26+ 必需）。 */
    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    /** 获取或续持 CPU 唤醒锁（幂等）。 */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketftp:server")
            .apply { acquire() }
    }

    /** 息屏后保持 Wi-Fi 全速，避免省电模式带来的高延迟/断流。 */
    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // API 29+ 用低延迟模式，更贴合“本地传输”场景
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifi.createWifiLock(mode, "pocketftp:wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    /**
     * 保持屏幕常亮。注意：Android 只允许“保持已点亮的屏幕不熄灭”，
     * 应用无法把已经黑屏的屏幕重新点亮，所以这是 best-effort。
     *
     * @param enabled true 获取/续持屏幕锁；false 立即释放
     */
    @Suppress("DEPRECATION")
    private fun applyScreenLock(enabled: Boolean) {
        if (enabled) {
            if (screenLock?.isHeld == true) return
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            screenLock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "pocketftp:screen")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
        } else {
            screenLock?.let { if (it.isHeld) it.release() }
            screenLock = null
        }
    }

    companion object {
        private const val CHANNEL_ID = "ftp_server"
        private const val NOTIFICATION_ID = 1

        /** 通知栏“停止”动作。 */
        const val ACTION_STOP = "net.inull.pocketftp.action.STOP"

        /** 运行期调整“保持亮屏”的动作（不重启服务）。 */
        const val ACTION_KEEP_SCREEN_ON = "net.inull.pocketftp.action.KEEP_SCREEN_ON"

        /** [ACTION_KEEP_SCREEN_ON] 使用的布尔附加值。 */
        const val EXTRA_SCREEN_ON = "screen_on"

        /** 启动前台服务（对应 onStartCommand 的正常分支）。 */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, FtpService::class.java)
            )
        }

        /** 停止前台服务（由 onDestroy 收尾并释放锁）。 */
        fun stop(context: Context) {
            context.stopService(Intent(context, FtpService::class.java))
        }
    }
}





