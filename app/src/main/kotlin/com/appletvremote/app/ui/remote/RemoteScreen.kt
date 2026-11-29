package com.appletvremote.app.ui.remote

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.appletvremote.app.model.AppItem
import com.appletvremote.app.model.DiscoveredDevice
import com.appletvremote.app.model.InputAction
import com.appletvremote.app.model.PlaybackState
import com.appletvremote.app.model.PowerState
import com.appletvremote.app.model.RemoteCommand
import kotlinx.coroutines.delay
import kotlin.math.abs

private val BgDeep = Color(0xFF0B101B)
private val BgGlow = Color(0xFF162038)
private val CardBg = Color(0xFF1C1E22)
private val CardBorder = Color(0x24FFFFFF)
private val SurfaceBtn = Color(0xFF3A3D43)
private val SurfacePad = Color(0xFF404248)
private val SurfaceCenter = Color(0xFF53555C)
private val TextPrimary = Color(0xFFF5F7FA)
private val TextSecondary = Color(0xFF9A9FA9)
private val AccentBlue = Color(0xFF0A84FF)
private val PowerGreen = Color(0xFF30D158)
private val PowerRed = Color(0xFFFF453A)

@Composable
fun RemoteScreen(
  viewModel: RemoteViewModel = viewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  LaunchedEffect(state.toastMessage) {
    if (state.toastMessage != null) {
      delay(2_800L)
      viewModel.dismissToast()
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Brush.verticalGradient(listOf(BgGlow, BgDeep)))
      .safeDrawingPadding()
      .padding(horizontal = 12.dp, vertical = 10.dp),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      modifier = Modifier
        .widthIn(max = 360.dp)
        .fillMaxWidth()
        .fillMaxHeight(),
      shape = RoundedCornerShape(26.dp),
      color = CardBg,
      border = BorderStroke(1.dp, CardBorder),
      shadowElevation = 18.dp,
    ) {
      if (!state.controller.connected) {
        DiscoveryPanel(
          state = state,
          onManualHostChange = viewModel::updateManualHost,
          onScan = viewModel::scan,
          onToggleDemo = viewModel::toggleDemoMode,
          onPair = viewModel::startPairing,
          onConnect = viewModel::connect,
          onForget = viewModel::forgetDevice,
        )
      } else {
        ConnectedRemotePanel(
          state = state,
          onSelectTab = viewModel::selectTab,
          onDisconnect = viewModel::disconnect,
          onToggleInfo = viewModel::toggleConnectionInfo,
          onToggleKeyboard = viewModel::toggleKeyboard,
          onCommand = viewModel::sendCommand,
          onToggleMute = viewModel::toggleMute,
          onSendText = viewModel::sendText,
          onAppSearchChange = viewModel::updateAppSearch,
          onLaunchApp = viewModel::launchApp,
        )
      }
    }

    state.pairingDevice?.let { dev ->
      PinPairingDialog(
        device = dev,
        error = state.pairingError,
        isBusy = state.isPairingBusy,
        onDismiss = viewModel::cancelPairing,
        onSubmit = viewModel::submitPin,
      )
    }

    state.toastMessage?.let { msg ->
      Surface(
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .padding(bottom = 18.dp),
        shape = RoundedCornerShape(14.dp),
        color = Color(0xF21C1E22),
        border = BorderStroke(1.dp, if (state.toastIsError) PowerRed.copy(alpha = 0.65f) else CardBorder),
        shadowElevation = 8.dp,
      ) {
        Text(
          text = msg,
          color = TextPrimary,
          fontSize = 13.sp,
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
        )
      }
    }
  }
}

