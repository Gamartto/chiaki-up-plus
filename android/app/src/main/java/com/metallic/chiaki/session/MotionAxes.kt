// SPDX-License-Identifier: AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.session

import android.view.Surface

object MotionAxes
{
	/**
	 * Sensor axes are fixed to the device's natural orientation, which is portrait on
	 * phones and landscape on many tablets and handhelds. They are rotated into
	 * screen coordinates first, so both kinds map the same way.
	 *
	 * @return the pad's X and Z for the device vector ([x], [y]) at display [rotation]
	 */
	fun padXZ(x: Float, y: Float, rotation: Int): Pair<Float, Float>
	{
		val (screenX, screenY) = when(rotation)
		{
			Surface.ROTATION_90 -> Pair(-y, x)
			Surface.ROTATION_180 -> Pair(-x, -y)
			Surface.ROTATION_270 -> Pair(y, -x)
			else -> Pair(x, y)
		}
		return Pair(screenX, -screenY)
	}
}
