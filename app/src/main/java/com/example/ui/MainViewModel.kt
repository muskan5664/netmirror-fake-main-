package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.map
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.catch
import java.io.IOException

enum class AppMode { UNKNOWN, PARENT, CHILD }

class MainViewModel(private val container: AppContainer) : ViewModel() {
    private val modeKey = stringPreferencesKey("app_mode")

    val appMode = container.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val mode = when (prefs[modeKey]) {
                "PARENT" -> AppMode.PARENT
                "CHILD" -> AppMode.CHILD
                else -> AppMode.UNKNOWN
            }
            if (mode != AppMode.UNKNOWN) {
                container.saveAppModeSync(mode.name)
            }
            mode
        }

    fun setAppMode(mode: AppMode) {
        container.saveAppModeSync(mode.name)
        viewModelScope.launch {
            container.dataStore.edit { prefs ->
                prefs[modeKey] = mode.name
            }
        }
    }
}

class MainViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return MainViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
