package com.appletvremote.app.protocol.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CompanionKeyboardFocusTest {
  @Test
  fun textInputEventsReportFocusFromTheSessionData() {
    assertEquals(true, textInputFocusFromEvent("_tiStarted", mapOf("_tiD" to byteArrayOf(1))))
    assertEquals(false, textInputFocusFromEvent("_tiStart", emptyMap<Any, Any>()))
    assertEquals(false, textInputFocusFromEvent("_tiStopped", mapOf("_tiD" to byteArrayOf(1))))
  }

  @Test
  fun unrelatedCompanionEventsDoNotChangeKeyboardFocus() {
    assertNull(textInputFocusFromEvent("TVSystemStatus", emptyMap<Any, Any>()))
  }
}
