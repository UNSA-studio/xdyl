package www.xdyl.hygge.com

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipFile

/** The UI never canonicalizes a restricted path with the unprivileged app UID. */
internal class GameDataRoot(val root: File) {
    private val packageName = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")

    fun relative(file: File): String? {
        if (file == root) return ""
        val prefix = root.path + File.separator
        return if (file.path.startsWith(prefix)) file.path.substring(prefix.length) else null
    }

    // Called inside the UserService. Only expose directory names, never arbitrary file reads.
    private fun directory(relative: String, launcher: Boolean): File {
        val parts = if (relative.isEmpty()) emptyList() else relative.split('/')
        require(parts.size <= 64 && (!launcher || parts.size >= 2)) { "请选择启动器的 files 目录或其子目录" }
        require(parts.isEmpty() || packageName.matches(parts.first())) { "无效的启动器包名" }
        require(parts.size < 2 || parts[1] == "files") { "只支持启动器的 files 目录" }
        var dir = root
        check(!Files.isSymbolicLink(dir.toPath()) && dir.isDirectory) { "系统不允许访问 Android/data" }
        for (part in parts) {
            dir = File(dir, FileSafety.checkedName(part))
            require(!Files.isSymbolicLink(dir.toPath())) { "游戏路径中不允许符号链接" }
            check(dir.isDirectory) { "目录不存在或系统拒绝访问：$part" }
        }
        check(dir.canonicalFile == File(root.canonicalFile, relative)) { "游戏目录超出允许范围" }
        return dir
    }

    fun directories(relative: String): Array<String> {
        val dir = directory(relative, false)
        val files = dir.listFiles() ?: throw IOException("系统拒绝列出游戏目录，请检查 Shizuku 或系统限制")
        val result = files.filter { f ->
            f.isDirectory && !Files.isSymbolicLink(f.toPath()) && when {
                relative.isEmpty() -> packageName.matches(f.name)
                '/' !in relative -> f.name == "files"
                else -> true
            }
        }.map { it.name }
        check(relative.isNotEmpty() || result.isNotEmpty()) { "Android/data 没有可见的启动器，请检查系统限制" }
        check(result.sumOf { it.length + 8 } < 160_000) { "目录项目太多，请选择更小的目录" }
        return result.toTypedArray()
    }

    fun open(launcher: String, version: String): GameFiles {
        val base = directory(launcher, true)
        val target = GameFiles.resolve(base, version)
        return GameFiles(target) {
            check(directory(launcher, true) == base && GameFiles.resolve(base, version) == target) {
                "游戏目录已更改，请重新选择"
            }
        }
    }
}

