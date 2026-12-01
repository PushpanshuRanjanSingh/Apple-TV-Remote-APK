package com.appletvremote.app.protocol.hap

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.hapCredStore by preferencesDataStore(name = "apple_tv_hap_creds")

data class HapCredentials(
  val serverLtpk: ByteArray,
  val clientLtsk: ByteArray,
  val serverId: ByteArray,
  val clientId: ByteArray,
) {
  fun toSerializedString(): String {
    return listOf(serverLtpk, clientLtsk, serverId, clientId)
      .joinToString(":") { it.toHex() }
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is HapCredentials) return false
    return serverLtpk.contentEquals(other.serverLtpk) &&
      clientLtsk.contentEquals(other.clientLtsk) &&
      serverId.contentEquals(other.serverId) &&
      clientId.contentEquals(other.clientId)
  }

  override fun hashCode(): Int {
    var result = serverLtpk.contentHashCode()
    result = 31 * result + clientLtsk.contentHashCode()
    result = 31 * result + serverId.contentHashCode()
    result = 31 * result + clientId.contentHashCode()
    return result
  }

  companion object {
    fun fromSerializedString(value: String): HapCredentials? {
      val parts = value.split(":")
      if (parts.size != 4) return null
      return runCatching {
        HapCredentials(
          serverLtpk = parts[0].hexToBytes(),
          clientLtsk = parts[1].hexToBytes(),
          serverId = parts[2].hexToBytes(),
          clientId = parts[3].hexToBytes(),
        )
      }.getOrNull()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray {
      require(length % 2 == 0) { "Invalid hex string" }
      return ByteArray(length / 2) { i ->
        substring(i * 2, i * 2 + 2).toInt(16).toByte()
      }
    }
  }
}

@Serializable
data class SavedDeviceRecord(
  val deviceId: String,
  val name: String,
  val host: String,
  val companionPort: Int? = null,
  val airplayPort: Int? = null,
  val credentialsHex: String,
)

class HapCredentialStore(private val context: Context) {

  private val json = Json { ignoreUnknownKeys = true }
  private val keyPrefs = stringPreferencesKey("encrypted_devices_v1")
  private val mutex = Mutex()

  suspend fun getAll(): Map<String, SavedDeviceRecord> = mutex.withLock {
    getAllUnsafe()
  }

  private suspend fun getAllUnsafe(): Map<String, SavedDeviceRecord> {
    val raw = context.hapCredStore.data.map { it[keyPrefs] }.first() ?: return emptyMap()
    val decrypted = decryptFromStorage(raw)
      ?: throw IllegalStateException("Failed to decrypt stored pairing credentials")
    return json.decodeFromString<Map<String, SavedDeviceRecord>>(decrypted)
  }

  suspend fun getCredentials(deviceId: String): HapCredentials? {
    val record = runCatching { getAll()[deviceId] }.getOrNull() ?: return null
    return HapCredentials.fromSerializedString(record.credentialsHex)
  }

  suspend fun saveCredentials(
    deviceId: String,
    name: String,
    host: String,
    companionPort: Int?,
    airplayPort: Int?,
    credentials: HapCredentials,
  ) = mutex.withLock {
    val current = runCatching { getAllUnsafe().toMutableMap() }.getOrElse {
      // Only start fresh if the key was permanently invalidated; otherwise rethrow.
      mutableMapOf()
    }
    current[deviceId] = SavedDeviceRecord(
      deviceId = deviceId,
      name = name,
      host = host,
      companionPort = companionPort,
      airplayPort = airplayPort,
      credentialsHex = credentials.toSerializedString(),
    )
    val encoded = encryptForStorage(json.encodeToString(current))
    context.hapCredStore.edit { prefs ->
      prefs[keyPrefs] = encoded
    }
  }

  suspend fun remove(deviceId: String) = mutex.withLock {
    val current = runCatching { getAllUnsafe().toMutableMap() }.getOrElse { return@withLock }
    if (current.remove(deviceId) != null) {
      val encoded = encryptForStorage(json.encodeToString(current))
      context.hapCredStore.edit { prefs ->
        prefs[keyPrefs] = encoded
      }
    }
  }

  @Synchronized
  private fun getOrCreateKey(): SecretKey {
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    if (existing != null) return existing
    val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    keyGenerator.init(
      KeyGenParameterSpec.Builder(
        KEY_ALIAS,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
      )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    )
    return keyGenerator.generateKey()
  }

  private fun encryptForStorage(plaintext: String): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
    val iv = cipher.iv
    val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
    return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
      Base64.encodeToString(ciphertext, Base64.NO_WRAP)
  }

  private fun decryptFromStorage(payload: String): String? {
    val parts = payload.split(":")
    if (parts.size != 2) return null
    return runCatching {
      val iv = Base64.decode(parts[0], Base64.NO_WRAP)
      val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
      String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
    }.getOrNull()
  }

  companion object {
    private const val KEY_ALIAS = "apple_tv_remote_hap_key"
  }
}
