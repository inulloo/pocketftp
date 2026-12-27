package net.inull.pocketftp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 本地栏纯 JVM 逻辑：列表排序、上级目录、默认目录回退。 */
class LocalBrowserTest {

    private fun tempDir(): File = Files.createTempDirectory("localbrowser-test").toFile().apply { deleteOnExit() }

    private fun seed(root: File) {
        File(root, "b.txt").writeText("hello")
        File(root, "a.txt").writeText("hi")
        File(root, "sub").mkdir()
        File(root, "sub/inner.bin").writeBytes(ByteArray(10))
        // 让 mtime 有区分：b 最新，a 较旧
        File(root, "a.txt").setLastModified(1_000_000L)
        File(root, "b.txt").setLastModified(2_000_000L)
        File(root, "sub").setLastModified(3_000_000L)
    }

    @Test fun dirsFirstThenName() {
        val root = tempDir(); seed(root)
        val list = LocalBrowser.list(root, 0)
        assertEquals(listOf("sub", "a.txt", "b.txt"), list.map { it.name })
        assertEquals(listOf(true, false, false), list.map { it.isDirectory })
        assertEquals(5L, list.first { it.name == "b.txt" }.size)
        assertTrue(list.first { it.name == "sub" }.size == 0L)
    }

    @Test fun nameOnly() {
        val root = tempDir(); seed(root)
        val list = LocalBrowser.list(root, 1)
        assertEquals(listOf("a.txt", "b.txt", "sub"), list.map { it.name })
    }

    @Test fun dirsFirstThenNewest() {
        val root = tempDir(); seed(root)
        val list = LocalBrowser.list(root, 2)
        assertEquals("sub", list.first().name)
        // 两个文件按修改时间新→旧：b.txt 在前
        assertEquals(listOf("b.txt", "a.txt"), list.drop(1).map { it.name })
    }

    @Test fun unreadableOrMissingDirReturnsEmpty() {
        assertTrue(LocalBrowser.list(File(tempDir(), "does-not-exist"), 0).isEmpty())
    }

    @Test fun parentOfRootIsNullAndChildParentIsRoot() {
        val root = tempDir()
        val child = File(root, "x").apply { mkdir() }
        assertNull(LocalBrowser.parentOf(File("/")))
        assertNotNull(LocalBrowser.parentOf(child))
        assertEquals(root.canonicalPath, LocalBrowser.parentOf(child)!!.canonicalPath)
    }

    @Test fun resolveFallsBackWhenSavedMissingOrInvalid() {
        val root = tempDir()
        val good = File(root, "good").apply { mkdir() }
        val fileNotDir = File(root, "f.txt").apply { writeText("x") }
        val fallback = File(root, "fallback")
        assertEquals(good.canonicalPath, LocalBrowser.resolve(good.absolutePath, listOf(fallback)).canonicalPath)
        assertEquals(fallback.canonicalPath, LocalBrowser.resolve(File(root, "nope").absolutePath, listOf(fallback)).canonicalPath)
        assertTrue(fallback.exists())
        assertEquals(fallback.canonicalPath, LocalBrowser.resolve(fileNotDir.absolutePath, listOf(fallback)).canonicalPath)
        assertEquals(fallback.canonicalPath, LocalBrowser.resolve(null, listOf(fallback)).canonicalPath)
        assertEquals(fallback.canonicalPath, LocalBrowser.resolve("  ", listOf(fallback)).canonicalPath)
        assertFalse(LocalBrowser.asReadableDir(fileNotDir.absolutePath) != null)
    }

    // ---------- 本地栏重命名 / 删除校验 ----------

    @Test fun validateNewNameAcceptsPlainNamesRejectsPaths() {
        assertTrue(LocalBrowser.validateNewName("report.txt"))
        assertTrue(LocalBrowser.validateNewName("中文 名称 (1).png"))
        assertFalse(LocalBrowser.validateNewName(""))
        assertFalse(LocalBrowser.validateNewName("."))
        assertFalse(LocalBrowser.validateNewName(".."))
        assertFalse(LocalBrowser.validateNewName("a/b"))
        assertFalse(LocalBrowser.validateNewName("a\\b"))
        assertFalse(LocalBrowser.validateNewName("a\u0000b"))
    }

    @Test fun renameSucceedsInSameDirAndRefusesExistingOrInvalid() {
        val root = tempDir(); seed(root)
        assertFalse(LocalBrowser.rename(root, "a.txt", "b.txt"))            // 目标已存在
        assertFalse(LocalBrowser.rename(root, "a.txt", "../a.txt"))         // 非法名称
        assertFalse(LocalBrowser.rename(root, "a.txt", "a.txt"))            // 未改名
        assertFalse(LocalBrowser.rename(root, "missing.txt", "c.txt"))      // 源不存在
        assertTrue(LocalBrowser.rename(root, "a.txt", "renamed.txt"))
        assertFalse(File(root, "a.txt").exists())
        assertEquals("hi", File(root, "renamed.txt").readText())
        assertTrue(File(root, "b.txt").exists())
    }

    @Test fun deleteFileAndDirectoryRules() {
        val root = tempDir(); seed(root)
        assertTrue(LocalBrowser.delete(root, "a.txt", recursive = false))
        assertFalse(File(root, "a.txt").exists())
        // 目录：非递归必须拒绝，且目录内容保持原样
        assertFalse(LocalBrowser.delete(root, "sub", recursive = false))
        assertTrue(File(root, "sub/inner.bin").exists())
        // 递归删除连同内容一起消失
        assertTrue(LocalBrowser.delete(root, "sub", recursive = true))
        assertFalse(File(root, "sub").exists())
        // 不存在 / 危险名称
        assertFalse(LocalBrowser.delete(root, "nope", recursive = false))
        assertFalse(LocalBrowser.delete(root, "..", recursive = true))
        assertFalse(LocalBrowser.delete(root, ".", recursive = true))
        assertFalse(LocalBrowser.delete(root, "sub/inner.bin", recursive = false))
        assertTrue(File(root, "b.txt").exists())
    }
}
