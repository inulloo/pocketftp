package net.inull.pocketftp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 假加密：可逆的异或，模拟 Keystore 行为且不依赖 Android。 */
private class FakeCrypto : SecretCrypto {
    override fun encrypt(plain: String): String = plain.reversed()
    override fun decrypt(data: String): String = data.reversed()
    fun broken(): SecretCrypto = object : SecretCrypto {
        override fun encrypt(plain: String): String = error("no key")
        override fun decrypt(data: String): String = error("no key")
    }
}

class SiteStoreAndLogTest {

    private fun newStore(crypto: SecretCrypto = FakeCrypto()): SiteStore {
        val dir = Files.createTempDirectory("site-store-test").toFile()
        return SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), crypto)
    }

    @Test
    fun sftpKeySite_persistsProtocolAndAuthMode() {
        val dir = Files.createTempDirectory("site-store-sftp").toFile()
        val store = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto())
        val s = store.add(Site(name = "RP4b", host = "192.168.89.6", port = 22, user = "root", protocol = Site.PROTO_SFTP, authMode = Site.AUTH_KEY), null)
        store.saveKey(s.id, "-----BEGIN OPENSSH PRIVATE KEY-----\nfake\n-----END OPENSSH PRIVATE KEY-----", "", "id_ed25519")

        // 清单行必须是 13 列，最后三列依次是 protocol、authMode、keyName
        val line = File(dir, "sites.dat").readLines().first { !it.startsWith("pocketftp-sites") }
        val cols = line.split("\t")
        assertEquals(13, cols.size)
        assertEquals("sftp", cols[10])
        assertEquals("key", cols[11])
        assertEquals("id_ed25519", cols[12])

        val reloaded = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto()).sites.value.single()
        assertEquals(Site.PROTO_SFTP, reloaded.protocol)
        assertEquals(Site.AUTH_KEY, reloaded.authMode)
        assertTrue(reloaded.usesKey)
        assertEquals("root", reloaded.user)
        assertEquals(22, reloaded.port)
        assertEquals("id_ed25519", reloaded.keyName)
        assertTrue(File(dir, "secrets/${s.id}.key").exists())
    }

    @Test
    fun legacyTenColumnRow_withStoredKey_isMigratedToSftpKey() {
        val dir = Files.createTempDirectory("site-store-legacy").toFile()
        val id = "730878a8-1111-2222-3333-444444444444"
        File(dir, "secrets").mkdirs()
        File(dir, "secrets/$id.key").writeText("ciphertext")
        // 旧版 encode 只写 10 列：protocol/authMode 丢失
        val legacy = listOf(id, "RP4b", "192.168.89.6", "22", "root", "1", "UTF-8", "", "0", "1798280827659")
            .joinToString("\t") { java.net.URLEncoder.encode(it, "UTF-8") }
        File(dir, "sites.dat").writeText("pocketftp-sites v2\n$legacy\n")

        val migrated = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto()).sites.value.single()
        assertEquals(Site.PROTO_SFTP, migrated.protocol)
        assertEquals(Site.AUTH_KEY, migrated.authMode)
        assertEquals("root", migrated.user)
        assertEquals("", migrated.keyName)

        // 无私钥密文的旧行仍应是普通 FTP/口令
        val id2 = "no-key-site"
        val legacy2 = listOf(id2, "Legacy", "10.0.0.2", "21", "ftp", "1", "UTF-8", "", "0", "1")
            .joinToString("\t") { java.net.URLEncoder.encode(it, "UTF-8") }
        val dir2 = Files.createTempDirectory("site-store-legacy2").toFile()
        File(dir2, "sites.dat").writeText("pocketftp-sites v2\n$legacy2\n")
        val plain = SiteStore(File(dir2, "sites.dat"), File(dir2, "secrets"), FakeCrypto()).sites.value.single()
        assertEquals(Site.PROTO_FTP, plain.protocol)
        assertEquals(Site.AUTH_PASSWORD, plain.authMode)
    }

    @Test
    fun addEditDelete_persistsAcrossReload() {
        val dir = Files.createTempDirectory("site-store-reload").toFile()
        val store = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto())
        val s = store.add(Site(name = "家里 NAS", host = "192.168.1.5", port = 2121, user = "nas", remark = "客厅"), "s3cret")
        assertEquals(1, store.sites.value.size)
        assertEquals("s3cret", store.passwordFor(s.id))
        assertTrue(store.hasStoredPassword(s.id))

        store.update(s.copy(name = "客厅 NAS"), null)   // null = 保持原密码
        assertEquals("客厅 NAS", store.sites.value.single().name)
        assertEquals("s3cret", store.passwordFor(s.id))

        val reloaded = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto())
        assertEquals("客厅 NAS", reloaded.sites.value.single().name)
        assertEquals(2121, reloaded.sites.value.single().port)
        assertEquals("s3cret", reloaded.passwordFor(s.id))

        reloaded.delete(s.id)
        assertTrue(reloaded.sites.value.isEmpty())
        assertFalse(File(dir, "secrets/${s.id}.enc").exists())
    }

    @Test
    fun updateWithBlankPassword_clearsSecret() {
        val store = newStore()
        val s = store.add(Site(name = "a", host = "h"), "pw")
        store.update(s, "")
        assertNull(store.passwordFor(s.id))
        assertFalse(store.hasStoredPassword(s.id))
    }

    @Test
    fun decryptFailure_returnsNullInsteadOfThrowing() {
        val dir = Files.createTempDirectory("site-store-badkey").toFile()
        val store = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto())
        val s = store.add(Site(name = "a", host = "h"), "pw")
        val brokenStore = SiteStore(File(dir, "sites.dat"), File(dir, "secrets"), FakeCrypto().broken())
        assertEquals(1, brokenStore.sites.value.size)   // 列表还能读
        assertNull(brokenStore.passwordFor(s.id))       // 密码降级为“需要重新输入”
        assertTrue(brokenStore.hasStoredPassword(s.id))
    }

    @Test
    fun corruptFile_isBackedUpAndStartsEmpty() {
        val dir = Files.createTempDirectory("site-store-corrupt").toFile()
        val list = File(dir, "sites.dat").apply { writeText("not a valid header\nxyz") }
        val store = SiteStore(list, File(dir, "secrets"), FakeCrypto())
        assertTrue(store.sites.value.isEmpty())
        assertTrue(File(dir, "sites.dat.bak").exists())
    }

    @Test
    fun reorderAndTouch() {
        val store = newStore()
        val a = store.add(Site(name = "a", host = "h1"), null)
        val b = store.add(Site(name = "b", host = "h2"), null)
        store.reorder(listOf(b.id, a.id))
        assertEquals(listOf("b", "a"), store.sites.value.map { it.name })
        store.touch(a.id)
        assertTrue(store.sites.value.first { it.id == a.id }.lastUsedAt > 0)
    }

    @Test
    fun validator_checksFields() {
        assertEquals(SiteValidator.ERR_NAME, SiteValidator.errorOf("", "h", "21"))
        assertEquals(SiteValidator.ERR_HOST, SiteValidator.errorOf("n", " ", "21"))
        assertEquals(SiteValidator.ERR_PORT, SiteValidator.errorOf("n", "h", "0"))
        assertEquals(SiteValidator.ERR_PORT, SiteValidator.errorOf("n", "h", "65536"))
        assertEquals(SiteValidator.ERR_PORT, SiteValidator.errorOf("n", "h", "abc"))
        assertNull(SiteValidator.errorOf("n", "ftp://192.168.1.5/", "21"))
        assertEquals("192.168.1.5", SiteValidator.normalizeHost(" ftp://192.168.1.5/ "))
    }
}

class FtpLogTest {

    @Test
    fun maskPassword_hidesSecrets() {
        assertEquals("→ PASS ****", FtpLog.maskPassword("→ PASS hunter2"))
        assertEquals("PASS **** done", FtpLog.maskPassword("PASS hunter2 done"))
        assertEquals("no secret here", FtpLog.maskPassword("no secret here"))
    }

    @Test
    fun log_keepsNewestEntriesWithMasking() {
        FtpLog.clear()
        FtpLog.client("PASS topsecret")
        FtpLog.server("服务已启动")
        val last2 = FtpLog.entries.value.takeLast(2)
        assertEquals(FtpLog.Source.CLIENT, last2[0].source)
        assertEquals("PASS ****", last2[0].text)
        assertEquals(FtpLog.Source.SERVER, last2[1].source)
        FtpLog.clear()
    }
}
