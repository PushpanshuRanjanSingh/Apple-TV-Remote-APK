package com.appletvremote.app.ui.remote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.appletvremote.app.BuildConfig
import com.appletvremote.app.data.AppleTvRepository
import com.appletvremote.app.model.AppItem
import com.appletvremote.app.model.DiscoveredDevice
import com.appletvremote.app.model.InputAction
import com.appletvremote.app.model.PlaybackState
import com.appletvremote.app.model.RemoteCommand
import com.appletvremote.app.model.RemoteControllerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class RemoteTab {
  REMOTE,
  APPS,
}

data class RemoteUiState(
  val devices: List<DiscoveredDevice> = emptyList(),
  val controller: RemoteControllerState = RemoteControllerState(),
  val isScanning: Boolean = false,
  val manualHost: String = "",
  val activeTab: RemoteTab = RemoteTab.REMOTE,
  val appSearchQuery: String = "",
  val pairingDevice: DiscoveredDevice? = null,
  val pairingError: String? = null,
  val isPairingBusy: Boolean = false,
  val isKeyboardVisible: Boolean = false,
  val showConnectionInfo: Boolean = false,
  val toastMessage: String? = null,
  val toastIsError: Boolean = false,
  val livePositionSec: Int = 0,
  val isDebugToolsEnabled: Boolean = BuildConfig.ENABLE_DEBUG_TOOLS,
)

class RemoteViewModel(application: Application) : AndroidViewModel(application) {

  private val repository = AppleTvRepository(application.applicationContext)

  private data class LocalUiState(
    val isScanning: Boolean = false,
    val manualHost: String = "",
    val activeTab: RemoteTab = RemoteTab.REMOTE,
    val appSearchQuery: String = "",
    val pairingDevice: DiscoveredDevice? = null,
    val pairingError: String? = null,
    val isPairingBusy: Boolean = false,
    val isKeyboardVisible: Boolean = false,
    val showConnectionInfo: Boolean = false,
    val toastMessage: String? = null,
    val toastIsError: Boolean = false,
    val livePositionSec: Int = 0,
  )

  private val localState = MutableStateFlow(LocalUiState())

  val uiState: StateFlow<RemoteUiState> = combine(
    repository.devices,
    repository.state,
    localState,
  ) { devices, controller, local ->
    RemoteUiState(
      devices = devices,
      controller = controller,
      isScanning = local.isScanning,
      manualHost = local.manualHost,
      activeTab = local.activeTab,
      appSearchQuery = local.appSearchQuery,
      pairingDevice = local.pairingDevice,
      pairingError = local.pairingError,
      isPairingBusy = local.isPairingBusy,
      isKeyboardVisible = local.isKeyboardVisible,
      showConnectionInfo = local.showConnectionInfo,
      toastMessage = local.toastMessage,
      toastIsError = local.toastIsError,
      livePositionSec = local.livePositionSec,
      isDebugToolsEnabled = BuildConfig.ENABLE_DEBUG_TOOLS,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000),
    initialValue = RemoteUiState(),
  )

  init {
    scan()
    viewModelScope.launch {
      var previousTextInputFocus: Boolean? = null
      var previousConnectionState: Boolean? = null
      repository.state.collect { ctrl ->
        val keyboardStateChanged =
          previousTextInputFocus != ctrl.isTextInputFocused ||
            previousConnectionState != ctrl.connected
        previousTextInputFocus = ctrl.isTextInputFocused
        previousConnectionState = ctrl.connected
        localState.update {
          it.copy(
            livePositionSec = ctrl.nowPlaying.positionSec,
            isKeyboardVisible = if (keyboardStateChanged) {
              ctrl.connected && ctrl.isTextInputFocused
            } else {
              it.isKeyboardVisible
            },
          )
        }
      }
    }
    viewModelScope.launch {
      while (isActive) {
        delay(1_000L)
        val ctrl = repository.state.value
        if (ctrl.connected &&
          ctrl.nowPlaying.playbackState == PlaybackState.PLAYING &&
          ctrl.nowPlaying.durationSec > 0
        ) {
          localState.update { s ->
            val next = (s.livePositionSec + 1).coerceAtMost(ctrl.nowPlaying.durationSec)
            s.copy(livePositionSec = next)
          }
        }
      }
    }
  }

  fun updateManualHost(host: String) {
    localState.update { it.copy(manualHost = host) }
  }

  fun toggleDemoMode(enabled: Boolean) {
    if (!BuildConfig.ENABLE_DEBUG_TOOLS) return
    repository.setDemoMode(enabled)
    showToast(if (enabled) "Demo Mode enabled" else "Live Network Mode")
    if (!enabled) scan()
  }

