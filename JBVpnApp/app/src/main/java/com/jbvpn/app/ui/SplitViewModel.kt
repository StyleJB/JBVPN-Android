package com.jbvpn.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.vpn.AppCatalog
import com.jbvpn.app.vpn.AppEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SplitViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = ServiceLocator.prefs

    private val _all = MutableStateFlow<List<AppEntry>>(emptyList())
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private var includeSystem = false

    private val _showSystem = MutableStateFlow(false)
    val showSystem: StateFlow<Boolean> = _showSystem.asStateFlow()

    /** Выбранные приложения (package name). */
    val selected: StateFlow<Set<String>> = prefs.settings
        .map { it.selectedApps }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Отфильтрованный по поиску список. */
    val filtered: StateFlow<List<AppEntry>> =
        combine(_all, _query) { list, q ->
            if (q.isBlank()) list
            else list.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        load()
    }

    fun setShowSystem(show: Boolean) {
        if (_showSystem.value == show) return
        _showSystem.value = show
        load(show)
    }

    fun load(includeSystemApps: Boolean = includeSystem) {
        includeSystem = includeSystemApps
        viewModelScope.launch {
            _loading.value = true
            val ctx = getApplication<Application>()
            _all.value = AppCatalog.load(
                context = ctx,
                ownPackage = ctx.packageName,
                includeSystem = includeSystemApps
            )
            _loading.value = false
        }
    }

    fun setQuery(q: String) {
        _query.value = q
    }

    fun toggle(pkg: String, checked: Boolean) {
        viewModelScope.launch {
            val current = prefs.settings.first().selectedApps
            val next = if (checked) current + pkg else current - pkg
            prefs.setSelectedApps(next)
        }
    }

    fun selectAll() {
        viewModelScope.launch {
            prefs.setSelectedApps(filtered.value.map { it.packageName }.toSet())
        }
    }

    fun deselectAll() {
        viewModelScope.launch {
            prefs.setSelectedApps(emptySet())
        }
    }
}
