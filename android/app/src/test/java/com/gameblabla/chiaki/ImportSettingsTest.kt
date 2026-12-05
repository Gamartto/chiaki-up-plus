// SPDX-License-Identifier: AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gameblabla.chiaki.common.*
import com.gameblabla.chiaki.lib.Target
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ImportSettingsTest
{
	@Test
	fun importingTwiceDoesNotDuplicate()
	{
		val context = ApplicationProvider.getApplicationContext<Context>()
		val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
			.allowMainThreadQueries()
			.build()
		val registered = RegisteredHost(
			target = Target.fromValue(1000), apSsid = null, apBssid = null, apKey = null, apName = null,
			serverMac = MacAddress(42L), serverNickname = "console",
			rpRegistKey = ByteArray(16), rpKeyType = 2, rpKey = ByteArray(16))
		val settings = SerializedSettings(
			listOf(SerializedRegisteredHost(registered)),
			listOf(SerializedManualHost("192.168.1.10", MacAddress(42L))))

		db.importDao().importAll(settings)
		db.importDao().importAll(settings)

		assertEquals(1, db.registeredHostDao().getAll().blockingFirst().size)
		assertEquals(listOf("192.168.1.10"), db.importDao().manualHostAddresses())
		db.close()
	}
}
