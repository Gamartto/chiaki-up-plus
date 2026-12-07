// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.session

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.*
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gameblabla.chiaki.common.LogManager
import com.gameblabla.chiaki.lib.*
import com.gameblabla.chiaki.stream.FsrRenderer
import java.util.concurrent.Executors

sealed class StreamState
object StreamStateIdle: StreamState()
object StreamStateConnecting: StreamState()
object StreamStateConnected: StreamState()
data class StreamStateCreateError(val error: CreateError): StreamState()
data class StreamStateQuit(val reason: QuitReason, val reasonString: String?): StreamState()
data class StreamStateLoginPinRequest(val pinIncorrect: Boolean): StreamState()

private val teardownExecutor = Executors.newSingleThreadExecutor()

class StreamSession(
	connectInfo: ConnectInfo,
	val logManager: LogManager,
	val logVerbose: Boolean,
	val input: StreamInput,
	private val artificialLossEveryN: Int = 0,
	private var lossMode: Int = 0,
	// Read by the library when the stream starts, so it is fixed per session.
	private val legacyControllerEvents: Boolean = false,
	// FSR 1 upscaling between the decoder and the view; sharpness in stops (0 sharpest).
	private val fsrEnabled: Boolean = false,
	private val fsrSharpnessStops: Float = 0.2f
)
{
	// Mutable because the video profile is part of the launch specification: a new
	// bitrate means rebuilding the session, not tweaking the running one.
	// Volatile: the FSR thread reads the stream size from it.
	@Volatile var connectInfo: ConnectInfo = connectInfo
		private set

	var session: Session? = null
		private set

	// Every event carries the generation of the session that produced it. stop()
	// makes the old session emit Quit(STOPPED) from its own thread, and that event
	// arrives after the replacement has been asked for: without this it landed as a
	// real state change, and the screen closed itself while the new session was
	// still connecting. Events from a stale generation are dropped.
	// Written on the main thread, read from the native session thread: without
	// @Volatile there is no happens-before edge, so the guard was not guaranteed.
	@Volatile private var generation = 0

	private val _state = MutableLiveData<StreamState>(StreamStateIdle)
	val state: LiveData<StreamState> get() = _state
	private val _rumbleState = MutableLiveData<RumbleEvent>(RumbleEvent(0U, 0U))
	val rumbleState: LiveData<RumbleEvent> get() = _rumbleState

	// Console-side text field: the console asks, we forward what the user types.
	private val _keyboardState = MutableLiveData<String?>(null)
	val keyboardState: LiveData<String?> get() = _keyboardState

	fun keyboardText(text: String)
	{
		session?.keyboardText(text)
	}

	fun keyboardAccept()
	{
		session?.keyboardAccept()
		_keyboardState.postValue(null)
	}

	fun keyboardReject()
	{
		session?.keyboardReject()
		_keyboardState.postValue(null)
	}

	private var surfaceTexture: SurfaceTexture? = null
	private var surface: Surface? = null

	// Sits between the decoder and the SurfaceView while FSR is on. It outlives sessions
	// (a bitrate change reconnects into the same renderer) but not the view's surface.
	private var fsrRenderer: FsrRenderer? = null
	private var fsrOutput: Surface? = null
	// Set when FSR could not start on this view surface: not retried on every resize,
	// only once the surface is recreated.
	private var fsrFailed = false

	// The view surface and its size, so the FSR path can be set up again without the
	// view changing (an HDR switch turns FSR off or back on).
	private var viewSurface: Surface? = null
	private var viewWidth = 0
	private var viewHeight = 0

	/** True while the picture goes through FSR; false if it is off, unusable here, or failed. */
	val fsrActive: Boolean get() = fsrRenderer != null

	// HDR needs the 10-bit path straight to the screen; the FSR textures are 8-bit SDR.
	private val fsrWanted: Boolean get() = fsrEnabled && connectInfo.videoProfile.codec != Codec.CODEC_H265_HDR

	private fun releaseFsr()
	{
		fsrRenderer?.release()
		fsrRenderer = null
		fsrOutput = null
	}

	init
	{
		input.controllerStateChangedCallback = {
			session?.setControllerState(it)
		}
	}

	// [bytes, frames, packets_received, packets_lost], all cumulative since the
	// stream started. Callers compute the per-second deltas.
	fun stats(): LongArray? = session?.stats()

	fun shutdown()
	{
		generation++
		session?.let { old ->
			// The decoder has to let go of the surface now; joining the native threads
			// can take seconds and must not block the UI.
			old.setSurface(null)
			old.stop()
			teardownExecutor.execute { old.dispose() }
		}
		session = null
		_keyboardState.value = null
		_state.value = StreamStateIdle
		//surfaceTexture?.release()
	}

	/**
	 * Drops the current session and opens a new one with [profile]. Used when the
	 * bitrate changes: the console reads it from the launch spec and never
	 * renegotiates, so the only way to apply it is a fresh session.
	 */
	fun shutdownForProfile(profile: ConnectVideoProfile)
	{
		shutdown()
		// Only the bitrate changes here: the codec (and with it HDR, and whether the video
		// goes through FSR) stays what the stream started with, even if the screen's HDR
		// support changed meanwhile.
		connectInfo = connectInfo.copy(videoProfile = profile.copy(codec = connectInfo.videoProfile.codec))
	}

	/** True if this session asked the console for HDR. */
	val hdrRequested: Boolean get() = connectInfo.videoProfile.codec == Codec.CODEC_H265_HDR

	/**
	 * Drops the current session so the next one opens with [codec]: the HDR switch in
	 * the stream menu. Like the bitrate, the codec is part of the launch spec and the
	 * console never renegotiates it. Only this stream changes, not the setting.
	 * FSR follows: it is off while HDR is in use, so the picture path is set up again
	 * for the new codec before the next session attaches to it.
	 */
	fun shutdownForCodec(codec: Codec)
	{
		shutdown()
		connectInfo = connectInfo.copy(videoProfile = connectInfo.videoProfile.copy(codec = codec))
		val view = viewSurface
		if(view != null)
			configureSurface(view, viewWidth, viewHeight)
	}

	fun pause()
	{
		shutdown()
	}

	fun resume()
	{
		if(session != null)
			return
		try
		{
			val gen = generation
			val session = Session(connectInfo, logManager.createNewFile().file.absolutePath, logVerbose)
			_state.value = StreamStateConnecting
			session.eventCallback = { event ->
				if(gen == generation)
					eventCallback(event)
			}
			if(artificialLossEveryN > 0)
				session.setArtificialLoss(artificialLossEveryN)
			session.setLossMode(lossMode)
			session.setLegacyControllerEvents(legacyControllerEvents)
			val startError = session.start()
			if(!startError.isSuccess)
			{
				session.dispose(started = false)
				_state.value = StreamStateCreateError(CreateError(startError))
				return
			}
			val surface = surface
			fsrRenderer?.newStream()
			if(surface != null)
				session.setSurface(surface)
			this.session = session
		}
		catch(e: CreateError)
		{
			_state.value = StreamStateCreateError(e)
		}
	}

	private fun eventCallback(event: Event)
	{
		when(event)
		{
			is ConnectedEvent -> _state.postValue(StreamStateConnected)
			is QuitEvent -> _state.postValue(
				StreamStateQuit(
					event.reason,
					event.reasonString
				)
			)
			is LoginPinRequestEvent -> _state.postValue(
				StreamStateLoginPinRequest(
					event.pinIncorrect
				)
			)
			is RumbleEvent -> _rumbleState.postValue(event)
			is KeyboardOpenEvent -> _keyboardState.postValue(event.text ?: "")
			is KeyboardTextChangeEvent -> _keyboardState.postValue(event.text ?: "")
			is KeyboardRemoteCloseEvent -> _keyboardState.postValue(null)
		}
	}

	fun attachToSurfaceView(surfaceView: SurfaceView)
	{
		surfaceView.holder.addCallback(object: SurfaceHolder.Callback {
			override fun surfaceCreated(holder: SurfaceHolder) { }

			override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int)
			{
				viewSurface = holder.surface
				viewWidth = width
				viewHeight = height
				configureSurface(holder.surface, width, height)
			}

			override fun surfaceDestroyed(holder: SurfaceHolder)
			{
				this@StreamSession.surface = null
				viewSurface = null
				session?.setSurface(null)
				// After the decoder let go and before the view surface is gone.
				releaseFsr()
				fsrFailed = false
			}
		})
	}

	// Puts the decoder on the view, directly or through FSR. Called when the view
	// surface changes and when the codec does (HDR switch).
	private fun configureSurface(viewSurface: Surface, width: Int, height: Int)
	{
		var target = viewSurface
		if(fsrWanted && !fsrFailed)
		{
			val renderer = fsrRenderer
			if(renderer != null && fsrOutput === viewSurface)
				renderer.resize(width, height)
			else
			{
				// A new view surface: the old renderer drew into the old one.
				if(renderer != null)
				{
					session?.setSurface(null)
					releaseFsr()
				}
				fsrRenderer = FsrRenderer.create(viewSurface, width, height, {
					connectInfo.videoProfile.let { Pair(it.width, it.height) }
				}, fsrSharpnessStops)
				fsrOutput = if(fsrRenderer != null) viewSurface else null
				if(fsrRenderer == null)
				{
					fsrFailed = true
					Log.w("StreamSession", "FSR unavailable, drawing the video directly")
				}
			}
			fsrRenderer?.inputSurface?.let { target = it }
			// The decoder sets the frame rate on its own surface, which is now
			// the renderer's; the display mode follows the view's.
			if(fsrRenderer != null)
				try
				{
					viewSurface.setFrameRate(connectInfo.videoProfile.maxFPS.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
				}
				catch(e: RuntimeException) { }
		}
		else if(fsrRenderer != null)
		{
			session?.setSurface(null)
			releaseFsr()
		}
		// Without FSR this is the old behaviour, a set on every change; with it only
		// a new target is handed over, a resize stays inside the renderer.
		if(fsrRenderer == null || this.surface !== target)
		{
			this.surface = target
			session?.setSurface(target)
		}
	}

	fun attachToTextureView(textureView: TextureView)
	{
		textureView.surfaceTextureListener = object: TextureView.SurfaceTextureListener {
			override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int)
			{
				if(surfaceTexture != null)
					return
				surfaceTexture = surface
				this@StreamSession.surface = Surface(surfaceTexture)
				session?.setSurface(Surface(surface))
			}

			override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean
			{
				// return false if we want to keep the surface texture
				return surfaceTexture == null
			}

			override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { }
			override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
		}

		val surfaceTexture = surfaceTexture
		if(surfaceTexture != null)
			textureView.setSurfaceTexture(surfaceTexture)
	}

	/**
	 * Applies the loss simulation to the session that is running right now: the value
	 * is read when a session opens, and waiting for a reconnect to change it makes the
	 * measurement harder than the fix.
	 */
	fun setArtificialLoss(everyN: Int)
	{
		session?.setArtificialLoss(everyN)
	}

	fun setLossMode(mode: Int)
	{
		lossMode = mode
		session?.setLossMode(mode)
	}

	fun setLoginPin(pin: String)
	{
		session?.setLoginPin(pin)
	}
}
