package www.xdyl.hygge.com

import java.io.File

/** Immutable destination shared by validation, the update transaction, and resource-pack installation. */
internal data class UpdateTarget private constructor(val versionDir: File) {
    val modsDir: File get() = File(versionDir, "mods")
    val versionJson: File get() = File(versionDir, "${versionDir.name}.json")
    val resourcePack: File get() = File(versionDir, "resourcepacks/generated.zip")

    companion object {
        fun resolve(launcherRoot: File, version: String, createMods: Boolean = true): UpdateTarget? {
            if (!launcherRoot.isDirectory || runCatching { FileSafety.checkedName(version) }.isFailure) return null
            return try {
                val minecraft = listOf(".minecraft", "minecraft")
                    .map { File(launcherRoot, it) }.firstOrNull { it.isDirectory } ?: return null
                val versions = File(minecraft, "versions")
                val versionDir = File(versions, version)
                if (!versionDir.isDirectory) return null
                val target = UpdateTarget(versionDir)
                if (listOf(minecraft, versions, versionDir, target.modsDir).any {
                        java.nio.file.Files.isSymbolicLink(it.toPath())
                    }) return null
                if (target.modsDir.exists() && !target.modsDir.isDirectory) return null
                if (createMods && !target.modsDir.isDirectory && !target.modsDir.mkdir()) return null
                target
            } catch (_: SecurityException) {
                null
            }
        }
    }
}
