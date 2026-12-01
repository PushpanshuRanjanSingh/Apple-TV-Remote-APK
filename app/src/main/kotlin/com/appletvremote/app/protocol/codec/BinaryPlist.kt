package com.appletvremote.app.protocol.codec

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin Apple Binary Plist (`bplist00`) reader/writer and RTI NSKeyedArchiver helpers.
 */
object BinaryPlist {

  private const val MAX_BPLIST_OBJECTS = 65_536
  private const val MAX_BPLIST_DEPTH = 64

  data class Uid(val value: Int)

  fun encode(root: Any?): ByteArray {
    val objects = mutableListOf<Any?>()
    val indexMap = IdentityHashMapWrapper()
    collectObjects(root, objects, indexMap)

    val refSize = when {
      objects.size <= 0xFF -> 1
      objects.size <= 0xFFFF -> 2
      else -> 4
    }

    val out = ByteArrayOutputStream()
    out.write("bplist00".toByteArray(StandardCharsets.US_ASCII))
    val offsets = LongArray(objects.size)

    for (i in objects.indices) {
      offsets[i] = out.size().toLong()
      writeObject(out, objects[i], indexMap, refSize)
    }

    val offsetTableOffset = out.size().toLong()
    val maxOffset = offsets.maxOrNull() ?: 0L
    val offsetIntSize = when {
      maxOffset <= 0xFFL -> 1
      maxOffset <= 0xFFFFL -> 2
      maxOffset <= 0xFFFFFFFFL -> 4
      else -> 8
    }

    for (off in offsets) {
      writeBigEndian(out, off, offsetIntSize)
    }

    // 32-byte trailer: 6 unused, offsetIntSize, refSize, numObjects(8), topObject(8), offsetTableOffset(8)
    val trailer = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
    trailer.put(ByteArray(6))
    trailer.put(offsetIntSize.toByte())
    trailer.put(refSize.toByte())
    trailer.putLong(objects.size.toLong())
    trailer.putLong(0L)
    trailer.putLong(offsetTableOffset)
    out.write(trailer.array())
    return out.toByteArray()
  }

  fun decode(data: ByteArray): Any? {
    require(data.size >= 40) { "Binary plist too short (${data.size} bytes)" }
    val magic = String(data, 0, 8, StandardCharsets.US_ASCII)
    require(magic.startsWith("bplist")) { "Invalid binary plist header: $magic" }

    val trailer = ByteBuffer.wrap(data, data.size - 32, 32).slice().order(ByteOrder.BIG_ENDIAN)
    trailer.position(6)
    val offsetIntSize = trailer.get().toInt() and 0xFF
    val refSize = trailer.get().toInt() and 0xFF
    val numObjectsLong = trailer.long
    val topObjectLong = trailer.long
    val offsetTableOffsetLong = trailer.long

    require(offsetIntSize in listOf(1, 2, 4, 8)) { "Invalid bplist offsetIntSize: $offsetIntSize" }
    require(refSize in listOf(1, 2, 4)) { "Invalid bplist refSize: $refSize" }
    require(numObjectsLong in 1L..MAX_BPLIST_OBJECTS.toLong()) { "Invalid bplist numObjects: $numObjectsLong" }
    val numObjects = numObjectsLong.toInt()
    require(topObjectLong in 0L until numObjectsLong) { "Invalid bplist topObject: $topObjectLong" }
    val topObject = topObjectLong.toInt()
    val trailerStart = (data.size - 32).toLong()
    val offsetTableBytes = numObjectsLong * offsetIntSize.toLong()
    require(offsetTableOffsetLong in 8L..trailerStart && offsetTableOffsetLong + offsetTableBytes <= trailerStart) {
      "Invalid bplist offsetTableOffset: $offsetTableOffsetLong"
    }
    val offsetTableOffset = offsetTableOffsetLong.toInt()

    val offsets = IntArray(numObjects) { i ->
      val off = readBigEndian(data, offsetTableOffset + i * offsetIntSize, offsetIntSize)
      require(off in 8L until offsetTableOffsetLong) { "Invalid bplist object offset: $off" }
      off.toInt()
    }
    return readObject(data, offsets, topObject, refSize, depth = 0, visiting = mutableSetOf())
  }

