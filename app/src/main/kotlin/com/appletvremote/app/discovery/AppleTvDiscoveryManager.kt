package com.appletvremote.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.appletvremote.app.model.DiscoveredDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Native mDNS discovery using Android [NsdManager] for `_companion-link._tcp.` and `_airplay._tcp.`
 * with manual IP probing fallback.
 */
class AppleTvDiscoveryManager(private val context: Context) {

  private val nsdManager: NsdManager by lazy {
    context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
  }

  private val wifiManager: WifiManager? by lazy {
    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
  }

  data class RawServiceRecord(
    val serviceName: String,
    val serviceType: String,
    val host: String,
    val port: Int,
    val txt: Map<String, String>,
  )

  suspend fun scan(
    timeoutMs: Long = 3_500L,
    manualHost: String? = null,
    isPairedCheck: (String) -> Boolean = { false },
  ): List<DiscoveredDevice> = withContext(Dispatchers.IO) {
    val trimmedHost = manualHost?.trim().orEmpty()
    val lock = wifiManager?.createMulticastLock("AppleTvMdnsLock")?.apply {
      setReferenceCounted(false)
      runCatching { acquire() }
    }

    try {
      val discovered = coroutineScope {
        val companionDeferred = async {
          browseServiceType(COMPANION_SERVICE_TYPE, timeoutMs)
        }
        val airplayDeferred = async {
          browseServiceType(AIRPLAY_SERVICE_TYPE, timeoutMs)
        }
        val probeDeferred = async {
          if (trimmedHost.isNotEmpty()) probeHostDirectly(trimmedHost) else null
        }

        val allRecords = companionDeferred.await() + airplayDeferred.await()
        val merged = mergeRecords(allRecords, isPairedCheck).toMutableList()
        val probed = probeDeferred.await()
        if (probed != null && merged.none { it.host == probed.host }) {
          merged.add(0, probed.copy(paired = isPairedCheck(probed.id)))
        } else if (trimmedHost.isNotEmpty()) {
          // If mDNS found it and manualHost was provided, prioritize matching host.
          val matching = merged.filter { it.host == trimmedHost }
          if (matching.isNotEmpty()) return@coroutineScope matching
        }
        merged
      }
      discovered.sortedBy { it.name.lowercase() }
    } finally {
      if (lock?.isHeld == true) {
        runCatching { lock.release() }
      }
    }
  }

  private suspend fun browseServiceType(
    serviceType: String,
    timeoutMs: Long,
  ): List<RawServiceRecord> = withContext(Dispatchers.IO) {
    val mutex = Mutex()
    val results = mutableListOf<RawServiceRecord>()
    val resolveMutex = Mutex()
    val resolveJobs = mutableListOf<Job>()
    val browseScope = CoroutineScope(coroutineContext)

    val listener = object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(regType: String) {}
      override fun onDiscoveryStopped(serviceType: String) {}
      override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
        Log.w(TAG, "NSD startDiscoveryFailed $serviceType code=$errorCode")
      }
      override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
      override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

