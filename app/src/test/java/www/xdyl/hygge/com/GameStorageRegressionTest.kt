package www.xdyl.hygge.com

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files

class GameStorageRegressionTest {
    @get:Rule val temp = TemporaryFolder()
    private fun target(): UpdateTarget {
        val root = temp.newFolder()
        val version = File(root, ".minecraft/versions/v").apply { mkdirs() }
        File(version, "mods").mkdir()
        return GameFiles.resolve(root, "v")
    }
    private fun fails(block: () -> Unit) {
        try { block() } catch (_: Exception) { return }
        fail("Expected access failure")
    }
    @Test fun unreadableModsNeverBeginsOrRecovers() {
        val target = target()
        val old = File(target.modsDir, "old.jar").apply { writeText("old") }
        val work = File(target.modsDir, ".nu-update-interrupted").apply { mkdir() }
        File(work, "plan.txt").writeText("0	old.jar")
        val game = GameFiles(target, enumerate = { if (it == target.modsDir) null else it.listFiles() })
        fails { game.verifyAccess() }
        fails { game.begin() }
        assertEquals("old", old.readText())
        assertTrue(work.exists())
    }
    @Test fun unreadableVersionNeverCreatesMods() {
        val target = target()
        target.modsDir.delete()
        fails { GameFiles(target, enumerate = { null }).begin() }
        assertFalse(target.modsDir.exists())
    }
    @Test fun accessLostBeforeCommitPreservesLiveFiles() {
        val target = target()
        val old = File(target.modsDir, "old.jar").apply { writeText("old") }
        var allowed = true
        val game = GameFiles(target, enumerate = { if (allowed) it.listFiles() else null })
        assertEquals(listOf("old.jar"), game.begin().toList())
        allowed = false
        fails { game.commit(emptyList(), listOf("old.jar")) }
        game.close()
        assertEquals("old", old.readText())
    }
    @Test fun trulyEmptyModsIsValidAndProbeLeavesNothingBehind() {
        val target = target()
        val game = GameFiles(target)
        game.verifyAccess()
        assertTrue(target.modsDir.listFiles()!!.isEmpty())
        assertTrue(game.begin().isEmpty())
        game.commit(emptyList(), emptyList())
        game.close()
        assertTrue(target.modsDir.listFiles()!!.isEmpty())
    }
    @Test fun descriptorStagingValidatesHashAndCommits() {
        val target = target()
        val bytes = "new jar bytes".toByteArray()
        val source = temp.newFile().apply { writeBytes(bytes) }
        val game = GameFiles(target)
        game.begin()
        game.stage("new.jar", bytes.size.toLong(), FileSafety.sha256(source), ByteArrayInputStream(bytes))
        game.commit(listOf("new.jar"), emptyList(), true)
        game.close()
        assertArrayEquals(bytes, File(target.modsDir, "new.jar").readBytes())
    }
    @Test fun interruptedOrOversizedOrInvalidTransferNeverTouchesOldJar() {
        listOf(2L, 20L, 3L).forEach { size ->
            val target = target()
            val old = File(target.modsDir, "old.jar").apply { writeText("old") }
            val game = GameFiles(target)
            game.begin()
            fails { game.stage("old.jar", size, "0".repeat(64), ByteArrayInputStream(byteArrayOf(1,2,3))) }
            game.close()
            assertEquals("old", old.readText())
        }
    }
    @Test fun cleanWhitelistIsRespectedAndEmptyManifestIsRejected() {
        val installed = listOf("old.jar", "keep.jar", "current.jar")
        assertEquals(listOf("old.jar"), GameFiles.removals(installed, setOf("current.jar"), setOf("keep.jar")))
        fails { GameFiles.removals(installed, emptySet(), emptySet()) }
    }
    @Test fun serviceOnlyAcceptsLauncherFilesInsideData() {
        val root = temp.newFolder()
        File(root, "com.example.launcher/files/.minecraft/versions/v/mods").mkdirs()
        File(root, "com.example.launcher/cache").mkdir()
        val data = GameDataRoot(root)
        assertEquals(listOf("com.example.launcher"), data.directories("").toList())
        assertEquals(listOf("files"), data.directories("com.example.launcher").toList())
        data.open("com.example.launcher/files", "v").verifyAccess()
        listOf("../com.example.launcher", "com.example.launcher/cache", "com.example.launcher/files/..", "/etc").forEach {
            fails { data.directories(it) }
        }
        fails { data.open("com.example.launcher", "v") }
    }
    @Test fun symlinkedGameOrJarIsRejected() {
        val target = target()
        val external = temp.newFile().apply { writeText("untouched") }
        Files.createSymbolicLink(File(target.modsDir, "bad.jar").toPath(), external.toPath())
        fails { GameFiles(target).begin() }
        assertEquals("untouched", external.readText())
    }
    @Test fun missingRecoveryDirectoryIsNotAnEmptyInstallation() {
        fails { ModUpdateTransaction.recoverInterrupted(File(temp.root, "missing")) }
    }
    @Test fun versionJsonUsesBoundedReadsAndComparesNeoForge() {
        val target=target()
        val json=target.versionJson
        json.writeText("[\"--fml.neoForgeVersion\", \"21.1.235\"]")
        assertTrue(GameFiles(target).checkNeoForge())
        json.writeText("[\"--fml.neoForgeVersion\", \"21.1.234\"]")
        assertFalse(GameFiles(target).checkNeoForge())
    }
    @Test fun cannotDeleteFilesOutsideBeginSnapshot() {
        val target=target(); val game=GameFiles(target); game.begin()
        File(target.modsDir, "late.jar").writeText("late")
        fails { game.commit(emptyList(),listOf("late.jar")) }
        game.close()
        assertEquals("late",File(target.modsDir, "late.jar").readText())
    }
}