  fun buildRtiInputTextPayload(sessionUuid: ByteArray, text: String): ByteArray {
    val root = linkedMapOf<String, Any?>(
      "\$version" to 100000L,
      "\$archiver" to "RTIKeyedArchiver",
      "\$top" to linkedMapOf("textOperations" to Uid(1)),
      "\$objects" to listOf(
        "\$null",
        linkedMapOf(
          "keyboardOutput" to Uid(2),
          "\$class" to Uid(7),
          "targetSessionUUID" to Uid(5),
        ),
        linkedMapOf(
          "insertionText" to Uid(3),
          "\$class" to Uid(4),
        ),
        text,
        linkedMapOf(
          "\$classname" to "TIKeyboardOutput",
          "\$classes" to listOf("TIKeyboardOutput", "NSObject"),
        ),
        linkedMapOf(
          "NS.uuidbytes" to sessionUuid,
          "\$class" to Uid(6),
        ),
        linkedMapOf(
          "\$classname" to "NSUUID",
          "\$classes" to listOf("NSUUID", "NSObject"),
        ),
        linkedMapOf(
          "\$classname" to "RTITextOperations",
          "\$classes" to listOf("RTITextOperations", "NSObject"),
        ),
      ),
    )
    return encode(root)
  }

  fun buildRtiClearTextPayload(sessionUuid: ByteArray): ByteArray {
    val root = linkedMapOf<String, Any?>(
      "\$version" to 100000L,
      "\$archiver" to "RTIKeyedArchiver",
      "\$top" to linkedMapOf("textOperations" to Uid(1)),
      "\$objects" to listOf(
        "\$null",
        linkedMapOf(
          "\$class" to Uid(7),
          "targetSessionUUID" to Uid(5),
          "keyboardOutput" to Uid(2),
          "textToAssert" to Uid(4),
        ),
        linkedMapOf("\$class" to Uid(3)),
        linkedMapOf(
          "\$classname" to "TIKeyboardOutput",
          "\$classes" to listOf("TIKeyboardOutput", "NSObject"),
        ),
        "",
        linkedMapOf(
          "NS.uuidbytes" to sessionUuid,
          "\$class" to Uid(6),
        ),
        linkedMapOf(
          "\$classname" to "NSUUID",
          "\$classes" to listOf("NSUUID", "NSObject"),
        ),
        linkedMapOf(
          "\$classname" to "RTITextOperations",
          "\$classes" to listOf("RTITextOperations", "NSObject"),
        ),
      ),
    )
    return encode(root)
  }

  fun extractRtiSessionUuid(tiData: ByteArray): ByteArray? {
    val root = decode(tiData) as? Map<*, *> ?: return null
    val objects = root["\$objects"] as? List<*> ?: return null
    val top = root["\$top"] as? Map<*, *> ?: return null
    val sessionRef = top["sessionUUID"] ?: top["root"] ?: return findUuidBytes(objects)
    val idx = (sessionRef as? Uid)?.value ?: return findUuidBytes(objects)
    val obj = objects.getOrNull(idx) as? Map<*, *> ?: return findUuidBytes(objects)
    val uuidRef = obj["sessionUUID"]
    if (uuidRef is Uid) {
      val uuidObj = objects.getOrNull(uuidRef.value) as? Map<*, *>
      (uuidObj?.get("NS.uuidbytes") as? ByteArray)?.let { return it }
    }
    return (obj["NS.uuidbytes"] as? ByteArray) ?: findUuidBytes(objects)
  }

  private fun findUuidBytes(objects: List<*>): ByteArray? {
    for (o in objects) {
      if (o is Map<*, *>) {
        val bytes = o["NS.uuidbytes"] as? ByteArray
        if (bytes != null && bytes.size == 16) return bytes
      }
    }
    return null
  }

  private class IdentityHashMapWrapper {
    private val map = java.util.IdentityHashMap<Any, Int>()
    private var nullIdx: Int? = null

    fun get(obj: Any?): Int? = if (obj == null) nullIdx else map[obj]
    fun put(obj: Any?, idx: Int) {
      if (obj == null) nullIdx = idx else map[obj] = idx
    }
  }

