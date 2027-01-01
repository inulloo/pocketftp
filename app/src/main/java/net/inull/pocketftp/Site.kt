package net.inull.pocketftp

import java.util.UUID

/**
 * 客户端保存的 FTP 站点（只描述连接参数，不含密码）。
 * 密码由 [SiteStore] 单独用 Android Keystore 加密存放。
 */
data class Site(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 21,
    val user: String = "anonymous",
    val passive: Boolean = true,
    val charset: String = "UTF-8",
    val remark: String = "",
    val lastUsedAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    /** 协议："ftp"（默认）或 "sftp"。 */
    val protocol: String = PROTO_FTP,
    /** SFTP 认证方式："password"（默认）或 "key"（私钥文件）。 */
    val authMode: String = AUTH_PASSWORD,
    /** 私钥文件名（仅展示用，不含路径；旧记录可能为空）。 */
    val keyName: String = "",
    /** 连接成功后默认进入的远端目录，规范形式以 "/" 开头；旧记录默认 "/"。 */
    val defaultPath: String = "/",
) {
    val isSftp: Boolean get() = protocol == PROTO_SFTP
    val usesKey: Boolean get() = authMode == AUTH_KEY

    companion object {
        const val PROTO_FTP = "ftp"
        const val PROTO_SFTP = "sftp"
        const val AUTH_PASSWORD = "password"
        const val AUTH_KEY = "key"
    }
}

/** 站点表单校验：纯函数，返回错误码字符串，UI 负责映射为文案。 */
object SiteValidator {
    const val ERR_NAME = "name"
    const val ERR_HOST = "host"
    const val ERR_PORT = "port"

    /** 把用户输入里的 "ftp://host/" 前缀与首尾空白清理成纯主机名。 */
    fun normalizeHost(raw: String): String {
        var h = raw.trim()
        val scheme = h.indexOf("://")
        if (scheme >= 0) h = h.substring(scheme + 3)
        h = h.substringBefore('/').trim()
        // IPv6 字面量允许写成 [240e::1] 或 [240e::1]:2121，统一剥成裸地址（括号与端口由界面另给）
        if (h.startsWith("[")) {
            val end = h.indexOf(']')
            if (end > 1) return h.substring(1, end)
        }
        return h
    }

    fun errorOf(name: String, host: String, portText: String): String? {
        if (name.trim().isEmpty() || name.trim().length > 24) return ERR_NAME
        val h = normalizeHost(host)
        if (h.isEmpty() || h.any { it.isWhitespace() } || h.startsWith("-")) return ERR_HOST
        val p = portText.trim().toIntOrNull() ?: return ERR_PORT
        if (p !in 1..65535) return ERR_PORT
        return null
    }

    /**
     * 规范远程路径：去首尾空白；空 → "/"；反斜杠转 '/'；无前导 '/' 则补上；
     * 折叠重复 '/'、去掉 "." 段，并去掉末尾 '/'（根目录除外）。
     */
    fun normalizeRemotePath(raw: String): String {
        val t = raw.trim().replace('\\', '/')
        if (t.isEmpty()) return "/"
        val segs = t.split('/').filter { it.isNotEmpty() && it != "." }
        return if (segs.isEmpty()) "/" else "/" + segs.joinToString("/")
    }
}

