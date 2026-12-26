package www.xdyl.hygge.com

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

class FileVerifier {
    fun verifyFile(file: File, expectedMd5: String, expectedSha256: String): Boolean {
        val md5 = calculateHash(file, "MD5")
        val sha256 = calculateHash(file, "SHA-256")
        return md5.equals(expectedMd5, ignoreCase = true) &&
               sha256.equals(expectedSha256, ignoreCase = true)
    }

    fun verifyModsFromCsv(modsDir: File, csvContent: String): Boolean {
        val entries = try {
            ModManifest.parse(csvContent)
        } catch (_: IllegalArgumentException) {
            return false
        }
        for (entry in entries) {
            val modFile = File(modsDir, entry.name)
            if (!modFile.exists() || modFile.length() != entry.size) return false
            if (!verifyFile(modFile, entry.md5, entry.sha256)) return false
        }
        return true
    }

    private fun calculateHash(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(8192)
            var bytesRead = fis.read(buffer)
            while (bytesRead != -1) {
                digest.update(buffer, 0, bytesRead)
                bytesRead = fis.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
