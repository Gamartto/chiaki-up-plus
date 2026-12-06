// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
package com.gameblabla.chiaki.touchcontrols

import com.gameblabla.chiaki.lib.ControllerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchMapEngineTest
{
	// 1000 x 500 px screen; zones in fractions.
	private val hold = TouchZone(0.5f, 0.5f, 1f, 1f, MappedButton.CROSS)
	private val dbl = TouchZone(0f, 0f, 0.2f, 0.2f, MappedButton.OPTIONS, ZoneTrigger.DOUBLE_TAP)
	private val l2zone = TouchZone(0f, 0.5f, 0.2f, 1f, MappedButton.L2)
	private fun engine(twoFinger: MappedButton? = null) =
		TouchMapEngine(TouchProfile("p", "P", listOf(hold, dbl, l2zone), twoFinger), 1000f, 500f, 20f)

	@Test
	fun holdZonePressesWhileDown()
	{
		val e = engine()
		assertEquals(TouchMapEngine.Down.Consume, e.down(1, 800f, 400f, 0))
		assertEquals(ControllerState.BUTTON_CROSS, e.buttons)
		e.up(1, 500)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun aQuickTapStillLastsTheMinimum()
	{
		val e = engine()
		e.down(1, 800f, 400f, 0)
		e.up(1, 10)
		assertEquals(ControllerState.BUTTON_CROSS, e.buttons)
		assertEquals(TouchMapEngine.MIN_PRESS_MS, e.nextDeadline())
		e.tick(TouchMapEngine.MIN_PRESS_MS)
		assertEquals(0U, e.buttons)
		assertNull(e.nextDeadline())
	}

	@Test
	fun outsideZonesPassesThrough()
	{
		val e = engine()
		assertEquals(TouchMapEngine.Down.Pass, e.down(1, 500f, 100f, 0))
		assertEquals(0U, e.buttons)
		assertTrue(e.consumedIds.isEmpty())
	}

	@Test
	fun doubleTapNeedsTwoTaps()
	{
		val e = engine()
		assertEquals(TouchMapEngine.Down.Consume, e.down(1, 50f, 50f, 0))
		e.up(1, 100)
		assertEquals("a single tap does nothing", 0U, e.buttons)
		e.down(2, 60f, 40f, 250)
		assertEquals(ControllerState.BUTTON_OPTIONS, e.buttons)
		e.up(2, 600)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun doubleTapExpires()
	{
		val e = engine()
		e.down(1, 50f, 50f, 0)
		e.up(1, 100)
		e.tick(100 + TouchMapEngine.DOUBLE_TAP_WINDOW_MS + 1)
		e.down(2, 50f, 50f, 100 + TouchMapEngine.DOUBLE_TAP_WINDOW_MS + 2)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun aLongFirstTouchDoesNotArm()
	{
		val e = engine()
		e.down(1, 50f, 50f, 0)
		e.up(1, TouchMapEngine.TAP_MAX_MS + 50)
		e.down(2, 50f, 50f, TouchMapEngine.TAP_MAX_MS + 100)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun l2IsAnalogFull()
	{
		val e = engine()
		e.down(1, 100f, 400f, 0)
		assertTrue(e.l2)
		assertFalse(e.r2)
		e.up(1, 200)
		assertFalse(e.l2)
	}

	@Test
	fun twoFingerTapPulses()
	{
		val e = engine(MappedButton.PS)
		assertEquals(TouchMapEngine.Down.Pass, e.down(1, 400f, 100f, 0))
		assertEquals(TouchMapEngine.Down.ConsumeAndSteal(setOf(1)), e.down(2, 600f, 100f, 50))
		assertEquals(setOf(1, 2), e.consumedIds)
		e.up(1, 150)
		assertEquals(0U, e.buttons)
		e.up(2, 160)
		assertEquals(ControllerState.BUTTON_PS, e.buttons)
		e.tick(160 + TouchMapEngine.PULSE_MS)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun twoFingersThatMoveAreNotATap()
	{
		val e = engine(MappedButton.PS)
		e.down(1, 400f, 100f, 0)
		e.down(2, 600f, 100f, 50)
		e.move(2, 700f, 100f, 80)
		e.up(1, 150)
		e.up(2, 160)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun twoFingersTooFarApartInTimeAreNotATap()
	{
		val e = engine(MappedButton.PS)
		e.down(1, 400f, 100f, 0)
		assertEquals(TouchMapEngine.Down.Pass, e.down(2, 600f, 100f, TouchMapEngine.TWO_FINGER_WINDOW_MS + 1))
	}

	@Test
	fun aThirdFingerIsNotATwoFingerTap()
	{
		val e = engine(MappedButton.PS)
		e.down(1, 300f, 100f, 0)
		e.down(2, 400f, 100f, 300) // too late to pair with 1: both stay on the touchpad
		assertEquals(TouchMapEngine.Down.Pass, e.down(3, 600f, 100f, 320))
	}

	@Test
	fun noTwoFingerGestureWithoutAButton()
	{
		val e = engine()
		e.down(1, 400f, 100f, 0)
		assertEquals(TouchMapEngine.Down.Pass, e.down(2, 600f, 100f, 20))
	}

	@Test
	fun twoHoldFingersOnTheSameZoneKeepItPressed()
	{
		val e = engine()
		e.down(1, 800f, 400f, 0)
		e.down(2, 900f, 450f, 10)
		e.up(1, 200)
		assertEquals(ControllerState.BUTTON_CROSS, e.buttons)
		e.up(2, 300)
		assertEquals(0U, e.buttons)
	}

	@Test
	fun cancelReleasesEverything()
	{
		val e = engine()
		e.down(1, 800f, 400f, 0)
		e.down(2, 100f, 400f, 0)
		e.cancelAll(10)
		assertEquals(0U, e.buttons)
		assertFalse(e.l2)
		assertTrue(e.consumedIds.isEmpty())
	}

	@Test
	fun aNewGestureDropsStaleFingersButKeepsAPulse()
	{
		val e = engine(MappedButton.PS)
		e.down(1, 400f, 100f, 0)
		e.down(2, 600f, 100f, 20)
		e.up(1, 100)
		e.up(2, 110)
		assertEquals(ControllerState.BUTTON_PS, e.buttons)
		e.down(3, 800f, 400f, 120) // hold zone, finger never lifted (lost UP)
		e.dropPointers(150)
		assertEquals("the pulse is still on", ControllerState.BUTTON_PS, e.buttons and ControllerState.BUTTON_PS)
		e.tick(300)
		assertEquals(0U, e.buttons)
		assertTrue(e.consumedIds.isEmpty())
	}

	@Test
	fun zonesAreNormalized()
	{
		val z = TouchZone(1.2f, 0.9f, -0.1f, 0.89f, MappedButton.CROSS).normalized()
		assertTrue(z.left >= 0f && z.right <= 1f && z.left < z.right && z.top < z.bottom)
		assertTrue(z.right - z.left >= TouchZone.MIN_SIZE - 1e-6f && z.bottom - z.top >= TouchZone.MIN_SIZE - 1e-6f)
	}
}