      override fun onServiceFound(serviceInfo: NsdServiceInfo) {
        val job = browseScope.launch {
          val resolved = resolveMutex.withLock {
            resolveServiceInfo(serviceInfo)
          }
          if (resolved != null) {
            Log.d(TAG, "Resolved $serviceType -> ${resolved.serviceName} @ ${resolved.host}:${resolved.port}")
            mutex.withLock { results.add(resolved) }
          }
        }
        synchronized(resolveJobs) { resolveJobs.add(job) }
      }
    }

    try {
      nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
      delay(timeoutMs)
    } catch (t: Throwable) {
      Log.w(TAG, "NSD browse error for $serviceType", t)
    } finally {
      runCatching { nsdManager.stopServiceDiscovery(listener) }
    }

    val jobsSnapshot = synchronized(resolveJobs) { resolveJobs.toList() }
    withTimeoutOrNull(1_500L) { jobsSnapshot.joinAll() }
    mutex.withLock { results.toList() }
  }

  @Suppress("DEPRECATION")
  private suspend fun resolveServiceInfo(serviceInfo: NsdServiceInfo): RawServiceRecord? {
    val deferred = CompletableDeferred<RawServiceRecord?>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      val callback = object : NsdManager.ServiceInfoCallback {
        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
          deferred.complete(null)
        }

        override fun onServiceUpdated(info: NsdServiceInfo) {
          val ipv4 = info.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
            ?: info.hostAddresses.firstOrNull()?.hostAddress
          if (ipv4 != null) {
            deferred.complete(info.toRawRecord(ipv4))
            runCatching { nsdManager.unregisterServiceInfoCallback(this) }
          }
        }

        override fun onServiceLost() {}
        override fun onServiceInfoCallbackUnregistered() {
          if (!deferred.isCompleted) deferred.complete(null)
        }
      }
      runCatching {
        nsdManager.registerServiceInfoCallback(serviceInfo, { it.run() }, callback)
      }.onFailure {
        deferred.complete(null)
      }
      return withTimeoutOrNull(1_200L) { deferred.await() }.also {
        runCatching { nsdManager.unregisterServiceInfoCallback(callback) }
      }
    } else {
      val listener = object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
          deferred.complete(null)
        }

        override fun onServiceResolved(info: NsdServiceInfo) {
          val host = info.host?.hostAddress
          deferred.complete(if (host != null) info.toRawRecord(host) else null)
        }
      }
      runCatching {
        nsdManager.resolveService(serviceInfo, listener)
      }.onFailure {
        deferred.complete(null)
      }
      return withTimeoutOrNull(1_200L) { deferred.await() }
    }
  }

  private fun NsdServiceInfo.toRawRecord(hostAddress: String): RawServiceRecord {
    val txtMap = mutableMapOf<String, String>()
    attributes?.forEach { (k, v) ->
      if (k != null && v != null) {
        txtMap[k] = String(v, StandardCharsets.UTF_8)
      }
    }
    return RawServiceRecord(
      serviceName = serviceName ?: "Apple TV",
      serviceType = serviceType ?: "",
      host = hostAddress,
      port = port,
      txt = txtMap,
    )
  }

  /**
   * Probes an explicit IP address directly on AirPlay (7000) and Companion (49152) ports
   * when mDNS multicast is unavailable or filtered.
   */
  suspend fun probeHostDirectly(host: String): DiscoveredDevice? = withContext(Dispatchers.IO) {
    val cleanHost = host.trim()
    if (!isValidHostLiteral(cleanHost)) return@withContext null

    val airplayOpen = isPortReachable(cleanHost, DEFAULT_AIRPLAY_PORT)
    val companionPort = (49152..49160).firstOrNull { isPortReachable(cleanHost, it, timeoutMs = 450) }
    if (!airplayOpen && companionPort == null) return@withContext null

    val info = if (airplayOpen) fetchAirPlayInfo(cleanHost, DEFAULT_AIRPLAY_PORT) else emptyMap()
    val name = sanitizeDisplayString(info["name"]) ?: "Apple TV ($cleanHost)"
    val model = sanitizeDisplayString(info["model"]) ?: "Apple TV"
    val osVersion = sanitizeDisplayString(info["osBuildVersion"]) ?: ""
    val deviceId = sanitizeDisplayString(info["deviceID"]) ?: "atv-$cleanHost"

    val protocols = buildList {
      if (companionPort != null) add("companion")
      if (airplayOpen) add("airplay")
    }.ifEmpty { listOf("companion", "airplay") }

    DiscoveredDevice(
      id = deviceId,
      name = name,
      host = cleanHost,
      companionPort = companionPort ?: 49152,
      airplayPort = if (airplayOpen) DEFAULT_AIRPLAY_PORT else null,
      model = normalizeModel(model),
      osVersion = osVersion,
      protocols = protocols,
    )
  }

  private fun isPortReachable(host: String, port: Int, timeoutMs: Int = 900): Boolean {
    return runCatching {
      Socket().use { socket ->
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        true
      }
    }.getOrDefault(false)
  }

  private fun fetchAirPlayInfo(host: String, port: Int): Map<String, String> {
    return runCatching {
      Socket().use { socket ->
        socket.soTimeout = 1500
        socket.connect(InetSocketAddress(host, port), 1500)
        val req = "GET /info HTTP/1.1\r\nHost: $host:$port\r\nUser-Agent: AirPlay/320.20\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(req.toByteArray(StandardCharsets.US_ASCII))
        socket.getOutputStream().flush()
        val buf = ByteArrayOutputStream()
        val tmp = ByteArray(4096)
        val input = socket.getInputStream()
        val deadlineMs = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadlineMs) {
          val n = input.read(tmp)
          if (n <= 0) break
          buf.write(tmp, 0, n)
          if (buf.size() > 65536) break
        }
        val raw = buf.toByteArray()
        val headerEnd = indexOfHeaderEnd(raw)
        if (headerEnd < 0) return emptyMap()
        val body = raw.copyOfRange(headerEnd, raw.size)
        val text = String(body, StandardCharsets.UTF_8)
        extractXmlPlistStrings(text)
      }
    }.getOrDefault(emptyMap())
  }

  private fun indexOfHeaderEnd(data: ByteArray): Int {
    for (i in 0 until data.size - 3) {
      if (data[i] == '\r'.code.toByte() &&
        data[i + 1] == '\n'.code.toByte() &&
        data[i + 2] == '\r'.code.toByte() &&
        data[i + 3] == '\n'.code.toByte()
      ) {
        return i + 4
      }
    }
    return -1
  }

  private fun extractXmlPlistStrings(xml: String): Map<String, String> {
    val map = mutableMapOf<String, String>()
    val regex = Regex("<key>([^<]+)</key>\\s*<string>([^<]*)</string>")
    regex.findAll(xml).forEach { match ->
      map[match.groupValues[1]] = match.groupValues[2]
    }
    return map
  }

  companion object {
    private const val TAG = "AppleTvRemote"
    const val COMPANION_SERVICE_TYPE = "_companion-link._tcp."
    const val AIRPLAY_SERVICE_TYPE = "_airplay._tcp."
    const val DEFAULT_AIRPLAY_PORT = 7000

    private val HOST_PATTERN = Regex("^[A-Za-z0-9.:\\-\\[\\]%]{1,253}$")

    internal fun isValidHostLiteral(host: String): Boolean {
      if (host.isEmpty() || host.length > 253) return false
      if (host.any { it == '\r' || it == '\n' || it.isWhitespace() || it == '/' || it == '@' }) return false
      return HOST_PATTERN.matches(host)
    }

    private fun sanitizeDisplayString(raw: String?): String? {
      val cleaned = raw?.filter { !it.isISOControl() }?.trim()?.take(128)
      return cleaned?.takeIf { it.isNotEmpty() }
    }

    internal fun mergeRecords(
      records: List<RawServiceRecord>,
      isPairedCheck: (String) -> Boolean,
    ): List<DiscoveredDevice> {
      val byHost = linkedMapOf<String, MutableList<RawServiceRecord>>()
      for (rec in records) {
        byHost.getOrPut(rec.host) { mutableListOf() }.add(rec)
      }

      val devices = mutableListOf<DiscoveredDevice>()
      for ((host, hostRecords) in byHost) {
        val companion = hostRecords.firstOrNull { it.serviceType.contains("companion-link") }
        val airplay = hostRecords.firstOrNull { it.serviceType.contains("airplay") }

        val modelRaw = airplay?.txt["model"]
          ?: companion?.txt["rpMd"]
          ?: companion?.txt["model"]
          ?: ""
        if (!isAppleTvModel(modelRaw, companion, airplay)) continue

        val id = airplay?.txt["deviceid"]
          ?: companion?.txt["rpMac"]
          ?: companion?.txt["rpHA"]
          ?: "atv-$host"

        val name = (airplay?.serviceName ?: companion?.serviceName ?: "Apple TV")
          .substringBefore("@")
          .ifBlank { "Apple TV" }

        val osVersion = airplay?.txt["osvers"]
          ?: companion?.txt["rpVr"]
          ?: ""

        val protocols = buildList {
          if (companion != null) add("companion")
          if (airplay != null) add("airplay")
        }

        devices.add(
          DiscoveredDevice(
            id = id,
            name = name,
            host = host,
            companionPort = companion?.port?.takeIf { it > 0 },
            airplayPort = airplay?.port?.takeIf { it > 0 },
            model = normalizeModel(modelRaw),
            osVersion = osVersion,
            paired = isPairedCheck(id),
            protocols = protocols,
          )
        )
      }
      return devices
    }

    internal fun isAppleTvModel(
      modelRaw: String,
      companion: RawServiceRecord?,
      airplay: RawServiceRecord?,
    ): Boolean {
      val m = modelRaw.lowercase()
      if (m.contains("homepod") ||
        m.contains("airport") ||
        m.contains("macbook") ||
        m.contains("imac") ||
        m.contains("macmini") ||
        m.contains("macpro") ||
        m.contains("mac studio") ||
        m.contains("iphone") ||
        m.contains("ipad") ||
        Regex("^mac\\d+,").containsMatchIn(m)
      ) {
        return false
      }
      if (m.contains("appletv") || m.contains("apple tv")) return true
      // If model wasn't advertised in TXT, allow when companion-link is present.
      return companion != null || airplay != null
    }

    internal fun normalizeModel(raw: String): String {
      val m = raw.trim()
      return when {
        m.startsWith("AppleTV14,") -> "Apple TV 4K (3rd gen)"
        m.startsWith("AppleTV11,") -> "Apple TV 4K (2nd gen)"
        m.startsWith("AppleTV6,") -> "Apple TV 4K (1st gen)"
        m.startsWith("AppleTV5,") -> "Apple TV HD"
        m.isBlank() -> "Apple TV"
        else -> m
      }
    }
  }
}
