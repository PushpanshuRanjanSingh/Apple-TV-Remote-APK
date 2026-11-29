package com.appletvremote.app.data

import android.content.Context
import com.appletvremote.app.BuildConfig
import com.appletvremote.app.discovery.AppleTvDiscoveryManager
import com.appletvremote.app.model.AppItem
import com.appletvremote.app.model.DiscoveredDevice
import com.appletvremote.app.model.InputAction
import com.appletvremote.app.model.MediaType
import com.appletvremote.app.model.NowPlayingInfo
import com.appletvremote.app.model.PlaybackState
import com.appletvremote.app.model.PowerState
import com.appletvremote.app.model.RemoteCommand
import com.appletvremote.app.model.RemoteControllerState
import com.appletvremote.app.protocol.airplay.AirPlayMrpClient
import com.appletvremote.app.protocol.companion.CompanionClient
import com.appletvremote.app.protocol.companion.HidCommand
import com.appletvremote.app.protocol.companion.textInputFocusFromEvent
import com.appletvremote.app.protocol.hap.HapCredentialStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates mDNS discovery, single-PIN HAP pairing, Companion Link control,
 * AirPlay 2 / MRP metadata & artwork, and optional Debug-only Demo Mode.
 */
class AppleTvRepository(context: Context) {

  private val discoveryManager = AppleTvDiscoveryManager(context)
  private val credentialStore = HapCredentialStore(context)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
  val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

  private val _state = MutableStateFlow(RemoteControllerState())
  val state: StateFlow<RemoteControllerState> = _state.asStateFlow()

  private var companionClient: CompanionClient? = null
  private var airplayClient: AirPlayMrpClient? = null
  private var pendingPairingClient: CompanionClient? = null
  private var pendingPairingDevice: DiscoveredDevice? = null
  private var keepaliveJob: Job? = null
  private var preMuteVolume = 40

  private val demoDevices = listOf(
    DiscoveredDevice(
      id = "demo-living-room-atv",
      name = "Living Room Apple TV",
      host = "192.168.1.42",
      companionPort = 49152,
      airplayPort = 7000,
      model = "Apple TV 4K (3rd gen)",
      osVersion = "27.2.1",
      paired = false,
    ),
    DiscoveredDevice(
      id = "demo-bedroom-atv",
      name = "Bedroom Apple TV",
      host = "192.168.1.43",
      companionPort = 49152,
      airplayPort = 7000,
      model = "Apple TV 4K (2nd gen)",
      osVersion = "27.2",
      paired = true,
    ),
  )

  private val demoApps = listOf(
    AppItem("com.apple.TVWatchList", "Apple TV+", active = true),
    AppItem("com.netflix.Netflix", "Netflix"),
    AppItem("com.google.ios.youtube", "YouTube"),
    AppItem("com.amazon.aiv.AIVApp", "Prime Video"),
    AppItem("com.spotify.client", "Spotify"),
    AppItem("in.startv.hotstar", "JioHotstar"),
    AppItem("com.apple.TVSettings", "Settings"),
  )

  fun setDemoMode(enabled: Boolean) {
    check(BuildConfig.ENABLE_DEBUG_TOOLS) { "Demo mode is disabled in this build" }
    disconnect()
    _state.update { RemoteControllerState(isDemoMode = enabled) }
    if (enabled) {
      _devices.value = demoDevices
    } else {
      _devices.value = emptyList()
    }
  }

  suspend fun scan(manualHost: String? = null): List<DiscoveredDevice> {
    if (_state.value.isDemoMode) {
      val host = manualHost?.trim().orEmpty()
      val filtered = if (host.isEmpty()) demoDevices else demoDevices.filter { it.host == host }
      _devices.value = filtered
      return filtered
    }
    val saved = credentialStore.getAll()
    val found = discoveryManager.scan(
      timeoutMs = 3_500L,
      manualHost = manualHost,
      isPairedCheck = { id -> saved.containsKey(id) },
    )
    // Also surface previously paired devices when not seen in mDNS if manual host matches or list empty
    _devices.value = found
    return found
  }

