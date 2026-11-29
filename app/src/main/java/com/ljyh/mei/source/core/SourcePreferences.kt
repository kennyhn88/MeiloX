package com.ljyh.mei.source.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.core.DataStore
import com.google.gson.Gson
import com.ljyh.mei.source.api.*
import com.ljyh.mei.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class SourceSettings(
    val autoFallbackEnabled: Boolean = true,
    val preferOriginalProvider: Boolean = true,
    val fallbackOrder: List<String> = listOf(ProviderInstanceId.scriptDefault(ProviderIds.KULAO_LX).value),
    val preferredBrowseProvider: String = ProviderIds.APPLE_MUSIC,
    val preferredSearchProvider: String = ProviderIds.APPLE_MUSIC,
    val disabledTrackFallbacks: Set<String> = emptySet(),
    val manualMatches: Map<String, String> = emptyMap(),
    val allowAlternateVersions: Boolean = false,
)

@Singleton
class SourcePreferences internal constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.dataStore)
    private val gson = Gson()
    private val key = stringPreferencesKey("source_settings_v1")
    private val appleMusicDefaultsAppliedKey = booleanPreferencesKey("apple_music_defaults_v1_applied")
    @Volatile
    var latest: SourceSettings? = null
        private set

    fun seed(prefs: Preferences): SourceSettings = decode(prefs).also { latest = it }

    private fun decode(prefs: Preferences): SourceSettings =
        prefs[key]?.let { runCatching { gson.fromJson(it, SourceSettings::class.java) }.getOrNull() } ?: SourceSettings()

    val settings: Flow<SourceSettings> = store.data.map { prefs ->
        decode(prefs).also { latest = it }
    }
    suspend fun snapshot(): SourceSettings = settings.first()
    suspend fun update(transform: (SourceSettings) -> SourceSettings) {
        store.edit { prefs ->
            val old = prefs[key]?.let { runCatching { gson.fromJson(it, SourceSettings::class.java) }.getOrNull() } ?: SourceSettings()
            prefs[key] = gson.toJson(transform(old))
        }
    }
    suspend fun ensureAppleMusicDefaults(playbackInstanceId: String?) {
        store.edit { prefs ->
            if (prefs[appleMusicDefaultsAppliedKey] == true) return@edit
            val old = decode(prefs)
            val fallbackOrder = playbackInstanceId?.takeIf(String::isNotBlank)?.let { id ->
                (listOf(id) + old.fallbackOrder.filterNot { it == id || it == ProviderIds.KULAO_LX }).distinct()
            } ?: old.fallbackOrder.filterNot { it == ProviderIds.KULAO_LX }
            prefs[key] = gson.toJson(old.copy(
                autoFallbackEnabled = true,
                fallbackOrder = fallbackOrder,
                preferredBrowseProvider = ProviderIds.APPLE_MUSIC,
                preferredSearchProvider = ProviderIds.APPLE_MUSIC,
            ))
            prefs[appleMusicDefaultsAppliedKey] = true
        }
    }
    suspend fun ensureBundledLxFallbacks(instanceIds: Collection<String>) {
        val additions = instanceIds.filter(String::isNotBlank).distinct()
        if (additions.isEmpty()) return
        store.edit { prefs ->
            val old = decode(prefs)
            val merged = (old.fallbackOrder + additions).distinct()
            if (merged != old.fallbackOrder) prefs[key] = gson.toJson(old.copy(fallbackOrder = merged))
        }
    }
    suspend fun bind(origin: TrackRef, target: TrackRef) = update {
        it.copy(manualMatches = it.manualMatches + (TrackRefCodec.encode(origin) + "|" + target.providerId to TrackRefCodec.encode(target)))
    }
}
