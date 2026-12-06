// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.common.ext

import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/** The areas a view in a full screen activity has to stay clear of. */
fun WindowInsetsCompat.cutoutInsets() = getInsets(WindowInsetsCompat.Type.displayCutout())

/** Cutout plus system bars, also while they are on their way in or out. */
fun WindowInsetsCompat.cutoutAndBarInsets() = Insets.max(cutoutInsets(),
		getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars()))

/**
 * Android 15 and later draw every app edge to edge. This keeps a whole screen clear
 * of the system bars, the camera cutout and the on-screen keyboard.
 */
fun View.padForSystemBars()
{
	val left = paddingLeft
	val top = paddingTop
	val right = paddingRight
	val bottom = paddingBottom
	ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
				or WindowInsetsCompat.Type.displayCutout()
				or WindowInsetsCompat.Type.ime())
		view.updatePadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
		WindowInsetsCompat.CONSUMED
	}
}
