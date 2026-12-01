package com.appletvremote.app.protocol.codec

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Pure-Kotlin implementation of Apple's OPACK2 binary serialization format
 * used by Companion Link (`_companion-link._tcp.`).
 */
object OpackCodec {

  private const val MAX_DEPTH = 64
  private const val MAX_OBJECT_LIST = 16_384

  fun pack(value: Any?): ByteArray {
    val objectList = mutableListOf<ByteArray>()
    return packInternal(value, objectList)
  }

  fun unpack(data: ByteArray): Any? {
    require(data.isNotEmpty()) { "Empty OPACK payload" }
    val objectList = mutableListOf<Any?>()
    return unpackInternal(data, 0, objectList, depth = 0).first
  }

  private fun packInternal(value: Any?, objectList: MutableList<ByteArray>): ByteArray {
    val encoded = when (value) {
      null -> byteArrayOf(0x04)
      is Boolean -> byteArrayOf(if (value) 0x01 else 0x02)
      is UUID -> {
        val bb = ByteBuffer.allocate(17).order(ByteOrder.BIG_ENDIAN)
        bb.put(0x05)
        bb.putLong(value.mostSignificantBits)
        bb.putLong(value.leastSignificantBits)
        bb.array()
      }
      is Int -> packInt(value.toLong())
      is Long -> packInt(value)
      is Double -> {
        val bb = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x36)
        bb.putDouble(value)
        bb.array()
      }
      is Float -> {
        val bb = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x36)
        bb.putDouble(value.toDouble())
        bb.array()
      }
      is String -> {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        when {
          bytes.size <= 0x20 -> byteArrayOf((0x40 + bytes.size).toByte()) + bytes
          bytes.size <= 0xFF -> byteArrayOf(0x61, bytes.size.toByte()) + bytes
          bytes.size <= 0xFFFF -> byteArrayOf(0x62) + leBytes(bytes.size.toLong(), 2) + bytes
          else -> byteArrayOf(0x63) + leBytes(bytes.size.toLong(), 3) + bytes
        }
      }
      is ByteArray -> {
        when {
          value.size <= 0x20 -> byteArrayOf((0x70 + value.size).toByte()) + value
          value.size <= 0xFF -> byteArrayOf(0x91.toByte(), value.size.toByte()) + value
          value.size <= 0xFFFF -> byteArrayOf(0x92.toByte()) + leBytes(value.size.toLong(), 2) + value
          else -> byteArrayOf(0x93.toByte()) + leBytes(value.size.toLong(), 4) + value
        }
      }
      is List<*> -> {
        val out = ByteArrayOutputStream()
        out.write(0xD0 + minOf(value.size, 0x0F))
        for (item in value) {
          out.write(packInternal(item, objectList))
        }
        if (value.size >= 0x0F) out.write(0x03)
        out.toByteArray()
      }
      is Map<*, *> -> {
        val out = ByteArrayOutputStream()
        out.write(0xE0 + minOf(value.size, 0x0F))
        for ((k, v) in value) {
          out.write(packInternal(k, objectList))
          out.write(packInternal(v, objectList))
        }
        if (value.size >= 0x0F) out.write(0x03)
        out.toByteArray()
      }
      else -> error("Unsupported OPACK type: ${value::class.java}")
    }

    val existingIdx = objectList.indexOfFirst { it.contentEquals(encoded) }
    if (existingIdx >= 0) {
      return when {
        existingIdx < 0x21 -> byteArrayOf((0xA0 + existingIdx).toByte())
        existingIdx <= 0xFF -> byteArrayOf(0xC1.toByte(), existingIdx.toByte())
        existingIdx <= 0xFFFF -> byteArrayOf(0xC2.toByte()) + leBytes(existingIdx.toLong(), 2)
        else -> byteArrayOf(0xC3.toByte()) + leBytes(existingIdx.toLong(), 4)
      }
    } else if (encoded.size > 1) {
      objectList.add(encoded)
    }
    return encoded
  }

  private fun packInt(v: Long): ByteArray {
    return when {
      v in 0L..0x27L -> byteArrayOf((v + 8).toByte())
      v in 0L..0xFFL -> byteArrayOf(0x30, v.toByte())
      v in 0L..0xFFFFL -> byteArrayOf(0x31) + leBytes(v, 2)
      v in 0L..0xFFFFFFFFL -> byteArrayOf(0x32) + leBytes(v, 4)
      else -> byteArrayOf(0x33) + leBytes(v, 8)
    }
  }

  private fun leBytes(v: Long, count: Int): ByteArray {
    return ByteArray(count) { i -> ((v ushr (8 * i)) and 0xFFL).toByte() }
  }

  private fun readLeInt(data: ByteArray, pos: Int, count: Int): Long {
    require(count in 1..8 && pos >= 0 && pos + count <= data.size) {
      "OPACK integer read out of bounds (pos=$pos, count=$count, size=${data.size})"
    }
    var res = 0L
    for (i in 0 until count) {
      res = res or ((data[pos + i].toLong() and 0xFFL) shl (8 * i))
    }
    return res
  }

  private fun unpackInternal(
    data: ByteArray,
    startPos: Int,
    objectList: MutableList<Any?>,
    depth: Int,
  ): Pair<Any?, Int> {
    require(depth < MAX_DEPTH) { "OPACK nesting depth exceeded $MAX_DEPTH" }
    require(startPos in data.indices) { "OPACK unexpected end of input at $startPos" }
    val b = data[startPos].toInt() and 0xFF
    var pos = startPos + 1
    var addToList = true
    val value: Any? = when {
      b == 0x01 -> {
        addToList = false
        true
      }
      b == 0x02 -> {
        addToList = false
        false
      }
      b == 0x04 -> {
        addToList = false
        null
      }
      b == 0x05 -> {
        require(pos + 16 <= data.size) { "OPACK UUID truncated" }
        val bb = ByteBuffer.wrap(data, pos, 16).order(ByteOrder.BIG_ENDIAN)
        val msb = bb.long
        val lsb = bb.long
        pos += 16
        UUID(msb, lsb)
      }
      b == 0x06 -> {
        val v = readLeInt(data, pos, 8)
        pos += 8
        v
      }
      b in 0x08..0x2F -> b - 8
      b == 0x30 -> {
        val v = readLeInt(data, pos, 1).toInt()
        pos += 1
        v
      }
      b == 0x31 -> {
        val v = readLeInt(data, pos, 2).toInt()
        pos += 2
        v
      }
      b == 0x32 -> {
        val v = readLeInt(data, pos, 4)
        pos += 4
        if (v <= Int.MAX_VALUE) v.toInt() else v
      }
      b == 0x33 -> {
        val v = readLeInt(data, pos, 8)
        pos += 8
        v
      }
      b == 0x35 -> {
        require(pos + 4 <= data.size) { "OPACK float32 truncated" }
        val v = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.LITTLE_ENDIAN).float.toDouble()
        pos += 4
        v
      }
      b == 0x36 -> {
        require(pos + 8 <= data.size) { "OPACK float64 truncated" }
        val v = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.LITTLE_ENDIAN).double
        pos += 8
        v
      }
      b in 0x40..0x60 -> {
        val len = b - 0x40
        require(len <= data.size - pos) { "OPACK short string truncated" }
        val s = String(data, pos, len, StandardCharsets.UTF_8)
        pos += len
        s
      }
      b in 0x61..0x64 -> {
        val lenBytes = b - 0x60
        val rawLen = readLeInt(data, pos, lenBytes)
        pos += lenBytes
        require(rawLen in 0L..(data.size - pos).toLong()) { "OPACK string length out of bounds: $rawLen" }
        val len = rawLen.toInt()
        val s = String(data, pos, len, StandardCharsets.UTF_8)
        pos += len
        s
      }
      b in 0x70..0x90 -> {
        val len = b - 0x70
        require(len <= data.size - pos) { "OPACK short bytes truncated" }
        val bytes = data.copyOfRange(pos, pos + len)
        pos += len
        bytes
      }
      b in 0x91..0x94 -> {
        val lenBytes = 1 shl ((b and 0x0F) - 1)
        val rawLen = readLeInt(data, pos, lenBytes)
        pos += lenBytes
        require(rawLen in 0L..(data.size - pos).toLong()) { "OPACK bytes length out of bounds: $rawLen" }
        val len = rawLen.toInt()
        val bytes = data.copyOfRange(pos, pos + len)
        pos += len
        bytes
      }
      b in 0xA0..0xC0 -> {
        addToList = false
        val idx = b - 0xA0
        require(idx in objectList.indices) { "OPACK object ref out of bounds: $idx" }
        objectList[idx]
      }
      b in 0xC1..0xC4 -> {
        addToList = false
        val lenBytes = b - 0xC0
        val rawIdx = readLeInt(data, pos, lenBytes)
        pos += lenBytes
        require(rawIdx in 0L until objectList.size.toLong()) { "OPACK object ref out of bounds: $rawIdx" }
        objectList[rawIdx.toInt()]
      }
      b in 0xD0..0xDF -> {
        addToList = false
        val count = b - 0xD0
        val list = mutableListOf<Any?>()
        if (count == 0x0F) {
          while (pos < data.size && (data[pos].toInt() and 0xFF) != 0x03) {
            val (item, nextPos) = unpackInternal(data, pos, objectList, depth + 1)
            list.add(item)
            pos = nextPos
          }
          require(pos < data.size && (data[pos].toInt() and 0xFF) == 0x03) { "OPACK unterminated array" }
          pos++
        } else {
          repeat(count) {
            val (item, nextPos) = unpackInternal(data, pos, objectList, depth + 1)
            list.add(item)
            pos = nextPos
          }
        }
        list
      }
      b in 0xE0..0xEF -> {
        addToList = false
        val count = b - 0xE0
        val map = linkedMapOf<Any?, Any?>()
        if (count == 0x0F) {
          while (pos < data.size && (data[pos].toInt() and 0xFF) != 0x03) {
            val (k, kNext) = unpackInternal(data, pos, objectList, depth + 1)
            val (v, vNext) = unpackInternal(data, kNext, objectList, depth + 1)
            map[k] = v
            pos = vNext
          }
          require(pos < data.size && (data[pos].toInt() and 0xFF) == 0x03) { "OPACK unterminated dict" }
          pos++
        } else {
          repeat(count) {
            val (k, kNext) = unpackInternal(data, pos, objectList, depth + 1)
            val (v, vNext) = unpackInternal(data, kNext, objectList, depth + 1)
            map[k] = v
            pos = vNext
          }
        }
        map
      }
      else -> error("Unknown OPACK tag 0x${b.toString(16)} at offset $startPos")
    }

    if (addToList && pos - startPos > 1 && objectList.size < MAX_OBJECT_LIST && !containsValue(objectList, value)) {
      objectList.add(value)
    }
    return value to pos
  }

  private fun containsValue(list: List<Any?>, value: Any?): Boolean {
    return if (value is ByteArray) {
      list.any { it is ByteArray && it.contentEquals(value) }
    } else {
      list.any { it == value }
    }
  }
}
