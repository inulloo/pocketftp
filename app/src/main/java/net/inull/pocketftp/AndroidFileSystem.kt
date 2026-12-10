package net.inull.pocketftp

import org.apache.ftpserver.filesystem.nativefs.NativeFileSystemFactory
import org.apache.ftpserver.ftplet.FileSystemFactory
import org.apache.ftpserver.ftplet.FileSystemView
import org.apache.ftpserver.ftplet.FtpException
import org.apache.ftpserver.ftplet.FtpFile
import org.apache.ftpserver.ftplet.User
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * 以 NativeFileSystemFactory 做路径解析（含 `..` 越界防护），再用自定义 FtpFile 执行真实 IO。
 *
 * 原因：Android 上共享存储由 FUSE 提供，`File.canWrite()` 对“其他应用创建的文件”可能返回 false，
 * 会误伤 NativeFtpFile 内部的写权限检查；这里由命令层做权限判断，文件层直接按 File 操作。
 *
 * @param permissions 启动时定格的权限快照
 */
internal class AndroidFileSystemFactory(
    private val permissions: FtpPermissions,
) : FileSystemFactory {

    /** 委托用的原生文件系统工厂：负责把 FTP 虚拟路径解析成真实路径并防越界。 */
    private val native = NativeFileSystemFactory().apply {
        setCreateHome(true) // 根目录不存在时自动创建
        setCaseInsensitive(false) // Android 区分大小写
    }

    /** 为每个登录会话创建文件系统视图，外面包一层以替换 FtpFile 实现。 */
    override fun createFileSystemView(user: User): FileSystemView {
        val delegate = native.createFileSystemView(user)
        return PermissionedFileSystemView(delegate, user, permissions)
    }
}

/**
 * 文件系统视图包装器：所有返回的 FtpFile 都换成 [LocalFtpFile]。
 *
 * @param delegate 原生视图（负责路径解析/越界防护/当前目录）
 * @param user 当前登录用户（用于 owner 字段与根目录）
 * @param permissions 权限快照
 */
private class PermissionedFileSystemView(
    private val delegate: FileSystemView,
    private val user: User,
    private val permissions: FtpPermissions,
) : FileSystemView {

    /** 用户根目录（登录后的初始目录）。 */
    override fun getHomeDirectory(): FtpFile = wrap(delegate.getHomeDirectory())

    /** 当前工作目录。 */
    override fun getWorkingDirectory(): FtpFile = wrap(delegate.getWorkingDirectory())

    /** 切换工作目录；越界路径由原生视图返回 false。 */
    override fun changeWorkingDirectory(dir: String?): Boolean = delegate.changeWorkingDirectory(dir)

    /** 按 FTP 路径取文件；不存在时返回 null（命令层据此回 550）。 */
    override fun getFile(file: String?): FtpFile? {
        val resolved = delegate.getFile(file) ?: return null
        return wrap(resolved)
    }

    /** 是否支持随机读写（REST 断点续传依赖它）。 */
    override fun isRandomAccessible(): Boolean = delegate.isRandomAccessible()

    /** 释放视图资源。 */
    override fun dispose() = delegate.dispose()

    /**
     * 把原生 FtpFile 换成 [LocalFtpFile]。
     *
     * 拿不到物理 File（例如某些虚拟实现）时原样返回，避免破坏行为。
     */
    private fun wrap(file: FtpFile): FtpFile {
        val physical = file.getPhysicalFile() as? File ?: return file
        return LocalFtpFile(file.getAbsolutePath(), user, physical, permissions)
    }
}

/**
 * 直接基于 [java.io.File] 的 FtpFile 实现。
 *
 * 权限判断放在命令层（[PermissionedCommandFactory]）；本类只提供“能不能写”的粗粒度信息
 * 供 FtpServer 内部逻辑参考，不在这里拦截实际 IO。
 *
 * @param virtualPath FTP 虚拟绝对路径（"/" 开头）
 * @param user 所属用户（用于 owner 字段）
 * @param file 真实文件
 * @param permissions 权限快照
 */
