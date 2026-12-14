package com.gameblabla.chiaki.session

import android.content.Context
import android.hardware.*
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.gameblabla.chiaki.common.Preferences
import com.gameblabla.chiaki.lib.ControllerState

class StreamInput(val context: Context, val preferences: Preferences)
{
	var controllerStateChangedCallback: ((ControllerState) -> Unit)? = null

	val controllerState: ControllerState get()
	{
		val controllerState = sensorControllerState or keyControllerState or motionControllerState

		// prioritize motion controller's l2 and r2 over key
		// (some controllers send only key, others both but key earlier than full press)
		if(motionControllerState.l2State > 0U)
			controllerState.l2State = motionControllerState.l2State
		if(motionControllerState.r2State > 0U)
			controllerState.r2State = motionControllerState.r2State

		return controllerState or touchControllerState or touchMappingState
	}

	private val sensorControllerState = ControllerState() // from Motion Sensors

	private val keyControllerState = ControllerState() // from KeyEvents
	private val motionControllerState = ControllerState() // from MotionEvents
	var touchControllerState = ControllerState()
		set(value)
		{
			field = value
			controllerStateUpdated()
		}

	// Buttons pressed by touch mapping zones and gestures.
	var touchMappingState = ControllerState()
		set(value)
		{
			field = value
			controllerStateUpdated()
		}

	/**
	 * Called instead of sending PS when the PS button opens the stream overlay. The
	 * argument says whether it came from a controller (true) or the touch screen, so
	 * the overlay knows whether to put the focus on its first button. The PS button of
	 * the on-screen controls (and of touch mapping) is not one of them: on the screen
	 * it is the console's PS, and the overlay is a swipe from the edge away.
	 */
	var psButtonCallback: ((fromController: Boolean) -> Unit)? = null

	// Read on every press, so the setting applies immediately.
	private val psOpensOverlay get() = preferences.psOpensOverlay && psButtonCallback != null

	/**
	 * While true (the stream overlay is open) the console gets a neutral controller:
	 * the touch controls may still be mid-gesture, and none of it may reach the game.
	 * The states keep being recorded and are sent again when it turns false.
	 */
	var suppressed = false
		set(value)
		{
			if(field == value)
				return
			field = value
			controllerStateUpdated()
		}

	/** A PS press from anything that is not a gamepad key: the combo, the hidden button. */
	fun psPressed(fromController: Boolean)
	{
		if(psOpensOverlay)
			psButtonCallback?.invoke(fromController)
		else
			sendPsTap()
	}

	// Releases of the presses sent by the overlay buttons, one per button.
	private val tapReleases = HashMap<UInt, Runnable>()

	/** Presses [mask] for [durationMs], as the buttons of the stream overlay do. */
	fun sendButtonTap(mask: UInt, durationMs: Long = BUTTON_TAP_MS)
	{
		if(mask and ControllerState.BUTTON_SHARE != 0U)
			cancelCreateDouble()
		setKeyButton(mask, true)
		tapReleases.remove(mask)?.let { mainHandler.removeCallbacks(it) }
		val release = Runnable {
			tapReleases.remove(mask)
			setKeyButton(mask, false)
		}
		tapReleases[mask] = release
		mainHandler.postDelayed(release, durationMs)
	}

	private val swapCrossMoon = preferences.swapCrossMoon

	// Read on every event (not cached) so the switch applies immediately, even
	// mid-stream, and never disagrees with what Settings shows.
	private val psComboEnabled get() = preferences.psComboEnabled
	private val mainHandler = Handler(Looper.getMainLooper())
	private var psReleaseRunnable: Runnable? = null

	// Wired by the activity to the statistics overlay.
	var statsToggleCallback: (() -> Unit)? = null

	// Also used by the hidden hotspot in the stream view, which is why it is not
	// private: the combo and the invisible button produce the same 80 ms tap.
	fun sendPsTap()
	{
		keyControllerState.buttons = keyControllerState.buttons or ControllerState.BUTTON_PS
		controllerStateUpdated()
		psReleaseRunnable?.let { mainHandler.removeCallbacks(it) }
		val release = Runnable {
			keyControllerState.buttons = keyControllerState.buttons and ControllerState.BUTTON_PS.inv()
			controllerStateUpdated()
		}
		psReleaseRunnable = release
		mainHandler.postDelayed(release, PS_TAP_MS)
	}

