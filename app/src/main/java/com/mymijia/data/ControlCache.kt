package com.mymijia.data

import android.content.Context
import com.mymijia.model.ManualControl
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A home we have seen before: enough to query its manual scenes directly. */
@Serializable
data class HomeRef(
    val homeId: Long,
    val ownerUid: Long,
)

/** Snapshot of the last successful load, shown while a refresh runs in background. */
@Serializable
data class ControlSnapshot(
    val userId: String,
    val savedAt: Long,
    val homes: List<HomeRef>,
    val controls: List<ManualControl>,
)

/**
 * Caches the manual controls (and the homes they came from) so the watch can
 * render the list immediately on launch and only use the network to refresh.
 */
class ControlCache(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("controls", Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun read(userId: String): ControlSnapshot? {
        val raw = prefs.getString(KEY_SNAPSHOT, null) ?: return null
        return runCatching { json.decodeFromString(ControlSnapshot.serializer(), raw) }
            .getOrNull()
            ?.takeIf { it.userId == userId }
    }

    fun write(snapshot: ControlSnapshot) {
        prefs.edit()
            .putString(KEY_SNAPSHOT, json.encodeToString(ControlSnapshot.serializer(), snapshot))
            .apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_SNAPSHOT).apply()
    }

    private companion object {
        const val KEY_SNAPSHOT = "snapshot"
    }
}
