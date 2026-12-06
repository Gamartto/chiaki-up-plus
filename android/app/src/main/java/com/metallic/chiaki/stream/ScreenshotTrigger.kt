// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.stream

/**
 * Decides when a press of the Create/Share button should also save a screenshot on this
 * device, to match how the console treats the button:
 * - [Mode.HOLD]: PlayStation default, a press opens the Create menu and holding it takes
 *   the screenshot, so capture once it has been held for [holdMs].
 * - [Mode.PRESS]: "Easy screenshots" on the console, so capture on a short press (released
 *   before [holdMs]); holding it opens the menu there, and captures nothing here.
 *
 * Pure logic with explicit times; the stream screen runs the timer and the capture.
 */
class ScreenshotTrigger(var mode: Mode, private val holdMs: Long = HOLD_MS)
{
	enum class Mode(val value: String)
	{
		HOLD("hold"),
		PRESS("press");

		companion object
		{
			fun fromValue(value: String?) = values().firstOrNull { it.value == value } ?: HOLD
		}
	}

	companion object
	{
		// Sony only says "press and hold"; about a second keeps a quick press (which opens
		// the Create menu on the console) from counting as a screenshot here.
		const val HOLD_MS = 1000L
	}

	private var downMs: Long? = null
	private var captured = false

	/** Button down. Returns when to call [tick], or null if nothing to wait for. */
	fun press(nowMs: Long): Long?
	{
		downMs = nowMs
		captured = false
		return if(mode == Mode.HOLD) nowMs + holdMs else null
	}

	/** Button up. True if a screenshot should be taken now. */
	fun release(nowMs: Long): Boolean
	{
		val down = downMs ?: return false
		downMs = null
		return mode == Mode.PRESS && !captured && nowMs - down < holdMs
	}

	/** The hold deadline passed. True if a screenshot should be taken now (once per press). */
	fun tick(nowMs: Long): Boolean
	{
		val down = downMs ?: return false
		if(mode != Mode.HOLD || captured || nowMs - down < holdMs)
			return false
		captured = true
		return true
	}

	/** Lost track of the button (pause, focus loss): forget the press. */
	fun reset()
	{
		downMs = null
		captured = false
	}
}
