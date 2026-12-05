package com.pcpower.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appStore by preferencesDataStore("app")

/** Preferencias de la app que no son secretas. */
object AppPrefs {
    private val LAST_SEEN_CODE = intPreferencesKey("last_seen_version_code")
    private val FAKE_UPDATE = booleanPreferencesKey("fake_update")

    suspend fun lastSeenVersionCode(context: Context): Int =
        context.appStore.data.first()[LAST_SEEN_CODE] ?: 0

    suspend fun setLastSeenVersionCode(context: Context, code: Int) {
        context.appStore.edit { it[LAST_SEEN_CODE] = code }
    }

    fun fakeUpdate(context: Context): Flow<Boolean> = context.appStore.data.map { it[FAKE_UPDATE] ?: false }

    suspend fun setFakeUpdate(context: Context, on: Boolean) {
        context.appStore.edit { it[FAKE_UPDATE] = on }
    }
}