@Composable
private fun DiscoveryPanel(
  state: RemoteUiState,
  onManualHostChange: (String) -> Unit,
  onScan: () -> Unit,
  onToggleDemo: (Boolean) -> Unit,
  onPair: (DiscoveredDevice) -> Unit,
  onConnect: (DiscoveredDevice) -> Unit,
  onForget: (String) -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "Apple TV Remote",
        color = TextPrimary,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
      )
      if (state.isDebugToolsEnabled) {
        val isDemo = state.controller.isDemoMode
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = if (isDemo) AccentBlue.copy(alpha = 0.24f) else Color(0x14FFFFFF),
          modifier = Modifier.clickable { onToggleDemo(!isDemo) },
        ) {
          Text(
            text = if (isDemo) "Demo Mode" else "Live mDNS",
            color = if (isDemo) Color(0xFF82C2FF) else TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
        value = state.manualHost,
        onValueChange = onManualHostChange,
        placeholder = { Text("Apple TV IP (e.g. 192.168.1.6)", fontSize = 13.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
          keyboardType = KeyboardType.Uri,
          imeAction = ImeAction.Search,
        ),
        keyboardActions = KeyboardActions(onSearch = { onScan() }),
        colors = OutlinedTextFieldDefaults.colors(
          focusedTextColor = TextPrimary,
          unfocusedTextColor = TextPrimary,
          focusedBorderColor = AccentBlue,
          unfocusedBorderColor = Color(0x20FFFFFF),
          focusedContainerColor = Color(0x40000000),
          unfocusedContainerColor = Color(0x40000000),
          focusedPlaceholderColor = TextSecondary,
          unfocusedPlaceholderColor = TextSecondary,
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.weight(1f),
      )

      Button(
        onClick = onScan,
        enabled = !state.isScanning,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0x22FFFFFF)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
      ) {
        if (state.isScanning) {
          CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = TextPrimary,
          )
        } else {
          Text("Scan", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }

    if (state.devices.isEmpty()) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .weight(1f),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = if (state.isScanning) {
            "Scanning local Wi-Fi for Apple TVs…"
          } else {
            "No Apple TVs found.\nEnter IP (e.g. 192.168.1.6) or tap Scan."
          },
          color = TextSecondary,
          fontSize = 13.sp,
          textAlign = TextAlign.Center,
        )
      }
    } else {
      LazyColumn(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        items(state.devices, key = { it.id }) { dev ->
          DeviceRow(
            device = dev,
            onPair = { onPair(dev) },
            onConnect = { onConnect(dev) },
            onForget = { onForget(dev.id) },
          )
        }
      }
    }
  }
}

@Composable
private fun DeviceRow(
  device: DiscoveredDevice,
  onPair: () -> Unit,
  onConnect: () -> Unit,
  onForget: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = Color(0x0DFFFFFF),
    border = BorderStroke(1.dp, Color(0x18FFFFFF)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = device.name,
            color = TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
          )
          val osPart = if (device.osVersion.isNotBlank()) " • tvOS ${device.osVersion}" else ""
          Text(
            text = "${device.model}$osPart • ${device.host}",
            color = TextSecondary,
            fontSize = 12.sp,
          )
        }
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = if (device.paired) AccentBlue.copy(alpha = 0.24f) else Color(0x1AFFFFFF),
        ) {
          Text(
            text = if (device.paired) "Paired" else "Unpaired",
            color = if (device.paired) Color(0xFF82C2FF) else TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!device.paired) {
          Button(
            onClick = onPair,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
          ) {
            Text("Pair with PIN", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
          }
        } else {
          Button(
            onClick = onConnect,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
          ) {
            Text("Connect", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
          }
          OutlinedButton(
            onClick = onForget,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Color(0x28FFFFFF)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          ) {
            Text("Forget", color = TextPrimary, fontSize = 13.sp)
          }
        }
      }
    }
  }
}

