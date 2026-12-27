package net.inull.pocketftp

import java.io.File

/** 目标位置已有的一项：名字 + 是否为文件夹。 */
data class TargetEntry(val name: String, val isDirectory: Boolean)

/** 目标位置与待传文件同名的项；[isDirectory] 表示目标侧它是文件夹。 */
data class TransferConflict(val name: String, val isDirectory: Boolean)

/**
 * 传输前的同名检查（纯逻辑，便于单测）。
 *
 * 规则：待传文件的名字与目标位置任一已有项（文件或文件夹）**精确同名**即为冲突；
 * 名字比较与目标侧文件系统一致（区分大小写）。返回顺序同 [find] 的 sources，重复名字只保留一项。
 */
object TransferConflicts {

    fun find(sources: List<String>, existing: List<TargetEntry>): List<TransferConflict> {
        val byName = HashMap<String, Boolean>()
        for (e in existing) byName[e.name] = e.isDirectory
        val out = LinkedHashMap<String, TransferConflict>()
        for (name in sources) {
            val isDir = byName[name] ?: continue
            if (!out.containsKey(name)) out[name] = TransferConflict(name, isDir)
        }
        return out.values.toList()
    }

    /** 本地目录当前全部条目；目录不存在或不可读时返回空列表。 */
    fun localEntries(dir: File): List<TargetEntry> =
        dir.listFiles()?.map { TargetEntry(it.name, it.isDirectory) } ?: emptyList()

    /** 远端列表转为已有条目。 */
    fun remoteEntries(remote: List<RemoteFile>): List<TargetEntry> =
        remote.map { TargetEntry(it.name, it.isDirectory) }
}
