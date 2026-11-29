package com.appletvremote.app.protocol.airplay

import com.appletvremote.app.protocol.codec.ProtoWire
import com.appletvremote.app.protocol.codec.ProtoWire.firstBytes
import com.appletvremote.app.protocol.codec.ProtoWire.firstDouble
import com.appletvremote.app.protocol.codec.ProtoWire.firstString
import com.appletvremote.app.protocol.codec.ProtoWire.firstVarint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class MrpPlaybackTimingTest {

  @Test
  fun positionAdvancesFromCocoaTimestampAtReportedPlaybackRate() {
    val position = calculateMrpPositionSeconds(
      elapsedTimeSec = 0.0,
      elapsedTimeTimestamp = 1_000.0,
      playbackRate = 1.0f,
      isPlaying = false,
      nowUnixTimeSec = 978_307_200.0 + 1_012.0,
    )

    assertEquals(12, position)
  }

  @Test
  fun pausedPlaybackKeepsReportedElapsedTime() {
    val position = calculateMrpPositionSeconds(
      elapsedTimeSec = 83.0,
      elapsedTimeTimestamp = 1_000.0,
      playbackRate = 0.0f,
      isPlaying = true,
      nowUnixTimeSec = 978_307_200.0 + 1_012.0,
    )

    assertEquals(83, position)
  }

  @Test
  fun missingTimestampDoesNotReplaceCurrentPosition() {
    val position = calculateMrpPositionSeconds(
      elapsedTimeSec = 0.0,
      elapsedTimeTimestamp = null,
      playbackRate = 1.0f,
      isPlaying = true,
      nowUnixTimeSec = 978_307_200.0 + 1_012.0,
    )

    assertNull(position)
  }

  @Test
  fun queueSelectionUsesTheCurrentLocationInsteadOfTheFirstItem() {
    val previousItem = contentItem("previous")
    val currentItem = contentItem("current")
    val queueFields = ProtoWire.decode(
      ByteArrayOutputStream().apply {
        ProtoWire.writeVarintField(this, 1, 1L)
        ProtoWire.writeBytesField(this, 2, previousItem)
        ProtoWire.writeBytesField(this, 2, currentItem)
      }.toByteArray(),
    )

    val selectedItem = selectQueueContentItem(queueFields)

    assertEquals("current", selectedItem?.let { ProtoWire.decode(it).firstString(1) })
  }

  @Test
  fun seekCommandEncodesAnAbsolutePlaybackPosition() {
    val command = ProtoWire.decode(buildSeekToPositionCommand(42))
    val options = command.firstBytes(2)?.let(ProtoWire::decode)

    assertEquals(
      AirPlayMrpClient.MRP_CMD_SEEK_TO_PLAYBACK_POSITION.toLong(),
      command.firstVarint(1),
    )
    assertEquals(42.0, options?.firstDouble(9) ?: -1.0, 0.0)
  }

  @Test
  fun seekCommandClampsNegativeTargetToZero() {
    val command = ProtoWire.decode(buildSeekToPositionCommand(-5))
    val options = command.firstBytes(2)?.let(ProtoWire::decode)

    assertEquals(0.0, options?.firstDouble(9) ?: -1.0, 0.0)
  }

  private fun contentItem(identifier: String): ByteArray =
    ByteArrayOutputStream().apply {
      ProtoWire.writeStringField(this, 1, identifier)
    }.toByteArray()
}
