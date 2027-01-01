package net.inull.pocketftp

import org.apache.ftpserver.ConnectionConfigFactory
import org.apache.ftpserver.DataConnectionConfigurationFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.command.CommandFactoryFactory
import org.apache.ftpserver.ftplet.Ftplet
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.message.MessageResourceFactory

/**
 * 把界面配置翻译成 Apache FtpServer 1.2.1 的编程式装配。
 *
 * 说明：FtpServer 没有 XML 配置（Android 上也不好放 spring 配置），
 * 这里全部用 Factory 链式 API 组装；每次启动服务都会重新 build 一次。
 */
internal object FtpServerBuilder {

    /** PASV 模式使用的本地端口段：范围固定，便于路由器/防火墙放行。 */
    private const val PASSIVE_PORT_RANGE = "50000-50100"

    /** 控制连接与数据连接的空闲超时（秒）。 */
    private const val IDLE_TIMEOUT_SECONDS = 300

    /**
     * 按配置构建一个全新的 FTP 服务实例。
     *
     * 组装顺序说明：
     * 1. 监听器（端口 + 数据连接配置）；
     * 2. 连接策略（最大登录数、匿名开关、失败惩罚）；
     * 3. 用户管理（单用户 + 可选匿名）；
     * 4. 文件系统（路径解析 + 自定义 IO + 权限快照）；
     * 5. 命令工厂（按权限拦截写命令）；
     * 6. 消息资源（自定义 220 欢迎语）。
     *
     * @param config 界面当前生效的配置（含权限快照）
     * @return 尚未启动的 FtpServer 实例
     */
    fun build(config: FtpConfig, monitor: TransferMonitor? = null): FtpServer {
        val permissions = config.permissions
        val factory = FtpServerFactory()

        // 1) 监听器：端口与空闲超时
        val listenerFactory = ListenerFactory().apply {
            setPort(config.port)
            setIdleTimeout(IDLE_TIMEOUT_SECONDS)
            // 只监听所选网卡的具体 IP（IPv4 或 IPv6）；无有效选择时不指定地址
            val bind = config.bindAddress.trim()
            if (bind.isNotEmpty()) setServerAddress(bind)
        }
        // 数据连接：固定 PASV 端口段，关闭 PASV 地址校验（Android 多网卡/热点场景更稳）
        val dataConnectionFactory = DataConnectionConfigurationFactory().apply {
            setIdleTime(IDLE_TIMEOUT_SECONDS)
            setPassivePorts(PASSIVE_PORT_RANGE)
            setPassiveIpCheck(false)
        }
        listenerFactory.setDataConnectionConfiguration(
            dataConnectionFactory.createDataConnectionConfiguration()
        )
        factory.addListener("default", listenerFactory.createListener())

        // 2) 连接策略：0 表示不限制登录数；匿名登录数跟随同一上限
        val connectionFactory = ConnectionConfigFactory().apply {
            setMaxLogins(config.maxConnections.coerceAtLeast(0))
            setAnonymousLoginEnabled(config.anonymous)
            setMaxAnonymousLogins(
                if (config.maxConnections <= 0) Int.MAX_VALUE else config.maxConnections
            )
            setMaxLoginFailures(5)
            setLoginFailureDelay(500)
        }
        factory.setConnectionConfig(connectionFactory.createConnectionConfig())

        // 3) 用户与文件系统：权限在构建时定格，运行期修改需重启服务
        factory.setUserManager(SimpleUserManager(config))
        factory.setFileSystem(AndroidFileSystemFactory(permissions))

        // 4) 命令工厂：默认命令表外再包一层权限拦截
        val defaultCommands = CommandFactoryFactory().createCommandFactory()
        factory.setCommandFactory(PermissionedCommandFactory(defaultCommands, permissions))

        // 5) 消息资源：替换 220 欢迎语
        val messages = MessageResourceFactory().createMessageResource()
        factory.setMessageResource(WelcomeMessageResource(messages, config.welcome))

        // 6) 连接/传输监视：只读统计，不参与放行判断
        if (monitor != null) {
            // 注意：FtpServerContext.dispose() 会对该 Map 调 clear()，必须是可变 Map
            factory.setFtplets(hashMapOf<String, Ftplet>("transfer-monitor" to monitor))
        }

        return factory.createServer()
    }
}





