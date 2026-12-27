package www.xdyl.hygge.com

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class TargetAndMediaRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    private fun version(root: File, name: String, folder: String = ".minecraft"): File =
        File(root, "$folder/versions/$name").also { check(it.mkdirs()) }

    @Test fun switchingVersionsDoesNotRetargetAnExistingOperation() {
        val root = temp.newFolder()
        val a = version(root, "A")
        val b = version(root, "B")
        val first = UpdateTarget.resolve(root, "A")!!
        val second = UpdateTarget.resolve(root, "B")!!
        assertEquals(File(a, "mods"), first.modsDir)
        assertEquals(File(a, "A.json"), first.versionJson)
        assertEquals(File(a, "resourcepacks/generated.zip"), first.resourcePack)
        assertEquals(File(b, "mods"), second.modsDir)
        assertNotEquals(first, second)
    }

    @Test fun missingVersionDoesNotFallBackToAnOlderTarget() {
        val root = temp.newFolder()
        version(root, "A")
        assertNotNull(UpdateTarget.resolve(root, "A"))
        assertNull(UpdateTarget.resolve(root, "B"))
        assertFalse(File(root, ".minecraft/versions/B").exists())
    }

    @Test fun aFileCannotBeUsedAsModsDirectory() {
        val root = temp.newFolder()
        val dir = version(root, "A")
        File(dir, "mods").writeText("not a directory")
        assertNull(UpdateTarget.resolve(root, "A"))
    }

    @Test fun supportsTheAlternativeMinecraftFolder() {
        val root = temp.newFolder()
        val dir = version(root, "A", "minecraft")
        assertEquals(File(dir, "mods"), UpdateTarget.resolve(root, "A")?.modsDir)
    }

    @Test fun rejectsEmptyAndEscapingVersionNames() {
        val root = temp.newFolder()
        version(root, "A")
        listOf("", " ", ".", "..", "../A", "A/B", "A\\B").forEach {
            assertNull(UpdateTarget.resolve(root, it))
        }
    }

    @Test fun acceptsExactlyTheEncodedByteLimit() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(bytes, MediaLimits.readBounded(ByteArrayInputStream(bytes), 4))
    }

    @Test(expected = IOException::class) fun rejectsOneByteOverTheEncodedLimit() {
        MediaLimits.readBounded(ByteArrayInputStream(ByteArray(5)), 4)
    }

    @Test fun handlesEmptyInput() {
        assertArrayEquals(ByteArray(0), MediaLimits.readBounded(ByteArrayInputStream(ByteArray(0)), 4))
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsAnInvalidByteLimit() {
        MediaLimits.readBounded(ByteArrayInputStream(ByteArray(0)), 0)
    }

    private fun zeroReadStream(bytes: ByteArray) = object : ByteArrayInputStream(bytes) {
        override fun read(buffer: ByteArray, off: Int, len: Int): Int = 0
    }

    @Test fun zeroLengthReadsDoNotSpin() {
        val bytes = byteArrayOf(5, 6, 7, 8)
        assertArrayEquals(bytes, MediaLimits.readBounded(zeroReadStream(bytes), 4))
        val out = ByteArrayOutputStream()
        assertEquals(4L, MediaLimits.copyBounded(zeroReadStream(bytes), out, 4))
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test(expected = IOException::class) fun zeroLengthReadsCannotBypassTheByteLimit() {
        MediaLimits.copyBounded(zeroReadStream(ByteArray(5)), ByteArrayOutputStream(), 4)
    }

    @Test fun copiesWithoutWritingPastTheLimit() {
        val out = ByteArrayOutputStream()
        try {
            MediaLimits.copyBounded(ByteArrayInputStream(ByteArray(5)), out, 4)
            fail("Oversized input was accepted")
        } catch (_: IOException) {
            assertTrue(out.size() <= 4)
        }
    }

    @Test fun samplesBeforeAllocatingLargeBitmaps() {
        assertEquals(1, MediaLimits.sampleSize(100, 200))
        assertEquals(2, MediaLimits.sampleSize(4000, 3000))
        assertEquals(4, MediaLimits.sampleSize(4000, 3000, 1024))
        assertEquals(1048576, MediaLimits.sampleSize(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsInvalidImageDimensions() {
        MediaLimits.sampleSize(0, 10)
    }

    @Test fun seekingLongAudioDoesNotOverflow() {
        assertEquals(7200000, PlaybackProgress.position(1000, 7200000))
        assertEquals(5400000, PlaybackProgress.position(750, 7200000))
        assertEquals(Int.MAX_VALUE, PlaybackProgress.position(1000, Int.MAX_VALUE))
        assertEquals(1000, PlaybackProgress.fraction(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(999, PlaybackProgress.fraction(Int.MAX_VALUE - 1, Int.MAX_VALUE))
    }

    @Test fun playbackClampsOutOfRangeAndUnknownDurations() {
        assertEquals(0, PlaybackProgress.position(-1, 10000))
        assertEquals(10000, PlaybackProgress.position(1001, 10000))
        assertEquals(0, PlaybackProgress.position(500, -1))
        assertEquals(0, PlaybackProgress.fraction(100, 0))
        assertEquals(1000, PlaybackProgress.fraction(20000, 10000))
    }
}