  fun scan() {
    if (localState.value.isScanning) return
    viewModelScope.launch {
      localState.update { it.copy(isScanning = true) }
      runCatching {
        repository.scan(localState.value.manualHost.takeIf { it.isNotBlank() })
      }.onFailure { err ->
        showToast(err.message ?: "Scan failed", isError = true)
      }
      localState.update { it.copy(isScanning = false) }
    }
  }

  fun startPairing(device: DiscoveredDevice) {
    viewModelScope.launch {
      localState.update { it.copy(isPairingBusy = true, pairingError = null) }
      runCatching {
        repository.startPairing(device)
      }.onSuccess {
        localState.update { it.copy(pairingDevice = device, isPairingBusy = false) }
      }.onFailure { err ->
        android.util.Log.e("AppleTvRemote", "startPairing failed", err)
        localState.update { it.copy(isPairingBusy = false) }
        showToast(err.message ?: "Failed to start pairing", isError = true)
      }
    }
  }

  fun submitPin(pin: String) {
    val clean = pin.trim()
    if (clean.length !in 4..8 || !clean.all { it.isDigit() }) {
      localState.update { it.copy(pairingError = "Enter 4 to 8 numeric digits") }
      return
    }
    viewModelScope.launch {
      localState.update { it.copy(isPairingBusy = true, pairingError = null) }
      runCatching {
        val paired = repository.finishPairing(clean)
        localState.update { it.copy(pairingDevice = null, isPairingBusy = false) }
        showToast("Paired with ${paired.name}")
        repository.connect(paired)
      }.onFailure { err ->
        android.util.Log.e("AppleTvRemote", "submitPin failed", err)
        localState.update {
          it.copy(
            isPairingBusy = false,
            pairingError = err.message ?: "PIN verification failed",
          )
        }
      }
    }
  }

  fun cancelPairing() {
    repository.cancelPairing()
    localState.update { it.copy(pairingDevice = null, pairingError = null, isPairingBusy = false) }
  }

  fun connect(device: DiscoveredDevice) {
    viewModelScope.launch {
      runCatching {
        repository.connect(device)
        showToast("Connected to ${device.name}")
      }.onFailure { err ->
        android.util.Log.e("AppleTvRemote", "connect failed", err)
        showToast(err.message ?: "Connection failed", isError = true)
      }
    }
  }

  fun disconnect() {
    repository.disconnect()
    localState.update { it.copy(showConnectionInfo = false, activeTab = RemoteTab.REMOTE) }
    showToast("Disconnected")
    scan()
  }

  fun forgetDevice(deviceId: String) {
    viewModelScope.launch {
      repository.forgetDevice(deviceId)
      showToast("Forgot device pairing")
    }
  }

  fun sendCommand(command: RemoteCommand, action: InputAction = InputAction.SINGLE_TAP) {
    viewModelScope.launch {
      runCatching {
        repository.sendCommand(command, action)
      }.onFailure { err ->
        android.util.Log.e("AppleTvRemote", "sendCommand($command, $action) failed", err)
        showToast(err.message ?: "Command failed", isError = true)
      }
    }
  }

  fun toggleMute() {
    viewModelScope.launch {
      runCatching {
        repository.toggleMute()
      }.onFailure { err ->
        android.util.Log.e("AppleTvRemote", "toggleMute failed", err)
        showToast(err.message ?: "Mute failed", isError = true)
      }
    }
  }

  fun sendText(text: String) {
    val clean = text.trim()
    if (clean.isEmpty()) return
    viewModelScope.launch {
      runCatching {
        repository.sendText(clean)
        showToast("Sent: \"$clean\"")
      }.onFailure { err ->
        android.util.Log.e("AppleTvRemote", "sendText failed", err)
        showToast(err.message ?: "Text input failed", isError = true)
      }
    }
  }

  fun selectTab(tab: RemoteTab) {
    localState.update { it.copy(activeTab = tab, showConnectionInfo = false) }
    if (tab == RemoteTab.APPS) {
      viewModelScope.launch { runCatching { repository.refreshApps() } }
    }
  }

  fun updateAppSearch(query: String) {
    localState.update { it.copy(appSearchQuery = query) }
  }

  fun launchApp(app: AppItem) {
    viewModelScope.launch {
      runCatching {
        repository.launchApp(app.id)
        localState.update { it.copy(activeTab = RemoteTab.REMOTE) }
      }.onFailure { err ->
        showToast(err.message ?: "Failed to launch ${app.name}", isError = true)
      }
    }
  }

  fun toggleKeyboard() {
    localState.update { it.copy(isKeyboardVisible = !it.isKeyboardVisible, showConnectionInfo = false) }
  }

  fun toggleConnectionInfo() {
    localState.update { it.copy(showConnectionInfo = !it.showConnectionInfo) }
  }

  fun dismissToast() {
    localState.update { it.copy(toastMessage = null) }
  }

  private fun showToast(message: String, isError: Boolean = false) {
    localState.update { it.copy(toastMessage = message, toastIsError = isError) }
  }
}
