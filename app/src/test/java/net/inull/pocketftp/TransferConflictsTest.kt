package net.inull.pocketftp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 传输前同名检查：上传/下载共用，目标侧同名文件与同名文件夹都必须算冲突。 */
class TransferConflictsTest {

    private fun remote(vararg e: Pair<String, Boolean>) = e.map { TargetEntry(it.first, it.second) }

    @Test fun noConflictWhenTargetEmptyOrNamesDiffer() {
        assertTrue(TransferConflicts.find(listOf("a.txt", "b.jpg"), emptyList()).isEmpty())
        val existing = remote("c.txt" to false, "dir" to true)
        assertTrue(TransferConflicts.find(listOf("a.txt", "b.jpg", "C.TXT", "Dir2"), existing).isEmpty())
    }

    @Test fun sameNameFileIsConflict() {
        val c = TransferConflicts.find(listOf("note.txt"), remote("note.txt" to false))
        assertEquals(listOf(TransferConflict("note.txt", false)), c)
    }

    @Test fun sameNameDirectoryIsConflictAndKeepsDirectoryFlag() {
        val c = TransferConflicts.find(listOf("photos"), remote("readme" to false, "photos" to true))
        assertEquals(listOf(TransferConflict("photos", true)), c)
    }

    @Test fun mixedBatchKeepsSourceOrderAndSkipsCleanItems() {
        val existing = remote("b.bin" to true, "c.txt" to false)
        val c = TransferConflicts.find(listOf("a.txt", "b.bin", "c.txt"), existing)
        assertEquals(listOf(TransferConflict("b.bin", true), TransferConflict("c.txt", false)), c)
    }

    @Test fun duplicateSourceNamesReportedOnce() {
        val c = TransferConflicts.find(listOf("dup.txt", "x.txt", "dup.txt"), remote("dup.txt" to false))
        assertEquals(listOf(TransferConflict("dup.txt", false)), c)
    }

    @Test fun localEntriesReflectsFilesAndDirectories() {
        val dir = Files.createTempDirectory("conflict-test").toFile().apply { deleteOnExit() }
        File(dir, "a.txt").writeText("x")
        File(dir, "sub").mkdir()
        val entries = TransferConflicts.localEntries(dir).associate { it.name to it.isDirectory }
        assertEquals(mapOf("a.txt" to false, "sub" to true), entries)
        assertEquals(listOf(TransferConflict("a.txt", false), TransferConflict("sub", true)), TransferConflicts.find(listOf("a.txt", "sub", "new.txt"), TransferConflicts.localEntries(dir)))
        assertTrue(TransferConflicts.localEntries(File(dir, "missing")).isEmpty())
    }

    @Test fun remoteEntriesAdapter() {
        val list = listOf(RemoteFile("d", true, 0, 0), RemoteFile("f", false, 3, 0))
        assertEquals(listOf(TargetEntry("d", true), TargetEntry("f", false)), TransferConflicts.remoteEntries(list))
        assertEquals(listOf(TransferConflict("f", false), TransferConflict("d", true)),
            TransferConflicts.find(listOf("f", "d"), TransferConflicts.remoteEntries(list)))
    }
}