@Composable
private fun ConnectedRemotePanel(
  state: RemoteUiState,
  onSelectTab: (RemoteTab) -> Unit,
  onDisconnect: () -> Unit,
  onToggleInfo: () -> Unit,
  onToggleKeyboard: () -> Unit,
  onCommand: (RemoteCommand, InputAction) -> Unit,
  onToggleMute: () -> Unit,
  onSendText: (String) -> Unit,
  onAppSearchChange: (String) -> Unit,
  onLaunchApp: (AppItem) -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(horizontal = 16.dp, vertical = 12.dp),
  ) {
    Column(
      modifier = Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Top Header
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = state.controller.device?.name ?: "Apple TV",
          color = TextPrimary,
          fontSize = 15.sp,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier = Modifier
              .size(26.dp)
              .clip(CircleShape)
              .clickable(onClick = onToggleInfo),
            contentAlignment = Alignment.Center,
          ) {
            Icon(Icons.Rounded.MoreHoriz, contentDescription = "Remote Options", tint = TextSecondary, modifier = Modifier.size(18.dp))
          }
          Box(
            modifier = Modifier
              .size(22.dp)
              .clip(CircleShape)
              .background(Color(0x1FFFFFFF))
              .clickable(onClick = onDisconnect),
            contentAlignment = Alignment.Center,
          ) {
            Icon(Icons.Rounded.Close, contentDescription = "Disconnect", tint = TextPrimary, modifier = Modifier.size(12.dp))
          }
        }
      }

      // Remote | Apps Segmented Pill
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(999.dp))
          .background(Color(0x14FFFFFF))
          .padding(3.dp),
      ) {
        SegmentedPillTab(
          title = "Remote",
          selected = state.activeTab == RemoteTab.REMOTE,
          onClick = { onSelectTab(RemoteTab.REMOTE) },
          modifier = Modifier.weight(1f),
        )
        SegmentedPillTab(
          title = "Apps",
          selected = state.activeTab == RemoteTab.APPS,
          onClick = { onSelectTab(RemoteTab.APPS) },
          modifier = Modifier.weight(1f),
        )
      }

      if (state.activeTab == RemoteTab.REMOTE) {
        RemoteControlTab(
          state = state,
          onToggleInfo = onToggleInfo,
          onToggleKeyboard = onToggleKeyboard,
          onCommand = onCommand,
          onToggleMute = onToggleMute,
          onSendText = onSendText,
        )
      } else {
        AppsLauncherTab(
          apps = state.controller.apps,
          searchQuery = state.appSearchQuery,
          onSearchChange = onAppSearchChange,
          onLaunchApp = onLaunchApp,
        )
      }
    }

    if (state.showConnectionInfo) {
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .padding(top = 42.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF252830),
        border = BorderStroke(1.dp, Color(0x2EFFFFFF)),
        shadowElevation = 12.dp,
      ) {
        Column(
          modifier = Modifier.padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text("Connection Info", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
              text = when (state.controller.powerState) {
                PowerState.ON -> "On"
                PowerState.OFF -> "Standby"
                PowerState.UNKNOWN -> "Connected"
              },
              color = TextSecondary,
              fontSize = 12.sp,
            )
          }
          InfoRow("App", state.controller.nowPlaying.appName ?: state.controller.activeApp?.name ?: "Apple TV")
          InfoRow("Playback", state.controller.nowPlaying.playbackState.name.lowercase())
          InfoRow(
            "Timeline",
            "${state.livePositionSec}s / ${state.controller.nowPlaying.durationSec}s " +
              "rate=${state.controller.nowPlaying.playbackRate ?: "-"}",
          )
          InfoRow("Protocols", state.controller.pairedProtocols.joinToString(", ").ifBlank { "companion" })
          if (state.isDebugToolsEnabled) {
            Text("Now Playing Console", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = Color(0xFF17191E),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
              ) {
                val lines = state.controller.nowPlayingLog.takeLast(8).asReversed()
                if (lines.isEmpty()) {
                  Text(
                    "Waiting for Now Playing events…",
                    color = TextSecondary,
                    fontSize = 10.sp,
                  )
                } else {
                  lines.forEach { line ->
                    Text(
                      text = line,
                      color = TextSecondary,
                      fontFamily = FontFamily.Monospace,
                      fontSize = 9.sp,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun InfoRow(label: String, value: String) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, color = TextSecondary, fontSize = 12.sp)
    Text(value, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
  }
}

@Composable
private fun SegmentedPillTab(
  title: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .height(28.dp)
      .clip(RoundedCornerShape(999.dp))
      .background(if (selected) Color.White else Color.Transparent)
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = title,
      color = if (selected) Color(0xFF14161A) else Color(0xFFB7BCC7),
      fontSize = 13.sp,
      fontWeight = FontWeight.SemiBold,
    )
  }
}

@Composable
private fun RemoteControlTab(
  state: RemoteUiState,
  onToggleInfo: () -> Unit,
  onToggleKeyboard: () -> Unit,
  onCommand: (RemoteCommand, InputAction) -> Unit,
  onToggleMute: () -> Unit,
  onSendText: (String) -> Unit,
) {
  val haptics = LocalHapticFeedback.current
  val focusManager = LocalFocusManager.current
  val softwareKeyboard = LocalSoftwareKeyboardController.current
  val keyboardFocusRequester = remember { FocusRequester() }
  val isOn = state.controller.powerState != PowerState.OFF
  var textInput by remember { mutableStateOf("") }

  LaunchedEffect(state.isKeyboardVisible) {
    if (state.isKeyboardVisible) {
      keyboardFocusRequester.requestFocus()
      softwareKeyboard?.show()
    } else {
      softwareKeyboard?.hide()
      focusManager.clearFocus()
    }
  }

  Column(
    modifier = Modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    // Keyboard & Power Utility Row
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 8.dp, end = 8.dp, top = 6.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onToggleKeyboard,
        modifier = Modifier
          .size(30.dp)
          .clip(CircleShape)
          .background(if (state.isKeyboardVisible) Color(0x2DFFFFFF) else Color(0x17FFFFFF)),
      ) {
        Icon(
          Icons.Rounded.Keyboard,
          contentDescription = "Toggle Keyboard",
          tint = TextPrimary,
          modifier = Modifier.size(16.dp),
        )
      }

      IconButton(
        onClick = {
          haptics.performHapticFeedback(HapticFeedbackType.LongPress)
          onCommand(if (isOn) RemoteCommand.TURN_OFF else RemoteCommand.TURN_ON, InputAction.SINGLE_TAP)
        },
        modifier = Modifier
          .size(30.dp)
          .clip(CircleShape)
          .background(Color(0x17FFFFFF)),
      ) {
        Icon(
          Icons.Rounded.PowerSettingsNew,
          contentDescription = "Power",
          tint = if (isOn) PowerGreen else PowerRed,
          modifier = Modifier.size(17.dp),
        )
      }
    }

    AnimatedVisibility(
      visible = state.isKeyboardVisible,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp)
        .then(
          if (state.isKeyboardVisible) Modifier.padding(top = 16.dp) else Modifier,
        ),
    ) {
      OutlinedTextField(
        value = textInput,
        onValueChange = { textInput = it },
        placeholder = { Text("Type to Apple TV (Send)…", fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(
          onSend = {
            if (textInput.isNotBlank()) {
              onSendText(textInput)
              textInput = ""
            }
          },
        ),
        colors = OutlinedTextFieldDefaults.colors(
          focusedTextColor = TextPrimary,
          unfocusedTextColor = TextPrimary,
          focusedBorderColor = AccentBlue,
          unfocusedBorderColor = Color(0x20FFFFFF),
          focusedContainerColor = Color(0x10FFFFFF),
          unfocusedContainerColor = Color(0x10FFFFFF),
          focusedPlaceholderColor = TextSecondary,
          unfocusedPlaceholderColor = TextSecondary,
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
          .fillMaxWidth()
          .focusRequester(keyboardFocusRequester),
      )
    }

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .padding(top = if (state.isKeyboardVisible) 16.dp else 0.dp)
        .then(
          if (state.isKeyboardVisible) {
            Modifier
              .clipToBounds()
              .verticalScroll(rememberScrollState())
          } else {
            Modifier
          },
        ),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = if (state.isKeyboardVisible) {
        Arrangement.spacedBy(12.dp)
      } else {
        Arrangement.SpaceBetween
      },
    ) {
      // Circular Clickpad with center Touch Trackpad
      CircularClickpad(
        onCommand = { cmd, act ->
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          onCommand(cmd, act)
        },
      )

      // Siri Remote Lower Cluster: (Back, Play/Pause, Mute) | (Home, Vertical Volume Pill)
      val btnSize = 52.dp
      val rowGap = 10.dp
      Row(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.Top,
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(rowGap)) {
          SiriCircleButton(size = btnSize, onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onCommand(RemoteCommand.MENU, InputAction.SINGLE_TAP)
          }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Back", tint = TextPrimary, modifier = Modifier.size(26.dp))
          }
          SiriCircleButton(size = btnSize, onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onCommand(RemoteCommand.PLAY_PAUSE, InputAction.SINGLE_TAP)
          }) {
            Icon(
              if (state.controller.nowPlaying.playbackState == PlaybackState.PLAYING) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
              contentDescription = "Play/Pause",
              tint = TextPrimary,
              modifier = Modifier.size(22.dp),
            )
          }
          SiriCircleButton(
            size = btnSize,
            containerColor = if (state.controller.muted) PowerRed.copy(alpha = 0.28f) else SurfaceBtn,
            onClick = {
              haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              onToggleMute()
            },
          ) {
            Icon(
              Icons.AutoMirrored.Rounded.VolumeOff,
              contentDescription = "Mute",
              tint = if (state.controller.muted) Color(0xFFFF8E87) else TextPrimary,
              modifier = Modifier.size(20.dp),
            )
          }
        }

        Column(verticalArrangement = Arrangement.spacedBy(rowGap)) {
          SiriCircleButton(
            size = btnSize,
            onClick = {
              haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              onCommand(RemoteCommand.HOME, InputAction.SINGLE_TAP)
            },
            onLongClick = {
              haptics.performHapticFeedback(HapticFeedbackType.LongPress)
              onCommand(RemoteCommand.HOME, InputAction.HOLD)
            },
          ) {
            Icon(Icons.Rounded.Tv, contentDescription = "Home", tint = TextPrimary, modifier = Modifier.size(20.dp))
          }

          // Vertical Volume Pill with subtle white-grey fill (no % text)
          VolumePill(
            width = btnSize,
            height = btnSize * 2 + rowGap,
            volume = if (state.controller.muted) 0 else state.controller.volume,
            muted = state.controller.muted,
            onVolumeUp = {
              haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              onCommand(RemoteCommand.VOLUME_UP, InputAction.SINGLE_TAP)
            },
            onVolumeDown = {
              haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              onCommand(RemoteCommand.VOLUME_DOWN, InputAction.SINGLE_TAP)
            },
          )
        }
      }

      // Now Playing Media Player
      NowPlayingCard(
        state = state,
        onToggleInfo = onToggleInfo,
        onCommand = { cmd ->
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          onCommand(cmd, InputAction.SINGLE_TAP)
        },
      )
    }
  }
}

