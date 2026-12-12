package net.inull.pocketftp

import org.apache.ftpserver.ftplet.DefaultFtplet
import org.apache.ftpserver.ftplet.FtpRequest
import org.apache.ftpserver.ftplet.FtpSession
import org.apache.ftpserver.ftplet.FtpletResult
import java.util.concurrent.atomic.AtomicInteger

/**
 * 连接与传输监视器：把“在线人数、正在传的文件”喂给界面和常驻通知。
 *
 * 为什么用 Ftplet：命令层只负责放行，统计属于横切关注点；Ftplet 是 FtpServer
 * 提供的钩子，能在不改协议实现的前提下拿到连接与上传/下载的开始结束事件。
 *
 * 线程说明：回调发生在 FTP 工作线程，[onChanged] 会被频繁调用，
 * 由 FtpServerManager 负责切主线程与去重。
 */
internal class TransferMonitor(
    private val onChanged: (clients: Int, name: String?, uploading: Boolean) -> Unit,
) : DefaultFtplet() {

    /** 当前在线连接数（含尚未登录的连接）。 */
    private val clients = AtomicInteger(0)

    /** 正在传输的文件名；空闲时为 null。 */
    private var transferName: String? = null

    /** 当前传输是上传还是下载；[transferName] 为 null 时无意义。 */
    private var transferUploading = false

    /** 新连接：人数 +1。 */
    override fun onConnect(session: FtpSession): FtpletResult {
        onChanged(clients.incrementAndGet(), transferName, transferUploading)
        return FtpletResult.DEFAULT
    }

    /** 断开：人数 -1，并清掉该会话可能残留的传输状态。 */
    override fun onDisconnect(session: FtpSession): FtpletResult {
        val left = clients.updateAndGet { if (it > 0) it - 1 else 0 }
        transferName = null
        transferUploading = false
        onChanged(left, null, false)
        return FtpletResult.DEFAULT
    }

    override fun onUploadStart(session: FtpSession, request: FtpRequest): FtpletResult =
        start(request, uploading = true)

    override fun onAppendStart(session: FtpSession, request: FtpRequest): FtpletResult =
        start(request, uploading = true)

    override fun onUploadUniqueStart(session: FtpSession, request: FtpRequest): FtpletResult =
        start(request, uploading = true)

    override fun onUploadEnd(session: FtpSession, request: FtpRequest): FtpletResult = end()

    override fun onAppendEnd(session: FtpSession, request: FtpRequest): FtpletResult = end()

    override fun onUploadUniqueEnd(session: FtpSession, request: FtpRequest): FtpletResult = end()

    override fun onDownloadStart(session: FtpSession, request: FtpRequest): FtpletResult =
        start(request, uploading = false)

    override fun onDownloadEnd(session: FtpSession, request: FtpRequest): FtpletResult = end()

    /** 记录传输开始；文件名取请求参数的最后一段，避免暴露完整路径。 */
    private fun start(request: FtpRequest, uploading: Boolean): FtpletResult {
        val name = request.argument
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: "?"
        transferName = name
        transferUploading = uploading
        onChanged(clients.get(), name, uploading)
        return FtpletResult.DEFAULT
    }

    /** 记录传输结束。 */
    private fun end(): FtpletResult {
        transferName = null
        transferUploading = false
        onChanged(clients.get(), null, false)
        return FtpletResult.DEFAULT
    }
}
