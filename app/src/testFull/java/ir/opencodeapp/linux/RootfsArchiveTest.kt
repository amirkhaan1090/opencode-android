package ir.opencodeapp.linux

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

/** Plain JUnit (no Robolectric): extraction, root detection/hoisting, guest writes, step resume, Range handling. */
class RootfsArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private sealed interface E
    private data class D(val name: String) : E
    private data class F(val name: String, val body: String, val mode: Int = 0x1A4) : E
    private data class S(val name: String, val target: String) : E
    private data class H(val name: String, val target: String) : E

    private fun tar(entries: List<E>, wrap: (OutputStream) -> OutputStream = { it }): ByteArray {
        val bytes = ByteArrayOutputStream()
        val z = wrap(bytes)
        TarArchiveOutputStream(z, "UTF-8").use { t ->
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            for (e in entries) when (e) {
                is D -> { t.putArchiveEntry(TarArchiveEntry(e.name.trimEnd('/') + "/")); t.closeArchiveEntry() }
                is F -> { val b = e.body.toByteArray(); val te = TarArchiveEntry(e.name); te.size = b.size.toLong(); te.mode = e.mode
                    t.putArchiveEntry(te); t.write(b); t.closeArchiveEntry() }
                is S -> { val te = TarArchiveEntry(e.name, TarArchiveEntry.LF_SYMLINK); te.linkName = e.target; t.putArchiveEntry(te); t.closeArchiveEntry() }
                is H -> { val te = TarArchiveEntry(e.name, TarArchiveEntry.LF_LINK); te.linkName = e.target; t.putArchiveEntry(te); t.closeArchiveEntry() }
            }
        }
        return bytes.toByteArray()
    }

    private val longName = "usr/share/doc/" + "x".repeat(60) + "/" + "y".repeat(80) + ".txt"

    /** Shaped like the linuxcontainers Debian trixie image: usrmerge links and resolv.conf -> /run/... */
    private fun debianLike(prefix: String) = listOf(
        D(prefix), S("${prefix}bin", "usr/bin"), S("${prefix}lib", "usr/lib"), D("${prefix}etc"),
        F("${prefix}etc/hosts", "127.0.0.1 localhost\n"),
        S("${prefix}etc/resolv.conf", "/run/systemd/resolve/stub-resolv.conf"),
        D("${prefix}usr"), D("${prefix}usr/bin"), F("${prefix}usr/bin/env", "ELF", 0x1ED), S("${prefix}usr/bin/sh", "dash"),
        F("${prefix}usr/bin/dash", "ELF-dash", 0x1ED), F("${prefix}usr/bin/perl", "perl", 0x1ED), H("${prefix}usr/bin/perl5.40.1", "${prefix}usr/bin/perl"),
        D("${prefix}usr/lib"), F("$prefix$longName", "long"), D("${prefix}run"), D("${prefix}root"),
    )

    private fun extract(bytes: ByteArray, name: String = "a"): File {
        val archive = tmp.newFile("$name.archive").apply { writeBytes(bytes) }
        val dest = File(tmp.root, "$name-rootfs")
        val fmt = RootfsArchive.detect(archive)
        assertTrue("format $fmt", fmt.isArchive)
        archive.inputStream().use { RootfsArchive.extractTar(RootfsArchive.decompress(it, fmt), dest, RootfsArchive.JvmFs) }
        return dest
    }

    private fun assertUsable(root: File) {
        assertNull(RootfsArchive.verifyRoot(root))
        assertTrue(File(root, "etc").isDirectory)
        assertTrue(Files.isSymbolicLink(File(root, "bin").toPath()))
        assertTrue(GuestFs.exists(root, "bin/sh")) // bin -> usr/bin, sh -> dash
        assertEquals("long", File(root, longName).readText())
        assertEquals("perl", File(root, "usr/bin/perl5.40.1").readText())
        assertTrue(File(root, "usr/bin/env").canExecute())
    }

    @Test fun detectsFormatsFromMagicBytes() {
        val plain = tar(listOf(F("a", "b")))
        assertEquals(RootfsArchive.Format.TAR, RootfsArchive.detect(plain))
        assertEquals(RootfsArchive.Format.XZ, RootfsArchive.detect(tar(listOf(F("a", "b"))) { XZOutputStream(it, LZMA2Options()) }))
        assertEquals(RootfsArchive.Format.GZIP, RootfsArchive.detect(tar(listOf(F("a", "b"))) { GZIPOutputStream(it) }))
        assertEquals(RootfsArchive.Format.ZSTD, RootfsArchive.detect(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte(), 0, 0)))
        assertEquals(RootfsArchive.Format.BZIP2, RootfsArchive.detect("BZh91AY&SY".toByteArray()))
        assertEquals(RootfsArchive.Format.HTML, RootfsArchive.detect("\n  <!DOCTYPE html><html><body>403</body></html>".toByteArray()))
        assertEquals(RootfsArchive.Format.EMPTY, RootfsArchive.detect(ByteArray(0)))
        assertEquals(RootfsArchive.Format.UNKNOWN, RootfsArchive.detect("hello world".toByteArray()))
    }

    @Test fun flatDotSlashTarballExtractsInPlace() {
        val root = extract(tar(debianLike("./")) { XZOutputStream(it, LZMA2Options()) })
        assertNull(RootfsArchive.hoistRealRoot(root))
        assertUsable(root)
        // the archive's absolute symlink is kept as a link (proot resolves it inside the guest)
        assertTrue(Files.isSymbolicLink(File(root, "etc/resolv.conf").toPath()))
    }

    @Test fun nestedTopLevelDirectoryIsHoisted() {
        for ((i, prefix) in listOf("debian-trixie-arm64/", "./binary/", "rootfs/", "./a/b/").withIndex()) {
            val root = extract(tar(debianLike(prefix)) { GZIPOutputStream(it) }, "n$i")
            assertNotNull("not a root before hoisting", RootfsArchive.verifyRoot(root))
            val hoisted = RootfsArchive.hoistRealRoot(root)
            assertEquals(prefix.removePrefix("./").trimEnd('/'), hoisted)
            assertUsable(root)
            assertFalse(File(root, prefix.removePrefix("./").substringBefore('/')).exists())
        }
    }

    @Test fun nonRootfsArchiveFailsWithClearError() {
        val root = extract(tar(listOf(D("docs"), F("docs/readme.txt", "hi"))), "bad")
        try { RootfsArchive.hoistRealRoot(root); fail("expected InstallError") } catch (e: InstallError) {
            assertTrue(e.userMessage.contains("etc"))
        }
        assertNotNull(RootfsArchive.verifyRoot(root))
    }

    @Test fun verifyNamesMissingShell() {
        val root = extract(tar(listOf(D("etc"), F("etc/hosts", "x"), D("usr/bin"), F("usr/bin/ls", "x"))), "noshell")
        val msg = RootfsArchive.verifyRoot(root)
        assertNotNull(msg); assertTrue(msg!!.contains("/usr/bin/env"))
    }

    @Test fun pathTraversalEntriesAreSkipped() {
        val root = extract(tar(debianLike("./") + F("../escape.txt", "x") + F("./etc/../../escape2.txt", "x")), "slip")
        assertFalse(File(root.parentFile, "escape.txt").exists())
        assertFalse(File(root.parentFile, "escape2.txt").exists())
    }

    @Test fun entryThroughAbsoluteSymlinkStaysInsideRootfs() {
        val outside = tmp.newFolder("host-etc")
        val root = extract(tar(listOf(S("evil", outside.path), F("evil/pwned", "x"))), "abs")
        assertFalse(File(outside, "pwned").exists())
        assertTrue(File(root, outside.path.removePrefix("/") + "/pwned").exists())
    }

    @Test fun guestWriteReplacesResolvConfSymlinkAndCreatesParents() {
        val root = extract(tar(debianLike("./")), "w")
        // the v0.2.0 bug: writing through etc/resolv.conf -> /run/systemd/resolve/stub-resolv.conf gave ENOENT
        val f = GuestFs.writeText(root, "etc/resolv.conf", "nameserver 1.1.1.1\n")
        assertEquals(File(root, "etc/resolv.conf"), f)
        assertFalse(Files.isSymbolicLink(f.toPath()))
        assertEquals("nameserver 1.1.1.1\n", f.readText())
        // a missing parent chain is created
        assertEquals("x", GuestFs.writeText(root, "opt/studio/deep/a.txt", "x").readText())
        // a path through bin -> usr/bin lands in usr/bin
        GuestFs.writeText(root, "bin/studio-test", "y")
        assertEquals("y", File(root, "usr/bin/studio-test").readText())
    }

    @Test fun deleteTreeDoesNotFollowLinksOutOfRootfs() {
        val outside = tmp.newFolder("keep").apply { File(this, "precious").writeText("1") }
        val root = extract(tar(debianLike("./") + S("hostlink", outside.path)), "del")
        GuestFs.deleteTree(root)
        assertFalse(root.exists())
        assertTrue(File(outside, "precious").exists())
    }

    @Test fun stepsResumeFromFirstUnfinished() {
        val dir = tmp.newFolder("engine")
        val s = InstallSteps(dir)
        assertEquals(InstallSteps.Step.Downloaded, s.next())
        s.mark(InstallSteps.Step.Downloaded); s.mark(InstallSteps.Step.Extracted)
        val again = InstallSteps(dir) // as after an app restart
        assertEquals(InstallSteps.Step.Configured, again.next())
        // a failed configure step keeps download + extraction
        again.redoFrom(InstallSteps.Step.Configured)
        assertTrue(again.done(InstallSteps.Step.Downloaded)); assertTrue(again.done(InstallSteps.Step.Extracted))
        // a failed extraction keeps the download only
        again.mark(InstallSteps.Step.Configured); again.redoFrom(InstallSteps.Step.Extracted)
        assertEquals(InstallSteps.Step.Extracted, again.next()); assertFalse(again.done(InstallSteps.Step.Configured))
        again.reset(); assertEquals(InstallSteps.Step.Downloaded, again.next())
        try { again.mark(InstallSteps.Step.Bootstrapped); fail("out-of-order mark must throw") } catch (_: IllegalArgumentException) {}
    }

    @Test fun archiveMetaRoundTrips() {
        val f = File(tmp.root, "engine/archive.properties")
        val m = ArchiveMeta("https://x/rootfs.tar.xz", "download", 90373760, "ab".repeat(32), true, "\"e\"")
        m.save(f); assertEquals(m, ArchiveMeta.load(f))
    }

    @Test fun rangeDecisions() {
        assertEquals(RangeDecision.Append(1000), RangeDecision.decide(400, 206, "bytes 400-999/1000", 600, -1))
        assertEquals(RangeDecision.Restart(1000), RangeDecision.decide(400, 200, null, 1000, -1)) // server ignored Range
        assertEquals(RangeDecision.Restart(1000), RangeDecision.decide(400, 206, "bytes 0-999/1000", 1000, -1))
        assertEquals(RangeDecision.RetryFresh, RangeDecision.decide(400, 206, "bytes 300-999/1000", 700, -1))
        assertEquals(RangeDecision.Complete, RangeDecision.decide(1000, 416, "bytes */1000", 0, -1))
        assertEquals(RangeDecision.Complete, RangeDecision.decide(1000, 416, null, 0, 1000))
        assertEquals(RangeDecision.RetryFresh, RangeDecision.decide(1200, 416, "bytes */1000", 0, -1))
        assertEquals(RangeDecision.Fail(404), RangeDecision.decide(0, 404, null, 0, -1))
    }
}
