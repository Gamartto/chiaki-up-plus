package com.gameblabla.chiaki.touchcontrols

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager
import com.gameblabla.chiaki.common.Preferences

class ButtonHaptics(val context: Context)
{
	private val enabled = Preferences(context).buttonHapticEnabled

	fun trigger(harder: Boolean = false)
	{
		if(!enabled)
			return
		val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
		vibrator.vibrate(VibrationEffect.createPredefined(if(harder) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK))
	}
}
