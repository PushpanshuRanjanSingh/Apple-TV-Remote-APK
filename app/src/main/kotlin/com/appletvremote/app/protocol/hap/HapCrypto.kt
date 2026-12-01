package com.appletvremote.app.protocol.hap

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Pure-JVM HAP cryptographic primitives (HKDF-SHA512, ChaCha20-Poly1305, X25519, Ed25519, SRP-6a 3072-bit).
 */
object HapCrypto {

  private val random = SecureRandom()

  fun randomBytes(length: Int): ByteArray = ByteArray(length).also { random.nextBytes(it) }

  fun sha512(vararg parts: ByteArray): ByteArray {
    val digest = MessageDigest.getInstance("SHA-512")
    for (p in parts) digest.update(p)
    return digest.digest()
  }

  fun hkdfSha512(
    salt: String,
    info: String,
    sharedSecret: ByteArray,
    length: Int = 32,
  ): ByteArray {
    val generator = HKDFBytesGenerator(SHA512Digest())
    generator.init(
      HKDFParameters(
        sharedSecret,
        salt.toByteArray(StandardCharsets.UTF_8),
        info.toByteArray(StandardCharsets.UTF_8),
      )
    )
    return ByteArray(length).also { generator.generateBytes(it, 0, length) }
  }

  fun generateEd25519Seed(): ByteArray = randomBytes(32)

  fun ed25519PublicKey(seed: ByteArray): ByteArray {
    val priv = Ed25519PrivateKeyParameters(seed, 0)
    return priv.generatePublicKey().encoded
  }

  fun ed25519Sign(seed: ByteArray, message: ByteArray): ByteArray {
    val priv = Ed25519PrivateKeyParameters(seed, 0)
    val signer = Ed25519Signer()
    signer.init(true, priv)
    signer.update(message, 0, message.size)
    return signer.generateSignature()
  }

  fun ed25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
    if (publicKey.size != 32 || signature.size != 64) return false
    val pub = Ed25519PublicKeyParameters(publicKey, 0)
    val verifier = Ed25519Signer()
    verifier.init(false, pub)
    verifier.update(message, 0, message.size)
    return verifier.verifySignature(signature)
  }

  fun generateX25519KeyPair(): Pair<ByteArray, ByteArray> {
    val priv = X25519PrivateKeyParameters(random)
    return priv.encoded to priv.generatePublicKey().encoded
  }

  fun x25519SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
    require(privateKey.size == 32) { "Invalid X25519 private key length: ${privateKey.size}" }
    require(peerPublicKey.size == 32) { "Invalid X25519 peer public key length: ${peerPublicKey.size}" }
    val priv = X25519PrivateKeyParameters(privateKey, 0)
    val pub = X25519PublicKeyParameters(peerPublicKey, 0)
    val agreement = X25519Agreement()
    agreement.init(priv)
    val out = ByteArray(agreement.agreementSize)
    agreement.calculateAgreement(pub, out, 0)
    require(out.any { it != 0.toByte() }) { "Invalid X25519 shared secret (non-contributory key)" }
    return out
  }

  fun chachaEncrypt(
    key: ByteArray,
    nonce: ByteArray,
    plaintext: ByteArray,
    aad: ByteArray? = null,
  ): ByteArray {
    val paddedNonce = padNonce12(nonce)
    val cipher = ChaCha20Poly1305()
    cipher.init(true, AEADParameters(KeyParameter(key), 128, paddedNonce, aad))
    val out = ByteArray(cipher.getOutputSize(plaintext.size))
    val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
    cipher.doFinal(out, len)
    return out
  }

  fun chachaDecrypt(
    key: ByteArray,
    nonce: ByteArray,
    ciphertext: ByteArray,
    aad: ByteArray? = null,
  ): ByteArray {
    val paddedNonce = padNonce12(nonce)
    val cipher = ChaCha20Poly1305()
    cipher.init(false, AEADParameters(KeyParameter(key), 128, paddedNonce, aad))
    val out = ByteArray(cipher.getOutputSize(ciphertext.size))
    val len = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
    val finalLen = cipher.doFinal(out, len)
    return out.copyOf(len + finalLen)
  }

  fun padNonce12(nonce: ByteArray): ByteArray {
    if (nonce.size == 12) return nonce
    require(nonce.size < 12) { "Nonce length must be <= 12, got ${nonce.size}" }
    val out = ByteArray(12)
    System.arraycopy(nonce, 0, out, 12 - nonce.size, nonce.size)
    return out
  }

  fun counterNonce12(counter: Long, nonceLength: Int = 8): ByteArray {
    val out = ByteArray(12)
    val offset = if (nonceLength == 12) 0 else 4
    ByteBuffer.wrap(out, offset, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(counter)
    return out
  }
}

