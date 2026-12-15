// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.settings

import android.app.Activity
import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.common.CreateGesture
import com.gameblabla.chiaki.common.HdrMode
import com.gameblabla.chiaki.common.HdrSupport
import com.gameblabla.chiaki.common.Preferences
import com.gameblabla.chiaki.stream.ScreenshotTrigger
import com.gameblabla.chiaki.touchcontrols.TouchMappingEditorActivity
import com.gameblabla.chiaki.common.exportAndShareAllSettings
import com.gameblabla.chiaki.common.ext.viewModelFactory
import com.gameblabla.chiaki.common.getDatabase
import com.gameblabla.chiaki.common.importSettingsFromUri
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.rxkotlin.addTo


class DataStore(val preferences: Preferences): PreferenceDataStore()
{
	private class Binding<T>(val read: () -> T, val write: (T) -> Unit)

	// One table per stored type. A preference that is declared in preferences.xml
	// but missing here is silently dropped by the framework, which has cost two
	// bugs already; DataStoreBindingsTest fails the build if they disagree.
	private val booleans = mapOf(
		preferences.logVerboseKey to Binding({ preferences.logVerbose }, { v: Boolean -> preferences.logVerbose = v }),
		preferences.swapCrossMoonKey to Binding({ preferences.swapCrossMoon }, { v: Boolean -> preferences.swapCrossMoon = v }),
		preferences.rumbleEnabledKey to Binding({ preferences.rumbleEnabled }, { v: Boolean -> preferences.rumbleEnabled = v }),
		preferences.motionEnabledKey to Binding({ preferences.motionEnabled }, { v: Boolean -> preferences.motionEnabled = v }),
		preferences.buttonHapticEnabledKey to Binding({ preferences.buttonHapticEnabled }, { v: Boolean -> preferences.buttonHapticEnabled = v }),
		preferences.psComboEnabledKey to Binding({ preferences.psComboEnabled }, { v: Boolean -> preferences.psComboEnabled = v }),
		preferences.statsAtBottomKey to Binding({ preferences.statsAtBottom }, { v: Boolean -> preferences.statsAtBottom = v }),
		preferences.touchpadZoneTintKey to Binding({ preferences.touchpadZoneTint }, { v: Boolean -> preferences.touchpadZoneTint = v }),
		preferences.autoConnectEnabledKey to Binding({ preferences.autoConnectEnabled }, { v: Boolean -> preferences.autoConnectEnabled = v }),
		preferences.hiddenPsEnabledKey to Binding({ preferences.hiddenPsEnabled }, { v: Boolean -> preferences.hiddenPsEnabled = v }),
		preferences.diagnosticsEnabledKey to Binding({ preferences.diagnosticsEnabled }, { v: Boolean -> preferences.diagnosticsEnabled = v }),
		preferences.reliableControllerEventsKey to Binding({ preferences.reliableControllerEvents }, { v: Boolean -> preferences.reliableControllerEvents = v }),
		preferences.fsrEnabledKey to Binding({ preferences.fsrEnabled }, { v: Boolean -> preferences.fsrEnabled = v }),
		preferences.touchMappingEnabledKey to Binding({ preferences.touchMappingEnabled }, { v: Boolean -> preferences.touchMappingEnabled = v }),
		preferences.screenshotEnabledKey to Binding({ preferences.screenshotEnabled }, { v: Boolean -> preferences.screenshotEnabled = v }),
		preferences.hdrStreamButtonKey to Binding({ preferences.hdrStreamButton }, { v: Boolean -> preferences.hdrStreamButton = v }),
		preferences.psOpensOverlayKey to Binding({ preferences.psOpensOverlay }, { v: Boolean -> preferences.psOpensOverlay = v }),
		preferences.discoveryFollowNetworkKey to Binding({ preferences.discoveryFollowNetwork }, { v: Boolean -> preferences.discoveryFollowNetwork = v })
	)

