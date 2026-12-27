package net.inull.pocketftp

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 站点仓库：私有目录里一个清单文件（[sitesFile]，一行一个站点，字段 URL 编码）+ 每站点一个密文文件。
 *
 * - 纯 JVM 实现（不依赖 org.json / Android API），便于单测；
 * - 写入先写临时文件再改名，避免中途断电留下半截清单；
 * - 清单损坏时改名为 *.bak 并返回空列表，不崩溃。
 */
class SiteStore(
    private val sitesFile: File,
    private val secretsDir: File,
    private val crypto: SecretCrypto,
) {

    constructor(context: Context) : this(
        File(context.filesDir, "sites.dat"),
        File(context.filesDir, "secrets"),
        AndroidKeystoreCrypto(),
    )

    private val _sites = MutableStateFlow<List<Site>>(emptyList())
    val sites: StateFlow<List<Site>> = _sites.asStateFlow()

    private val lock = Any()

    /** decode 时是否遇到过旧格式行（由 init 决定是否回写）；必须声明在 init 之前。 */
    private var migrated = false

    init {
        _sites.value = readAll()
        // 旧 10 列行已按私钥存在与否迁移：立刻按 12 列格式回写，避免每次启动重复推断
        if (migrated) {
            runCatching { writeAll(_sites.value) }
        }
    }

    // ---------- 查询 ----------

    fun byId(id: String): Site? = _sites.value.firstOrNull { it.id == id }

    /** 密码；无密码或解密失败（换机/Keystore 被清）返回 null。 */
    fun passwordFor(id: String): String? {
        val f = secretFile(id)
        if (!f.exists()) return null
        return try {
            crypto.decrypt(f.readText())
        } catch (_: Throwable) {
            null
        }
    }

    fun hasStoredPassword(id: String): Boolean = secretFile(id).exists()

    // ---------- SFTP 私钥（加密保存：<id>.key 私钥文本，<id>.pass 口令，可空） ----------

    /** 返回 (私钥文本, 口令)；没有或解密失败返回 null。 */
    fun keyFor(id: String): Pair<String, String>? {
        val kf = File(secretsDir, "$id.key")
        if (!kf.exists()) return null
        return try {
            val key = crypto.decrypt(kf.readText())
            val pf = File(secretsDir, "$id.pass")
            val pass = if (pf.exists()) runCatching { crypto.decrypt(pf.readText()) }.getOrDefault("") else ""
            key to pass
        } catch (_: Throwable) {
            null
        }
    }

    fun hasStoredKey(id: String): Boolean = File(secretsDir, "$id.key").exists()

    /**
     * 保存私钥密文与口令，并把私钥**文件名**（[keyName]，仅展示用，不含路径）记进站点记录，
     * 供编辑弹窗显示「已保存私钥 (文件名)」。
     */
    fun saveKey(id: String, keyText: String, passphrase: String, keyName: String = "") {
        synchronized(lock) {
            writeNamedSecret("$id.key", keyText)
            if (passphrase.isEmpty()) File(secretsDir, "$id.pass").delete() else writeNamedSecret("$id.pass", passphrase)
            writeAll(readAll().map { if (it.id == id) it.copy(keyName = keyName) else it })
        }
    }

    fun deleteKey(id: String) {
        synchronized(lock) {
            File(secretsDir, "$id.key").delete()
            File(secretsDir, "$id.pass").delete()
            val list = readAll()
            if (list.any { it.id == id && it.keyName.isNotEmpty() }) {
                writeAll(list.map { if (it.id == id) it.copy(keyName = "") else it })
            }
        }
    }

    // ---------- 变更 ----------

    fun add(site: Site, password: String?): Site {
        val now = System.currentTimeMillis()
        val s = site.copy(id = if (site.id.isBlank()) java.util.UUID.randomUUID().toString() else site.id, createdAt = now)
        synchronized(lock) {
            writeAll(readAll() + s)
            if (!password.isNullOrEmpty()) writeSecret(s.id, password) else deleteSecret(s.id)
        }
        return s
    }

    /**
     * 更新站点。[newPassword]：null = 保持原密码；"" = 清除；其他 = 覆盖。
     */
    fun update(site: Site, newPassword: String?) {
        synchronized(lock) {
            val list = readAll().map { if (it.id == site.id) site else it }
            writeAll(list)
            when {
                newPassword == null -> Unit
                newPassword.isEmpty() -> deleteSecret(site.id)
                else -> writeSecret(site.id, newPassword)
            }
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            writeAll(readAll().filterNot { it.id == id })
            deleteSecret(id)
            deleteKey(id)
        }
    }

    fun touch(id: String) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            writeAll(readAll().map { if (it.id == id) it.copy(lastUsedAt = now) else it })
        }
    }

    fun reorder(orderedIds: List<String>) {
        synchronized(lock) {
            val map = readAll().associateBy { it.id }
            val ordered = orderedIds.mapNotNull { map[it] }
            val rest = readAll().filter { it.id !in orderedIds }
            writeAll(ordered + rest)
        }
    }

    // ---------- 持久化 ----------

    private fun readAll(): List<Site> {
        if (!sitesFile.exists()) return emptyList()
        return try {
            val lines = sitesFile.readLines().filter { it.isNotBlank() }
            if (lines.isEmpty() || (lines[0] != HEADER && lines[0] != HEADER_V1)) {
                backupBroken(); return emptyList()
            }
            val decoded = lines.drop(1).mapNotNull { decode(it) }
            _sites.value = decoded
            decoded
        } catch (_: Throwable) {
            backupBroken(); emptyList()
        }
    }

    private fun backupBroken() {
        try {
            sitesFile.copyTo(File(sitesFile.parentFile, sitesFile.name + ".bak"), overwrite = true)
            sitesFile.delete()
        } catch (_: Throwable) {
        }
        _sites.value = emptyList()
    }

    private fun writeAll(list: List<Site>) {
        sitesFile.parentFile?.mkdirs()
        val text = buildString {
            appendLine(HEADER)
            list.forEach { appendLine(encode(it)) }
        }
        val tmp = File(sitesFile.parentFile, sitesFile.name + ".tmp")
        tmp.writeText(text)
        if (sitesFile.exists()) sitesFile.delete()
        if (!tmp.renameTo(sitesFile)) {
            sitesFile.writeText(text)
            tmp.delete()
        }
        _sites.value = list
    }

    private fun encode(s: Site): String = listOf(
        s.id, s.name, s.host, s.port.toString(), s.user,
        if (s.passive) "1" else "0", s.charset, s.remark, s.lastUsedAt.toString(), s.createdAt.toString(),
        s.protocol, s.authMode, s.keyName, s.defaultPath,
    ).joinToString("\t") { enc(it) }

    private fun decode(line: String): Site? {
        val p = line.split("\t").map { dec(it) }
        if (p.size < 10) return null
        return try {
            // v2 早期版本只写了 10 列，protocol/authMode 丢失；老行若同时存在私钥密文则按 SFTP+私钥迁移
            val legacy = p.size < 12
            val legacyKey = legacy && File(secretsDir, "${p[0]}.key").exists()
            if (legacy) migrated = true
            Site(
                id = p[0], name = p[1], host = p[2], port = p[3].toInt(), user = p[4],
                passive = p[5] == "1", charset = p[6], remark = p[7],
                lastUsedAt = p[8].toLong(), createdAt = p[9].toLong(),
                protocol = p.getOrNull(10)?.takeIf { it.isNotBlank() }
                    ?: if (legacyKey) Site.PROTO_SFTP else Site.PROTO_FTP,
                authMode = p.getOrNull(11)?.takeIf { it.isNotBlank() }
                    ?: if (legacyKey) Site.AUTH_KEY else Site.AUTH_PASSWORD,
                keyName = p.getOrNull(12) ?: "",
                // 第 14 列：默认远程路径；旧行缺列时回退到根目录
                defaultPath = p.getOrNull(13)?.takeIf { it.isNotBlank() } ?: "/",
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    private fun secretFile(id: String) = File(secretsDir, "$id.enc")

    private fun writeSecret(id: String, password: String) = writeNamedSecret("$id.enc", password)

    private fun writeNamedSecret(name: String, plain: String) {
        secretsDir.mkdirs()
        val tmp = File(secretsDir, "$name.tmp")
        tmp.writeText(crypto.encrypt(plain))
        val target = File(secretsDir, name)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun deleteSecret(id: String) {
        secretFile(id).delete()
    }

    private companion object {
        const val HEADER = "pocketftp-sites v2"
        const val HEADER_V1 = "pocketftp-sites v1"
    }
}

