package www.xdyl.hygge.com

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

/** Instantiated by Shizuku v13+, not an Android component. Never registered as an exported service. */
class GameStorageService(context: Context) : IGameStorage.Stub() {
    private val owner = context.applicationInfo.uid
    private val data = GameDataRoot(File("/storage/emulated/${owner / 100000}/Android/data"))
    private var active: GameFiles? = null

    // AIDL's Java backend does not marshal a checked IOException as a useful client error.
    @Synchronized
    private fun <T> checked(block: () -> T): T {
        check(Binder.getCallingUid() == owner) { "调用方与授权应用不匹配" }
        return try { block() } catch (e: IOException) {
            throw IllegalStateException(e.message ?: "游戏目录读写失败", e)
        }
    }

    override fun directories(relative: String) = checked { data.directories(relative) }

    override fun openVersion(launcher: String, version: String): IGameVersion = checked {
        Session(data.open(launcher, version))
    }

    private inner class Session(private val files: GameFiles) : IGameVersion.Stub() {
        override fun verifyAccess() = checked { files.verifyAccess() }
        override fun checkNeoForge() = checked { files.checkNeoForge() }
        override fun beginUpdate(): Array<String> = checked {
            check(active == null) { "已有模组更新正在进行" }
            val names = files.begin()
            active = files
            names
        }
        override fun matches(name: String, size: Long, sha256: String) = checked { files.matches(name, size, sha256) }
        override fun stage(name: String, size: Long, sha256: String, source: ParcelFileDescriptor) {
            ParcelFileDescriptor.AutoCloseInputStream(source).use { stream ->
                checked { files.stage(name, size, sha256, stream) }
            }
        }
        override fun commit(replacements: Array<String>, removals: Array<String>) = checked {
            files.commit(replacements.toList(), removals.toList(), fromDescriptor = true)
        }
        override fun closeUpdate() = checked {
            if (active === files) {
                try { files.close() } finally { active = null }
            }
        }
        override fun hasPack() = checked { files.hasPack() }
        override fun installPack(source: ParcelFileDescriptor) {
            ParcelFileDescriptor.AutoCloseInputStream(source).use { stream -> checked { files.installPack(stream) } }
        }
    }

    @Synchronized
    override fun destroy() {
        try { active?.close() } finally { exitProcess(0) }
    }
}