	// Start + Select → one PS tap. Start and Select are held back for
	// COMBO_WINDOW_MS so a normal single press still reaches the console.
	//
	// L1 + R1 + Start → statistics overlay. Start rides the same hold-back; L1
	// and R1 go out at once, because delaying two buttons used constantly during
	// play would be felt. The price of the shortcut is the brief L1+R1 tap the
	// game sees before the overlay opens.
	private var startDown = false
	private var selectDown = false
	private var l1Down = false
	private var r1Down = false
	private var comboActive = false
	private var startSent = false
	private var selectSent = false
	private var startPendingRunnable: Runnable? = null
	private var selectPendingRunnable: Runnable? = null
	private var startTapRunnable: Runnable? = null
	private var selectTapRunnable: Runnable? = null

	private fun setKeyButton(mask: UInt, pressed: Boolean)
	{
		keyControllerState.buttons = if(pressed)
			keyControllerState.buttons or mask
		else
			keyControllerState.buttons and mask.inv()
		controllerStateUpdated()
	}

	private fun cancelPendingComboEmits()
	{
		startPendingRunnable?.let { mainHandler.removeCallbacks(it) }
		selectPendingRunnable?.let { mainHandler.removeCallbacks(it) }
		startPendingRunnable = null
		selectPendingRunnable = null
	}

	// A Start or Select tap that ends inside the hold-back window was never sent,
	// so it is sent now as a short press: pausing with a quick tap keeps working
	// even though the window has to be wide enough for three buttons.
	private fun sendKeyTap(mask: UInt, isStart: Boolean)
	{
		setKeyButton(mask, true)
		val release = Runnable { setKeyButton(mask, false) }
		if(isStart)
		{
			startTapRunnable?.let { mainHandler.removeCallbacks(it) }
			startTapRunnable = release
		}
		else
		{
			selectTapRunnable?.let { mainHandler.removeCallbacks(it) }
			selectTapRunnable = release
		}
		mainHandler.postDelayed(release, KEY_TAP_MS)
	}

	private fun comboMask(keyCode: Int): UInt = when(keyCode)
	{
		KeyEvent.KEYCODE_BUTTON_START -> ControllerState.BUTTON_OPTIONS
		KeyEvent.KEYCODE_BUTTON_SELECT -> ControllerState.BUTTON_SHARE
		KeyEvent.KEYCODE_BUTTON_L1 -> ControllerState.BUTTON_L1
		else -> ControllerState.BUTTON_R1
	}

	// Once a combo fires nothing that was already sent may stay pressed: Options
	// and Share always, and L1/R1 only for the statistics combo, which is the one
	// that consumes them — holding L1 and pressing Start+Select for PS must not
	// steal the shoulder the player is holding.
	private fun releaseComboEmits(shoulders: Boolean)
	{
		if(startSent) { startSent = false; setKeyButton(ControllerState.BUTTON_OPTIONS, false) }
		if(selectSent) { selectSent = false; setKeyButton(ControllerState.BUTTON_SHARE, false) }
		if(shoulders && l1Down) setKeyButton(ControllerState.BUTTON_L1, false)
		if(shoulders && r1Down) setKeyButton(ControllerState.BUTTON_R1, false)
	}

	private fun setComboDown(keyCode: Int, down: Boolean)
	{
		when(keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_START -> startDown = down
			KeyEvent.KEYCODE_BUTTON_SELECT -> selectDown = down
			KeyEvent.KEYCODE_BUTTON_L1 -> l1Down = down
			else -> r1Down = down
		}
	}

