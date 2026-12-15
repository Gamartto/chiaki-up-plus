// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.stream

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.AlertDialog
import android.graphics.Matrix
import android.net.wifi.WifiManager
import android.os.*
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.EditText
import android.widget.Toast
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.gameblabla.chiaki.common.ext.cutoutInsets
import com.gameblabla.chiaki.common.ext.cutoutAndBarInsets
import androidx.core.view.ViewCompat
import androidx.core.graphics.Insets
import androidx.core.content.IntentCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.common.Preferences
import com.gameblabla.chiaki.common.ext.viewModelFactory
import com.gameblabla.chiaki.databinding.ActivityStreamBinding
import com.gameblabla.chiaki.lib.ConnectInfo
import com.gameblabla.chiaki.lib.ConnectVideoProfile
import com.gameblabla.chiaki.session.*
import com.gameblabla.chiaki.touchcontrols.DefaultTouchControlsFragment
import com.gameblabla.chiaki.touchcontrols.HiddenPsGeometry
import com.gameblabla.chiaki.touchcontrols.HiddenPsHotspotView
import com.gameblabla.chiaki.touchcontrols.TouchControlsFragment
import com.gameblabla.chiaki.touchcontrols.TouchpadOnlyFragment
import com.gameblabla.chiaki.touchcontrols.TouchProfileStore
import io.reactivex.disposables.CompositeDisposable
import java.util.Locale
import io.reactivex.rxkotlin.addTo
import kotlin.math.min

private sealed class DialogContents
private object StreamQuitDialog: DialogContents()
private object CreateErrorDialog: DialogContents()
private object PinRequestDialog: DialogContents()

class StreamActivity : AppCompatActivity(), View.OnSystemUiVisibilityChangeListener
{
	companion object
	{
		const val EXTRA_CONNECT_INFO = "connect_info"
		// The console's name, for the title of the stream overlay.
		const val EXTRA_HOST_NAME = "host_name"
		private const val HIDE_UI_TIMEOUT_MS = 2000L
		private const val OVERLAY_LONG_PRESS_MS = 500L
		private const val RP_IN_USE_MAX_RETRIES = 4
		private const val RP_IN_USE_RETRY_MS = 2500L
		private const val SESSION_RELEASE_GRACE_MS = 2500L
		private const val VIDEO_WATCHDOG_MS = 8000L
	}

	private lateinit var viewModel: StreamViewModel
	private lateinit var binding: ActivityStreamBinding

	private val uiVisibilityHandler = Handler(Looper.getMainLooper())

	override fun onCreate(savedInstanceState: Bundle?)
	{
		// No saved state on purpose: restored fragments would attach inside
		// super.onCreate(), before the view model they need exists. The layout
		// creates them again, and the session lives in the view model.
		super.onCreate(null)
		supportFragmentManager.addFragmentOnAttachListener { _, fragment -> onControlsFragment(fragment) }

		// The video profile is read here rather than trusted from the intent: it is
		// the one in Settings (a bitrate change in the stream saves it there too).
		val connectInfo = IntentCompat.getParcelableExtra(intent, EXTRA_CONNECT_INFO, ConnectInfo::class.java)?.let {
			it.copy(videoProfile = Preferences(this).videoProfile(it.ps5))
		}
		if(connectInfo == null)
		{
			finish()
			return
		}

		viewModel = ViewModelProvider(this, viewModelFactory {
			StreamViewModel(application, connectInfo)
		})[StreamViewModel::class.java]

		viewModel.input.observe(this)
		viewModel.input.statsToggleCallback = {
			viewModel.setStatsEnabled(!(viewModel.statsEnabled.value ?: false))
		}
		viewModel.input.shareButtonCallback = { pressed ->
			// Input arrives on the main thread, but keep it there if a source ever changes.
			if(Looper.myLooper() == Looper.getMainLooper())
				onShareButton(pressed)
			else
				screenshotHandler.post { onShareButton(pressed) }
		}

		binding = ActivityStreamBinding.inflate(layoutInflater)
		setContentView(binding.root)
		window.decorView.setOnSystemUiVisibilityChangeListener(this)

		viewModel.onScreenControlsEnabled.observe(this, Observer {
			if(binding.onScreenControlsSwitch.isChecked != it)
				binding.onScreenControlsSwitch.isChecked = it
			if(binding.onScreenControlsSwitch.isChecked)
				binding.touchpadOnlySwitch.isChecked = false
		})
		binding.onScreenControlsSwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.setOnScreenControlsEnabled(isChecked)
			applyTouchMapping()
		}

		// Touch mapping: the controls container turns zone touches into buttons.
		binding.controlsContainer.controllerState
			.subscribe { viewModel.input.touchMappingState = it }
			.addTo(controlsDisposable)
		binding.touchMappingButton.setOnClickListener { showTouchMappingDialog() }
		setupOverlay()
		applyTouchMapping()

		viewModel.touchpadOnlyEnabled.observe(this, Observer {
			if(binding.touchpadOnlySwitch.isChecked != it)
				binding.touchpadOnlySwitch.isChecked = it
			if(binding.touchpadOnlySwitch.isChecked)
				binding.onScreenControlsSwitch.isChecked = false
		})
		binding.touchpadOnlySwitch.setOnCheckedChangeListener { _, isChecked ->
			viewModel.setTouchpadOnlyEnabled(isChecked)
		}

