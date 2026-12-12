package net.inull.pocketftp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ConfigValidatorTest {

    private fun validate(
        port: String = "2121",
        maxConnections: String = "0",
        root: String,
        username: String = "ftp",
        anonymous: Boolean = true,
    ) = ConfigValidator.validate(port, maxConnections, root, username, anonymous)

    @Test
    fun `valid config returns normalized values`() {
        val dir = Files.createTempDirectory("ftp-root").toFile()
        val result = validate(port = " 2021 ", maxConnections = " 8 ", root = " ${dir.absolutePath} ")
        assertTrue(result is ConfigValidation.Valid)
        result as ConfigValidation.Valid
        assertEquals(2021, result.port)
        assertEquals(8, result.maxConnections)
        assertEquals(dir.absolutePath, result.rootPath)
    }

    @Test
    fun `port must be in 1024 to 65535`() {
        val dir = Files.createTempDirectory("ftp-root").toFile()
        for (bad in listOf("80", "70000", "abc", "")) {
            val result = validate(port = bad, root = dir.absolutePath)
            assertEquals(
                ConfigValidation.Error.PORT,
                (result as ConfigValidation.Invalid).error,
            )
        }
    }

    @Test
    fun `negative max connections is rejected`() {
        val dir = Files.createTempDirectory("ftp-root").toFile()
        val result = validate(maxConnections = "-1", root = dir.absolutePath)
        assertEquals(
            ConfigValidation.Error.MAX_CONNECTIONS,
            (result as ConfigValidation.Invalid).error,
        )
    }

    @Test
    fun `empty max connections means unlimited`() {
        val dir = Files.createTempDirectory("ftp-root").toFile()
        val result = validate(maxConnections = "", root = dir.absolutePath)
        assertEquals(0, (result as ConfigValidation.Valid).maxConnections)
    }

    @Test
    fun `empty root is rejected`() {
        val result = validate(root = "   ")
        assertEquals(
            ConfigValidation.Error.ROOT_EMPTY,
            (result as ConfigValidation.Invalid).error,
        )
    }

    @Test
    fun `root that cannot be created is rejected`() {
        val file = Files.createTempFile("not-a-dir", ".txt").toFile()
        val result = validate(root = "${file.absolutePath}/child")
        assertEquals(
            ConfigValidation.Error.ROOT_UNAVAILABLE,
            (result as ConfigValidation.Invalid).error,
        )
    }

    @Test
    fun `username is required only when anonymous is off`() {
        val dir = Files.createTempDirectory("ftp-root").toFile()
        assertTrue(validate(root = dir.absolutePath, username = "", anonymous = true) is ConfigValidation.Valid)
        val result = validate(root = dir.absolutePath, username = "  ", anonymous = false)
        assertEquals(
            ConfigValidation.Error.USERNAME_EMPTY,
            (result as ConfigValidation.Invalid).error,
        )
    }
}
