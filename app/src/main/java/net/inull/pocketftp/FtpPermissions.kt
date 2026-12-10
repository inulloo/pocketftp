package net.inull.pocketftp

/**
 * FTP 权限集合。
 *
 * 界面上的勾选项（上传/下载/重命名/删除/新建目录）保存在这里，再由派生属性换算成
 * “实际生效”的权限：只读模式会强制关闭全部写操作，但下载始终保留。
 *
 * @property readOnly 只读模式：仅允许浏览与下载
 * @property allowUpload 允许上传（STOR/APPE/STOU）
 * @property allowDownload 允许下载（RETR）
 * @property allowRename 允许重命名（RNFR/RNTO/MFMT）
 * @property allowDelete 允许删除（DELE/RMD）
 * @property allowMkdir 允许新建目录（MKD）
 */
data class FtpPermissions(
    val readOnly: Boolean = false,
    val allowUpload: Boolean = true,
    val allowDownload: Boolean = true,
    val allowRename: Boolean = true,
    val allowDelete: Boolean = true,
    val allowMkdir: Boolean = true,
) {
    /** 当前是否真的允许上传（只读模式下一律不允许）。 */
    val canUpload: Boolean get() = !readOnly && allowUpload

    /** 当前是否允许下载；只读模式仍然允许下载。 */
    val canDownload: Boolean get() = readOnly || allowDownload

    /** 当前是否允许重命名（只读模式下一律不允许）。 */
    val canRename: Boolean get() = !readOnly && allowRename

    /** 当前是否允许删除（只读模式下一律不允许）。 */
    val canDelete: Boolean get() = !readOnly && allowDelete

    /** 当前是否允许新建目录（只读模式下一律不允许）。 */
    val canMkdir: Boolean get() = !readOnly && allowMkdir

    /** 是否存在任何写权限，用于决定是否给用户授予 WritePermission。 */
    val anyWrite: Boolean get() = canUpload || canRename || canDelete || canMkdir

    companion object {
        /** 只读预设：写入全部关闭。 */
        val READ_ONLY = FtpPermissions(readOnly = true)

        /** 全权限预设。 */
        val FULL = FtpPermissions()
    }
}

