// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.stream

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow

/**
 * Upscales the video with AMD FSR 1 on its way to the screen.
 *
 * Without it the decoder draws straight into the SurfaceView and the compositor
 * stretches the picture bilinearly. With it the decoder draws into [inputSurface], a
 * SurfaceTexture owned here, and every frame goes through three passes on a thread of
 * its own: the video into a plain texture at stream size, EASU up to the size of the
 * view, then RCAS sharpening onto the view. When the view is not larger than the
 * stream there is nothing to upscale and the frame is only copied.
 *
 * Built with [create], which returns null if anything in EGL or the shaders fails, so
 * the caller can fall back to the direct path.
 */
class FsrRenderer private constructor(
	private val output: Surface,
	private val inputSize: () -> Pair<Int, Int>,
	sharpnessStops: Float
)
{
	companion object
	{
		private const val TAG = "FsrRenderer"
		private const val EGL_OPENGL_ES3_BIT_KHR = 0x40

		fun create(output: Surface, width: Int, height: Int, inputSize: () -> Pair<Int, Int>, sharpnessStops: Float): FsrRenderer?
		{
			val renderer = FsrRenderer(output, inputSize, sharpnessStops)
			if(!renderer.start(width, height))
			{
				renderer.release()
				return null
			}
			return renderer
		}
	}

	private val thread = HandlerThread("FSR").also { it.start() }
	private val handler = Handler(thread.looper)

	// RCAS takes the strength as exp2(-stops): 0 stops is the strongest.
	private val sharpness = 2f.pow(-sharpnessStops.coerceIn(0f, 2f))

	private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
	private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
	private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

	private var oesTexture = 0
	private var surfaceTexture: SurfaceTexture? = null
	@Volatile var inputSurface: Surface? = null
		private set

	private var copyProgram = 0
	private var easuProgram = 0
	private var rcasProgram = 0
	private var vao = 0

	private var srcTexture = 0
	private var srcFbo = 0
	private var srcWidth = 0
	private var srcHeight = 0
	private var easuTexture = 0
	private var easuFbo = 0
	private var outWidth = 0
	private var outHeight = 0
	private var easuWidth = 0
	private var easuHeight = 0

	private val texMatrix = FloatArray(16)
	private var lastTimestamp = Long.MIN_VALUE

	// Uniform locations, looked up once after linking.
	private var copyTex = -1
	private var copyMatrix = -1
	private var easuSrc = -1
	private var easuCon0 = -1
	private var easuInSize = -1
	private var rcasSrc = -1
	private var rcasSharpness = -1
	private var rcasSize = -1
	// Frames the decoder has queued since the last draw: all of them are latched and
	// only the newest is drawn, so a slow frame never builds a queue of old pictures.
	private val pendingFrames = AtomicInteger(0)
	@Volatile private var released = false

	private fun start(width: Int, height: Int): Boolean
	{
		var ok = false
		val latch = CountDownLatch(1)
		handler.post {
			ok = try { initGl(width, height) } catch(e: RuntimeException) { Log.e(TAG, "FSR setup failed", e); false }
			latch.countDown()
		}
		return latch.await(3, TimeUnit.SECONDS) && ok
	}

	/** The view changed size: the next frame is upscaled to the new one. */
	fun resize(width: Int, height: Int)
	{
		handler.post {
			outWidth = width
			outHeight = height
		}
	}

	/** A new session feeds the same input: its frame times start again from zero. */
	fun newStream()
	{
		handler.post { lastTimestamp = Long.MIN_VALUE }
	}

	/** Stops drawing and frees everything. Blocks until the GL thread is done with [output]. */
	fun release()
	{
		if(released)
			return
		released = true
		val latch = CountDownLatch(1)
		val posted = handler.post {
			try { releaseGl() } catch(e: RuntimeException) { Log.e(TAG, "FSR release failed", e) }
			latch.countDown()
		}
		if(posted)
			latch.await(2, TimeUnit.SECONDS)
		thread.quitSafely()
	}

	private fun initGl(width: Int, height: Int): Boolean
	{
		outWidth = width
		outHeight = height

		eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
		if(eglDisplay == EGL14.EGL_NO_DISPLAY)
			return false
		val version = IntArray(2)
		if(!EGL14.eglInitialize(eglDisplay, version, 0, version, 1))
			return false

		val configAttribs = intArrayOf(
			EGL14.EGL_RED_SIZE, 8,
			EGL14.EGL_GREEN_SIZE, 8,
			EGL14.EGL_BLUE_SIZE, 8,
			EGL14.EGL_ALPHA_SIZE, 8,
			EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
			EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
			EGL14.EGL_NONE)
		val configs = arrayOfNulls<EGLConfig>(1)
		val numConfigs = IntArray(1)
		if(!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] < 1)
			return false
		val config = configs[0] ?: return false

		eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT,
			intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
		if(eglContext == EGL14.EGL_NO_CONTEXT)
			return false
		eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, output, intArrayOf(EGL14.EGL_NONE), 0)
		if(eglSurface == EGL14.EGL_NO_SURFACE)
			return false
		if(!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
			return false
		// Do not wait for vsync in swap: the compositor still shows whole frames, and
		// waiting here only adds latency.
		EGL14.eglSwapInterval(eglDisplay, 0)

		copyProgram = buildProgram(FsrShaders.VERTEX, FsrShaders.COPY)
		easuProgram = buildProgram(FsrShaders.VERTEX, FsrShaders.EASU)
		rcasProgram = buildProgram(FsrShaders.VERTEX, FsrShaders.RCAS)
		if(copyProgram == 0 || easuProgram == 0 || rcasProgram == 0)
			return false
		copyTex = GLES30.glGetUniformLocation(copyProgram, "uTex")
		copyMatrix = GLES30.glGetUniformLocation(copyProgram, "uTexMatrix")
		easuSrc = GLES30.glGetUniformLocation(easuProgram, "uSrc")
		easuCon0 = GLES30.glGetUniformLocation(easuProgram, "uCon0")
		easuInSize = GLES30.glGetUniformLocation(easuProgram, "uInSize")
		rcasSrc = GLES30.glGetUniformLocation(rcasProgram, "uSrc")
		rcasSharpness = GLES30.glGetUniformLocation(rcasProgram, "uSharpness")
		rcasSize = GLES30.glGetUniformLocation(rcasProgram, "uSize")

		val ids = IntArray(1)
		GLES30.glGenVertexArrays(1, ids, 0)
		vao = ids[0]

		GLES30.glGenTextures(1, ids, 0)
		oesTexture = ids[0]
		GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
		GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
		GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
		GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
		GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

		val st = SurfaceTexture(oesTexture)
		val (inW, inH) = inputSize()
		st.setDefaultBufferSize(inW, inH)
		st.setOnFrameAvailableListener({
			pendingFrames.incrementAndGet()
			if(!released)
				handler.post(::drawFrame)
		}, handler)
		surfaceTexture = st
		inputSurface = Surface(st)

		if(GLES30.glGetError() != GLES30.GL_NO_ERROR)
			return false
		Log.i(TAG, "FSR ready, view ${width}x$height")
		return true
	}

	private fun releaseGl()
	{
		inputSurface?.release()
		inputSurface = null
		surfaceTexture?.release()
		surfaceTexture = null
		if(eglDisplay != EGL14.EGL_NO_DISPLAY)
		{
			if(eglContext != EGL14.EGL_NO_CONTEXT && eglSurface != EGL14.EGL_NO_SURFACE)
				EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
			deleteTargets()
			if(oesTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(oesTexture), 0)
			if(vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
			for(p in intArrayOf(copyProgram, easuProgram, rcasProgram))
				if(p != 0) GLES30.glDeleteProgram(p)
			EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
			if(eglSurface != EGL14.EGL_NO_SURFACE)
				EGL14.eglDestroySurface(eglDisplay, eglSurface)
			if(eglContext != EGL14.EGL_NO_CONTEXT)
				EGL14.eglDestroyContext(eglDisplay, eglContext)
			EGL14.eglReleaseThread()
			EGL14.eglTerminate(eglDisplay)
		}
		eglSurface = EGL14.EGL_NO_SURFACE
		eglContext = EGL14.EGL_NO_CONTEXT
		eglDisplay = EGL14.EGL_NO_DISPLAY
	}

	private fun deleteTargets()
	{
		if(srcFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(srcFbo), 0)
		if(srcTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(srcTexture), 0)
		if(easuFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(easuFbo), 0)
		if(easuTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(easuTexture), 0)
		srcFbo = 0; srcTexture = 0; srcWidth = 0; srcHeight = 0
		easuFbo = 0; easuTexture = 0; easuWidth = 0; easuHeight = 0
	}

	private fun makeTarget(width: Int, height: Int): Pair<Int, Int>
	{
		val ids = IntArray(1)
		GLES30.glGenTextures(1, ids, 0)
		val texture = ids[0]
		GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
		GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height)
		GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
		GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
		GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
		GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
		GLES30.glGenFramebuffers(1, ids, 0)
		val fbo = ids[0]
		GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
		GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
		GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
		return Pair(texture, fbo)
	}

	private fun ensureTargets(inW: Int, inH: Int)
	{
		if(srcWidth != inW || srcHeight != inH)
		{
			if(srcFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(srcFbo), 0)
			if(srcTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(srcTexture), 0)
			makeTarget(inW, inH).let { srcTexture = it.first; srcFbo = it.second }
			srcWidth = inW
			srcHeight = inH
		}
		if(easuWidth != outWidth || easuHeight != outHeight)
		{
			if(easuFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(easuFbo), 0)
			if(easuTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(easuTexture), 0)
			makeTarget(outWidth, outHeight).let { easuTexture = it.first; easuFbo = it.second }
			easuWidth = outWidth
			easuHeight = outHeight
		}
	}

	private fun drawFrame()
	{
		val st = surfaceTexture ?: return
		if(released)
			return
		val frames = pendingFrames.getAndSet(0)
		if(frames <= 0)
			return
		try
		{
			repeat(frames) { st.updateTexImage() }
			// More callbacks than buffers leaves the same picture latched: nothing new to draw.
			val timestamp = st.timestamp
			if(timestamp == lastTimestamp)
				return
			lastTimestamp = timestamp
			st.getTransformMatrix(texMatrix)
			val (inW, inH) = inputSize()
			if(inW <= 0 || inH <= 0 || outWidth <= 0 || outHeight <= 0)
				return
			GLES30.glBindVertexArray(vao)
			if(outWidth <= inW && outHeight <= inH)
			{
				// Nothing to upscale: one bilinear copy, like the direct path.
				drawCopy(0, outWidth, outHeight)
			}
			else
			{
				ensureTargets(inW, inH)
				drawCopy(srcFbo, inW, inH)
				drawEasu(inW, inH)
				drawRcas()
			}
			EGL14.eglSwapBuffers(eglDisplay, eglSurface)
		}
		catch(e: RuntimeException)
		{
			// The surface can go away under us during teardown; the next frame or the
			// release deals with it.
			Log.w(TAG, "FSR frame failed", e)
		}
	}

	private fun drawCopy(fbo: Int, width: Int, height: Int)
	{
		GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
		GLES30.glViewport(0, 0, width, height)
		GLES30.glUseProgram(copyProgram)
		GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
		GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
		GLES30.glUniform1i(copyTex, 0)
		GLES30.glUniformMatrix4fv(copyMatrix, 1, false, texMatrix, 0)
		GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
	}

	private fun drawEasu(inW: Int, inH: Int)
	{
		GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, easuFbo)
		GLES30.glViewport(0, 0, outWidth, outHeight)
		GLES30.glUseProgram(easuProgram)
		GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
		GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexture)
		GLES30.glUniform1i(easuSrc, 0)
		// FsrEasuCon(): output pixel to input pixel grid, the whole texture is the viewport.
		val sx = inW.toFloat() / outWidth
		val sy = inH.toFloat() / outHeight
		GLES30.glUniform4f(easuCon0, sx, sy, 0.5f * sx - 0.5f, 0.5f * sy - 0.5f)
		GLES30.glUniform2i(easuInSize, inW, inH)
		GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
	}

	private fun drawRcas()
	{
		GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
		GLES30.glViewport(0, 0, outWidth, outHeight)
		GLES30.glUseProgram(rcasProgram)
		GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
		GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, easuTexture)
		GLES30.glUniform1i(rcasSrc, 0)
		GLES30.glUniform1f(rcasSharpness, sharpness)
		GLES30.glUniform2i(rcasSize, outWidth, outHeight)
		GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
	}

	private fun compile(type: Int, source: String): Int
	{
		val shader = GLES30.glCreateShader(type)
		GLES30.glShaderSource(shader, source)
		GLES30.glCompileShader(shader)
		val status = IntArray(1)
		GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
		if(status[0] == 0)
		{
			Log.e(TAG, "Shader compile failed: " + GLES30.glGetShaderInfoLog(shader))
			GLES30.glDeleteShader(shader)
			return 0
		}
		return shader
	}

	private fun buildProgram(vertex: String, fragment: String): Int
	{
		val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
		val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
		if(vs == 0 || fs == 0)
		{
			if(vs != 0) GLES30.glDeleteShader(vs)
			if(fs != 0) GLES30.glDeleteShader(fs)
			return 0
		}
		val program = GLES30.glCreateProgram()
		GLES30.glAttachShader(program, vs)
		GLES30.glAttachShader(program, fs)
		GLES30.glLinkProgram(program)
		GLES30.glDeleteShader(vs)
		GLES30.glDeleteShader(fs)
		val status = IntArray(1)
		GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
		if(status[0] == 0)
		{
			Log.e(TAG, "Program link failed: " + GLES30.glGetProgramInfoLog(program))
			GLES30.glDeleteProgram(program)
			return 0
		}
		return program
	}
}
