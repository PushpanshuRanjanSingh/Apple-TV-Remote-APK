package com.appletvremote.app.model

enum class RemoteCommand {
  UP,
  DOWN,
  LEFT,
  RIGHT,
  SELECT,
  MENU,
  HOME,
  TOP_MENU,
  PLAY,
  PAUSE,
  PLAY_PAUSE,
  NEXT,
  PREVIOUS,
  SKIP_FORWARD,
  SKIP_BACKWARD,
  VOLUME_UP,
  VOLUME_DOWN,
  TURN_ON,
  TURN_OFF,
  SCREENSAVER,
}

enum class InputAction {
  SINGLE_TAP,
  DOUBLE_TAP,
  HOLD,
}

enum class PowerState {
  ON,
  OFF,
  UNKNOWN,
}

enum class PlaybackState {
  PLAYING,
  PAUSED,
  STOPPED,
  IDLE,
}

enum class MediaType {
  VIDEO,
  MUSIC,
  TV,
  UNKNOWN,
}

data class DiscoveredDevice(
  val id: String,
  val name: String,
  val host: String,
  val companionPort: Int? = null,
  val airplayPort: Int? = null,
  val model: String = "Apple TV",
  val osVersion: String = "",
  val paired: Boolean = false,
  val connected: Boolean = false,
  val protocols: List<String> = listOf("companion", "airplay"),
  val requiresPin: Boolean = true,
)

data class AppItem(
  val id: String,
  val name: String,
  val active: Boolean = false,
)

data class NowPlayingInfo(
  val title: String? = null,
  val artist: String? = null,
  val album: String? = null,
  val appName: String? = null,
  val mediaType: MediaType = MediaType.UNKNOWN,
  val playbackState: PlaybackState = PlaybackState.IDLE,
  val positionSec: Int = 0,
  val durationSec: Int = 0,
  val playbackRate: Float? = null,
  val contentItemIdentifier: String? = null,
  val artworkBytes: ByteArray? = null,
  val artworkKey: String? = null,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is NowPlayingInfo) return false
    return title == other.title &&
      artist == other.artist &&
      album == other.album &&
      appName == other.appName &&
      mediaType == other.mediaType &&
      playbackState == other.playbackState &&
      positionSec == other.positionSec &&
      durationSec == other.durationSec &&
      playbackRate == other.playbackRate &&
      contentItemIdentifier == other.contentItemIdentifier &&
      artworkKey == other.artworkKey &&
      artworkBytes.contentEquals(other.artworkBytes)
  }

  override fun hashCode(): Int {
    var result = title?.hashCode() ?: 0
    result = 31 * result + (artist?.hashCode() ?: 0)
    result = 31 * result + (album?.hashCode() ?: 0)
    result = 31 * result + (appName?.hashCode() ?: 0)
    result = 31 * result + mediaType.hashCode()
    result = 31 * result + playbackState.hashCode()
    result = 31 * result + positionSec
    result = 31 * result + durationSec
    result = 31 * result + (playbackRate?.hashCode() ?: 0)
    result = 31 * result + (contentItemIdentifier?.hashCode() ?: 0)
    result = 31 * result + (artworkKey?.hashCode() ?: 0)
    result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
    return result
  }
}

data class RemoteControllerState(
  val connected: Boolean = false,
  val device: DiscoveredDevice? = null,
  val powerState: PowerState = PowerState.UNKNOWN,
  val volume: Int = 50,
  val muted: Boolean = false,
  val activeApp: AppItem? = null,
  val isTextInputFocused: Boolean = false,
  val nowPlaying: NowPlayingInfo = NowPlayingInfo(),
  val nowPlayingLog: List<String> = emptyList(),
  val apps: List<AppItem> = emptyList(),
  val textHistory: List<String> = emptyList(),
  val pairedProtocols: List<String> = emptyList(),
  val needsAirplayPairing: Boolean = false,
  val isDemoMode: Boolean = false,
)
