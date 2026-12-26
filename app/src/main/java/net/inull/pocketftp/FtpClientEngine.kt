package net.inull.pocketftp

import java.io.File

/** 远端目录项（客户端视角）。 */
data class RemoteFile(
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long,
)

/** 客户端操作失败；[replyCode] 为 FTP 应答码（无应答时为 -1）。 */
class FtpEngineException(message: String, val replyCode: Int = -1) : Exception(message)

/**
 * 客户端引擎抽象：阻塞式 API，调用方负责放到 IO 线程。
 * 现在只有明文 FTP 实现 [CommonsNetFtpClient]；以后要加 FTPS/SFTP 只增实现，不动界面。
 */
interface FtpClientEngine {

    val isConnected: Boolean

    /** 连接并登录；[password] 由调用方从 [SiteStore] 取出或让用户输入。 */
    fun connect(site: Site, password: String)

    fun disconnect()

    /** 列出 [path] 下的条目（不含 . 和 ..），目录在前、名称排序。 */
    fun list(path: String): List<RemoteFile>

    fun download(
        remotePath: String,
        localFile: File,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    )

    fun upload(
        localFile: File,
        remotePath: String,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    )

    fun mkdir(path: String)

    fun rename(fromPath: String, toPath: String)

    fun delete(path: String, isDirectory: Boolean)
}
