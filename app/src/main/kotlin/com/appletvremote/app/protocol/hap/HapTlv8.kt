package com.appletvremote.app.protocol.hap

import java.io.ByteArrayOutputStream

object HapTlv8 {
  const val METHOD = 0x00
  const val IDENTIFIER = 0x01
  const val SALT = 0x02
  const val PUBLIC_KEY = 0x03
  const val PROOF = 0x04
  const val ENCRYPTED_DATA = 0x05
  const val SEQ_NO = 0x06
  const val ERROR = 0x07
  const val BACK_OFF = 0x08
  const val CERTIFICATE = 0x09
  const val SIGNATURE = 0x0A
  const val PERMISSIONS = 0x0B
  const val FRAGMENT_DATA = 0x0C
  const val FRAGMENT_LAST = 0x0D
  const val NAME = 0x11
  const val FLAGS = 0x13

  fun read(data: ByteArray): Map<Int, ByteArray> {
    val result = linkedMapOf<Int, ByteArray>()
    var pos = 0
    while (pos < data.size) {
      require(pos + 2 <= data.size) { "Truncated TLV8 header at offset $pos" }
      val tag = data[pos].toInt() and 0xFF
      val length = data[pos + 1].toInt() and 0xFF
      require(pos + 2 + length <= data.size) { "Truncated TLV8 value for tag $tag at offset $pos" }
      val end = pos + 2 + length
      val value = data.copyOfRange(pos + 2, end)
      val existing = result[tag]
      result[tag] = if (existing != null) existing + value else value
      pos = end
    }
    return result
  }

  fun write(items: Map<Int, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    for ((tag, value) in items) {
      if (value.isEmpty()) {
        out.write(tag and 0xFF)
        out.write(0)
        continue
      }
      var pos = 0
      while (pos < value.size) {
        val chunkLen = minOf(255, value.size - pos)
        out.write(tag and 0xFF)
        out.write(chunkLen)
        out.write(value, pos, chunkLen)
        pos += chunkLen
      }
    }
    return out.toByteArray()
  }

  fun errorDescription(tlv: Map<Int, ByteArray>): String {
    val errBytes = tlv[ERROR] ?: return "Unknown HAP error"
    val code = errBytes.firstOrNull()?.toInt()?.and(0xFF) ?: 0
    return when (code) {
      0x01 -> "Unknown error"
      0x02 -> "Invalid PIN or authentication failed"
      0x03 -> "Too many attempts; back off and retry"
      0x04 -> "Max peers reached"
      0x05 -> "Max tries reached"
      0x06 -> "Pairing unavailable"
      0x07 -> "Device busy"
      else -> "HAP error code $code"
    }
  }
}
