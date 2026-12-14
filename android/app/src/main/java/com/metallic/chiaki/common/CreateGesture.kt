// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.common

import androidx.annotation.StringRes
import com.gameblabla.chiaki.R

/**
 * What a capture button of the stream overlay sends to the console as Create. What
 * each gesture does is set on the PS5 (Captures › Shortcuts for Create Button) and
 * the app cannot read it, so each button is told which gesture to use. [OFF] hides
 * the button. Only the overlay buttons use this: the controller's own Create goes to
 * the console as it is pressed.
 */
enum class CreateGesture(val value: String, @StringRes val title: Int)
{
	OFF("off", R.string.preferences_create_gesture_off),
	PRESS("press", R.string.preferences_create_gesture_press),
	HOLD("hold", R.string.preferences_create_gesture_hold),
	DOUBLE("double", R.string.preferences_create_gesture_double);

	companion object
	{
		fun fromValue(value: String?) = values().firstOrNull { it.value == value }
	}
}
