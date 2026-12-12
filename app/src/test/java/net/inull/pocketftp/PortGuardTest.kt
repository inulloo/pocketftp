package net.inull.pocketftp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/** [PortGuard] 的端口占用探测：占用为 false，空闲为 true。 */
class PortGuardTest {

    @Test
    fun `端口被占用时探测失败`() {
        ServerSocket(0).use { busy ->
            assertFalse(PortGuard.isAvailable(busy.localPort, null))
        }
    }

    @Test
    fun `空闲端口探测通过`() {
        val freePort = ServerSocket(0).use { it.localPort }
        assertTrue(PortGuard.isAvailable(freePort, null))
    }
}