class HapSessionCipher(
  private val outKey: ByteArray,
  private val inKey: ByteArray,
  private val nonceLength: Int = 8,
) {
  private var outCounter = 0L
  private var inCounter = 0L

  fun encrypt(plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
    val nonce = HapCrypto.counterNonce12(outCounter++, nonceLength)
    return HapCrypto.chachaEncrypt(outKey, nonce, plaintext, aad)
  }

  fun decrypt(ciphertext: ByteArray, aad: ByteArray? = null): ByteArray {
    val nonce = HapCrypto.counterNonce12(inCounter++, nonceLength)
    return HapCrypto.chachaDecrypt(inKey, nonce, ciphertext, aad)
  }
}

/**
 * RFC 5054 3072-bit SRP-6a client + HAP Pair-Setup & Pair-Verify state machine.
 */
class HapAuthSession(
  private val clientId: ByteArray = UUID.randomUUID().toString().toByteArray(StandardCharsets.UTF_8),
  private val authPrivateSeed: ByteArray = HapCrypto.generateEd25519Seed(),
) {
  private val authPublicKey = HapCrypto.ed25519PublicKey(authPrivateSeed)
  private val verifyKeyPair = HapCrypto.generateX25519KeyPair()

  private var srpSessionKey: ByteArray? = null
  private var srpClientPublic: ByteArray? = null
  private var srpClientProof: ByteArray? = null
  private var srpServerProofExpected: ByteArray? = null
  private var pairSetupEncryptKey: ByteArray? = null
  private var verifySharedSecret: ByteArray? = null

  val verifyPublicKey: ByteArray
    get() = verifyKeyPair.second

  fun computeSrpProof(
    pin: String,
    serverPublicB: ByteArray,
    salt: ByteArray,
    ephemeralSeedOverride: ByteArray? = null,
  ): Pair<ByteArray, ByteArray> {
    val ephemeralSeed = ephemeralSeedOverride ?: HapCrypto.randomBytes(32)
    val a = BigInteger(1, ephemeralSeed)
    val nRaw = PRIME_3072.toByteArrayUnsigned()
    val gRaw = GENERATOR_5.toByteArrayUnsigned()
    val nBytes = padTo(nRaw, PRIME_3072_BYTES)
    val gBytesPadded = padTo(gRaw, PRIME_3072_BYTES)
    val k = BigInteger(1, HapCrypto.sha512(nBytes, gBytesPadded))

    val aBig = GENERATOR_5.modPow(a, PRIME_3072)
    val aRaw = aBig.toByteArrayUnsigned()
    val aPadded = padTo(aRaw, PRIME_3072_BYTES)
    val bBig = BigInteger(1, serverPublicB)
    require(bBig.mod(PRIME_3072) != BigInteger.ZERO) { "Invalid server SRP public key" }
    val bRaw = bBig.toByteArrayUnsigned()
    val bPadded = padTo(bRaw, PRIME_3072_BYTES)

    val u = BigInteger(1, HapCrypto.sha512(aPadded, bPadded))
    require(u != BigInteger.ZERO) { "Invalid SRP u value" }

    val identity = "Pair-Setup".toByteArray(StandardCharsets.UTF_8)
    val userPassHash = HapCrypto.sha512("Pair-Setup:$pin".toByteArray(StandardCharsets.UTF_8))
    val saltRaw = BigInteger(1, salt).toByteArrayUnsigned()
    val x = BigInteger(1, HapCrypto.sha512(saltRaw, userPassHash))

    val gx = GENERATOR_5.modPow(x, PRIME_3072)
    val base = bBig.subtract(k.multiply(gx)).mod(PRIME_3072)
    val exp = a.add(u.multiply(x))
    val s = base.modPow(exp, PRIME_3072)
    val sRaw = s.toByteArrayUnsigned()
    val kSession = HapCrypto.sha512(sRaw)

    val hN = HapCrypto.sha512(nRaw)
    val hG = HapCrypto.sha512(gRaw)
    val hNxorG = ByteArray(hN.size) { i -> (hN[i].toInt() xor hG[i].toInt()).toByte() }
    val hI = HapCrypto.sha512(identity)

    val m1 = HapCrypto.sha512(hNxorG, hI, saltRaw, aRaw, bRaw, kSession)
    val m2 = HapCrypto.sha512(aRaw, m1, kSession)

    srpSessionKey = kSession
    srpClientPublic = aRaw
    srpClientProof = m1
    srpServerProofExpected = m2
    return aRaw to m1
  }

  fun verifyServerProof(serverProof: ByteArray) {
    val expected = srpServerProofExpected ?: error("SRP proof not computed")
    require(MessageDigest.isEqual(expected, serverProof)) { "Invalid Apple TV SRP proof (wrong PIN?)" }
  }

  fun buildPairSetupM5(displayName: String, nameOpackBytes: ByteArray? = null): ByteArray {
    val kSession = srpSessionKey ?: error("SRP session key missing")
    val iosDeviceX = HapCrypto.hkdfSha512(
      salt = "Pair-Setup-Controller-Sign-Salt",
      info = "Pair-Setup-Controller-Sign-Info",
      sharedSecret = kSession,
    )
    val encryptKey = HapCrypto.hkdfSha512(
      salt = "Pair-Setup-Encrypt-Salt",
      info = "Pair-Setup-Encrypt-Info",
      sharedSecret = kSession,
    )
    pairSetupEncryptKey = encryptKey

    val deviceInfo = iosDeviceX + clientId + authPublicKey
    val signature = HapCrypto.ed25519Sign(authPrivateSeed, deviceInfo)

    val tlv = linkedMapOf(
      HapTlv8.IDENTIFIER to clientId,
      HapTlv8.PUBLIC_KEY to authPublicKey,
      HapTlv8.SIGNATURE to signature,
    )
    if (nameOpackBytes != null) {
      tlv[HapTlv8.NAME] = nameOpackBytes
    }
    return HapCrypto.chachaEncrypt(
      key = encryptKey,
      nonce = "PS-Msg05".toByteArray(StandardCharsets.UTF_8),
      plaintext = HapTlv8.write(tlv),
    )
  }

  fun completePairSetupM6(encryptedM6: ByteArray): HapCredentials {
    val encryptKey = pairSetupEncryptKey ?: error("Pair-Setup encrypt key missing")
    val plaintext = HapCrypto.chachaDecrypt(
      key = encryptKey,
      nonce = "PS-Msg06".toByteArray(StandardCharsets.UTF_8),
      ciphertext = encryptedM6,
    )
    val tlv = HapTlv8.read(plaintext)
    val serverId = tlv[HapTlv8.IDENTIFIER] ?: error("Missing server identifier in M6")
    val serverPub = tlv[HapTlv8.PUBLIC_KEY] ?: error("Missing server public key in M6")
    val signature = tlv[HapTlv8.SIGNATURE] ?: error("Missing server signature in M6")
    require(serverPub.size == 32) { "Invalid server LTPK length: ${serverPub.size}" }

    val kSession = srpSessionKey ?: error("SRP session key missing")
    val accessoryX = HapCrypto.hkdfSha512(
      salt = "Pair-Setup-Accessory-Sign-Salt",
      info = "Pair-Setup-Accessory-Sign-Info",
      sharedSecret = kSession,
    )
    val accessoryInfo = accessoryX + serverId + serverPub
    require(HapCrypto.ed25519Verify(serverPub, accessoryInfo, signature)) {
      "Invalid server Ed25519 signature in Pair-Setup M6"
    }

    return HapCredentials(
      serverLtpk = serverPub,
      clientLtsk = authPrivateSeed,
      serverId = serverId,
      clientId = clientId,
    )
  }

  fun buildPairVerifyM3(
    credentials: HapCredentials,
    serverSessionPubKey: ByteArray,
    encryptedM2: ByteArray,
  ): ByteArray {
    val shared = HapCrypto.x25519SharedSecret(verifyKeyPair.first, serverSessionPubKey)
    verifySharedSecret = shared
    val sessionKey = HapCrypto.hkdfSha512(
      salt = "Pair-Verify-Encrypt-Salt",
      info = "Pair-Verify-Encrypt-Info",
      sharedSecret = shared,
    )
    val decrypted = HapCrypto.chachaDecrypt(
      key = sessionKey,
      nonce = "PV-Msg02".toByteArray(StandardCharsets.UTF_8),
      ciphertext = encryptedM2,
    )
    val tlv = HapTlv8.read(decrypted)
    val serverId = tlv[HapTlv8.IDENTIFIER] ?: error("Missing server identifier in PV M2")
    val signature = tlv[HapTlv8.SIGNATURE] ?: error("Missing server signature in PV M2")
    require(serverId.contentEquals(credentials.serverId)) { "Server identity mismatch during Pair-Verify" }

    val expectedInfo = serverSessionPubKey + serverId + verifyKeyPair.second
    require(HapCrypto.ed25519Verify(credentials.serverLtpk, expectedInfo, signature)) {
      "Invalid server Ed25519 signature during Pair-Verify"
    }

    val clientInfo = verifyKeyPair.second + credentials.clientId + serverSessionPubKey
    val clientSig = HapCrypto.ed25519Sign(credentials.clientLtsk, clientInfo)
    val m3Tlv = HapTlv8.write(
      linkedMapOf(
        HapTlv8.IDENTIFIER to credentials.clientId,
        HapTlv8.SIGNATURE to clientSig,
      )
    )
    return HapCrypto.chachaEncrypt(
      key = sessionKey,
      nonce = "PV-Msg03".toByteArray(StandardCharsets.UTF_8),
      plaintext = m3Tlv,
    )
  }

  fun deriveTransportKeys(salt: String, outputInfo: String, inputInfo: String): Pair<ByteArray, ByteArray> {
    val shared = verifySharedSecret ?: error("Pair-Verify shared secret not derived")
    val outKey = HapCrypto.hkdfSha512(salt, outputInfo, shared)
    val inKey = HapCrypto.hkdfSha512(salt, inputInfo, shared)
    return outKey to inKey
  }

  companion object {
    private const val PRIME_3072_BYTES = 384
    private val GENERATOR_5 = BigInteger.valueOf(5)

    // RFC 5054 3072-bit Group 15 prime
    private val PRIME_3072 = BigInteger(
      "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E08" +
        "8A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B" +
        "302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9" +
        "A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE6" +
        "49286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8" +
        "FD24CF5F83655D23DCA3AD961C62F356208552BB9ED529077096966D" +
        "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C" +
        "180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
        "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D" +
        "04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7D" +
        "B3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D226" +
        "1AD2EE6BF12FFA06D98A0864D87602733EC86A64521F2B18177B200C" +
        "BBE117577A615D6C770988C0BAD946E208E24FA074E5AB3143DB5BFC" +
        "E0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
      16,
    )

    private fun BigInteger.toByteArrayUnsigned(): ByteArray {
      val raw = toByteArray()
      return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    }

    private fun padTo(bytes: ByteArray, size: Int): ByteArray {
      if (bytes.size == size) return bytes
      if (bytes.size > size) return bytes.copyOfRange(bytes.size - size, bytes.size)
      val out = ByteArray(size)
      System.arraycopy(bytes, 0, out, size - bytes.size, bytes.size)
      return out
    }
  }
}
