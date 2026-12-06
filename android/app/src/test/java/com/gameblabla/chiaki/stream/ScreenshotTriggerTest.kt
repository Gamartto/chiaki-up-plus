// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
package com.gameblabla.chiaki.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotTriggerTest
{
	@Test
	fun holdCapturesOnceAfterTheHold()
	{
		val t = ScreenshotTrigger(ScreenshotTrigger.Mode.HOLD, 500)
		assertEquals(1500L, t.press(1000))
		assertFalse(t.tick(1499))
		assertTrue(t.tick(1500))
		assertFalse("once per press", t.tick(1600))
		assertFalse(t.release(2000))
	}

	@Test
	fun holdIgnoresAShortPress()
	{
		val t = ScreenshotTrigger(ScreenshotTrigger.Mode.HOLD, 500)
		t.press(0)
		assertFalse(t.release(200))
		assertFalse("the late timer does nothing after release", t.tick(500))
	}

	@Test
	fun pressCapturesOnAShortPressOnly()
	{
		val t = ScreenshotTrigger(ScreenshotTrigger.Mode.PRESS, 500)
		assertNull(t.press(0))
		assertTrue(t.release(200))
		t.press(1000)
		assertFalse(t.tick(1600))
		assertFalse("held: the console opens the menu", t.release(1600))
	}

	@Test
	fun releaseWithoutPressDoesNothing()
	{
		val t = ScreenshotTrigger(ScreenshotTrigger.Mode.PRESS)
		assertFalse(t.release(10))
	}

	@Test
	fun resetForgetsThePress()
	{
		val t = ScreenshotTrigger(ScreenshotTrigger.Mode.PRESS, 500)
		t.press(0)
		t.reset()
		assertFalse(t.release(100))
		val h = ScreenshotTrigger(ScreenshotTrigger.Mode.HOLD, 500)
		h.press(0)
		h.reset()
		assertFalse(h.tick(600))
	}

	@Test
	fun unknownModeFallsBackToHold()
	{
		assertEquals(ScreenshotTrigger.Mode.HOLD, ScreenshotTrigger.Mode.fromValue("bogus"))
		assertEquals(ScreenshotTrigger.Mode.PRESS, ScreenshotTrigger.Mode.fromValue("press"))
	}
}