@Composable
private fun CircularClickpad(
  onCommand: (RemoteCommand, InputAction) -> Unit,
) {
  var dragAccX by remember { mutableFloatStateOf(0f) }
  var dragAccY by remember { mutableFloatStateOf(0f) }
  val thresholdPx = 56f

  Box(
    modifier = Modifier
      .size(168.dp)
      .clip(CircleShape)
      .background(SurfacePad),
    contentAlignment = Alignment.Center,
  ) {
    // Up
    ClickpadDotButton(
      modifier = Modifier
        .align(Alignment.TopCenter)
        .padding(top = 6.dp),
      onClick = { onCommand(RemoteCommand.UP, InputAction.SINGLE_TAP) },
    )
    // Down
    ClickpadDotButton(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(bottom = 6.dp),
      onClick = { onCommand(RemoteCommand.DOWN, InputAction.SINGLE_TAP) },
    )
    // Left
    ClickpadDotButton(
      modifier = Modifier
        .align(Alignment.CenterStart)
        .padding(start = 6.dp),
      onClick = { onCommand(RemoteCommand.LEFT, InputAction.SINGLE_TAP) },
    )
    // Right
    ClickpadDotButton(
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .padding(end = 6.dp),
      onClick = { onCommand(RemoteCommand.RIGHT, InputAction.SINGLE_TAP) },
    )

    // Center Select + Trackpad Surface
    Box(
      modifier = Modifier
        .size(74.dp)
        .clip(CircleShape)
        .background(SurfaceCenter)
        .pointerInput(Unit) {
          detectTapGestures(
            onTap = { onCommand(RemoteCommand.SELECT, InputAction.SINGLE_TAP) },
            onLongPress = { onCommand(RemoteCommand.SELECT, InputAction.HOLD) },
          )
        }
        .pointerInput(Unit) {
          detectDragGestures(
            onDragStart = {
              dragAccX = 0f
              dragAccY = 0f
            },
            onDrag = { change, dragAmount ->
              change.consume()
              dragAccX += dragAmount.x
              dragAccY += dragAmount.y
              if (abs(dragAccX) >= thresholdPx || abs(dragAccY) >= thresholdPx) {
                val cmd = if (abs(dragAccX) > abs(dragAccY)) {
                  if (dragAccX > 0f) RemoteCommand.RIGHT else RemoteCommand.LEFT
                } else {
                  if (dragAccY > 0f) RemoteCommand.DOWN else RemoteCommand.UP
                }
                onCommand(cmd, InputAction.SINGLE_TAP)
                dragAccX = 0f
                dragAccY = 0f
              }
            },
          )
        },
    )
  }
}