		// The simulation is worth nothing if changing it forces a reconnect: apply it to
		// the running session as soon as the slider moves.
		lossSimulationListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
			if(key == Preferences(this).artificialLossKey || key == Preferences(this).diagnosticsEnabledKey)
			{
				viewModel.session.setArtificialLoss(Preferences(this).artificialLossActiveEveryN)
				if(Preferences(this).diagnosticsEnabled)
					viewModel.setStatsEnabled(true)
			}
		}
		Preferences(this).registerListener(lossSimulationListener!!)
		// The mode may have changed in Settings while this screen kept its ViewModel.
		viewModel.session.setLossMode(Preferences(this).videoLossModeNative)

		// A diagnostic session shows its own numbers: if the loss simulation is armed,
		// the statistics come up without the L1 + R1 + Start combination, so the build
		// answers on screen instead of in a log file.
		if(Preferences(this).artificialLossActiveEveryN > 0)
			viewModel.setStatsEnabled(true)

		viewModel.statsEnabled.observe(this, Observer {
			binding.statsText.visibility = if(it) View.VISIBLE else View.GONE
			if(it)
				applyStatsPosition()
			updateStatsButton()
			refreshStatsPolling()
		})
		// Off → compact → full → off.
		binding.statsButton.setOnClickListener {
			val preferences = Preferences(this)
			when
			{
				viewModel.statsEnabled.value != true -> { preferences.statsDetailed = false; viewModel.setStatsEnabled(true) }
				!preferences.statsDetailed -> { preferences.statsDetailed = true; updateStatsButton() }
				else -> viewModel.setStatsEnabled(false)
			}
		}

		binding.displayModeToggle.addOnButtonCheckedListener { _, _, _ ->
			adjustStreamViewAspect()
		}

		//viewModel.session.attachToTextureView(textureView)
		viewModel.session.attachToSurfaceView(binding.surfaceView)
		viewModel.session.state.observe(this, Observer { this.stateChanged(it) })
		adjustStreamViewAspect()

		setupInsets()
		setupHiddenPsHotspot()
		binding.psButtonButton.setOnClickListener { showHiddenPsDialog() }
		updateBitrateButton()
		binding.bitrateButton.setOnClickListener { showBitrateDialog() }
		updateHdrButton()
		binding.hdrButton.setOnClickListener { toggleHdr() }

		viewModel.session.keyboardState.observe(this, Observer { text ->
			if(text == null)
			{
				keyboardDialog?.dismiss()
				keyboardDialog = null
			}
			else
				showKeyboardDialog(text)
		})

		val rumblePreferences = Preferences(this)
		rumble = Rumble(this)
		if(rumblePreferences.rumbleEnabled)
		{
			// Strength is a percentage so 0 equals off and 150 exaggerates the motor.
			val strength = rumblePreferences.rumbleStrength
			viewModel.session.rumbleState.observe(this, Observer {
				rumble.play(it.left.toInt() * strength / 100, it.right.toInt() * strength / 100)
			})
		}
	}

	// In-stream statistics: video bitrate and frame rate come from the decoder
	// counters, packet loss from the lib. All four values are cumulative, so the
	// overlay shows the delta against the previous sample.
	private var keyboardDialog: androidx.appcompat.app.AlertDialog? = null
	private var keyboardEditText: EditText? = null
	private var applyingRemoteText = false
	private lateinit var rumble: Rumble
	private var wifiLock: WifiManager.WifiLock? = null
	private val watchdogHandler = Handler(Looper.getMainLooper())
	private val videoWatchdog = Runnable { checkVideoArrived() }

	// A reconnect right after dropping a session is refused with RP_IN_USE while
	// the console finishes releasing it, so retry quietly before showing the dialog.
	private var rpInUseRetries = 0
	private val reconnectHandler = Handler(Looper.getMainLooper())
	private var lossSimulationListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
	private var statsPolling = false
	private val statsHandler = Handler(Looper.getMainLooper())
	private var statsLastSample = 0L
	private var statsLastBytes = 0L
	private var statsLastReceived = 0L
	private var statsLastLost = 0L

	private val statsRunnable = object : Runnable
	{
		override fun run()
		{
			updateStats()
			statsHandler.postDelayed(this, 1000)
		}
	}

	// The console asks for text and we forward whatever is typed, live. Accepting
	// closes the console-side field; cancelling rejects it there too.
	private fun showKeyboardDialog(initial: String)
	{
		val open = keyboardEditText
		if(keyboardDialog != null && open != null)
		{
			// The console changed the text while the dialog is up.
			if(open.text.toString() != initial)
			{
				applyingRemoteText = true
				open.setText(initial)
				open.setSelection(open.text.length)
				applyingRemoteText = false
			}
			return
		}

		val editText = EditText(this).apply {
			setText(initial)
			setSelection(initial.length)
			hint = getString(R.string.stream_keyboard_hint)
		}

		val dlg = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stream_keyboard_title)
			.setView(editText)
			.setPositiveButton(android.R.string.ok) { _, _ -> viewModel.session.keyboardAccept() }
			.setNegativeButton(android.R.string.cancel) { _, _ -> viewModel.session.keyboardReject() }
			// Back button or a tap outside: close the field on the console too.
			.setOnCancelListener { viewModel.session.keyboardReject() }
			.setOnDismissListener {
				keyboardDialog = null
				keyboardEditText = null
			}
			.create()

		editText.addTextChangedListener(object : TextWatcher
		{
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { }
			override fun afterTextChanged(s: Editable?)
			{
				if(!applyingRemoteText)
					viewModel.session.keyboardText(s?.toString() ?: "")
			}
		})

		keyboardDialog = dlg
		keyboardEditText = editText
		dlg.show()
	}

	// The video fills the screen, cutout included. Everything meant to be read or
	// touched stays clear of it.
	private fun setupInsets()
	{
		ViewCompat.setOnApplyWindowInsetsListener(binding.overlay) { view, insets ->
			val safe = insets.cutoutAndBarInsets()
			view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
			insets
		}
		ViewCompat.setOnApplyWindowInsetsListener(binding.controlsContainer) { view, insets ->
			val safe = insets.cutoutInsets()
			view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
			if(safe != cutout)
			{
				cutout = safe
				// Changes layout parameters, which has to wait for this pass to end.
				view.post {
					applyStatsPosition()
					setupHiddenPsHotspot()
				}
			}
			insets
		}
	}

	// The hotspot is laid out by the view itself from the radius and position, so
	// here it is only wired to the same tap the Start + Select combo produces.
	private fun setupHiddenPsHotspot()
	{
		val preferences = Preferences(this)
		val hotspot = binding.hiddenPsHotspot
		hotspotFits = false
		if(!preferences.hiddenPsEnabled)
		{
			hotspot.visibility = View.GONE
			return
		}
		val density = resources.displayMetrics.density
		// The view's own size is the truth when it is already laid out; the display
		// metrics are the fallback for the first pass. They can differ in split
		// screen or with insets.
		val widthPx = (if(binding.mainStreamLayout.width > 0) binding.mainStreamLayout.width.toFloat()
			else resources.displayMetrics.widthPixels.toFloat()) - cutout.left - cutout.right
		val heightPx = (if(binding.mainStreamLayout.height > 0) binding.mainStreamLayout.height.toFloat()
			else resources.displayMetrics.heightPixels.toFloat()) - cutout.top - cutout.bottom
		(hotspot.layoutParams as? FrameLayout.LayoutParams)?.setMargins(cutout.left, cutout.top, cutout.right, cutout.bottom)
		// The pad is inset from the edges, so a big hotspot could grow into it and
		// steal its touches. The radius is capped by that free gap.
		val freeGap = HiddenPsGeometry.maxRadiusPx(
			widthPx, heightPx, HiddenPsGeometry.PAD_SIDE_MARGIN_DP * density, density
		)
		val requested = preferences.hiddenPsSize * density
		if(freeGap <= 0f)
		{
			// No room at all (the pad fills the screen, e.g. ultrawide). A button
			// that had to overlap the pad would steal its touches, so the feature
			// stays off rather than half-working.
			hotspot.visibility = View.GONE
			return
		}
		hotspotFits = true
		hotspot.radiusPx = minOf(requested, freeGap)
		hotspot.position = when(preferences.hiddenPsPosition)
		{
			"top_left" -> HiddenPsHotspotView.Position.TOP_LEFT
			"top_right" -> HiddenPsHotspotView.Position.TOP_RIGHT
			"bottom_left" -> HiddenPsHotspotView.Position.BOTTOM_LEFT
			"bottom_center" -> HiddenPsHotspotView.Position.BOTTOM_CENTER
			"bottom_right" -> HiddenPsHotspotView.Position.BOTTOM_RIGHT
			else -> HiddenPsHotspotView.Position.TOP_CENTER
		}
		hotspot.visibilityMode = when(preferences.hiddenPsVisibility)
		{
			"always" -> HiddenPsHotspotView.Visibility.ALWAYS
			"while_press" -> HiddenPsHotspotView.Visibility.ON_PRESS
			else -> HiddenPsHotspotView.Visibility.NEVER
		}
		// The console's PS, like the on-screen controls' one; the overlay is a swipe away.
		hotspot.onTrigger = { viewModel.session.input.sendPsTap() }
		hotspot.visibility = if(overlayShown) View.GONE else View.VISIBLE
		hotspot.requestLayout()
	}

	private var cutout = Insets.NONE
	private var overlayShown = false
	private var hotspotFits = false

	private val hiddenPsPositions = arrayOf(
		"top_left", "top_center", "top_right",
		"bottom_left", "bottom_center", "bottom_right"
	)

	private val hiddenPsVisibilities = arrayOf("never", "always", "while_press")

	private val hiddenPsVisibilityLabels get() = resources.getStringArray(R.array.hidden_ps_visibility_entries)
	private val hiddenPsPositionLabels get() = resources.getStringArray(R.array.hidden_ps_position_entries)

	// Reachable from the overlay so the button can be moved or shown without
	// leaving the session.
	private fun showHiddenPsDialog()
	{
		val preferences = Preferences(this)
		val density = resources.displayMetrics.density
		val padding = (20 * density).toInt()

		val enabledSwitch = com.google.android.material.switchmaterial.SwitchMaterial(this).apply {
			text = getString(R.string.stream_ps_enabled)
			isChecked = preferences.hiddenPsEnabled
		}
		val positionLabel = TextView(this).apply {
			text = getString(R.string.stream_ps_position)
			setPadding(0, padding / 2, 0, 0)
		}
		val spinner = android.widget.Spinner(this).apply {
			adapter = android.widget.ArrayAdapter(this@StreamActivity,
				android.R.layout.simple_spinner_dropdown_item, hiddenPsPositionLabels)
			setSelection(hiddenPsPositions.indexOf(preferences.hiddenPsPosition).coerceAtLeast(0))
			isEnabled = enabledSwitch.isChecked
			// Applies as soon as it is picked: moving the button is a live tweak,
			// not a form to submit.
			onItemSelectedListener = object: android.widget.AdapterView.OnItemSelectedListener
			{
				override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long)
				{
					preferences.hiddenPsPosition = hiddenPsPositions.getOrElse(position) { "top_center" }
					setupHiddenPsHotspot()
				}
				override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { }
			}
		}

		val visibilityLabel = TextView(this).apply {
			text = getString(R.string.stream_ps_visibility)
			setPadding(0, padding / 2, 0, 0)
		}
		val visibilitySpinner = android.widget.Spinner(this).apply {
			adapter = android.widget.ArrayAdapter(this@StreamActivity,
				android.R.layout.simple_spinner_dropdown_item, hiddenPsVisibilityLabels)
			setSelection(hiddenPsVisibilities.indexOf(preferences.hiddenPsVisibility).coerceAtLeast(0))
			isEnabled = enabledSwitch.isChecked
		}
		val sizeLabel = TextView(this).apply {
			text = getString(R.string.stream_ps_size, preferences.hiddenPsSize)
			setPadding(0, padding / 2, 0, 0)
		}
		val sizeSlider = Slider(this).apply {
			// Same range as the setting; a large radius is still capped by the room
			// left beside the touchpad.
			valueFrom = 48f
			valueTo = 120f
			stepSize = 1f
			value = preferences.hiddenPsSize.toFloat()
			isEnabled = enabledSwitch.isChecked
			addOnChangeListener { _, value, _ ->
				preferences.hiddenPsSize = value.toInt()
				sizeLabel.text = getString(R.string.stream_ps_size, value.toInt())
				setupHiddenPsHotspot()
			}
		}
		enabledSwitch.setOnCheckedChangeListener { _, checked ->
			preferences.hiddenPsEnabled = checked
			spinner.isEnabled = checked
			visibilitySpinner.isEnabled = checked
			sizeSlider.isEnabled = checked
			setupHiddenPsHotspot()
		}

		visibilitySpinner.onItemSelectedListener = object: android.widget.AdapterView.OnItemSelectedListener
		{
			override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long)
			{
				preferences.hiddenPsVisibility = hiddenPsVisibilities.getOrElse(position) { "never" }
				setupHiddenPsHotspot()
			}
			override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { }
		}

		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(padding, 0, padding, 0)
			addView(enabledSwitch)
			addView(visibilityLabel)
			addView(visibilitySpinner)
			addView(positionLabel)
			addView(spinner)
			addView(sizeLabel)
			addView(sizeSlider)
		}

		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stream_ps_dialog_title)
			// Taller than a handheld in landscape.
			.setView(android.widget.ScrollView(this).apply { addView(container) })
			.setPositiveButton(android.R.string.ok) { _, _ -> }
			.show()
	}

	private fun currentBitrateMbps() = (Preferences(this).bitrate ?: 0) / 1000

	private fun updateBitrateButton()
	{
		val mbps = currentBitrateMbps()
		binding.bitrateButton.text = if(mbps <= 0)
			getString(R.string.stream_bitrate_auto)
		else
			getString(R.string.preferences_bitrate_value_summary, mbps)
	}

	// The bitrate is part of the launch specification, so the only way to change it
	// is to open a new session: save the value and let the activity rebuild, which
	// shuts the current session down and connects again with the new ceiling.
	private fun showBitrateDialog()
	{
		val preferences = Preferences(this)
		val slider = Slider(this).apply {
			valueFrom = 0f
			valueTo = 100f
			// 1 Mbps steps: the settings field accepts any number, and a coarser grid
			// here silently rounded 43 up to 45 the moment the dialog was confirmed.
			stepSize = 1f
			val current = currentBitrateMbps()
			value = if(current <= 0) 0f else current.toFloat().coerceIn(2f, 100f)
		}

		// The setting allows more than the slider shows: OK on an untouched slider
		// must not rewrite it.
		val initial = slider.value

		val valueLabel = TextView(this).apply {
			textSize = 18f
			gravity = Gravity.CENTER_HORIZONTAL
			val density = resources.displayMetrics.density
			setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
		}
		fun describe(mbps: Float) =
			if(mbps <= 0f) getString(R.string.stream_bitrate_auto)
			else getString(R.string.preferences_bitrate_value_summary, mbps.toInt())
		valueLabel.text = describe(slider.value)
		slider.addOnChangeListener { _, value, _ -> valueLabel.text = describe(value) }

		val container = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			val density = resources.displayMetrics.density
			setPadding((20 * density).toInt(), 0, (20 * density).toInt(), 0)
			addView(valueLabel)
			addView(slider)
		}

		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stream_bitrate_dialog_title)
			.setMessage(R.string.stream_bitrate_dialog_hint)
			.setView(container)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				val mbps = slider.value.toInt()
				val newValue = if(mbps <= 0) null else mbps * 1000
				if(slider.value != initial && newValue != preferences.bitrate)
				{
					preferences.bitrate = newValue
					// The overlay button is the only place the current value is
					// visible in the stream; it would otherwise keep showing the
					// old one until the session was reopened.
					updateBitrateButton()
					// Rebuilding the session in place instead of recreating the
					// activity: the ViewModel (and its ConnectInfo) survive a
					// recreate, so that path reopened with the old bitrate and left
					// the screen dead. The console still needs a moment to release
					// the previous session, hence the grace delay.
					// The new profile is stored before waiting: if the screen is paused
					// meanwhile, onResume reconnects with it.
					// A reconnect still waiting (HDR switch, console busy) is replaced.
					reconnectHandler.removeCallbacksAndMessages(null)
					viewModel.session.shutdownForProfile(preferences.videoProfile(viewModel.session.connectInfo.ps5))
					hideOverlay()
					showReconnectCard(if(mbps <= 0) getString(R.string.stream_reconnecting)
						else getString(R.string.stream_bitrate_reconnecting, mbps))
					reconnectHandler.postDelayed({ viewModel.session.resume() }, SESSION_RELEASE_GRACE_MS)
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun updateCaptureButtons()
	{
		val ps5 = viewModel.session.connectInfo.ps5
		val preferences = Preferences(this)
		binding.overlayConsoleScreenshotButton.visibility =
			if(ps5 && preferences.overlayScreenshotGesture != com.gameblabla.chiaki.common.CreateGesture.OFF) View.VISIBLE else View.GONE
		binding.overlayClipButton.visibility =
			if(ps5 && preferences.overlayClipGesture != com.gameblabla.chiaki.common.CreateGesture.OFF) View.VISIBLE else View.GONE
	}

	private fun updateHdrButton()
	{
		val session = viewModel.session
		binding.hdrButton.visibility =
			if(session.connectInfo.ps5 && Preferences(this).hdrStreamButton) View.VISIBLE else View.GONE
		binding.hdrButton.setText(if(session.hdrRequested) R.string.stream_hdr_on else R.string.stream_hdr_off)
	}

	// HDR is part of the launch spec like the bitrate, so switching it means a new
	// session with the other codec. Only this stream changes: the HDR setting stays,
	// and the next stream starts from it again. HDR on asks even if this screen is not
	// HDR10 (Android tone maps it), same as "Always"; off goes back to the codec chosen
	// in the settings.
	private fun toggleHdr()
	{
		val session = viewModel.session
		if(!session.connectInfo.ps5)
			return
		val toHdr = !session.hdrRequested
		val codec = if(toHdr) com.gameblabla.chiaki.lib.Codec.CODEC_H265_HDR else Preferences(this).codec.codec
		// A reconnect still waiting (a quick second tap, a bitrate change) is replaced.
		reconnectHandler.removeCallbacksAndMessages(null)
		session.shutdownForCodec(codec)
		updateHdrButton()
		hideOverlay()
		showReconnectCard(getString(if(toHdr) R.string.stream_hdr_reconnecting_on else R.string.stream_hdr_reconnecting_off))
		// The console needs a moment to release the previous session.
		reconnectHandler.postDelayed({ viewModel.session.resume() }, SESSION_RELEASE_GRACE_MS)
	}

	// One sampling loop feeds the statistics and the overlay's status line, and runs
	// while either is on screen.
	private fun refreshStatsPolling()
	{
		val wanted = screenResumed && (viewModel.statsEnabled.value == true || overlayShown)
		if(wanted && !statsPolling)
		{
			statsPolling = true
			// The counters are cumulative: the first sample only sets the baseline.
			statsLastSample = 0L
			statsHandler.removeCallbacks(statsRunnable)
			statsHandler.post(statsRunnable)
		}
		else if(!wanted && statsPolling)
		{
			statsPolling = false
			statsHandler.removeCallbacks(statsRunnable)
		}
	}

	private fun updateStatsButton()
	{
		binding.statsButton.setText(when
		{
			viewModel.statsEnabled.value != true -> R.string.stream_stats_off
			Preferences(this).statsDetailed -> R.string.stream_stats_full
			else -> R.string.stream_stats_compact
		})
	}

	// "1080p60 · H265": what the stream was asked for.
	private fun videoLabel(): String
	{
		val profile = viewModel.session.connectInfo.videoProfile
		val codec = if(profile.codec == com.gameblabla.chiaki.lib.Codec.CODEC_H264) "H264" else "H265"
		return "${profile.height}p${profile.maxFPS} · $codec"
	}

	private fun streamColor(good: Boolean, warn: Boolean) =
		androidx.core.content.ContextCompat.getColor(this,
			if(good) R.color.stream_good else if(warn) R.color.stream_warn else R.color.stream_bad)

	private fun android.text.SpannableStringBuilder.appendColored(text: String, color: Int)
	{
		val start = length
		append(text)
		setSpan(android.text.style.ForegroundColorSpan(color), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
	}

	// Ping under 30 ms and loss under 1 % play fine; past 60 ms or 5 % it shows.
	private fun pingColor(ms: Double) = streamColor(ms < 30.0, ms < 60.0)
	private fun lossColor(percent: Double) = streamColor(percent < 1.0, percent < 5.0)

	// Top by default, bottom when the user asks for it. The bottom variant keeps
	// clear of the on-screen controls along the bottom edge.
	private fun applyStatsPosition()
	{
		val lp = binding.statsText.layoutParams as? FrameLayout.LayoutParams ?: return
		val margin = (6 * resources.displayMetrics.density).toInt()
		val bottomClearance = (112 * resources.displayMetrics.density).toInt()
		if(viewModel.preferences.statsAtBottom)
		{
			lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
			lp.bottomMargin = bottomClearance + cutout.bottom
			lp.topMargin = 0
		}
		else
		{
			lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
			lp.topMargin = margin + cutout.top
			lp.bottomMargin = 0
		}
		binding.statsText.layoutParams = lp
	}

	private fun updateStats()
	{
		val stats = viewModel.session.stats()
		if(stats == null || stats.size < 4)
		{
			binding.statsText.text = getString(R.string.stream_stats_label)
			binding.overlayStatus.text = videoLabel()
			// No session (reconnecting): the next one counts from zero again.
			statsLastSample = 0L
			return
		}

		val now = SystemClock.uptimeMillis()
		val bytes = stats[0]
		val received = stats[1]
		val lost = stats[2]
		val rttMs = if(stats.size > 3) stats[3] / 1000.0 else 0.0
		val idrRequests = if(stats.size > 4) stats[4] else 0L
		val fecFailures = if(stats.size > 5) stats[5] else 0L
		val frameGaps = if(stats.size > 6) stats[6] else 0L
		val lastRecoveryMs = if(stats.size > 7) stats[7] else 0L
		val keyframes = if(stats.size > 8) stats[8] else 0L
		val idrRecovered = if(stats.size > 9) stats[9] else 0L
		val framesHeld = if(stats.size > 10) stats[10] else 0L
		val refsMissing = if(stats.size > 12) stats[12] else 0L
		val refsRecovered = if(stats.size > 13) stats[13] else 0L
		val packetsLate = if(stats.size > 14) stats[14] else 0L
		val hdrRequested = stats.size > 15 && stats[15] != 0L
		val outputTransfer = if(stats.size > 16) stats[16] else 0L

		// Counters going backwards are a new session: start the baseline again.
		if(statsLastSample == 0L || bytes < statsLastBytes || received < statsLastReceived)
		{
			statsLastSample = now
			statsLastBytes = bytes
			statsLastReceived = received
			statsLastLost = lost
			return
		}

		val dt = (now - statsLastSample) / 1000.0
		if(dt <= 0.0)
			return

		val mbps = (bytes - statsLastBytes) * 8.0 / dt / 1000000.0
		val dReceived = received - statsLastReceived
		val dLost = lost - statsLastLost
		val total = dReceived + dLost
		val loss = if(total > 0) dLost * 100.0 / total else 0.0

		// Only when HDR was asked for: says whether the picture really is HDR. The decoder
		// reports the transfer once the stream starts; until then it is still pending.
		val range = if(!hdrRequested) "" else when(outputTransfer)
		{
			6L -> " · HDR10"
			7L -> " · HLG"
			0L -> " · HDR…"
			-1L -> " · HDR ?"
			else -> " · SDR"
		}
		val fsr = if(viewModel.session.fsrActive) " · FSR" else ""
		val numbers = android.text.SpannableStringBuilder().apply {
			append(String.format(Locale.US, "%.1f Mbps · ", mbps))
			appendColored(String.format(Locale.US, "%.0f ms", rttMs), pingColor(rttMs))
			append(" · ")
			appendColored(String.format(Locale.US, "%.1f%% lost", loss), lossColor(loss))
		}
		// Compact: the numbers on one line. Full: what is streaming above them.
		val line = android.text.SpannableStringBuilder()
		if(Preferences(this).statsDetailed)
			line.append(videoLabel()).append(range).append(fsr).append("\n").append(numbers)
		else
			line.append(numbers).append(range).append(fsr)

		if(overlayShown)
			binding.overlayStatus.text = android.text.SpannableStringBuilder()
				.append(videoLabel()).append(range).append(fsr)
				.append(String.format(Locale.US, " · %.1f Mbps · ", mbps))
				.apply { appendColored(String.format(Locale.US, "%.0f ms", rttMs), pingColor(rttMs)) }

		// Second line only for diagnostics: the loss simulation armed, or verbose logging
		// on. In an ordinary session the overlay stays one clean line, because these
		// counters are a tool for testing, not something a player needs to read.
		val diagnostics = Preferences(this).diagnosticsEnabled || Preferences(this).logVerbose
		val detail = StringBuilder()
		if(diagnostics && (idrRequests > 0 || fecFailures > 0 || frameGaps > 0))
			detail.append(String.format(Locale.US, "\nIDR %d/%d · fec %d · gaps %d · kf %d", idrRecovered, idrRequests, fecFailures, frameGaps, keyframes))
		if(diagnostics && framesHeld > 0)
			detail.append(String.format(Locale.US, " · held %d", framesHeld))
		if(diagnostics && (refsMissing > 0 || packetsLate > 0))
			detail.append(String.format(Locale.US, "\nref lost %d · ref fixed %d · late %d", refsMissing, refsRecovered, packetsLate))
		if(diagnostics && lastRecoveryMs > 0)
			detail.append(String.format(Locale.US, " · last %d ms", lastRecoveryMs))
		// The verdict, not just the numbers: if requests went out and none came back as a
		// keyframe, this console ignores the message and the feature is dead weight.
		if(diagnostics && idrRequests >= 3 && idrRecovered == 0L)
			detail.append(" · console ignores IDR")
		val simulatedLoss = Preferences(this).artificialLossActiveEveryN
		if(simulatedLoss > 0)
			detail.append(String.format(Locale.US, " · sim 1/%d", simulatedLoss))

		if(viewModel.statsEnabled.value == true)
			binding.statsText.text = line.append(detail)

		statsLastSample = now
		statsLastBytes = bytes
		statsLastReceived = received
		statsLastLost = lost
	}

	private val controlsDisposable = CompositeDisposable()

	// Local copy of console screenshots: the Create button as the console sees it.
	private val screenshotHandler = Handler(Looper.getMainLooper())
	private val screenshotTrigger = ScreenshotTrigger(ScreenshotTrigger.Mode.HOLD)
	private val screenshotHoldRunnable = Runnable {
		if(screenshotTrigger.tick(SystemClock.uptimeMillis()))
			takeLocalScreenshot()
	}

	private fun onShareButton(pressed: Boolean)
	{
		val preferences = Preferences(this)
		screenshotHandler.removeCallbacks(screenshotHoldRunnable)
		if(!preferences.screenshotEnabled)
		{
			screenshotTrigger.reset()
			return
		}
		val now = SystemClock.uptimeMillis()
		if(pressed)
		{
			screenshotTrigger.mode = ScreenshotTrigger.Mode.fromValue(preferences.screenshotMode)
			screenshotTrigger.press(now)?.let { screenshotHandler.postAtTime(screenshotHoldRunnable, it) }
		}
		else if(screenshotTrigger.release(now))
			takeLocalScreenshot()
	}

	private fun takeLocalScreenshot()
	{
		ScreenshotSaver.capture(this, binding.surfaceView) { ok ->
			if(!isDestroyed)
				Toast.makeText(this, if(ok) R.string.stream_screenshot_saved else R.string.stream_screenshot_failed, Toast.LENGTH_SHORT).show()
		}
	}

	/**
	 * Hands the active touch profile to the controls container, or none: mapping only
	 * works with the on-screen controls off, since they cover the screen.
	 */
	private fun applyTouchMapping()
	{
		val onScreen = viewModel.onScreenControlsEnabled.value ?: false
		binding.controlsContainer.profile = if(onScreen) null else TouchProfileStore(this).activeProfile
	}

	private fun showTouchMappingDialog()
	{
		val store = TouchProfileStore(this)
		val profiles = store.profiles
		// No editor here: opening another screen pauses, and that ends the stream.
		val labels = listOf(getString(R.string.touch_mapping_off)) + profiles.map { it.name }
		val active = store.activeProfile
		val checked = if(active == null) 0 else profiles.indexOfFirst { it.id == active.id } + 1
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stream_touch_mapping_label)
			.setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
				if(which == 0)
					store.enabled = false
				else
				{
					store.activeId = profiles[which - 1].id
					store.enabled = true
				}
				applyTouchMapping()
				dialog.dismiss()
			}
			.show()
	}

	private fun onControlsFragment(fragment: Fragment)
	{
		if(fragment is TouchControlsFragment)
		{
			fragment.controllerState
				.subscribe { viewModel.input.touchControllerState = it }
				.addTo(controlsDisposable)
			fragment.onScreenControlsEnabled = viewModel.onScreenControlsEnabled
			if(fragment is TouchpadOnlyFragment)
				fragment.touchpadOnlyEnabled = viewModel.touchpadOnlyEnabled
		}
	}

	override fun onResume()
	{
		super.onResume()
		screenResumed = true
		if(viewModel.statsEnabled.value == true)
			applyStatsPosition()
		refreshStatsPolling()
		hideSystemUI()
		acquireWifiLock()
		// Back from the profile editor, or from Settings: pick up any change.
		applyTouchMapping()
		updateHdrButton()
		viewModel.session.resume()
	}

	override fun onPause()
	{
		screenResumed = false
		// A release that never arrives must not keep that button swallowed.
		overlayCloseKey = null
		refreshStatsPolling()
		// A reconnect still waiting would reopen the session in the background.
		reconnectHandler.removeCallbacksAndMessages(null)
		hideReconnectCard()
		watchdogHandler.removeCallbacks(videoWatchdog)
		super.onPause()
		binding.controlsContainer.reset()
		// Before the input reset below releases the button: that is not a short press.
		screenshotHandler.removeCallbacks(screenshotHoldRunnable)
		screenshotTrigger.reset()
		viewModel.input.reset()
		rumble.stop()
		viewModel.session.pause()
		releaseWifiLock()
		// These belong to the session that was just dropped; the next one asks again.
		if(dialogContents == StreamQuitDialog || dialogContents == PinRequestDialog)
		{
			dialog?.dismiss()
			dialog = null
		}
	}

	override fun onDestroy()
	{
		// Started without a console (onCreate finished early): nothing was set up.
		if(!::viewModel.isInitialized)
		{
			super.onDestroy()
			return
		}
		lossSimulationListener?.let { Preferences(this).unregisterListener(it) }
		lossSimulationListener = null
		reconnectHandler.removeCallbacksAndMessages(null)
		uiVisibilityHandler.removeCallbacksAndMessages(null)
		screenshotHandler.removeCallbacksAndMessages(null)
		// The input outlives this screen (ViewModel): do not leave it pointing here.
		viewModel.input.shareButtonCallback = null
		viewModel.input.psButtonCallback = null
		// The overlay goes with this screen; a rebuilt one starts with it closed.
		viewModel.input.suppressed = false
		// Without its listeners, so dismissing does not act on a dying screen.
		dialog?.setOnDismissListener(null)
		dialog?.dismiss()
		keyboardDialog?.setOnDismissListener(null)
		keyboardDialog?.dismiss()
		super.onDestroy()
		controlsDisposable.dispose()
	}

	private fun reconnect()
	{
		viewModel.session.shutdown()
		viewModel.session.resume()
	}

	private val hideSystemUIRunnable = Runnable { hideSystemUI() }

	private var screenResumed = false
	// A (confirm) went down while the overlay was up; the click happens on its release.
	private var overlayConfirmArmed = false
	// The key that closed the overlay, swallowed until its release.
	private var overlayCloseKey: Int? = null

	private fun isInOverlay(view: View?): Boolean
	{
		var v: View? = view
		while(v != null)
		{
			if(v === binding.overlay)
				return true
			v = v.parent as? View
		}
		return false
	}

	// Back closes the overlay; with the overlay closed it does what it always did.
	private val overlayBackCallback = object: androidx.activity.OnBackPressedCallback(false)
	{
		override fun handleOnBackPressed() = hideOverlay()
	}

	private fun setupOverlay()
	{
		binding.overlayTitle.text = intent.getStringExtra(EXTRA_HOST_NAME) ?: viewModel.session.connectInfo.host
		binding.overlayStatus.text = videoLabel()
		binding.streamMenuCloseButton.setOnClickListener { hideOverlay() }
		binding.overlayDisconnectButton.setOnClickListener { finish() }

		// The console's own buttons, for controllers that lack them and for PS itself
		// when the PS button opens this overlay. Each press closes it, so what the
		// console does next is visible.
		val input = viewModel.input
		fun consoleButton(view: View, mask: UInt)
		{
			view.setOnClickListener {
				input.sendButtonTap(mask)
				hideOverlay()
			}
		}
		consoleButton(binding.overlayPsButton, com.gameblabla.chiaki.lib.ControllerState.BUTTON_PS)
		consoleButton(binding.overlayCreateButton, com.gameblabla.chiaki.lib.ControllerState.BUTTON_SHARE)
		consoleButton(binding.overlayOptionsButton, com.gameblabla.chiaki.lib.ControllerState.BUTTON_OPTIONS)
		consoleButton(binding.overlayTouchpadButton, com.gameblabla.chiaki.lib.ControllerState.BUTTON_TOUCHPAD)
		// Held PS goes to the console's home screen; a tap opens its control center.
		binding.overlayPsButton.setOnLongClickListener {
			input.sendButtonTap(com.gameblabla.chiaki.lib.ControllerState.BUTTON_PS, StreamInput.PS_HOLD_MS)
			hideOverlay()
			true
		}
		// Console captures: Create sent as the gesture chosen in Settings for each, since
		// what each gesture does is set on the console. Closing first lets the game play
		// on screen while the console captures it.
		binding.overlayConsoleScreenshotButton.setOnClickListener {
			input.sendCreateGesture(Preferences(this).overlayScreenshotGesture)
			hideOverlay()
		}
		binding.overlayClipButton.setOnClickListener {
			input.sendCreateGesture(Preferences(this).overlayClipGesture)
			hideOverlay()
		}
		// The copy is taken from the video surface, so the overlay is never in it.
		binding.overlayScreenshotButton.setOnClickListener {
			hideOverlay()
			takeLocalScreenshot()
		}

		binding.reconnectCancelButton.setOnClickListener {
			reconnectHandler.removeCallbacksAndMessages(null)
			finish()
		}

		// The PS button (or whatever stands in for it) toggles the overlay. Posted:
		// it is called from inside the input's own event handling, and opening the
		// overlay resets that input.
		input.psButtonCallback = { fromController ->
			binding.root.post {
				if(isDestroyed)
					return@post
				if(overlayShown)
					hideOverlay()
				else
					showOverlay(focusFirst = fromController)
			}
		}
		onBackPressedDispatcher.addCallback(this, overlayBackCallback)
	}

	/**
	 * Opens the overlay over the whole screen. It stays until it is closed (✕, B, PS,
	 * Back or one of its buttons): it is a place to do something, not a banner.
	 */
	private fun showOverlay(focusFirst: Boolean = false)
	{
		if(!overlayShown)
		{
			overlayShown = true
			overlayConfirmArmed = false
			overlayBackCallback.isEnabled = true
			// From here on the overlay has the input: whatever the controller or the
			// touch screen was holding is released on the console. The screenshot
			// trigger first, or releasing Create would count as a tap.
			screenshotHandler.removeCallbacks(screenshotHoldRunnable)
			screenshotTrigger.reset()
			binding.controlsContainer.reset()
			viewModel.input.reset()
			viewModel.input.suppressed = true
			binding.overlay.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
			// The on-screen controls behind it are clickable, hence focusable: the
			// controller's focus must stay in the overlay.
			binding.controlsContainer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
			// Last opening's numbers would show until the first new sample.
			binding.overlayStatus.text = videoLabel()
			// The hotspot sits above everything and would steal touches from the overlay.
			binding.hiddenPsHotspot.visibility = View.GONE
			updateHdrButton()
			updateCaptureButtons()
			updateBitrateButton()
			updateStatsButton()
			binding.overlay.isVisible = true
			binding.overlay.animate()
				.alpha(1.0f)
				.setListener(object: AnimatorListenerAdapter()
				{
					override fun onAnimationEnd(animation: Animator)
					{
						binding.overlay.alpha = 1.0f
					}
				})
			refreshStatsPolling()
		}
		// Opened from a controller: put the focus on PS so it can be walked at once.
		if(focusFirst)
			binding.overlayPsButton.requestFocusFromTouch()
		uiVisibilityHandler.removeCallbacks(hideSystemUIRunnable)
		uiVisibilityHandler.postDelayed(hideSystemUIRunnable, HIDE_UI_TIMEOUT_MS)
	}

	private fun hideOverlay()
	{
		if(!overlayShown)
			return
		overlayShown = false
		overlayConfirmArmed = false
		overlayBackCallback.isEnabled = false
		viewModel.input.suppressed = false
		// Nothing in the hidden overlay may keep or take the focus: a keyboard Enter
		// would press Disconnect behind the game.
		binding.overlay.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
		currentFocus?.clearFocus()
		binding.controlsContainer.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
		if(Preferences(this).hiddenPsEnabled && hotspotFits)
			binding.hiddenPsHotspot.visibility = View.VISIBLE
		// Gone at once: during a fade it would still take the touches meant for the
		// game, Disconnect included.
		binding.overlay.animate().setListener(null).cancel()
		binding.overlay.alpha = 0.0f
		binding.overlay.isGone = true
		refreshStatsPolling()
		hideSystemUI()
	}

	// A swipe from the edge brings the system bars, and with them the overlay. The
	// bars hiding again does not close it.
	override fun onSystemUiVisibilityChange(visibility: Int)
	{
		// Only with the stream in front: a dialog (PIN, console keyboard) can bring the
		// bars too, and must not leave the overlay open behind it.
		if(visibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0 && hasWindowFocus())
			showOverlay()
	}

	// While the overlay is up the controller walks it and nothing reaches the console:
	// the d-pad (or the stick, turned into d-pad keys by Android) moves the focus, A
	// presses, B or PS closes, and every other button is swallowed.
	private fun dispatchOverlayKey(event: KeyEvent): Boolean
	{
		val down = event.action == KeyEvent.ACTION_DOWN
		when(event.keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_B ->
			{
				if(down && event.repeatCount == 0)
				{
					// Its repeats and release come after the overlay is gone and are
					// not for the console.
					overlayCloseKey = event.keyCode
					hideOverlay()
				}
				return true
			}
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
			KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
			{
				// No focus in the overlay yet (opened by touch): the first move lands on PS.
				if(!isInOverlay(currentFocus))
				{
					if(down)
						binding.overlayPsButton.requestFocusFromTouch()
					return true
				}
			}
			KeyEvent.KEYCODE_BUTTON_A ->
			{
				if(down)
				{
					if(event.repeatCount == 0)
						overlayConfirmArmed = true
				}
				else if(event.action == KeyEvent.ACTION_UP && overlayConfirmArmed)
				{
					overlayConfirmArmed = false
					val focused = currentFocus
					// Held A on the PS tile is the held PS (home screen), as a long touch is.
					if(focused === binding.overlayPsButton && event.eventTime - event.downTime >= OVERLAY_LONG_PRESS_MS)
						focused.performLongClick()
					else if(focused !== binding.overlay && isInOverlay(focused))
						focused?.performClick()
					else
						binding.overlayPsButton.requestFocusFromTouch()
				}
				return true
			}
		}
		if(KeyEvent.isGamepadButton(event.keyCode))
			return true
		return super.dispatchKeyEvent(event)
	}

	private fun showReconnectCard(text: String)
	{
		binding.reconnectText.text = text
		binding.reconnectCard.isVisible = true
		binding.progressBar.isGone = true
	}

	private fun hideReconnectCard()
	{
		binding.reconnectCard.isGone = true
	}

	override fun onAttachedToWindow()
	{
		super.onAttachedToWindow()
		// Deliver stick movements as they arrive instead of batching them per frame.
		window.decorView.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_JOYSTICK)
	}

	override fun onWindowFocusChanged(hasFocus: Boolean)
	{
		super.onWindowFocusChanged(hasFocus)
		if(hasFocus)
			hideSystemUI()
	}

	private fun hideSystemUI()
	{
		window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE
				or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
				or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
				or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
				or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
				or View.SYSTEM_UI_FLAG_FULLSCREEN)
	}

	private var dialogContents: DialogContents? = null
	// MaterialAlertDialogBuilder hands back the AppCompat type; the property was
	// declared as android.app.AlertDialog, which is why assigning it never compiled
	// and the dialogs were never tracked in the first place.
	private var dialog: androidx.appcompat.app.AlertDialog? = null
		set(value)
		{
			field = value
			if(value == null)
				dialogContents = null
		}

	private fun stateChanged(state: StreamState)
	{
		// The reconnect card has its own progress bar.
		binding.progressBar.visibility =
			if(state == StreamStateConnecting && !binding.reconnectCard.isVisible) View.VISIBLE else View.GONE
		// Done one way or the other; a console still busy shows it again below.
		if(state !is StreamStateConnecting && state !is StreamStateIdle)
			hideReconnectCard()

		when(state)
		{
			is StreamStateQuit ->
			{
				rumble.stop()
				watchdogHandler.removeCallbacks(videoWatchdog)
				if(dialogContents != StreamQuitDialog)
				{
					if(state.reason.isRemotePlayInUse && rpInUseRetries < RP_IN_USE_MAX_RETRIES)
					{
						rpInUseRetries++
						showReconnectCard(getString(R.string.stream_console_busy_retry))
						reconnectHandler.postDelayed({ reconnect() }, RP_IN_USE_RETRY_MS)
						return
					}

					if(state.reason.isError)
					{
						dialog?.dismiss()
						val reasonStr = state.reasonString
						val dlg = MaterialAlertDialogBuilder(this)
							.setMessage(getString(R.string.alert_message_session_quit, state.reason.toString())
									+ (if(reasonStr != null) "\n$reasonStr" else ""))
							.setPositiveButton(R.string.action_reconnect) { _, _ ->
								dialog = null
								reconnect()
							}
							.setOnCancelListener {
								dialog = null
								finish()
							}
							.setNegativeButton(R.string.action_quit_session) { _, _ ->
								dialog = null
								finish()
							}
							.create()
						dialogContents = StreamQuitDialog
						dialog = dlg
						dlg.show()
					}
					else
						finish()
				}
			}

			is StreamStateCreateError ->
			{
				if(dialogContents != CreateErrorDialog)
				{
					dialog?.dismiss()
					val dlg = MaterialAlertDialogBuilder(this)
						.setMessage(getString(R.string.alert_message_session_create_error, state.error.errorCode.toString()))
						.setOnDismissListener {
							dialog = null
							finish()
						}
						.setNegativeButton(R.string.action_quit_session) { _, _ -> }
						.create()
					dialogContents = CreateErrorDialog
					dialog = dlg
					dlg.show()
				}
			}

			is StreamStateLoginPinRequest ->
			{
				if(dialogContents != PinRequestDialog)
				{
					dialog?.dismiss()

					val view = layoutInflater.inflate(R.layout.dialog_login_pin, null)
					val pinEditText = view.findViewById<EditText>(R.id.pinEditText)

					val dlg = MaterialAlertDialogBuilder(this)
						.setMessage(
							if(state.pinIncorrect)
								R.string.alert_message_login_pin_request_incorrect
							else
								R.string.alert_message_login_pin_request)
						.setView(view)
						.setPositiveButton(R.string.action_login_pin_connect) { _, _ ->
							dialog = null
							viewModel.session.setLoginPin(pinEditText.text.toString())
						}
						.setOnCancelListener {
							dialog = null
							finish()
						}
						.setNegativeButton(R.string.action_quit_session) { _, _ ->
							dialog = null
							finish()
						}
						.create()
					dialogContents = PinRequestDialog
					dialog = dlg
					dlg.show()
				}
			}

			StreamStateConnected ->
			{
				rpInUseRetries = 0
				watchdogHandler.removeCallbacks(videoWatchdog)
				watchdogHandler.postDelayed(videoWatchdog, VIDEO_WATCHDOG_MS)
			}

			else -> {}
		}
	}

	// Keeps the Wi-Fi radio out of power saving while streaming.
	private fun acquireWifiLock()
	{
		if(wifiLock != null)
			return
		val wifi = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager ?: return
		wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "chiaki:stream").also {
			it.setReferenceCounted(false)
			it.acquire()
		}
	}

	private fun releaseWifiLock()
	{
		wifiLock?.release()
		wifiLock = null
	}

	// Connected but nothing on screen: say so instead of leaving it black.
	private fun checkVideoArrived()
	{
		if(viewModel.session.state.value != StreamStateConnected || dialog != null)
			return
		val stats = viewModel.session.stats() ?: return
		if(stats.size <= 11 || stats[11] > 0L)
			return
		val dlg = MaterialAlertDialogBuilder(this)
			.setMessage(R.string.alert_message_no_video)
			.setPositiveButton(R.string.action_reconnect) { _, _ ->
				dialog = null
				reconnect()
			}
			.setNegativeButton(R.string.action_keep_waiting) { _, _ -> dialog = null }
			.setOnCancelListener { dialog = null }
			.create()
		dialog = dlg
		dlg.show()
	}

	private fun adjustTextureViewAspect(textureView: TextureView)
	{
		val trans = TextureViewTransform(viewModel.session.connectInfo.videoProfile, textureView)
		val resolution = trans.resolutionFor(TransformMode.fromButton(binding.displayModeToggle.checkedButtonId))
		Matrix().also {
			textureView.getTransform(it)
			it.setScale(resolution.width / trans.viewWidth, resolution.height / trans.viewHeight)
			it.postTranslate((trans.viewWidth - resolution.width) * 0.5f, (trans.viewHeight - resolution.height) * 0.5f)
			textureView.setTransform(it)
		}
	}

	private fun adjustSurfaceViewAspect()
	{
		val videoProfile = viewModel.session.connectInfo.videoProfile
		binding.aspectRatioLayout.aspectRatio = videoProfile.width.toFloat() / videoProfile.height.toFloat()
		binding.aspectRatioLayout.mode = TransformMode.fromButton(binding.displayModeToggle.checkedButtonId)
	}

	private fun adjustStreamViewAspect() = adjustSurfaceViewAspect()

	override fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		val closeKey = overlayCloseKey
		if(closeKey != null && event.keyCode == closeKey)
		{
			if(event.action == KeyEvent.ACTION_UP)
				overlayCloseKey = null
			return true
		}
		if(overlayShown)
			return dispatchOverlayKey(event)
		return viewModel.input.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
	}

	// With the overlay up the sticks are left to Android, which turns them into d-pad
	// keys for the focus; nothing goes to the console.
	override fun onGenericMotionEvent(event: MotionEvent): Boolean
	{
		if(overlayShown)
			return super.onGenericMotionEvent(event)
		return viewModel.input.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)
	}
}

