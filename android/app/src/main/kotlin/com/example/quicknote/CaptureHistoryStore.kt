package com.example.quicknote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object CaptureHistoryStore {
    private const val PREFS_NAME = "quicknote_capture_history"
    private const val KEY_RECORDS = "records"
    private const val MAX_RECORDS = 50

    fun saveRecord(context: Context, record: JSONObject) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existingJson = prefs.getString(KEY_RECORDS, "[]") ?: "[]"
        val currentArray = try {
            JSONArray(existingJson)
        } catch (_: Exception) {
            JSONArray()
        }

        val updated = JSONArray()
        updated.put(record)
        val limit = minOf(currentArray.length(), MAX_RECORDS - 1)
        for (i in 0 until limit) {
            updated.put(currentArray.getJSONObject(i))
        }

        prefs.edit().putString(KEY_RECORDS, updated.toString()).apply()
    }

    fun getRecordsJson(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_RECORDS, "[]") ?: "[]"
    }

    fun clear(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_RECORDS).apply()
    }
}