@Composable
private fun ClickpadDotButton(
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Box(
    modifier = modifier
      .size(44.dp)
      .clip(CircleShape)
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .size(5.dp)
        .clip(CircleShape)
        .background(Color.White.copy(alpha = 0.9f)),
    )
  }
}

@Composable
private fun SiriCircleButton(
  size: androidx.compose.ui.unit.Dp,
  containerColor: Color = SurfaceBtn,
  onClick: () -> Unit,
  onLongClick: (() -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  Box(
    modifier = Modifier
      .size(size)
      .clip(CircleShape)
      .background(containerColor)
      .pointerInput(onClick, onLongClick) {
        detectTapGestures(
          onTap = { onClick() },
          onLongPress = { onLongClick?.invoke() },
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    content()
  }
}

@Composable
private fun VolumePill(
  width: androidx.compose.ui.unit.Dp,
  height: androidx.compose.ui.unit.Dp,
  volume: Int,
  muted: Boolean,
  onVolumeUp: () -> Unit,
  onVolumeDown: () -> Unit,
) {
  val animatedFraction by animateFloatAsState(
    targetValue = (volume.coerceIn(0, 100) / 100f),
    label = "volumeFill",
  )

  Box(
    modifier = Modifier
      .width(width)
      .height(height)
      .clip(RoundedCornerShape(999.dp))
      .background(SurfaceBtn),
  ) {
    // Subtle white-grey progress fill from bottom (no % text)
    Box(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .fillMaxHeight(animatedFraction)
        .background(
          if (muted) {
            Brush.verticalGradient(listOf(Color(0x0FFFFFFF), Color(0x0AFFFFFF)))
          } else {
            Brush.verticalGradient(listOf(Color(0x38FFFFFF), Color(0x1CFFFFFF)))
          }
        ),
    )

    Column(modifier = Modifier.fillMaxSize()) {
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .clickable(onClick = onVolumeUp),
        contentAlignment = Alignment.Center,
      ) {
        Icon(Icons.Rounded.Add, contentDescription = "Volume Up", tint = TextPrimary, modifier = Modifier.size(20.dp))
      }
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .clickable(onClick = onVolumeDown),
        contentAlignment = Alignment.Center,
      ) {
        Icon(Icons.Rounded.Remove, contentDescription = "Volume Down", tint = TextPrimary, modifier = Modifier.size(20.dp))
      }
    }
  }
}

@Composable
private fun NowPlayingCard(
  state: RemoteUiState,
  onToggleInfo: () -> Unit,
  onCommand: (RemoteCommand) -> Unit,
) {
  val np = state.controller.nowPlaying
  val artworkBitmap: ImageBitmap? = remember(np.artworkKey) {
    np.artworkBytes?.let { bytes ->
      runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
    }
  }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = Color(0x12FFFFFF),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
              Brush.linearGradient(listOf(Color(0xFF272B34), Color(0xFF14161B)))
            ),
          contentAlignment = Alignment.Center,
        ) {
          if (artworkBitmap != null) {
            Image(
              bitmap = artworkBitmap,
              contentDescription = "Now Playing Artwork",
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else {
            val glyph = (np.appName ?: state.controller.activeApp?.name ?: "TV")
              .take(2)
              .uppercase()
            Text(glyph, color = Color.White.copy(alpha = 0.72f), fontWeight = FontWeight.Bold, fontSize = 16.sp)
          }
        }

        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = np.title ?: state.controller.activeApp?.name ?: "Apple TV Ready",
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val sub = listOfNotNull(np.artist, np.album).joinToString(" — ")
            .ifBlank { np.appName ?: "Nothing Playing" }
          Text(
            text = sub,
            color = TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (state.isDebugToolsEnabled) {
            Text(
              text = "Now Playing Console",
              color = AccentBlue,
              fontSize = 9.sp,
              modifier = Modifier.clickable(onClick = onToggleInfo),
            )
          }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = { onCommand(RemoteCommand.SKIP_BACKWARD) }, modifier = Modifier.size(30.dp)) {
            Icon(Icons.Rounded.FastRewind, contentDescription = "Skip Backward", tint = TextSecondary, modifier = Modifier.size(18.dp))
          }
          IconButton(onClick = { onCommand(RemoteCommand.PLAY_PAUSE) }, modifier = Modifier.size(32.dp)) {
            Icon(
              if (np.playbackState == PlaybackState.PLAYING) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
              contentDescription = "Play/Pause",
              tint = TextPrimary,
              modifier = Modifier.size(22.dp),
            )
          }
          IconButton(onClick = { onCommand(RemoteCommand.SKIP_FORWARD) }, modifier = Modifier.size(30.dp)) {
            Icon(Icons.Rounded.FastForward, contentDescription = "Skip Forward", tint = TextSecondary, modifier = Modifier.size(18.dp))
          }
        }
      }

      val dur = np.durationSec
      val pos = state.livePositionSec.coerceIn(0, dur.coerceAtLeast(0))
      val fraction = if (dur > 0) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f

      Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x28FFFFFF)),
        ) {
          Box(
            modifier = Modifier
              .fillMaxHeight()
              .fillMaxWidth(fraction)
              .background(Color.White.copy(alpha = 0.88f)),
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(formatSeconds(pos), color = TextSecondary, fontSize = 10.sp)
          Text(formatSeconds(dur), color = TextSecondary, fontSize = 10.sp)
        }
      }
    }
  }
}