	private fun handleComboKey(event: KeyEvent, keyCode: Int)
	{
		val mask = comboMask(keyCode)
		val isStart = keyCode == KeyEvent.KEYCODE_BUTTON_START
		val isSelect = keyCode == KeyEvent.KEYCODE_BUTTON_SELECT
		when(event.action)
		{
			KeyEvent.ACTION_DOWN -> {
				if(event.repeatCount > 0)
					return
				setComboDown(keyCode, true)
				if(!comboActive && startDown && l1Down && r1Down)
				{
					// Stats overlay. One toggle per press: while the combo stays
					// held nothing else is emitted.
					comboActive = true
					cancelPendingComboEmits()
					releaseComboEmits(true)
					statsToggleCallback?.invoke()
				}
				else if(!comboActive && startDown && selectDown)
				{
					comboActive = true
					cancelPendingComboEmits()
					releaseComboEmits(false)
					psPressed(true)
				}
				else if(isStart || isSelect)
				{
					// Held back so a combo can still form; while a combo is armed
					// they stay silent until everything is released.
					if(!comboActive)
					{
						val pending = Runnable {
							if(comboActive) return@Runnable
							if(isStart) startSent = true else selectSent = true
							setKeyButton(mask, true)
						}
						if(isStart) startPendingRunnable = pending else selectPendingRunnable = pending
						mainHandler.postDelayed(pending, COMBO_WINDOW_MS)
					}
				}
				else
					// L1/R1 go out at once, also right after a combo: the player
					// pressing them again means they want to play.
					setKeyButton(mask, true)
			}
			KeyEvent.ACTION_UP -> {
				// A release whose press was never seen here (held while the overlay
				// was open, or across a reset) is not a tap.
				val wasDown = when(keyCode)
				{
					KeyEvent.KEYCODE_BUTTON_START -> startDown
					KeyEvent.KEYCODE_BUTTON_SELECT -> selectDown
					KeyEvent.KEYCODE_BUTTON_L1 -> l1Down
					else -> r1Down
				}
				if(!wasDown)
				{
					if(!isStart && !isSelect)
						setKeyButton(mask, false)
					return
				}
				setComboDown(keyCode, false)
				if(isStart)
				{
					startPendingRunnable?.let { mainHandler.removeCallbacks(it) }
					startPendingRunnable = null
					if(startSent) { startSent = false; setKeyButton(mask, false) }
					else if(!comboActive) sendKeyTap(mask, true)
				}
				else if(isSelect)
				{
					selectPendingRunnable?.let { mainHandler.removeCallbacks(it) }
					selectPendingRunnable = null
					if(selectSent) { selectSent = false; setKeyButton(mask, false) }
					else if(!comboActive) sendKeyTap(mask, false)
				}
				else
					setKeyButton(mask, false)
				if(comboActive && !startDown && !selectDown && !l1Down && !r1Down)
					comboActive = false
			}
		}
	}

	private fun displayRotation(): Int
	{
		// Through DisplayManager because this context is the application, which has
		// no display of its own.
		val displayManager = context.getSystemService(DisplayManager::class.java)
		return displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
	}

	private val sensorEventListener = object: SensorEventListener {
		override fun onSensorChanged(event: SensorEvent)
		{
			when(event.sensor.type)
			{
				Sensor.TYPE_ACCELEROMETER -> {
					val (x, z) = MotionAxes.padXZ(event.values[0], event.values[1], displayRotation())
					sensorControllerState.accelX = x / SensorManager.GRAVITY_EARTH
					sensorControllerState.accelY = event.values[2] / SensorManager.GRAVITY_EARTH
					sensorControllerState.accelZ = z / SensorManager.GRAVITY_EARTH
				}
				Sensor.TYPE_GYROSCOPE -> {
					val (x, z) = MotionAxes.padXZ(event.values[0], event.values[1], displayRotation())
					sensorControllerState.gyroX = x
					sensorControllerState.gyroY = event.values[2]
					sensorControllerState.gyroZ = z
				}
				Sensor.TYPE_ROTATION_VECTOR -> {
					val q = floatArrayOf(0f, 0f, 0f, 0f)
					SensorManager.getQuaternionFromVector(q, event.values)
					val (x, z) = MotionAxes.padXZ(q[1], q[2], displayRotation())
					sensorControllerState.orientX = x
					sensorControllerState.orientY = q[3]
					sensorControllerState.orientZ = z
					sensorControllerState.orientW = q[0]
				}
				else -> return
			}
			controllerStateUpdated()
		}

		override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
	}

	private val motionLifecycleObserver = object: DefaultLifecycleObserver {
		override fun onResume(owner: LifecycleOwner)
		{
			val samplingPeriodUs = 4000
			val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
			listOfNotNull(
				sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),
				sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
				sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
			).forEach {
				sensorManager.registerListener(sensorEventListener, it, samplingPeriodUs)
			}
		}