  private fun collectObjects(
    obj: Any?,
    objects: MutableList<Any?>,
    indexMap: IdentityHashMapWrapper,
  ) {
    if (indexMap.get(obj) != null) return
    val idx = objects.size
    indexMap.put(obj, idx)
    objects.add(obj)
    when (obj) {
      is List<*> -> obj.forEach { collectObjects(it, objects, indexMap) }
      is Map<*, *> -> {
        obj.keys.forEach { collectObjects(it, objects, indexMap) }
        obj.values.forEach { collectObjects(it, objects, indexMap) }
      }
    }
  }

  private fun writeObject(
    out: ByteArrayOutputStream,
    obj: Any?,
    indexMap: IdentityHashMapWrapper,
    refSize: Int,
  ) {
    when (obj) {
      null -> out.write(0x00)
      is Boolean -> out.write(if (obj) 0x09 else 0x08)
      is Int -> writeInt(out, obj.toLong())
      is Long -> writeInt(out, obj)
      is Double -> {
        out.write(0x23)
        val bb = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putDouble(obj)
        out.write(bb.array())
      }
      is Float -> {
        out.write(0x22)
        val bb = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(obj)
        out.write(bb.array())
      }
      is Uid -> {
        out.write(0x80)
        out.write(obj.value and 0xFF)
      }
      is ByteArray -> {
        writeMarkerAndCount(out, 0x40, obj.size)
        out.write(obj)
      }
      is String -> {
        val isAscii = obj.all { it.code in 0..127 }
        if (isAscii) {
          val bytes = obj.toByteArray(StandardCharsets.US_ASCII)
          writeMarkerAndCount(out, 0x50, bytes.size)
          out.write(bytes)
        } else {
          val bytes = obj.toByteArray(StandardCharsets.UTF_16BE)
          writeMarkerAndCount(out, 0x60, obj.length)
          out.write(bytes)
        }
      }
      is List<*> -> {
        writeMarkerAndCount(out, 0xA0, obj.size)
        for (item in obj) {
          writeBigEndian(out, indexMap.get(item)!!.toLong(), refSize)
        }
      }
      is Map<*, *> -> {
        writeMarkerAndCount(out, 0xD0, obj.size)
        for (k in obj.keys) {
          writeBigEndian(out, indexMap.get(k)!!.toLong(), refSize)
        }
        for (v in obj.values) {
          writeBigEndian(out, indexMap.get(v)!!.toLong(), refSize)
        }
      }
      else -> error("Unsupported bplist type: ${obj::class.java}")
    }
  }

  private fun writeInt(out: ByteArrayOutputStream, value: Long) {
    when {
      value in 0..0xFF -> {
        out.write(0x10)
        out.write(value.toInt() and 0xFF)
      }
      value in 0..0xFFFF -> {
        out.write(0x11)
        writeBigEndian(out, value, 2)
      }
      value in 0..0xFFFFFFFFL -> {
        out.write(0x12)
        writeBigEndian(out, value, 4)
      }
      else -> {
        out.write(0x13)
        writeBigEndian(out, value, 8)
      }
    }
  }

  private fun writeMarkerAndCount(out: ByteArrayOutputStream, baseMarker: Int, count: Int) {
    if (count < 15) {
      out.write(baseMarker or count)
    } else {
      out.write(baseMarker or 0x0F)
      writeInt(out, count.toLong())
    }
  }

  private fun writeBigEndian(out: ByteArrayOutputStream, value: Long, byteCount: Int) {
    for (i in byteCount - 1 downTo 0) {
      out.write(((value ushr (i * 8)) and 0xFFL).toInt())
    }
  }

  private fun readBigEndian(data: ByteArray, offset: Int, byteCount: Int): Long {
    var result = 0L
    for (i in 0 until byteCount) {
      result = (result shl 8) or (data[offset + i].toLong() and 0xFFL)
    }
    return result
  }

