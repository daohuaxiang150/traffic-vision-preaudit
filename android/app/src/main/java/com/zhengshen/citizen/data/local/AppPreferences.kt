package com.zhengshen.citizen.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zhengshen.citizen.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Context.citizenPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "zhengshen_citizen_prefs")

data class StoredSession(
    val baseUrl: String = BuildConfig.DEFAULT_BASE_URL,
    val accessToken: String = "",
    val refreshToken: String = "",
    val userId: String = "",
    val username: String = "",
    val realName: String = "",
    val role: String = "",
    val badgeNo: String? = null,
    val amapPrivacyAccepted: Boolean = false,
    val regionCachedAtMs: Long = 0L,
) {
    val isLoggedIn: Boolean
        get() = accessToken.isNotBlank() && username.isNotBlank()

    val isCitizen: Boolean
        get() = role == "ROLE_CITIZEN"
}

class AppPreferences(context: Context) {
    private val dataStore = context.applicationContext.citizenPrefsDataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _session = MutableStateFlow(StoredSession())
    val sessionFlow: StateFlow<StoredSession> = _session.asStateFlow()

    init {
        scope.launch {
            dataStore.data.collect { prefs ->
                _session.value = mapPrefs(prefs)
            }
        }
    }

    suspend fun awaitInitialLoad(): StoredSession {
        val loaded = mapPrefs(dataStore.data.first())
        _session.value = loaded
        return loaded
    }

    fun currentSession(): StoredSession = _session.value

    suspend fun updateBaseUrl(rawUrl: String) {
        val normalized = normalizeBaseUrl(rawUrl)
        dataStore.edit { it[KEY_BASE_URL] = normalized }
        _session.value = _session.value.copy(baseUrl = normalized)
    }

    suspend fun saveAuth(
        accessToken: String,
        refreshToken: String,
        userId: String,
        username: String,
        realName: String,
        role: String,
        badgeNo: String?,
    ) {
        dataStore.edit {
            it[KEY_ACCESS_TOKEN] = accessToken
            it[KEY_REFRESH_TOKEN] = refreshToken
            it[KEY_USER_ID] = userId
            it[KEY_USERNAME] = username
            it[KEY_REAL_NAME] = realName
            it[KEY_ROLE] = role
            if (badgeNo != null) it[KEY_BADGE_NO] = badgeNo else it.remove(KEY_BADGE_NO)
        }
        _session.value = _session.value.copy(
            accessToken = accessToken,
            refreshToken = refreshToken,
            userId = userId,
            username = username,
            realName = realName,
            role = role,
            badgeNo = badgeNo,
        )
    }

    suspend fun clearAuth() {
        dataStore.edit {
            it.remove(KEY_ACCESS_TOKEN)
            it.remove(KEY_REFRESH_TOKEN)
            it.remove(KEY_USER_ID)
            it.remove(KEY_USERNAME)
            it.remove(KEY_REAL_NAME)
            it.remove(KEY_ROLE)
            it.remove(KEY_BADGE_NO)
        }
        _session.value = _session.value.copy(
            accessToken = "",
            refreshToken = "",
            userId = "",
            username = "",
            realName = "",
            role = "",
            badgeNo = null,
        )
    }

    suspend fun setAmapPrivacyAccepted(accepted: Boolean) {
        dataStore.edit { it[KEY_AMAP_PRIVACY] = accepted }
        _session.value = _session.value.copy(amapPrivacyAccepted = accepted)
    }

    suspend fun setRegionCachedAt(epochMs: Long) {
        dataStore.edit { it[KEY_REGION_CACHED_AT] = epochMs }
        _session.value = _session.value.copy(regionCachedAtMs = epochMs)
    }

    private fun mapPrefs(prefs: Preferences): StoredSession = StoredSession(
        baseUrl = normalizeBaseUrl(prefs[KEY_BASE_URL] ?: BuildConfig.DEFAULT_BASE_URL),
        accessToken = prefs[KEY_ACCESS_TOKEN].orEmpty(),
        refreshToken = prefs[KEY_REFRESH_TOKEN].orEmpty(),
        userId = prefs[KEY_USER_ID].orEmpty(),
        username = prefs[KEY_USERNAME].orEmpty(),
        realName = prefs[KEY_REAL_NAME].orEmpty(),
        role = prefs[KEY_ROLE].orEmpty(),
        badgeNo = prefs[KEY_BADGE_NO],
        amapPrivacyAccepted = prefs[KEY_AMAP_PRIVACY] ?: false,
        regionCachedAtMs = prefs[KEY_REGION_CACHED_AT] ?: 0L,
    )

    companion object {
        private val KEY_BASE_URL = stringPreferencesKey("base_url")
        private val KEY_ACCESS_TOKEN = stringPreferencesKey("access_token")
        private val KEY_REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        private val KEY_USER_ID = stringPreferencesKey("user_id")
        private val KEY_USERNAME = stringPreferencesKey("username")
        private val KEY_REAL_NAME = stringPreferencesKey("real_name")
        private val KEY_ROLE = stringPreferencesKey("role")
        private val KEY_BADGE_NO = stringPreferencesKey("badge_no")
        private val KEY_AMAP_PRIVACY = booleanPreferencesKey("amap_privacy_accepted")
        private val KEY_REGION_CACHED_AT = longPreferencesKey("region_cached_at_ms")

        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return BuildConfig.DEFAULT_BASE_URL
            val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
            return withScheme.removeSuffix("/api/v1").trimEnd('/')
        }
    }
}
