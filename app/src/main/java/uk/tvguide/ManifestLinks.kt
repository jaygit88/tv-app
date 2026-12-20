package uk.tvguide

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** An intent filter in another app that accepts links (has <data> with a scheme). */
data class LinkFilter(
    val activity: String,
    val actions: List<String>,
    val schemes: List<String>,
    val hosts: List<String>,
    val paths: List<String>,
) {
    /** e.g. "https://www.bbc.co.uk/iplayer*" */
    fun describe(): String {
        val hostPart = hosts.ifEmpty { listOf("") }
        val pathPart = paths.ifEmpty { listOf("") }
        return schemes.flatMap { s -> hostPart.flatMap { h -> pathPart.map { p -> "$s://$h$p" } } }
            .joinToString("  ")
    }
}

/**
 * Reads which links an installed app accepts, from the compiled AndroidManifest.xml in its
 * APK (APKs are readable by other apps). Used by the diagnostics screen to work out how to
 * open a channel directly in an app.
 */
object ManifestLinks {
    fun forPackage(context: Context, pkg: String): List<LinkFilter> {
        val apk = context.packageManager.getApplicationInfo(pkg, 0).sourceDir
        val bytes = ZipFile(apk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return emptyList()
            zip.getInputStream(entry).use { it.readBytes() }
        }
        return parse(bytes)
    }

    // Android attribute resource ids, used when an attribute's name string has been stripped.
    private val ATTR_IDS = mapOf(
        0x01010003 to "name", 0x01010027 to "scheme", 0x01010028 to "host",
        0x0101002a to "path", 0x0101002b to "pathPrefix", 0x0101002c to "pathPattern",
        0x010102e1 to "targetActivity",
    )

    fun parse(bytes: ByteArray): List<LinkFilter> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var strings = emptyList<String>()
        var resIds = IntArray(0)
        val out = ArrayList<LinkFilter>()

        var activity: String? = null
        var inFilter = false
        val actions = ArrayList<String>()
        val schemes = ArrayList<String>()
        val hosts = ArrayList<String>()
        val paths = ArrayList<String>()

        var pos = 8
        while (pos + 8 <= bytes.size) {
            val type = b.getShort(pos).toInt() and 0xffff
            val headerSize = b.getShort(pos + 2).toInt() and 0xffff
            val size = b.getInt(pos + 4)
            if (size <= 0) break
            when (type) {
                0x0001 -> strings = readStringPool(b, pos, headerSize)
                0x0180 -> resIds = IntArray((size - headerSize) / 4) { b.getInt(pos + headerSize + it * 4) }
                0x0102 -> {
                    val name = strings.getOrElse(b.getInt(pos + 20)) { "" }
                    val attrStart = b.getShort(pos + 24).toInt() and 0xffff
                    val attrSize = b.getShort(pos + 26).toInt() and 0xffff
                    val attrCount = b.getShort(pos + 28).toInt() and 0xffff
                    val attrs = HashMap<String, String>()
                    for (i in 0 until attrCount) {
                        val a = pos + 16 + attrStart + i * attrSize
                        val nameIdx = b.getInt(a + 4)
                        val raw = b.getInt(a + 8)
                        val dataType = b.get(a + 15).toInt() and 0xff
                        val data = b.getInt(a + 16)
                        val key = strings.getOrNull(nameIdx)?.ifEmpty { null }
                            ?: resIds.getOrNull(nameIdx)?.let { ATTR_IDS[it] } ?: continue
                        attrs[key] = when {
                            raw != -1 -> strings.getOrElse(raw) { "" }
                            dataType == 0x03 -> strings.getOrElse(data) { "" }
                            dataType == 0x01 -> "@" + Integer.toHexString(data)
                            else -> data.toString()
                        }
                    }
                    when (name) {
                        "activity", "activity-alias" -> activity = attrs["name"]
                        "intent-filter" -> if (activity != null) {
                            inFilter = true
                            actions.clear(); schemes.clear(); hosts.clear(); paths.clear()
                        }
                        "action" -> if (inFilter) attrs["name"]?.let { actions += it }
                        "data" -> if (inFilter) {
                            attrs["scheme"]?.let { schemes += it }
                            attrs["host"]?.let { hosts += it }
                            attrs["path"]?.let { paths += it }
                            attrs["pathPrefix"]?.let { paths += "$it*" }
                            attrs["pathPattern"]?.let { paths += "~$it" }
                        }
                    }
                }
                0x0103 -> {
                    when (strings.getOrElse(b.getInt(pos + 20)) { "" }) {
                        "intent-filter" -> if (inFilter) {
                            inFilter = false
                            if (schemes.isNotEmpty()) {
                                out += LinkFilter(activity!!, actions.toList(), schemes.distinct(), hosts.distinct(), paths.distinct())
                            }
                        }
                        "activity", "activity-alias" -> activity = null
                    }
                }
            }
            pos += size
        }
        return out
    }

    private fun readStringPool(b: ByteBuffer, start: Int, headerSize: Int): List<String> {
        val count = b.getInt(start + 8)
        val utf8 = b.getInt(start + 16) and 0x100 != 0
        val stringsStart = b.getInt(start + 20)
        return (0 until count).map { i ->
            var p = start + stringsStart + b.getInt(start + headerSize + i * 4)
            if (utf8) {
                if (b.get(p).toInt() and 0x80 != 0) p += 2 else p += 1 // length in characters
                var n = b.get(p).toInt() and 0xff
                p += 1
                if (n and 0x80 != 0) {
                    n = ((n and 0x7f) shl 8) or (b.get(p).toInt() and 0xff)
                    p += 1
                }
                String(ByteArray(n) { b.get(p + it) }, Charsets.UTF_8)
            } else {
                var n = b.getShort(p).toInt() and 0xffff
                p += 2
                if (n and 0x8000 != 0) {
                    n = ((n and 0x7fff) shl 16) or (b.getShort(p).toInt() and 0xffff)
                    p += 2
                }
                String(CharArray(n) { b.getChar(p + it * 2) })
            }
        }
    }
}