		override fun onPause(owner: LifecycleOwner)
		{
			val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
			sensorManager.unregisterListener(sensorEventListener)
		}
	}

	/**
	 * Releases every button, stick and pending synthetic press. The release events
	 * are lost while the screen is not focused, which left inputs stuck.
	 */
	fun reset()
	{
		mainHandler.removeCallbacksAndMessages(null)
		psReleaseRunnable = null
		tapReleases.clear()
		createDoubleSteps.clear()
		shareCallbackMuted = false
		startPendingRunnable = null
		selectPendingRunnable = null
		startTapRunnable = null
		selectTapRunnable = null
		startDown = false
		selectDown = false
		l1Down = false
		r1Down = false
		comboActive = false
		startSent = false
		selectSent = false
		listOf(keyControllerState, motionControllerState).forEach {
			it.buttons = 0U
			it.l2State = 0U
			it.r2State = 0U
			it.leftX = 0
			it.leftY = 0
			it.rightX = 0
			it.rightY = 0
		}
		touchControllerState = ControllerState()
		touchMappingState = ControllerState()
	}

	// A controller that disconnects (battery, cable, Bluetooth) never sends the
	// releases, so whatever it was holding would stay pressed on the console.
	private val inputDeviceListener = object: InputManager.InputDeviceListener {
		override fun onInputDeviceAdded(deviceId: Int) {}
		override fun onInputDeviceChanged(deviceId: Int) {}
		override fun onInputDeviceRemoved(deviceId: Int) = reset()
	}

	private val inputDeviceObserver = object: DefaultLifecycleObserver {
		private val inputManager get() = context.getSystemService(InputManager::class.java)

		override fun onResume(owner: LifecycleOwner) =
			inputManager.registerInputDeviceListener(inputDeviceListener, null)

		override fun onPause(owner: LifecycleOwner) =
			inputManager.unregisterInputDeviceListener(inputDeviceListener)
	}

	fun observe(lifecycleOwner: LifecycleOwner)
	{
		lifecycleOwner.lifecycle.addObserver(inputDeviceObserver)
		if(preferences.motionEnabled)
			lifecycleOwner.lifecycle.addObserver(motionLifecycleObserver)
	}

	/**
	 * The Create/Share button of whatever is sending it (any gamepad, the on-screen
	 * controls, touch mapping) went down (true) or up (false), as the console sees it.
	 */
	var shareButtonCallback: ((Boolean) -> Unit)? = null
	private var sharePressed = false
	// The Create gestures of the overlay's capture buttons: meant for the console, so
	// they must not count as a press for the local screenshot.
	private var shareCallbackMuted = false

	/**
	 * Sends Create to the console as [gesture] for a capture button of the overlay: a
	 * press of [BUTTON_TAP_MS], a hold of [CREATE_HOLD_MS], or two presses with
	 * [CREATE_DOUBLE_GAP_MS] between them, well inside the console's double-press
	 * window. What it does is the console's Create shortcut for that gesture. None of it
	 * counts as a press for the local screenshot.
	 */
	fun sendCreateGesture(gesture: com.gameblabla.chiaki.common.CreateGesture)
	{
		val mask = ControllerState.BUTTON_SHARE
		val steps = when(gesture)
		{
			com.gameblabla.chiaki.common.CreateGesture.OFF -> return
			com.gameblabla.chiaki.common.CreateGesture.PRESS -> listOf(BUTTON_TAP_MS to false)
			com.gameblabla.chiaki.common.CreateGesture.HOLD -> listOf(CREATE_HOLD_MS to false)
			com.gameblabla.chiaki.common.CreateGesture.DOUBLE -> listOf(
				BUTTON_TAP_MS to false,
				BUTTON_TAP_MS + CREATE_DOUBLE_GAP_MS to true,
				2 * BUTTON_TAP_MS + CREATE_DOUBLE_GAP_MS to false)
		}
		cancelCreateDouble()
		tapReleases.remove(mask)?.let { mainHandler.removeCallbacks(it) }
		shareCallbackMuted = true
		setKeyButton(mask, true)
		steps.forEachIndexed { i, (delay, pressed) ->
			val last = i == steps.size - 1
			val step = Runnable {
				setKeyButton(mask, pressed)
				if(last)
				{
					createDoubleSteps.clear()
					shareCallbackMuted = false
				}
			}
			createDoubleSteps.add(step)
			mainHandler.postDelayed(step, delay)
		}
	}

	private val createDoubleSteps = mutableListOf<Runnable>()

	// Drops a Create gesture still in progress (a new one, a Create tap, a reset).
	private fun cancelCreateDouble()
	{
		if(createDoubleSteps.isEmpty())
			return
		createDoubleSteps.forEach { mainHandler.removeCallbacks(it) }
		createDoubleSteps.clear()
		setKeyButton(ControllerState.BUTTON_SHARE, false)
		shareCallbackMuted = false
	}

	private fun controllerStateUpdated()
	{
		// The buttons of the overlay (sendButtonTap) are the one input that still goes out.
		val state = if(suppressed) ControllerState(buttons = keyControllerState.buttons) else controllerState
		controllerStateChangedCallback?.let { it(state) }
		val share = (state.buttons and ControllerState.BUTTON_SHARE) != 0U
		if(share != sharePressed)
		{
			sharePressed = share
			if(!shareCallbackMuted)
				shareButtonCallback?.invoke(share)
		}
	}

	fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		//Log.i("StreamSession", "key event $event")
		if(event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP)
			return false

		// D-pad keys Android makes up from a stick or hat nobody handled (the overlay
		// leaves them to it for the focus). Their repeats can arrive after it closes and
		// no release ever follows, so they never count as presses; the hat itself
		// arrives through onGenericMotionEvent.
		if(event.flags and KeyEvent.FLAG_FALLBACK != 0 && when(event.keyCode)
			{
				KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
				KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
				else -> false
			})
			return true

		if(psComboEnabled && (event.keyCode == KeyEvent.KEYCODE_BUTTON_START ||
				event.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT ||
				event.keyCode == KeyEvent.KEYCODE_BUTTON_L1 ||
				event.keyCode == KeyEvent.KEYCODE_BUTTON_R1))
		{
			handleComboKey(event, event.keyCode)
			return true
		}

		// The overlay takes the PS button; the release that follows is swallowed too.
		if(psOpensOverlay && (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE || event.keyCode == KeyEvent.KEYCODE_BUTTON_C))
		{
			if(event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
				psButtonCallback?.invoke(true)
			return true
		}

		when(event.keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_L2 -> {
				keyControllerState.l2State = if(event.action == KeyEvent.ACTION_DOWN) UByte.MAX_VALUE else 0U
				controllerStateUpdated()
				return true
			}
			KeyEvent.KEYCODE_BUTTON_R2 -> {
				keyControllerState.r2State = if(event.action == KeyEvent.ACTION_DOWN) UByte.MAX_VALUE else 0U
				controllerStateUpdated()
				return true
			}
		}

		val buttonMask: UInt = when(event.keyCode)
		{
			// Most pads report the dpad as a hat axis (see onGenericMotionEvent);
			// some send key events instead.
			KeyEvent.KEYCODE_DPAD_LEFT -> ControllerState.BUTTON_DPAD_LEFT
			KeyEvent.KEYCODE_DPAD_RIGHT -> ControllerState.BUTTON_DPAD_RIGHT
			KeyEvent.KEYCODE_DPAD_UP -> ControllerState.BUTTON_DPAD_UP
			KeyEvent.KEYCODE_DPAD_DOWN -> ControllerState.BUTTON_DPAD_DOWN
			KeyEvent.KEYCODE_BUTTON_A -> if(swapCrossMoon) ControllerState.BUTTON_MOON else ControllerState.BUTTON_CROSS
			KeyEvent.KEYCODE_BUTTON_B -> if(swapCrossMoon) ControllerState.BUTTON_CROSS else ControllerState.BUTTON_MOON
			KeyEvent.KEYCODE_BUTTON_X -> if(swapCrossMoon) ControllerState.BUTTON_PYRAMID else ControllerState.BUTTON_BOX
			KeyEvent.KEYCODE_BUTTON_Y -> if(swapCrossMoon) ControllerState.BUTTON_BOX else ControllerState.BUTTON_PYRAMID
			KeyEvent.KEYCODE_BUTTON_L1 -> ControllerState.BUTTON_L1
			KeyEvent.KEYCODE_BUTTON_R1 -> ControllerState.BUTTON_R1
			KeyEvent.KEYCODE_BUTTON_THUMBL -> ControllerState.BUTTON_L3
			KeyEvent.KEYCODE_BUTTON_THUMBR -> ControllerState.BUTTON_R3
			KeyEvent.KEYCODE_BUTTON_SELECT -> ControllerState.BUTTON_SHARE
			KeyEvent.KEYCODE_BUTTON_START -> ControllerState.BUTTON_OPTIONS
			KeyEvent.KEYCODE_BUTTON_C -> ControllerState.BUTTON_PS
			KeyEvent.KEYCODE_BUTTON_MODE -> ControllerState.BUTTON_PS
			else -> return false
		}

		keyControllerState.buttons = keyControllerState.buttons.run {
			when(event.action)
			{
				KeyEvent.ACTION_DOWN -> this or buttonMask
				KeyEvent.ACTION_UP -> this and buttonMask.inv()
				else -> this
			}
		}

		controllerStateUpdated()
		return true
	}

	fun onGenericMotionEvent(event: MotionEvent): Boolean
	{
		if(event.source and InputDevice.SOURCE_CLASS_JOYSTICK != InputDevice.SOURCE_CLASS_JOYSTICK)
			return false
		fun Float.signedAxis() = (this * Short.MAX_VALUE).toInt().toShort()
		fun Float.unsignedAxis() = (this * UByte.MAX_VALUE.toFloat()).toUInt().toUByte()
		motionControllerState.leftX = event.getAxisValue(MotionEvent.AXIS_X).signedAxis()
		motionControllerState.leftY = event.getAxisValue(MotionEvent.AXIS_Y).signedAxis()
		motionControllerState.rightX = event.getAxisValue(MotionEvent.AXIS_Z).signedAxis()
		motionControllerState.rightY = event.getAxisValue(MotionEvent.AXIS_RZ).signedAxis()
		// Controllers report the triggers on one pair of axes or the other.
		motionControllerState.l2State = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
				event.getAxisValue(MotionEvent.AXIS_BRAKE)).unsignedAxis()
		motionControllerState.r2State = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
				event.getAxisValue(MotionEvent.AXIS_GAS)).unsignedAxis()
		motionControllerState.buttons = motionControllerState.buttons.let {
			val dpadX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
			val dpadY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
			val dpadButtons =
				(if(dpadX > 0.5f) ControllerState.BUTTON_DPAD_RIGHT else 0U) or
						(if(dpadX < -0.5f) ControllerState.BUTTON_DPAD_LEFT else 0U) or
						(if(dpadY > 0.5f) ControllerState.BUTTON_DPAD_DOWN else 0U) or
						(if(dpadY < -0.5f) ControllerState.BUTTON_DPAD_UP else 0U)
			it and (ControllerState.BUTTON_DPAD_RIGHT or
					ControllerState.BUTTON_DPAD_LEFT or
					ControllerState.BUTTON_DPAD_DOWN or
					ControllerState.BUTTON_DPAD_UP).inv() or
					dpadButtons
		}
		//Log.i("MotionEvent", "motionEvent => $motionControllerState")
		controllerStateUpdated()
		return true
	}

	companion object
	{
		private const val PS_TAP_MS = 80L
		// A button of the overlay: long enough for every console to register it.
		const val BUTTON_TAP_MS = 100L
		// Held PS: the console goes to the home screen instead of the control center.
		const val PS_HOLD_MS = 1500L
		// Between the two presses of a double Create.
		const val CREATE_DOUBLE_GAP_MS = 120L
		// A held Create: PlayStation documents about three seconds for the screenshot.
		const val CREATE_HOLD_MS = 3500L
		// Long enough for three buttons pressed together; short enough that a
		// lone Options/Share press is not felt as a delay.
		private const val COMBO_WINDOW_MS = 120L
		// Length of the press synthesised for a Start/Select tap that ended
		// inside the hold-back window.
		private const val KEY_TAP_MS = 60L
	}
}
