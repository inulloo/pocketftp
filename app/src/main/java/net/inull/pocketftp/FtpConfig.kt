package net.inull.pocketftp

import android.content.Context
import android.os.Environment

/**
 * 服务器配置。
 *
 * 字段与单页 UI 一一对应；界面点「启动服务」时会把当前界面值构造成本对象并 [save] 到
 * SharedPreferences，前台服务再从磁盘 [load] 出来构建 FtpServer。
 *
 * @property port 监听端口（1024–65535）
 * @property maxConnections 最大连接数，0 表示不限
 * @property anonymous 是否允许匿名登录
 * @property username 实名登录用户名
 * @property password 实名登录密码，允许为空
 * @property welcome 220 欢迎语，空串表示用默认文案
 * @property rootPath FTP 根目录的物理路径
 * @property permissions 权限快照
 * @property keepScreenOn 服务运行期间是否保持亮屏
 */
data class FtpConfig(
    val port: Int,
    val maxConnections: Int,
    val anonymous: Boolean,
    val username: String,
    val password: String,
    val welcome: String,
    val rootPath: String,
    val permissions: FtpPermissions,
    val keepScreenOn: Boolean = false,
    /** 绑定网卡的 IPv4；空串表示监听全部网卡（未选择/无网络时）。 */
    val bindAddress: String = "",
) {
    /** 把整份配置写入 SharedPreferences（异步 apply，不阻塞界面）。 */
    fun save(context: Context) {
        prefs(context).edit()
            .putInt(KEY_PORT, port)
            .putInt(KEY_MAX_CONNECTIONS, maxConnections)
            .putBoolean(KEY_ANONYMOUS, anonymous)
            .putString(KEY_USERNAME, username)
            .putString(KEY_PASSWORD, password)
            .putString(KEY_WELCOME, welcome)
            .putString(KEY_ROOT, rootPath)
            .putBoolean(KEY_READ_ONLY, permissions.readOnly)
            .putBoolean(KEY_UPLOAD, permissions.allowUpload)
            .putBoolean(KEY_DOWNLOAD, permissions.allowDownload)
            .putBoolean(KEY_RENAME, permissions.allowRename)
            .putBoolean(KEY_DELETE, permissions.allowDelete)
            .putBoolean(KEY_MKDIR, permissions.allowMkdir)
            .putBoolean(KEY_KEEP_SCREEN_ON, keepScreenOn)
            .putString(KEY_BIND_ADDRESS, bindAddress)
            .apply()
    }

    companion object {
        /** 默认端口，避免与常见 21 端口冲突/需要 root。 */
        const val DEFAULT_PORT = 2121

        private const val PREFS_NAME = "ftp_server"
        private const val KEY_PORT = "port"
        private const val KEY_MAX_CONNECTIONS = "max_connections"
        private const val KEY_ANONYMOUS = "anonymous"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_WELCOME = "welcome"
        private const val KEY_ROOT = "root"
        private const val KEY_READ_ONLY = "read_only"
        private const val KEY_UPLOAD = "upload"
        private const val KEY_DOWNLOAD = "download"
        private const val KEY_RENAME = "rename"
        private const val KEY_DELETE = "delete"
        private const val KEY_MKDIR = "mkdir"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_BIND_ADDRESS = "bind_address"

        /** 取配置用的 SharedPreferences（私有模式，卸载即清除）。 */
        fun prefs(context: Context) =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /** 默认根目录：优先共享存储根目录，不可用时退回应用私有目录。 */
        fun defaultRoot(context: Context): String {
            val external = Environment.getExternalStorageDirectory()
            if (external != null) {
                return external.absolutePath
            }
            return context.filesDir.absolutePath
        }

        /** 只改“保持亮屏”一项，避免整份配置被界面当前值覆盖。 */
        fun setKeepScreenOn(context: Context, enabled: Boolean) {
            prefs(context).edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
        }

        /** 只改“绑定网卡”一项，切换时立即落盘，避免整份配置被界面当前值覆盖。 */
        fun setBindAddress(context: Context, address: String) {
            prefs(context).edit().putString(KEY_BIND_ADDRESS, address).apply()
        }

        /**
         * 从 SharedPreferences 还原配置；缺失项使用默认值。
         *
         * 默认值取向是“装好即可用”：匿名开、只读开、端口 2121。
         * 注意：这里的默认值只对首次安装/清数据生效，已有用户按已保存的值。
         */
        fun load(context: Context): FtpConfig {
            val p = prefs(context)
            // 权限默认：只读开 + 各项允许（只读下写操作仍被关闭）
            val permissions = FtpPermissions(
                readOnly = p.getBoolean(KEY_READ_ONLY, true),
                allowUpload = p.getBoolean(KEY_UPLOAD, true),
                allowDownload = p.getBoolean(KEY_DOWNLOAD, true),
                allowRename = p.getBoolean(KEY_RENAME, true),
                allowDelete = p.getBoolean(KEY_DELETE, true),
                allowMkdir = p.getBoolean(KEY_MKDIR, true),
            )
            return FtpConfig(
                port = p.getInt(KEY_PORT, DEFAULT_PORT),
                maxConnections = p.getInt(KEY_MAX_CONNECTIONS, 0),
                anonymous = p.getBoolean(KEY_ANONYMOUS, true),
                username = p.getString(KEY_USERNAME, "ftp").orEmpty(),
                password = p.getString(KEY_PASSWORD, "").orEmpty(),
                welcome = p.getString(KEY_WELCOME, "").orEmpty(),
                // 根目录可能已被删除，此时回退到默认路径，避免服务启动即失败
                rootPath = p.getString(KEY_ROOT, null) ?: defaultRoot(context),
                permissions = permissions,
                keepScreenOn = p.getBoolean(KEY_KEEP_SCREEN_ON, false),
                bindAddress = p.getString(KEY_BIND_ADDRESS, "").orEmpty(),
            )
        }
    }
}


