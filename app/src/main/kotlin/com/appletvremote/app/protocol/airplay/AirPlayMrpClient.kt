package com.appletvremote.app.protocol.airplay

import com.appletvremote.app.model.MediaType
import com.appletvremote.app.model.NowPlayingInfo
import com.appletvremote.app.model.PlaybackState
import com.appletvremote.app.protocol.codec.BinaryPlist
import com.appletvremote.app.protocol.codec.ProtoWire
import com.appletvremote.app.protocol.codec.ProtoWire.firstBytes
import com.appletvremote.app.protocol.codec.ProtoWire.firstDouble
import com.appletvremote.app.protocol.codec.ProtoWire.firstFloat
import com.appletvremote.app.protocol.codec.ProtoWire.firstString
import com.appletvremote.app.protocol.codec.ProtoWire.firstVarint
import com.appletvremote.app.protocol.hap.HapAuthSession
import com.appletvremote.app.protocol.hap.HapCredentials
import com.appletvremote.app.protocol.hap.HapSessionCipher
import com.appletvremote.app.protocol.hap.HapTlv8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random

internal fun calculateMrpPositionSeconds(
  elapsedTimeSec: Double?,
  elapsedTimeTimestamp: Double?,
  playbackRate: Float?,
  isPlaying: Boolean,
  nowUnixTimeSec: Double,
): Int? {
  val elapsed = elapsedTimeSec?.takeIf { it.isFinite() } ?: return null
  val timestamp = elapsedTimeTimestamp?.takeIf { it.isFinite() && it != 0.0 } ?: return null
  val rate = playbackRate?.toDouble() ?: if (isPlaying) 1.0 else 0.0
  val elapsedSinceTimestamp = (nowUnixTimeSec - 978_307_200.0 - timestamp).coerceAtLeast(0.0)
  return (elapsed + elapsedSinceTimestamp * rate)
    .takeIf { it.isFinite() }
    ?.roundToInt()
    ?.coerceAtLeast(0)
}

internal fun selectQueueContentItem(
  queueFields: Map<Int, List<ProtoWire.FieldValue>>,
): ByteArray? {
  val items = queueFields[2].orEmpty().mapNotNull {
    (it as? ProtoWire.FieldValue.Bytes)?.value
  }
  if (items.isEmpty()) return null
  val location = queueFields.firstVarint(1)?.toInt() ?: 0
  return items.getOrNull(location) ?: items.first()
}

internal fun buildSeekToPositionCommand(positionSec: Int): ByteArray {
  val options = ByteArrayOutputStream().apply {
    ProtoWire.writeDoubleField(this, 9, positionSec.coerceAtLeast(0).toDouble())
  }.toByteArray()
  return ByteArrayOutputStream().apply {
    ProtoWire.writeVarintField(this, 1, AirPlayMrpClient.MRP_CMD_SEEK_TO_PLAYBACK_POSITION.toLong())
    ProtoWire.writeBytesField(this, 2, options)
  }.toByteArray()
}

/**
 * AirPlay 2 + MRP DataStream client reusing Companion's HAP Ed25519 [HapCredentials]
 * for single-PIN `/pair-verify`, Now Playing metadata, artwork, and volume sync.
 */