/** Identical on-device checks for ordinary storage and the Shizuku process. */
internal class GameFiles(
    private val target: UpdateTarget,
    private val enumerate: (File) -> Array<File>? = { it.listFiles() },
    private val validate: () -> Unit = {}
) {
    private val mods get() = target.modsDir
    private var transaction: ModUpdateTransaction? = null
    private var existing = emptySet<String>()
    private val stagedHashes = mutableMapOf<String, String>()

    companion object {
        fun resolve(launcher: File, version: String): UpdateTarget =
            UpdateTarget.resolve(launcher, version, createMods = false)
                ?: throw IOException("找不到游戏版本 $version，请选择包含 .minecraft 或 minecraft 的目录，并核对版本文件夹名")

        fun jar(name: String): String {
            require(FileSafety.checkedName(name).endsWith(".jar", ignoreCase = true)) { "只允许更新模组 JAR" }
            return name
        }

        fun removals(installed: Collection<String>, manifest: Set<String>, keep: Set<String>): List<String> {
            require(manifest.isNotEmpty()) { "模组清单为空" }
            return installed.filter { jar(it) !in manifest && it !in keep }
        }
    }

    fun checkNeoForge(): Boolean {
        validate()
        val file = target.versionJson
        check(!Files.isSymbolicLink(file.toPath()) && file.isFile) { "找不到或无法读取 ${file.name}" }
        val json = file.inputStream().use { MediaLimits.readBounded(it, 8 * 1024 * 1024).toString(Charsets.UTF_8) }
        val match = Regex("\"--fml\\.neoForgeVersion\",\\s*\"(\\d+\\.\\d+\\.\\d+)\"").find(json) ?: return false
        val installed = match.groupValues[1].split('.').map { it.toIntOrNull() ?: return false }
        val required = listOf(21, 1, 235)
        for (i in required.indices) if (installed[i] != required[i]) return installed[i] > required[i]
        return true
    }

    /** Denied enumeration is an error, never an empty installation. */
    fun verifyAccess() {
        validate()
        val parent = target.versionDir
        val versionFiles = enumerate(parent) ?: throw IOException("无法列出版本目录：${parent.path}")
        val present = versionFiles.any { it.name == "mods" }
        val dir = if (present) mods else parent
        check(!Files.isSymbolicLink(dir.toPath()) && dir.isDirectory) { "mods 不是可访问的普通目录" }
        val files = enumerate(dir) ?: throw IOException("无法列出 mods，已停止更新，未执行清理")
        if (present) files.filter { it.name.endsWith(".jar", true) }.forEach {
            check(!Files.isSymbolicLink(it.toPath()) && it.isFile) { "模组不是普通文件：${it.name}" }
            it.inputStream().use { stream -> stream.read() }
        }
        val probe = File(dir, ".nu-access-${UUID.randomUUID()}")
        val moved = File(dir, ".nu-access-${UUID.randomUUID()}")
        try {
            check(probe.createNewFile()) { "无法写入游戏目录" }
            java.io.FileOutputStream(probe).use { it.write(83); it.fd.sync() }
            check(enumerate(dir)?.any { it.name == probe.name } == true) { "目录枚举结果不完整" }
            probe.inputStream().use { check(it.read() == 83) { "无法读回游戏目录探针" } }
            Files.move(probe.toPath(), moved.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            check(moved.delete()) { "无法删除游戏目录探针" }
        } catch (e: Exception) {
            throw IOException("游戏目录实际读写检查失败：${e.message}。Shizuku 授权不代表系统已放行", e)
        } finally { probe.delete(); moved.delete() }
    }

    fun begin(): Array<String> {
        verifyAccess()
        check(transaction == null) { "已有更新正在进行" }
        check(mods.isDirectory || mods.mkdir()) { "无法创建 mods，请检查启动器目录写入权限" }
        ModUpdateTransaction.recoverInterrupted(mods)
        val files = enumerate(mods) ?: throw IOException("无法列出 mods，已停止更新，未执行清理")
        existing = files.filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && it.name.endsWith(".jar", true) }
            .map { jar(it.name) }.toSet()
        transaction = ModUpdateTransaction(mods)
        return existing.toTypedArray()
    }

    fun matches(name: String, size: Long, sha256: String): Boolean {
        validate()
        checkNotNull(transaction)
        val file = File(mods, jar(name))
        check(!Files.isSymbolicLink(file.toPath())) { "模组不能是符号链接" }
        return name in existing && file.isFile && file.length() == size && FileSafety.sha256(file).equals(sha256, true)
    }

    fun staged(name: String): File = checkNotNull(transaction).staged(jar(name))

    /** Only the service copies from an app-owned read-only descriptor, never from a supplied path. */
    fun stage(name: String, size: Long, sha256: String, source: InputStream) {
        validate()
        val part = staged(name)
        require(size > 0 && sha256.matches(Regex("[a-fA-F0-9]{64}")))
        check(part.createNewFile()) { "重复的模组：$name" }
        try {
            part.outputStream().use { out ->
                val buffer = ByteArray(128 * 1024)
                var remaining = size
                while (remaining > 0) {
                    val n = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    check(n > 0) { "模组传输不完整：$name" }
                    out.write(buffer, 0, n)
                    remaining -= n
                }
                check(source.read() == -1) { "模组大小超出清单：$name" }
            }
            check(FileSafety.sha256(part).equals(sha256, true)) { "模组传输校验失败：$name" }
            stagedHashes[name] = sha256
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    fun commit(replacements: List<String>, removals: List<String>, fromDescriptor: Boolean = false) {
        verifyAccess()
        replacements.forEach { name ->
            val part = staged(name)
            if (fromDescriptor) check(stagedHashes.containsKey(name)) { "模组未通过校验：$name" }
            check(!Files.isSymbolicLink(part.toPath()))
        }
        require(removals.all { jar(it) in existing }) { "清理列表超出本次扫描范围" }
        checkNotNull(transaction).commit(replacements, removals)
    }

    fun close() {
        transaction?.close()
        transaction = null
        stagedHashes.clear()
    }

    private fun pack(): File {
        validate()
        val dest = target.resourcePack
        val dir = checkNotNull(dest.parentFile)
        check(!Files.isSymbolicLink(dir.toPath()) && !Files.isSymbolicLink(dest.toPath())) { "材质包路径无效" }
        return dest
    }

    fun hasPack() = pack().isFile

    fun installPack(input: InputStream) {
        val dest = pack()
        val dir = checkNotNull(dest.parentFile)
        check(dir.isDirectory || dir.mkdir()) { "无法创建 resourcepacks" }
        val part = File(dir, ".generated-${UUID.randomUUID()}.zip")
        check(part.createNewFile())
        try {
            part.outputStream().use { MediaLimits.copyBounded(input, it, 128 * 1024 * 1024) }
            ZipFile(part).use { check(it.getEntry("pack.mcmeta") != null) { "材质包缺少 pack.mcmeta" } }
            check(!pack().exists()) { "材质包已存在，未覆盖" }
            FileSafety.publish(part, dest)
        } finally { part.delete() }
    }
}
