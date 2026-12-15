// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.common

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.lib.Codec
import com.gameblabla.chiaki.lib.ConnectVideoProfile
import com.gameblabla.chiaki.lib.VideoFPSPreset
import com.gameblabla.chiaki.lib.VideoResolutionPreset
import io.reactivex.Observable
import io.reactivex.subjects.BehaviorSubject
import kotlin.math.max
import kotlin.math.min

class Preferences(context: Context)
{
	enum class Resolution(val value: String, @StringRes val title: Int, val preset: VideoResolutionPreset)
	{
		RES_360P("360p", R.string.preferences_resolution_title_360p, VideoResolutionPreset.RES_360P),
		RES_540P("540p", R.string.preferences_resolution_title_540p, VideoResolutionPreset.RES_540P),
		RES_720P("720p", R.string.preferences_resolution_title_720p, VideoResolutionPreset.RES_720P),
		RES_1080P("1080p", R.string.preferences_resolution_title_1080p, VideoResolutionPreset.RES_1080P),
	}

	enum class FPS(val value: String, @StringRes val title: Int, val preset: VideoFPSPreset)
	{
		FPS_30("30", R.string.preferences_fps_title_30, VideoFPSPreset.FPS_30),
		FPS_60("60", R.string.preferences_fps_title_60, VideoFPSPreset.FPS_60)
	}

	enum class QualityPreset(@StringRes val title: Int, val resolution: Resolution, val fps: FPS, val bitrate: Int?)
	{
		DEFAULT(R.string.quality_preset_default, Resolution.RES_720P, FPS.FPS_60, null),
		PERFORMANCE(R.string.quality_preset_performance, Resolution.RES_720P, FPS.FPS_60, 10000),
		BALANCED(R.string.quality_preset_balanced, Resolution.RES_1080P, FPS.FPS_60, 15000),
		QUALITY(R.string.quality_preset_quality, Resolution.RES_1080P, FPS.FPS_60, 30000)
	}

	fun apply(preset: QualityPreset)
	{
		resolution = preset.resolution
		fps = preset.fps
		bitrate = preset.bitrate
	}

	enum class Codec(val value: String, @StringRes val title: Int, val codec: com.gameblabla.chiaki.lib.Codec)
	{
		CODEC_H264("h264", R.string.preferences_codec_title_h264, com.gameblabla.chiaki.lib.Codec.CODEC_H264),
		CODEC_H265("h265", R.string.preferences_codec_title_h265, com.gameblabla.chiaki.lib.Codec.CODEC_H265)
	}

	companion object
	{
		val resolutionDefault = Resolution.RES_720P
		val resolutionAll = Resolution.values()
		val fpsDefault = FPS.FPS_60
		val fpsAll = FPS.values()
		val codecDefault = Codec.CODEC_H265
		val codecAll = Codec.values()
		private const val LEGACY_CODEC_H265_HDR = "h265_hdr"
		private const val STATS_DETAILED_KEY = "stats_detailed"
	}

	private val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

	// The activity needs to react to a change while a session is running; the default
	// preferences object is kept private so it does not leak to every caller.
	fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
		sharedPreferences.registerOnSharedPreferenceChangeListener(listener)

	fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
		sharedPreferences.unregisterOnSharedPreferenceChangeListener(listener)
	private val sharedPreferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		when(key)
		{
			resolutionKey -> bitrateAutoSubject.onNext(bitrateAuto)
		}
	}.also { sharedPreferences.registerOnSharedPreferenceChangeListener(it) }

	private val resources = context.resources
	// For the HDR capability check; the application context outlives any screen.
	private val appContext: Context = context.applicationContext ?: context

	// The bitrate used to be a text field and therefore a String; a slider stores
	// an Int under the same key and reading the wrong type throws. Convert before
	// anything else touches it.
	init
	{
		val raw = sharedPreferences.all[bitrateKey]
		if(raw is String)
			sharedPreferences.edit().putInt(bitrateKey, raw.toIntOrNull()?.let { validateBitrate(it) } ?: 0).apply()
	}

	// Up to 1.6.2 HDR was a codec of its own ("H265 HDR"). Store it as H265 plus HDR on
	// Auto once, so changing the codec later does not lose the HDR choice.
	init
	{
		val codecRaw = resources.getString(R.string.preferences_codec_key)
		if(sharedPreferences.getString(codecRaw, null) == LEGACY_CODEC_H265_HDR)
		{
			val hdrRaw = resources.getString(R.string.preferences_hdr_key)
			val edit = sharedPreferences.edit().putString(codecRaw, Codec.CODEC_H265.value)
			if(!sharedPreferences.contains(hdrRaw))
				edit.putString(hdrRaw, HdrMode.AUTO.value)
			edit.apply()
		}
	}

	val discoveryEnabledKey get() = resources.getString(R.string.preferences_discovery_enabled_key)
	var discoveryEnabled
		get() = sharedPreferences.getBoolean(discoveryEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(discoveryEnabledKey, value).apply() }

	// Discovery follows the local network (restart on change, subnet broadcast).
	val discoveryFollowNetworkKey get() = resources.getString(R.string.preferences_discovery_follow_network_key)
	var discoveryFollowNetwork
		get() = sharedPreferences.getBoolean(discoveryFollowNetworkKey, true)
		set(value) { sharedPreferences.edit().putBoolean(discoveryFollowNetworkKey, value).apply() }

	val onScreenControlsEnabledKey get() = resources.getString(R.string.preferences_on_screen_controls_enabled_key)
	var onScreenControlsEnabled
		get() = sharedPreferences.getBoolean(onScreenControlsEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(onScreenControlsEnabledKey, value).apply() }

	val touchpadOnlyEnabledKey get() = resources.getString(R.string.preferences_touchpad_only_enabled_key)
	var touchpadOnlyEnabled
		get() = sharedPreferences.getBoolean(touchpadOnlyEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(touchpadOnlyEnabledKey, value).apply() }

	val rumbleEnabledKey get() = resources.getString(R.string.preferences_rumble_enabled_key)
	var rumbleEnabled
		get() = sharedPreferences.getBoolean(rumbleEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(rumbleEnabledKey, value).apply() }

	val motionEnabledKey get() = resources.getString(R.string.preferences_motion_enabled_key)
	var motionEnabled
		get() = sharedPreferences.getBoolean(motionEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(motionEnabledKey, value).apply() }

	val buttonHapticEnabledKey get() = resources.getString(R.string.preferences_button_haptic_enabled_key)
	var buttonHapticEnabled
		get() = sharedPreferences.getBoolean(buttonHapticEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(buttonHapticEnabledKey, value).apply() }

	val logVerboseKey get() = resources.getString(R.string.preferences_log_verbose_key)
	var logVerbose
		get() = sharedPreferences.getBoolean(logVerboseKey, false)
		set(value) { sharedPreferences.edit().putBoolean(logVerboseKey, value).apply() }

	val swapCrossMoonKey get() = resources.getString(R.string.preferences_swap_cross_moon_key)
	var swapCrossMoon
		get() = sharedPreferences.getBoolean(swapCrossMoonKey, false)
		set(value) { sharedPreferences.edit().putBoolean(swapCrossMoonKey, value).apply() }

	val rumbleStrengthKey get() = resources.getString(R.string.preferences_rumble_strength_key)
	var rumbleStrength
		get() = sharedPreferences.getInt(rumbleStrengthKey, 100).coerceIn(0, 150)
		set(value) { sharedPreferences.edit().putInt(rumbleStrengthKey, value.coerceIn(0, 150)).apply() }

	// Diagnostics: the master switch has to be on AND the value above zero. Two keys,
	// on purpose: an app that damages its own video because a slider was left at 40 is
	// a bug nobody would forgive.
	val diagnosticsEnabledKey get() = resources.getString(R.string.preferences_diagnostics_enabled_key)
	var diagnosticsEnabled
		get() = sharedPreferences.getBoolean(diagnosticsEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(diagnosticsEnabledKey, value).apply() }

	// Effective value: the simulation only happens when the master switch allows it.
	val artificialLossActiveEveryN get() = if(diagnosticsEnabled) artificialLossEveryN else 0

	// 0 disables it, N drops one in every N video packets.
	val artificialLossKey get() = resources.getString(R.string.preferences_artificial_loss_key)
	var artificialLossEveryN
		get() = sharedPreferences.getInt(artificialLossKey, 0).coerceIn(0, 200)
		set(value) { sharedPreferences.edit().putInt(artificialLossKey, value.coerceIn(0, 200)).apply() }

	// How a damaged picture is handled; the values mirror ChiakiLossMode.
	val videoLossModeKey get() = resources.getString(R.string.preferences_video_loss_mode_key)
	var videoLossMode
		get() = sharedPreferences.getString(videoLossModeKey, "repair") ?: "repair"
		set(value) { sharedPreferences.edit().putString(videoLossModeKey, value).apply() }
	val videoLossModeNative get() = when(videoLossMode)
	{
		"show" -> 0
		"freeze" -> 2
		else -> 1
	}

	// Off falls back to the pre-1.6.2 history packets. Read when a stream starts.
	val reliableControllerEventsKey get() = resources.getString(R.string.preferences_reliable_controller_events_key)
	var reliableControllerEvents
		get() = sharedPreferences.getBoolean(reliableControllerEventsKey, true)
		set(value) { sharedPreferences.edit().putBoolean(reliableControllerEventsKey, value).apply() }

	val hiddenPsEnabledKey get() = resources.getString(R.string.preferences_hidden_ps_enabled_key)
	var hiddenPsEnabled
		get() = sharedPreferences.getBoolean(hiddenPsEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(hiddenPsEnabledKey, value).apply() }

	val hiddenPsPositionKey get() = resources.getString(R.string.preferences_hidden_ps_position_key)
	var hiddenPsPosition
		get() = sharedPreferences.getString(hiddenPsPositionKey, "top_center") ?: "top_center"
		set(value) { sharedPreferences.edit().putString(hiddenPsPositionKey, value).apply() }

	val hiddenPsVisibilityKey get() = resources.getString(R.string.preferences_hidden_ps_visibility_key)
	var hiddenPsVisibility
		get() = sharedPreferences.getString(hiddenPsVisibilityKey, "never") ?: "never"
		set(value) { sharedPreferences.edit().putString(hiddenPsVisibilityKey, value).apply() }

	val hiddenPsSizeKey get() = resources.getString(R.string.preferences_hidden_ps_size_key)
	var hiddenPsSize
		get() = sharedPreferences.getInt(hiddenPsSizeKey, 72).coerceIn(48, 120)
		set(value) { sharedPreferences.edit().putInt(hiddenPsSizeKey, value.coerceIn(48, 120)).apply() }

	val autoConnectEnabledKey get() = resources.getString(R.string.preferences_auto_connect_enabled_key)
	var autoConnectEnabled
		get() = sharedPreferences.getBoolean(autoConnectEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(autoConnectEnabledKey, value).apply() }

	// Which console to open when more than one is registered; -1 means none chosen.
	val autoConnectHostIdKey get() = resources.getString(R.string.preferences_auto_connect_host_id_key)
	var autoConnectHostId
		get() = sharedPreferences.getLong(autoConnectHostIdKey, -1L)
		set(value) { sharedPreferences.edit().putLong(autoConnectHostIdKey, value).apply() }

	val touchpadOverlayKey get() = resources.getString(R.string.preferences_touchpad_overlay_key)
	var touchpadOverlay
		get() = sharedPreferences.getString(touchpadOverlayKey, "while_touch") ?: "while_touch"
		set(value) { sharedPreferences.edit().putString(touchpadOverlayKey, value).apply() }

	val touchpadZoneTintKey get() = resources.getString(R.string.preferences_touchpad_zone_tint_key)
	var touchpadZoneTint
		get() = sharedPreferences.getBoolean(touchpadZoneTintKey, false)
		set(value) { sharedPreferences.edit().putBoolean(touchpadZoneTintKey, value).apply() }

	val statsAtBottomKey get() = resources.getString(R.string.preferences_stats_at_bottom_key)
	var statsAtBottom
		get() = sharedPreferences.getBoolean(statsAtBottomKey, false)
		set(value) { sharedPreferences.edit().putBoolean(statsAtBottomKey, value).apply() }

	// Full statistics (resolution, codec and the numbers on two lines) instead of the
	// compact line. Chosen from the stream overlay, so it has no row in Settings.
	var statsDetailed
		get() = sharedPreferences.getBoolean(STATS_DETAILED_KEY, false)
		set(value) { sharedPreferences.edit().putBoolean(STATS_DETAILED_KEY, value).apply() }

	// The PS button opens the stream overlay, which has its own PS button for the console.
	val psOpensOverlayKey get() = resources.getString(R.string.preferences_ps_overlay_key)
	var psOpensOverlay
		get() = sharedPreferences.getBoolean(psOpensOverlayKey, false)
		set(value) { sharedPreferences.edit().putBoolean(psOpensOverlayKey, value).apply() }

	val statsEnabledKey get() = resources.getString(R.string.preferences_stats_enabled_key)
	var statsEnabled
		get() = sharedPreferences.getBoolean(statsEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(statsEnabledKey, value).apply() }

	val psComboEnabledKey get() = resources.getString(R.string.preferences_ps_combo_enabled_key)
	var psComboEnabled
		get() = sharedPreferences.getBoolean(psComboEnabledKey, true)
		set(value) { sharedPreferences.edit().putBoolean(psComboEnabledKey, value).apply() }

	val resolutionKey get() = resources.getString(R.string.preferences_resolution_key)
	var resolution
		get() = sharedPreferences.getString(resolutionKey, resolutionDefault.value)?.let { value ->
			Resolution.values().firstOrNull { it.value == value }
		} ?: resolutionDefault
		set(value) { sharedPreferences.edit().putString(resolutionKey, value.value).apply() }

	val fpsKey get() = resources.getString(R.string.preferences_fps_key)
	var fps
		get() = sharedPreferences.getString(fpsKey, fpsDefault.value)?.let { value ->
			FPS.values().firstOrNull { it.value == value }
		}  ?: fpsDefault
		set(value) { sharedPreferences.edit().putString(fpsKey, value.value).apply() }

	// The console caps this itself; 100 Mbit is only an upper bound for the UI.
	fun validateBitrate(bitrate: Int) = max(2000, min(100000, bitrate))
	val bitrateKey get() = resources.getString(R.string.preferences_bitrate_key)
	var bitrate
		get() = sharedPreferences.getInt(bitrateKey, 0).let { if(it == 0) null else validateBitrate(it) }
		set(value) { sharedPreferences.edit().putInt(bitrateKey, if(value != null) validateBitrate(value) else 0).apply() }
	val bitrateAuto get() = videoProfileDefaultBitrate.bitrate
	private val bitrateAutoSubject by lazy { BehaviorSubject.createDefault(bitrateAuto) }
	val bitrateAutoObservable: Observable<Int> get() = bitrateAutoSubject

	val codecKey get() = resources.getString(R.string.preferences_codec_key)
	var codec
		get() = sharedPreferences.getString(codecKey, codecDefault.value)?.let { value ->
			// Up to 1.6.2 HDR was a codec of its own; it is now H265 plus the HDR setting.
			if(value == LEGACY_CODEC_H265_HDR)
				Codec.CODEC_H265
			else
				Codec.values().firstOrNull { it.value == value }
		}  ?: codecDefault
		set(value) { sharedPreferences.edit().putString(codecKey, value.value).apply() }

	// FSR 1 upscaling on the way to the screen; read when a stream opens.
	val fsrEnabledKey get() = resources.getString(R.string.preferences_fsr_key)
	var fsrEnabled
		get() = sharedPreferences.getBoolean(fsrEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(fsrEnabledKey, value).apply() }

	// RCAS strength in tenths of a stop: 0 sharpest, 20 is a quarter of that.
	val fsrSharpnessKey get() = resources.getString(R.string.preferences_fsr_sharpness_key)
	var fsrSharpness
		get() = sharedPreferences.getInt(fsrSharpnessKey, 2).coerceIn(0, 20)
		set(value) { sharedPreferences.edit().putInt(fsrSharpnessKey, value.coerceIn(0, 20)).apply() }

	// Save a local copy when the Create button takes a console screenshot; read live.
	val screenshotEnabledKey get() = resources.getString(R.string.preferences_screenshot_key)
	var screenshotEnabled
		get() = sharedPreferences.getBoolean(screenshotEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(screenshotEnabledKey, value).apply() }

	val screenshotModeKey get() = resources.getString(R.string.preferences_screenshot_mode_key)
	var screenshotMode: String
		get() = sharedPreferences.getString(screenshotModeKey, "hold") ?: "hold"
		set(value) { sharedPreferences.edit().putString(screenshotModeKey, value).apply() }

	val touchMappingEnabledKey get() = resources.getString(R.string.preferences_touch_mapping_enabled_key)
	var touchMappingEnabled
		get() = sharedPreferences.getBoolean(touchMappingEnabledKey, false)
		set(value) { sharedPreferences.edit().putBoolean(touchMappingEnabledKey, value).apply() }

	// Button in the stream menu that reconnects with HDR on or off for that stream only.
	val hdrStreamButtonKey get() = resources.getString(R.string.preferences_hdr_button_key)
	var hdrStreamButton
		get() = sharedPreferences.getBoolean(hdrStreamButtonKey, true)
		set(value) { sharedPreferences.edit().putBoolean(hdrStreamButtonKey, value).apply() }

	// The capture buttons of the stream overlay (PS5): which Create gesture each one
	// sends. The defaults are the console's standard shortcuts (hold = screenshot,
	// double press = recent gameplay).
	val overlayScreenshotGestureKey get() = resources.getString(R.string.preferences_overlay_screenshot_gesture_key)
	var overlayScreenshotGesture
		get() = CreateGesture.fromValue(sharedPreferences.getString(overlayScreenshotGestureKey, null)) ?: CreateGesture.HOLD
		set(value) { sharedPreferences.edit().putString(overlayScreenshotGestureKey, value.value).apply() }

	val overlayClipGestureKey get() = resources.getString(R.string.preferences_overlay_clip_gesture_key)
	var overlayClipGesture
		get() = CreateGesture.fromValue(sharedPreferences.getString(overlayClipGestureKey, null)) ?: CreateGesture.DOUBLE
		set(value) { sharedPreferences.edit().putString(overlayClipGestureKey, value.value).apply() }

	val hdrModeKey get() = resources.getString(R.string.preferences_hdr_key)
	var hdrMode: HdrMode
		get() = HdrMode.fromValue(sharedPreferences.getString(hdrModeKey, null))
			// whoever had picked the old "H265 HDR" codec keeps asking for HDR where it can be shown
			?: if(sharedPreferences.getString(codecKey, null) == LEGACY_CODEC_H265_HDR) HdrMode.AUTO else HdrMode.default
		set(value) { sharedPreferences.edit().putString(hdrModeKey, value.value).apply() }

	private val videoProfileDefaultBitrate get() = ConnectVideoProfile.preset(resolution.preset, fps.preset, codec.codec)

	/**
	 * The profile to connect with. The codec includes the HDR decision, which depends on
	 * the console (PS4 never) and on this screen; it is fixed for the whole session.
	 */
	fun videoProfile(ps5: Boolean): ConnectVideoProfile = videoProfileDefaultBitrate.let {
		val bitrate = bitrate
		val withBitrate = if(bitrate == null) it else it.copy(bitrate = bitrate)
		val mode = hdrMode
		val supported = mode == HdrMode.AUTO && HdrSupport.isSupported(appContext)
		withBitrate.copy(codec = HdrPolicy.effectiveCodec(withBitrate.codec, mode, ps5, supported))
	}
}
