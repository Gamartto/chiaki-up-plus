// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.settings

import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.SwitchPreference
import com.gameblabla.chiaki.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The settings screen is inflated for real here. This exists because a stale
 * findPreference<EditTextPreference> after the bitrate became a slider crashed the
 * screen on open, and nothing caught it until it was installed on the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsScreenTest
{
	private fun openSettings(): androidx.preference.PreferenceFragmentCompat
	{
		val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
		val fragment = activity.supportFragmentManager.findFragmentById(R.id.settingsFragment)
		assertNotNull("SettingsFragment should be attached", fragment)
		return fragment as androidx.preference.PreferenceFragmentCompat
	}

	@Test
	fun settingsScreenInflates()
	{
		val fragment = openSettings()
		assertNotNull("preference screen should be built", fragment.preferenceScreen)
	}

	@Test
	fun bitrateIsATextFieldLikeUpstream()
	{
		// It was a slider for a while. The slider persists the value but the library
		// skips notifyChanged() on that path, so the summary never showed the new
		// number: the setting changed and the screen said otherwise. Upstream's text
		// field notifies through the dialog and does not have that problem.
		val screen = openSettings().preferenceScreen
		val preference = screen.findPreference<androidx.preference.Preference>("stream_bitrate")
		assertNotNull("bitrate preference should exist", preference)
		assertTrue("bitrate should be a text field, was ${preference!!::class.simpleName}", preference is EditTextPreference)
	}

	@Test
	fun everySwitchAndListPreferenceSurvivesInflation()
	{
		val screen = openSettings().preferenceScreen
		for(key in listOf("rumble_enabled", "motion_enabled", "button_haptic_enabled",
				"swap_cross_moon", "log_verbose", "ps_combo_enabled", "stats_at_bottom",
				"touchpad_zone_tint", "auto_connect_enabled", "reliable_controller_events", "fsr_enabled", "touch_mapping_enabled", "screenshot_enabled", "stream_hdr_button", "ps_opens_overlay", "discovery_follow_network"))
		{
			val preference = screen.findPreference<androidx.preference.Preference>(key)
			assertNotNull("$key should exist", preference)
			assertTrue("$key should be a switch", preference is SwitchPreference)
		}
		for(key in listOf("stream_resolution", "stream_fps", "stream_codec", "stream_hdr", "screenshot_mode", "touchpad_overlay",
				"overlay_screenshot_gesture", "overlay_clip_gesture"))
		{
			val preference = screen.findPreference<androidx.preference.Preference>(key)
			assertNotNull("$key should exist", preference)
			assertTrue("$key should be a list", preference is ListPreference)
			assertNotNull("$key needs entries", (preference as ListPreference).entries)
		}
	}
}
