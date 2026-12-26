package net.inull.pocketftp

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 基于 Apache Commons Net [FTPClient] 的明文 FTP 实现（被动模式）。
 * 所有方法同步阻塞；日志通过 [FtpLog.client] 写入（PASS 自动打码）。
 */
class CommonsNetFtpClient(
    private val engineFactory: () -> FTPClient = { FTPClient() },
) : FtpClientEngine {

    private var ftp: FTPClient? = null

    override val isConnected: Boolean
        get() = ftp?.isConnected == true

    override fun connect(site: Site, password: String) {
        disconnect()
        val client = engineFactory()
        try {
            client.controlEncoding = site.charset.ifBlank { "UTF-8" }
            client.connectTimeout = CONNECT_TIMEOUT_MS
            client.defaultTimeout = CONNECT_TIMEOUT_MS
            client.setDataTimeout(DATA_TIMEOUT_MS)
            FtpLog.client("→ CONNECT ${site.host}:${site.port}（${site.user}）")
            client.connect(site.host, site.port)
            if (!FTPReply.isPositiveCompletion(client.replyCode)) {
                throw FtpEngineException("连接被拒绝：${client.replyString?.trim().orEmpty()}", client.replyCode)
            }
            val user = site.user.ifBlank { "anonymous" }
            val pwd = if (user.equals("anonymous", true)) password.ifEmpty { "anonymous@" } else password
            FtpLog.client("→ USER $user")
            val ok = client.login(user, pwd)
            if (!ok) {
                val code = client.replyCode
                val msg = if (code == 530) "登录失败：账号或密码错误（530）" else "登录失败：${client.replyString?.trim().orEmpty()}"
                throw FtpEngineException(msg, code)
            }
            FtpLog.client("← 230 登录成功", FtpLog.Level.OK)
            client.enterLocalPassiveMode()
            client.setFileType(FTP.BINARY_FILE_TYPE)
            ftp = client
        } catch (e: FtpEngineException) {
            FtpLog.client("连接失败：${e.message}", FtpLog.Level.ERROR)
            runCatching { client.disconnect() }
            throw e
        } catch (e: Exception) {
            FtpLog.client("连接失败：${e.message ?: e.javaClass.simpleName}", FtpLog.Level.ERROR)
            runCatching { client.disconnect() }
            throw FtpEngineException("无法连接 ${site.host}:${site.port}（${e.message ?: "网络错误"}）")
        }
    }

    override fun disconnect() {
        val c = ftp ?: return
        ftp = null
        runCatching { if (c.isConnected) c.logout() }
        runCatching { if (c.isConnected) c.disconnect() }
        FtpLog.client("已断开连接", FtpLog.Level.WARN)
    }

    private fun requireClient(): FTPClient =
        ftp?.takeIf { it.isConnected } ?: throw FtpEngineException("尚未连接")

    override fun list(path: String): List<RemoteFile> {
        val c = requireClient()
        FtpLog.client("→ LIST $path")
        val files: Array<FTPFile>? = c.listFiles(path)
        if (files == null) {
            val msg = "无法读取目录 ${path}：${c.replyString?.trim().orEmpty()}"
            FtpLog.client(msg, FtpLog.Level.ERROR)
            throw FtpEngineException(msg, c.replyCode)
        }
        val list = files
            .filter { it.name != "." && it.name != ".." }
            .map {
                RemoteFile(
                    name = it.name,
                    isDirectory = it.isDirectory,
                    size = if (it.isDirectory) 0L else it.size,
                    modified = it.timestamp?.timeInMillis ?: 0L,
                )
            }
            .sortedWith(compareBy<RemoteFile> { !it.isDirectory }.thenBy { it.name.lowercase() })
        FtpLog.client("← 共 ${list.size} 项")
        return list
    }

    override fun download(
        remotePath: String,
        localFile: File,
        onProgress: (Long, Long) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val c = requireClient()
        localFile.parentFile?.mkdirs()
        FtpLog.client("→ RETR $remotePath")
        val input = c.retrieveFileStream(remotePath)
            ?: throw FtpEngineException("下载失败：${c.replyString?.trim().orEmpty()}", c.replyCode)
        val total = c.listFiles(remotePath)?.firstOrNull()?.size ?: -1L
        var done = 0L
        try {
            input.use { ins ->
                FileOutputStream(localFile).use { out ->
                    val buf = ByteArray(BUF)
                    while (true) {
                        if (cancelled()) throw IOException("已取消")
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            if (!c.completePendingCommand()) {
                throw FtpEngineException("下载未完成：${c.replyString?.trim().orEmpty()}", c.replyCode)
            }
        } catch (e: Exception) {
            runCatching { c.abort() }
            localFile.delete()
            FtpLog.client("下载失败 $remotePath：${e.message}", FtpLog.Level.ERROR)
            throw if (e is FtpEngineException) e else FtpEngineException("下载失败：${e.message}")
        }
        FtpLog.client("下载完成 $remotePath（${humanSize(done)}）", FtpLog.Level.OK)
    }

    override fun upload(
        localFile: File,
        remotePath: String,
        onProgress: (Long, Long) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val c = requireClient()
        FtpLog.client("→ STOR $remotePath")
        val out = c.storeFileStream(remotePath)
            ?: throw FtpEngineException("上传失败：${c.replyString?.trim().orEmpty()}", c.replyCode)
        val total = localFile.length()
        var done = 0L
        try {
            localFile.inputStream().use { ins ->
                out.use { os ->
                    val buf = ByteArray(BUF)
                    while (true) {
                        if (cancelled()) throw IOException("已取消")
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            if (!c.completePendingCommand()) {
                throw FtpEngineException("上传未完成：${c.replyString?.trim().orEmpty()}", c.replyCode)
            }
        } catch (e: Exception) {
            runCatching { c.abort() }
            FtpLog.client("上传失败 $remotePath：${e.message}", FtpLog.Level.ERROR)
            throw if (e is FtpEngineException) e else FtpEngineException("上传失败：${e.message}")
        }
        FtpLog.client("上传完成 $remotePath（${humanSize(done)}）", FtpLog.Level.OK)
    }

    override fun mkdir(path: String) {
        val c = requireClient()
        FtpLog.client("→ MKD $path")
        if (!c.makeDirectory(path)) {
            throw FtpEngineException("新建目录失败：${c.replyString?.trim().orEmpty()}", c.replyCode)
        }
        FtpLog.client("已新建目录 $path", FtpLog.Level.OK)
    }

    override fun rename(fromPath: String, toPath: String) {
        val c = requireClient()
        FtpLog.client("→ RNFR $fromPath → RNTO $toPath")
        if (!c.rename(fromPath, toPath)) {
            throw FtpEngineException("重命名失败：${c.replyString?.trim().orEmpty()}", c.replyCode)
        }
        FtpLog.client("已重命名 $fromPath → $toPath", FtpLog.Level.OK)
    }

    override fun delete(path: String, isDirectory: Boolean) {
        val c = requireClient()
        if (isDirectory) {
            FtpLog.client("→ RMD $path")
            if (!c.removeDirectory(path)) {
                throw FtpEngineException("删除目录失败：${c.replyString?.trim().orEmpty()}", c.replyCode)
            }
        } else {
            FtpLog.client("→ DELE $path")
            if (!c.deleteFile(path)) {
                throw FtpEngineException("删除失败：${c.replyString?.trim().orEmpty()}", c.replyCode)
            }
        }
        FtpLog.client("已删除 $path", FtpLog.Level.OK)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val DATA_TIMEOUT_MS = 30_000
        private const val BUF = 16 * 1024

        fun humanSize(bytes: Long): String = when {
            bytes < 0 -> "未知大小"
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
            else -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
        }
    }
}

