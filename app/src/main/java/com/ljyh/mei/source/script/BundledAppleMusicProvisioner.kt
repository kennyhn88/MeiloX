package com.ljyh.mei.source.script

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Installs the bundled Apple Music API source once without overriding user state. */
internal object BundledAppleMusicProvisioner {
    const val ID = "org.meilox.source.applemusic"
    const val PROVIDER_ID = "applemusic"
    const val PACKAGE_SHA256 = "e2c171bed3fe3a9227c93572e8aa7aebc22318bc6038b186d6f027676160f738"
    private const val PREVIOUS_PACKAGE_SHA256 = "ba6f44d6083fe2de9d2d0c25ff960ebaea789dda38f85014ecbd54cc9f7b3907"
    private const val OLDER_PACKAGE_SHA256 = "9bbd7359c5d023e8dd68324b8cf3982b96e4d5fdee72d3e851e2a7083695f779"
    private const val LEGACY_PACKAGE_SHA256 = "eab615f80b573136bd1fbafa5f46fd1964f40e556185f701dd44d869e7187378"
    private const val OLDEST_PACKAGE_SHA256 = "7d2ef4b83fe6ac9888cac0c3d88228d0e4a98dc4fc6424a9109fd40b57d02edc"
    private const val PREVIOUS_MANIFEST_SHA256 = "4b153e2b1a604aa0318e8b383790746b019786734a587ea7b289dd3242ba6f58"
    private const val PREVIOUS_INDEX_SHA256 = "250bc610c1feb5f587f59d5289f0ec8f7aee55b1c0766180cedea4e5c8c3ce00"
    private const val OLDER_MANIFEST_SHA256 = "3c52fbc3d84f172988bdb0e72694919c88e05e4d6b3cf7011cccb7137d331de5"
    private const val OLDER_INDEX_SHA256 = "78d993d50f954fee1b4ae34875ff31aa7b559a85d684393d2f86562be40018e7"
    private const val LEGACY_MANIFEST_SHA256 = "894096fa3b4c6fd9e6cac0c3d88283e557c53da7da2d6fce392a87b86520877a"
    private const val LEGACY_INDEX_SHA256 = "8ff8ecd6a7dfa95bff8feb4406c9c204337b66398ccd452ca467b5d2547f4f3a"
    private const val OLDEST_MANIFEST_SHA256 = "894096fa3b4c6fd9e6cac0c3d88283e557c53da7da2d6fce392a87b86520877a"
    private const val OLDEST_INDEX_SHA256 = "87f3d608e027c3efea74ff1b557e54741df127cf37f8fd77dad2040f78866c2c"
    private const val CURRENT_MANIFEST_SHA256 = "7baef86ffe25f5c44236307f3a07ca843cdb326513fd30c7ec7ec947e24dcc9d"
    private const val CURRENT_INDEX_SHA256 = "e6cd3276acb6692c60cf68bd529ddc3b636399606ce687bacc7b9e9fbfa94435"
    private const val MARKER = ".apple-music-default-v1"
    private val packageFiles = setOf("manifest.json", "index.js")

    fun ensure(context: Context, root: File) {
        root.mkdirs()
        val marker = File(root, MARKER)
        val destination = File(root, ID)
        val installedVersion = marker.takeIf(File::isFile)?.readText()
        if (installedVersion == "removed" || installedVersion == "external") return
        if (installedVersion == PACKAGE_SHA256 && destination.isDirectory) return
        if (installedVersion == null && destination.exists()) {
            // Never replace a package that was independently imported under this identity.
            writeMarker(root, "external")
            return
        }
        if (installedVersion != null && installedVersion !in setOf(PACKAGE_SHA256, PREVIOUS_PACKAGE_SHA256, OLDER_PACKAGE_SHA256, LEGACY_PACKAGE_SHA256, OLDEST_PACKAGE_SHA256)) return
        if (destination.exists() && !destination.isDirectory) {
            writeMarker(root, "external")
            return
        }
        if (destination.isDirectory && installedVersion != null && installedVersion != PACKAGE_SHA256) {
            if (matchesPackageFiles(destination, CURRENT_MANIFEST_SHA256, CURRENT_INDEX_SHA256)) {
                writeMarker(root, PACKAGE_SHA256)
                return
            }
            val matchesInstalledBundle = when (installedVersion) {
                PREVIOUS_PACKAGE_SHA256 -> matchesPackageFiles(destination, PREVIOUS_MANIFEST_SHA256, PREVIOUS_INDEX_SHA256)
                OLDER_PACKAGE_SHA256 -> matchesPackageFiles(destination, OLDER_MANIFEST_SHA256, OLDER_INDEX_SHA256)
                LEGACY_PACKAGE_SHA256 -> matchesPackageFiles(destination, LEGACY_MANIFEST_SHA256, LEGACY_INDEX_SHA256)
                OLDEST_PACKAGE_SHA256 -> matchesPackageFiles(destination, OLDEST_MANIFEST_SHA256, OLDEST_INDEX_SHA256)
                else -> false
            }
            if (!matchesInstalledBundle) {
                // The user modified/replaced this installation after the bundled version was installed.
                writeMarker(root, "external")
                return
            }
        }

        val bytes = context.assets.open("music-sources/apple-music.meisource").use { it.readBytes() }
        val digest = sha256(bytes)
        check(digest == PACKAGE_SHA256) { "Bundled Apple Music source integrity check failed" }

        val temporary = File(root, ".applemusic-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val names = mutableSetOf<String>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    check(!entry.isDirectory && entry.name in packageFiles && names.add(entry.name))
                    val content = zip.readBytes()
                    check(content.size <= 256 * 1024)
                    File(temporary, entry.name).writeBytes(content)
                }
            }
            check(names == packageFiles)
            val manifest = PluginManifest.parse(File(temporary, "manifest.json").readText())
            check(manifest.id == ID && manifest.providerId == PROVIDER_ID)
            if (destination.isDirectory) {
                val staged = File(root, ".applemusic-upgrade-${UUID.randomUUID()}")
                val backup = File(root, ".applemusic-backup-${UUID.randomUUID()}")
                var movedPrevious = false
                try {
                    check(destination.copyRecursively(staged, overwrite = false))
                    temporary.listFiles().orEmpty().forEach { source ->
                        check(source.copyTo(File(staged, source.name), overwrite = true).isFile)
                    }
                    check(destination.renameTo(backup))
                    movedPrevious = true
                    check(staged.renameTo(destination))
                    writeMarker(root, PACKAGE_SHA256)
                    backup.deleteRecursively()
                } catch (error: Exception) {
                    if (movedPrevious) {
                        destination.deleteRecursively()
                        check(backup.renameTo(destination))
                    }
                    throw error
                } finally {
                    staged.deleteRecursively()
                }
            } else {
                check(temporary.renameTo(destination))
                writeMarker(root, PACKAGE_SHA256)
            }
        } finally {
            temporary.deleteRecursively()
        }
    }

    fun removed(root: File) {
        writeMarker(root, "removed")
    }

    private fun writeMarker(root: File, value: String) {
        val temporary = File(root, "$MARKER.tmp")
        temporary.writeText(value)
        check(temporary.renameTo(File(root, MARKER)))
    }

    private fun matchesPackageFiles(directory: File, manifestHash: String, indexHash: String): Boolean = runCatching {
        directory.isDirectory &&
            sha256(File(directory, "manifest.json").readBytes()) == manifestHash &&
            sha256(File(directory, "index.js").readBytes()) == indexHash
    }.getOrDefault(false)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