	private val strings = mapOf(
		preferences.resolutionKey to Binding({ preferences.resolution.value }, { v: String ->
			Preferences.Resolution.values().firstOrNull { it.value == v }?.let { preferences.resolution = it }
		}),
		preferences.fpsKey to Binding({ preferences.fps.value }, { v: String ->
			Preferences.FPS.values().firstOrNull { it.value == v }?.let { preferences.fps = it }
		}),
		preferences.codecKey to Binding({ preferences.codec.value }, { v: String ->
			Preferences.Codec.values().firstOrNull { it.value == v }?.let { preferences.codec = it }
		}),
		// The field speaks megabits like every other surface (the summary, the in-stream
		// dialog); storage keeps kilobits, which is what the protocol wants. Typing 43
		// used to store 43 kbps and the validator silently raised it to 2000.
		preferences.bitrateKey to Binding({ preferences.bitrate?.let { (it / 1000).toString() } ?: "" }, { v: String ->
			preferences.bitrate = v.toIntOrNull()?.let { it * 1000 }
		}),
		preferences.videoLossModeKey to Binding({ preferences.videoLossMode }, { v: String -> preferences.videoLossMode = v }),
		preferences.screenshotModeKey to Binding({ preferences.screenshotMode }, { v: String -> preferences.screenshotMode = v }),
		preferences.hdrModeKey to Binding({ preferences.hdrMode.value }, { v: String ->
			HdrMode.fromValue(v)?.let { preferences.hdrMode = it }
		}),
		preferences.touchpadOverlayKey to Binding({ preferences.touchpadOverlay }, { v: String -> preferences.touchpadOverlay = v }),
		preferences.hiddenPsPositionKey to Binding({ preferences.hiddenPsPosition }, { v: String -> preferences.hiddenPsPosition = v }),
		preferences.hiddenPsVisibilityKey to Binding({ preferences.hiddenPsVisibility }, { v: String -> preferences.hiddenPsVisibility = v }),
		preferences.overlayScreenshotGestureKey to Binding({ preferences.overlayScreenshotGesture.value }, { v: String ->
			CreateGesture.fromValue(v)?.let { preferences.overlayScreenshotGesture = it }
		}),
		preferences.overlayClipGestureKey to Binding({ preferences.overlayClipGesture.value }, { v: String ->
			CreateGesture.fromValue(v)?.let { preferences.overlayClipGesture = it }
		})
	)

	private val ints = mapOf(
		preferences.rumbleStrengthKey to Binding({ preferences.rumbleStrength }, { v: Int -> preferences.rumbleStrength = v }),
		preferences.hiddenPsSizeKey to Binding({ preferences.hiddenPsSize }, { v: Int -> preferences.hiddenPsSize = v }),
		preferences.artificialLossKey to Binding({ preferences.artificialLossEveryN }, { v: Int -> preferences.artificialLossEveryN = v }),
		preferences.fsrSharpnessKey to Binding({ preferences.fsrSharpness }, { v: Int -> preferences.fsrSharpness = v })
	)

	override fun getBoolean(key: String?, defValue: Boolean) = key?.let { booleans[it]?.read?.invoke() } ?: defValue
	override fun putBoolean(key: String?, value: Boolean) { key?.let { booleans[it]?.write?.invoke(value) } }

	override fun getString(key: String?, defValue: String?): String? = key?.let { strings[it]?.read?.invoke() } ?: defValue
	override fun putString(key: String?, value: String?) { if(value != null) key?.let { strings[it]?.write?.invoke(value) } }

	override fun getInt(key: String?, defValue: Int) = key?.let { ints[it]?.read?.invoke() } ?: defValue
	override fun putInt(key: String?, value: Int) { key?.let { ints[it]?.write?.invoke(value) } }

	/** Used by DataStoreBindingsTest to check the XML and these tables agree. */
	fun hasBinding(key: String) = booleans.containsKey(key) || strings.containsKey(key) || ints.containsKey(key)
}

