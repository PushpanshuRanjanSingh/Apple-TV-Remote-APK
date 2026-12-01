package com.appletvremote.app.protocol.companion

import com.appletvremote.app.model.AppItem
import com.appletvremote.app.model.InputAction
import com.appletvremote.app.model.PowerState
import com.appletvremote.app.protocol.codec.BinaryPlist
import com.appletvremote.app.protocol.codec.OpackCodec
import com.appletvremote.app.protocol.hap.HapAuthSession
import com.appletvremote.app.protocol.hap.HapCredentials
import com.appletvremote.app.protocol.hap.HapSessionCipher
import com.appletvremote.app.protocol.hap.HapTlv8
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeout
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

enum class CompanionFrameType(val code: Int) {
  UNKNOWN(0),
  NO_OP(1),
  PS_START(3),
  PS_NEXT(4),
  PV_START(5),
  PV_NEXT(6),
  U_OPACK(7),
  E_OPACK(8),
  P_OPACK(9);

  companion object {
    fun fromCode(code: Int): CompanionFrameType =
      entries.firstOrNull { it.code == code } ?: UNKNOWN
  }
}

enum class HidCommand(val code: Int) {
  UP(1),
  DOWN(2),
  LEFT(3),
  RIGHT(4),
  MENU(5),
  SELECT(6),
  HOME(7),
  VOLUME_UP(8),
  VOLUME_DOWN(9),
  SIRI(10),
  SCREENSAVER(11),
  SLEEP(12),
  WAKE(13),
  PLAY_PAUSE(14),
}

internal fun textInputFocusFromEvent(eventName: String, content: Map<*, *>): Boolean? =
  when (eventName) {
    "_tiStart", "_tiStarted" -> content.containsKey("_tiD")
    "_tiStopped" -> false
    else -> null
  }

/**
 * Native Kotlin implementation of Apple's Companion Link protocol (`_companion-link._tcp.`).
 */
