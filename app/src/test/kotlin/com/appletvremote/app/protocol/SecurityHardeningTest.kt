package com.appletvremote.app.protocol

import com.appletvremote.app.discovery.AppleTvDiscoveryManager
import com.appletvremote.app.protocol.codec.BinaryPlist
import com.appletvremote.app.protocol.codec.OpackCodec
import com.appletvremote.app.protocol.codec.ProtoWire
import com.appletvremote.app.protocol.hap.HapCrypto
import com.appletvremote.app.protocol.hap.HapTlv8
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SecurityHardeningTest {

  @Test
  fun opackRejectsOversizedLengthAndDeepNesting() {
    // 0x93 followed by 0x7FFFFFFF little-endian length
    val oomBytes = byteArrayOf(0x93.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F)
    assertThrows(IllegalArgumentException::class.java) {
      OpackCodec.unpack(oomBytes)
    }

    // 100 nested 1-element arrays (0xD1)
    val deepNest = ByteArray(100) { 0xD1.toByte() } + byteArrayOf(0x08)
    assertThrows(IllegalArgumentException::class.java) {
      OpackCodec.unpack(deepNest)
    }
  }

  @Test
  fun binaryPlistRejectsTrailerOomAndCyclicRefs() {
    // Crafted 40-byte bplist with numObjects = 0x3FFFFFFF
    val buf = ByteBuffer.allocate(40).order(ByteOrder.BIG_ENDIAN)
    buf.put("bplist00".toByteArray(Charsets.US_ASCII))
    buf.position(8 + 6)
    buf.put(1.toByte()) // offsetIntSize
    buf.put(1.toByte()) // refSize
    buf.putLong(0x3FFFFFFFL) // numObjects
    buf.putLong(0L) // topObject
    buf.putLong(8L) // offsetTableOffset
    assertThrows(IllegalArgumentException::class.java) {
      BinaryPlist.decode(buf.array())
    }

    // Crafted self-referential 1-element array: object 0 -> [ref 0]
    val cyclic = ByteBuffer.allocate(8 + 2 + 1 + 32).order(ByteOrder.BIG_ENDIAN)
    cyclic.put("bplist00".toByteArray(Charsets.US_ASCII))
    cyclic.put(0xA1.toByte()) // array of 1 element
    cyclic.put(0x00.toByte()) // ref 0 (cycle!)
    cyclic.put(8.toByte()) // offset[0] = 8
    cyclic.put(ByteArray(6))
    cyclic.put(1.toByte()) // offsetIntSize
    cyclic.put(1.toByte()) // refSize
    cyclic.putLong(1L) // numObjects
    cyclic.putLong(0L) // topObject
    cyclic.putLong(10L) // offsetTableOffset
    assertThrows(IllegalArgumentException::class.java) {
      BinaryPlist.decode(cyclic.array())
    }
  }

  @Test
  fun protoWireRejectsOverlongVarintAndOutOfBoundsBytes() {
    val overlongVarint = ByteArray(12) { 0x80.toByte() }
    overlongVarint[0] = 0x08
    assertThrows(IllegalArgumentException::class.java) {
      ProtoWire.decode(overlongVarint)
    }

    val oobBytes = byteArrayOf(0x12, 0x7F, 0x01, 0x02)
    assertThrows(IllegalArgumentException::class.java) {
      ProtoWire.decode(oobBytes)
    }
  }

  @Test
  fun tlv8RejectsTruncatedItem() {
    val truncated = byteArrayOf(0x01, 0x10, 0x41, 0x42)
    assertThrows(IllegalArgumentException::class.java) {
      HapTlv8.read(truncated)
    }
  }

  @Test
  fun cryptoRejectsAllZeroX25519KeyAndInvalidEd25519Key() {
    val (priv, _) = HapCrypto.generateX25519KeyPair()
    val allZero = ByteArray(32)
    assertThrows(RuntimeException::class.java) {
      HapCrypto.x25519SharedSecret(priv, allZero)
    }
    assertFalse(HapCrypto.ed25519Verify(ByteArray(16), ByteArray(8), ByteArray(64)))
    assertFalse(HapCrypto.ed25519Verify(ByteArray(32), ByteArray(8), ByteArray(10)))
  }

  @Test
  fun discoveryRejectsCrlfInjectionInManualHost() {
    assertTrue(AppleTvDiscoveryManager.isValidHostLiteral("192.168.1.6"))
    assertTrue(AppleTvDiscoveryManager.isValidHostLiteral("apple-tv.local"))
    assertFalse(AppleTvDiscoveryManager.isValidHostLiteral("192.168.1.6\r\nX-Injected: true"))
    assertFalse(AppleTvDiscoveryManager.isValidHostLiteral("user@192.168.1.6"))
    assertFalse(AppleTvDiscoveryManager.isValidHostLiteral("192.168.1.6/info"))
    assertFalse(AppleTvDiscoveryManager.isValidHostLiteral(""))
  }
}
