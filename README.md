# Apple TV Remote for Android

A fast, standalone, **ad-free** Apple TV remote control app built natively in Kotlin and Jetpack Compose. No companion server or desktop bridge required—your Android phone connects directly to your Apple TV over local Wi-Fi using Apple's native Companion Link and AirPlay 2 / MediaRemote (MRP) protocols.

---

## Screenshots

| Live mDNS Discovery | Siri Remote & Now Playing | Apps Launcher |
| :---: | :---: | :---: |
| <img src="docs/screenshots/discovery.png" alt="Live mDNS Discovery" width="240" /> | <img src="docs/screenshots/remote.png" alt="Siri Remote and Now Playing" width="240" /> | <img src="docs/screenshots/apps.png" alt="16:10 Apps Launcher" width="240" /> |

---

## Key Features

- **Native mDNS Discovery + Manual IP Fallback**: Automatically discovers Apple TVs on your local Wi-Fi (`_companion-link._tcp.` and `_airplay._tcp.`) via Android `NsdManager`, with direct IP probing if multicast is restricted.
- **Single-PIN Pairing**: Pair once using the 4-digit PIN displayed on your TV. Companion HAP credentials (SRP-6a 3072-bit, Curve25519, Ed25519, ChaCha20-Poly1305) are stored encrypted in Android Keystore and reused automatically for AirPlay 2 `/pair-verify`—no second PIN prompt.
- **Siri Remote Experience**:
  - **Circular Clickpad & Touch Trackpad**: Tap directional dots or swipe across the center trackpad for smooth navigation with haptic feedback.
  - **Power & Utility Controls**: Live power state indicator (green when awake, red in standby) and quick inline keyboard toggle for typing directly into Apple TV text fields.
  - **Volume & Mute**: Vertical Siri-style volume rocker with a subtle level indicator and one-tap mute.
  - **Now Playing**: Live title, artist/app metadata, album/show artwork, playback progress bar, and transport controls (Skip Backward, Play/Pause, Skip Forward).
  - **16:10 Apps Launcher**: Searchable 2-column grid of installed tvOS apps for one-tap launching.
- **100% Private & Ad-Free**: Zero ads, zero analytics, and zero location permissions required.

---

## Getting Started (Users)

1. **Connect to the same Wi-Fi** as your Apple TV (tvOS 17–27+).
2. **Discover your Apple TV**: Open the app to scan automatically, or enter your Apple TV's IP address (e.g., `192.168.1.6`) and tap **Scan**.
3. **Pair with PIN**: Tap **Pair with PIN** and enter the 4-digit code shown on your TV screen.
4. **Control**: Once connected, use the **Remote** tab for navigation, volume, keyboard input, and Now Playing controls, or switch to **Apps** to launch installed tvOS apps.

---

## Permissions

| Permission | Purpose |
| :--- | :--- |
| `INTERNET` | Communicate directly with Apple TV over your local Wi-Fi network |
| `ACCESS_NETWORK_STATE` | Check local network availability |
| `ACCESS_WIFI_STATE` | Verify Wi-Fi connectivity for local discovery |
| `CHANGE_WIFI_MULTICAST_STATE` | Receive mDNS service advertisements reliably via `WifiManager.MulticastLock` |

---

## Building from Source

### Requirements
- **JDK 17**
- **Android SDK** (`compileSdk = 36`, `targetSdk = 35`, `minSdk = 26`)

### Commands

```bash
# Run unit tests
./gradlew testProdDebugUnitTest

# Build debug APK
./gradlew assembleProdDebug

# Install debug APK to a connected device
./gradlew installProdDebug
```

For signed release APK builds and CI/CD secret configuration, see [RELEASING.md](RELEASING.md).

---

## Project Architecture

```text
app/src/main/kotlin/com/appletvremote/app/
├── discovery/          # NsdManager mDNS discovery (_companion-link._tcp, _airplay._tcp) + IP probe
├── protocol/
│   ├── hap/            # TLV8, SRP-6a (3072-bit), Curve25519, Ed25519, ChaCha20-Poly1305, Keystore storage
│   ├── codec/          # OPACK2, Binary Plist (bplist00) + RTI NSKeyedArchiver, MRP Protobuf wire codec
│   ├── companion/      # Companion Link TCP client (HID commands, power, apps, RTI keyboard)
│   └── airplay/        # AirPlay 2 RTSP/HAP + MRP DataStream client (Now Playing, artwork, volume)
├── data/               # AppleTvRepository coordinating discovery, pairing, keepalive, and state
├── model/              # Domain models (DiscoveredDevice, RemoteCommand, NowPlayingInfo, AppItem)
└── ui/remote/          # Siri Remote Jetpack Compose UI & RemoteViewModel
```