class CompanionClient(
  private val host: String,
  private val port: Int,
  private val remoteName: String = android.os.Build.MODEL.ifBlank { "Android Remote" },
  private val onEvent: (String, Map<*, *>) -> Unit = { _, _ -> },
  private val onDisconnected: (Throwable?) -> Unit = {},
) {
  private var socket: Socket? = null
  private var input: DataInputStream? = null
  private var output: OutputStream? = null
  @Volatile private var cipher: HapSessionCipher? = null

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var readerJob: Job? = null
  private val writeMutex = Mutex()
  private val xidGen = AtomicInteger((1000..60000).random())

  private val pendingAuth = ConcurrentHashMap<Int, CompletableDeferred<Map<*, *>>>()
  private val pendingXid = ConcurrentHashMap<Int, CompletableDeferred<Map<*, *>>>()

  private var pairingAuthSession: HapAuthSession? = null
  private var serverSalt: ByteArray? = null
  private var serverPublicB: ByteArray? = null

  val isConnected: Boolean
    get() = socket?.isConnected == true && socket?.isClosed == false

  suspend fun startPairing(): Unit = withContext(Dispatchers.IO) {
    openSocket()
    val auth = HapAuthSession()
    pairingAuthSession = auth

    val tlvM1 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.METHOD to byteArrayOf(0x00),
        HapTlv8.SEQ_NO to byteArrayOf(0x01),
      )
    )
    val resp = exchangeAuth(
      CompanionFrameType.PS_START,
      linkedMapOf("_pd" to tlvM1, "_pwTy" to 1),
    )
    val pd = extractPairingData(resp)
    serverSalt = pd[HapTlv8.SALT] ?: error("Missing SRP salt in M2")
    serverPublicB = pd[HapTlv8.PUBLIC_KEY] ?: error("Missing SRP public key in M2")
  }

  suspend fun finishPairing(pin: String): HapCredentials = withContext(Dispatchers.IO) {
    val auth = pairingAuthSession ?: error("Pairing not started")
    val salt = serverSalt ?: error("Missing SRP salt")
    val pubB = serverPublicB ?: error("Missing SRP public key")

    val (pubA, proofM1) = auth.computeSrpProof(pin.trim(), pubB, salt)
    val tlvM3 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x03),
        HapTlv8.PUBLIC_KEY to pubA,
        HapTlv8.PROOF to proofM1,
      )
    )
    val respM4 = exchangeAuth(
      CompanionFrameType.PS_NEXT,
      linkedMapOf("_pd" to tlvM3, "_pwTy" to 1),
    )
    val pdM4 = extractPairingData(respM4)
    val serverProof = pdM4[HapTlv8.PROOF] ?: error("Missing SRP proof in M4")
    auth.verifyServerProof(serverProof)

    val nameOpack = OpackCodec.pack(linkedMapOf("name" to remoteName))
    val encryptedM5 = auth.buildPairSetupM5(remoteName, nameOpack)
    val tlvM5 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x05),
        HapTlv8.ENCRYPTED_DATA to encryptedM5,
      )
    )
    val respM6 = exchangeAuth(
      CompanionFrameType.PS_NEXT,
      linkedMapOf("_pd" to tlvM5, "_pwTy" to 1),
    )
    val pdM6 = extractPairingData(respM6)
    val encryptedM6 = pdM6[HapTlv8.ENCRYPTED_DATA] ?: error("Missing encrypted data in M6")
    val credentials = auth.completePairSetupM6(encryptedM6)
    close()
    credentials
  }

  suspend fun connect(credentials: HapCredentials): Unit = withContext(Dispatchers.IO) {
    openSocket()
    val auth = HapAuthSession(credentials.clientId)
    val tlvM1 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x01),
        HapTlv8.PUBLIC_KEY to auth.verifyPublicKey,
      )
    )
    val respM2 = exchangeAuth(
      CompanionFrameType.PV_START,
      linkedMapOf("_pd" to tlvM1, "_auTy" to 4),
    )
    val pdM2 = extractPairingData(respM2)
    val serverPub = pdM2[HapTlv8.PUBLIC_KEY] ?: error("Missing PV M2 public key")
    val encryptedM2 = pdM2[HapTlv8.ENCRYPTED_DATA] ?: error("Missing PV M2 encrypted data")

    val encryptedM3 = auth.buildPairVerifyM3(credentials, serverPub, encryptedM2)
    val tlvM3 = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x03),
        HapTlv8.ENCRYPTED_DATA to encryptedM3,
      )
    )
    val respM4 = exchangeAuth(
      CompanionFrameType.PV_NEXT,
      linkedMapOf("_pd" to tlvM3),
    )
    extractPairingData(respM4)

    val (outKey, inKey) = auth.deriveTransportKeys(
      salt = "",
      outputInfo = "ClientEncrypt-main",
      inputInfo = "ServerEncrypt-main",
    )
    cipher = HapSessionCipher(outKey, inKey, nonceLength = 12)
    android.util.Log.d("AppleTvRemote", "Companion Pair-Verify succeeded, sending _systemInfo")

    sendSystemInfo(credentials)
    startSession()
    runCatching { sendCommand("TVRCSessionStart", linkedMapOf("ProtocolVersionKey" to "1.2")) }
    runCatching { sendCommand("_touchStart", linkedMapOf("_height" to 1000.0, "_tFl" to 0, "_width" to 1000.0)) }
    runCatching {
      sendEvent(
        "_interest",
        linkedMapOf("_regEvents" to listOf("_iMC", "TVSystemStatus", "_tiStarted", "_tiStopped")),
      )
    }
      .onFailure { error ->
        android.util.Log.w(
          "AppleTvRemote",
          "Could not subscribe to Apple TV text focus events",
          error,
        )
      }
    runCatching { sendCommand("_tiStart", emptyMap<String, Any>()) }
      .onSuccess { response ->
        onEvent("_tiStart", response["_c"] as? Map<*, *> ?: emptyMap<Any, Any>())
      }
      .onFailure { error ->
        android.util.Log.d("AppleTvRemote", "Could not query Apple TV text input focus", error)
      }
  }

  suspend fun sendHid(command: HidCommand, action: InputAction = InputAction.SINGLE_TAP) {
    when (action) {
      InputAction.SINGLE_TAP -> {
        sendCommand("_hidC", linkedMapOf("_hBtS" to 1, "_hidC" to command.code))
        delay(25)
        sendCommand("_hidC", linkedMapOf("_hBtS" to 2, "_hidC" to command.code))
      }
      InputAction.DOUBLE_TAP -> {
        repeat(2) {
          sendCommand("_hidC", linkedMapOf("_hBtS" to 1, "_hidC" to command.code))
          delay(20)
          sendCommand("_hidC", linkedMapOf("_hBtS" to 2, "_hidC" to command.code))
          delay(60)
        }
      }
      InputAction.HOLD -> {
        sendCommand("_hidC", linkedMapOf("_hBtS" to 1, "_hidC" to command.code))
        delay(900)
        sendCommand("_hidC", linkedMapOf("_hBtS" to 2, "_hidC" to command.code))
      }
    }
  }

  suspend fun fetchAttentionState(): PowerState {
    val resp = sendCommand("FetchAttentionState", emptyMap<String, Any>())
    val content = resp["_c"] as? Map<*, *> ?: return PowerState.UNKNOWN
    val raw = (content["state"] as? Number)?.toInt() ?: return PowerState.UNKNOWN
    return when (raw) {
      0x01 -> PowerState.OFF
      0x02, 0x03 -> PowerState.ON
      else -> PowerState.UNKNOWN
    }
  }

  suspend fun fetchMediaVolume(): Int {
    val resp = sendCommand("_mcc", linkedMapOf("_mcc" to 5))
    val content = resp["_c"] as? Map<*, *> ?: error("Missing media volume response")
    val volume = (content["_vol"] as? Number)?.toFloat()
      ?: error("Missing media volume value")
    return (volume * 100f).roundToInt().coerceIn(0, 100)
  }

  suspend fun setMediaVolume(volumePercent: Int) {
    sendCommand(
      "_mcc",
      linkedMapOf(
        "_mcc" to 6,
        "_vol" to (volumePercent.coerceIn(0, 100) / 100f),
      ),
    )
  }

  suspend fun fetchApps(): List<AppItem> {
    val resp = sendCommand("FetchLaunchableApplicationsEvent", emptyMap<String, Any>())
    val content = resp["_c"] as? Map<*, *> ?: return emptyList()
    val result = mutableListOf<AppItem>()
    for ((k, v) in content) {
      val id = k as? String ?: continue
      val name = v as? String ?: id
      result.add(AppItem(id = id, name = name))
    }
    return result.sortedBy { it.name.lowercase() }
  }

  suspend fun launchApp(bundleId: String) {
    val key = if (bundleId.contains("://")) "_urlS" else "_bundleID"
    sendCommand("_launchApp", linkedMapOf(key to bundleId))
  }

  suspend fun sendText(text: String, clearExisting: Boolean = false) {
    runCatching { sendCommand("_tiStop", emptyMap<String, Any>()) }
    val startResp = sendCommand("_tiStart", emptyMap<String, Any>())
    val content = startResp["_c"] as? Map<*, *> ?: emptyMap<Any, Any>()
    onEvent("_tiStart", content)
    val tiData = content["_tiD"] as? ByteArray ?: error("No active Apple TV text field")
    val sessionUuid = BinaryPlist.extractRtiSessionUuid(tiData)
      ?: error("Missing RTI text session UUID")

    if (clearExisting) {
      sendEvent(
        "_tiC",
        linkedMapOf(
          "_tiV" to 1,
          "_tiD" to BinaryPlist.buildRtiClearTextPayload(sessionUuid),
        ),
      )
    }
    if (text.isNotEmpty()) {
      sendEvent(
        "_tiC",
        linkedMapOf(
          "_tiV" to 1,
          "_tiD" to BinaryPlist.buildRtiInputTextPayload(sessionUuid, text),
        ),
      )
    }
  }

  fun close() {
    readerJob?.cancel()
    readerJob = null
    pendingAuth.values.forEach { it.cancel() }
    pendingAuth.clear()
    pendingXid.values.forEach { it.cancel() }
    pendingXid.clear()
    runCatching { socket?.close() }
    socket = null
    input = null
    output = null
    cipher = null
  }

  fun destroy() {
    close()
    scope.cancel()
  }

  private fun openSocket() {
    close()
    val s = Socket()
    s.tcpNoDelay = true
    s.soTimeout = 0
    s.connect(InetSocketAddress(host, port), 4_000)
    socket = s
    input = DataInputStream(s.getInputStream())
    output = s.getOutputStream()
    readerJob = scope.launch { readLoop() }
  }

  private suspend fun readLoop() {
    val stream = input ?: return
    try {
      val header = ByteArray(4)
      while (scope.isActive) {
        stream.readFully(header)
        val frameType = CompanionFrameType.fromCode(header[0].toInt() and 0xFF)
        val length = ((header[1].toInt() and 0xFF) shl 16) or
          ((header[2].toInt() and 0xFF) shl 8) or
          (header[3].toInt() and 0xFF)
        require(length in 0..MAX_COMPANION_FRAME_BYTES) {
          "Companion frame too large: $length bytes"
        }
        val rawPayload = ByteArray(length)
        if (length > 0) stream.readFully(rawPayload)

        val activeCipher = cipher
        val payload = if (activeCipher != null && rawPayload.isNotEmpty()) {
          require(rawPayload.size >= 16) { "Encrypted Companion frame too short: ${rawPayload.size}" }
          activeCipher.decrypt(rawPayload, aad = header)
        } else {
          rawPayload
        }

        if (payload.isEmpty()) continue
        val decoded = OpackCodec.unpack(payload) as? Map<*, *> ?: continue
        if (com.appletvremote.app.BuildConfig.ENABLE_DEBUG_TOOLS) {
          android.util.Log.d("AppleTvRemote", "Companion rx frame=$frameType keys=${decoded.keys}")
        }
        dispatchFrame(frameType, decoded, isAuthenticated = activeCipher != null)
      }
    } catch (t: Throwable) {
      if (com.appletvremote.app.BuildConfig.ENABLE_DEBUG_TOOLS) {
        android.util.Log.e("AppleTvRemote", "Companion readLoop terminated", t)
      }
      if (socket != null && socket?.isClosed == false) {
        onDisconnected(t)
      }
    }
  }

  private fun dispatchFrame(
    frameType: CompanionFrameType,
    data: Map<*, *>,
    isAuthenticated: Boolean,
  ) {
    when (frameType) {
      CompanionFrameType.PS_START,
      CompanionFrameType.PS_NEXT,
      CompanionFrameType.PV_START,
      CompanionFrameType.PV_NEXT -> {
        pendingAuth.remove(frameType.code)?.complete(data)
      }
      CompanionFrameType.U_OPACK,
      CompanionFrameType.E_OPACK,
      CompanionFrameType.P_OPACK -> {
        if (!isAuthenticated) return
        val msgType = (data["_t"] as? Number)?.toInt()
        val xid = (data["_x"] as? Number)?.toInt()
        if (msgType == 3 && xid != null) {
          pendingXid.remove(xid)?.complete(data)
        } else if (msgType == 1) {
          val eventName = data["_i"] as? String ?: return
          val content = data["_c"] as? Map<*, *> ?: emptyMap<Any, Any>()
          onEvent(eventName, content)
        }
      }
      else -> Unit
    }
  }

  private suspend fun sendFrame(frameType: CompanionFrameType, payload: ByteArray) =
    withContext(Dispatchers.IO) {
      writeMutex.withLock {
        val out = output ?: error("Companion socket not connected")
        val encryptedLen = if (cipher != null && payload.isNotEmpty()) payload.size + 16 else payload.size
        val header = byteArrayOf(
          frameType.code.toByte(),
          ((encryptedLen ushr 16) and 0xFF).toByte(),
          ((encryptedLen ushr 8) and 0xFF).toByte(),
          (encryptedLen and 0xFF).toByte(),
        )
        val finalPayload = if (cipher != null && payload.isNotEmpty()) {
          cipher!!.encrypt(payload, aad = header)
        } else {
          payload
        }
        out.write(header)
        out.write(finalPayload)
        out.flush()
      }
    }

  private suspend fun exchangeAuth(
    frameType: CompanionFrameType,
    body: Map<String, Any>,
  ): Map<*, *> {
    val expectedResponseType = when (frameType) {
      CompanionFrameType.PS_START -> CompanionFrameType.PS_NEXT
      CompanionFrameType.PV_START -> CompanionFrameType.PV_NEXT
      else -> frameType
    }
    val deferred = CompletableDeferred<Map<*, *>>()
    pendingAuth[expectedResponseType.code] = deferred
    try {
      val withXid = LinkedHashMap<String, Any>(body).apply {
        if ("_x" !in this) put("_x", xidGen.incrementAndGet())
      }
      sendFrame(frameType, OpackCodec.pack(withXid))
      return withTimeout(8_000L) { deferred.await() }
    } finally {
      pendingAuth.remove(expectedResponseType.code, deferred)
    }
  }

  private suspend fun sendCommand(identifier: String, content: Map<String, Any>): Map<*, *> {
    val xid = xidGen.incrementAndGet()
    val deferred = CompletableDeferred<Map<*, *>>()
    pendingXid[xid] = deferred
    try {
      val body = linkedMapOf<String, Any>(
        "_i" to identifier,
        "_t" to 2,
        "_c" to content,
        "_x" to xid,
      )
      sendFrame(CompanionFrameType.E_OPACK, OpackCodec.pack(body))
      val resp = withTimeout(5_000L) { deferred.await() }
      val errCode = (resp["_em"] as? String)
      if (errCode != null) {
        error("Companion error ($identifier): $errCode")
      }
      return resp
    } finally {
      pendingXid.remove(xid, deferred)
    }
  }

  companion object {
    private const val MAX_COMPANION_FRAME_BYTES = 2 * 1024 * 1024
  }

  private suspend fun sendEvent(identifier: String, content: Map<String, Any>) {
    val xid = xidGen.incrementAndGet()
    val body = linkedMapOf<String, Any>(
      "_i" to identifier,
      "_t" to 1,
      "_c" to content,
      "_x" to xid,
    )
    sendFrame(CompanionFrameType.E_OPACK, OpackCodec.pack(body))
  }

  private suspend fun sendSystemInfo(credentials: HapCredentials) {
    val clientIdStr = String(credentials.clientId, StandardCharsets.UTF_8)
    sendCommand(
      "_systemInfo",
      linkedMapOf(
        "_bf" to 0,
        "_cf" to 512,
        "_clFl" to 128,
        "_i" to clientIdStr.replace("-", "").take(12),
        "_idsID" to clientIdStr,
        "_pubID" to clientIdStr,
        "_sf" to 256,
        "_sv" to "170.18",
        "model" to android.os.Build.MODEL,
        "name" to remoteName,
      ),
    )
  }

  private suspend fun startSession() {
    val localSid = (1..Int.MAX_VALUE).random()
    sendCommand(
      "_sessionStart",
      linkedMapOf(
        "_srvT" to "com.apple.tvremoteservices",
        "_sid" to localSid,
      ),
    )
  }

  private fun extractPairingData(resp: Map<*, *>): Map<Int, ByteArray> {
    val pd = resp["_pd"] as? ByteArray ?: error("Missing pairing data in Companion response")
    val tlv = HapTlv8.read(pd)
    if (HapTlv8.ERROR in tlv) {
      error(HapTlv8.errorDescription(tlv))
    }
    return tlv
  }
}
