package com.bastion.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CharacterEntry(
    val id: String,
    val name: String,
    val magicPreset: String,
    val braillePath: String,
    val hybridPath: String,
    val isBundled: Boolean
)

data class RemoteRosterItem(
    val id: String,
    val name: String,
    val magicPreset: String,
    val brailleUrl: String,
    val hybridUrl: String,
    val brailleBytes: Long,
    val hybridBytes: Long
)

class CharacterRegistry(private val context: Context) {
    private val prefs = context.getSharedPreferences("bastion_prefs", Context.MODE_PRIVATE)

    fun charactersDir(): File = File(context.filesDir, "characters").apply { mkdirs() }

    fun getSelectedId(): String = prefs.getString("selected_char_id", "dark_crusader") ?: "dark_crusader"

    fun setSelectedId(id: String) {
        prefs.edit().putString("selected_char_id", id).apply()
    }

    fun getStudioUrl(): String {
        val raw = prefs.getString("studio_url", "") ?: ""
        return if (raw == "http://100.99.120.97:8765") "http://100.99.120.97:9843" else raw
    }

    fun setStudioUrl(url: String) {
        prefs.edit().putString("studio_url", url.trim().trimEnd('/')).apply()
    }

    /**
     * Loads all preloaded bundled characters from `assets/atlases/roster.json`
     * PLUS any custom Studio-baked characters downloaded into `filesDir/characters/`.
     */
    fun loadAll(): List<CharacterEntry> {
        val result = mutableListOf<CharacterEntry>()

        // 1. Bundled preloaded characters (Dark Crusader + any preloaded medieval roster!)
        val bundledRaw = runCatching {
            context.assets.open("atlases/roster.json").bufferedReader().use { it.readText() }
        }.getOrNull()

        if (bundledRaw != null) {
            val arr = runCatching { JSONArray(bundledRaw) }.getOrDefault(JSONArray())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                result.add(
                    CharacterEntry(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        magicPreset = o.optString("magic_preset", "umbral_violet"),
                        braillePath = o.getString("braille_asset"),
                        hybridPath = o.getString("hybrid_asset"),
                        isBundled = true
                    )
                )
            }
        }
        if (result.isEmpty()) {
            result.add(
                CharacterEntry(
                    id = "dark_crusader",
                    name = "Dark Crusader",
                    magicPreset = "umbral_violet",
                    braillePath = "atlases/braille_144.dkb",
                    hybridPath = "atlases/hybrid_144.dkh",
                    isBundled = true
                )
            )
        }

        // 2. Downloaded / Studio-baked custom characters in filesDir/characters/<id>/
        val dir = charactersDir()
        dir.listFiles()?.sortedBy { it.name }?.forEach { sub ->
            if (!sub.isDirectory) return@forEach
            val manifestFile = File(sub, "manifest.json")
            if (!manifestFile.isFile) return@forEach
            runCatching {
                val m = JSONObject(manifestFile.readText())
                val id = m.getString("id")
                val bFile = File(sub, m.optString("braille_file", "braille_144.dkb"))
                val hFile = File(sub, m.optString("hybrid_file", "hybrid_144.dkh"))
                if (bFile.isFile && hFile.isFile && result.none { it.id == id }) {
                    result.add(
                        CharacterEntry(
                            id = id,
                            name = m.optString("name", id),
                            magicPreset = m.optString("magic_preset", "umbral_violet"),
                            braillePath = bFile.absolutePath,
                            hybridPath = hFile.absolutePath,
                            isBundled = false
                        )
                    )
                }
            }
        }

        return result
    }

    fun saveDownloadedCharacter(
        id: String,
        name: String,
        magicPreset: String,
        brailleBytes: ByteArray,
        hybridBytes: ByteArray
    ): CharacterEntry {
        val sub = File(charactersDir(), id).apply { mkdirs() }
        val bFile = File(sub, "braille_144.dkb").apply { writeBytes(brailleBytes) }
        val hFile = File(sub, "hybrid_144.dkh").apply { writeBytes(hybridBytes) }
        val manifest = JSONObject().apply {
            put("id", id)
            put("name", name)
            put("magic_preset", magicPreset)
            put("braille_file", bFile.name)
            put("hybrid_file", hFile.name)
        }
        File(sub, "manifest.json").writeText(manifest.toString(2))
        return CharacterEntry(
            id = id,
            name = name,
            magicPreset = magicPreset,
            braillePath = bFile.absolutePath,
            hybridPath = hFile.absolutePath,
            isBundled = false
        )
    }

    fun deleteCustomCharacter(id: String) {
        val sub = File(charactersDir(), id)
        if (sub.exists()) sub.deleteRecursively()
        if (getSelectedId() == id) setSelectedId("dark_crusader")
    }
}
