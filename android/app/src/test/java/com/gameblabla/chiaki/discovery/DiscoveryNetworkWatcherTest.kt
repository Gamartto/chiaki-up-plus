// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveryNetworkWatcherTest
{
	private fun ip(vararg b: Int) = b.map { it.toByte() }.toByteArray()

	@Test
	fun broadcastOfCommonSubnets()
	{
		assertEquals("192.168.1.255", DiscoveryNetworkWatcher.broadcastOf(ip(192, 168, 1, 37), 24)?.hostAddress)
		assertEquals("10.0.255.255", DiscoveryNetworkWatcher.broadcastOf(ip(10, 0, 5, 9), 16)?.hostAddress)
		assertEquals("172.16.7.255", DiscoveryNetworkWatcher.broadcastOf(ip(172, 16, 4, 1), 22)?.hostAddress)
		assertEquals("192.168.0.127", DiscoveryNetworkWatcher.broadcastOf(ip(192, 168, 0, 64), 25)?.hostAddress)
	}

	@Test
	fun noBroadcastForPointToPointOrBadInput()
	{
		assertNull(DiscoveryNetworkWatcher.broadcastOf(ip(192, 168, 1, 2), 31))
		assertNull(DiscoveryNetworkWatcher.broadcastOf(ip(192, 168, 1, 2), 32))
		assertNull(DiscoveryNetworkWatcher.broadcastOf(ip(192, 168, 1, 2), 0))
		assertNull(DiscoveryNetworkWatcher.broadcastOf(ByteArray(16), 64))
	}
}
