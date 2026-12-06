// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.touchcontrols

/**
 * Turns touches into controller buttons for one [TouchProfile]. Pure logic with explicit
 * times, so it can be tested without a screen; [TouchMappingLayout] feeds it.
 *
 * - A HOLD zone presses its button from the touch until that finger lifts (sliding out
 *   of the zone does not release it).
 * - A DOUBLE_TAP zone swallows a first quick tap; a second touch in the same zone within
 *   [DOUBLE_TAP_WINDOW_MS] presses the button until that finger lifts.
 * - Two fingers that land together outside the zones and lift quickly without moving
 *   tap the profile's two-finger button.
 *
 * Every press lasts at least [MIN_PRESS_MS], so a very quick tap still reaches the console.
 * Touches that hit nothing are passed on (the touchpad, if it is on, gets them).
 */
class TouchMapEngine(
	private val profile: TouchProfile,
	private val widthPx: Float,
	private val heightPx: Float,
	private val slopPx: Float
)
{
	companion object
	{
		const val TAP_MAX_MS = 250L
		const val DOUBLE_TAP_WINDOW_MS = 300L
		const val MIN_PRESS_MS = 80L
		const val TWO_FINGER_WINDOW_MS = 150L
		const val TWO_FINGER_MAX_MS = 400L
		const val PULSE_MS = 100L
	}

	sealed class Down
	{
		/** Not mapped: give it to whatever is underneath. */
		object Pass: Down()
		/** Mapped: nothing underneath should see it. */
		object Consume: Down()
		/** Mapped, and these pointers that were passed before must be taken back. */
		data class ConsumeAndSteal(val stolen: Set<Int>): Down()
	}

	private enum class Kind { HOLD, FIRST_TAP, SECOND_TAP, PASSED, TWO_FINGER }

	private class Pointer(val kind: Kind, val zone: Int, val downMs: Long, val x: Float, val y: Float)
	{
		var moved = false
		var kindNow = kind
	}

	private class Press(val button: MappedButton, val sinceMs: Long, val pointer: Int?)
	{
		// Set when the finger lifted (or for a pulse): the press ends at this time.
		var untilMs: Long? = null
	}

	private val pointers = mutableMapOf<Int, Pointer>()
	private val presses = mutableListOf<Press>()

	// Zone waiting for its second tap, and until when.
	private var armedZone = -1
	private var armedUntilMs = 0L

	// The two-finger gesture under way.
	private var twoFingerIds = setOf<Int>()
	private var twoFingerStartMs = 0L
	private var twoFingerFailed = false

	private fun zoneAt(x: Float, y: Float): Int
	{
		if(widthPx <= 0f || heightPx <= 0f)
			return -1
		val nx = x / widthPx
		val ny = y / heightPx
		return profile.zones.indexOfFirst { it.contains(nx, ny) }
	}

	fun down(id: Int, x: Float, y: Float, nowMs: Long): Down
	{
		expire(nowMs)
		val zone = zoneAt(x, y)
		if(zone >= 0)
		{
			val z = profile.zones[zone]
			when(z.trigger)
			{
				ZoneTrigger.HOLD ->
				{
					pointers[id] = Pointer(Kind.HOLD, zone, nowMs, x, y)
					presses.add(Press(z.button, nowMs, id))
				}
				ZoneTrigger.DOUBLE_TAP ->
				{
					if(armedZone == zone && nowMs <= armedUntilMs)
					{
						armedZone = -1
						pointers[id] = Pointer(Kind.SECOND_TAP, zone, nowMs, x, y)
						presses.add(Press(z.button, nowMs, id))
					}
					else
						pointers[id] = Pointer(Kind.FIRST_TAP, zone, nowMs, x, y)
				}
			}
			return Down.Consume
		}

		val twoFingerButton = profile.twoFingerTap
		if(twoFingerButton != null && twoFingerIds.isEmpty())
		{
			// Exactly one other finger that hit nothing, down very recently and still: the
			// pair is a two-finger tap, and the first one is taken back from the touchpad.
			// With more fingers on the touchpad it is not a tap, and taking one back would
			// cancel the others too.
			val passed = pointers.entries.filter { it.value.kindNow == Kind.PASSED }
			val partner = passed.singleOrNull()?.takeIf { (_, p) ->
				!p.moved && nowMs - p.downMs <= TWO_FINGER_WINDOW_MS
			}
			if(partner != null)
			{
				partner.value.kindNow = Kind.TWO_FINGER
				pointers[id] = Pointer(Kind.TWO_FINGER, -1, nowMs, x, y)
				twoFingerIds = setOf(partner.key, id)
				twoFingerStartMs = partner.value.downMs
				twoFingerFailed = false
				return Down.ConsumeAndSteal(setOf(partner.key))
			}
		}
		pointers[id] = Pointer(Kind.PASSED, -1, nowMs, x, y)
		return Down.Pass
	}

	fun move(id: Int, x: Float, y: Float, nowMs: Long)
	{
		val p = pointers[id] ?: return
		if(!p.moved && (kotlin.math.abs(x - p.x) > slopPx || kotlin.math.abs(y - p.y) > slopPx))
		{
			p.moved = true
			if(p.kindNow == Kind.TWO_FINGER)
				twoFingerFailed = true
		}
		expire(nowMs)
	}

	fun up(id: Int, nowMs: Long)
	{
		val p = pointers.remove(id) ?: return
		when(p.kindNow)
		{
			Kind.HOLD, Kind.SECOND_TAP -> release(id, nowMs)
			Kind.FIRST_TAP ->
			{
				if(!p.moved && nowMs - p.downMs <= TAP_MAX_MS)
				{
					armedZone = p.zone
					armedUntilMs = nowMs + DOUBLE_TAP_WINDOW_MS
				}
			}
			Kind.TWO_FINGER ->
			{
				val others = twoFingerIds - id
				twoFingerIds = if(others.any { pointers.containsKey(it) }) twoFingerIds else setOf()
				if(twoFingerIds.isEmpty())
				{
					val button = profile.twoFingerTap
					if(button != null && !twoFingerFailed && nowMs - twoFingerStartMs <= TWO_FINGER_MAX_MS)
						presses.add(Press(button, nowMs, null).also { it.untilMs = nowMs + PULSE_MS })
				}
			}
			Kind.PASSED -> { }
		}
		expire(nowMs)
	}

	/** The gesture was taken away (a dialog, the system): release everything. */
	fun cancelAll(nowMs: Long)
	{
		pointers.clear()
		presses.clear()
		armedZone = -1
		twoFingerIds = setOf()
		expire(nowMs)
	}

	/**
	 * A new gesture started (first finger down): fingers left over from the last one
	 * (an UP that never came) are dropped and their holds released, while a press that is
	 * already timed (a pulse, a minimum press) and a pending double tap carry on.
	 */
	fun dropPointers(nowMs: Long)
	{
		for(id in pointers.keys.toList())
			release(id, nowMs)
		pointers.clear()
		twoFingerIds = setOf()
		expire(nowMs)
	}

	/** Pointers that are mapped and must not reach the views underneath. */
	val consumedIds: Set<Int> get() = pointers.filterValues { it.kindNow != Kind.PASSED }.keys

	private fun release(pointer: Int, nowMs: Long)
	{
		for(p in presses)
			if(p.pointer == pointer && p.untilMs == null)
				p.untilMs = maxOf(nowMs, p.sinceMs + MIN_PRESS_MS)
	}

	private fun expire(nowMs: Long)
	{
		presses.removeAll { it.untilMs?.let { until -> nowMs >= until } ?: false }
		if(armedZone >= 0 && nowMs > armedUntilMs)
			armedZone = -1
	}

	/** Advances time without input: ends short presses and stale double-tap waits. */
	fun tick(nowMs: Long) = expire(nowMs)

	/** When [tick] next changes something, or null if nothing is pending. */
	fun nextDeadline(): Long?
	{
		val times = presses.mapNotNull { it.untilMs }.toMutableList()
		if(armedZone >= 0)
			times.add(armedUntilMs + 1)
		return times.minOrNull()
	}

	val buttons: UInt get() = presses.fold(0U) { acc, p -> acc or p.button.mask }
	val l2: Boolean get() = presses.any { it.button.l2 }
	val r2: Boolean get() = presses.any { it.button.r2 }
}
