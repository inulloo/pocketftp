package net.inull.pocketftp

import android.app.Activity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner

/**
 * “网络/访问地址”下拉框的绑定器。
 *
 * 负责：枚举网络、恢复已保存选择、落盘默认项、生成 `ftp://ip:port（类型）` 文案、
 * 运行态禁用。Activity 只需在创建/回前台/端口变化时调用 [refresh] 或 [update]。
 *
 * @param activity 仅用于取字符串资源与构造 ArrayAdapter
 * @param spinner 顶部下拉框
 * @param store 配置读写（读取/写入 bind_address）
 * @param source 网络枚举来源，测试可注入假实现
 */
class NetworkPicker(
    private val activity: Activity,
    private val spinner: Spinner,
    private val store: ConfigStore,
    private val source: NetworkSource = AndroidNetworkSource,
) {

    private var options: List<NetworkOption> = emptyList()
    private var index = 0

    /** 重新枚举网络，并按已保存地址（找不到则 Wi‑Fi 优先）恢复选择并落盘。 */
    fun refresh(port: Int, editable: Boolean) {
        options = source.enumerate()
        if (options.isNotEmpty()) {
            index = indexOfSaved(options, store.load().bindAddress)
            store.setBindAddress(options[index].ip)
        } else {
            index = 0
        }
        bind(port, editable)
    }

    /** 只刷新文案/选中项，不重新枚举（端口变化、状态变化时用）。 */
    fun update(port: Int, editable: Boolean) = bind(port, editable)

    /** 当前选中的 IPv4；没有可选网络时返回 null（监听全部网卡）。 */
    fun selectedIp(): String? = options.getOrNull(spinner.selectedItemPosition)?.ip

    private fun bind(port: Int, editable: Boolean) {
        val labels = if (options.isEmpty()) {
            listOf(activity.getString(R.string.address_unavailable))
        } else {
            options.map { option ->
                val suffix = when {
                    options.size == 1 -> ""
                    option.isWifi -> "（${activity.getString(R.string.network_wifi)}）"
                    else -> "（${activity.getString(R.string.network_mobile)}）"
                }
                "ftp://${option.ip}:$port$suffix"
            }
        }
        val adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        spinner.isEnabled = options.isNotEmpty() && editable
        if (options.isEmpty()) {
            spinner.setSelection(0, false)
            return
        }
        val safeIndex = index.coerceIn(0, options.size - 1)
        spinner.setSelection(safeIndex, false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val option = options.getOrNull(position) ?: return
                index = position
                store.setBindAddress(option.ip)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }
}
