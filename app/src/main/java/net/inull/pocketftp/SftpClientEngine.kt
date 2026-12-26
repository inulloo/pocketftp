package net.inull.pocketftp

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SftpProgressMonitor
import com.jcraft.jsch.UserInfo
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * SFTP 客户端引擎：基于 JSch（com.github.mwiede:jsch）。
 *
 * - 支持口令认证与私钥文件认证（OpenSSH / PKCS#8，含口令保护的私钥）；
 * - 主机密钥采用 TOFU：[knownHostsFile] 记录 `host:port SHA256指纹`，首次自动信任并落盘，
 *   指纹变化直接拒绝连接；
 * - 阻塞式 API，与 [FtpClientEngine] 其余方法语义一致（错误统一抛 [FtpEngineException]）。
 */
class SftpClientEngine(private val knownHostsFile: File) : FtpClientEngine {

    private var session: Session? = null
    private var channel: ChannelSftp? = null

    override val isConnected: Boolean
        get() = session?.isConnected == true && channel?.isConnected == true

    /** 口令认证（[password] 为空表示无口令）。 */
    override fun connect(site: Site, password: String) = connectInternal(site, password, null, null)

    /** 私钥认证：[privateKeyText] 为私钥文件全文，[passphrase] 为私钥口令（可空）。 */
    fun connectWithKey(site: Site, privateKeyText: String, passphrase: String, keyPassword: String = "") =
        connectInternal(site, keyPassword, privateKeyText, passphrase)

    private fun connectInternal(site: Site, password: String, keyText: String?, passphrase: String?) {
        disconnect()
        val host = site.host
        val port = site.port
        FtpLog.client("→ CONNECT $host:$port (sftp, ${site.user.ifBlank { "anonymous" }})")
        try {
            val jsch = JSch()
            jsch.hostKeyRepository = TofuHostKeyRepository(knownHostsFile)
            if (keyText != null) {
                jsch.addIdentity("site_${site.id}", keyText.toByteArray(Charsets.UTF_8), null, passphrase?.toByteArray(Charsets.UTF_8))
                FtpLog.client("→ 使用私钥文件认证（${site.user}）")
            }
            val s = jsch.getSession(site.user, host, port)
            s.timeout = DATA_TIMEOUT_MS
            if (keyText == null) {
                s.setPassword(password)
            }
            // 口令与私钥两条路径都装一个“无人应答”的 UserInfo：JSch 在任何需要交互的场合（未知主机确认、口令提示等）
            // 得到明确的“否”而不是空指针；首次主机的信任由上面的 TofuHostKeyRepository.check() 直接完成。
            s.userInfo = object : UserInfo {
                override fun getPassphrase(): String? = passphrase?.takeIf { it.isNotEmpty() }
                override fun getPassword(): String? = null
                override fun promptPassword(message: String?): Boolean = false
                override fun promptPassphrase(message: String?): Boolean = false
                override fun promptYesNo(message: String?): Boolean = false
                override fun showMessage(message: String?) = Unit
            }
            s.connect(CONNECT_TIMEOUT_MS)
            session = s
            FtpLog.client("← SFTP 会话已建立")
            val c = s.openChannel("sftp") as ChannelSftp
            c.connect(CONNECT_TIMEOUT_MS)
            channel = c
            FtpLog.client("← SFTP 子系统就绪")
        } catch (e: Exception) {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
            channel = null
            session = null
            throw translate(e, "SFTP 连接失败")
        }
    }

    override fun disconnect() {
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        channel = null
        session = null
    }

    override fun list(path: String): List<RemoteFile> {
        val c = requireChannel()
        try {
            val entries = c.ls(path)
            val out = ArrayList<RemoteFile>()
            for (e in entries) {
                val n = e.filename
                if (n == "." || n == "..") continue
                val a: SftpATTRS = e.attrs
                out.add(RemoteFile(name = n, isDirectory = a.isDir, size = if (a.isDir) 0L else a.size, modified = a.mTime * 1000L))
            }
            FtpLog.client("← SFTP LIST $path，共 ${out.size} 项")
            return out
        } catch (e: Exception) {
            throw translate(e, "SFTP 列目录失败")
        }
    }

    override fun download(remotePath: String, localFile: File, onProgress: (Long, Long) -> Unit, cancelled: () -> Boolean) {
        val c = requireChannel()
        try {
            FtpLog.client("→ SFTP GET $remotePath")
            val monitor = ProgressMonitor(cancelled, onProgress)
            FileOutputStream(localFile).use { out ->
                c.get(remotePath, out, monitor)
            }
            FtpLog.client("← SFTP 下载完成 $remotePath")
        } catch (e: Exception) {
            runCatching { localFile.delete() }
            throw translate(e, "下载失败")
        }
    }

    override fun upload(localFile: File, remotePath: String, onProgress: (Long, Long) -> Unit, cancelled: () -> Boolean) {
        val c = requireChannel()
        try {
            FtpLog.client("→ SFTP PUT $remotePath")
            val monitor = ProgressMonitor(cancelled, onProgress)
            FileInputStream(localFile).use { ins ->
                c.put(ins, remotePath, monitor)
            }
            FtpLog.client("← SFTP 上传完成 $remotePath")
        } catch (e: Exception) {
            throw translate(e, "上传失败")
        }
    }

