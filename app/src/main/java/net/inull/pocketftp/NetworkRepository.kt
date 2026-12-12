package net.inull.pocketftp

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * 一个可绑定的网络地址（IPv4）。
 *
 * @property ifName 网卡名，如 wlan0 / ccmni0
 * @property ip 该网卡的 IPv4 地址
 */
data class NetworkOption(val ifName: String, val ip: String) {
    /** 是否 Wi‑Fi（Android 常见命名为 wlan*）。 */
    val isWifi: Boolean get() = ifName.startsWith(WIFI_PREFIX)

    companion object {
        const val WIFI_PREFIX = "wlan"
    }
}

/** 网络枚举来源；测试可注入假实现。 */
fun interface NetworkSource {
    fun enumerate(): List<NetworkOption>
}

/** 真实实现：读取本机 IPv4；系统限制或异常时返回空列表（界面显示“未检测到”）。 */
object AndroidNetworkSource : NetworkSource {
    override fun enumerate(): List<NetworkOption> = try {
        val result = mutableListOf<NetworkOption>()
        Collections.list(NetworkInterface.getNetworkInterfaces()).forEach { nif ->
            if (!nif.isUp || nif.isLoopback) return@forEach
            Collections.list(nif.inetAddresses).forEach { address ->
                if (address is Inet4Address && !address.isLoopbackAddress) {
                    address.hostAddress?.let { result.add(NetworkOption(nif.name, it)) }
                }
            }
        }
        normalizeNetworks(result)
    } catch (_: Exception) {
        emptyList()
    }
}

/** 去重 + Wi‑Fi 优先 + 其余按接口名稳定排序。 */
fun normalizeNetworks(raw: List<NetworkOption>): List<NetworkOption> =
    raw.distinctBy { it.ifName to it.ip }
        .sortedWith(compareBy({ if (it.isWifi) 0 else 1 }, { it.ifName }, { it.ip }))

/** 已保存地址在列表中的位置；找不到时回退到第一项（Wi‑Fi 优先）。 */
fun indexOfSaved(options: List<NetworkOption>, savedIp: String): Int {
    val index = options.indexOfFirst { it.ip == savedIp }
    return if (index >= 0) index else 0
}