class SettingsFragment: PreferenceFragmentCompat(), TitleFragment
{
	private val pickSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		val activity = activity ?: return@registerForActivityResult
		val uri = result.data?.data
		if(result.resultCode == Activity.RESULT_OK && uri != null)
			importSettingsFromUri(activity, uri, disposable)
	}

	private var disposable = CompositeDisposable()
	private var exportDisposable = CompositeDisposable().also { it.addTo(disposable) }

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?)
	{
		val context = context ?: return

		val viewModel = ViewModelProvider(this, viewModelFactory { SettingsViewModel(getDatabase(context), Preferences(context)) })
			.get(SettingsViewModel::class.java)

		val preferences = viewModel.preferences
		preferenceManager.preferenceDataStore = DataStore(preferences)
		setPreferencesFromResource(R.xml.preferences, rootKey)

		preferenceScreen.findPreference<EditTextPreference>(preferences.bitrateKey)?.let {
			// A text field and not a slider, which is what upstream ships: the slider
			// persists the value but never asks the row to be redrawn, so the summary
			// kept showing the old number. The dialog below notifies on its own.
			val summary = Preference.SummaryProvider<EditTextPreference> {
				preferences.bitrate?.let { kbps -> getString(R.string.preferences_bitrate_value_summary, kbps / 1000) }
					?: getString(R.string.preferences_bitrate_auto_summary, preferences.bitrateAuto / 1000)
			}
			it.summaryProvider = summary
			it.setOnBindEditTextListener { editText ->
				editText.hint = getString(R.string.preferences_bitrate_auto_summary, preferences.bitrateAuto / 1000)
				editText.inputType = InputType.TYPE_CLASS_NUMBER
				editText.setText(preferences.bitrate?.let { (it / 1000).toString() } ?: "")
			}
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_resolution_key))?.let {
			it.entryValues = Preferences.resolutionAll.map { res -> res.value }.toTypedArray()
			it.entries = Preferences.resolutionAll.map { res -> getString(res.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_fps_key))?.let {
			it.entryValues = Preferences.fpsAll.map { fps -> fps.value }.toTypedArray()
			it.entries = Preferences.fpsAll.map { fps -> getString(fps.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(getString(R.string.preferences_codec_key))?.let {
			it.entryValues = Preferences.codecAll.map { codec -> codec.value }.toTypedArray()
			it.entries = Preferences.codecAll.map { codec -> getString(codec.title) }.toTypedArray()
		}

		preferenceScreen.findPreference<ListPreference>(preferences.screenshotModeKey)?.let {
			it.entryValues = ScreenshotTrigger.Mode.values().map { mode -> mode.value }.toTypedArray()
			it.entries = arrayOf(getString(R.string.preferences_screenshot_mode_hold), getString(R.string.preferences_screenshot_mode_press))
		}

		// The chosen gesture, then where the console says what that gesture does.
		for(key in listOf(preferences.overlayScreenshotGestureKey, preferences.overlayClipGestureKey))
			preferenceScreen.findPreference<ListPreference>(key)?.let {
				it.entryValues = CreateGesture.values().map { gesture -> gesture.value }.toTypedArray()
				it.entries = CreateGesture.values().map { gesture -> getString(gesture.title) }.toTypedArray()
				it.summaryProvider = Preference.SummaryProvider<ListPreference> { pref ->
					"${pref.entry ?: ""}\n${getString(R.string.preferences_create_gesture_hint)}"
				}
			}

		preferenceScreen.findPreference<ListPreference>(preferences.hdrModeKey)?.let {
			it.entryValues = HdrMode.values().map { mode -> mode.value }.toTypedArray()
			it.entries = HdrMode.values().map { mode -> getString(mode.title) }.toTypedArray()
			// Checked once per screen: it asks the display and the codec list.
			val support = getString(if(HdrSupport.isSupported(context)) R.string.preferences_hdr_supported else R.string.preferences_hdr_unsupported)
			it.summaryProvider = Preference.SummaryProvider<ListPreference> { pref ->
				getString(R.string.preferences_hdr_summary, pref.entry ?: getString(HdrMode.default.title), support)
			}
		}

		val registeredHostsPreference = preferenceScreen.findPreference<Preference>("registered_hosts")
		viewModel.registeredHostsCount.observe(this, Observer {
			registeredHostsPreference?.summary = getString(R.string.preferences_registered_hosts_summary, it)
		})

		preferenceScreen.findPreference<Preference>("quality_preset")?.setOnPreferenceClickListener { showQualityPresets(preferences); true }
		preferenceScreen.findPreference<Preference>(getString(R.string.preferences_touch_mapping_edit_key))?.setOnPreferenceClickListener {
			startActivity(Intent(context, TouchMappingEditorActivity::class.java)); true
		}
		preferenceScreen.findPreference<Preference>(getString(R.string.preferences_export_settings_key))?.setOnPreferenceClickListener { exportSettings(); true }
		preferenceScreen.findPreference<Preference>(getString(R.string.preferences_import_settings_key))?.setOnPreferenceClickListener { importSettings(); true }
	}
		
	override fun onDestroy()
	{
		super.onDestroy()
		disposable.dispose()
	}

	override fun getTitle(resources: Resources): String = resources.getString(R.string.title_settings)

	private fun showQualityPresets(preferences: Preferences)
	{
		val activity = activity ?: return
		val presets = Preferences.QualityPreset.values()
		MaterialAlertDialogBuilder(activity)
			.setTitle(R.string.preferences_quality_preset_title)
			.setItems(presets.map { getString(it.title) }.toTypedArray()) { _, which ->
				preferences.apply(presets[which])
				// The rows read the store when they are built.
				activity.recreate()
			}
			.show()
	}

	private fun exportSettings()
	{
		val activity = activity ?: return
		MaterialAlertDialogBuilder(activity)
			.setMessage(R.string.alert_message_export_warning)
			.setPositiveButton(R.string.action_export_settings) { _, _ ->
				exportDisposable.clear()
				exportAndShareAllSettings(activity).addTo(exportDisposable)
			}
			.setNegativeButton(R.string.action_import_cancel, null)
			.show()
	}

	private fun importSettings()
	{
		val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
			addCategory(Intent.CATEGORY_OPENABLE)
			type = "application/json"
		}
		pickSettings.launch(intent)
	}
}
