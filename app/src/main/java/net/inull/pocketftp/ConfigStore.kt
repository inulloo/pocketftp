package net.inull.pocketftp

import android.content.Context
import android.os.Environment

/**
 * 配置持久化：SharedPreferences 的唯一读写入口。
 *
 * 界面与服务都只通过本类读写配置，避免出现“界面值 / 磁盘值”两份状态；
 * 单字段更新（保持亮屏、绑定网卡）单独提供，避免整份配置被界面当前值覆盖。
 */
class ConfigStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 默认根目录：优先共享存储根目录，不可用时退回应用私有目录。 */
    fun defaultRoot(): String {
        Environment.getExternalStorageDirectory()?.let { return it.absolutePath }
        return appContext.filesDir.absolutePath
    }

    /**
     * 从磁盘还原配置；缺失项使用默认值。
     *
     * 默认值取向是“装好即可用”：匿名开、只读开、端口 2121。
     */
    fun load(): FtpConfig {
        val permissions = FtpPermissions(
            readOnly = prefs.getBoolean(KEY_READ_ONLY, true),
            allowUpload = prefs.getBoolean(KEY_UPLOAD, true),
            allowDownload = prefs.getBoolean(KEY_DOWNLOAD, true),
            allowRename = prefs.getBoolean(KEY_RENAME, true),
            allowDelete = prefs.getBoolean(KEY_DELETE, true),
            allowMkdir = prefs.getBoolean(KEY_MKDIR, true),
        )
        return FtpConfig(
            port = prefs.getInt(KEY_PORT, FtpConfig.DEFAULT_PORT),
            maxConnections = prefs.getInt(KEY_MAX_CONNECTIONS, 0),
            anonymous = prefs.getBoolean(KEY_ANONYMOUS, true),
            username = prefs.getString(KEY_USERNAME, "ftp").orEmpty(),
            password = prefs.getString(KEY_PASSWORD, "").orEmpty(),
            welcome = prefs.getString(KEY_WELCOME, "").orEmpty(),
            // 根目录可能已被删除，回退到默认路径，避免服务启动即失败
            rootPath = prefs.getString(KEY_ROOT, null) ?: defaultRoot(),
            permissions = permissions,
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false),
            bindAddress = prefs.getString(KEY_BIND_ADDRESS, "").orEmpty(),
        )
    }

    /** 把整份配置写入磁盘（异步 apply，不阻塞界面）。 */
    fun save(config: FtpConfig) {
        prefs.edit()
            .putInt(KEY_PORT, config.port)
            .putInt(KEY_MAX_CONNECTIONS, config.maxConnections)
            .putBoolean(KEY_ANONYMOUS, config.anonymous)
            .putString(KEY_USERNAME, config.username)
            .putString(KEY_PASSWORD, config.password)
            .putString(KEY_WELCOME, config.welcome)
            .putString(KEY_ROOT, config.rootPath)
            .putBoolean(KEY_READ_ONLY, config.permissions.readOnly)
            .putBoolean(KEY_UPLOAD, config.permissions.allowUpload)
            .putBoolean(KEY_DOWNLOAD, config.permissions.allowDownload)
            .putBoolean(KEY_RENAME, config.permissions.allowRename)
            .putBoolean(KEY_DELETE, config.permissions.allowDelete)
            .putBoolean(KEY_MKDIR, config.permissions.allowMkdir)
            .putBoolean(KEY_KEEP_SCREEN_ON, config.keepScreenOn)
            .putString(KEY_BIND_ADDRESS, config.bindAddress)
            .apply()
    }

    /** 只改“保持亮屏”一项。 */
    fun setKeepScreenOn(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
    }

    /** 只改“绑定网卡”一项，切换时立即落盘。 */
    fun setBindAddress(address: String) {
        prefs.edit().putString(KEY_BIND_ADDRESS, address).apply()
    }

    private companion object {
        const val PREFS_NAME = "ftp_server"
        const val KEY_PORT = "port"
        const val KEY_MAX_CONNECTIONS = "max_connections"
        const val KEY_ANONYMOUS = "anonymous"
        const val KEY_USERNAME = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_WELCOME = "welcome"
        const val KEY_ROOT = "root"
        const val KEY_READ_ONLY = "read_only"
        const val KEY_UPLOAD = "upload"
        const val KEY_DOWNLOAD = "download"
        const val KEY_RENAME = "rename"
        const val KEY_DELETE = "delete"
        const val KEY_MKDIR = "mkdir"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_BIND_ADDRESS = "bind_address"
    }
}
