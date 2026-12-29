package ir.opencodeapp.engine

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

class OpenCodeInstallerTest {
    private fun tgz(vararg files: Pair<String, ByteArray>): ByteArray {
        val bo = ByteArrayOutputStream()
        TarArchiveOutputStream(GzipCompressorOutputStream(bo)).use { t ->
            files.forEach { (name, data) -> t.putArchiveEntry(TarArchiveEntry(name).apply { size = data.size.toLong(); mode = "755".toInt(8) }); t.write(data); t.closeArchiveEntry() }
        }
        return bo.toByteArray()
    }

    @Test fun integrity() {
        val f = Files.createTempFile("oc", ".tgz").toFile()
        f.writeBytes("hello".toByteArray())
        val sri = "sha512-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest("hello".toByteArray()))
        assertTrue(OpenCodeInstaller.verifyIntegrity(f, sri))
        assertFalse(OpenCodeInstaller.verifyIntegrity(f, sri.dropLast(4) + "AAA="))
        assertTrue(OpenCodeRelease.INTEGRITY.startsWith("sha512-") && OpenCodeRelease.TARBALL.endsWith("-${OpenCodeRelease.VERSION}.tgz"))
    }

    @Test fun extractsOnlyTheBinary() {
        val dir = Files.createTempDirectory("oc").toFile()
        val dest = File(dir, "usr/local/lib/opencode/opencode")
        val bin = ByteArray(300_000) { (it % 251).toByte() }
        val n = OpenCodeInstaller.extractBinary(ByteArrayInputStream(tgz("package/package.json" to "{}".toByteArray(), "package/bin/opencode" to bin)), dest)
        assertEquals(bin.size.toLong(), n)
        assertTrue(dest.readBytes().contentEquals(bin))
        assertTrue(dest.canExecute())
        assertFalse(File(dest.path + ".part").exists())
    }

    @Test(expected = ir.opencodeapp.linux.InstallError::class) fun missingBinaryFails() {
        val dir = Files.createTempDirectory("oc").toFile()
        OpenCodeInstaller.extractBinary(ByteArrayInputStream(tgz("package/README.md" to "x".toByteArray())), File(dir, "oc"))
    }

    @Test fun versionParsing() {
        assertEquals("1.19.6", OpenCodeInstaller.parseVersion("1.19.6\n"))
        assertEquals("1.19.6", OpenCodeInstaller.parseVersion("some warning\nv1.19.6"))
        assertEquals(null, OpenCodeInstaller.parseVersion("bash: opencode: command not found"))
    }
}
