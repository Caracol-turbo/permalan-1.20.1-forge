package dev.permalan.host

import com.google.gson.Gson
import com.google.gson.GsonBuilder

data class ModChange(val id: String, val cloudVersion: String, val localVersion: String)

data class ModDiff(val missing: List<String>, val extra: List<String>, val changed: List<ModChange>) {
    val blocking: Boolean get() = missing.isNotEmpty()      // world uses mods this host lacks
    val isEmpty: Boolean get() = missing.isEmpty() && extra.isEmpty() && changed.isEmpty()
}

object ModList {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    private data class Payload(
        val version: Int = 1,
        val mods: List<String>? = null,
        val nested: List<String>? = null,
    )

    /** Entries are "id@version". Splits at the FIRST '@'. Entries without '@' have version "". */
    fun diff(cloud: List<String>, local: List<String>): ModDiff {
        val cloudMap = parse(cloud)
        val localMap = parse(local)

        val missing = ArrayList<String>()
        val changed = ArrayList<ModChange>()
        for ((id, cloudVer) in cloudMap) {
            val localVer = localMap[id]
            if (localVer == null) {
                missing.add(id)
            } else if (localVer != cloudVer) {
                changed.add(ModChange(id, cloudVer, localVer))
            }
        }

        val extra = ArrayList<String>()
        for (id in localMap.keys) {
            if (id !in cloudMap) {
                extra.add(id)
            }
        }

        missing.sort()
        extra.sort()
        changed.sortBy { it.id }
        return ModDiff(missing, extra, changed)
    }

    fun toJson(mods: List<String>, nested: Set<String> = emptySet()): ByteArray =
        gson.toJson(
            Payload(
                version = 1,
                mods = mods.sorted(),
                nested = if (nested.isEmpty()) null else nested.sorted(),
            ),
        ).toByteArray(Charsets.UTF_8)

    fun fromJson(bytes: ByteArray): List<String> {
        val payload = gson.fromJson(String(bytes, Charsets.UTF_8), Payload::class.java)
        return payload?.mods ?: emptyList()
    }

    fun nestedFromJson(bytes: ByteArray): Set<String> = try {
        val payload = gson.fromJson(String(bytes, Charsets.UTF_8), Payload::class.java)
        payload?.nested?.toSet() ?: emptySet()
    } catch (e: Exception) {
        emptySet()
    }

    private fun parse(entries: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>(entries.size)
        for (entry in entries) {
            val idx = entry.indexOf('@')
            if (idx < 0) {
                map[entry] = ""
            } else {
                map[entry.substring(0, idx)] = entry.substring(idx + 1)
            }
        }
        return map
    }
}
