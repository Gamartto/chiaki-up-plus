// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.common

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.annotation.StringRes
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.lib.Codec

/**
 * When to ask the console for an HDR stream. The console only sends HDR when it is
 * enabled on the console and the game outputs it; this decides whether to ask at all.
 * The choice is part of the launch request, so it applies from the next stream.
 */
enum class HdrMode(val value: String, @StringRes val title: Int)
{
	OFF("off", R.string.preferences_hdr_off),
	// Only when this screen and its decoder can show HDR10; otherwise SDR.
	AUTO("auto", R.string.preferences_hdr_auto),
	// Always ask, even on an SDR screen (Android then tone maps it). For testing.
	ALWAYS("always", R.string.preferences_hdr_always);

	companion object
	{
		val default = OFF
		fun fromValue(value: String?) = values().firstOrNull { it.value == value }
	}
}

object HdrPolicy
{
	/**
	 * The codec to request. HDR needs HEVC, so it overrides H264; a PS4 never gets it,
	 * because it only streams H264 and SDR.
	 */
	fun effectiveCodec(base: Codec, mode: HdrMode, ps5: Boolean, deviceSupportsHdr: Boolean): Codec
	{
		if(!ps5)
			return base
		val wantHdr = when(mode)
		{
			HdrMode.OFF -> false
			HdrMode.AUTO -> deviceSupportsHdr
			HdrMode.ALWAYS -> true
		}
		return if(wantHdr) Codec.CODEC_H265_HDR else base
	}
}

object HdrSupport
{
	/** True if the main display shows HDR10 and a hardware decoder handles HEVC Main10. */
	fun isSupported(context: Context): Boolean = displaySupportsHdr10(context) && hardwareMain10

	// The codec list does not change while the app runs, and reading it takes a while.
	private val hardwareMain10 by lazy { decoderSupportsMain10() }

	fun displaySupportsHdr10(context: Context): Boolean
	{
		val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
			?: return false
		val types: IntArray = try
		{
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
				// the mode lists what the panel can do; isHdr also drops what the user turned off
				if(display.isHdr) display.mode.supportedHdrTypes else IntArray(0)
			else
				@Suppress("DEPRECATION")
				display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
		}
		catch(e: RuntimeException)
		{
			IntArray(0)
		}
		@Suppress("DEPRECATION")
		return types.contains(Display.HdrCapabilities.HDR_TYPE_HDR10)
	}

	fun decoderSupportsMain10(): Boolean = try
	{
		// Hardware only: the software HEVC decoder handles Main10 almost everywhere, but
		// the stream uses the hardware one, which may not.
		MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
			!info.isEncoder && info.isHardwareAccelerated && !info.isSoftwareOnly && !info.isAlias &&
				info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) } &&
				info.getCapabilitiesForType("video/hevc").profileLevels.any {
					it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
						it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
				}
		}
	}
	catch(e: RuntimeException)
	{
		false
	}
}
