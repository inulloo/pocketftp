package net.inull.pocketftp

/**
 * 服务器配置（纯数据，不依赖 Android）。
 *
 * 读写由 [ConfigStore] 负责，启动前校验由 [ConfigValidator] 负责；
 * 本类只描述“服务需要哪些参数”，便于单测与跨层传递。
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
 * @property bindAddress 绑定网卡 IP（IPv4/IPv6）；空串表示未选择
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
    val bindAddress: String = "",
) {
    companion object {
        /** 默认端口，避免与常见 21 端口冲突/需要 root。 */
        const val DEFAULT_PORT = 2121
    }
}

/**
 * 客户端偏好（与服务器配置分开存，但复用同一个 app_prefs 文件）。
 * 目前只有本地栏的当前目录：退出/重启后回到上次浏览的位置；为空表示用默认目录。
 */
object ClientPrefs {
    private const val PREFS = "app_prefs"
    private const val KEY_LOCAL_DIR = "client_local_dir"

    fun localDir(context: android.content.Context): String? =
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(KEY_LOCAL_DIR, null)

    fun saveLocalDir(context: android.content.Context, path: String) {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putString(KEY_LOCAL_DIR, path).apply()
    }
}
