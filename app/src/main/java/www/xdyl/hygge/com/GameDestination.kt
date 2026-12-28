package www.xdyl.hygge.com

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** A single update never resolves another version or changes backend, even after a disconnect. */
internal class GameDestination private constructor(
    val version: String,
    private val local: GameFiles?,
    private val remote: IGameVersion?
) : AutoCloseable {
    val usesShizuku get() = remote != null

    companion object {
        val storage: File get() = Environment.getExternalStorageDirectory()
        val data: File get() = File(storage, "Android/data")
        private fun normalized(file: File): File {
            val path = file.toPath().normalize().toString()
            for (alias in listOf("/sdcard", "/storage/self/primary")) {
                if (path == alias) return storage
                if (path.startsWith("$alias/")) return File(storage, path.substring(alias.length + 1))
            }
            return File(path)
        }
        fun restricted(dir: File) = Build.VERSION.SDK_INT >= 30 && GameDataRoot(data).relative(normalized(dir)) != null

        suspend fun directories(folder: File): List<File> = withContext(Dispatchers.IO) {
            val resolved = normalized(folder)
            val entries = if (restricted(resolved)) {
                val path = checkNotNull(GameDataRoot(data).relative(resolved))
                ShizukuAccess.service().directories(path).map { File(resolved, FileSafety.checkedName(it)) }
            } else {
                resolved.listFiles()?.filter { it.isDirectory }
                    ?: throw IOException("无法列出目录，请检查存储权限")
            }
            entries.sortedBy { it.name.lowercase() }
        }

        suspend fun open(launcher: File, version: String): GameDestination = withContext(Dispatchers.IO) {
            val resolved = normalized(launcher)
            if (restricted(resolved)) {
                val path = checkNotNull(GameDataRoot(data).relative(resolved))
                val session = ShizukuAccess.service().openVersion(path, version)
                GameDestination(version, null, checkNotNull(session))
            } else {
                GameDestination(version, GameFiles(GameFiles.resolve(resolved, version)), null)
            }
        }
    }

    // All calls below run on Dispatchers.IO. Never pass a path into the app's private cache over IPC.
    fun verifyAccess() {
        if (local != null) local.verifyAccess() else checkNotNull(remote).verifyAccess()
    }
    fun checkNeoForge() = local?.checkNeoForge() ?: checkNotNull(remote).checkNeoForge()
    fun begin(): List<String> = (local?.begin() ?: checkNotNull(remote).beginUpdate()).toList()
    fun matches(name: String, size: Long, hash: String): Boolean =
        local?.matches(name, size, hash) ?: checkNotNull(remote).matches(name, size, hash)

    suspend fun download(context: Context, name: String, size: Long, hash: String, write: suspend (File) -> Unit) {
        if (local != null) return write(local.staged(name))
        ShizukuAccess.requireEnabled()
        val temp = File.createTempFile("nu-mod-", ".part", context.cacheDir)
        try {
            write(temp)
            currentCoroutineContext().ensureActive()
            ShizukuAccess.requireEnabled()
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                checkNotNull(remote).stage(name, size, hash, fd)
            }
        } finally { temp.delete() }
    }

    fun commit(replacements: List<String>, removals: List<String>) {
        if (local != null) return local.commit(replacements, removals)
        ShizukuAccess.requireEnabled()
        checkNotNull(remote).commit(replacements.toTypedArray(), removals.toTypedArray())
    }

    override fun close() {
        if (local != null) local.close() else checkNotNull(remote).closeUpdate()
    }

    fun hasPack() = local?.hasPack() ?: checkNotNull(remote).hasPack()
    fun installPack(context: Context) {
        context.resources.openRawResource(R.raw.generated).use { input ->
            if (local != null) return local.installPack(input)
            val temp = File.createTempFile("nu-pack-", ".part", context.cacheDir)
            try {
                temp.outputStream().use { input.copyTo(it) }
                ShizukuAccess.requireEnabled()
                ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    checkNotNull(remote).installPack(fd)
                }
            } finally { temp.delete() }
        }
    }
}