  private fun readObject(
    data: ByteArray,
    offsets: IntArray,
    objIdx: Int,
    refSize: Int,
    depth: Int,
    visiting: MutableSet<Int>,
  ): Any? {
    require(depth < MAX_BPLIST_DEPTH) { "bplist nesting depth exceeded $MAX_BPLIST_DEPTH" }
    require(objIdx in offsets.indices) { "bplist object ref out of bounds: $objIdx" }
    require(visiting.add(objIdx)) { "bplist cyclic reference at object $objIdx" }
    try {
      val offset = offsets[objIdx]
      val marker = data[offset].toInt() and 0xFF
      val kind = marker and 0xF0
      val info = marker and 0x0F

      return when (kind) {
        0x00 -> when (info) {
          0x00 -> null
          0x08 -> false
          0x09 -> true
          else -> null
        }
        0x10 -> {
          require(info in 0..3) { "Invalid bplist int size info: $info" }
          val count = 1 shl info
          require(offset + 1 + count <= data.size) { "bplist int truncated" }
          readBigEndian(data, offset + 1, count)
        }
        0x20 -> {
          require(info == 2 || info == 3) { "Invalid bplist real size info: $info" }
          val count = 1 shl info
          require(offset + 1 + count <= data.size) { "bplist real truncated" }
          if (count == 4) {
            ByteBuffer.wrap(data, offset + 1, 4).order(ByteOrder.BIG_ENDIAN).float.toDouble()
          } else {
            ByteBuffer.wrap(data, offset + 1, 8).order(ByteOrder.BIG_ENDIAN).double
          }
        }
        0x30 -> {
          require(offset + 9 <= data.size) { "bplist date truncated" }
          ByteBuffer.wrap(data, offset + 1, 8).order(ByteOrder.BIG_ENDIAN).double
        }
        0x40 -> {
          val (len, start) = readCount(data, offset, info)
          require(len in 0..(data.size - start)) { "bplist data length out of bounds: $len" }
          data.copyOfRange(start, start + len)
        }
        0x50 -> {
          val (len, start) = readCount(data, offset, info)
          require(len in 0..(data.size - start)) { "bplist ASCII string length out of bounds: $len" }
          String(data, start, len, StandardCharsets.US_ASCII)
        }
        0x60 -> {
          val (len, start) = readCount(data, offset, info)
          require(len >= 0 && len.toLong() * 2L <= (data.size - start).toLong()) {
            "bplist UTF-16 string length out of bounds: $len"
          }
          String(data, start, len * 2, StandardCharsets.UTF_16BE)
        }
        0x80 -> {
          val count = info + 1
          require(count in 1..4 && offset + 1 + count <= data.size) { "bplist UID truncated" }
          Uid(readBigEndian(data, offset + 1, count).toInt())
        }
        0xA0 -> {
          val (count, start) = readCount(data, offset, info)
          require(count >= 0 && count.toLong() * refSize.toLong() <= (data.size - start).toLong()) {
            "bplist array count out of bounds: $count"
          }
          List(count) { i ->
            val ref = readBigEndian(data, start + i * refSize, refSize).toInt()
            readObject(data, offsets, ref, refSize, depth + 1, visiting)
          }
        }
        0xD0 -> {
          val (count, start) = readCount(data, offset, info)
          require(count >= 0 && count.toLong() * 2L * refSize.toLong() <= (data.size - start).toLong()) {
            "bplist dict count out of bounds: $count"
          }
          val map = linkedMapOf<Any?, Any?>()
          for (i in 0 until count) {
            val kRef = readBigEndian(data, start + i * refSize, refSize).toInt()
            val vRef = readBigEndian(data, start + (count + i) * refSize, refSize).toInt()
            map[readObject(data, offsets, kRef, refSize, depth + 1, visiting)] =
              readObject(data, offsets, vRef, refSize, depth + 1, visiting)
          }
          map
        }
        else -> null
      }
    } finally {
      visiting.remove(objIdx)
    }
  }

  private fun readCount(data: ByteArray, offset: Int, info: Int): Pair<Int, Int> {
    if (info != 0x0F) return info to (offset + 1)
    require(offset + 2 <= data.size) { "bplist count marker truncated" }
    val intMarker = data[offset + 1].toInt() and 0xFF
    val sizeInfo = intMarker and 0x0F
    require(sizeInfo in 0..3) { "Invalid bplist count int size: $sizeInfo" }
    val byteCount = 1 shl sizeInfo
    require(offset + 2 + byteCount <= data.size) { "bplist count value truncated" }
    val countLong = readBigEndian(data, offset + 2, byteCount)
    require(countLong in 0L..Int.MAX_VALUE.toLong()) { "bplist count overflow: $countLong" }
    return countLong.toInt() to (offset + 2 + byteCount)
  }
}