enum class TransformMode
{
	FIT,
	STRETCH,
	ZOOM;

	companion object
	{
		fun fromButton(displayModeButtonId: Int)
			= when (displayModeButtonId)
			{
				R.id.display_mode_stretch_button -> STRETCH
				R.id.display_mode_zoom_button -> ZOOM
				else -> FIT
			}
	}
}

class TextureViewTransform(private val videoProfile: ConnectVideoProfile, private val textureView: TextureView)
{
	private val contentWidth : Float get() = videoProfile.width.toFloat()
	private val contentHeight : Float get() = videoProfile.height.toFloat()
	val viewWidth : Float get() = textureView.width.toFloat()
	val viewHeight : Float get() = textureView.height.toFloat()
	private val contentAspect : Float get() =  contentHeight / contentWidth

	fun resolutionFor(mode: TransformMode): Resolution
		= when(mode)
		{
			TransformMode.STRETCH -> strechedResolution
			TransformMode.ZOOM -> zoomedResolution
			TransformMode.FIT -> normalResolution
		}

	private val strechedResolution get() = Resolution(viewWidth, viewHeight)

	private val zoomedResolution get() =
		if(viewHeight > viewWidth * contentAspect)
		{
			val zoomFactor = viewHeight / contentHeight
			Resolution(contentWidth * zoomFactor, viewHeight)
		}
		else
		{
			val zoomFactor = viewWidth / contentWidth
			Resolution(viewWidth, contentHeight * zoomFactor)
		}

	private val normalResolution get() =
		if(viewHeight > viewWidth * contentAspect)
			Resolution(viewWidth, viewWidth * contentAspect)
		else
			Resolution(viewHeight / contentAspect, viewHeight)
}


data class Resolution(val width: Float, val height: Float)
