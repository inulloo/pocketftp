package net.inull.pocketftp

import java.io.File
import java.nio.file.Files

/** 本地目录条目（客户端本地栏使用，纯 java.io.File，便于单测）。 */
data class LocalEntry(
    val file: File,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long,
    val absolutePath: String,
)

/**
 * 本地目录浏览的纯 JVM 逻辑：列表、排序、上级目录、默认目录回退。
 * 不依赖 Android API，可直接写 JVM 单测。
 */
object LocalBrowser {

    /**
     * 列出 [dir] 下的条目（不跟随符号链接以免成环；目录/文件按 [sortMode] 排序）。
     * sortMode: 0 = 目录优先 + 名称，1 = 纯名称，2 = 目录优先 + 修改时间新→旧。
     * 目录不可读时返回空列表，由调用方显示空目录提示。
     */
    fun list(dir: File, sortMode: Int): List<LocalEntry> {
        val raw = dir.listFiles() ?: return emptyList()
        val entries = raw.map { f ->
            LocalEntry(
                file = f,
                name = f.name,
                isDirectory = f.isDirectory,
                size = if (f.isFile) f.length() else 0L,
                modified = f.lastModified(),
                absolutePath = f.absolutePath,
            )
        }
        return when (sortMode) {
            0 -> entries.sortedWith(compareBy<LocalEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
            1 -> entries.sortedBy { it.name.lowercase() }
            else -> entries.sortedWith(
                compareBy<LocalEntry> { !it.isDirectory }
                    .thenByDescending { it.modified }
                    .thenBy { it.name.lowercase() }
            )
        }
    }

    /** 上一级目录；已经在文件系统根时返回 null。 */
    fun parentOf(dir: File): File? {
        val abs = dir.absoluteFile
        return if (abs.parentFile == null || abs.canonicalPath == abs.parentFile?.canonicalPath) null else abs.parentFile
    }

    /** 路径规范化后的可读目录；不存在/不是目录/无法读时返回 null。 */
    fun asReadableDir(path: String?): File? {
        if (path.isNullOrBlank()) return null
        return try {
            val f = File(path)
            if (f.isDirectory && f.canRead()) f else null
        } catch (_: Throwable) {
            null
        }
    }

    /** 给定的已保存路径 → 可读目录，否则依次尝试 [fallbacks]，全部失败取第一个可读目录（如内部目录）。 */
    fun resolve(savedPath: String?, fallbacks: List<File>): File {
        asReadableDir(savedPath)?.let { return it }
        for (f in fallbacks) {
            try {
                if (!f.exists()) f.mkdirs()
                if (f.isDirectory && f.canRead()) return f
            } catch (_: Throwable) {
            }
        }
        return fallbacks.first()
    }

    /**
     * 本地栏重命名时的名称校验：非空、不是 "." / ".."、不含路径分隔符（/ 或 \）和 NUL。
     * 只允许同目录改名，因此不接受任何带路径成分的新名称。
     */
    fun validateNewName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        return name.none { it == '/' || it == '\\' || it == '\u0000' }
    }

    /**
     * 在 [dir] 内把 [oldName] 改名为 [newName]（仅同目录）。
     * 源不存在、新名称非法、目标已存在或 renameTo 失败均返回 false；成功返回 true。
     */
    fun rename(dir: File, oldName: String, newName: String): Boolean {
        if (oldName.isEmpty() || oldName == newName || !validateNewName(newName)) return false
        return try {
            val src = File(dir, oldName)
            val dst = File(dir, newName)
            if (!src.exists() || dst.exists()) return false
            src.renameTo(dst)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 删除 [dir] 下的 [name]：文件直接删除；目录只有 [recursive] 为 true 时才连同其中内容一起删除；
     * 符号链接只删除链接本身，不跟随进入目标。
     */
    fun delete(dir: File, name: String, recursive: Boolean): Boolean {
        if (name.isEmpty() || name == "." || name == ".." || name.contains('/')) return false
        return try {
            val f = File(dir, name)
            if (!f.exists() && !Files.isSymbolicLink(f.toPath())) return false
            when {
                Files.isSymbolicLink(f.toPath()) -> f.delete()
                f.isDirectory -> recursive && f.deleteRecursively()
                else -> f.delete()
            }
        } catch (_: Throwable) {
            false
        }
    }
}