  suspend fun startPairing(device: DiscoveredDevice) {
    if (_state.value.isDemoMode) {
      pendingPairingDevice = device
      return
    }
    pendingPairingClient?.destroy()
    val port = device.companionPort ?: discoveryManager.probeHostDirectly(device.host)?.companionPort ?: 49152
    android.util.Log.d("AppleTvRemote", "Starting Companion pairing on ${device.host}:$port")
    val client = CompanionClient(host = device.host, port = port)
    client.startPairing()
    pendingPairingClient = client
    pendingPairingDevice = device.copy(companionPort = port)
  }

  suspend fun finishPairing(pin: String): DiscoveredDevice {
    val device = pendingPairingDevice ?: error("No active pairing session")
    if (_state.value.isDemoMode) {
      require(pin.trim() == "1234") { "Demo PIN is 1234" }
      val pairedDev = device.copy(paired = true)
      _devices.update { list -> list.map { if (it.id == device.id) pairedDev else it } }
      pendingPairingDevice = null
      return pairedDev
    }

    val client = pendingPairingClient ?: error("No active pairing client")
    try {
      val creds = client.finishPairing(pin)
      credentialStore.saveCredentials(
        deviceId = device.id,
        name = device.name,
        host = device.host,
        companionPort = device.companionPort,
        airplayPort = device.airplayPort,
        credentials = creds,
      )
      val pairedDev = device.copy(paired = true)
      _devices.update { list -> list.map { if (it.id == device.id) pairedDev else it } }
      return pairedDev
    } finally {
      client.destroy()
      pendingPairingClient = null
      pendingPairingDevice = null
    }
  }

  fun cancelPairing() {
    pendingPairingClient?.destroy()
    pendingPairingClient = null
    pendingPairingDevice = null
  }

  suspend fun forgetDevice(deviceId: String) {
    if (_state.value.device?.id == deviceId) {
      disconnect()
    }
    if (_state.value.isDemoMode) {
      _devices.update { list ->
        list.map { if (it.id == deviceId) it.copy(paired = false, connected = false) else it }
      }
      return
    }
    credentialStore.remove(deviceId)
    _devices.update { list ->
      list.map { if (it.id == deviceId) it.copy(paired = false, connected = false) else it }
    }
  }

