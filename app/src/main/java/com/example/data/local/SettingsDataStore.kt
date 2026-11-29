package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.kartiDataStore: DataStore<Preferences> by preferencesDataStore(name = "karti_settings")

data class KartiSettings(
    val autoFlashEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val autoFillEnabled: Boolean = true,
    val autoClickEnabled: Boolean = true,
    val saveHistoryEnabled: Boolean = true,
    val floatingBubbleEnabled: Boolean = true,
    val lastNetworkName: String = "",
    val lastBalanceText: String = "",
    val lastTimeLeftText: String = "",
    val lastBalanceNetwork: String = "",
    val lastBalanceCode: String = "",
    val lastBalanceUpdatedAt: Long = 0L
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val AUTO_FLASH = booleanPreferencesKey("auto_flash_enabled")
        val VIBRATION = booleanPreferencesKey("vibration_enabled")
        val AUTO_FILL = booleanPreferencesKey("auto_fill_enabled")
        val AUTO_CLICK = booleanPreferencesKey("auto_click_enabled")
        val SAVE_HISTORY = booleanPreferencesKey("save_history_enabled")
        val FLOATING_BUBBLE = booleanPreferencesKey("floating_bubble_enabled")
        val LAST_NETWORK = stringPreferencesKey("last_network_name")
        val LAST_BALANCE_TEXT = stringPreferencesKey("last_balance_text")
        val LAST_TIME_LEFT_TEXT = stringPreferencesKey("last_time_left_text")
        val LAST_BALANCE_NETWORK = stringPreferencesKey("last_balance_network")
        val LAST_BALANCE_CODE = stringPreferencesKey("last_balance_code")
        val LAST_BALANCE_UPDATED_AT = longPreferencesKey("last_balance_updated_at")
    }

    val settingsFlow: Flow<KartiSettings> = context.kartiDataStore.data.map { prefs ->
        KartiSettings(
            autoFlashEnabled = prefs[Keys.AUTO_FLASH] ?: true,
            vibrationEnabled = prefs[Keys.VIBRATION] ?: true,
            autoFillEnabled = prefs[Keys.AUTO_FILL] ?: true,
            autoClickEnabled = prefs[Keys.AUTO_CLICK] ?: true,
            saveHistoryEnabled = prefs[Keys.SAVE_HISTORY] ?: true,
            floatingBubbleEnabled = prefs[Keys.FLOATING_BUBBLE] ?: true,
            lastNetworkName = prefs[Keys.LAST_NETWORK] ?: "",
            lastBalanceText = prefs[Keys.LAST_BALANCE_TEXT] ?: "",
            lastTimeLeftText = prefs[Keys.LAST_TIME_LEFT_TEXT] ?: "",
            lastBalanceNetwork = prefs[Keys.LAST_BALANCE_NETWORK] ?: "",
            lastBalanceCode = prefs[Keys.LAST_BALANCE_CODE] ?: "",
            lastBalanceUpdatedAt = prefs[Keys.LAST_BALANCE_UPDATED_AT] ?: 0L
        )
    }

    suspend fun setAutoFlash(enabled: Boolean) {
        context.kartiDataStore.edit { it[Keys.AUTO_FLASH] = enabled }
    }

    suspend fun setVibration(enabled: Boolean) {
        context.kartiDataStore.edit { it[Keys.VIBRATION] = enabled }
    }

    suspend fun setAutoFill(enabled: Boolean) {
        context.kartiDataStore.edit { it[Keys.AUTO_FILL] = enabled }
    }

    suspend fun setAutoClick(enabled: Boolean) {
        context.kartiDataStore.edit { it[Keys.AUTO_CLICK] = enabled }
    }

    suspend fun setSaveHistory(enabled: Boolean) {
        context.kartiDataStore.edit { it[Keys.SAVE_HISTORY] = enabled }
    }

    suspend fun setFloatingBubble(enabled: Boolean) {
        context.kartiDataStore.edit { it[Keys.FLOATING_BUBBLE] = enabled }
    }

    suspend fun setLastNetworkName(name: String) {
        context.kartiDataStore.edit { it[Keys.LAST_NETWORK] = name }
    }

    suspend fun saveLastBalanceInfo(
        balanceText: String,
        timeLeftText: String,
        networkName: String,
        cardCode: String,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        if (balanceText.isBlank() && timeLeftText.isBlank()) return
        context.kartiDataStore.edit { prefs ->
            prefs[Keys.LAST_BALANCE_TEXT] = balanceText
            prefs[Keys.LAST_TIME_LEFT_TEXT] = timeLeftText
            prefs[Keys.LAST_BALANCE_NETWORK] = networkName
            prefs[Keys.LAST_BALANCE_CODE] = cardCode
            prefs[Keys.LAST_BALANCE_UPDATED_AT] = updatedAt
        }
    }
}
