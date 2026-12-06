// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
package com.gameblabla.chiaki.common

import androidx.preference.PreferenceManager
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.lib.Codec
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HdrTest
{
	private val app get() = RuntimeEnvironment.getApplication()

	@Before
	fun clear()
	{
		PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit()
	}

	@Test
	fun offNeverAsksForHdr()
	{
		assertEquals(Codec.CODEC_H265, HdrPolicy.effectiveCodec(Codec.CODEC_H265, HdrMode.OFF, ps5 = true, deviceSupportsHdr = true))
		assertEquals(Codec.CODEC_H264, HdrPolicy.effectiveCodec(Codec.CODEC_H264, HdrMode.OFF, ps5 = true, deviceSupportsHdr = true))
	}

	@Test
	fun autoFollowsTheScreen()
	{
		assertEquals(Codec.CODEC_H265_HDR, HdrPolicy.effectiveCodec(Codec.CODEC_H265, HdrMode.AUTO, ps5 = true, deviceSupportsHdr = true))
		assertEquals(Codec.CODEC_H265, HdrPolicy.effectiveCodec(Codec.CODEC_H265, HdrMode.AUTO, ps5 = true, deviceSupportsHdr = false))
	}

	@Test
	fun alwaysOverridesH264AndTheScreen()
	{
		assertEquals(Codec.CODEC_H265_HDR, HdrPolicy.effectiveCodec(Codec.CODEC_H264, HdrMode.ALWAYS, ps5 = true, deviceSupportsHdr = false))
	}

	@Test
	fun ps4NeverGetsHdr()
	{
		for(mode in HdrMode.values())
			assertEquals(Codec.CODEC_H264, HdrPolicy.effectiveCodec(Codec.CODEC_H264, mode, ps5 = false, deviceSupportsHdr = true))
	}

	@Test
	fun defaultIsOff()
	{
		assertEquals(HdrMode.OFF, Preferences(app).hdrMode)
	}

	@Test
	fun theOldHdrCodecBecomesH265WithAutoHdr()
	{
		PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putString(app.getString(R.string.preferences_codec_key), "h265_hdr").commit()
		val p = Preferences(app)
		assertEquals(Preferences.Codec.CODEC_H265, p.codec)
		assertEquals(HdrMode.AUTO, p.hdrMode)
	}

	@Test
	fun theMigrationSurvivesAChangeOfCodec()
	{
		PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putString(app.getString(R.string.preferences_codec_key), "h265_hdr").commit()
		Preferences(app).codec = Preferences.Codec.CODEC_H264
		assertEquals(HdrMode.AUTO, Preferences(app).hdrMode)
		assertEquals(Preferences.Codec.CODEC_H264, Preferences(app).codec)
	}

	@Test
	fun anExplicitChoiceWinsOverTheMigration()
	{
		PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putString(app.getString(R.string.preferences_codec_key), "h265_hdr").commit()
		val p = Preferences(app)
		p.hdrMode = HdrMode.OFF
		assertEquals(HdrMode.OFF, Preferences(app).hdrMode)
		p.hdrMode = HdrMode.ALWAYS
		assertEquals(HdrMode.ALWAYS, Preferences(app).hdrMode)
	}

	@Test
	fun unknownStoredValueFallsBackToOff()
	{
		PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putString(app.getString(R.string.preferences_hdr_key), "bogus").commit()
		assertEquals(HdrMode.OFF, Preferences(app).hdrMode)
	}
}
