package net.inull.pocketftp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 进程级日志总线：服务端（[Source.SERVER]）与客户端（[Source.CLIENT]）共用。
 *
 * 只保留最近 [MAX_ENTRIES] 条（环形缓冲），通过 [entries] 暴露不可变快照。
 * 所有写入都可能来自 IO 线程，读取在主线程，故内部用 [lock] 同步。
 * 约定：口令（PASS 参数）在入库前必须经过 [maskPassword] 打码。
 */
object FtpLog {

    enum class Source { SERVER, CLIENT }

    enum class Level { INFO, OK, WARN, ERROR }

    data class Entry(
        val id: Long,
        val time: Long,
        val source: Source,
        val level: Level,
        val text: String,
    )

    const val MAX_ENTRIES = 500

    private val lock = Any()
    private val buffer = ArrayDeque<Entry>()
    private var seq = 0L
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val passPattern = Regex("(?i)\\b(PASS|PASSWORD|密码)(\\s+)(\\S+)")

    /** 把口令类片段替换成 ****；用于日志与错误消息落库前。 */
    fun maskPassword(text: String): String =
        passPattern.replace(text) { m -> "${m.groupValues[1]}${m.groupValues[2]}****" }

    fun log(source: Source, level: Level, text: String) {
        val safe = maskPassword(text)
        synchronized(lock) {
            buffer.addLast(Entry(++seq, System.currentTimeMillis(), source, level, safe))
            while (buffer.size > MAX_ENTRIES) buffer.removeFirst()
            _entries.value = buffer.toList()
        }
    }

    fun server(text: String, level: Level = Level.INFO) = log(Source.SERVER, level, text)

    fun client(text: String, level: Level = Level.INFO) = log(Source.CLIENT, level, text)

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    fun formatTime(entry: Entry): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.time))
}

/**
 * 把 [FtpServerManager] 的状态/传输快照翻译成 SERVER 日志。
 * 不持有 Activity，随进程存活；MainActivity 创建时 attach、销毁时 detach。
 */
object ServerLogBridge {

    private var last: FtpServerManager.Snapshot? = null

    private val listener: (FtpServerManager.Snapshot) -> Unit = { s -> onSnapshot(s) }

    fun attach() {
        FtpServerManager.addListener(listener)
        last = null
        onSnapshot(FtpServerManager.snapshot())
    }

    fun detach() {
        FtpServerManager.removeListener(listener)
    }

    private fun onSnapshot(s: FtpServerManager.Snapshot) {
        val prev = last
        last = s
        if (prev == null) {
            if (s.state == FtpServerManager.State.RUNNING) {
                FtpLog.server("服务运行中（端口 ${s.port}，在线 ${s.clients} 人）", FtpLog.Level.OK)
            }
            return
        }
        if (prev.state != s.state) {
            when (s.state) {
                FtpServerManager.State.STARTING -> FtpLog.server("正在启动服务…")
                FtpServerManager.State.RUNNING ->
                    FtpLog.server("服务已启动，端口 ${s.port}，在线 ${s.clients} 人", FtpLog.Level.OK)
                FtpServerManager.State.STOPPING -> FtpLog.server("正在停止服务…")
                FtpServerManager.State.STOPPED -> FtpLog.server("服务已停止", FtpLog.Level.WARN)
                FtpServerManager.State.ERROR ->
                    FtpLog.server("服务启动失败：${s.error ?: "unknown"}", FtpLog.Level.ERROR)
            }
        }
        if (s.state == FtpServerManager.State.RUNNING && prev.clients != s.clients) {
            FtpLog.server("在线客户端：${s.clients} 人")
        }
        val prevTransfer = prev.transferName
        val nowTransfer = s.transferName
        if (nowTransfer != null && nowTransfer != prevTransfer) {
            val verb = if (s.transferUploading) "上传" else "下载"
            FtpLog.server("开始$verb：$nowTransfer")
        } else if (nowTransfer == null && prevTransfer != null) {
            FtpLog.server("传输结束：$prevTransfer", FtpLog.Level.OK)
        }
    }
}
