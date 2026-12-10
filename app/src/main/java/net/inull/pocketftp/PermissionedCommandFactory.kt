package net.inull.pocketftp

import org.apache.ftpserver.command.Command
import org.apache.ftpserver.command.CommandFactory
import org.apache.ftpserver.ftplet.DefaultFtpReply
import org.apache.ftpserver.ftplet.FtpReply
import org.apache.ftpserver.ftplet.FtpRequest
import org.apache.ftpserver.impl.FtpIoSession
import org.apache.ftpserver.impl.FtpServerContext
import java.util.Locale

/**
 * 在默认命令表外层做权限拦截：被关闭的写命令在真正执行前返回 550。
 *
 * 为什么要在命令层拦：FtpServer 自带的写权限是“文件级”的（`WritePermission`），
 * 无法区分上传/改名/删除；这里按命令名做“部分授权”的精确控制。
 *
 * @param delegate 默认命令工厂（包含 STOR/RETR/DELE 等内置命令）
 * @param permissions 启动时定格的权限快照；运行期改动需重启服务才生效
 */
internal class PermissionedCommandFactory(
    private val delegate: CommandFactory,
    permissions: FtpPermissions,
) : CommandFactory {

    /**
     * 命令名 → 是否放行。
     *
     * 只列出“受权限控制”的写命令/下载命令；表中没有的命令（LIST/CWD/PASV 等）一律放行。
     */
    /** 只读模式：被拦截的写命令回复“只读模式”而不是笼统的“权限受限”。 */
    private val readOnly: Boolean = permissions.readOnly

    private val allowed: Map<String, Boolean> = mapOf(
        "STOR" to permissions.canUpload,
        "APPE" to permissions.canUpload,
        "STOU" to permissions.canUpload,
        "RETR" to permissions.canDownload,
        "RNFR" to permissions.canRename,
        "RNTO" to permissions.canRename,
        "MFMT" to permissions.canRename,
        "DELE" to permissions.canDelete,
        "RMD" to permissions.canDelete,
        "MKD" to permissions.canMkdir,
    )

    /**
     * 按命令名取命令实例。
     *
     * 未在 [allowed] 中登记的命令原样返回；登记且被关闭的命令返回 [DeniedCommand]，
     * 由它在执行阶段回 550。
     */
    override fun getCommand(commandName: String?): Command? {
        val name = commandName?.uppercase(Locale.US) ?: return null
        val command = delegate.getCommand(name) ?: return null
        if (allowed[name] != false) {
            return command
        }
        return DeniedCommand(name, readOnly)
    }

    /**
     * 被权限拒绝的命令占位实现：不执行任何真实操作，只回 550。
     *
     * @param commandName 原始命令名，用于回复文案
     */
    private class DeniedCommand(
        private val commandName: String,
        private val readOnly: Boolean,
    ) : Command {

        /** 直接向会话写 550，并说明是“只读模式”还是“权限未开启”。 */
        override fun execute(session: FtpIoSession?, context: FtpServerContext?, request: FtpRequest?) {
            val reason = if (readOnly) {
                "只读模式：$commandName 已禁用（可在“权限 → 修改”中关闭只读）"
            } else {
                "权限受限：$commandName 已禁用（可在“权限 → 修改”中开启）"
            }
            session?.write(
                DefaultFtpReply(FtpReply.REPLY_550_REQUESTED_ACTION_NOT_TAKEN, reason)
            )
        }
    }
}