@Composable
private fun AppsLauncherTab(
  apps: List<AppItem>,
  searchQuery: String,
  onSearchChange: (String) -> Unit,
  onLaunchApp: (AppItem) -> Unit,
) {
  val filtered = remember(apps, searchQuery) {
    val q = searchQuery.trim().lowercase()
    if (q.isEmpty()) apps else apps.filter {
      it.name.lowercase().contains(q) || it.id.lowercase().contains(q)
    }
  }

  Column(
    modifier = Modifier.fillMaxSize(),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    OutlinedTextField(
      value = searchQuery,
      onValueChange = onSearchChange,
      leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(16.dp)) },
      placeholder = { Text("Search apps...", fontSize = 13.sp) },
      singleLine = true,
      colors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = TextPrimary,
        unfocusedTextColor = TextPrimary,
        focusedBorderColor = Color.Transparent,
        unfocusedBorderColor = Color.Transparent,
        focusedContainerColor = Color(0x17FFFFFF),
        unfocusedContainerColor = Color(0x17FFFFFF),
        focusedPlaceholderColor = TextSecondary,
        unfocusedPlaceholderColor = TextSecondary,
      ),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth(),
    )

    if (filtered.isEmpty()) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
          text = if (apps.isEmpty()) "No launchable apps reported." else "No matching apps.",
          color = TextSecondary,
          fontSize = 13.sp,
        )
      }
    } else {
      LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
      ) {
        items(filtered, key = { it.id }) { app ->
          AppTile(app = app, onClick = { onLaunchApp(app) })
        }
      }
    }
  }
}

