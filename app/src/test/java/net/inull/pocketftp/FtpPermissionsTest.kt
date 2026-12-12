package net.inull.pocketftp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FtpPermissionsTest {

    @Test
    fun `read only disables every write capability but keeps download`() {
        val p = FtpPermissions(readOnly = true)
        assertFalse(p.canUpload)
        assertFalse(p.canRename)
        assertFalse(p.canDelete)
        assertFalse(p.canMkdir)
        assertTrue(p.canDownload)
        assertFalse(p.anyWrite)
    }

    @Test
    fun `capabilities follow individual flags when not read only`() {
        val p = FtpPermissions(
            readOnly = false,
            allowUpload = false,
            allowDownload = true,
            allowRename = true,
            allowDelete = false,
            allowMkdir = true,
        )
        assertFalse(p.canUpload)
        assertTrue(p.canRename)
        assertFalse(p.canDelete)
        assertTrue(p.canMkdir)
        assertTrue(p.canDownload)
        assertTrue(p.anyWrite)
    }

    @Test
    fun `all write flags off means no write permission`() {
        val p = FtpPermissions(
            allowUpload = false,
            allowRename = false,
            allowDelete = false,
            allowMkdir = false,
        )
        assertFalse(p.anyWrite)
    }

    @Test
    fun `full preset allows everything`() {
        val p = FtpPermissions.FULL
        assertTrue(p.anyWrite)
        assertTrue(p.canUpload && p.canDownload && p.canRename && p.canDelete && p.canMkdir)
    }
}
