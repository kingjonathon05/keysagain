package app.keysagain.update.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.update.Release
import app.keysagain.update.ReleaseChannel
import app.keysagain.update.data.UpdateRepository
import app.keysagain.update.data.UpdateState
import app.keysagain.update.install.InstallState
import app.keysagain.update.install.RollbackHelper
import app.keysagain.update.install.UpdateInstallManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UpdatesViewModel @Inject constructor(
    private val repository: UpdateRepository,
    private val installer: UpdateInstallManager,
    private val rollback: RollbackHelper,
) : ViewModel() {

    val state: StateFlow<UpdateState> = repository.state
    val install: StateFlow<InstallState> = installer.state

    /** Tag of the release selected in the earlier-versions list (keyboard Next/Previous moves it). */
    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch { repository.check(force = false) }
    }

    fun checkNow() { viewModelScope.launch { repository.check(force = true) } }

    fun setBeta(enabled: Boolean) {
        viewModelScope.launch { repository.setChannel(if (enabled) ReleaseChannel.BETA else ReleaseChannel.STABLE) }
    }

    fun installUpdate() { state.value.update?.let(installer::install) }
    fun cancelInstall() = installer.cancel()
    fun dismissInstallError() = installer.dismissError()
    fun onResume() = installer.onResume()
    fun confirmationShown() = installer.confirmationShown()
    fun permissionSettingsIntent(): Intent = installer.permissionSettingsIntent()

    fun select(tag: String?) { _selected.value = if (_selected.value == tag) null else tag }

    fun moveSelection(delta: Int) {
        val list = state.value.rollback
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.tag == _selected.value }
        val next = if (i < 0) (if (delta > 0) 0 else list.lastIndex) else (i + delta).coerceIn(0, list.lastIndex)
        _selected.value = list[next].tag
    }

    fun downloadForRollback(release: Release) {
        val id = runCatching { rollback.downloadToDownloads(release) }.getOrNull()
        _message.value = if (id != null) "Saving ${release.apk?.name} to Downloads. You'll get a notification when it's done."
        else "Couldn't start the download. Open the release page instead."
    }

    fun viewDownloadsIntent(): Intent = rollback.viewDownloadsIntent()
    fun appSettingsIntent(): Intent = rollback.appSettingsIntent()
    fun messageShown() { _message.value = null }
}

/** Small ViewModel behind [UpdateBanner]; shares the singleton repository with the Updates screen. */
@HiltViewModel
class UpdateBannerViewModel @Inject constructor(private val repository: UpdateRepository) : ViewModel() {
    val state: StateFlow<UpdateState> = repository.state

    fun dismiss() {
        val code = state.value.update?.versionCode ?: return
        viewModelScope.launch { repository.dismiss(code) }
    }
}
