package net.inull.pocketftp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

/**
 * 屏幕底部的共享日志面板：展示 [FtpLog.entries]，支持按来源筛选、复制、清空、折叠。
 * 只做展示，不产生日志。
 */
class LogPanel(private val activity: AppCompatActivity) {

    private val rv: RecyclerView = activity.findViewById(R.id.rvLog)
    private val tvTitle: TextView = activity.findViewById(R.id.tvLogTitle)
    private val btnFilter: TextView = activity.findViewById(R.id.btnLogFilter)
    private val btnCopy: TextView = activity.findViewById(R.id.btnLogCopy)
    private val btnClear: TextView = activity.findViewById(R.id.btnLogClear)
    private val btnToggle: TextView = activity.findViewById(R.id.btnLogToggle)

    private val adapter = LogAdapter()
    private var filter: FtpLog.Source? = null // null = 全部
    private var all: List<FtpLog.Entry> = emptyList()
    private var collapsed = true

    init {
        rv.layoutManager = LinearLayoutManager(activity)
        rv.adapter = adapter
        // 默认折叠为一条栏，避免挤占服务端/客户端页面；点 ▸ 可展开（有新日志时栏内显示计数）
        rv.visibility = View.GONE
        btnToggle.text = "▸"
        btnFilter.setOnClickListener {
            filter = when (filter) {
                null -> FtpLog.Source.SERVER
                FtpLog.Source.SERVER -> FtpLog.Source.CLIENT
                FtpLog.Source.CLIENT -> null
            }
            btnFilter.text = when (filter) {
                null -> activity.getString(R.string.log_filter_all)
                FtpLog.Source.SERVER -> activity.getString(R.string.log_filter_server)
                FtpLog.Source.CLIENT -> activity.getString(R.string.log_filter_client)
            }
            refresh()
        }
        btnClear.setOnClickListener { FtpLog.clear() }
        btnCopy.setOnClickListener { copyAll() }
        btnToggle.setOnClickListener {
            collapsed = !collapsed
            rv.visibility = if (collapsed) View.GONE else View.VISIBLE
            btnToggle.text = if (collapsed) "▸" else "▾"
        }
        activity.lifecycleScope.launch {
            FtpLog.entries.collect { list ->
                all = list
                refresh()
            }
        }
    }

    private fun refresh() {
        val shown = if (filter == null) all else all.filter { it.source == filter }
        adapter.submit(shown)
        tvTitle.text = if (shown.isEmpty()) {
            activity.getString(R.string.log_title)
        } else {
            activity.getString(R.string.log_title_count, shown.size)
        }
        if (shown.isNotEmpty()) rv.scrollToPosition(shown.size - 1)
    }

    private fun copyAll() {
        val shown = if (filter == null) all else all.filter { it.source == filter }
        if (shown.isEmpty()) return
        val text = shown.joinToString("\n") { e ->
            "${FtpLog.formatTime(e)} [${e.source.name}] ${e.text}"
        }
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FTP log", text))
        Toast.makeText(activity, R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    private inner class LogAdapter : RecyclerView.Adapter<LogAdapter.VH>() {
        private var items: List<FtpLog.Entry> = emptyList()

        fun submit(list: List<FtpLog.Entry>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_log, parent, false) as TextView
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = items[position]
            holder.tv.text = "${FtpLog.formatTime(e)}  ${e.text}"
            val colorRes = when {
                e.level == FtpLog.Level.ERROR -> com.google.android.material.R.color.design_default_color_error
                e.source == FtpLog.Source.SERVER -> R.color.log_server
                else -> R.color.log_client
            }
            holder.tv.setTextColor(ContextCompat.getColor(holder.tv.context, colorRes))
        }
    }
}

