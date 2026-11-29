package com.ljyh.mei.source.script

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Installs the pinned Kulao LX .meisource once without replacing user-owned state. */
internal object BundledKulaoProvisioner {
    const val ID = "compat.lx.58e8cb1403a0eb394d6405dc560c3cd4329fa62a"
    const val PROVIDER_ID = ID
    const val PACKAGE_SHA256 = "ec5ee0052ccf9fb0f71152def0706c2b677c17f7f97f592c9769b999b7e7f1e9"
    private const val MARKER = ".kulao-lx-default-v1"
    private val packageFiles = setOf("manifest.json", "index.js", "NOTICE")

    fun ensure(context: Context, root: File) {
        root.mkdirs()
        val marker = File(root, MARKER)
        val destination = File(root, ID)
        if (marker.isFile) {
            val value = marker.readText()
            if (value == "removed" || value == "external") return
            if (destination.isDirectory) return
            check(value == PACKAGE_SHA256) { "Kulao source marker is invalid" }
        } else if (destination.exists()) {
            // An independently imported source must never be replaced or reconfigured.
            writeMarker(root, "external")
            return
        }

        val bytes = context.assets.open("music-sources/kulao-lx.meisource").use { it.readBytes() }
        check(sha256(bytes) == PACKAGE_SHA256) { "Bundled Kulao source integrity check failed" }

        val temporary = File(root, ".kulao-lx-${UUID.randomUUID()}").apply { mkdirs() }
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
            val scriptHash = sha256(File(temporary, "index.js").readBytes())
            check(manifest.id == ID && manifest.providerId == PROVIDER_ID)
            check(manifest.compatibility == "lx" && manifest.capabilities == setOf("playback.resolve"))
            check(manifest.compatibilityPlatforms == LxPlaybackCatalog.platforms)
            check(manifest.id == "compat.lx.${scriptHash.take(40)}")
            check(!destination.exists() && temporary.renameTo(destination))
            writeMarker(root, PACKAGE_SHA256)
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

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
