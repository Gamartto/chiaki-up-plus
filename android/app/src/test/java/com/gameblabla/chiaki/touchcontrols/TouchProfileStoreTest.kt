// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
package com.gameblabla.chiaki.touchcontrols

import androidx.preference.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TouchProfileStoreTest
{
	private val app get() = RuntimeEnvironment.getApplication()

	@Before
	fun clear()
	{
		PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit()
	}

	@Test
	fun roundTrip()
	{
		val p = TouchProfile("a", "Racing", listOf(
			TouchZone(0.1f, 0.2f, 0.3f, 0.4f, MappedButton.R2),
			TouchZone(0.5f, 0.5f, 0.9f, 0.9f, MappedButton.PS, ZoneTrigger.DOUBLE_TAP)
		), MappedButton.OPTIONS)
		val back = TouchProfileCodec.fromJson(TouchProfileCodec.toJson(listOf(p)))
		assertEquals(listOf(p), back)
	}

	@Test
	fun garbageIsSkipped()
	{
		assertTrue(TouchProfileCodec.fromJson("not json").isEmpty())
		assertTrue(TouchProfileCodec.fromJson(null).isEmpty())
		val partial = TouchProfileCodec.fromJson("""[{"id":"x","name":"N","zones":[{"l":0,"t":0,"r":0.5,"b":0.5,"button":"nope"},{"l":0,"t":0,"r":0.5,"b":0.5,"button":"cross"}]},{"name":"no id"}]""")
		assertEquals(1, partial.size)
		assertEquals(1, partial[0].zones.size)
		assertEquals(ZoneTrigger.HOLD, partial[0].zones[0].trigger)
		assertNull(partial[0].twoFingerTap)
	}

	@Test
	fun offByDefaultAndActiveWhenEnabled()
	{
		val store = TouchProfileStore(app)
		assertNull(store.activeProfile)
		val all = store.ensureOne("Mine")
		assertEquals(1, all.size)
		assertNull("ensureOne does not switch mapping on", store.activeProfile)
		store.enabled = true
		assertEquals(all[0].id, store.activeProfile?.id)
	}

	@Test
	fun aDeletedActiveProfileFallsBackToTheFirst()
	{
		val store = TouchProfileStore(app)
		val a = store.newProfile("A")
		val b = store.newProfile("B")
		store.profiles = listOf(a, b)
		store.enabled = true
		store.activeId = "gone"
		assertEquals(a.id, store.activeProfile?.id)
	}
}
