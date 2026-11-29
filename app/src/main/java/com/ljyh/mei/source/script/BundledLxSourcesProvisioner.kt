package com.ljyh.mei.source.script

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Installs only the reviewed LX sources selected for the current isolated compatibility runtime. */
internal object BundledLxSourcesProvisioner {
    internal data class Source(
        val id: String,
        val asset: String,
        val packageSha256: String,
        val scriptSha256: String,
        val platforms: Set<String>,
        val domains: List<String>,
    )

    private val packageFiles = setOf("manifest.json", "index.js", "NOTICE")
    private const val MAX_PACKAGE_FILE_BYTES = 1024 * 1024

    val sources = listOf(
        Source(
            id = "compat.lx.a711e152c4f28c32fd46b38839a70f476e0b6699",
            asset = "lx-03-fish.meisource",
            packageSha256 = "52015b4b14441b54f01b14da058f6b9ca5df4ee893f92e74aa4d9166e1a9d140",
            scriptSha256 = "a711e152c4f28c32fd46b38839a70f476e0b669905773a90e2ce63246136af47",
            platforms = setOf("wy", "tx", "kw", "kg", "mg"),
            domains = listOf(
                "api.xunhuisi.store", "c.y.qq.com", "m-api.ceseet.me", "music.haitangw.cc",
                "musicapi.haitangw.net", "nmobi.kuwo.cn", "search.kuwo.cn", "tang.api.s01s.cn",
            ),
        ),
        Source(
            id = "compat.lx.328e06c473dfc0ba6de338a7b04f00e3b67a69f5",
            asset = "lx-06-molan.meisource",
            packageSha256 = "7318963f75443c7d10325123824b85743a57dfbb87d7ff5d454673daeae2607c",
            scriptSha256 = "328e06c473dfc0ba6de338a7b04f00e3b67a69f59205ca6903d553a80b57c706",
            platforms = setOf("wy", "tx", "kw", "kg", "mg"),
            // The source also has two direct-IP HTTP routes. They remain blocked by the
            // host policy; its explicit HTTPS hostname fallbacks remain available.
            domains = listOf("c.wwwweb.top", "musicserver.haitangw.cc", "yy.zddyr.top"),
        ),
        Source(
            id = "compat.lx.fd16333bcf630f2fe92142e2cb6c8d7480331180",
            asset = "lx-09-ciallo.meisource",
            packageSha256 = "466492aa73fb3c80c08d31ae853475392a5e9313044b6d9de575640642561367",
            scriptSha256 = "fd16333bcf630f2fe92142e2cb6c8d7480331180ea5c4249a3e4080f5b95ac83",
            platforms = setOf("wy"),
            domains = listOf("api.s0o1.com"),
        ),
        Source(
            id = "compat.lx.65a302455f5570e2982df8df936ffea888e4a9eb",
            asset = "lx-10-qdy.meisource",
            packageSha256 = "835440770408509591f699beac7ded04adc47dbf1d591e7a542278e5e6b5a088",
            scriptSha256 = "65a302455f5570e2982df8df936ffea888e4a9eb824a8f41911abdd878a2357e",
            platforms = setOf("wy", "tx", "kw", "kg", "mg"),
            domains = listOf("music-api.gdstudio.xyz", "music-dl.sayqz.com"),
        ),
        Source(
            id = "compat.lx.9ddcc32f55ba1981166f16bf55c03c43165b0989",
            asset = "lx-12-yuningxi.meisource",
            packageSha256 = "990f7594ee27ff4e86d886112d5eab5d343add09bc20364333988343033b7097",
            scriptSha256 = "9ddcc32f55ba1981166f16bf55c03c43165b098932208a5fb4c9c64192650f0c",
            platforms = setOf("wy", "tx", "kw", "kg", "mg"),
            domains = listOf(
                "api.chksz.top", "mcp.nianxinxz.com", "metingapi.nanorocky.top", "music.haitangw.cc",
                "music.xn--q35am7h.site", "nmobi.kuwo.cn", "tang.api.s01s.cn", "www.97abc.com", "yy.zddyr.top",
            ),
        ),
    )

    val providerIds: Set<String> = sources.mapTo(linkedSetOf()) { it.id }

    /** Returns labels for sources that could not be safely restored; other bundles still install. */
    fun ensure(context: Context, root: File): List<String> {
        root.mkdirs()
        return sources.mapNotNull { source ->
            try {
                ensureOne(context, root, source)
                null
            } catch (_: Exception) {
                source.asset
            }
        }
    }

    fun removed(root: File, id: String) {
        sources.firstOrNull { it.id == id }?.let { writeMarker(root, it, "removed") }
    }

    private fun ensureOne(context: Context, root: File, source: Source) {
        val marker = markerFile(root, source)
        val destination = File(root, source.id)
        val markerValue = marker.takeIf(File::isFile)?.readText()
        if (markerValue == "removed" || markerValue == "external") return
        if (markerValue == source.packageSha256 && destination.isDirectory) return
        if (markerValue == null && destination.exists()) {
            // Preserve an independently imported/user-owned package with the same content ID.
            writeMarker(root, source, "external")
            return
        }
        check(markerValue == null || markerValue == source.packageSha256) { "Bundled LX marker is invalid" }

        val bytes = context.assets.open("music-sources/${source.asset}").use { it.readBytes() }
        check(sha256(bytes) == source.packageSha256) { "Bundled LX package integrity check failed" }
        val temporary = File(root, ".lx-${source.id.substringAfterLast('.')}-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val names = mutableSetOf<String>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    check(!entry.isDirectory && entry.name in packageFiles && names.add(entry.name))
                    val content = zip.readBytes()
                    check(content.size <= MAX_PACKAGE_FILE_BYTES)
                    File(temporary, entry.name).writeBytes(content)
                }
            }
            check(names == packageFiles)
            val manifest = PluginManifest.parse(File(temporary, "manifest.json").readText())
            val scriptBytes = File(temporary, "index.js").readBytes()
            check(sha256(scriptBytes) == source.scriptSha256)
            check(manifest.id == source.id && manifest.providerId == source.id)
            check(manifest.compatibility == "lx" && manifest.capabilities == setOf("playback.resolve"))
            check(manifest.compatibilityPlatforms == source.platforms)
            check(manifest.permissions.network == source.domains)
            check(manifest.id == "compat.lx.${source.scriptSha256.take(40)}")
            check(!destination.exists() && temporary.renameTo(destination))
            writeMarker(root, source, source.packageSha256)
        } finally {
            temporary.deleteRecursively()
        }
    }

    private fun markerFile(root: File, source: Source) =
        File(root, ".bundled-${source.id.substringAfterLast('.')}-lx-v1")

    private fun writeMarker(root: File, source: Source, value: String) {
        val temporary = File(root, ".${markerFile(root, source).name}.tmp")
        temporary.writeText(value)
        check(temporary.renameTo(markerFile(root, source)))
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
