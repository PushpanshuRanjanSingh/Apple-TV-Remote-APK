package com.appletvremote.app.protocol.codec

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Minimal Protobuf wire-format encoder/decoder for Apple MRP (`ProtocolMessage`) payloads.
 */
object ProtoWire {

  sealed class FieldValue {
    data class Varint(val value: Long) : FieldValue()
    data class Fixed64(val value: Long) : FieldValue()
    data class Bytes(val value: ByteArray) : FieldValue()
    data class Fixed32(val value: Int) : FieldValue()
  }

  fun encodeVarint(out: ByteArrayOutputStream, value: Long) {
    var v = value
    while (true) {
      if ((v and 0x7FL.inv()) == 0L) {
        out.write(v.toInt())
        return
      }
      out.write(((v.toInt() and 0x7F) or 0x80))
      v = v ushr 7
    }
  }

  fun writeVarintField(out: ByteArrayOutputStream, fieldNumber: Int, value: Long) {
    encodeVarint(out, ((fieldNumber shl 3) or 0).toLong())
    encodeVarint(out, value)
  }

  fun writeBytesField(out: ByteArrayOutputStream, fieldNumber: Int, bytes: ByteArray) {
    encodeVarint(out, ((fieldNumber shl 3) or 2).toLong())
    encodeVarint(out, bytes.size.toLong())
    out.write(bytes)
  }

  fun writeStringField(out: ByteArrayOutputStream, fieldNumber: Int, text: String) {
    writeBytesField(out, fieldNumber, text.toByteArray(StandardCharsets.UTF_8))
  }

  fun writeFloatField(out: ByteArrayOutputStream, fieldNumber: Int, value: Float) {
    encodeVarint(out, ((fieldNumber shl 3) or 5).toLong())
    val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value)
    out.write(bb.array())
  }

  fun writeDoubleField(out: ByteArrayOutputStream, fieldNumber: Int, value: Double) {
    encodeVarint(out, ((fieldNumber shl 3) or 1).toLong())
    val bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value)
    out.write(bb.array())
  }

  fun decode(data: ByteArray): Map<Int, List<FieldValue>> {
    val result = linkedMapOf<Int, MutableList<FieldValue>>()
    var pos = 0
    while (pos < data.size) {
      val (tag, nextPos) = readVarint(data, pos)
      pos = nextPos
      val fieldNumber = (tag ushr 3).toInt()
      val wireType = (tag and 0x07).toInt()
      val value = when (wireType) {
        0 -> {
          val (v, p) = readVarint(data, pos)
          pos = p
          FieldValue.Varint(v)
        }
        1 -> {
          require(pos + 8 <= data.size) { "ProtoWire fixed64 truncated" }
          val v = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.LITTLE_ENDIAN).long
          pos += 8
          FieldValue.Fixed64(v)
        }
        2 -> {
          val (len, p) = readVarint(data, pos)
          pos = p
          require(len in 0L..(data.size - pos).toLong()) { "ProtoWire length-delimited out of bounds: $len" }
          val end = pos + len.toInt()
          val bytes = data.copyOfRange(pos, end)
          pos = end
          FieldValue.Bytes(bytes)
        }
        5 -> {
          require(pos + 4 <= data.size) { "ProtoWire fixed32 truncated" }
          val v = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int
          pos += 4
          FieldValue.Fixed32(v)
        }
        else -> break
      }
      result.getOrPut(fieldNumber) { mutableListOf() }.add(value)
    }
    return result
  }

  fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
    var result = 0L
    var shift = 0
    var pos = start
    while (pos < data.size) {
      require(shift < 70) { "ProtoWire varint too long" }
      val b = data[pos++].toInt() and 0xFF
      result = result or ((b.toLong() and 0x7FL) shl shift)
      if ((b and 0x80) == 0) break
      shift += 7
    }
    return result to pos
  }

  fun Map<Int, List<FieldValue>>.firstVarint(field: Int): Long? =
    (this[field]?.firstOrNull() as? FieldValue.Varint)?.value

  fun Map<Int, List<FieldValue>>.firstBytes(field: Int): ByteArray? =
    (this[field]?.firstOrNull() as? FieldValue.Bytes)?.value

  fun Map<Int, List<FieldValue>>.firstString(field: Int): String? =
    firstBytes(field)?.toString(StandardCharsets.UTF_8)

  fun Map<Int, List<FieldValue>>.firstFloat(field: Int): Float? {
    val raw = (this[field]?.firstOrNull() as? FieldValue.Fixed32)?.value ?: return null
    return java.lang.Float.intBitsToFloat(raw)
  }

  fun Map<Int, List<FieldValue>>.firstDouble(field: Int): Double? {
    val raw = (this[field]?.firstOrNull() as? FieldValue.Fixed64)?.value ?: return null
    return java.lang.Double.longBitsToDouble(raw)
  }
}
