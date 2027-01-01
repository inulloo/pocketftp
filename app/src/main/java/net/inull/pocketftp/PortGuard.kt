package net.inull.pocketftp

import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * 启动前的端口可用性探测。
 *
 * FtpServer 的 start() 在端口被占用时抛 BindException，但异常发生在后台线程、
 * 文案不可控；这里先自己 bind 一次，把“端口被占用”提前变成可读的错误。
 */
internal object PortGuard {

    /**
     * 探测端口能否绑定。
     *
     * @param port 端口号
     * @param bindAddress 指定网卡 IP（IPv4/IPv6）；空串表示未指定（仅用于预检兜底）
     * @return true 表示可以绑定
     */
    fun isAvailable(port: Int, bindAddress: String?): Boolean = try {
        ServerSocket().use { socket ->
            // 与 MINA 保持一致：允许复用 TIME_WAIT 的地址，但仍在别的进程监听时失败
            socket.reuseAddress = true
            val host = bindAddress?.trim()?.takeIf { it.isNotEmpty() } ?: "0.0.0.0"
            socket.bind(InetSocketAddress(host, port))
        }
        true
    } catch (_: Exception) {
        false
    }
}