class AirPlayMrpClient(
  private val host: String,
  private val port: Int = 7000,
  private val deviceName: String = android.os.Build.MODEL.ifBlank { "Android Remote" },
  private val onNowPlayingUpdated: (NowPlayingInfo) -> Unit = {},
  private val onNowPlayingDebug: (String) -> Unit = {},
  private val onVolumeUpdated: (Int) -> Unit = {},
  private val onDisconnected: (Throwable?) -> Unit = {},
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var rtspSocket: Socket? = null
  private var rtspIn: InputStream? = null
  private var rtspOut: OutputStream? = null
  private var rtspCipher: HapSessionCipher? = null
  private val rtspMutex = Mutex()
  private var cseq = 0
  private val dacpId = "%016X".format(Random.nextLong())
  private val activeRemote = Random.nextInt(1, Int.MAX_VALUE)
  private var sessionUri = "rtsp://$host/${Random.nextInt(100_000, 999_999)}"

  private var eventSocket: Socket? = null
  private var eventJob: Job? = null

  private var dataSocket: Socket? = null
  private var dataOut: OutputStream? = null
  private var dataCipher: HapSessionCipher? = null
  private var dataJob: Job? = null
  private val dataWriteMutex = Mutex()
  private var dataSeqNo = Random.nextLong(0x100000000L, 0x1FFFFFFFFL)

  private var feedbackJob: Job? = null
  private var nowPlayingPollJob: Job? = null
  @Volatile
  private var currentNowPlaying = NowPlayingInfo()
  @Volatile
  private var currentPositionUpdatedAtMs = 0L
  private var activeClientBundleIdentifier: String? = null
  private var activeClientDisplayName: String? = null
  private var activePlayerIdentifier: String? = null

  suspend fun connect(credentials: HapCredentials): Unit = withContext(Dispatchers.IO) {
    close()
    val targetHost = this@AirPlayMrpClient.host
    val targetPort = this@AirPlayMrpClient.port
    val s = Socket().apply {
      tcpNoDelay = true
      soTimeout = 5_000
      connect(InetSocketAddress(targetHost, targetPort), 4_000)
    }
    rtspSocket = s
    rtspIn = s.getInputStream()
    rtspOut = s.getOutputStream()
    val localIp = s.localAddress?.hostAddress ?: host
    sessionUri = "rtsp://$localIp/${Random.nextInt(100_000, 999_999)}"

    val auth = HapAuthSession(credentials.clientId)
    val m1 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x01),
        HapTlv8.PUBLIC_KEY to auth.verifyPublicKey,
      )
    )
    val respM2 = sendHttpPost("/pair-verify", m1)
    require(respM2.statusCode in 200..299) {
      "AirPlay pair-verify M1 rejected (${respM2.statusCode})"
    }
    val tlvM2 = HapTlv8.read(respM2.body)
    if (HapTlv8.ERROR in tlvM2) error(HapTlv8.errorDescription(tlvM2))
    val serverPub = tlvM2[HapTlv8.PUBLIC_KEY] ?: error("Missing AirPlay PV M2 public key")
    val encryptedM2 = tlvM2[HapTlv8.ENCRYPTED_DATA] ?: error("Missing AirPlay PV M2 encrypted data")

    val encryptedM3 = auth.buildPairVerifyM3(credentials, serverPub, encryptedM2)
    val m3 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x03),
        HapTlv8.ENCRYPTED_DATA to encryptedM3,
      )
    )
    val respM4 = sendHttpPost("/pair-verify", m3)
    require(respM4.statusCode in 200..299) {
      "AirPlay pair-verify M3 rejected (${respM4.statusCode})"
    }

    val (outKey, inKey) = auth.deriveTransportKeys(
      salt = "Control-Salt",
      outputInfo = "Control-Write-Encryption-Key",
      inputInfo = "Control-Read-Encryption-Key",
    )
    rtspCipher = HapSessionCipher(outKey, inKey)

    setupEventChannel(auth)
    sendRtspRequest("RECORD", sessionUri)
    setupDataChannel(auth)
    sendMrpHandshake(credentials)
    startFeedbackLoop()
  }

  suspend fun sendMediaCommand(commandCode: Int) {
    val cmdMsg = ByteArrayOutputStream().apply {
      ProtoWire.writeVarintField(this, 1, commandCode.toLong())
    }.toByteArray()
    android.util.Log.d("AppleTvRemote", "Sending MRP command=$commandCode")
    sendMrpProtobuf(createMrpMessage(1L, 6, cmdMsg))
  }

  suspend fun seekBy(offsetSeconds: Int) {
    val now = System.currentTimeMillis()
    val elapsedSinceUpdateSec = if (
      currentNowPlaying.playbackState == PlaybackState.PLAYING &&
      currentPositionUpdatedAtMs > 0L
    ) {
      (now - currentPositionUpdatedAtMs).coerceAtLeast(0L) / 1_000.0
    } else {
      0.0
    }
    val rate = currentNowPlaying.playbackRate?.toDouble()?.coerceAtLeast(0.0) ?: 1.0
    val currentPosition = currentNowPlaying.positionSec +
      (elapsedSinceUpdateSec * rate).roundToInt()
    val targetPosition = (currentPosition + offsetSeconds).let { target ->
      if (currentNowPlaying.durationSec > 0) {
        target.coerceIn(0, currentNowPlaying.durationSec)
      } else {
        target.coerceAtLeast(0)
      }
    }
    android.util.Log.d(
      "AppleTvRemote",
      "Seeking MRP offset=${offsetSeconds}s target=${targetPosition}s",
    )
    sendMrpProtobuf(
      createMrpMessage(1L, 6, buildSeekToPositionCommand(targetPosition)),
    )
  }

  suspend fun setVolume(volumePercent: Int) {
    val vol = (volumePercent.coerceIn(0, 100) / 100f)
    val setVolMsg = ByteArrayOutputStream().apply {
      ProtoWire.writeFloatField(this, 1, vol)
    }.toByteArray()
    sendMrpProtobuf(createMrpMessage(51L, 55, setVolMsg))
  }

  fun close() {
    feedbackJob?.cancel()
    feedbackJob = null
    nowPlayingPollJob?.cancel()
    nowPlayingPollJob = null
    dataJob?.cancel()
    dataJob = null
    eventJob?.cancel()
    eventJob = null
    runCatching { dataSocket?.close() }
    runCatching { eventSocket?.close() }
    runCatching { rtspSocket?.close() }
    dataSocket = null
    dataOut = null
    dataCipher = null
    eventSocket = null
    rtspSocket = null
    rtspIn = null
    rtspOut = null
    rtspCipher = null
    currentNowPlaying = NowPlayingInfo()
    currentPositionUpdatedAtMs = 0L
    activeClientBundleIdentifier = null
    activeClientDisplayName = null
    activePlayerIdentifier = null
  }

  fun destroy() {
    close()
    scope.cancel()
  }

  private suspend fun setupEventChannel(auth: HapAuthSession) {
    val body = BinaryPlist.encode(
      linkedMapOf(
        "isRemoteControlOnly" to true,
        "osName" to "iPhone OS",
        "sourceVersion" to "550.10",
        "timingProtocol" to "None",
        "model" to "iPhone10,6",
        "deviceID" to "FF:70:79:61:74:76",
        "osVersion" to "14.7.1",
        "osBuildVersion" to "18G82",
        "macAddress" to "02:70:79:61:74:76",
        "sessionUUID" to UUID.randomUUID().toString().uppercase(),
        "name" to deviceName,
      )
    )
    val resp = sendRtspRequest("SETUP", sessionUri, body, "application/x-apple-binary-plist")
    android.util.Log.d("AppleTvRemote", "RTSP SETUP event -> status=${resp.statusCode} bodyLen=${resp.body.size}")
    require(resp.statusCode in 200..299) { "RTSP SETUP event failed (${resp.statusCode})" }
    val plist = BinaryPlist.decode(resp.body) as? Map<*, *> ?: error("Invalid SETUP event response")
    val eventPort = (plist["eventPort"] as? Number)?.toInt() ?: error("Missing eventPort")

    val (outKey, inKey) = auth.deriveTransportKeys(
      salt = "Events-Salt",
      outputInfo = "Events-Read-Encryption-Key",
      inputInfo = "Events-Write-Encryption-Key",
    )
    val evSock = Socket().apply {
      tcpNoDelay = true
      soTimeout = 30_000
      connect(InetSocketAddress(host, eventPort), 4_000)
    }
    eventSocket = evSock
    val evCipher = HapSessionCipher(outKey, inKey)
    eventJob = scope.launch {
      runCatching {
        val inp = evSock.getInputStream()
        val out = evSock.getOutputStream()
        while (isActive) {
          val reqBytes = readHapBlock(inp, evCipher) ?: break
          val reqText = String(reqBytes, StandardCharsets.US_ASCII)
          val cseqLine = reqText.lines().firstOrNull { it.startsWith("CSeq:", ignoreCase = true) }
          val reply = buildString {
            append("RTSP/1.0 200 OK\r\n")
            if (cseqLine != null) append("$cseqLine\r\n")
            append("Content-Length: 0\r\nAudio-Latency: 0\r\n\r\n")
          }.toByteArray(StandardCharsets.US_ASCII)
          out.write(encryptHapBlocks(evCipher, reply))
          out.flush()
        }
      }
    }
  }

  private suspend fun setupDataChannel(auth: HapAuthSession) {
    val seed = Random.nextLong(1L, Long.MAX_VALUE)
    val setupBody = BinaryPlist.encode(
      linkedMapOf(
        "streams" to listOf(
          linkedMapOf(
            "controlType" to 2L,
            "channelID" to UUID.randomUUID().toString().uppercase(),
            "seed" to seed,
            "clientUUID" to UUID.randomUUID().toString().uppercase(),
            "type" to 130L,
            "wantsDedicatedSocket" to true,
            "clientTypeUUID" to "1910A70F-DBC0-4242-AF95-115DB30604E1",
          )
        )
      )
    )
    val resp = sendRtspRequest("SETUP", sessionUri, setupBody, "application/x-apple-binary-plist")
    android.util.Log.d("AppleTvRemote", "RTSP SETUP data -> status=${resp.statusCode} bodyLen=${resp.body.size}")
    require(resp.statusCode in 200..299) { "RTSP SETUP data failed (${resp.statusCode})" }
    val plist = BinaryPlist.decode(resp.body) as? Map<*, *> ?: error("Invalid SETUP data response")
    val streams = plist["streams"] as? List<*> ?: error("Missing streams in SETUP response")
    val stream0 = streams.firstOrNull() as? Map<*, *> ?: error("Empty streams list")
    val dataPort = (stream0["dataPort"] as? Number)?.toInt() ?: error("Missing dataPort")

    val (outKey, inKey) = auth.deriveTransportKeys(
      salt = "DataStream-Salt$seed",
      outputInfo = "DataStream-Output-Encryption-Key",
      inputInfo = "DataStream-Input-Encryption-Key",
    )
    val sock = Socket().apply {
      tcpNoDelay = true
      soTimeout = 30_000
      connect(InetSocketAddress(host, dataPort), 4_000)
    }
    dataSocket = sock
    dataOut = sock.getOutputStream()
    val cipher = HapSessionCipher(outKey, inKey)
    dataCipher = cipher

    dataJob = scope.launch { readDataLoop(sock.getInputStream(), cipher) }
  }

  private suspend fun sendMrpHandshake(credentials: HapCredentials) {
    val deviceInfo = ByteArrayOutputStream().apply {
      ProtoWire.writeStringField(this, 1, String(credentials.clientId, StandardCharsets.UTF_8))
      ProtoWire.writeStringField(this, 2, deviceName)
      ProtoWire.writeStringField(this, 3, "iPhone")
      ProtoWire.writeStringField(this, 4, "18G82")
      ProtoWire.writeStringField(this, 5, "com.apple.TVRemote")
      ProtoWire.writeStringField(this, 6, "344.28")
      ProtoWire.writeVarintField(this, 7, 1L) // protocolVersion
      ProtoWire.writeVarintField(this, 8, 108L) // lastSupportedMessageType
      ProtoWire.writeVarintField(this, 9, 1L) // supportsSystemPairing
      ProtoWire.writeVarintField(this, 10, 1L) // allowsPairing
      ProtoWire.writeStringField(this, 12, "com.apple.TVMusic")
      ProtoWire.writeVarintField(this, 13, 1L) // supportsACL
      ProtoWire.writeVarintField(this, 14, 1L) // supportsSharedQueue
      ProtoWire.writeVarintField(this, 15, 1L) // supportsExtendedMotion
      ProtoWire.writeVarintField(this, 17, 2L) // sharedQueueVersion
      ProtoWire.writeVarintField(this, 21, 1L) // deviceClass: iPhone-compatible remote
      ProtoWire.writeVarintField(this, 22, 1L) // logicalDeviceCount
    }.toByteArray()
    val devProto = createMrpMessage(15L, 20, deviceInfo)
    sendMrpProtobuf(devProto)

    val connState = ByteArrayOutputStream().apply {
      ProtoWire.writeVarintField(this, 1, 2L) // Connected
    }.toByteArray()
    val connProto = createMrpMessage(38L, 42, connState)
    sendMrpProtobuf(connProto)

    val updates = ByteArrayOutputStream().apply {
      ProtoWire.writeVarintField(this, 1, 1L) // artworkUpdates
      ProtoWire.writeVarintField(this, 2, 1L) // nowPlayingUpdates
      ProtoWire.writeVarintField(this, 3, 1L) // volumeUpdates
      ProtoWire.writeVarintField(this, 4, 1L) // keyboardUpdates
      ProtoWire.writeVarintField(this, 5, 1L) // outputDeviceUpdates
    }.toByteArray()
    val updatesProto = createMrpMessage(16L, 21, updates)
    sendMrpProtobuf(updatesProto)

    val keyboardSessionProto = createMrpMessage(24L, 29, ByteArray(0))
    sendMrpProtobuf(keyboardSessionProto)

    requestPlaybackQueue()
    startNowPlayingPollLoop()
  }

  private suspend fun requestPlaybackQueue() {
    val pqr = ByteArrayOutputStream().apply {
      ProtoWire.writeVarintField(this, 1, 0L) // location
      ProtoWire.writeVarintField(this, 2, 1L) // length
      ProtoWire.writeDoubleField(this, 4, 600.0) // artworkWidth
      ProtoWire.writeDoubleField(this, 5, 600.0) // artworkHeight
      ProtoWire.writeVarintField(this, 3, 1L) // includeMetadata
      ProtoWire.writeVarintField(this, 13, 1L) // returnContentItemAssetsInUserCompletion
    }.toByteArray()
    val pqrProto = createMrpMessage(32L, 37, pqr)
    sendMrpProtobuf(pqrProto)
  }

  private fun startNowPlayingPollLoop() {
    nowPlayingPollJob?.cancel()
    nowPlayingPollJob = scope.launch {
      while (isActive) {
        delay(5_000L)
        try {
          requestPlaybackQueue()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (err: Exception) {
          android.util.Log.e("AppleTvRemote", "Failed to refresh MRP playback queue", err)
          onDisconnected(err)
          break
        }
      }
    }
  }

  private fun createMrpMessage(type: Long, extensionField: Int, extension: ByteArray): ByteArray =
    ByteArrayOutputStream().apply {
      ProtoWire.writeVarintField(this, 1, type)
      ProtoWire.writeStringField(this, 2, UUID.randomUUID().toString().uppercase())
      ProtoWire.writeVarintField(this, 4, 0L)
      ProtoWire.writeBytesField(this, extensionField, extension)
      ProtoWire.writeStringField(this, 85, UUID.randomUUID().toString().uppercase())
    }.toByteArray()

  private suspend fun sendMrpProtobuf(protoBytes: ByteArray) = withContext(Dispatchers.IO) {
    val lengthPrefixed = ByteArrayOutputStream().apply {
      ProtoWire.encodeVarint(this, protoBytes.size.toLong())
      write(protoBytes)
    }.toByteArray()
    val bplist = BinaryPlist.encode(
      linkedMapOf("params" to linkedMapOf("data" to lengthPrefixed))
    )
    val msgType = "sync".toByteArray(StandardCharsets.US_ASCII) + ByteArray(8)
    val cmd = "comm".toByteArray(StandardCharsets.US_ASCII)
    val seq = dataSeqNo++
    val packet = buildDataStreamPacket(msgType, cmd, seq, bplist)
    dataWriteMutex.withLock {
      val out = dataOut ?: return@withLock
      val cipher = dataCipher ?: return@withLock
      out.write(encryptHapBlocks(cipher, packet))
      out.flush()
    }
  }

  private fun buildDataStreamPacket(
    messageType: ByteArray,
    command: ByteArray,
    seqNo: Long,
    payload: ByteArray,
  ): ByteArray {
    val totalSize = 32 + payload.size
    val bb = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
    bb.putInt(totalSize)
    bb.put(messageType, 0, 12)
    bb.put(command, 0, 4)
    bb.putLong(seqNo)
    bb.putInt(0)
    bb.put(payload)
    return bb.array()
  }

  private suspend fun readDataLoop(input: InputStream, cipher: HapSessionCipher) {
    val buffer = ByteArrayOutputStream()
    try {
      while (scope.isActive) {
        val chunk = readHapBlock(input, cipher) ?: break
        require(buffer.size() + chunk.size <= MAX_DATA_PACKET_BYTES) {
          "AirPlay DataStream buffer exceeded limit"
        }
        buffer.write(chunk)
        var bytes = buffer.toByteArray()
        while (bytes.size >= 32) {
          val size = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
          require(size in 32..MAX_DATA_PACKET_BYTES) { "Invalid DataStream packet size: $size" }
          if (bytes.size < size) break
          val msgType = String(bytes, 4, 4, StandardCharsets.US_ASCII)
          val seqNo = ByteBuffer.wrap(bytes, 20, 8).order(ByteOrder.BIG_ENDIAN).long
          val payload = bytes.copyOfRange(32, size)
          bytes = bytes.copyOfRange(size, bytes.size)

          val plist = runCatching { BinaryPlist.decode(payload) as? Map<*, *> }.getOrNull()
          val params = plist?.get("params") as? Map<*, *>
          val dataBytes = params?.get("data") as? ByteArray
          if (dataBytes != null) {
            handleIncomingMrpBytes(dataBytes)
          }
          if (msgType == "sync") {
            val reply = buildDataStreamPacket(
              "rply".toByteArray(StandardCharsets.US_ASCII) + ByteArray(8),
              ByteArray(4),
              seqNo,
              ByteArray(0),
            )
            dataWriteMutex.withLock {
              dataOut?.let { out ->
                out.write(encryptHapBlocks(cipher, reply))
                out.flush()
              }
            }
          }
        }
        buffer.reset()
        buffer.write(bytes)
      }
    } catch (t: Throwable) {
      if (dataSocket != null && dataSocket?.isClosed == false) {
        onDisconnected(t)
      }
    }
  }

  private fun handleIncomingMrpBytes(rawData: ByteArray) {
    if (com.appletvremote.app.BuildConfig.ENABLE_DEBUG_TOOLS) {
      val hexPreview = rawData.take(16).joinToString(" ") { "%02x".format(it) }
      android.util.Log.d("AppleTvRemote", "MRP raw size=${rawData.size} head=[$hexPreview]")
    }
    var pos = 0
    while (pos < rawData.size) {
      val msgBytes: ByteArray = if (rawData[pos] == 0x08.toByte()) {
        pos = rawData.size
        rawData
      } else {
        val (len, nextPos) = ProtoWire.readVarint(rawData, pos)
        require(len in 0L..(rawData.size - nextPos).toLong()) {
          "MRP message length out of bounds: $len"
        }
        val end = nextPos + len.toInt()
        val slice = rawData.copyOfRange(nextPos, end)
        pos = end
        slice
      }
      if (msgBytes.isEmpty()) break
      parseProtocolMessage(msgBytes)
    }
  }

  private fun parseProtocolMessage(msgBytes: ByteArray) {
    val fields = ProtoWire.decode(msgBytes)
    val type = fields.firstVarint(1)?.toInt() ?: return
    android.util.Log.d("AppleTvRemote", "MRP rx type=$type fields=${fields.keys}")
    val errorCode = fields.firstVarint(4)?.toInt()
    if (errorCode != null && errorCode != 0) {
      val description = fields.firstString(78)
      android.util.Log.w(
        "AppleTvRemote",
        "MRP error type=$type code=$errorCode description=$description",
      )
      emitNowPlayingDebug("ERROR type=$type code=$errorCode $description")
    }
    when (type) {
      46 -> { // SET_NOW_PLAYING_CLIENT_MESSAGE
        val clientMessage = fields.firstBytes(50) ?: return
        val clientFields = ProtoWire.decode(clientMessage)
        val clientBytes = clientFields.firstBytes(1) ?: return
        val client = ProtoWire.decode(clientBytes)
        val bundleId = client.firstString(2)
        val displayName = client.firstString(7)
        if (bundleId != activeClientBundleIdentifier) {
          activePlayerIdentifier = null
          currentNowPlaying = NowPlayingInfo(appName = displayName)
          currentPositionUpdatedAtMs = 0L
          onNowPlayingUpdated(currentNowPlaying)
        }
        activeClientBundleIdentifier = bundleId
        activeClientDisplayName = displayName
        emitNowPlayingDebug("ACTIVE_CLIENT bundle=${bundleId ?: "-"} name=${displayName ?: "-"}")
      }
      47 -> { // SET_NOW_PLAYING_PLAYER_MESSAGE
        val playerMessage = fields.firstBytes(51) ?: return
        val playerPath = ProtoWire.decode(playerMessage).firstBytes(1) ?: return
        updateActivePlayer(playerPath)
      }
      4 -> { // SET_STATE_MESSAGE
        val stateBytes = fields.firstBytes(9) ?: return
        val stateFields = ProtoWire.decode(stateBytes)
        val appName = stateFields.firstString(5) ?: stateFields.firstString(4)
        if (!isActivePlayerPath(stateFields.firstBytes(9), appName)) return
        parseSetStateMessage(stateBytes)
      }
      32 -> { // PLAYBACK_QUEUE_REQUEST_MESSAGE response
        val queueBytes = fields.firstBytes(37) ?: return
        val queueFields = ProtoWire.decode(queueBytes)
        if (!isActivePlayerPath(queueFields.firstBytes(5))) return
        val itemBytes = currentQueueItem(queueFields) ?: return
        parseContentItem(itemBytes)
      }
      52 -> { // VOLUME_DID_CHANGE_MESSAGE
        val volBytes = fields.firstBytes(56) ?: return
        val volFields = ProtoWire.decode(volBytes)
        val vol = volFields.firstFloat(1) ?: return
        onVolumeUpdated((vol * 100f).roundToInt().coerceIn(0, 100))
      }
      56 -> { // UPDATE_CONTENT_ITEM_MESSAGE
        val ucBytes = fields.firstBytes(60) ?: return
        val ucFields = ProtoWire.decode(ucBytes)
        if (!isActivePlayerPath(ucFields.firstBytes(2))) return
        val itemBytes = updatedCurrentItem(ucFields) ?: return
        parseContentItem(itemBytes)
      }
      57 -> { // UPDATE_CONTENT_ITEM_ARTWORK_MESSAGE
        val uaBytes = fields.firstBytes(61) ?: return
        val uaFields = ProtoWire.decode(uaBytes)
        if (!isActivePlayerPath(uaFields.firstBytes(2))) return
        val itemBytes = updatedCurrentItem(uaFields) ?: return
        parseContentItem(itemBytes)
      }
    }
  }

  private fun updateActivePlayer(playerPathBytes: ByteArray) {
    val playerPath = ProtoWire.decode(playerPathBytes)
    val client = playerPath.firstBytes(2)?.let { ProtoWire.decode(it) }
    val player = playerPath.firstBytes(3)?.let { ProtoWire.decode(it) }
    val bundleId = client?.firstString(2)
    val displayName = client?.firstString(7)
    val playerId = player?.firstString(1)
    if (bundleId != null && activeClientBundleIdentifier != null &&
      bundleId != activeClientBundleIdentifier
    ) {
      return
    }
    if (playerId != activePlayerIdentifier) {
      currentNowPlaying = NowPlayingInfo(
        appName = displayName ?: activeClientDisplayName,
      )
      currentPositionUpdatedAtMs = 0L
      onNowPlayingUpdated(currentNowPlaying)
    }
    activeClientBundleIdentifier = bundleId ?: activeClientBundleIdentifier
    activeClientDisplayName = displayName ?: activeClientDisplayName
    activePlayerIdentifier = playerId
    emitNowPlayingDebug(
      "ACTIVE_PLAYER client=${activeClientBundleIdentifier ?: "-"} player=${playerId ?: "-"}",
    )
  }

  private fun isActivePlayerPath(
    playerPathBytes: ByteArray?,
    displayName: String? = null,
  ): Boolean {
    val activeBundleId = activeClientBundleIdentifier
    val activePlayerId = activePlayerIdentifier
    if (playerPathBytes == null) {
      val activeName = activeClientDisplayName
      return activeName == null || displayName == null ||
        activeName.equals(displayName, ignoreCase = true)
    }

    val path = ProtoWire.decode(playerPathBytes)
    val client = path.firstBytes(2)?.let { ProtoWire.decode(it) }
    val player = path.firstBytes(3)?.let { ProtoWire.decode(it) }
    val bundleId = client?.firstString(2)
    val playerId = player?.firstString(1)
    if (activeBundleId != null && bundleId != null && bundleId != activeBundleId) return false
    if (activePlayerId != null && playerId != null && playerId != activePlayerId) return false
    if (bundleId == null && activeClientDisplayName != null && displayName != null &&
      !activeClientDisplayName.equals(displayName, ignoreCase = true)
    ) {
      return false
    }
    return true
  }

  private fun emitNowPlayingDebug(message: String) {
    val timestamp = android.text.format.DateFormat.format("HH:mm:ss.SSS", java.util.Date())
    onNowPlayingDebug("$timestamp $message")
  }

  private fun currentQueueItem(queueFields: Map<Int, List<ProtoWire.FieldValue>>): ByteArray? {
    val location = queueFields.firstVarint(1)?.toInt() ?: 0
    val selected = selectQueueContentItem(queueFields) ?: return null
    val itemCount = queueFields[2].orEmpty().size
    emitNowPlayingDebug(
      "QUEUE location=$location items=$itemCount " +
        "selected=${ProtoWire.decode(selected).firstString(1) ?: "-"}",
    )
    return selected
  }

  private fun updatedCurrentItem(updateFields: Map<Int, List<ProtoWire.FieldValue>>): ByteArray? {
    val items = updateFields[1].orEmpty().mapNotNull {
      (it as? ProtoWire.FieldValue.Bytes)?.value
    }
    if (items.isEmpty()) return null
    val currentIdentifier = currentNowPlaying.contentItemIdentifier
    return items.firstOrNull { item ->
      ProtoWire.decode(item).firstString(1) == currentIdentifier
    } ?: if (currentIdentifier == null || items.size == 1) {
      items.first()
    } else {
      null
    }
  }

  private fun parseSetStateMessage(stateBytes: ByteArray) {
    val fields = ProtoWire.decode(stateBytes)
    val pbStateRaw = fields.firstVarint(6)?.toInt()
    val pbState = when (pbStateRaw) {
      1 -> PlaybackState.PLAYING
      2 -> PlaybackState.PAUSED
      3 -> PlaybackState.STOPPED
      else -> currentNowPlaying.playbackState
    }
    val appName = fields.firstString(5) ?: fields.firstString(4) ?: currentNowPlaying.appName
    emitNowPlayingDebug(
      "SET_STATE app=${appName ?: "-"} state=${pbStateRaw ?: "-"} " +
        "player=${activePlayerIdentifier ?: "-"}",
    )
    var updated = currentNowPlaying.copy(playbackState = pbState, appName = appName)
    fields.firstBytes(1)?.let { nowPlayingBytes ->
      val nowPlaying = ProtoWire.decode(nowPlayingBytes)
      val playbackRate = nowPlaying.firstFloat(5)
      updated = updated.copy(
        title = nowPlaying.firstString(9) ?: updated.title,
        artist = nowPlaying.firstString(2) ?: updated.artist,
        album = nowPlaying.firstString(1) ?: updated.album,
        durationSec = nowPlaying.firstDouble(3)?.roundToInt()?.coerceAtLeast(0)
          ?: updated.durationSec,
        positionSec = nowPlaying.firstDouble(4)?.roundToInt()?.coerceAtLeast(0)
          ?: updated.positionSec,
        playbackRate = playbackRate ?: updated.playbackRate,
        playbackState = if (playbackRate != null && playbackRate != 0f) {
          PlaybackState.PLAYING
        } else {
          updated.playbackState
        },
      )
    }
    val pqBytes = fields.firstBytes(3)
    if (pqBytes != null) {
      val pqFields = ProtoWire.decode(pqBytes)
      val itemBytes = currentQueueItem(pqFields)
      if (itemBytes != null) {
        updated = mergeContentItem(updated, itemBytes)
      }
    }
    currentNowPlaying = updated
    currentPositionUpdatedAtMs = System.currentTimeMillis()
    emitNowPlayingDebug(
      "NOW_PLAYING title=${updated.title?.take(24) ?: "-"} " +
        "artist=${updated.artist?.take(16) ?: "-"} state=${updated.playbackState} " +
        "position=${updated.positionSec}/${updated.durationSec} " +
        "rate=${updated.playbackRate ?: "-"} art=${updated.artworkBytes?.size ?: 0}",
    )
    onNowPlayingUpdated(updated)
  }

  private fun parseContentItem(itemBytes: ByteArray) {
    val updated = mergeContentItem(currentNowPlaying, itemBytes)
    currentNowPlaying = updated
    currentPositionUpdatedAtMs = System.currentTimeMillis()
    onNowPlayingUpdated(updated)
  }

  private fun mergeContentItem(base: NowPlayingInfo, itemBytes: ByteArray): NowPlayingInfo {
    val itemFields = ProtoWire.decode(itemBytes)
    val itemIdentifier = itemFields.firstString(1)
    val metaBytes = itemFields.firstBytes(2)
    val artBytes = itemFields.firstBytes(3)
    val metadata = metaBytes?.let(ProtoWire::decode)
    val title = metadata?.firstString(1)
    val identifierChanged = itemIdentifier != null &&
      base.contentItemIdentifier != null &&
      itemIdentifier != base.contentItemIdentifier
    val titleChanged = title != null && base.title != null && title != base.title
    val newItem = identifierChanged || titleChanged
    var res = if (newItem) {
      base.copy(
        title = null,
        artist = null,
        album = null,
        positionSec = 0,
        durationSec = 0,
        contentItemIdentifier = itemIdentifier ?: base.contentItemIdentifier,
        artworkBytes = null,
        artworkKey = null,
      )
    } else {
      base.copy(contentItemIdentifier = itemIdentifier ?: base.contentItemIdentifier)
    }
    if (metaBytes != null) {
      val m = metadata ?: ProtoWire.decode(metaBytes)
      val playbackRate = m.firstFloat(39)
      val elapsedTime = m.firstDouble(35)
      val elapsedTimeTimestamp = m.firstDouble(74)
      val positionSec = calculateMrpPositionSeconds(
        elapsedTimeSec = elapsedTime,
        elapsedTimeTimestamp = elapsedTimeTimestamp,
        playbackRate = playbackRate,
        isPlaying = res.playbackState == PlaybackState.PLAYING,
        nowUnixTimeSec = System.currentTimeMillis() / 1_000.0,
      )
      val itemTitle = m.firstString(1) ?: res.title
      val artist = m.firstString(7) ?: m.firstString(8) ?: res.artist
      val album = m.firstString(6) ?: res.album
      val dur = m.firstDouble(14)?.roundToInt() ?: res.durationSec
      val mediaType = when (m.firstVarint(64)?.toInt()) {
        1 -> MediaType.MUSIC
        2 -> MediaType.VIDEO
        else -> res.mediaType
      }
      res = res.copy(
        title = itemTitle,
        artist = artist,
        album = album,
        durationSec = dur.coerceAtLeast(0),
        positionSec = positionSec?.let { position ->
          if (dur > 0) position.coerceAtMost(dur) else position
        } ?: res.positionSec,
        playbackRate = playbackRate ?: res.playbackRate,
        playbackState = if (playbackRate != null && playbackRate != 0f) {
          PlaybackState.PLAYING
        } else if (playbackRate == 0f && res.playbackState == PlaybackState.PLAYING) {
          PlaybackState.PAUSED
        } else {
          res.playbackState
        },
        mediaType = mediaType,
      )
    }
    if (itemIdentifier != null) {
      res = res.copy(contentItemIdentifier = itemIdentifier)
    }
    if (artBytes != null && artBytes.isNotEmpty()) {
      res = res.copy(
        artworkBytes = artBytes,
        artworkKey = artBytes.contentHashCode().toString(),
      )
    }
    emitNowPlayingDebug(
      "ITEM elapsed=${metadata?.firstDouble(35) ?: "-"} " +
        "timestamp=${metadata?.firstDouble(74) ?: "-"} " +
        "rate=${res.playbackRate ?: "-"} position=${res.positionSec}/${res.durationSec} " +
        "art=${res.artworkBytes?.size ?: 0} id=${itemIdentifier?.take(8) ?: "-"} " +
        "title=${res.title?.take(24) ?: "-"} artist=${res.artist?.take(16) ?: "-"}",
    )
    return res
  }

  private fun startFeedbackLoop() {
    feedbackJob?.cancel()
    feedbackJob = scope.launch {
      while (isActive) {
        delay(2_000L)
        runCatching {
          sendRtspRequest("POST", "/feedback")
        }.onFailure { err ->
          onDisconnected(err)
          break
        }
      }
    }
  }

  private data class HttpResp(val statusCode: Int, val body: ByteArray)

  private suspend fun sendHttpPost(
    path: String,
    body: ByteArray,
    contentType: String = "application/octet-stream",
  ): HttpResp = rtspMutex.withLock {
    val out = rtspOut ?: error("AirPlay socket not connected")
    val inp = rtspIn ?: error("AirPlay socket not connected")
    val headers = buildString {
      append("POST $path HTTP/1.1\r\n")
      append("Host: $host:$port\r\n")
      append("User-Agent: AirPlay/320.20\r\n")
      append("Connection: keep-alive\r\n")
      append("X-Apple-HKP: 3\r\n")
      append("Content-Type: $contentType\r\n")
      append("Content-Length: ${body.size}\r\n\r\n")
    }.toByteArray(StandardCharsets.US_ASCII)
    val packet = headers + body
    val cipher = rtspCipher
    out.write(if (cipher != null) encryptHapBlocks(cipher, packet) else packet)
    out.flush()
    readHttpResponse(inp, cipher)
  }

  private suspend fun sendRtspRequest(
    method: String,
    uri: String,
    body: ByteArray = ByteArray(0),
    contentType: String? = null,
  ): HttpResp = rtspMutex.withLock {
    val out = rtspOut ?: error("AirPlay RTSP socket not connected")
    val inp = rtspIn ?: error("AirPlay RTSP socket not connected")
    cseq++
    val headers = buildString {
      append("$method $uri RTSP/1.0\r\n")
      append("CSeq: $cseq\r\n")
      append("DACP-ID: $dacpId\r\n")
      append("Active-Remote: $activeRemote\r\n")
      append("Client-Instance: $dacpId\r\n")
      append("User-Agent: AirPlay/550.10\r\n")
      if (contentType != null && body.isNotEmpty()) {
        append("Content-Type: $contentType\r\n")
      }
      if (body.isNotEmpty()) {
        append("Content-Length: ${body.size}\r\n")
      }
      append("\r\n")
    }.toByteArray(StandardCharsets.US_ASCII)
    val packet = headers + body
    val cipher = rtspCipher
    out.write(if (cipher != null) encryptHapBlocks(cipher, packet) else packet)
    out.flush()
    readHttpResponse(inp, cipher)
  }

  private fun readHttpResponse(inp: InputStream, cipher: HapSessionCipher?): HttpResp {
    val buf = ByteArrayOutputStream()
    val tmp = ByteArray(4096)
    var headerEnd = -1
    var contentLength = 0
    while (true) {
      val chunk = if (cipher != null) {
        readHapBlock(inp, cipher) ?: throw EOFException("AirPlay HAP stream closed")
      } else {
        val n = inp.read(tmp)
        if (n <= 0) throw EOFException("AirPlay HTTP stream closed")
        tmp.copyOf(n)
      }
      buf.write(chunk)
      val bytes = buf.toByteArray()
      if (headerEnd < 0) {
        require(bytes.size <= MAX_HTTP_HEADER_BYTES) { "AirPlay HTTP header too large" }
        headerEnd = findHeaderEnd(bytes)
        if (headerEnd >= 0) {
          val headStr = String(bytes, 0, headerEnd, StandardCharsets.US_ASCII)
          val clLine = headStr.lines().firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
          contentLength = clLine?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
          require(contentLength in 0..MAX_HTTP_BODY_BYTES) {
            "Invalid AirPlay Content-Length: $contentLength"
          }
        }
      }
      if (headerEnd >= 0 && bytes.size.toLong() >= headerEnd.toLong() + contentLength.toLong()) {
        val headStr = String(bytes, 0, headerEnd, StandardCharsets.US_ASCII)
        val statusCode = headStr.lines().firstOrNull()
          ?.split(" ")
          ?.getOrNull(1)
          ?.toIntOrNull() ?: 200
        val body = bytes.copyOfRange(headerEnd, headerEnd + contentLength)
        return HttpResp(statusCode, body)
      }
    }
  }

  private fun findHeaderEnd(bytes: ByteArray): Int {
    for (i in 0 until bytes.size - 3) {
      if (bytes[i] == '\r'.code.toByte() &&
        bytes[i + 1] == '\n'.code.toByte() &&
        bytes[i + 2] == '\r'.code.toByte() &&
        bytes[i + 3] == '\n'.code.toByte()
      ) {
        return i + 4
      }
    }
    return -1
  }

  private fun encryptHapBlocks(cipher: HapSessionCipher, data: ByteArray): ByteArray {
    if (data.isEmpty()) return ByteArray(0)
    val out = ByteArrayOutputStream()
    var pos = 0
    while (pos < data.size) {
      val len = minOf(1024, data.size - pos)
      val aad = byteArrayOf((len and 0xFF).toByte(), ((len ushr 8) and 0xFF).toByte())
      val block = data.copyOfRange(pos, pos + len)
      val encrypted = cipher.encrypt(block, aad = aad)
      out.write(aad)
      out.write(encrypted)
      pos += len
    }
    return out.toByteArray()
  }

  private fun readHapBlock(inp: InputStream, cipher: HapSessionCipher): ByteArray? {
    val dis = DataInputStream(inp)
    val aad = ByteArray(2)
    try {
      dis.readFully(aad)
    } catch (_: EOFException) {
      return null
    }
    val len = (aad[0].toInt() and 0xFF) or ((aad[1].toInt() and 0xFF) shl 8)
    require(len in 0..MAX_HAP_BLOCK_BYTES) { "AirPlay HAP block too large: $len" }
    val encrypted = ByteArray(len + 16)
    dis.readFully(encrypted)
    return cipher.decrypt(encrypted, aad = aad)
  }

  companion object {
    private const val MAX_DATA_PACKET_BYTES = 4 * 1024 * 1024
    private const val MAX_HTTP_HEADER_BYTES = 16 * 1024
    private const val MAX_HTTP_BODY_BYTES = 1024 * 1024
    private const val MAX_HAP_BLOCK_BYTES = 16 * 1024

    const val MRP_CMD_PLAY = 1
    const val MRP_CMD_PAUSE = 2
    const val MRP_CMD_TOGGLE_PLAY_PAUSE = 3
    const val MRP_CMD_NEXT_TRACK = 5
    const val MRP_CMD_PREVIOUS_TRACK = 6
    const val MRP_CMD_SEEK_TO_PLAYBACK_POSITION = 45
  }
}
