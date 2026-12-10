package net.inull.pocketftp

import org.apache.ftpserver.ftplet.Authentication
import org.apache.ftpserver.ftplet.AuthenticationFailedException
import org.apache.ftpserver.ftplet.Authority
import org.apache.ftpserver.ftplet.User
import org.apache.ftpserver.ftplet.UserManager
import org.apache.ftpserver.usermanager.AnonymousAuthentication
import org.apache.ftpserver.usermanager.UsernamePasswordAuthentication
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.ConcurrentLoginPermission
import org.apache.ftpserver.usermanager.impl.WritePermission

/**
 * 单用户（可选匿名）用户管理器，配置全部来自界面，不写磁盘。
 *
 * 用户对象在构造时一次性生成，因此“改用户名/密码/权限”需要重启服务才生效；
 * 匿名用户与实名用户共享同一个根目录和同一套权限。
 *
 * @param config 启动时定格的配置（用户名、密码、根目录、匿名开关、权限）
 */
internal class SimpleUserManager(private val config: FtpConfig) : UserManager {

    /**
     * 用户授权列表。
     *
     * - `ConcurrentLoginPermission(0, 0)`：USER 命令会对已存在用户做并发登录鉴权，
     *   缺少该权限会直接回 421 断开连接；
     * - `WritePermission`：仅在存在任意写权限时授予（FtpServer 的文件层写检查依赖它）。
     */
    private val authorities: List<Authority> = buildList {
        add(ConcurrentLoginPermission(0, 0))
        if (config.permissions.anyWrite) {
            add(WritePermission())
        }
    }

    /**
     * 构造一个 BaseUser。
     *
     * @param name 用户名
     * @param password 密码；匿名用户传 null
     */
    private fun buildUser(name: String, password: String?): BaseUser = BaseUser().apply {
        setName(name)
        setPassword(password)
        setHomeDirectory(config.rootPath)
        setEnabled(true)
        setMaxIdleTime(0) // 0 = 不因空闲踢人，由连接层的 idle timeout 统一控制
        setAuthorities(this@SimpleUserManager.authorities)
    }

    /** 实名用户；用户名为空白时退回默认 ftp。 */
    private val normalUser: BaseUser =
        buildUser(config.username.ifBlank { DEFAULT_USER }, config.password)

    /** 匿名用户：密码为 null，不校验密码。 */
    private val anonymousUser: BaseUser = buildUser(ANONYMOUS_USER, null)

    /** 按用户名查用户；匿名关闭时 anonymous 返回 null，实名只认配置里的名字。 */
    override fun getUserByName(username: String?): User? {
        val name = username ?: return null
        if (name == ANONYMOUS_USER) {
            return if (config.anonymous) anonymousUser else null
        }
        return if (name == normalUser.name) normalUser else null
    }

    /** 列出所有可用用户名（匿名开启时含 anonymous）。 */
    override fun getAllUserNames(): Array<String> =
        if (config.anonymous) {
            arrayOf(normalUser.name ?: DEFAULT_USER, ANONYMOUS_USER)
        } else {
            arrayOf(normalUser.name ?: DEFAULT_USER)
        }

    /** 不支持运行期删除用户（配置型用户管理器）。 */
    override fun delete(username: String?) {
        throw UnsupportedOperationException("user manager is read-only")
    }

    /** 不支持运行期保存用户（配置型用户管理器）。 */
    override fun save(user: User?) {
        throw UnsupportedOperationException("user manager is read-only")
    }

    /** 用户是否存在：等价于能否按名字查到。 */
    override fun doesExist(username: String?): Boolean = getUserByName(username) != null

    /**
     * 认证入口。
     *
     * - 匿名认证：匿名开关打开才通过；
     * - 用户名密码认证：用户名必须匹配，密码在“配置为空”时容忍空白输入，
     *   避免部分客户端发送 `PASS `（尾随空格）被误判为 530。
     *
     * @throws AuthenticationFailedException 认证失败时抛出，由命令层转成 530
     */
    override fun authenticate(authentication: Authentication?): User {
        when (authentication) {
            is AnonymousAuthentication -> {
                if (config.anonymous) {
                    return anonymousUser
                }
                throw AuthenticationFailedException("Anonymous login is disabled")
            }

            is UsernamePasswordAuthentication -> {
                val name = authentication.username ?: ""
                val password = authentication.password ?: ""
                val expected = normalUser.password ?: ""
                // 空密码时放宽：部分客户端发送 "PASS "（带空格）或仅有空白字符，
                // 严格比较会得到 530，表现为“登录后又看不到文件”。
                val passwordMatches = password == expected ||
                    (expected.isEmpty() && password.isBlank())
                if (name == normalUser.name && passwordMatches) {
                    return normalUser
                }
                throw AuthenticationFailedException("Login incorrect")
            }

            else -> throw AuthenticationFailedException("Unsupported authentication")
        }
    }

    /** 管理员名：即实名用户名（FtpServer 内部用于管理命令判定）。 */
    override fun getAdminName(): String = normalUser.name ?: DEFAULT_USER

    /** 是否管理员：仅实名用户。 */
    override fun isAdmin(username: String?): Boolean = username == normalUser.name

    companion object {
        /** 匿名用户名（FTP 协议固定）。 */
        const val ANONYMOUS_USER = "anonymous"

        /** 默认实名用户名。 */
        const val DEFAULT_USER = "ftp"
    }
}

