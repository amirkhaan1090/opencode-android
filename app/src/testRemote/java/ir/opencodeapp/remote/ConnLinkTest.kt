package ir.opencodeapp.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnLinkTest {
    private val fp = (0 until 32).joinToString(":") { "%02X".format(it * 7 and 0xff) }

    @Test fun parsesFullLink() {
        val p = ConnLink.parse("opencode-remote://connect?url=https%3A%2F%2F1.2.3.4%3A8443%2F&user=bob&pass=p%40ss%26word%3D&fp=${fp.lowercase()}&name=VPS&dir=%2Fsrv%2Fw")
        assertEquals("https://1.2.3.4:8443", p.config.url)
        assertEquals("bob", p.config.user)
        assertEquals("p@ss&word=", p.password)
        assertEquals(fp, p.config.fingerprint)
        assertEquals("VPS", p.config.name)
        assertEquals("/srv/w", p.config.dir)
    }

    @Test fun defaultsAndRoundTrip() {
        val p = ConnLink.parse("opencode-remote://connect?url=10.0.0.2:4096&pass=x")
        assertEquals("http://10.0.0.2:4096", p.config.url)
        assertEquals("opencode", p.config.user)
        assertNull(p.config.fingerprint)
        val again = ConnLink.parse(ConnLink.build(p.config.copy(fingerprint = fp, name = "a b"), "x y+z"))
        assertEquals(p.config.copy(fingerprint = fp, name = "a b", id = again.config.id), again.config)
        assertEquals("x y+z", again.password)
    }

    @Test fun rejectsBadInput() {
        listOf("https://x?url=a", "opencode-remote://connect?user=a", "opencode-remote://connect?url=ftp%3A%2F%2Fh", "opencode-remote://connect?url=h&fp=abcd")
            .forEach { assertTrue(it, runCatching { ConnLink.parse(it) }.isFailure) }
    }

    @Test fun serverListStorageRoundTrip() {
        val list = listOf(ServerConfig(id = "1", url = "https://a:1"), ServerConfig(id = "2", name = "n", url = "http://b", user = "u", fingerprint = fp, dir = "/w"))
        val enc = ConnLink.encodeList(list)
        assertTrue("password must never be in the plain list", !enc.contains("pass"))
        assertEquals(list, ConnLink.decodeList(enc))
        assertEquals(emptyList<ServerConfig>(), ConnLink.decodeList("garbage"))
        assertEquals(emptyList<ServerConfig>(), ConnLink.decodeList(null))
    }
}
