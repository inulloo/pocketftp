package net.inull.pocketftp

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.apache.ftpserver.FtpServer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * FTP 服务的进程内状态机：STARTING → RUNNING → STOPPING → STOPPED / ERROR。
 *
 * 为什么需要它：FtpServer 的启动/停止是阻塞操作，不能放在主线程；而界面需要实时
 * 反映“启动中/运行中/停止中/出错”。这里把状态收敛到单例，所有变化统一切回主线程通知 UI。
 */
object FtpServerManager {

    /** 服务状态枚举。 */
    enum class State { STOPPED, STARTING, RUNNING, STOPPING, ERROR }

    /** 端口占用的错误前缀；界面据此换成本地化文案。 */
    const val ERROR_PORT_IN_USE = "PORT_IN_USE"

    /**
     * 状态快照，供界面一次性读取。
     *
     * @property state 当前状态
     * @property port 当前（或最近一次）使用的端口，0 表示未知
     * @property error 启动失败原因，仅在 [State.ERROR] 时非空
     */
    data class Snapshot(
        val state: State = State.STOPPED,
        val port: Int = 0,
        val error: String? = null,
        /** 当前在线连接数（含未登录连接）。 */
        val clients: Int = 0,
        /** 正在传输的文件名；空闲时为 null。 */
        val transferName: String? = null,
        /** 正在传输的方向：true 上传、false 下载。 */
        val transferUploading: Boolean = false,
    )

    /** 主线程 Handler：所有回调都在主线程执行。 */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 监听器列表；用写时复制避免遍历时并发修改。 */
    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()

    @Volatile
    private var current = Snapshot()
        private set

    /** 当前运行的 FtpServer 实例；非 RUNNING 时为 null。 */
    @Volatile
    private var server: FtpServer? = null

    /**
     * 启动服务（幂等）。
     *
     * 已在启动/运行/停止流程中时直接返回，避免重复 start 造成端口占用。
     * 真正的构建与 start 放在后台线程，完成后通过 [publish] 通知。
     *
     * @param config 本次启动使用的配置
     */
    @Synchronized
    fun start(config: FtpConfig) {
        if (current.state == State.STARTING ||
            current.state == State.RUNNING ||
            current.state == State.STOPPING
        ) {
            return
        }
        publish(Snapshot(State.STARTING, config.port))
        Thread({
            if (!PortGuard.isAvailable(config.port, config.bindAddress)) {
                publish(Snapshot(State.ERROR, config.port, "${ERROR_PORT_IN_USE}:${config.port}"))
                return@Thread
            }
            val monitor = TransferMonitor { count, name, uploading ->
                publish(
                    current.copy(
                        clients = count,
                        transferName = name,
                        transferUploading = uploading,
                    )
                )
            }
            try {
                val built = FtpServerBuilder.build(config, monitor)
                built.start()
                server = built
                publish(Snapshot(State.RUNNING, config.port))
            } catch (t: Throwable) {
                // 端口占用、权限异常等都在这里收敛成 ERROR，附上可读原因
                server = null
                publish(Snapshot(State.ERROR, config.port, t.message ?: t.javaClass.simpleName))
            }
        }, "ftp-server-start").start()
    }

    /**
     * 停止服务（幂等）。
     *
     * 没有运行中的实例时直接回到 STOPPED；stop 本身可能阻塞，放到后台线程执行。
     */
    @Synchronized
    fun stop() {
        val running = server
        if (running == null) {
            // 启动失败（ERROR）时保留错误供界面展示；其余情况回到 STOPPED
            if (current.state != State.ERROR) publish(Snapshot())
            return
        }
        publish(Snapshot(State.STOPPING, current.port))
        Thread({
            try {
                running.stop()// 库内部 dispose 可能抛异常，不能让它杀掉进程
            } catch (_: Throwable) {
                // 忽略：服务对象已不可用，下面统一回到 STOPPED
            } finally {
                // 无论 stop 是否抛异常，都要清空引用；ERROR 保留以便界面显示失败原因
                server = null
                if (current.state != State.ERROR) publish(Snapshot())
            }
        }, "ftp-server-stop").start()
    }

    /** 读取当前状态快照（线程安全，可在任意线程调用）。 */
    fun snapshot(): Snapshot = current

    /**
     * 注册状态监听器，注册时立即回调一次当前状态。
     *
     * @param listener 状态变化回调（主线程执行）
     */
    fun addListener(listener: (Snapshot) -> Unit) {
        listeners.add(listener)
        listener(current)
    }

    /** 注销状态监听器；界面销毁时必须调用，避免泄漏。 */
    fun removeListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * 更新状态并异步通知所有监听器。
     *
     * @param next 新状态快照
     */
    private fun publish(next: Snapshot) {
        current = next
        mainHandler.post {
            listeners.forEach { it(next) }
        }
    }
}






