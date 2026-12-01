package com.mymijia.data

import android.content.Context
import kotlinx.serialization.json.Json
import miwu.miot.model.MiotUser

/**
 * Stores the Xiaomi account session in SharedPreferences.
 * The password itself is never persisted.
 */
class SessionStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("session", Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun read(): MiotUser? {
        val raw = prefs.getString(KEY_USER, null) ?: return null
        return runCatching { json.decodeFromString(MiotUser.serializer(), raw) }
            .getOrElse {
                prefs.edit().remove(KEY_USER).apply()
                null
            }
    }

    fun write(user: MiotUser) {
        prefs.edit().putString(KEY_USER, json.encodeToString(MiotUser.serializer(), user)).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_USER).apply()
    }

    private companion object {
        const val KEY_USER = "user"
    }
}
