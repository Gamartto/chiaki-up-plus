// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
package com.gameblabla.chiaki.settings

import com.gameblabla.chiaki.common.Preferences
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Two keys, not one: the simulation only happens when the master switch is on and the
 * value is above zero. A slider left at 40 by accident must not damage anyone's video.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DiagnosticsSwitchTest
{
	private fun preferences() = Preferences(RuntimeEnvironment.getApplication())

	@Test
	fun aValueWithoutTheSwitchDoesNothing()
	{
		val p = preferences()
		p.diagnosticsEnabled = false
		p.artificialLossEveryN = 40
		assertEquals(0, p.artificialLossActiveEveryN)
	}

	@Test
	fun theSwitchAloneDoesNothing()
	{
		val p = preferences()
		p.diagnosticsEnabled = true
		p.artificialLossEveryN = 0
		assertEquals(0, p.artificialLossActiveEveryN)
	}

	@Test
	fun bothTogetherSimulateTheLoss()
	{
		val p = preferences()
		p.diagnosticsEnabled = true
		p.artificialLossEveryN = 40
		assertEquals(40, p.artificialLossActiveEveryN)
	}

	@Test
	fun theSwitchIsOffByDefault()
	{
		val p = preferences()
		p.artificialLossEveryN = 0
		assertEquals(false, p.diagnosticsEnabled)
	}
}
