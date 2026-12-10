package ui.scene

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import helper.RemoteConfigFetchResult
import helper.RemoteConfigHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import store.AppFlowStore

class DebugViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            AppFlowStore.homeTabList.collectLatest { homeTabList ->
                val snapshot = RemoteConfigHelper.getSnapshot()
                _uiState.update {
                    it.copy(
                        homeTabList = homeTabList,
                        remoteConfigVersion = snapshot.version,
                        remoteConfigEtag = snapshot.etag
                    )
                }
            }
        }
    }

    fun refreshRemoteConfig() {
        if (_uiState.value.isRefreshing) {
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, lastRefreshStatus = "Refreshing...") }
            val result = RemoteConfigHelper.fetchAndActivate(force = true)
            val snapshot = RemoteConfigHelper.getSnapshot()
            val statusText = when (result) {
                is RemoteConfigFetchResult.Updated -> "Updated (200)"
                is RemoteConfigFetchResult.NotModified -> "Not Modified (304)"
                RemoteConfigFetchResult.SkippedByCooldown -> "Skipped (Cooldown)"
                is RemoteConfigFetchResult.Failure -> "Failed: ${result.reason}"
            }
            _uiState.update {
                it.copy(
                    isRefreshing = false,
                    remoteConfigVersion = snapshot.version,
                    remoteConfigEtag = snapshot.etag,
                    lastRefreshStatus = statusText
                )
            }
        }
    }

    private fun loadInitialState(): DebugState {
        val snapshot = RemoteConfigHelper.getSnapshot()
        return DebugState(
            remoteConfigVersion = snapshot.version,
            remoteConfigEtag = snapshot.etag
        )
    }
}

data class DebugState(
    val homeTabList: String = "",
    val remoteConfigVersion: String = "",
    val remoteConfigEtag: String = "",
    val isRefreshing: Boolean = false,
    val lastRefreshStatus: String = ""
)