// SPDX-License-Identifier: AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.stream

import android.content.Context
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import kotlin.math.max
import kotlin.math.min

/**
 * Plays console rumble on the connected game controller, and on the device itself
 * when no controller has a motor.
 */
class Rumble(context: Context)
{
	private val deviceVibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
	private var active: List<() -> Unit> = listOf()

	private fun controllers() = InputDevice.getDeviceIds().toList()
		.mapNotNull { InputDevice.getDevice(it) }
		.filter { it.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD }

	fun play(left: Int, right: Int)
	{
		stop()
		val strong = min(255, max(0, left))
		val weak = min(255, max(0, right))
		if(strong == 0 && weak == 0)
			return
		val cancels = mutableListOf<() -> Unit>()
		controllers().forEach { device ->
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
			{
				val manager = device.vibratorManager
				val ids = manager.vibratorIds
				if(ids.isEmpty())
					return@forEach
				val combination = CombinedVibration.startParallel()
				var used = false
				ids.forEachIndexed { index, id ->
					val amplitude = when
					{
						ids.size < 2 -> max(strong, weak)
						index == 0 -> strong
						else -> weak
					}
					if(amplitude > 0)
					{
						combination.addVibrator(id, effect(amplitude))
						used = true
					}
				}
				if(used)
					manager.vibrate(combination.combine())
				cancels.add { manager.cancel() }
			}
			else
			{
				@Suppress("DEPRECATION")
				val vibrator = device.vibrator
				if(!vibrator.hasVibrator())
					return@forEach
				vibrator.vibrate(effect(max(strong, weak)))
				cancels.add { vibrator.cancel() }
			}
		}
		if(cancels.isEmpty())
		{
			deviceVibrator.vibrate(effect((strong + weak + 1) / 2))
			cancels.add { deviceVibrator.cancel() }
		}
		active = cancels
	}

	fun stop()
	{
		active.forEach { it() }
		active = listOf()
	}

	// The console sends a new event when rumble changes or ends; the length is only
	// the safety net for a lost one.
	private fun effect(amplitude: Int) = VibrationEffect.createOneShot(DURATION_MS, amplitude)

	companion object
	{
		private const val DURATION_MS = 5000L
	}
}