  suspend fun connect(device: DiscoveredDevice) {
    disconnect()
    if (_state.value.isDemoMode) {
      val connectedDev = device.copy(paired = true, connected = true)
      _state.update {
        it.copy(
          connected = true,
          device = connectedDev,
          powerState = PowerState.ON,
          volume = 50,
          muted = false,
          apps = demoApps,
          activeApp = demoApps.first(),
          nowPlaying = NowPlayingInfo(
            title = "Severance — S2E1",
            artist = "Apple Original",
            album = "Severance",
            appName = "Apple TV+",
            mediaType = MediaType.TV,
            playbackState = PlaybackState.PLAYING,
            positionSec = 420,
            durationSec = 2880,
          ),
          pairedProtocols = listOf("companion", "airplay"),
          needsAirplayPairing = false,
        )
      }
      return
    }

    val creds = credentialStore.getCredentials(device.id)
      ?: error("Device '${device.name}' must be paired first")

    val compPort = device.companionPort ?: 49152
    val comp = CompanionClient(
      host = device.host,
      port = compPort,
      onEvent = { eventName, content ->
        textInputFocusFromEvent(eventName, content)?.let { focused ->
          android.util.Log.d(
            "AppleTvRemote",
            "Apple TV text input focus=${if (focused) "focused" else "unfocused"} event=$eventName",
          )
          _state.update { it.copy(isTextInputFocused = focused) }
        }
        if (eventName == "TVSystemStatus" || eventName == "_iMC") {
          val stateCode = (content["state"] as? Number)?.toInt()
          if (stateCode != null) {
            val pwr = when (stateCode) {
              0x01 -> PowerState.OFF
              0x02, 0x03 -> PowerState.ON
              else -> PowerState.UNKNOWN
            }
            _state.update { it.copy(powerState = pwr) }
          }
        }
      },
      onDisconnected = {
        scope.launch { handleUnexpectedDisconnect(device) }
      },
    )
    comp.connect(creds)
    companionClient = comp

    val initialPower = runCatching { comp.fetchAttentionState() }.getOrDefault(PowerState.ON)
    val initialApps = runCatching { comp.fetchApps() }
      .onFailure { android.util.Log.e("AppleTvRemote", "fetchApps failed", it) }
      .getOrDefault(emptyList())
    val initialVolume = runCatching { comp.fetchMediaVolume() }
      .onFailure { android.util.Log.w("AppleTvRemote", "fetchMediaVolume failed", it) }
      .getOrNull() ?: 50
    android.util.Log.d("AppleTvRemote", "Companion connected: power=$initialPower apps=${initialApps.size}")

    var airplayReady = false
    val apPort = device.airplayPort?.takeIf { it > 0 } ?: 7000
    android.util.Log.d("AppleTvRemote", "Connecting AirPlay 2 / MRP on ${device.host}:$apPort")
    val ap = AirPlayMrpClient(
      host = device.host,
      port = apPort,
      onNowPlayingUpdated = { np ->
        _state.update { s -> s.copy(nowPlaying = np) }
      },
      onNowPlayingDebug = { line ->
        if (BuildConfig.ENABLE_DEBUG_TOOLS) {
          _state.update { s -> s.copy(nowPlayingLog = (s.nowPlayingLog + line).takeLast(80)) }
        }
      },
      onVolumeUpdated = { vol ->
        _state.update { s -> s.copy(volume = vol, muted = vol == 0) }
      },
    )
    runCatching {
      ap.connect(creds)
      airplayClient = ap
      airplayReady = true
      android.util.Log.d("AppleTvRemote", "AirPlay 2 / MRP connected on ${device.host}:$apPort")
    }.onFailure { err ->
      android.util.Log.e("AppleTvRemote", "AirPlay 2 / MRP connect failed", err)
      ap.destroy()
    }

    val connectedDev = device.copy(paired = true, connected = true)
    _devices.update { list -> list.map { if (it.id == device.id) connectedDev else it.copy(connected = false) } }
    _state.update {
      it.copy(
        connected = true,
        device = connectedDev,
        powerState = initialPower,
        volume = initialVolume,
        apps = initialApps,
        pairedProtocols = if (airplayReady) listOf("companion", "airplay") else listOf("companion"),
        needsAirplayPairing = !airplayReady && device.protocols.contains("airplay"),
      )
    }

    keepaliveJob = scope.launch {
      while (isActive && _state.value.connected) {
        delay(5_000L)
        runCatching {
          val pwr = companionClient?.fetchAttentionState()
          if (pwr != null) _state.update { it.copy(powerState = pwr) }
        }
      }
    }
  }

  fun disconnect() {
    keepaliveJob?.cancel()
    keepaliveJob = null
    companionClient?.destroy()
    companionClient = null
    airplayClient?.destroy()
    airplayClient = null
    _devices.update { list -> list.map { it.copy(connected = false) } }
    _state.update {
      RemoteControllerState(isDemoMode = it.isDemoMode)
    }
  }