private class LocalFtpFile(
    virtualPath: String,
    private val user: User,
    private val file: File,
    private val permissions: FtpPermissions,
) : FtpFile {

    /** 规范化后的虚拟路径：空串按根目录处理。 */
    private val path: String = if (virtualPath.isEmpty()) "/" else virtualPath

    /** FTP 虚拟绝对路径。 */
    override fun getAbsolutePath(): String = path

    /** 展示用文件名；根目录返回 "/"。 */
    override fun getName(): String = if (path == "/") "/" else path.substringAfterLast('/')

    /** 是否隐藏文件（Linux 点文件）。 */
    override fun isHidden(): Boolean = file.isHidden

    /** 是否目录。 */
    override fun isDirectory(): Boolean = file.isDirectory

    /** 是否普通文件。 */
    override fun isFile(): Boolean = file.isFile

    /** 是否存在。 */
    override fun doesExist(): Boolean = file.exists()

    /** 读权限：始终允许（真正能否读到由 listFiles/IO 决定）。 */
    override fun isReadable(): Boolean = true

    /** 写权限的粗粒度标记：存在任意写权限即视为可写。 */
    override fun isWritable(): Boolean = permissions.anyWrite

    /** 是否可删除：根目录不可删，其余看是否存在写权限。 */
    override fun isRemovable(): Boolean = path != "/" && permissions.anyWrite

    /** 属主名：用登录用户名，缺省 ftp。 */
    override fun getOwnerName(): String = user.getName() ?: "ftp"

    /** 属组名：固定 ftp。 */
    override fun getGroupName(): String = "ftp"

    /** 硬链接数：目录给 3、文件给 1，仅为列表展示。 */
    override fun getLinkCount(): Int = if (file.isDirectory) 3 else 1

    /** 最后修改时间（毫秒）。 */
    override fun getLastModified(): Long = file.lastModified()

    /** 设置最后修改时间（MFMT 依赖）。 */
    override fun setLastModified(time: Long): Boolean = file.setLastModified(time)

    /** 文件大小（字节）；目录通常为 0。 */
    override fun getSize(): Long = file.length()

    /** 真实 File 对象，供上层做物理路径判断。 */
    override fun getPhysicalFile(): Any = file

    /** 新建目录（权限已在命令层校验）。 */
    override fun mkdir(): Boolean = file.mkdir()

    /** 删除文件或空目录（权限已在命令层校验）。 */
    override fun delete(): Boolean = file.delete()

    /**
     * 重命名/移动（RNTO 依赖）。
     *
     * 目标已存在时返回 false，避免静默覆盖；跨分区时 renameTo 也可能失败，由调用方转 550。
     */
    override fun move(destination: FtpFile?): Boolean {
        val target = destination?.getPhysicalFile() as? File ?: return false
        if (target.exists()) {
            return false
        }
        return file.renameTo(target)
    }

    /**
     * 列出子项。
     *
     * null 表示“不可读/不是目录”（常见于 Android/data 等受保护目录或存储权限失效）。
     * 直接返回 null 时客户端往往显示为空目录，排查困难；这里抛出 FtpException，
     * 让 LIST 明确返回 550 及原因。
     */
    override fun listFiles(): List<FtpFile>? {
        val children = try {
            file.listFiles()
        } catch (e: SecurityException) {
            throw FtpException("无法列出目录 $absolutePath：${e.message ?: "权限被拒绝"}（检查“所有文件访问权限”）")
        } ?: throw FtpException(
            "无法列出目录 $absolutePath：不可读或不是目录（检查“所有文件访问权限”）",
        )
        // 未授予“所有文件访问”时，Android 的 FUSE 往往返回空数组而不是 null，
        // 客户端会误以为目录为空；这里改成明确的 550。
        if (children.isEmpty() && !android.os.Environment.isExternalStorageManager()) {
            throw FtpException("未授予“所有文件访问权限”，客户端暂时无法读取 $absolutePath")
        }
        // 按名称排序，保证同一目录多次 LIST 顺序稳定（便于客户端缓存比对）
        return children
            .sortedBy { it.name.lowercase() }
            .map { child ->
                val childPath = if (path == "/") "/${child.name}" else "$path/${child.name}"
                LocalFtpFile(childPath, user, child, permissions)
            }
    }

    /**
     * 打开写入流，支持从 [offset] 处续写（REST/APPE 已由命令层处理）。
     *
     * 使用 RandomAccessFile 先把文件长度截到 offset，再转成 FileOutputStream，
     * 这样断点续传不会在尾部留下旧数据。
     */
    override fun createOutputStream(offset: Long): OutputStream {
        val raf = RandomAccessFile(file, "rw")
        raf.setLength(offset)
        raf.seek(offset)
        return object : FileOutputStream(raf.fd) {
            override fun close() {
                super.close()
                raf.close() // 关闭底层 fd 后释放 RAF，避免句柄泄漏
            }
        }
    }

    /** 打开读取流，支持从 [offset] 处续读（REST 依赖）。 */
    override fun createInputStream(offset: Long): InputStream {
        val raf = RandomAccessFile(file, "r")
        raf.seek(offset)
        return object : FileInputStream(raf.fd) {
            override fun close() {
                super.close()
                raf.close()
            }
        }
    }

    /** 按真实文件判等，避免同一文件产生多个“不同”对象。 */
    override fun equals(other: Any?): Boolean =
        other is LocalFtpFile && other.file == file

    /** 与 equals 保持一致，用真实文件哈希。 */
    override fun hashCode(): Int = file.hashCode()
}

