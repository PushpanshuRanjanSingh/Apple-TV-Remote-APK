package com.appletvremote.app.protocol

import com.appletvremote.app.protocol.codec.BinaryPlist
import com.appletvremote.app.protocol.codec.OpackCodec
import com.appletvremote.app.protocol.codec.ProtoWire
import com.appletvremote.app.protocol.codec.ProtoWire.firstBytes
import com.appletvremote.app.protocol.codec.ProtoWire.firstFloat
import com.appletvremote.app.protocol.codec.ProtoWire.firstString
import com.appletvremote.app.protocol.codec.ProtoWire.firstVarint
import com.appletvremote.app.protocol.hap.HapAuthSession
import com.appletvremote.app.protocol.hap.HapCrypto
import com.appletvremote.app.protocol.hap.HapSessionCipher
import com.appletvremote.app.protocol.hap.HapTlv8
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class ProtocolCodecTest {

  @Test
  fun opackRoundTripHandlesPrimitivesListsAndMaps() {
    val payload = linkedMapOf<String, Any?>(
      "_i" to "_systemInfo",
      "_t" to 2,
      "_x" to 12345,
      "_c" to linkedMapOf(
        "name" to "Android Remote",
        "flag" to true,
        "items" to listOf("a", "b", "a"),
        "raw" to byteArrayOf(1, 2, 3, 4),
      ),
    )
    val packed = OpackCodec.pack(payload)
    val unpacked = OpackCodec.unpack(packed) as Map<*, *>
    assertEquals("_systemInfo", unpacked["_i"])
    assertEquals(2, unpacked["_t"])
    assertEquals(12345, unpacked["_x"])
    val content = unpacked["_c"] as Map<*, *>
    assertEquals("Android Remote", content["name"])
    assertEquals(true, content["flag"])
    assertEquals(listOf("a", "b", "a"), content["items"])
    assertArrayEquals(byteArrayOf(1, 2, 3, 4), content["raw"] as ByteArray)
  }

  @Test
  fun tlv8RoundTripHandlesChunkedValuesOver255Bytes() {
    val bigBytes = ByteArray(400) { (it and 0xFF).toByte() }
    val encoded = HapTlv8.write(
      linkedMapOf(
        HapTlv8.SEQ_NO to byteArrayOf(0x03),
        HapTlv8.PUBLIC_KEY to bigBytes,
      )
    )
    val decoded = HapTlv8.read(encoded)
    assertArrayEquals(byteArrayOf(0x03), decoded[HapTlv8.SEQ_NO])
    assertArrayEquals(bigBytes, decoded[HapTlv8.PUBLIC_KEY])
  }

  @Test
  fun chachaSessionCipherAndEd25519Verify() {
    val key = HapCrypto.randomBytes(32)
    val sender = HapSessionCipher(outKey = key, inKey = key)
    val receiver = HapSessionCipher(outKey = key, inKey = key)
    val aad = byteArrayOf(8, 0, 0, 32)
    val msg = "hello-apple-tv".toByteArray(StandardCharsets.UTF_8)

    val encrypted = sender.encrypt(msg, aad)
    val decrypted = receiver.decrypt(encrypted, aad)
    assertArrayEquals(msg, decrypted)

    val seed = HapCrypto.generateEd25519Seed()
    val pub = HapCrypto.ed25519PublicKey(seed)
    val sig = HapCrypto.ed25519Sign(seed, msg)
    assertTrue(HapCrypto.ed25519Verify(pub, msg, sig))
  }

  @Test
  fun binaryPlistAndRtiPayloadRoundTrip() {
    val uuid = ByteArray(16) { it.toByte() }
    val rti = BinaryPlist.buildRtiInputTextPayload(uuid, "Severance")
    val decoded = BinaryPlist.decode(rti) as? Map<*, *>
    assertNotNull(decoded)
    assertEquals("RTIKeyedArchiver", decoded!!["\$archiver"])
  }

  @Test
  fun protoWireRoundTrip() {
    val raw = ByteArrayOutputStream().apply {
      ProtoWire.writeVarintField(this, 1, 52L)
      ProtoWire.writeStringField(this, 2, "uuid-123")
      ProtoWire.writeFloatField(this, 3, 0.75f)
      ProtoWire.writeBytesField(this, 4, byteArrayOf(9, 8, 7))
    }.toByteArray()
    val fields = ProtoWire.decode(raw)
    assertEquals(52L, fields.firstVarint(1))
    assertEquals("uuid-123", fields.firstString(2))
    assertEquals(0.75f, fields.firstFloat(3)!!, 0.0001f)
    assertArrayEquals(byteArrayOf(9, 8, 7), fields.firstBytes(4))
  }

  @Test
  fun srp6aMatchesPyatvSrptoolsVector() {
    val seed = ByteArray(32) { 0x01 }
    val salt = "11223344556677889900aabbccddeeff".hexBytes()
    val serverB = ByteArray(384) { 0x02 }
    val session = HapAuthSession(authPrivateSeed = seed)
    val (pubA, m1) = session.computeSrpProof("1234", serverB, salt, ephemeralSeedOverride = seed)
    val expectedM1 = (
      "6fb60b90a652f47c84fc44a47f71735e3581d298783d98710a2c4e2d2a831032" +
        "0525d10caa0f89de10d7a0e85c4c54e37d6b566a97b0eb0df8831b04eb0660bd"
      ).hexBytes()
    val expectedM2 = (
      "2ad3bae695395c2c98b616bdee35a70394e6477c9f3f09fb8af2f97be2c55796" +
        "bdc5166134efa0fdcf33032c3d5441aa9b12dfae95ebf12bd73fc90a7af22259"
      ).hexBytes()
    assertEquals(384, pubA.size)
    assertArrayEquals(expectedM1, m1)
    session.verifyServerProof(expectedM2)
  }

  private fun String.hexBytes(): ByteArray = ByteArray(length / 2) { i ->
    substring(i * 2, i * 2 + 2).toInt(16).toByte()
  }
}