@Composable
private fun AppTile(
  app: AppItem,
  onClick: () -> Unit,
) {
  val style = remember(app.id, app.name) { appBrandStyle(app) }
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(16f / 10f)
        .clip(RoundedCornerShape(14.dp))
        .background(style.background)
        .then(
          if (app.active) Modifier.border(2.dp, Color.White, RoundedCornerShape(14.dp)) else Modifier
        ),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = style.label,
        color = style.foreground,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 8.dp),
      )
    }
    Text(
      text = app.name,
      color = Color(0xFFE4E8F0),
      fontSize = 12.sp,
      fontWeight = FontWeight.Medium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private data class AppBrandStyle(
  val background: Brush,
  val foreground: Color,
  val label: String,
)

private fun appBrandStyle(app: AppItem): AppBrandStyle {
  val id = app.id.lowercase()
  val name = app.name.lowercase()
  return when {
    id.contains("netflix") || name == "netflix" ->
      AppBrandStyle(Brush.linearGradient(listOf(Color.White, Color.White)), Color(0xFFE50914), "NETFLIX")
    id.contains("youtube") || name == "youtube" ->
      AppBrandStyle(Brush.linearGradient(listOf(Color.White, Color.White)), Color(0xFFFF0000), "▶ YouTube")
    id.contains("aiv") || name.contains("prime") ->
      AppBrandStyle(Brush.linearGradient(listOf(Color(0xFF0078FF), Color(0xFF005AD5))), Color.White, "prime video")
    id.contains("spotify") || name == "spotify" ->
      AppBrandStyle(Brush.linearGradient(listOf(Color(0xFF121212), Color(0xFF121212))), Color(0xFF1ED760), "Spotify")
    id.contains("hotstar") || name.contains("hotstar") ->
      AppBrandStyle(Brush.linearGradient(listOf(Color(0xFF0864D8), Color(0xFFE01164))), Color.White, "JioHotstar")
    id.contains("tvwatchlist") || name.contains("apple tv") || name == "tv" ->
      AppBrandStyle(Brush.linearGradient(listOf(Color(0xFF3A3D43), Color(0xFF2B2E33))), Color.White, "tv+")
    id.contains("settings") || name == "settings" ->
      AppBrandStyle(Brush.linearGradient(listOf(Color(0xFF3A3D43), Color(0xFF2B2E33))), Color(0xFFD8DCE6), "⚙ Settings")
    else -> {
      val initials = app.name.split(Regex("\\s+"))
        .mapNotNull { it.firstOrNull()?.uppercaseChar() }
        .take(3)
        .joinToString("")
        .ifBlank { "TV" }
      AppBrandStyle(Brush.linearGradient(listOf(Color(0xFF3A3D43), Color(0xFF2E3137))), Color(0xFFE5E9F2), initials)
    }
  }
}

@Composable
private fun PinPairingDialog(
  device: DiscoveredDevice,
  error: String?,
  isBusy: Boolean,
  onDismiss: () -> Unit,
  onSubmit: (String) -> Unit,
) {
  var pin by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = { if (!isBusy) onDismiss() },
    containerColor = CardBg,
    titleContentColor = TextPrimary,
    textContentColor = TextSecondary,
    title = { Text("Pair ${device.name}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Enter the 4-digit PIN displayed on your Apple TV screen.", fontSize = 13.sp)
        OutlinedTextField(
          value = pin,
          onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pin = it },
          placeholder = { Text("1234") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
          ),
          keyboardActions = KeyboardActions(onDone = { onSubmit(pin) }),
          colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            focusedBorderColor = AccentBlue,
            unfocusedBorderColor = Color(0x38FFFFFF),
          ),
          modifier = Modifier.fillMaxWidth(),
        )
        if (error != null) {
          Text(error, color = Color(0xFFFF827A), fontSize = 12.sp)
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSubmit(pin) },
        enabled = !isBusy && pin.length >= 4,
        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
      ) {
        if (isBusy) {
          CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
        } else {
          Text("Verify PIN", color = Color.White)
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !isBusy) {
        Text("Cancel", color = TextSecondary)
      }
    },
  )
}

private fun formatSeconds(totalSeconds: Int): String {
  val sec = totalSeconds.coerceAtLeast(0)
  val mins = sec / 60
  val rem = sec % 60
  return "$mins:${rem.toString().padStart(2, '0')}"
}