    override fun mkdir(path: String) {
        try {
            requireChannel().mkdir(path)
            FtpLog.client("← SFTP 已新建目录 $path")
        } catch (e: Exception) {
            throw translate(e, "新建目录失败")
        }
    }

    override fun rename(fromPath: String, toPath: String) {
        try {
            requireChannel().rename(fromPath, toPath)
            FtpLog.client("← SFTP 已重命名 $fromPath → $toPath")
        } catch (e: Exception) {
            throw translate(e, "重命名失败")
        }
    }

    override fun delete(path: String, isDirectory: Boolean) {
        try {
            val c = requireChannel()
            if (isDirectory) c.rmdir(path) else c.rm(path)
            FtpLog.client("← SFTP 已删除 $path")
        } catch (e: Exception) {
            throw translate(e, "删除失败")
        }
    }

    private fun requireChannel(): ChannelSftp =
        channel?.takeIf { it.isConnected } ?: throw FtpEngineException("尚未连接 SFTP 服务器")

    private fun translate(e: Exception, prefix: String): FtpEngineException {
        if (e is FtpEngineException) return e
        val raw = e.message ?: e.javaClass.simpleName
        val detail = when {
            e is SftpException -> e.message ?: "SFTP 错误 ${e.id}"
            raw.contains("UnknownHostKey", ignoreCase = true) ->
                "主机密钥校验失败（首次信任未能写入 known_hosts）：$raw"
            raw.contains("HostKey has been changed", ignoreCase = true) || raw.contains("HostKey has been modified", ignoreCase = true) ->
                "主机密钥已变化，可能存在中间人攻击；如确认服务器重装，请清除本应用的 known_hosts 后重连（$raw）"
            raw.contains("Auth fail", ignoreCase = true) || raw.contains("Auth cancel", ignoreCase = true) ->
                "认证失败：用户名、口令或私钥不匹配，或私钥需要口令（$raw）"
            raw.contains("invalid privatekey", ignoreCase = true) || raw.contains("invalid private key", ignoreCase = true) ||
                raw.contains("Unsupported key", ignoreCase = true) ->
                "私钥无法解析：格式不受支持、文件内容不完整或私钥带口令（$raw）"
            raw.contains("timeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
                "连接超时（$raw）"
            raw.contains("Connection refused", ignoreCase = true) -> "连接被拒绝：目标端口未监听或被防火墙拦截（$raw）"
            raw.contains("No route to host", ignoreCase = true) || raw.contains("unreachable", ignoreCase = true) ->
                "无法到达主机（$raw）"
            raw.contains("Connection reset", ignoreCase = true) || raw.contains("Broken pipe", ignoreCase = true) ||
                raw.contains("closed by foreign host", ignoreCase = true) || raw.contains("End of IO Stream", ignoreCase = true) ->
                "连接被服务器断开（$raw）"
            else -> raw
        }
        return FtpEngineException("$prefix：$detail")
    }

    /** 带取消与进度的监视器；JSch 的 count 单位是字节。 */
    private inner class ProgressMonitor(
        private val cancelled: () -> Boolean,
        private val onProgress: (Long, Long) -> Unit,
    ) : SftpProgressMonitor {
        private var total = 0L
        private var done = 0L
        private var lastPost = 0L

        override fun init(op: Int, src: String?, dest: String?, max: Long) {
            total = max
            done = 0
        }

        override fun count(count: Long): Boolean {
            done += count
            val now = System.currentTimeMillis()
            if (now - lastPost >= 150) {
                lastPost = now
                onProgress(done, total)
            }
            return !cancelled()
        }

        override fun end() = Unit
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val DATA_TIMEOUT_MS = 30_000
    }
}

/**
 * 首次信任（Trust On First Use）的主机密钥仓库：
 * 已知主机写入 [file]（每行 `host\tbase64(公钥)`）；同主机公钥不一致时交由 JSch 判为失败。
 */
class TofuHostKeyRepository(private val file: File) : HostKeyRepository {

    override fun check(host: String?, key: ByteArray?): Int {
        if (host == null || key == null) return HostKeyRepository.NOT_INCLUDED
        val enc = java.util.Base64.getEncoder().encodeToString(key)
        val known = load()[host]
        return when {
            // 首次见到该主机：直接信任并落盘（TOFU）。不返回 NOT_INCLUDED，
            // 否则 JSch 在 StrictHostKeyChecking=ask 下会要求 userInfo 确认，而连接流程中无人应答。
            known == null -> {
                remember(host, enc)
                HostKeyRepository.OK
            }
            known == enc -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {
        if (hostkey == null) return
        val repoKey = hostkey.host ?: return
        val enc = hostkey.key ?: return
        remember(repoKey, enc)
    }

    private fun remember(host: String, enc: String) {
        val map = load()
        map[host] = enc
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(map.entries.joinToString("\n") { it.key + "\t" + it.value })
        }
    }

    override fun remove(host: String?, type: String?) = Unit

    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit

    override fun getKnownHostsRepositoryID(): String = file.absolutePath

    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    private fun load(): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        runCatching {
            if (file.exists()) file.readLines().forEach { line ->
                val i = line.indexOf('\t')
                if (i > 0) map[line.substring(0, i)] = line.substring(i + 1)
            }
        }
        return map
    }
}
