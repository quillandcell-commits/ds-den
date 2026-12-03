package com.quillandcell.dsden.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Cheat(
    var name: String,
    var code: String,
    var enabled: Boolean = true,
    /** False if the emulator couldn't understand the code the last time it was applied. */
    var valid: Boolean = true
)

/** Cheats for one game, stored as JSON in the app's private storage. */
class CheatStore(context: Context, gameId: String) {
    private val file = File(File(context.filesDir, "cheats").apply { mkdirs() }, "$gameId.json")
    val cheats = mutableListOf<Cheat>()

    init {
        if (file.exists()) {
            try {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    cheats.add(Cheat(o.getString("name"), o.getString("code"), o.optBoolean("enabled", true), o.optBoolean("valid", true)))
                }
            } catch (_: Exception) {
            }
        }
    }

    fun save() {
        val arr = JSONArray()
        for (c in cheats) {
            arr.put(JSONObject().put("name", c.name).put("code", c.code).put("enabled", c.enabled).put("valid", c.valid))
        }
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
            // Storage full: the cheats stay as they are in memory for this session.
        }
    }

    val enabledCheats get() = cheats.filter { it.enabled }

    companion object {
        fun deleteFor(context: Context, gameId: String) {
            File(File(context.filesDir, "cheats"), "$gameId.json").delete()
        }
    }
}