  suspend fun sendCommand(command: RemoteCommand, action: InputAction = InputAction.SINGLE_TAP) {
    if (_state.value.isDemoMode) {
      applyDemoCommand(command)
      return
    }
    val comp = companionClient ?: error("Not connected")
    when (command) {
      RemoteCommand.UP -> comp.sendHid(HidCommand.UP, action)
      RemoteCommand.DOWN -> comp.sendHid(HidCommand.DOWN, action)
      RemoteCommand.LEFT -> comp.sendHid(HidCommand.LEFT, action)
      RemoteCommand.RIGHT -> comp.sendHid(HidCommand.RIGHT, action)
      RemoteCommand.SELECT -> comp.sendHid(HidCommand.SELECT, action)
      RemoteCommand.MENU -> comp.sendHid(HidCommand.MENU, action)
      RemoteCommand.HOME, RemoteCommand.TOP_MENU -> comp.sendHid(HidCommand.HOME, action)
      RemoteCommand.PLAY_PAUSE -> comp.sendHid(HidCommand.PLAY_PAUSE, action)
      RemoteCommand.PLAY -> {
        airplayClient?.sendMediaCommand(AirPlayMrpClient.MRP_CMD_PLAY)
          ?: comp.sendHid(HidCommand.PLAY_PAUSE, action)
      }
      RemoteCommand.PAUSE -> {
        airplayClient?.sendMediaCommand(AirPlayMrpClient.MRP_CMD_PAUSE)
          ?: comp.sendHid(HidCommand.PLAY_PAUSE, action)
      }
      RemoteCommand.NEXT -> airplayClient?.sendMediaCommand(AirPlayMrpClient.MRP_CMD_NEXT_TRACK)
      RemoteCommand.PREVIOUS -> airplayClient?.sendMediaCommand(AirPlayMrpClient.MRP_CMD_PREVIOUS_TRACK)
      RemoteCommand.SKIP_FORWARD -> {
        val client = airplayClient ?: error("AirPlay MRP is not connected")
        client.seekBy(15)
      }
      RemoteCommand.SKIP_BACKWARD -> {
        val client = airplayClient ?: error("AirPlay MRP is not connected")
        client.seekBy(-15)
      }
      RemoteCommand.VOLUME_UP -> {
        comp.sendHid(HidCommand.VOLUME_UP, action)
        _state.update { s ->
          val next = (s.volume + 5).coerceAtMost(100)
          s.copy(volume = next, muted = false)
        }
      }
      RemoteCommand.VOLUME_DOWN -> {
        comp.sendHid(HidCommand.VOLUME_DOWN, action)
        _state.update { s ->
          val next = (s.volume - 5).coerceAtLeast(0)
          s.copy(volume = next, muted = next == 0)
        }
      }
      RemoteCommand.TURN_ON -> {
        comp.sendHid(HidCommand.WAKE, InputAction.SINGLE_TAP)
        _state.update { it.copy(powerState = PowerState.ON) }
      }
      RemoteCommand.TURN_OFF -> {
        comp.sendHid(HidCommand.SLEEP, InputAction.SINGLE_TAP)
        _state.update { it.copy(powerState = PowerState.OFF) }
      }
      RemoteCommand.SCREENSAVER -> comp.sendHid(HidCommand.SCREENSAVER, action)
    }
  }

  suspend fun toggleMute() {
    val cur = _state.value
    val targetMuted = !cur.muted
    if (cur.isDemoMode) {
      if (targetMuted) {
        if (cur.volume > 0) preMuteVolume = cur.volume
        _state.update { it.copy(volume = 0, muted = true) }
      } else {
        _state.update { it.copy(volume = preMuteVolume.coerceAtLeast(10), muted = false) }
      }
      return
    }

    val comp = companionClient ?: error("Not connected")
    val currentVolume = runCatching { comp.fetchMediaVolume() }
      .onFailure { android.util.Log.w("AppleTvRemote", "fetchMediaVolume before mute failed", it) }
      .getOrNull() ?: cur.volume
    if (targetMuted && currentVolume > 0) {
      preMuteVolume = currentVolume
    }
    val targetVolume = if (targetMuted) 0 else preMuteVolume.coerceAtLeast(25)
    val absoluteVolumeSet = runCatching { comp.setMediaVolume(targetVolume) }
      .onFailure { android.util.Log.w("AppleTvRemote", "Companion setMediaVolume failed", it) }
      .isSuccess
    if (absoluteVolumeSet) {
      _state.update {
        it.copy(muted = targetMuted, volume = targetVolume)
      }
      return
    }

    // Fall back to HID volume steps when absolute volume control is unavailable.
    val cmd = if (targetMuted) HidCommand.VOLUME_DOWN else HidCommand.VOLUME_UP
    val steps = if (targetMuted) 12 else 6
    repeat(steps) {
      comp.sendHid(cmd, InputAction.SINGLE_TAP)
      delay(35)
    }
    _state.update {
      it.copy(
        muted = targetMuted,
        volume = if (targetMuted) 0 else preMuteVolume.coerceAtLeast(25),
      )
    }
  }

