// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.touchcontrols

import android.content.Context
import androidx.preference.PreferenceManager
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.lib.ControllerState
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** A controller input that a touch zone or gesture can press. */
enum class MappedButton(val id: String, val label: String, val mask: UInt = 0U, val l2: Boolean = false, val r2: Boolean = false)
{
	CROSS("cross", "✕", ControllerState.BUTTON_CROSS),
	MOON("circle", "○", ControllerState.BUTTON_MOON),
	BOX("square", "□", ControllerState.BUTTON_BOX),
	PYRAMID("triangle", "△", ControllerState.BUTTON_PYRAMID),
	DPAD_UP("dpad_up", "D-pad ↑", ControllerState.BUTTON_DPAD_UP),
	DPAD_DOWN("dpad_down", "D-pad ↓", ControllerState.BUTTON_DPAD_DOWN),
	DPAD_LEFT("dpad_left", "D-pad ←", ControllerState.BUTTON_DPAD_LEFT),
	DPAD_RIGHT("dpad_right", "D-pad →", ControllerState.BUTTON_DPAD_RIGHT),
	L1("l1", "L1", ControllerState.BUTTON_L1),
	R1("r1", "R1", ControllerState.BUTTON_R1),
	L2("l2", "L2", l2 = true),
	R2("r2", "R2", r2 = true),
	L3("l3", "L3", ControllerState.BUTTON_L3),
	R3("r3", "R3", ControllerState.BUTTON_R3),
	OPTIONS("options", "Options", ControllerState.BUTTON_OPTIONS),
	SHARE("share", "Create", ControllerState.BUTTON_SHARE),
	TOUCHPAD("touchpad", "Touchpad click", ControllerState.BUTTON_TOUCHPAD),
	PS("ps", "PS", ControllerState.BUTTON_PS);

	companion object
	{
		fun fromId(id: String?) = values().firstOrNull { it.id == id }
	}
}

/** How a zone reacts. */
enum class ZoneTrigger(val id: String)
{
	// Pressed for as long as the finger stays in the zone.
	HOLD("hold"),
	// A single tap does nothing; a second tap within a short time presses, and keeps it
	// pressed while that finger stays down.
	DOUBLE_TAP("double_tap");

	companion object
	{
		fun fromId(id: String?) = values().firstOrNull { it.id == id }
	}
}

/**
 * A rectangle in fractions of the stream area, 0..1, origin at the top left, so a
 * profile fits any screen.
 */
data class TouchZone(
	val left: Float,
	val top: Float,
	val right: Float,
	val bottom: Float,
	val button: MappedButton,
	val trigger: ZoneTrigger = ZoneTrigger.HOLD
)
{
	fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom

	/** Clamped into 0..1 with a minimum size, and with left < right and top < bottom. */
	fun normalized(): TouchZone
	{
		val l = minOf(left, right).coerceIn(0f, 1f - MIN_SIZE)
		val t = minOf(top, bottom).coerceIn(0f, 1f - MIN_SIZE)
		val r = maxOf(left, right).coerceIn(l + MIN_SIZE, 1f)
		val b = maxOf(top, bottom).coerceIn(t + MIN_SIZE, 1f)
		return copy(left = l, top = t, right = r, bottom = b)
	}

	companion object
	{
		const val MIN_SIZE = 0.04f
	}
}

data class TouchProfile(
	val id: String,
	val name: String,
	val zones: List<TouchZone> = listOf(),
	// Two fingers tapping together anywhere outside the zones.
	val twoFingerTap: MappedButton? = null
)

object TouchProfileCodec
{
	fun toJson(profiles: List<TouchProfile>): String = JSONArray().also { arr ->
		for(p in profiles)
		{
			arr.put(JSONObject().apply {
				put("id", p.id)
				put("name", p.name)
				p.twoFingerTap?.let { put("two_finger_tap", it.id) }
				put("zones", JSONArray().also { zones ->
					for(z in p.zones)
						zones.put(JSONObject().apply {
							put("l", z.left.toDouble())
							put("t", z.top.toDouble())
							put("r", z.right.toDouble())
							put("b", z.bottom.toDouble())
							put("button", z.button.id)
							put("trigger", z.trigger.id)
						})
				})
			})
		}
	}.toString()

	/** Anything unreadable is skipped rather than failing the whole list. */
	fun fromJson(json: String?): List<TouchProfile>
	{
		if(json.isNullOrBlank())
			return listOf()
		val arr = try { JSONArray(json) } catch(e: JSONException) { return listOf() }
		val out = mutableListOf<TouchProfile>()
		for(i in 0 until arr.length())
		{
			val o = arr.optJSONObject(i) ?: continue
			val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
			val zonesJson = o.optJSONArray("zones") ?: JSONArray()
			val zones = mutableListOf<TouchZone>()
			for(j in 0 until zonesJson.length())
			{
				val z = zonesJson.optJSONObject(j) ?: continue
				val button = MappedButton.fromId(z.optString("button")) ?: continue
				val values = listOf("l", "t", "r", "b").map { z.optDouble(it, Double.NaN) }
				if(values.any { it.isNaN() })
					continue
				zones.add(TouchZone(values[0].toFloat(), values[1].toFloat(), values[2].toFloat(), values[3].toFloat(),
					button, ZoneTrigger.fromId(z.optString("trigger")) ?: ZoneTrigger.HOLD).normalized())
			}
			out.add(TouchProfile(id, o.optString("name", "Profile"), zones,
				MappedButton.fromId(o.optString("two_finger_tap").takeIf { it.isNotEmpty() })))
		}
		return out
	}
}

/**
 * Stores the profiles and which one is in use. Changing them never needs a new
 * stream: the stream view reads the active profile when it changes.
 */
class TouchProfileStore(context: Context)
{
	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	private val resources = context.resources
	private val profilesKey get() = resources.getString(R.string.preferences_touch_mapping_profiles_key)
	val enabledKey get() = resources.getString(R.string.preferences_touch_mapping_enabled_key)
	private val activeKey get() = resources.getString(R.string.preferences_touch_mapping_active_key)

	var profiles: List<TouchProfile>
		get() = TouchProfileCodec.fromJson(prefs.getString(profilesKey, null))
		set(value) { prefs.edit().putString(profilesKey, TouchProfileCodec.toJson(value)).apply() }

	var enabled: Boolean
		get() = prefs.getBoolean(enabledKey, false)
		set(value) { prefs.edit().putBoolean(enabledKey, value).apply() }

	var activeId: String?
		get() = prefs.getString(activeKey, null)
		set(value) { prefs.edit().putString(activeKey, value).apply() }

	/** The profile to use in a stream, or null when mapping is off or there is none. */
	val activeProfile: TouchProfile? get()
	{
		if(!enabled)
			return null
		val all = profiles
		return all.firstOrNull { it.id == activeId } ?: all.firstOrNull()
	}

	fun newProfile(name: String) = TouchProfile(UUID.randomUUID().toString(), name)

	/** A first profile so the editor never opens empty. */
	fun ensureOne(defaultName: String): List<TouchProfile>
	{
		val all = profiles
		if(all.isNotEmpty())
			return all
		val p = newProfile(defaultName).copy(zones = listOf(
			TouchZone(0.70f, 0.55f, 1.0f, 1.0f, MappedButton.CROSS),
			TouchZone(0.0f, 0.0f, 0.15f, 0.2f, MappedButton.OPTIONS, ZoneTrigger.DOUBLE_TAP)
		))
		profiles = listOf(p)
		activeId = p.id
		return listOf(p)
	}
}
