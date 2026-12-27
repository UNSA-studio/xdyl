package www.xdyl.hygge.com

import java.io.File

/** Immutable destination shared by validation, the update transaction, and resource-pack installation. */
internal data class UpdateTarget private constructor(val versionDir: File) {
    val modsDir: File get() = File(versionDir, "mods")
    val versionJson: File get() = File(versionDir, "${versionDir.name}.json")
    val resourcePack: File get() = File(versionDir, "resourcepacks/generated.zip")

    companion object {
        fun resolve(launcherRoot: File, version: String): UpdateTarget? {
            if (!launcherRoot.isDirectory || version.isBlank() || version == "." || version == ".." ||
                version.contains('/') || version.contains('\\')) return null
            return try {
                val minecraft = listOf(".minecraft", "minecraft")
                    .map { File(launcherRoot, it) }.firstOrNull { it.isDirectory } ?: return null
                val versionDir = File(File(minecraft, "versions"), version)
                if (!versionDir.isDirectory) return null
                val target = UpdateTarget(versionDir)
                if (!target.modsDir.isDirectory && !target.modsDir.mkdirs()) return null
                target
            } catch (_: SecurityException) {
                null
            }
        }
    }
}
