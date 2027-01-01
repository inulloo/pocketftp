package net.inull.pocketftp

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * 一个可绑定的网络地址（IPv4 或 IPv6）。
 *
 * @property ifName 网卡名，如 wlan0 / ccmni0
 * @property ip 该网卡的 IP 地址（IPv6 不带 %scope 后缀，纯文本）
 */
data class NetworkOption(val ifName: String, val ip: String) {
    /** 是否 Wi‑Fi（Android 常见命名为 wlan*）。 */
    val isWifi: Boolean get() = ifName.startsWith(WIFI_PREFIX)

    /** 是否为 IPv6 地址（含冒号即视为 v6，用于加方括号和标注）。 */
    val isIpv6: Boolean get() = ip.contains(':')

    companion object {
        const val WIFI_PREFIX = "wlan"
    }
}

/** 网络枚举来源；测试可注入假实现。 */
fun interface NetworkSource {
    fun enumerate(): List<NetworkOption>
}

/**
 * 判断一个 IPv6 地址是否值得放进下拉：只收**可被外部路由的**全球单播（2000::/3）
 * 与唯一本地地址（fc00::/7，如 fd00:: 家庭组网）；排除链路本地 fe80::、回环 ::1、
 * 未指定 ::、组播 ff00::、废弃的站点本地 fec0::、IPv4 兼容/映射地址。
 *
 * 纯文本判断（去掉 %scope 后），便于单测；输入可以带 %wlan0 之类的作用域后缀。
 */
fun isBindableIpv6(raw: String): Boolean {
    val text = raw.substringBefore('%').lowercase()
    if (!text.contains(':')) return false
    if (text == "::1" || text == "::") return false
    // 展开成 8 组 16 位整数，处理 "::" 压缩与尾部点分十进制
    val doubleColon = text.indexOf("::")
    val head: List<String>
    val tail: List<String>
    if (doubleColon >= 0) {
        if (text.indexOf("::", doubleColon + 1) >= 0) return false
        head = text.substring(0, doubleColon).split(':').filter { it.isNotEmpty() }
        tail = text.substring(doubleColon + 2).split(':').filter { it.isNotEmpty() }
    } else {
        head = text.split(':'); tail = emptyList()
    }
    val groups = mutableListOf<Int>()
    val all = head + tail
    for ((i, g) in all.withIndex()) {
        if (g.contains('.')) {
            if (i != all.lastIndex) return false
            val parts = g.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
            if (parts.size != 4) return false
            groups.add((parts[0] shl 8) or parts[1]); groups.add((parts[2] shl 8) or parts[3])
        } else {
            val v = g.toIntOrNull(16)?.takeIf { n -> n in 0..0xffff } ?: return false
            groups.add(v)
        }
    }
    if (doubleColon >= 0) {
        val missing = 8 - groups.size
        if (missing < 1) return false
        // 在 head 之后补 missing 个 0
        val headCount = head.sumOf { if (it.contains('.')) 2 else 1 }
        val result = groups.subList(0, headCount) + List(missing) { 0 } + groups.subList(headCount, groups.size)
        groups.clear(); groups.addAll(result)
    }
    if (groups.size != 8) return false
    val first = groups[0]
    // 排除回环、未指定、IPv4 映射/兼容（::ffff:a.b.c.d / ::a.b.c.d）
    if (groups.subList(0, 5).all { it == 0 } && (groups[5] == 0 || groups[5] == 0xffff)) return false
    // 全球单播 2000::/3
    if ((first and 0xe000) == 0x2000) return true
    // 唯一本地 fc00::/7
    if ((first and 0xfe00) == 0xfc00) return true
    return false
}

/** 真实实现：读取本机 IPv4 + 可路由的 IPv6；系统限制或异常时返回空列表（界面显示“未检测到”）。 */
object AndroidNetworkSource : NetworkSource {
    override fun enumerate(): List<NetworkOption> = try {
        val result = mutableListOf<NetworkOption>()
        Collections.list(NetworkInterface.getNetworkInterfaces()).forEach { nif ->
            if (!nif.isUp || nif.isLoopback) return@forEach
            Collections.list(nif.inetAddresses).forEach { address ->
                when (address) {
                    is Inet4Address -> if (!address.isLoopbackAddress) {
                        address.hostAddress?.let { result.add(NetworkOption(nif.name, it)) }
                    }
                    is Inet6Address -> {
                        val plain = address.hostAddress?.substringBefore('%') ?: return@forEach
                        val linkLocal = address.isLinkLocalAddress || plain.lowercase().startsWith("fe80")
                        if (!address.isLoopbackAddress && !linkLocal && isBindableIpv6(plain)) {
                            result.add(NetworkOption(nif.name, plain))
                        }
                    }
                }
            }
        }
        normalizeNetworks(result)
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * 去重 + 排序：IPv4 在前、IPv6 在后；每一组内 Wi‑Fi 优先，再按接口名、地址稳定排序。
 * Wi‑Fi 的 IPv4 排在第一位（默认选中项），移动数据的 IPv6 不会抢走默认值。
 */
fun normalizeNetworks(raw: List<NetworkOption>): List<NetworkOption> =
    raw.distinctBy { it.ifName to it.ip }
        .sortedWith(compareBy({ if (it.isIpv6) 1 else 0 }, { if (it.isWifi) 0 else 1 }, { it.ifName }, { it.ip }))

/** 已保存地址在列表中的位置；找不到时回退到第一项（Wi‑Fi 优先）。 */
fun indexOfSaved(options: List<NetworkOption>, savedIp: String): Int {
    val index = options.indexOfFirst { it.ip == savedIp }
    return if (index >= 0) index else 0
}
