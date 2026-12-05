// SPDX-License-Identifier: AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki

import android.view.Surface
import com.gameblabla.chiaki.session.MotionAxes
import org.junit.Assert.assertEquals
import org.junit.Test

class MotionAxesTest
{
	@Test
	fun phoneInEitherLandscapeKeepsTheMapping()
	{
		// portrait-natural device: ROTATION_270 passes through, ROTATION_90 flips
		assertEquals(Pair(2f, 1f), MotionAxes.padXZ(1f, 2f, Surface.ROTATION_270))
		assertEquals(Pair(-2f, -1f), MotionAxes.padXZ(1f, 2f, Surface.ROTATION_90))
	}

	@Test
	fun landscapeNaturalDeviceUsesItsOwnAxes()
	{
		assertEquals(Pair(1f, -2f), MotionAxes.padXZ(1f, 2f, Surface.ROTATION_0))
		assertEquals(Pair(-1f, 2f), MotionAxes.padXZ(1f, 2f, Surface.ROTATION_180))
	}
}
