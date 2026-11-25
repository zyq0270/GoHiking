package com.gohiking.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DataStoreSettingsRepositoryTest {
    @Test
    fun `读取失败不会静默返回默认设置`() = runBlocking {
        val store = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow { throw IOException("corrupted preferences") }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                error("not used")
            }
        }

        val failure = runCatching { DataStoreSettingsRepository(store).settings.first() }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test
    fun `批量设置事务失败时不会留下部分修改`() = runTest {
        val file = File.createTempFile("gohiking-settings", ".preferences_pb")
        file.delete()
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repository = DataStoreSettingsRepository(store)
        repository.setAlertDistanceIntervalM(200)

        val failure = runCatching {
            repository.editPreferences { prefs ->
                prefs[intPreferencesKey(SettingsKeys.ALERT_DISTANCE_INTERVAL_M)] = 300
                prefs[booleanPreferencesKey(SettingsKeys.ALERT_MASTER_ENABLED)] = false
                error("simulated restore failure")
            }
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        val settings = repository.settings.first()
        assertEquals(200, settings.alertDistanceIntervalM)
        assertEquals(true, settings.alertMasterEnabled)
    }
}