  suspend fun sendText(text: String, clearExisting: Boolean = false) {
    if (_state.value.isDemoMode) {
      _state.update { s ->
        val nextHistory = if (clearExisting) listOf(text) else (s.textHistory + text).takeLast(6)
        s.copy(textHistory = nextHistory)
      }
      return
    }
    val comp = companionClient ?: error("Not connected")
    comp.sendText(text, clearExisting)
    _state.update { s ->
      val nextHistory = if (clearExisting) listOf(text) else (s.textHistory + text).takeLast(6)
      s.copy(textHistory = nextHistory)
    }
  }

  suspend fun refreshApps(): List<AppItem> {
    if (_state.value.isDemoMode) return _state.value.apps
    val comp = companionClient ?: return emptyList()
    val list = comp.fetchApps()
    _state.update { it.copy(apps = list) }
    return list
  }

  suspend fun launchApp(appId: String) {
    if (_state.value.isDemoMode) {
      val updatedApps = _state.value.apps.map { it.copy(active = it.id == appId) }
      val target = updatedApps.firstOrNull { it.id == appId }
      _state.update {
        it.copy(
          apps = updatedApps,
          activeApp = target,
          powerState = PowerState.ON,
          nowPlaying = it.nowPlaying.copy(
            title = target?.name ?: it.nowPlaying.title,
            appName = target?.name,
            playbackState = PlaybackState.PLAYING,
          ),
        )
      }
      return
    }
    val comp = companionClient ?: error("Not connected")
    comp.launchApp(appId)
    val updatedApps = _state.value.apps.map { it.copy(active = it.id == appId) }
    val target = updatedApps.firstOrNull { it.id == appId }
    _state.update { it.copy(apps = updatedApps, activeApp = target, powerState = PowerState.ON) }
  }

  private fun applyDemoCommand(command: RemoteCommand) {
    _state.update { s ->
      when (command) {
        RemoteCommand.TURN_ON -> s.copy(powerState = PowerState.ON)
        RemoteCommand.TURN_OFF -> s.copy(
          powerState = PowerState.OFF,
          nowPlaying = s.nowPlaying.copy(playbackState = PlaybackState.IDLE),
        )
        RemoteCommand.VOLUME_UP -> {
          val next = (s.volume + 5).coerceAtMost(100)
          s.copy(volume = next, muted = false)
        }
        RemoteCommand.VOLUME_DOWN -> {
          val next = (s.volume - 5).coerceAtLeast(0)
          s.copy(volume = next, muted = next == 0)
        }
        RemoteCommand.PLAY_PAUSE -> {
          val nextPb = if (s.nowPlaying.playbackState == PlaybackState.PLAYING) {
            PlaybackState.PAUSED
          } else {
            PlaybackState.PLAYING
          }
          s.copy(nowPlaying = s.nowPlaying.copy(playbackState = nextPb))
        }
        RemoteCommand.SKIP_FORWARD -> s.copy(
          nowPlaying = s.nowPlaying.copy(
            positionSec = (s.nowPlaying.positionSec + 15).coerceAtMost(s.nowPlaying.durationSec),
          )
        )
        RemoteCommand.SKIP_BACKWARD -> s.copy(
          nowPlaying = s.nowPlaying.copy(
            positionSec = (s.nowPlaying.positionSec - 15).coerceAtLeast(0),
          )
        )
        else -> s
      }
    }
  }

  private fun handleUnexpectedDisconnect(device: DiscoveredDevice) {
    if (_state.value.connected && _state.value.device?.id == device.id) {
      disconnect()
    }
  }
}
