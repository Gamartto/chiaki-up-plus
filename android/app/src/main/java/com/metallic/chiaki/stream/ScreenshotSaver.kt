// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.stream

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Copies what the video view shows (with FSR, the upscaled picture) and stores it as a
 * PNG in Pictures/Chiaki through MediaStore, which needs no storage permission.
 */
object ScreenshotSaver
{
	private const val TAG = "ScreenshotSaver"
	private val io = Executors.newSingleThreadExecutor()

	fun capture(context: Context, view: SurfaceView, done: (Boolean) -> Unit)
	{
		val width = view.width
		val height = view.height
		val surface = view.holder.surface
		if(width <= 0 || height <= 0 || surface == null || !surface.isValid)
		{
			done(false)
			return
		}
		val bitmap = try { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
			catch(e: OutOfMemoryError) { done(false); return }
		val main = Handler(Looper.getMainLooper())
		val appContext = context.applicationContext
		try
		{
			PixelCopy.request(view, bitmap, { result ->
				if(result != PixelCopy.SUCCESS)
				{
					Log.w(TAG, "PixelCopy failed: $result")
					bitmap.recycle()
					done(false)
					return@request
				}
				io.execute {
					val ok = save(appContext, bitmap)
					bitmap.recycle()
					main.post { done(ok) }
				}
			}, main)
		}
		catch(e: IllegalArgumentException)
		{
			// The surface went away between the check and the copy.
			Log.w(TAG, "PixelCopy refused", e)
			bitmap.recycle()
			done(false)
		}
	}

	private fun save(context: Context, bitmap: Bitmap): Boolean
	{
		val name = "Chiaki_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".png"
		val values = ContentValues().apply {
			put(MediaStore.Images.Media.DISPLAY_NAME, name)
			put(MediaStore.Images.Media.MIME_TYPE, "image/png")
			put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Chiaki")
			put(MediaStore.Images.Media.IS_PENDING, 1)
		}
		val resolver = context.contentResolver
		val uri = try { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }
			catch(e: Exception) { Log.e(TAG, "MediaStore insert failed", e); null } ?: return false
		return try
		{
			val written = resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false
			if(!written)
			{
				resolver.delete(uri, null, null)
				return false
			}
			resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
			true
		}
		catch(e: Exception)
		{
			Log.e(TAG, "Saving screenshot failed", e)
			try { resolver.delete(uri, null, null) } catch(_: Exception) { }
			false
		}
	}
}
