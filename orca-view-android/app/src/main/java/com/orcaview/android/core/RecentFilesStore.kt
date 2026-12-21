package com.orcaview.android.core

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 最近打开文件持久化记录（最多保存 15 条，支持 SAF 持久化权限一键重开）。
 */
data class RecentFileEntry(
    val uriString: String,
    val displayName: String,
    val sizeBytes: Long,
    val openedAtMs: Long,
)

object RecentFilesStore {
    private const val KEY_RECENTS = "recent_files_v1_json"
    private const val MAX_ITEMS = 15

    fun load(prefs: SharedPreferences): List<RecentFileEntry> {
        val raw = prefs.getString(KEY_RECENTS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<RecentFileEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uri = o.optString("uri")
                val name = o.optString("name")
                if (uri.isNotBlank() && name.isNotBlank()) {
                    list.add(RecentFileEntry(uri, name, o.optLong("size", 0L), o.optLong("ts", 0L)))
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun record(prefs: SharedPreferences, entry: RecentFileEntry): List<RecentFileEntry> {
        val existing = load(prefs).filterNot { it.uriString == entry.uriString }
        val updated = (listOf(entry) + existing).take(MAX_ITEMS)
        save(prefs, updated)
        return updated
    }

    fun clear(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_RECENTS).apply()
    }

    private fun save(prefs: SharedPreferences, items: List<RecentFileEntry>) {
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("uri", it.uriString)
                    .put("name", it.displayName)
                    .put("size", it.sizeBytes)
                    .put("ts", it.openedAtMs)
            )
        }
        prefs.edit().putString(KEY_RECENTS, arr.toString()).apply()
    }
}
